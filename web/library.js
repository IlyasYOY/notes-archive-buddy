"use strict";

const library = (() => {
  const templates = {
    bujo: "Leuchtturm1917, Bullet Journal. Сохраняй маркеры задач, переносы, вложенность списков и зачёркивания. Возле Datum может быть дата в формате ДД.ММ. Не добавляй год. Сохраняй видимые номера страниц и ссылки в оглавлении. Отличай печатную разметку от записей и штампов.",
    spanish: "Испанский словарь. Сохраняй пары испанских слов и русских переводов, артикли, род, примеры и порядок колонок. Различай n и ñ, сохраняй ударения, ¿ и ¡. Не дописывай отсутствующие переводы и не исправляй ошибки."
  };
  const menus={shelf:"toShelf",pages:"toPages",capture:"toCapture"};
  let data, section="shelf", filter="all", book="inbox", editing, serial=0;
  const leaves=()=>data.frames.flatMap(frame=>Object.entries(frame.pages)
    .map(([side,meta])=>({frame,side,...meta})));
  const pages=(trash=false)=>leaves().filter(p=>!p.cover && p.trashed===trash);
  const refFor=({frame,side})=>({session:frame.session,id:frame.id,version:frame.version,side});
  function change(action,refs,fields={}){
    return api("pages",{action,pages:refs,access:data.access,revision:data.revision,...fields});
  }
  function destinations(){
    const targets=Object.entries(data.books).filter(([id])=>id!==book);
    $("targetBook").replaceChildren(new Option(targets.length?"Куда перенести…":"Сначала создай тетрадь",""),
      ...targets.map(([id,b])=>new Option(b.name,id)));
    $("targetBook").disabled=!targets.length;
    $("moveSelected").disabled=true;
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
      $(btn).setAttribute("aria-pressed",String(id===(name==="pages" && book!=="inbox"?"shelf":name)));
    }
    if (name==="pages") renderPages();
    if (name==="shelf") renderBooks();
    window.scrollTo(0,0);
  }
  function showPages(key="inbox") {
    book=key;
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
  function tile({frame,side,status,book:owner,number}) {
    const btn=document.createElement("button");
    btn.className="tile";
    const mount=document.createElement("span");
    mount.className="mount";
    mount.append(thumb(frame,frame.pages[side]?.thumb?side+"-thumb":"preview"));
    const line=document.createElement("strong");
    const extra=document.createElement("small");
    line.textContent=(section==="pages"?"":data.books[owner].name+" · ")+leafTitle(number);
    extra.textContent=({empty:"Текста нет",done:"Распознано",ready:"Не распознано",partial:"Ответ неполный"})[status] ||
      "Обложка";
    if (frame.review) extra.textContent+=" · Проверь кадр";
    extra.className=status||"review";
    btn.append(mount,line,extra);
    if (frame.legacy && repairing) {
      extra.textContent="Выравниваю…";
      btn.disabled=true;
    }
    btn.onclick=()=>inspect(frame,frame.session,side,data.access);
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
  function selectable(page){
    const button=tile(page);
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
      else inspect(page.frame,page.frame.session,page.side,data.access);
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
    $("targetBook").hidden=trash || !size;
    $("moveSelected").hidden=trash || !size || $("targetBook").disabled;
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
  $("targetBook").onchange=()=>$("moveSelected").disabled=!$("targetBook").value;
  $("moveSelected").onclick=()=>moveSelected();
  function block(active){
    working=active;
    lock();
    $("grid").inert=$("uncover").disabled=$("editBook").disabled=active;
    document.querySelectorAll("[data-state]").forEach(el=>{el.disabled=active;});
    if(active){
      result();
      for (const el of $("bulk").children) el.hidden=el.id!=="selectedCount";
    } else updateBulk();
  }
  async function moveSelected(remove){
    if(working) return;
    const refs=selectedPages().map(refFor);
    const moving=remove===undefined, target=$("targetBook").value;
    if(!refs.length || (moving && !target)) return;
    block(true);
    $("selectedCount").textContent=moving?"Переношу…":remove?"Перемещаю в корзину…":"Восстанавливаю…";
    try {
      if (moving) await change("move",refs,{book:target});
      else await api("trash",{remove,pages:refs,access:data.access,revision:data.revision});
      selection.clear();
      await refresh();
      result((moving?"Перенесено в «"+data.books[target].name+"» · ":remove?"В корзине · ":"Восстановлено · ")+refs.length);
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
  function coverFor(id){
    if(id==="inbox") return;
    const leaf=leaves().find(p=>p.book===id && p.cover);
    if(leaf) return {...leaf,image:thumb(leaf.frame,leaf.thumb?leaf.side+"-thumb":leaf.side)};
    const legacy=data.frames.findLast(frame=>frame.mode==="cover" && frame.book===id);
    if(legacy) return {image:thumb(legacy,"preview")};
  }
  function renderPages() {
    clearTiles();
    $("bookTitle").textContent=data.books[book].name;
    $("editBook").hidden=book==="inbox";
    const cover=coverFor(book);
    $("bookCover").hidden=!cover;
    $("bookCover").replaceChildren(...(cover?[cover.image]:[]));
    $("uncover").hidden=!cover?.side;
    $("uncover").onclick=async()=>{
      if(working) return;
      block(true);
      try{
        await change("uncover",[refFor(cover)]);
        filter="all";
        selection.clear();
        await refresh();
      }catch(e){result(readable(e));}
      finally{block(false);}
    };
    destinations();
    const inBook=p=>p.book===book;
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
    const tiles=(filter==="trash"?trash:rows.filter(p=>matches(p,filter))).map(selectable);
    const visible=new Set(available.map(pageId));
    for(const id of selection) if(!visible.has(id)) selection.delete(id);
    updateBulk();
    $("grid").replaceChildren(...tiles);
    $("blank").hidden=Boolean(tiles.length);
    $("blank").textContent=filter==="trash"?"Корзина пуста.":rows.length?"Здесь пока нет таких страниц.":book==="inbox"?"Стопка пуста. Новые листы появятся здесь после сканирования.":"Перенеси сюда листы из стопки.";
  }
  function renderBooks() {
    clearTiles();
    const all=pages();
    const covers=[];
    for (const [id,b] of Object.entries(data.books)){
      const entries=all.filter(p=>p.book===id);
      if (!entries.length && id==="inbox") continue;
      const btn=document.createElement("button");
      btn.className="volume";
      const cover=document.createElement("span");
      const photo=coverFor(id);
      cover.className=id==="inbox"?"paperStack":"binding "+b.color;
      if(id==="inbox"){
        for(let i=0;i<Math.min(entries.length,3);i++) cover.append(document.createElement("i"));
      } else if (photo) cover.append(photo.image);
      else {
        const paper=document.createElement("i");
        paper.textContent=b.name;
        cover.append(paper);
      }
      const title=document.createElement("strong");
      title.textContent=b.name;
      const count=document.createElement("small");
      count.textContent="Листов "+entries.length+" · с текстом "+entries.filter(p=>p.status==="done").length;
      btn.append(cover,title,count);
      btn.onclick=()=>showPages(id);
      covers.push(btn);
    }
    $("books").replaceChildren(...covers);
    $("welcome").hidden=Boolean(covers.length);
    $("recent").hidden=!all.length;
    $("latest").replaceChildren(...all.slice(-5).map(tile).reverse());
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
      if(!result.stack) {
        note("Запущена старая версия сервера. Открой Notes Archive Buddy по новому локальному адресу.");
        return;
      }
      data=result;
      syncCapture(result);
      const legacy=result.frames.filter(f=>f.legacy);
      if(legacy.length && !busy && !running && !repairing) repair(legacy);
      note(data.skipped?"Не удалось открыть часть архива. Проверь папку с оригиналами.":"");
      if(section==="shelf") renderBooks();
      if(section==="pages") renderPages();
      lock();
    } catch(e){note(readable(e));}
  }
  function lock() {
    for(const id of [...Object.values(menus),"toSettings","newBook","browse"])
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
      if(result.book) showPages(result.book);
    } catch(e){$("prefError").textContent=readable(e);}
    finally{$("dismiss").disabled=$("saveSettings").disabled=false;}
  };
  function organize(shot,session,access,side) {
    const page=shot.pages[side];
    $("organize").hidden=!page || !access;
    if(!page || !access) return;
    const ref={id:shot.id,session,side,version:shot.version};
    const input=$("paperNumber");
    $("leafMessage").textContent="";
    input.value=input.defaultValue=page.number??"";
    input.oninput=()=>{
      $("leafMessage").textContent="";
      $("saveNumber").hidden=input.value===input.defaultValue;
    };
    input.oninput();
    $("numberForm").onsubmit=async event=>{
      event.preventDefault();
      if($("saveNumber").hidden || input.disabled) return;
      const number=input.value||null;
      $("organize").inert=true;
      try{
        const saved=await change("number",[ref],{number});
        data.revision=saved.revision;
        modelFlow.updateRevision(saved.revision);
        input.defaultValue=number??"";
        page.number=number;
        page.manualNumber=true;
        $("caption").textContent=leafTitle(number);
        $("saveNumber").hidden=true;
        $("leafMessage").textContent="Сохранено";
        await refresh();
      }catch(e){$("leafMessage").textContent=readable(e);}
      finally{$("organize").inert=false;}
    };
    $("makeCover").hidden=page.book==="inbox" || section!=="pages" || book!==page.book;
    $("makeCover").classList.toggle("primary",page.coverHint);
    $("makeCover").onclick=async()=>{
      $("organize").inert=true;
      try{
        await change("cover",[ref]);
        closeInspect();
      }catch(e){$("leafMessage").textContent=readable(e);}
      finally{$("organize").inert=false;}
    };
    $("correct").onclick=()=>correct(ref,section==="pages" && book==="inbox" && shot.canSplit);
    $("previous").hidden=!shot.history;
    $("previous").onclick=()=>versions(ref,shot.history);
  }
  function metadata(record){
    if(!record || record.incomplete || record.unsaved) return;
    const {session,id,view}=currentView;
    const page=data.frames.find(f=>f.session===session && f.id===id)?.pages[view.split("-")[0]];
    if(!page) return;
    if(!page.manualNumber && $("saveNumber").hidden && record.pageNumber){
      page.number=record.pageNumber;
      $("paperNumber").value=$("paperNumber").defaultValue=page.number;
      $("caption").textContent=leafTitle(page.number);
    }
    if(record.coverHint) $("makeCover").classList.add("primary");
  }
  let requestId=0;
  function correct(ref,canSplit){
    const dialog=$("correction"), mode=$("layoutMode"), save=$("fixLayout");
    mode.hidden=!canSplit;
    mode.value="leaf";
    let angle=0, preview, saving=false;
    const base={...ref,access:data.access,revision:data.revision};
    async function render(turns){
      const token=++requestId;
      const split=mode.value!=="leaf";
      const options={...base,side:split?null:ref.side,turns,mode:mode.value};
      $("splitHint").hidden=!split;
      save.disabled=true;
      preview=null;
      $("previewImages").replaceChildren();
      $("previewState").textContent="Готовлю предпросмотр…";
      try{
        const result=await api("preview-layout",options);
        if(!dialog.open || token!==requestId) return;
        angle=result.turns??0;
        const images=result.images.map(src=>{
          const img=document.createElement("img");
          img.src="data:image/jpeg;base64,"+src;
          img.alt="Предпросмотр листа";
          return img;
        });
        await Promise.all(images.map(img=>img.decode()));
        if(!dialog.open || token!==requestId) return;
        $("previewImages").replaceChildren(...images);
        preview={...options,digest:result.digest};
        save.disabled=!split && turns===0;
        $("previewState").textContent=result.turns===null?"Не удалось определить верх. Проверь поворот.":"";
      }catch(e){if(token===requestId) $("previewState").textContent=readable(e);}
    }
    mode.onchange=()=>{angle=0;render(0);};
    $("turnLeft").onclick=()=>render(angle=(angle+1)%4);
    $("turnRight").onclick=()=>render(angle=(angle+3)%4);
    $("align").onclick=()=>render("auto");
    $("cancelFix").onclick=()=>dialog.close();
    dialog.oncancel=e=>{if(saving) e.preventDefault();};
    dialog.onclose=()=>{$("previewImages").replaceChildren();};
    save.onclick=async()=>{
      if(!preview || saving) return;
      saving=save.disabled=$("cancelFix").disabled=$("fixBox").inert=true;
      $("previewState").textContent="Сохраняю…";
      try{
        await api("layout",preview);
        dialog.close();
        if(!preview.side) filter="all";
        closeInspect();
      }catch(e){$("previewState").textContent=readable(e);}
      finally{saving=save.disabled=$("cancelFix").disabled=$("fixBox").inert=false;}
    };
    dialog.showModal();
    render(0);
  }
  function versions(ref,count){
    const dialog=$("versions"), menu=$("versionIndex"), box=$("versionPages");
    menu.replaceChildren(...Array.from({length:count},(_,i)=>new Option("Версия "+(count-i),i)));
    menu.onchange=async()=>{
      const token=++requestId;
      box.textContent="Загружаю…";
      try{
        const result=await api("previous",{...ref,access:data.access,index:Number(menu.value)});
        if(!dialog.open || token!==requestId) return;
        box.replaceChildren(...result.pages.map(p=>{
          const part=document.createElement("section"), img=document.createElement("img"), title=document.createElement("h3");
          img.src="data:image/jpeg;base64,"+p.image;
          img.alt=title.textContent=leafTitle(p.number);
          part.append(title,img);
          for(const text of p.texts){
            const pre=document.createElement("pre");
            pre.textContent=text;
            part.append(pre);
          }
          return part;
        }));
      }catch(e){if(token===requestId) box.textContent=readable(e);}
    };
    $("closeVersions").onclick=()=>dialog.close();
    dialog.onclose=()=>box.replaceChildren();
    dialog.showModal();
    menu.onchange();
  }
  $("toShelf").onclick=()=>{now("shelf");refresh();};
  $("toPages").onclick=()=>{showPages();refresh();};
  $("toSettings").onclick=()=>edit("default");
  $("toCapture").onclick=$("firstScan").onclick=()=>now("capture");
  $("browse").onclick=$("toPages").onclick;
  $("editBook").onclick=()=>edit(book);
  $("newBook").onclick=()=>edit("");
  window.archiveReady=true;
  lock();
  refresh();
  return {refresh,lock,organize,metadata,showPages,note};
})();
