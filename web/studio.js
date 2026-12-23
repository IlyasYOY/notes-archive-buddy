"use strict";

const $ = id => document.getElementById(id);
const key = document.querySelector('meta[name="margin-key"]').content;
const client = crypto.randomUUID();
const video = $("video");
const canvas = document.createElement("canvas");
let encoder;
let canEncode = typeof Worker !== "undefined" && typeof OffscreenCanvas !== "undefined" && typeof VideoFrame !== "undefined";
const ctx = canvas.getContext("2d", {alpha:false, willReadFrequently:true});
const mode="auto", rotation=0;
const leafTitle=number=>number ? "Страница "+number : "Лист";
const errors = {
  NotAllowedError: "Доступ закрыт. Разреши камеру для этой страницы в браузере и в настройках конфиденциальности macOS.",
  NotFoundError: "Камеры нет в списке устройств. Подключи её и повтори попытку.",
  NotReadableError: "Не удалось начать съёмку. Проверь, свободна ли камера.",
  OverconstrainedError: "Камера не поддерживает выбранный режим. Выбери другой источник.",
  AbortError: "Браузер прервал подключение камеры.",
};
let stream = null, running = false, busy = false;
let watchdog, lastFrame = 0;
let activeId, timer, nextVideoFrame, pending, recording, recordTimer, recordDone;
let selected = "", savedCount = 0, failures = 0;
let previewURL = null, imageVersion = 0, currentView = null;

async function api(command, payload = {}, headers = {}, keepalive = false) {
  const body = payload instanceof Blob ? payload : JSON.stringify(payload);
  const response = await fetch("/api/" + command, {
    method:"POST", body, keepalive, cache:"no-store", credentials:"omit",
    headers:{"X-Margin":key, "X-Client":client, ...headers},
    signal: keepalive ? undefined : AbortSignal.timeout(command === "model/confirm" ? 190000 :
      ["settings","key-status"].includes(command) ? 65000 : command === "read" ? 125000 : ["photo","prepare","layout","preview-layout","previous"].includes(command) ? 55000 :
      command === "clip" ? 30000 : 12000),
  });
  if (!response.ok) {
    let msg;
    try { msg = (await response.json()).error; } catch { /* network error */ }
    throw new Error(msg || "Не удалось сохранить данные. Проверь локальный сервер.");
  }
  return command === "image" ? response.blob() : response.json();
}

function message(text = "", warning = false) {
  $("message").hidden = !text;
  $("message").classList.toggle("warn", warning);
  $("message").textContent = text;
}

function hint(text, kind = "") {
  $("hint").textContent = text;
  $("hint").className = kind;
}

function readable(error) {
  if (errors[error.name]) return errors[error.name];
  if (["TypeError","TimeoutError"].includes(error.name))
    return "Нет ответа от Notes Archive Buddy. Проверь, что локальный сервер работает.";
  return error.message;
}

async function devices() {
  if (!navigator.mediaDevices?.enumerateDevices) return;
  const list = (await navigator.mediaDevices.enumerateDevices()).filter(d => d.kind === "videoinput" && d.deviceId);
  const options = [new Option("Камера по умолчанию","")];
  for (const [i,d] of list.entries()) options.push(new Option(d.label?.split("/").at(-1) || "Камера "+(i+1),d.deviceId));
  $("source").replaceChildren(...options);
  if (selected && list.some(d => d.deviceId === selected)) $("source").value = selected;
}

function controls() {
  $("clip").disabled = !window.MediaRecorder || Boolean(recordDone && !recording);
  $("stage").classList.toggle("active",running);
  $("start").disabled = busy;
  $("openPhoto").disabled=busy || running;
  $("start").querySelector("span").textContent = busy ? "Подключаю…" : "Включить камеру";
  $("source").disabled = busy || Boolean(recording);
  $("tools").hidden = $("feed").hidden = $("live").hidden = $("hint").hidden = !running;
  $("rest").hidden = running;
  if (!running) $("progress").hidden = true;
  if (window.archiveReady) library.lock();
}

