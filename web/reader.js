"use strict";

const id = key => document.getElementById(key);
const data = JSON.parse(id("data").textContent);
const names = {phone:"Телефон",camera:"Веб-камера",both:"Рядом"};
const review = data.review;
if (review) names.codex="Codex и модель";
const methods = Object.keys(data.methods);
const initial = location.hash.slice(1).split("/");
let index = Math.max(0, data.pages.findIndex(row => row.id===initial[0]));
let mode = Object.hasOwn(names,initial[2]) ? initial[2] : (review ? "codex" : "phone");
let method = [...methods,"all"].includes(initial[1]) ? initial[1] : methods[0];

function element(tag, text="", cls="") {
  const node = document.createElement(tag);
  if (text!=="") node.textContent=text;
  if (cls) node.className=cls;
  return node;
}

function choice(label, selected, onClick) {
  const b = element("button",label);
  b.setAttribute("aria-pressed",String(selected));
  b.onclick=onClick;
  return b;
}

function photo(record, source) {
  const figure = element("figure");
  const viewport = element("button","","canvas");
  const image = element("img");
  image.src=record.image;
  image.alt=names[source]+" · "+data.pages[index].title;
  viewport.setAttribute("aria-label","Изменить масштаб · "+names[source]);
  viewport.setAttribute("aria-expanded","false");
  viewport.onclick=e=>{
    const rect=image.getBoundingClientRect();
    const x=e.detail ? (e.clientX-rect.left)/rect.width : .5;
    const y=e.detail ? (e.clientY-rect.top)/rect.height : .5;
    const fitted=Math.min(rect.width/image.naturalWidth,rect.height/image.naturalHeight);
    const magnified=viewport.classList.toggle("zoomed");
    viewport.setAttribute("aria-expanded",String(magnified));
    if (magnified) {
      viewport.scrollLeft=(x-.5)*rect.width/fitted+(image.naturalWidth-viewport.clientWidth)/2;
      viewport.scrollTop=(y-.5)*rect.height/fitted+(image.naturalHeight-viewport.clientHeight)/2;
    }
  };
  viewport.append(image);
  const foot = element("figcaption","","row");
  const info=element("span",names[source]);
  image.onload=()=>{info.textContent=names[source]+" · "+image.naturalWidth+" × "+image.naturalHeight;};
  const link=element("a","Открыть снимок ↗");
  link.href=record.image;
  link.target="_blank";
  link.rel="noopener noreferrer";
  foot.append(info,link);
  figure.append(viewport,foot);
  return figure;
}

function copyButton(r,pre) {
  const button=element("button","Копировать");
  button.disabled=!r.text;
  button.onclick=async()=>{
    try {
      await navigator.clipboard.writeText(r.text);
      button.textContent="Скопировано";
    } catch {
      const selection=window.getSelection();
      const range=document.createRange();
      range.selectNodeContents(pre);
      selection.removeAllRanges();
      selection.addRange(range);
      button.textContent="Выделено · ⌘C / Ctrl+C";
    }
    setTimeout(()=>{button.textContent="Копировать";},2500);
  };
  return button;
}

function annotate(pre) {
  const chunks=pre.textContent.split(/(~~[^]*?~~)/);
  pre.replaceChildren();
  chunks.forEach((chunk, i)=>{
    const parent=i%2 ? element("s") : pre;
    if (parent!==pre) pre.append(parent);
    for (const part of chunk.split(/(\[[^\]]*\])/)) {
      parent.append(part.startsWith("[") ? element("span",part,"guess") : part);
    }
  });
}

function output(page, source, key) {
  const visual=source==="codex";
  const r=visual ? page.codex : page[source][key];
  const block=element("article","","result");
  const title=element("header");
  const pre=element("pre",r.text);
  pre.tabIndex=0;
  pre.dir="auto";
  if (visual) annotate(pre);
  title.append(element("h2",visual?"Codex · чтение по фото":data.methods[key]),copyButton(r,pre));
  const matches = r.hits.filter(Boolean).length;
  const count = r.hits.length ? " · Найдено "+matches+" из "+r.hits.length : "";
  const elapsed=visual ? "" : (r.elapsed/1000).toFixed(2).replace(".",",")+" с · ";
  const info=element("div",elapsed+Array.from(r.text).length+" знаков"+count,"meta");
  block.append(title, info);
  if (visual && r.text) {
    block.append(element("div","[слово?] — догадка, […] — пропуск, ~~текст~~ — зачёркнуто. Возможны ошибки и без пометок.","warn"));
  }
  if (r.generated) block.append(element("div","Черновик модели. Возможны выдуманные слова и повторы.","warn"));
  if (r.stop) block.append(element("div",r.stop+". Текст оборван.","warn"));
  if (visual && pre.querySelector(".guess")) {
    const button=element("button","Проверить пометки ("+pre.querySelectorAll(".guess").length+") →","jump");
    let current=-1;
    button.onclick=()=>{
      const guesses=pre.querySelectorAll(".guess");
      guesses[current]?.classList.remove("active");
      current=(current+1)%guesses.length;
      guesses[current].classList.add("active");
      guesses[current].scrollIntoView({block:"center",inline:"nearest"});
      button.textContent="Пометка "+(current+1)+" из "+guesses.length+" · Дальше →";
    };
    block.append(button);
  }
  if (page.labels.length) {
    const tags=element("div","","tags");
    page.labels.forEach((label,i)=>{
      const found=r.hits[i];
      tags.append(element("span",(found?"✓ ":"− ")+label,found?"ok":"no"));
    });
    block.append(tags);
  }
  if (!r.text) block.append(element("div",visual?"Разборчивых рукописных записей не видно.":"Движок вернул пустую строку.","note"));
  block.append(pre);
  return block;
}

