"use strict";

// Encoding on the page can wait several seconds for Chrome to find an idle slot
// while the tab is recording. Only one frame at a time enters this worker.
const canvas = new OffscreenCanvas(1, 1);
const ctx = canvas.getContext("2d", {alpha:false, willReadFrequently:true});
self.onmessage = async ({data:{frame, angle, w, h}}) => {
  try {
    const width = angle%180 ? h : w, height = angle%180 ? w : h;
    if (canvas.width!==width || canvas.height!==height) {
      canvas.width=width;
      canvas.height=height;
    }
    ctx.resetTransform();
    ctx.translate(width/2,height/2);
    ctx.rotate(angle*Math.PI/180);
    ctx.drawImage(frame,-w/2,-h/2,w,h);
    const blob = await canvas.convertToBlob({type:"image/jpeg",quality:.97});
    self.postMessage(blob);
  } catch {
    self.postMessage(null);
  } finally {
    frame.close();
  }
};