function layout() {
  if (!running || !video.videoWidth) return;
  const swapped = rotation % 180 !== 0;
  const w = swapped ? video.videoHeight : video.videoWidth;
  const h = swapped ? video.videoWidth : video.videoHeight;
  const panel = $("feed");
  const scale = Math.min(panel.clientWidth/w,panel.clientHeight/h);
  Object.assign(video.style, {width:video.videoWidth*scale+"px",height:video.videoHeight*scale+"px",
    left:(panel.clientWidth-video.videoWidth*scale)/2+"px",top:(panel.clientHeight-video.videoHeight*scale)/2+"px",
    transform:"rotate("+rotation+"deg)"});
  Object.assign($("guide").style, {width:w*scale+"px",height:h*scale+"px",
    left:(panel.clientWidth-w*scale)/2+"px",top:(panel.clientHeight-h*scale)/2+"px"});
  $("size").textContent = w+" × "+h;
}

function release() {
  clearTimeout(timer);
  clearInterval(watchdog);
  if (nextVideoFrame != null) video.cancelVideoFrameCallback?.(nextVideoFrame);
  if (stream) stream.getTracks().forEach(track => track.stop());
  video.srcObject = null;
  stream = null;
  running = false;
}

async function start() {
  if (busy || running) return;
  busy = true;
  let reserved = false;
  controls();
  message();
  try {
    if (!navigator.mediaDevices?.getUserMedia) throw new Error("Открой локальный адрес в Safari или Chrome.");
    await api("reserve");
    reserved = true;
    const options = {width:{ideal:3840},height:{ideal:2160},frameRate:{ideal:30}};
    if (selected) options.deviceId = {exact:selected};
    stream = await navigator.mediaDevices.getUserMedia({video:options,audio:false});
    if (document.hidden) throw new Error("Вернись в окно сканирования и включи камеру заново.");
    const track = stream.getVideoTracks()[0];
    track.addEventListener("ended",()=>{ if (running) finish("Камера отключена. Проверь кабель или выбери другой источник."); });
    const props = track.getSettings();
    selected = props.deviceId || selected;
    video.srcObject = stream;
    await video.play();
    if (video.videoWidth*video.videoHeight > 12600000)
      throw new Error("Выбери источник с разрешением до 4K.");
    const info = await api("start",{...props,label:track.label,rotation});
    if (document.hidden || track.readyState !== "live") throw new Error("Камера недоступна. Попробуй ещё раз.");
    activeId = info.id;
    $("items").replaceChildren();
    $("empty").hidden = false;
    savedCount = failures = 0;
    running = true;
    $("quad").setAttribute("points","");
    $("nPages").parentElement.hidden=true;
    controls();
    layout();
    hint("Покажи лист целиком");
    devices().catch(()=>{});
    lastFrame=performance.now();
    watchdog=setInterval(()=>{
      const age=performance.now()-lastFrame;
      if (!running || document.hidden) return;
      if (age>12000) finish("Камера перестала передавать кадры. Проверь подключение и включи её снова.");
      else if (age>3500) hint("Жду новый кадр от камеры…","warn");
    },1000);
    loop();
  } catch (error) {
    release();
    if (reserved) await api("end").catch(()=>{});
    message(readable(error),true);
  } finally {
    busy = false;
    controls();
  }
}

async function finish(problem = "") {
  if (!running || busy) return;
  busy = true;
  const waitClip = recording ? stopClip() : recordDone;
  release();
  controls();
  try {
    await pending;
    encoder?.terminate();
    encoder=null;
    canvas.width=canvas.height=1;
    await waitClip;
    const summary = await api("end");
    $("lead").textContent = "Сканирование завершено";
    $("sub").textContent = summary.pages ? "Добавлено в стопку · "+summary.pages : "Камера выключена";
    message(problem, Boolean(problem));
  } catch (error) {
    message(readable(error),true);
  } finally {
    busy = false;
    controls();
    await library.refresh();
  }
}

async function jpeg() {
  const w = video.videoWidth, h = video.videoHeight;
  if (canEncode) {
    try {
      encoder ??= new Worker("/encoder.js");
      return await new Promise((resolve,reject)=>{
        const deadline=setTimeout(reject,3000);
        encoder.onmessage=({data})=>{
          clearTimeout(deadline);
          if (data instanceof Blob) resolve(data);
          else reject();
        };
        encoder.onerror=()=>{clearTimeout(deadline);reject();};
        const frame=new VideoFrame(video);
        try { encoder.postMessage({frame,angle:rotation,w,h},[frame]); }
        catch(error) {frame.close();clearTimeout(deadline);reject(error);}
      });
    } catch {
      encoder?.terminate();
      encoder=null;
      canEncode=false;
      if (!running) return null;
    }
  }
  const width = rotation%180 ? h : w, height = rotation%180 ? w : h;
  if (canvas.width!==width || canvas.height!==height) {
    canvas.width = width;
    canvas.height = height;
  }
  ctx.resetTransform();
  ctx.translate(canvas.width/2,canvas.height/2);
  ctx.rotate(rotation*Math.PI/180);
  ctx.drawImage(video,-w/2,-h/2);
  return new Promise((resolve,reject)=>canvas.toBlob(
    b=>b ? resolve(b) : reject(new Error("Не удалось получить кадр.")),"image/jpeg",.97));
}

