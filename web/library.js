"use strict";

const library = (() => {
  const templates = {
    bujo: "Leuchtturm1917, Bullet Journal. Сохраняй маркеры задач, переносы, вложенность списков и зачёркивания. Возле Datum может быть дата в формате ДД.ММ. Не добавляй год. Сохраняй видимые номера страниц и ссылки в оглавлении. Отличай печатную разметку от записей и штампов.",
    spanish: "Испанский словарь. Сохраняй пары испанских слов и русских переводов, артикли, род, примеры и порядок колонок. Различай n и ñ, сохраняй ударения, ¿ и ¡. Не дописывай отсутствующие переводы и не исправляй ошибки."
  };
  const menus={shelf:"toShelf",pages:"toPages",capture:"toCapture"};
  let data, section="shelf", filter="all", book="", editing, serial=0;
  const pages=(trash=false)=>data.frames.flatMap(frame=>{
    const sides=Object.keys(frame.pages);
    return (frame.mode==="cover"?[""]:sides).filter(side=>Boolean(frame.pages[side]?.trashed)===trash).map(side=>({frame,side,status:frame.pages[side]?.status}));
  });
  function options(el,selected,all=false) {
    const list=Object.entries(data.books).map(([id,b])=>new Option(b.name,id));
    if (all) list.unshift(new Option("Все тетради",""));
    el.replaceChildren(...list);
    el.value=selected in data.books?selected:all?"":"inbox";
  }
  function note(msg="") {
    $("notice").hidden=!msg;
    $("notice").textContent=msg;
  }
  function now(name) {
    if (running || busy || !data) return;
    resetSelection();
    section=name;
    for (const [id,btn] of Object.entries(menus)) {
      $(id).hidden=id!==name;
      $(btn).setAttribute("aria-pressed",String(id===name));
    }
    if (name==="pages") renderPages();
    if (name==="shelf") renderBooks();
    window.scrollTo(0,0);
  }
  function showPages(key="") {
    book=key;
    if (key) $("destination").value=key;
    filter="all";
    now("pages");
  }
  const pictures=new Map();
  function clearTiles(){
    observer.disconnect();
    for (const url of pictures.values()) URL.revokeObjectURL(url);
    pictures.clear();
  }
  const observer=new IntersectionObserver(entries=>{
    for (const entry of entries) {
      const img=entry.target;
      if (!entry.isIntersecting) continue;
      observer.unobserve(img);
      api("image",JSON.parse(img.dataset.source)).then(blob=>{
        if (!img.isConnected) return;
        img.src=URL.createObjectURL(blob);
        pictures.set(img,img.src);
      }).catch(()=>{img.alt="Нет миниатюры";});
    }
  },{rootMargin:"240px"});
  function thumb(frame,view) {
    const img=document.createElement("img");
    img.alt="";
    img.dataset.source=JSON.stringify({access:data.access,id:frame.id,session:frame.session,version:frame.version,view});
    observer.observe(img);
    return img;
  }
  function tile({frame,side,status},index) {
    const btn=document.createElement("button");
    btn.className="tile";
    const mount=document.createElement("span");
    mount.className="mount";
    mount.append(thumb(frame,frame.pages[side]?.thumb?side+"-thumb":"preview"));
    const line=document.createElement("strong");
    const extra=document.createElement("small");
    const label=side?"Страница":labels[frame.mode];
    line.textContent=(book && section==="pages"?"":data.books[frame.book].name+" · ")+label+" "+index;
    extra.textContent=({empty:"Текста нет",done:"Распознано",ready:"Не распознано",partial:"Ответ неполный"})[status] ||
      "Обложка";
    if (frame.review) extra.textContent+=" · Проверь кадр";
    extra.className=status||"review";
    btn.append(mount,line,extra);
    if (frame.legacy && repairing) {
      extra.textContent="Выравниваю…";
      btn.disabled=true;
    }
    btn.onclick=()=>inspect({...frame,number:index},frame.session,side,data.access);
    return btn;
  }
  const selection=new Set();
  const pageId=({frame,side})=>[frame.session,frame.id,frame.version||"",side].join("/");
  let available=[], working=false, stopping=false;
  function result(message=""){
    $("batchResult").hidden=!message;
    $("batchResult").textContent=message;
  }
  function resetSelection(){
    selection.clear();
    result();
  }
  function selectable(page,index){
    const button=tile(page,index);
    if(!page.side || button.disabled) return button;
    available.push(page);
    const item=document.createElement("div"), pick=document.createElement("input");
    item.className="pageItem";
    pick.type="checkbox";
    pick.className="pick";
    pick.setAttribute("aria-label","Выбрать · "+button.querySelector("strong").textContent);
    pick.checked=selection.has(pageId(page));
    pick.onchange=()=>{
      if (pick.checked) selection.add(pageId(page));
      else selection.delete(pageId(page));
      result();
      updateBulk();
    };
    button.onclick=()=>{
      if (selection.size || filter==="trash") pick.click();
      else inspect({...page.frame,number:index},page.frame.session,page.side,data.access);
    };
    item.append(button,pick);
    return item;
  }
  const selectedPages=()=>available.filter(p=>selection.has(pageId(p)));
  const readyPages=()=>selectedPages().filter(p=>p.status==="ready");
  function updateBulk(){
    if (working) return;
    const size=selection.size, trash=filter==="trash", ready=readyPages().length;
    $("bulk").hidden=!available.length;
    $("allLabel").hidden=false;
    $("selectAll").checked=size>0 && size===available.length;
    $("selectAll").indeterminate=size>0 && size<available.length;
    $("selectedCount").textContent=size?"Выбрано · "+size:"";
    $("clearSelected").hidden=!size;
    $("readSelected").hidden=trash || !ready;
    $("readSelected").textContent="Распознать · "+ready;
    $("trashSelected").hidden=!size || trash;
    $("trashSelected").textContent="Удалить · "+size;
    $("restoreSelected").hidden=!size || !trash;
    $("stopBatch").hidden=$("batchProgress").hidden=true;
  }
  function chooseAll(value){
    resetSelection();
    if(value) for(const page of available) selection.add(pageId(page));
    for(const el of $("grid").querySelectorAll(".pick")) el.checked=value;
    updateBulk();
  }
  $("selectAll").onchange=()=>chooseAll($("selectAll").checked);
  $("clearSelected").onclick=()=>chooseAll(false);
  function block(active){
    working=active;
    lock();
    $("grid").inert=$("bookFilter").disabled=$("editBook").disabled=active;
    document.querySelectorAll("[data-state]").forEach(el=>{el.disabled=active;});
    if(active){
      result();
      for (const el of $("bulk").children) el.hidden=el.id!=="selectedCount";
    } else updateBulk();
  }
  async function moveSelected(remove){
    if(working) return;
    const refs=selectedPages().map(({frame,side})=>({session:frame.session,id:frame.id,version:frame.version,side}));
    if(!refs.length) return;
    block(true);
    $("selectedCount").textContent=remove?"Перемещаю в корзину…":"Восстанавливаю…";
    try {
      await api("trash",{remove,pages:refs,access:data.access,revision:data.revision});
      selection.clear();
      await refresh();
      result((remove?"В корзине · ":"Восстановлено · ")+refs.length);
    } catch(e){result(readable(e));}
    finally{block(false);}
  }
  $("trashSelected").onclick=()=>moveSelected(true);
  $("restoreSelected").onclick=()=>moveSelected(false);
  $("stopBatch").onclick=()=>{
    stopping=true;
    $("stopBatch").disabled=true;
    $("selectedCount").textContent="Останавливаю после текущего запроса…";
  };
  $("readSelected").onclick=async()=>{
    if(working || filter==="trash") return;
    const queue=readyPages();
    if(!queue.length) return;
    const {revision,access}=data;
    block(true);
    stopping=false;
    $("batchProgress").max=queue.length;
    $("batchProgress").value=0;
    $("stopBatch").disabled=$("stopBatch").hidden=$("batchProgress").hidden=false;
    let completed=0, reason="", unsaved="";
    try {
      for(const {frame,side} of queue){
        if(stopping) break;
        $("selectedCount").textContent="Распознаю "+(completed+1)+" из "+queue.length;
        const record=await modelFlow.batchPage(frame,side,access,revision,()=>stopping);
        if(!record) break;
        if(record.unsaved || record.incomplete){
          unsaved=record.unsaved?record.text:"";
          reason=record.unsaved?"Не удалось сохранить ответ. Скопируй текст ниже.":"Получен неполный ответ. Проверь страницу во вкладке «Проверить».";
          break;
        }
        $("batchProgress").value=++completed;
      }
    } catch(e){
      reason=["TypeError","TimeoutError"].includes(e.name)?"Нет ответа. Проверь расход перед повтором.":readable(e);
    } finally {
      selection.clear();
      await refresh();
      block(false);
      result((completed===queue.length?"Готово":"Остановлено")+" · "+completed+" из "+queue.length+(reason?". "+reason:""));
      if(unsaved){
        const text=document.createElement("pre");
        text.textContent=unsaved;
        $("batchResult").append(text);
      }
      if(reason) $("batchResult").scrollIntoView({block:"center"});
    }
  };
  function renderPages() {
    clearTiles();
    $("bookTitle").textContent=data.books[book]?.name || "Страницы";
    $("editBook").hidden=!book || book==="inbox";
    options($("bookFilter"),book,true);
    const inBook=p=>!book || p.frame.book===book;
    const rows=pages().filter(inBook), trash=pages(true).filter(inBook);
    available=[];
    const matches=(p,state)=>state==="all" || p.status===state || (state==="done" && p.status==="empty") ||
      (state==="review" && (p.frame.review || p.status==="partial"));
    for (const b of document.querySelectorAll("[data-state]")) {
      b.dataset.label??=b.textContent;
      const count=b.dataset.state==="trash"?trash.length:rows.filter(p=>matches(p,b.dataset.state)).length;
      b.textContent=b.dataset.label+"  "+count;
      b.setAttribute("aria-pressed",String(filter===b.dataset.state));
      b.onclick=()=>{resetSelection();filter=b.dataset.state;renderPages();};
    }
    const tiles=filter==="trash"?trash.map((p,i)=>selectable(p,i+1)):
      rows.flatMap((p,i)=>matches(p,filter)?[selectable(p,i+1)]:[]);
    const visible=new Set(available.map(pageId));
    for(const id of selection) if(!visible.has(id)) selection.delete(id);
    updateBulk();
    $("grid").replaceChildren(...tiles);
    $("blank").hidden=Boolean(tiles.length);
    $("blank").textContent=filter==="trash"?"Корзина пуста.":rows.length?"Здесь пока нет таких страниц.":"Выбери «Захват», чтобы добавить первые страницы.";
  }
  function renderBooks() {
    clearTiles();
    const all=pages();
    const covers=[];
    for (const [id,b] of Object.entries(data.books)){
      const entries=all.filter(p=>p.frame.book===id);
      if (!entries.length && id==="inbox") continue;
      const btn=document.createElement("button");
      btn.className="volume";
      const cover=document.createElement("span");
      cover.className="binding "+b.color;
      const photo=entries.findLast(p=>p.frame.mode==="cover");
      if (photo) cover.append(thumb(photo.frame,"preview"));
      else {
        const paper=document.createElement("i");
        paper.textContent=b.name;
        cover.append(paper);
      }
      const title=document.createElement("strong");
      title.textContent=b.name;
      const count=document.createElement("small");
      count.textContent="Сканов "+entries.filter(p=>p.side).length+" · с текстом "+entries.filter(p=>p.status==="done").length;
      btn.append(cover,title,count);
      btn.onclick=()=>showPages(id);
      covers.push(btn);
    }
    $("books").replaceChildren(...covers);
    $("welcome").hidden=Boolean(covers.length);
    $("recent").hidden=!all.length;
    $("latest").replaceChildren(...all.slice(-5).map((p,i)=>tile(p,Math.max(all.length-5,0)+i+1)).reverse());
  }
  let repairing=false;
  async function repair(frames) {
    repairing=true;
    let changed=false;
    try {
      for (const frame of frames) {
        if (busy||running) break;
        await api("layout",{session:frame.session,id:frame.id,access:data.access,legacy:true});
        changed=true;
      }
      if(changed) await refresh();
    } catch(e){
      repairing=false;
      if (section==="shelf") renderBooks();
      if (section==="pages") renderPages();
      note(readable(e));
    } finally {
      repairing=false;
      if (data.frames.some(f=>f.legacy)) {
        if (section==="shelf") renderBooks();
        if (section==="pages") renderPages();
      }
    }
  }
  async function refresh(){
    const rev=++serial;
    try {
      const result=await api("library");
      if(rev!==serial) return;
      if(!result.models) {
        note("Запущена старая версия сервера. Открой Notes Archive Buddy по новому локальному адресу.");
        return;
      }
      data=result;
      syncCapture(result);
      const legacy=result.frames.filter(f=>f.legacy);
      if(legacy.length && !busy && !running && !repairing) repair(legacy);
      for (const el of document.querySelectorAll("[data-page-key]")){
        const [session,id,side]=el.dataset.pageKey.split("/");
        const frame=result.frames.find(f=>f.session===session && f.id===id);
        if (frame && frame.pages[side]) el.textContent=({ready:"Не распознано",partial:"Частично",empty:"Текста нет",done:"Распознано"})[frame.pages[side].status];
      }
      note(data.skipped?"Не удалось открыть серий — "+data.skipped+". Проверь папку с оригиналами.":"");
      options($("destination"),$("destination").value);
      if(section==="shelf") renderBooks();
      if(section==="pages") renderPages();
      lock();
    } catch(e){note(readable(e));}
  }
  function lock() {
    for(const id of [...Object.values(menus),"toSettings","createHere","destination","newBook","browse"])
      $(id).disabled=running || busy || working || !data;
    $("browse").hidden=!savedCount || running || busy;
  }
  let keyCheck=0, hasKey=false;
  function keyEditor(open){
    // No password field in the live form unless the user explicitly opts in.
    $("keyEditor").replaceChildren();
    $("changeKey").setAttribute("aria-expanded",String(open));
    $("changeKey").textContent=open?"Отмена":hasKey?"Заменить ключ":"Добавить ключ";
    if(open){
      $("keyEditor").append($("keyTemplate").content.cloneNode(true));
      $("apiKey").focus();
    }
  }
  $("changeKey").onclick=()=>keyEditor(!$("apiKey"));
  async function checkKey(){
    const check=++keyCheck;
    $("changeKey").disabled=true;
    $("keyState").textContent="Проверяю Связку ключей macOS…";
    try {
      const result=await api("key-status");
      if(check!==keyCheck) return;
      hasKey=result.configured;
      $("keyState").textContent=hasKey?"Сохранён в Связке ключей macOS":"В Связке ключей macOS пока нет ключа";
      keyEditor(false);
      $("changeKey").disabled=false;
    } catch(e){if(check===keyCheck) $("keyState").textContent=readable(e);}
  }
  function setEffort(value){
    const levels=data.models[$("modelName").value].efforts;
    const names={none:"Без рассуждения",low:"Low",medium:"Medium",high:"High",xhigh:"Extra high",max:"Max"};
    $("effort").replaceChildren(...levels.map(level=>new Option(names[level],level)));
    $("effort").value=levels.includes(value)?value:"medium";
  }
  $("modelName").onchange=()=>setEffort($("effort").value);
  $("preferences").onclose=()=>{keyCheck++;keyEditor(false);};
  $("preferences").oncancel=e=>{if($("saveSettings").disabled) e.preventDefault();};
  function edit(key){
    editing=key;
    const common=key==="default", value=data.books[key];
    $("prefTitle").textContent=common?"Настройки":value?"Настройки тетради":"Новая тетрадь";
    $("modelSettings").hidden=!common;
    keyEditor(false);
    if(common){
      checkKey();
      $("modelName").replaceChildren(...Object.entries(data.models).map(([id,m])=>new Option(m.label,id)));
      $("modelName").value=data.model;
      setEffort(data.effort);
      $("fast").checked=data.fast;
    }
    $("bookBox").hidden=$("basePreview").hidden=common;
    $("baseText").textContent=data.default;
    $("basePreview").open=false;
    $("restore").hidden=!common;
    $("bookName").value=value?.name||"";
    $("bookName").required=!common;
    $("hue").value=value?.color||"moss";
    $("preset").value="";
    $("applyPreset").disabled=true;
    $("instructionsLabel").textContent=common?"Системная инструкция для всех тетрадей":"Особенности тетради · необязательно";
    $("instructions").value=common?data.default:value?.prompt||"";
    $("instructions").required=common;
    $("scope").textContent=common?"При распознавании к этому тексту добавятся особенности выбранной тетради. Их можно изменить в настройках тетради.":"Этот текст дополнит общую инструкцию. Обе части уйдут в OpenAI с выбранной страницей по кнопке «Распознать».";
    $("prefError").textContent="";
    $("preferences").showModal();
    if(!common) $("bookName").focus();
  }
  $("dismiss").onclick=()=>$("preferences").close();
  $("preset").onchange=()=>$("applyPreset").disabled=!$("preset").value;
  $("applyPreset").onclick=()=>{
    const field=$("instructions");
    field.value=[field.value.trim(),templates[$("preset").value]].filter(Boolean).join("\n");
    field.focus();
  };
  $("restore").onclick=()=>$("instructions").value=data.factory;
  $("editor").onsubmit=async event=>{
    event.preventDefault();
    $("dismiss").disabled=$("saveSettings").disabled=true;
    const secret=editing==="default"?$("apiKey")?.value.trim():"";
    keyEditor(false);
    try {
      const result=await api("settings",{revision:data.revision,action:editing==="default"?"default":"book",
        ...(secret?{apiKey:secret,access:data.access}:{}),
        model:$("modelName").value,effort:$("effort").value,fast:$("fast").checked,
        book:editing,name:$("bookName").value,color:$("hue").value,prompt:$("instructions").value});
      $("preferences").close();
      await refresh();
      if(result.book) {
        $("destination").value=result.book;
        if(section!=="capture") showPages(result.book);
      }
    } catch(e){$("prefError").textContent=readable(e);}
    finally{$("dismiss").disabled=$("saveSettings").disabled=false;}
  };
  function organize(shot,session,access,side) {
    $("organize").open=false;
    $("organize").hidden=!access;
    if(!access) return;
    const ref={session,id:shot.id,version:shot.version,access};
    $("fixBox").hidden=!side;
    $("turns").value=$("layoutMode").value="auto";
    $("fixLayout").disabled=false;
    $("fixLayout").onclick=async()=>{
      const angle=$("turns").value;
      $("fixLayout").disabled=$("recognize").disabled=true;
      try {
        await api("layout",{...ref,turns:angle==="auto"?"auto":Number(angle),mode:$("layoutMode").value});
        filter="all";
        closeInspect();
        await refresh();
        showPages(shot.book);
      } catch(e){closeInspect();note(readable(e));}
    };
    options($("moveTo"),shot.book);
    $("moveFrame").disabled=true;
    $("moveTo").onchange=()=>$("moveFrame").disabled=$("moveTo").value===shot.book;
    $("moveFrame").onclick=async()=>{
      $("moveFrame").disabled=true;
      try {
        const target=$("moveTo").value;
        await api("settings",{revision:data.revision,action:"move",...ref,book:target});
        closeInspect();
        await refresh();
        showPages(target);
      } catch(e){closeInspect();note(readable(e));}
    };
  }
  $("toShelf").onclick=()=>{now("shelf");refresh();};
  $("toPages").onclick=()=>{showPages();refresh();};
  $("toSettings").onclick=()=>edit("default");
  $("toCapture").onclick=$("firstScan").onclick=()=>now("capture");
  $("browse").onclick=()=>{ showPages($("browse").dataset.book);refresh(); };
  $("bookFilter").onchange=()=>showPages($("bookFilter").value);
  $("editBook").onclick=()=>edit(book);
  $("newBook").onclick=$("createHere").onclick=()=>edit("");
  window.archiveReady=true;
  lock();
  refresh();
  return {refresh,lock,organize,showPages,note};
})();
