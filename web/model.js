"use strict";

// Both actions require an explicit click. Never queue work on archive load.
const modelFlow = (() => {
  let file, revision, serial=0;
  const pending=new Map();

  function reset() {
    serial++;
    file=null;
    $("online").hidden=true;
    $("recognized").hidden=true;
    $("noPage").hidden=false;
    $("modelStatus").hidden=true;
    $("readingProgress").hidden=true;
    $("recognize").hidden=false;
    $("recognize").disabled=false;
    $("reading").scrollTop=0;
    $("transcript").textContent="";
    $("copyText").textContent="Копировать Markdown";
  }
  function show(record) {
    library.metadata(record);
    const done=record && !record.incomplete;
    $("scanState").textContent=done ? (record.text?"Распознано":"Текста нет") :
      record?"Распознано частично":"Не распознано";
    $("transcript").textContent=record?.text||"";
    $("recognized").hidden=$("copyText").hidden=!record?.text;
    $("recognize").hidden=Boolean(done);
    $("recognize").textContent=record?"Повторить":"Распознать";
    if (record?.unsaved) error("Не удалось сохранить результат. Скопируй текст.");
  }
  function error(message){
    $("modelStatus").hidden=false;
    $("modelStatus").textContent=message;
  }
  const pageKey=view=>[view.session,view.id,view.view].join("/");
  async function page(image) {
    const id=serial;
    const key=pageKey(currentView);
    const history=await api("history",currentView);
    if(id!==serial) return;
    file=image;
    revision=history.revision;
    $("noPage").hidden=true;
    $("online").hidden=false;
    const records=history.records;
    show(records.find(r=>!r.incomplete && r.text)||records.find(r=>!r.incomplete)||records[0]);
    if (pending.has(key)) await watch(pending.get(key),id);
  }
  async function batchPage(frame,side,access,settingsRevision,stopped){
    if (pending.size) throw new Error("Дождись завершения распознавания.");
    const view={session:frame.session,id:frame.id,version:frame.version,access,batch:true,
      view:frame.pages[side].scan?side+"-scan":side};
    const image=await api("image",view);
    return recognize(image,view,serial,settingsRevision,stopped);
  }
  async function recognize(image,view,id,settingsRevision,stopped=()=>false) {
    const hash=await crypto.subtle.digest("SHA-256",await image.arrayBuffer());
    if(id!==serial || stopped()) return;
    const sha256=Array.from(new Uint8Array(hash),x=>x.toString(16).padStart(2,"0")).join("");
    const request={...view,sha256,revision:settingsRevision};
    const offer=await api("model/preview",request);
    if(offer.result) return offer.result;
    if(id!==serial || stopped()) {
      await api("model/cancel",{ticket:offer.ticket});
      return;
    }
    return api("model/confirm",{...request,ticket:offer.ticket});
  }
  async function watch(job,id) {
    $("scanState").textContent="Распознаю…";
    $("modelStatus").hidden=true;
    $("recognize").disabled=true;
    $("readingProgress").hidden=false;
    try {
      const record=await job;
      if(id===serial && record) show(record);
    } catch(ex) {
      if(id===serial) {
        $("scanState").textContent="Распознавание не завершено";
        error(["TypeError","TimeoutError"].includes(ex.name) ?
          "Нет ответа. Проверь расход в OpenAI перед повтором." : readable(ex));
      }
    } finally {
      if(id===serial){
        $("recognize").disabled=false;
        $("readingProgress").hidden=true;
      }
    }
  }
  $("recognize").onclick=()=>{
    if(!file || !currentView || $("recognize").disabled) return;
    const key=pageKey(currentView);
    if(pending.has(key)) return;
    const job=recognize(file,currentView,serial,revision).finally(()=>{
      pending.delete(key);
      if (!running) library.refresh();
    });
    pending.set(key,job);
    watch(job,serial);
  };
  $("copyText").onclick=async()=>{
    const node=$("transcript"), version=imageVersion;
    try {
      await navigator.clipboard.writeText(node.textContent);
      if (version===imageVersion) $("copyText").textContent="Скопировано";
    } catch {
      if (version!==imageVersion) return;
      const range=document.createRange();
      range.selectNodeContents(node);
      window.getSelection().removeAllRanges();
      window.getSelection().addRange(range);
      $("copyText").textContent="Выделено · ⌘C / Ctrl+C";
    }
    setTimeout(()=>{$("copyText").textContent="Копировать Markdown";},2200);
  };
  return {page,reset,batchPage,updateRevision:value=>{revision=value;}};
})();