function captureTile(shot,session,side,access=null) {
  const button=document.createElement("button");
  button.className="shot"+(shot.review?" warn":"");
  const img=document.createElement("img");
  img.alt="";
  const title=document.createElement("span");
  title.textContent=leafTitle(shot.pages[side]?.number);
  const small=document.createElement("small");
  small.textContent=({done:"Распознано",partial:"Частично",empty:"Текста нет"})[shot.pages[side]?.status] || "Не распознано";
  title.append(small);
  button.append(img,title);
  button.disabled=!access;
  button.onclick=()=>inspect(shot,session,side,access);
  return button;
}

function captured(count){
  $("empty").hidden=Boolean(count);
  $("nPages").parentElement.hidden=!count;
  $("nPages").textContent=count;
  savedCount=count;
}

function syncCapture({frames,access}) {
  if (running || busy || !activeId) return;
  let count=0;
  $("items").replaceChildren();
  for (const frame of frames) {
    if (frame.session!==activeId) continue;
    const row=document.createElement("div");
    for(const [side,page] of Object.entries(frame.pages)){
      if(page.trashed || page.cover || page.book!=="inbox") continue;
      const button=captureTile(frame,activeId,side,access);
      const img=button.querySelector("img");
      api("image",{session:activeId,id:frame.id,access,version:frame.version,view:page.thumb?side+"-thumb":"preview"})
        .then(blob=>{
          if (!img.isConnected) return;
          const url=URL.createObjectURL(blob);
          img.onload=img.onerror=()=>URL.revokeObjectURL(url);
          img.src=url;
        }).catch(()=>{img.alt="Нет миниатюры";});
      row.append(button);
      count++;
    }
    if(row.childElementCount) $("items").prepend(row);
  }
  captured(count);
}

function remember(data) {
  const row=document.createElement("div");
  for(const [side,src] of Object.entries(data.thumbnails)){
    const button=captureTile(data.item,data.id,side);
    button.querySelector("img").src="data:image/jpeg;base64,"+src;
    row.append(button);
  }
  if(!row.childElementCount) return;
  $("items").prepend(row);
  $("items").scrollTop = 0;
  captured(data.pages);
  controls();
}

async function sendFrame() {
  const blob = await jpeg();
  if (!running || !blob) return;
  const result = await api("frame",blob);
  failures=0;
  if (result.item) {
    remember(result);
    message();
  }
  if (!running) return;
  const ok = ["duplicate","saved"].includes(result.status);
  const blocked = ["edges","small","partial","clipped","hand","dark","blur","review","plain"].includes(result.status);
  $("quad").setAttribute("points",(result.outline||[]).map(p=>p.map(v=>v*1000).join(",")).join(" "));
  $("quad").classList.toggle("blocked",blocked);
  $("progress").value = result.progress;
  $("progress").hidden = result.status!=="hold";
  hint(result.hint,ok?"ok":blocked?"warn":"");
}

async function loop() {
  if (!running) return;
  const started = performance.now();
  lastFrame = started;
  if (!$("inspect").open && video.readyState>=2) {
    pending = sendFrame().catch(err=>{
      failures++;
      message(readable(err),true);
    });
    await pending;
    controls();
    if (failures>=3) { finish("Нет связи с Notes Archive Buddy. Проверь локальный сервер."); return; }
  }
  if (!running) return;
  if (video.requestVideoFrameCallback) {
    const next = now => {
      if (!running) return;
      if (now-started>=150) loop();
      else nextVideoFrame=video.requestVideoFrameCallback(next);
    };
    nextVideoFrame=video.requestVideoFrameCallback(next);
  } else {
    timer=setTimeout(loop,Math.max(16,160-(performance.now()-started)));
  }
}