function show() {
  const page=data.pages[index];
  if (!page.pair && mode!=="codex") mode="phone";
  id("page").value=String(index);
  id("count").textContent=(index+1)+" из "+data.pages.length;
  id("previous").disabled=index===0;
  id("next").disabled=index===data.pages.length-1;
  const setChoice=(target, key, value)=>{
    if (key==="source") mode=value; else method=value;
    show();
    id(target).querySelector('[aria-pressed="true"]').focus({preventScroll:true});
  };
  const sources=id("sources");
  sources.replaceChildren();
  sources.hidden=!page.pair && !review;
  for (const [key,label] of Object.entries(names)) {
    if (!page.pair && key!=="phone" && key!=="codex") continue;
    sources.append(choice(label,key===mode,()=>setChoice("sources","source",key)));
  }
  const nav=id("methods");
  nav.replaceChildren();
  for (const key of [...methods,"all"]) {
    nav.append(choice(key==="all"?"Все локальные":data.methods[key],key===method,
      ()=>setChoice("methods","method",key)));
  }
  const message = data.separate ? "Только локально. Не публикуй этот лист или выгрузки с контактами." :
    page.sparse ? "На листе мало записей. Проверь, не приняла ли модель просвечивающие штрихи за текст." :
    !page.pair ? "Для этой страницы нет подтверждённой пары с веб-камеры. Она исключена из подсчёта." :
    "✓ — фрагмент найден, − — пропущен. "+(method==="light"?"Показан вход с коррекцией света.":
      method==="all"?"Показан цветной снимок. Для варианта «Vision · свет» использована копия с коррекцией освещения.":"Показан цветной снимок.");
  id("notice").textContent=message+(mode==="codex"?" Для чтения Codex использованы цветные страницы, увеличенные фрагменты и коррекция света.":"");
  const stage=id("stage");
  stage.replaceChildren();
  const selected=method==="all" ? methods : [method];
  stage.classList.toggle("review",mode==="codex");
  const views=mode==="both" ? ["phone","camera"] : [mode==="codex"?"phone":mode];
  for (const source of views) {
    const side=element("div","","source");
    const image=photo(page[source][selected[0]],source);
    if (mode==="both") side.append(element("h3",names[source]),image);
    else stage.append(image);
    if (mode==="codex") stage.append(output(page,"codex"));
    for (const key of selected) side.append(output(page,source,key));
    stage.append(side);
  }
  const hash="#"+page.id+"/"+method+"/"+mode;
  if (location.hash!==hash) history.replaceState(null,"",hash);
}

function highlight(pre, phrase) {
  // Preserve whitespace and punctuation exactly, even across line breaks.
  const original=pre.textContent;
  const canonical=text=>text.toLowerCase().replace(/[^a-zа-яё0-9]/g,"");
  const needle=canonical(phrase);
  const offset=canonical(original).indexOf(needle);
  if (!needle || offset<0) return;
  const positions=Array.from(original.matchAll(/[a-zа-яё0-9]/gi),m=>m.index);
  const start=positions[offset], end=positions[offset+needle.length-1]+1;
  const mark=element("mark");
  // Use a text range to keep uncertainty annotations and crossed-out words intact.
  const nodes=document.createTreeWalker(pre,NodeFilter.SHOW_TEXT);
  const range=document.createRange();
  let position=0;
  while (nodes.nextNode()) {
    const node=nodes.currentNode;
    const next=position+node.length;
    if (position<=start && start<next) range.setStart(node,start-position);
    if (position<end && end<=next) {
      range.setEnd(node,end-position);
      break;
    }
    position=next;
  }
  mark.replaceChildren(range.extractContents());
  range.insertNode(mark);
  pre.scrollTop=mark.getBoundingClientRect().top-pre.getBoundingClientRect().top-pre.clientHeight/3;
}

