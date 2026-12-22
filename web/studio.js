"use strict";

const $ = id => document.getElementById(id);
const key = document.querySelector('meta[name="margin-key"]').content;
const client = crypto.randomUUID();
const video = $("video");
const canvas = document.createElement("canvas");
let encoder;
let canEncode = typeof Worker !== "undefined" && typeof OffscreenCanvas !== "undefined" && typeof VideoFrame !== "undefined";
const ctx = canvas.getContext("2d", {alpha:false, willReadFrequently:true});
const labels = {cover:"Обложка", spread:"Разворот", single:"Страница"};
const target = {auto:"Покажи страницу или разворот",cover:"Помести обложку целиком в кадр", spread:"Помести разворот целиком в кадр",
                single:"Помести страницу целиком в кадр"};
const errors = {
  NotAllowedError: "Доступ закрыт. Разреши камеру для этой страницы в браузере и в настройках конфиденциальности macOS.",
  NotFoundError: "Камеры нет в списке устройств. Подключи её и повтори попытку.",
  NotReadableError: "Не удалось начать съёмку. Проверь, свободна ли камера.",
  OverconstrainedError: "Камера не поддерживает выбранный режим. Выбери другой источник.",
  AbortError: "Браузер прервал подключение камеры.",
};
let stream = null, mode = "auto", rotation = 0, running = false, busy = false;
let watchdog, lastFrame = 0;
let activeId, timer, nextVideoFrame, pending, recording, recordTimer, recordDone, corners, picking = false;
let action = null, selected = "", recentMode, savedCount = 0, failures = 0;
let previewURL = null, imageVersion = 0, currentView = null;