async function inspect(shot,session,side="",access=null) {
  library.organize(shot,session,access,side);
  if(!side && shot.pages.single) side="single";
  const part=Boolean(side);
  $("caption").textContent=leafTitle(shot.pages[side]?.number);
  $("views").replaceChildren();
  $("inspect").showModal();
  const views={original:"Оригинал"};
  if(shot.corrected || part) views.corrected="Выровненный кадр";
  for (const [view,title] of Object.entries(views)) {
    const button = document.createElement("button");
    button.textContent=title;
    button.dataset.view=view;
    button.onclick=async()=>{
      const version=++imageVersion;
      $("recognized").hidden=true;
      for (const el of $("views").querySelectorAll("[data-view]")) el.setAttribute("aria-pressed",String(el===button));
      currentView=null;
      modelFlow.reset();
      $("copyText").hidden=true;
      try {
        const isPage=part && view==="corrected";
        const variant=isPage ? (shot.pages[side].scan===false ? side : side+"-scan") : view;
        $("noPage").textContent="";
        const image=await api("image",{session,id:shot.id,view:variant,access,version:shot.version});
        if (version!==imageVersion) return;
        currentView={session,id:shot.id,view:variant,access,version:shot.version};

        if (previewURL) URL.revokeObjectURL(previewURL);
        $("large").classList.remove("large");
        $("large").src=previewURL=URL.createObjectURL(image);
        await $("large").decode();
        if (version!==imageVersion) return;
        if (isPage) await modelFlow.page(image);
      } catch(error) { if (version===imageVersion) { closeInspect(); library.note(readable(error)); } }
    };
    $("views").append(button);
  }
  $("views").lastElementChild.click();
}

function startClip() {
  if (!running || recording || recordDone) return;
  try {
    const mimeType=["video/mp4;codecs=avc1.42E028","video/mp4","video/webm;codecs=vp8"].find(x=>MediaRecorder.isTypeSupported(x));
    if (!mimeType) throw new Error("Браузер не поддерживает запись WebM или MP4.");
    const recorder=new MediaRecorder(stream,{mimeType,videoBitsPerSecond:8000000});
    const clipSettings={"X-Mode":mode,"X-Rotation":String(rotation)};
    const chunks=[];
    let elapsed=0;
    recorder.ondataavailable=e=>{if (e.data.size) chunks.push(e.data);};
    recorder.start(1000);
    recordDone=new Promise(resolve=>{
      recorder.onstop=async()=>{
        clearInterval(recordTimer);
        recording=null;
        $("clip").classList.remove("active");
        $("clip").querySelector("span").textContent="Видео";
        try {
          const file=new Blob(chunks,{type:mimeType});
          if (file.size===0 || file.size>48*1024*1024) throw new Error("Не удалось сохранить ролик. Попробуй более короткую запись.");
          const r=await api("clip",file,clipSettings);
          message("Ролик сохранён · "+r.clips);
        } catch(error) {
          message(readable(error),true);
        } finally {
          recordDone=null;
          controls();
          resolve();
        }
      };
    });
    recording=recorder;
    $("clip").classList.add("active");
    $("clip").querySelector("span").textContent="Стоп · 0 с";
    recordTimer=setInterval(()=>{
      $("clip").querySelector("span").textContent="Стоп · "+(++elapsed)+" с";
      if (elapsed>=20) stopClip();
    },1000);
    controls();
  } catch(error) {message(readable(error),true);}
}

function stopClip() {
  if (recording?.state==="recording") recording.stop();
  return recordDone;
}

$("start").onclick=start;
$("finish").onclick=()=>finish();
$("clip").onclick=()=>recording?stopClip():startClip();
$("source").onchange=async()=>{
  selected=$("source").value;
  if (running) await finish("Источник изменён. Нажми «Включить камеру», чтобы продолжить.");
};
$("large").onclick=()=>$("large").classList.toggle("large");
$("close").onclick=closeInspect;
$("inspect").oncancel=event=>{event.preventDefault(); closeInspect();};
function closeInspect() {
  imageVersion++;
  modelFlow.reset();
  currentView=null;
  $("transcript").textContent="";

  if (previewURL) URL.revokeObjectURL(previewURL);
  previewURL=null;
  $("large").removeAttribute("src");
  $("inspect").close();
  if (!running) library.refresh();
}
document.addEventListener("visibilitychange",()=>{if (document.hidden && running) finish();});
window.addEventListener("pagehide",()=>{
  if (running) {
    release();
    api("end",{}, {},true).catch(()=>{});
  }
});
navigator.mediaDevices?.addEventListener("devicechange",()=>devices().catch(()=>{}));
new ResizeObserver(layout).observe($("stage"));
video.addEventListener("resize",layout);
devices().catch(()=>{});
controls();