function fragmentTable() {
  if (!Object.keys(data.stats).length) return;
  const header=element("tr");
  const columns=review ? ["codex", ...methods] : methods;
  const title=key=>key==="codex"?"Codex":data.methods[key];
  for (const name of ["Снимок","Фрагмент",...columns.map(title)]) {
    const th=element("th",name);
    th.scope="col";
    header.append(th);
  }
  id("matrixHead").append(header);
  let total=0, phone=0, camera=0, extra=0;
  data.pages.forEach((page,p)=>{
    if (!page.pair) return;
    page.labels.forEach((term,i)=>{
      total++;
      const localHit=methods.some(k=>page.phone[k].hits[i]);
      phone+=Number(localHit);
      camera+=Number(methods.some(k=>page.camera[k].hits[i]));
      const row=element("tr");
      if (review && page.codex.certain[i] && !localHit) {
        row.classList.add("only-codex");
        extra++;
      }
      row.append(element("td",page.title),element("td",term,"tag"));
      for (const key of columns) {
        const visual=key==="codex";
        const cell=element("td");
        const b=element("button");
        const present=visual ? [page.codex.hits[i]] : [page.phone[key].hits[i],page.camera[key].hits[i]];
        const msg=present.map((v,i)=>(i?"Веб-камера":"Телефон")+(v?" ✓":" −")).join(" · ");
        b.title=title(key)+" · "+msg;
        b.setAttribute("aria-label",term+" · "+b.title);
        for (const v of present) b.append(element("span",v?"✓":"−",v?"yes":""));
        b.onclick=()=>{
          index=p;
          if (!visual) method=key;
          mode=visual?"codex":"both";
          id("fragments").open=false;
          show();
          id("controls").scrollIntoView({block:"start"});
          id("stage").querySelectorAll("pre").forEach(pre=>highlight(pre,term));
          id("notice").textContent=term+" · "+b.title;
        };
        cell.append(b);
        row.append(cell);
      }
      id("matrixRows").append(row);
    });
  });
  if (extra) {
    const filter=id("onlyNew");
    filter.hidden=false;
    const label="Показать только то, что на фото нашёл один Codex ("+extra+")";
    filter.textContent=label;
    filter.onclick=()=>{
      const active=filter.getAttribute("aria-pressed")!=="true";
      filter.setAttribute("aria-pressed",String(active));
      filter.textContent=active?"Показать все фрагменты ("+total+")":label;
      for (const row of id("matrixRows").rows) row.hidden=active && !row.classList.contains("only-codex");
    };
  }
  id("fragments").hidden=false;
  id("fragmentTitle").textContent="Сверить фрагменты · Локальные модели на телефоне нашли "+phone+" из "+total+" · На веб-камере "+camera+" из "+total;
}

function scoreTable() {
  const entries=Object.entries(data.stats);
  if (!entries.length) return;
  id("details").hidden=false;
  const total=entries[0][1].phone.n;
  const pairs=data.pages.filter(p=>p.pair && p.labels.length).length;
  id("detailsTitle").textContent="Сверка по фрагментам · "+total+" на "+pairs+" страницах";
  if (review) {
    const {codex, certain, local}=review;
    const best=Math.max(...entries.map(([,s])=>s.phone.hits));
    id("detailsTitle").textContent="Из "+total+" фрагментов на "+pairs+" стр. · Codex "+codex.hits+
      " · Лучший локальный результат "+best+" · Все локальные вместе "+local.hits;
    id("visualNote").hidden=false;
    id("visualNote").textContent="Codex читал снимки с телефона в этом диалоге. Без помеченных догадок и склеивания слов через пропуски осталось "+certain.hits+" из "+total+
      " совпадений. Страницы и разметка были знакомы по прошлой проверке. По отдельным фрагментам нельзя судить о точности всего текста. Объединение локальных ответов учитывает находку любого движка один раз.";
    for (const [name,a] of [["Codex",codex],["Все локальные вместе",local]]) {
      const row=element("tr","","visual");
      row.append(element("td",name),element("td",a.hits+" / "+a.n),element("td","—"),
        element("td",a.outsideHits+" из "+a.outside),element("td",a.longHits+" из "+a.long),element("td","—"));
      id("rows").append(row);
    }
  }
  for (const [key,values] of entries) {
    const a=values.phone, b=values.camera;
    const counts=(field,n)=>a[field]+" и "+b[field]+" из "+n;
    const row=element("tr");
    row.append(element("td",data.methods[key]),element("td",a.hits+" / "+total),
      element("td",b.hits+" / "+total),element("td",counts("outsideHits",a.outside)),
      element("td",counts("longHits",a.long)),
      element("td",(a.medianMs/1000).toFixed(2).replace(".",",")));
    id("rows").append(row);
  }
}

if (review) {
  id("codexText").hidden=false;
  id("matrixNote").hidden=false;
  id("heading").textContent="Как прочитали рукопись";
  id("intro").textContent="Выбери локальную модель, чтобы сравнить её ответ с расшифровкой Codex. Нажми на фото для увеличения. Тексты сохранены с исходными ошибками.";
}
if (data.separate) {
  id("heading").textContent="Лист с контактами";
  id("other").href="../reader/index.html";
  id("other").textContent="К остальным страницам";
}
id("other").hidden=!data.others;
data.pages.forEach((p,i)=>id("page").append(new Option(p.title,String(i))));
id("page").onchange=()=>{index=Number(id("page").value);show();};
id("previous").onclick=()=>{if(index>0){index--;show();}};
id("next").onclick=()=>{if(index<data.pages.length-1){index++;show();}};
for (const [key,label] of Object.entries(data.methods)) {
  const link=element("a",label);
  link.href="texts/"+key+".txt";
  id("downloads").append(link);
}
scoreTable();
fragmentTable();
show();