async function api(command, payload = {}, headers = {}, keepalive = false) {
  const body = payload instanceof Blob ? payload : JSON.stringify(payload);
  const response = await fetch("/api/" + command, {
    method:"POST", body, keepalive, cache:"no-store", credentials:"omit",
    headers:{"X-Margin":key, "X-Client":client, ...headers},
    signal: keepalive ? undefined : AbortSignal.timeout(command === "model/confirm" ? 190000 :
      ["settings","key-status"].includes(command) ? 65000 : command === "read" ? 125000 : ["photo","prepare","layout"].includes(command) ? 55000 :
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
  $("retake").disabled = !running || !savedCount || (mode!=="auto" && recentMode!==mode) || picking || Boolean(action);
  $("snap").disabled = !running || picking || Boolean(action);
  $("cornersButton").setAttribute("aria-pressed", String(Boolean(corners)));
  $("cornersButton").disabled = Boolean(recording);
  $("rotate").disabled = Boolean(recording) || picking;
  $("clip").disabled = picking || !window.MediaRecorder || Boolean(recordDone && !recording);
  for (const button of document.querySelectorAll("[data-mode]")) button.disabled=Boolean(recording);
  $("stage").classList.toggle("active",running);
  $("feed").classList.toggle("pick",picking);
  $("start").disabled = busy;
  $("openPhoto").disabled=busy || running;
  $("start").querySelector("span").textContent = busy ? "Подключаю…" : "Включить камеру";
  $("source").disabled = busy || Boolean(recording);
  $("tools").hidden = $("feed").hidden = $("live").hidden = $("hint").hidden = !running;
  $("rest").hidden = running;
  if (!running) $("progress").hidden = true;
  if (window.archiveReady) library.lock();
}

function showMode(next) {
  mode = next;
  for (const button of document.querySelectorAll("[data-mode]"))
    button.setAttribute("aria-pressed",String(button.dataset.mode === next));
  $("lead").textContent = target[mode];
  $("sub").textContent = mode==="cover" ? "Если на обложке мало деталей, нажми «Снять»." :
      "Оставь немного места вокруг краёв бумаги.";
  $("emptyHint").textContent = $("auto").checked
    ? "Удерживай тетрадь неподвижно до отметки о сохранении, затем листай дальше."
    : "Нажми «Снять» или пробел, когда захочешь сохранить кадр.";
  clearCorners();
  if (running) hint(target[next]);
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

function clearCorners() {
  corners = null;
  picking = false;
  $("dots").setAttribute("d","");
  $("quad").setAttribute("points","");
  controls();
}

function release() {
  clearTimeout(timer);
  clearInterval(watchdog);
  if (nextVideoFrame != null) video.cancelVideoFrameCallback?.(nextVideoFrame);
  if (stream) stream.getTracks().forEach(track => track.stop());
  video.srcObject = null;
  stream = null;
  running = false;
  action = null;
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
    if (document.hidden) throw new Error("Вернись в окно захвата и включи камеру заново.");
    const track = stream.getVideoTracks()[0];
    track.addEventListener("ended",()=>{ if (running) finish("Камера отключена. Проверь кабель или выбери другой источник."); });
    const props = track.getSettings();
    selected = props.deviceId || selected;
    video.srcObject = stream;
    await video.play();
    if (video.videoWidth*video.videoHeight > 12600000)
      throw new Error("Выбери источник с разрешением до 4K.");
    const info = await api("start",{...props,label:track.label,rotation,book:$("destination").value});
    if (document.hidden || track.readyState !== "live") throw new Error("Камера недоступна. Попробуй ещё раз.");
    activeId = info.id;
    $("items").replaceChildren();
    $("path").textContent = "Серия · var/sessions/"+activeId+"/";
    $("detail").textContent = "Пробел — снять вручную";
    $("empty").hidden = false;
    $("count").textContent = $("nPages").textContent = "0";
    recentMode = null;
    savedCount = failures = 0;
    running = true;
    clearCorners();
    layout();
    hint(target[mode]);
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
    const note = summary.review ? " Проверь кадры с пометкой о пересъёмке." : "";
    $("lead").textContent = "Серия завершена";
    library.refresh();
    $("sub").textContent = "Кадров "+summary.captures+" · страниц "+summary.pages+" · видео "+summary.clips;
    $("detail").textContent = "Камера выключена";
    if (summary.warnings) {
      message((problem ? problem+" " : "")+"Проверь последовательность. Были нечёткие или неполные кадры. "+note,true);
    } else message(problem || (summary.captures ? "Серия сохранена на диске."+note : "Камера выключена."),Boolean(problem || note));
  } catch (error) {
    message(readable(error),true);
  } finally {
    busy = false;
    controls();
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

function captureTile(shot,session,side,number,access=null) {
  const button=document.createElement("button");
  button.className="shot"+(shot.review?" warn":"");
  const img=document.createElement("img");
  img.alt="";
  const title=document.createElement("span");
  title.textContent=side?"Страница "+number:labels[shot.mode];
  const small=document.createElement("small");
  small.textContent=shot.review?"Проверь кадр":side?"Не распознано":"Сохранено";
  if(side) small.dataset.pageKey=[session,shot.id,side].join("/");
  title.append(small);
  button.append(img,title);
  button.onclick=()=>inspect(shot,session,side,access);
  return button;
}

// Local edits can change the number of pages even after capture has ended.
function syncCapture({frames,access}) {
  if (running || busy || !activeId) return;
  let count=0;
  for (const frame of frames) {
    if (frame.session!==activeId) continue;
    const row=$("shot"+frame.id);
    if (!row) continue;
    const sides=Object.keys(frame.pages);
    if (frame.version && row.dataset.version!==frame.version) {
      row.dataset.version=frame.version;
      row.replaceChildren(...sides.map((side,i)=>{
        const button=captureTile(frame,activeId,side,count+i+1,access);
        const img=button.querySelector("img");
        api("image",{session:activeId,id:frame.id,access,version:frame.version,view:side+"-thumb"})
          .then(blob=>{
            if (!img.isConnected) return;
            const url=URL.createObjectURL(blob);
            img.onload=img.onerror=()=>URL.revokeObjectURL(url);
            img.src=url;
          }).catch(()=>{img.alt="Нет миниатюры";});
        return button;
      }));
    }
    if (sides.length) {
      for (const [i,button] of [...row.querySelectorAll(".shot")].entries()) {
        button.hidden=Boolean(frame.pages[sides[i]]?.trashed);
        if(!button.hidden) button.querySelector("span").firstChild.textContent="Страница "+(++count);
      }
    }
  }
  $("nPages").textContent=count;
}

function remember(data) {
  const shot = data.item;
  if (shot.mode!=="cover" && !Object.keys(data.thumbnails).length) return;
  if (shot.replaces) $("shot"+shot.replaces)?.remove();
  const row=document.createElement("div");
  row.id="shot"+shot.id;
  const entries=Object.entries(data.thumbnails);
  if(!entries.length) entries.push(["",data.thumbnail]);
  entries.forEach(([side,src],i)=>{
    const button=captureTile(shot,data.id,side,data.pages-entries.length+i+1);
    button.querySelector("img").src="data:image/jpeg;base64,"+src;
    row.append(button);
  });
  $("items").prepend(row);
  $("items").scrollTop = 0;
  $("empty").hidden = true;
  savedCount = data.captures;
  $("count").textContent = savedCount;
  $("nPages").textContent = data.pages;
  recentMode = shot.mode;
  $("browse").dataset.book=$("destination").value;
  controls();
}

async function sendFrame() {
  const frameAngle = rotation, frameMode = mode;
  const blob = await jpeg();
  if (!running || !blob || picking || frameAngle!==rotation || frameMode!==mode) return;
  const request = action || ($("auto").checked ? "auto" : "preview");
  const opts = {"X-Mode":mode,"X-Action":request,"X-Rotation":String(rotation)};
  if (corners) opts["X-Corners"]=JSON.stringify(corners);
  action = null;
  const result = await api("frame",blob,opts);
  failures=0;
  if (result.item) {
    remember(result);
    if (result.item.mode==="cover" && mode==="cover" && request!=="retake" && !recording) {
      showMode("auto");
      hint("Обложка сохранена. Раскрой тетрадь","ok");
      message("Включено автоопределение формата. Для пересъёмки обложки выбери её снова.");
    }
  }
  if (!running || picking || mode!==opts["X-Mode"]) return;
  if (!result.item && ["manual","retake"].includes(request)) {
    message(result.status==="repeat"?result.hint:"Кадр не сохранён. "+result.hint,true);
  } else if (result.item) message();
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
  if (!picking && !$("inspect").open && video.readyState>=2) {
    pending = sendFrame().catch(err=>{
      failures++;
      message(readable(err),true);
      action = null;
    });
    await pending;
    controls();
    if (failures && corners) clearCorners();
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
  const part=side?"Страница":"";
  $("caption").textContent=part ? (shot.number?"Страница "+shot.number:"Страница") : labels[shot.mode];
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
        $("noPage").textContent=part ? "" :
          shot.mode==="cover" ? "Обложка сохранена на компьютере." :
          "Разворот сохранён. Для распознавания выбери одну страницу в разделе «Страницы».";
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
$("auto").onchange=()=>showMode(mode);
$("snap").onclick=()=>{action="manual"; controls();};
$("retake").onclick=()=>{action="retake"; controls();};
$("rotate").onclick=()=>{rotation=(rotation+90)%360;clearCorners();layout();};
$("clip").onclick=()=>recording?stopClip():startClip();
$("cornersButton").onclick=()=>{
  if (corners) {clearCorners(); message(); return;}
  corners=[];
  picking=true;
  $("quad").setAttribute("points","");
  hint("Отметь четыре угла бумаги · 0 из 4");
  controls();
};
$("feed").addEventListener("click",event=>{
  if (!picking) return;
  const box=$("guide").getBoundingClientRect();
  const x=(event.clientX-box.left)/box.width,y=(event.clientY-box.top)/box.height;
  if (Math.min(x,y)<0 || Math.max(x,y)>1) return;
  corners.push([x,y]);
  $("dots").setAttribute("d",corners.map(([a,b])=>"M"+(a*1000)+" "+(b*1000)+"h1").join(" "));
  hint("Отметь четыре угла бумаги · "+corners.length+" из 4");
  if (corners.length===4) {picking=false;controls();message("Углы закреплены. Перед перемещением тетради сбрось их кнопкой «Углы».");}
});
$("source").onchange=async()=>{
  selected=$("source").value;
  if (running) await finish("Источник изменён. Нажми «Включить камеру», чтобы начать новую серию.");
};
for (const button of document.querySelectorAll("[data-mode]")) button.onclick=()=>showMode(button.dataset.mode);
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
document.addEventListener("keydown",event=>{
  if (event.code==="Escape" && corners && !$("inspect").open) {clearCorners(); message();}
  if (event.code==="Space" && !event.repeat && running && !$("inspect").open &&
      !["BUTTON","SELECT","INPUT"].includes(event.target.tagName)) {
    event.preventDefault();
    $("snap").click();
  }
});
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
