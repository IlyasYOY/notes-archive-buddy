"use strict";

(()=>{
  const dialog=$("photoDialog");
  const whole=[[0,0],[1,0],[1,1],[0,1]];
  let file, info, serial=0, angle=0, points=[], kind="single", choosing=false, saving=false;

  function format(value) {
    kind=value;
    $("photoSingle").setAttribute("aria-pressed",String(value==="single"));
    $("photoSpread").setAttribute("aria-pressed",String(value==="spread"));
    $("preparePhoto").textContent=value==="single"?"Подготовить страницу":"Разделить разворот";
  }

  function draw(next, manual=false) {
    points=next;
    choosing=manual;
    const coords=points.map(([x,y])=>[x*1000,y*1000]);
    $("photoOutline").setAttribute("points",coords.map(p=>p.join(",")).join(" "));
    $("photoDots").setAttribute("d",coords.map(([x,y])=>"M"+x+" "+y+"h.1").join(" "));
    $("photoManual").setAttribute("aria-pressed",String(choosing));
    $("photoBounds").classList.toggle("choosing",choosing);
    $("preparePhoto").disabled=saving || points.length!==4;
    $("photoInfo").textContent=choosing ? "Нажми на угол бумаги · "+(points.length+1)+" из 4" :
      "Проверь границы и формат.";
  }

  function disable(value) {
    for (const name of ["turnPhoto","photoSingle","photoSpread","photoAuto","photoManual","photoFull"]) {
      $(name).disabled=value || (name==="photoAuto" && !info?.corners);
    }
    $("preparePhoto").disabled=value || points.length!==4;
  }

  async function preview() {
    const id=++serial;
    disable(true);
    $("photoInfo").textContent="Открываю фото на компьютере…";
    $("photoBounds").hidden=true;
    $("photoPreview").removeAttribute("src");
    try {
      const result=await api("photo",file,{"X-Rotation":angle,"X-Auto-Orient":info ? "0" : "1"});
      if (id!==serial) {
        api("photo/cancel",{photo:result.photo}).catch(()=>{});
        return;
      }
      info=result;
      angle=result.rotation ?? angle;
      $("photoPreview").src="data:image/jpeg;base64,"+result.preview;
      await $("photoPreview").decode();
      if (id!==serial) return;
      $("photoBounds").hidden=false;
      format(result.mode);
      draw(result.corners || []);
      if (result.autoTurns) {
        const rotation=["","на 90° влево","на 180°","на 90° вправо"][result.autoTurns];
        $("photoInfo").textContent="Автоповорот "+rotation+". Проверь направление текста и рамку.";
      } else if (result.autoTurns==null) {
        $("photoInfo").textContent="Проверь поворот и границы. Если видны обе страницы, выбери «Разворот».";
      }
      if (!result.corners) $("photoInfo").textContent="Границы не найдены. Укажи четыре угла или выбери «Всё фото», если в кадре только бумага.";
      disable(false);
    } catch(error) {
      if (id===serial) {closePhoto();message(readable(error),true);}
    }
  }

  $("openPhoto").onclick=()=>$("photoFile").click();
  $("photoFile").onchange=()=>{
    const photo=$("photoFile").files[0];
    $("photoFile").value="";
    if (!photo || running || busy) return;
    if (photo.size>32*1024*1024) {message("Выбери файл до 32 МБ.",true);return;}
    file=photo;
    angle=0;
    info=null;
    message();
    dialog.showModal();
    preview();
  };
  $("photoSingle").onclick=()=>format("single");
  $("photoSpread").onclick=()=>format("spread");
  $("turnPhoto").onclick=()=>{angle=(angle+90)%360;preview();};
  $("photoFull").onclick=()=>draw(whole);
  $("photoAuto").onclick=()=>draw(info.corners);
  $("photoManual").onclick=()=>draw([],true);
  $("photoBounds").onclick=event=>{
    if (!choosing || saving) return;
    const rect=$("photoBounds").getBoundingClientRect();
    const clamp=v=>Math.min(1,Math.max(0,v));
    const pt=[clamp((event.clientX-rect.left)/rect.width),clamp((event.clientY-rect.top)/rect.height)];
    draw([...points,pt],points.length<3);
  };
  $("discardPhoto").onclick=()=>closePhoto();
  dialog.oncancel=event=>{event.preventDefault(); if (!saving) closePhoto();};
  function closePhoto(){
    serial++;
    if (info) api("photo/cancel",{photo:info.photo}).catch(()=>{});
    info=file=null;
    $("photoPreview").removeAttribute("src");
    dialog.close();
  }
  $("preparePhoto").onclick=async()=>{
    if (!info || points.length!==4 || saving) return;
    saving=true;
    disable(true);
    $("discardPhoto").disabled=true;
    $("photoInfo").textContent="Выравниваю и сохраняю на компьютере…";
    try {
      const data=await api("prepare",{photo:info.photo,mode:kind,corners:points,book:$("destination").value});
      if (activeId!==data.id) {
        activeId=data.id;
        $("items").replaceChildren();
        $("path").textContent="Серия · var/sessions/"+activeId+"/";
      }
      remember(data);
      info=null;
      closePhoto();
      $("detail").textContent="Фото подготовлено на компьютере";
      message("Страниц в серии · "+data.pages+". Сканы сохранены без распознавания.");
      await library.refresh();
      library.showPages($("destination").value);
    } catch(error) {
      $("photoInfo").textContent=readable(error);
    } finally {
      saving=false;
      $("discardPhoto").disabled=false;
      disable(false);
    }
  };
  window.addEventListener("pagehide",()=>{
    if (!running) api("photo/close",{}, {},true).catch(()=>{});
  });
})();
