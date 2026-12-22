"""Exercise getUserMedia in an isolated browser with a synthetic MJPEG instead of hardware."""

from __future__ import annotations

import argparse
import os
import re
import threading

import cv2 as cv
from playwright.sync_api import expect, sync_playwright

from margin.capture import replay
from margin.files import ROOT, VAR, atomic_write, dump, load, private_dir
from margin.server import CaptureServer
from margin.vision import fingerprint, same_print


def fake_camera(path, source):
    video = cv.VideoCapture(str(source))
    if not video.isOpened():
        raise RuntimeError(
            "Сначала подготовь тестовое видео через make fixtures или make projected"
        )
    fps = video.get(cv.CAP_PROP_FPS)
    with path.open("wb") as out:
        i = 0
        if path.suffix == ".y4m":
            width, height = (
                int(video.get(cv.CAP_PROP_FRAME_WIDTH)),
                int(video.get(cv.CAP_PROP_FRAME_HEIGHT)),
            )
            out.write(f"YUV4MPEG2 W{width} H{height} F{int(fps)}:1 Ip A1:1 C420jpeg\n".encode())
        while True:
            ok, frame = video.read()
            if not ok:
                break
            if path.suffix == ".y4m":
                out.write(b"FRAME\n")
                out.write(cv.cvtColor(frame, cv.COLOR_BGR2YUV_I420).tobytes())
                continue
            jpg = cv.imencode(
                ".jpg", frame, [cv.IMWRITE_JPEG_QUALITY, 82 if "handwriting" in path.name else 93]
            )[1].tobytes()
            out.write(jpg * (round((i + 1) * 30 / fps) - round(i * 30 / fps)))
            i += 1
    video.release()
    assert path.stat().st_size > 100_000


def export_demo(stored, folder, recovered, clip):
    """Publish only the verified virtual HWR200 test to the local, ignored report."""
    assert folder.parent == VAR / "browser-test"
    assert recovered.path.parent == VAR / "from-browser"
    assert stored["pages"] == 10 and recovered.summary()["pages"] == 10
    source = VAR / "projected"
    labels = load(source / "truth.json")
    expected = [r for r in load(source / "inputs.json") if r["source"] == "HWR200"]
    assert len(expected) == 10
    demo = VAR / "demo"
    rows, truth = [], {}
    for mode, base, items in (
        ("browser", folder, stored["items"]),
        ("replay", recovered.path, recovered.active),
    ):
        observed = [
            base / item["id"] / item["pages"][side] for item in items for side in ("left", "right")
        ]
        for image, ref in zip(observed, expected, strict=True):
            assert same_print(
                fingerprint(cv.imread(str(image))), fingerprint(cv.imread(str(VAR / ref["path"])))
            ), ref["id"]
            key = mode + "-" + ref["id"]
            target = demo / (key + ".png")
            atomic_write(target, image.read_bytes())
            rows.append({**ref, "id": key, "path": str(target.relative_to(VAR)), "variant": mode})
            truth[key] = labels[ref["id"]]
    item = stored["items"][0]
    atomic_write(demo / "poster.jpg", (folder / item["id"] / item["original"]).read_bytes())
    target = demo / ("turns" + clip.suffix)
    atomic_write(target, clip.read_bytes())
    dump(demo / "inputs.json", rows)
    dump(demo / "truth.json", truth)
    dump(
        demo / "clip.json",
        {
            "file": target.name,
            "frames": stored["frames"],
            "matched": len(expected),
            **{k: stored["settings"][k] for k in ("width", "height", "frameRate")},
        },
    )
    print("Все 10 страниц HWR200 в браузере и повторе совпали с ожидаемыми по рисунку и порядку.")


def main(handwriting=False, native_rate=False):
    os.umask(0o077)
    out = private_dir(ROOT / "output" / "playwright")
    recordings = private_dir(VAR / "browser-test")
    movie = (
        VAR
        / "fixtures"
        / (
            "handwriting.y4m"
            if native_rate
            else "handwriting.mjpeg"
            if handwriting
            else "camera.mjpeg"
        )
    )
    source = VAR / ("projected/ru.avi" if handwriting else "fixtures/turns.avi")
    if handwriting:
        out = private_dir(out / "handwriting")
    fake_camera(movie, source)
    with CaptureServer(0, recordings) as server, sync_playwright() as pw:
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        args = [
            "--use-fake-ui-for-media-stream",
            "--use-fake-device-for-media-stream",
            f"--use-file-for-fake-video-capture={movie}",
            "--disable-background-networking",
        ]
        browser = pw.chromium.launch(channel="chrome", headless=True, args=args)
        try:
            ctx = browser.new_context(
                permissions=["camera"], viewport={"width": 1376, "height": 900}
            )
            page = ctx.new_page()
            faults = []
            page.on("pageerror", lambda error: faults.append(str(error)))
            page.on("requestfailed", lambda req: print("failed", req.url[:80], req.failure))
            page.set_default_timeout(12000)
            page.add_init_script("""window.frameTimes=[];
              const doFetch=window.fetch;
              window.fetch=async (url,opts)=>{
                const start=performance.now();
                const r=await doFetch(url,opts);
                if(url==='/api/frame') window.frameTimes.push([start,performance.now()-start]);
                return r;
              };""")
            page.goto(server.url)
            assert ctx.request.get(server.url + "/../var/sessions").status == 404
            assert (
                ctx.request.post(
                    server.url + "/api/reserve", headers={"Origin": "https://invalid.example"}
                ).status
                == 403
            )
            assert (
                ctx.request.get(server.url + "/", headers={"Host": "invalid.example"}).status == 403
            )
            assert not faults, faults
            page.click("#toCapture")
            expect(page.locator("#capture")).to_be_visible()
            expect(page.locator("#source option")).to_have_count(2)
            expect(page.locator("#source")).to_contain_text(movie.name)
            assert page.locator("video").evaluate("v=>v.srcObject===null")
            page.screenshot(path=out / "intro.png")
            for w in [320, 390, 768, 900, 1250]:
                page.set_viewport_size({"width": w, "height": 840})
                assert page.evaluate("document.documentElement.scrollWidth<=innerWidth"), w
            page.set_viewport_size({"width": 1376, "height": 940})
            page.get_by_role("button", name="Включить камеру").click()
            expect(page.locator("#live")).to_be_visible()
            assert page.locator("video").evaluate("v=>v.srcObject.getAudioTracks().length===0")
            assert (
                page.locator("video")
                .evaluate("v=>v.srcObject.getVideoTracks()[0].label")
                .endswith(movie.name)
            )
            page.evaluate(
                "window.testTrack = document.querySelector('video').srcObject.getVideoTracks()[0]"
            )
            page.locator("#clip").click()
            expect(page.locator("#nPages")).to_have_text("10", timeout=40_000)
            expect(page.locator(".shot")).to_have_count(10)
            if page.locator("#clip.active").count():
                page.locator("#clip").click()
            expect(page.locator("#message")).to_contain_text("Ролик сохранён", timeout=15_000)
            page.screenshot(path=out / "series.png")
            page.locator(".shot").first.click()
            expect(page.locator("#inspect")).to_be_visible()
            expect(page.locator("#views button")).to_have_count(2)
            expect(page.locator("#recognize")).to_be_visible()
            expect(page.locator("#recognized")).to_be_hidden()
            for name in ["Выровненный кадр", "Оригинал"]:
                b = page.get_by_role("button", name=name, exact=True)
                b.click()
                expect(b).to_have_attribute("aria-pressed", "true")
                expect(page.locator("#large")).to_have_attribute("src", re.compile("^blob:"))
                assert page.locator("#large").evaluate(
                    "async img=>{await img.decode(); return img.naturalWidth>100;}"
                )
            expect(page.locator("#online")).to_be_hidden()
            page.click('[data-view="corrected"]')
            expect(page.locator('[data-view="corrected"]')).to_have_attribute(
                "aria-pressed", "true"
            )
            expect(page.locator("#recognize")).to_be_enabled()
            expect(page.locator("#inspect select#modelName")).to_have_count(0)
            page.screenshot(path=out / "inspect.png")
            assert page.locator("#close").bounding_box()["y"] > 0
            page.locator("#large").click()
            expect(page.locator("#large")).to_have_class("large")
            page.locator("#close").click()
            page.locator("#finish").click()
            expect(page.locator("#lead")).to_have_text("Серия завершена")
            assert page.evaluate("window.testTrack.readyState==='ended'")
            sid = page.locator("#path").inner_text().strip("/").split("/")[-1]
            folder = recordings / sid
            stored = load(folder / "session.json")
            assert stored["closed"] and stored["pages"] == 10 and len(stored["items"]) == 5
            assert stored["clips"] == 1
            clip = folder / stored["recordings"][0]
            assert stored["clipSettings"][clip.name] == {"mode": "auto", "rotation": 0}
            assert len(set(item["sha256"] for item in stored["items"])) == 5
            page.locator(".shot").first.click()
            expect(page.locator("#large")).to_have_attribute("src", re.compile("^blob:"))
            assert page.locator("#large").evaluate(
                "async img=>{await img.decode(); return img.naturalWidth>100;}"
            )
            page.keyboard.press("Escape")
            page.set_viewport_size({"width": 390, "height": 844})
            page.screenshot(path=out / "mobile.png", full_page=True)
            page.locator("#auto").uncheck()
            page.locator("#start").click()
            expect(page.locator("#hint")).to_contain_text("пробел", timeout=10_000)
            page.locator("#snap").click()
            expect(page.locator("#count")).to_have_text("1")
            page.locator("#retake").click()
            expect(page.locator("#shot002")).to_have_count(1)
            expect(page.locator("#count")).to_have_text("1")
            page.locator("#rotate").click()
            expect(page.locator("#size")).to_have_text(
                "1080 × 1920" if handwriting else "720 × 1280"
            )
            page.locator("#cornersButton").click()
            expect(page.locator("#hint")).to_contain_text("четыре угла")
            page.keyboard.press("Escape")
            page.evaluate(
                "document.querySelector('#video').srcObject.getVideoTracks()[0].dispatchEvent(new Event('ended'))"
            )
            expect(page.locator("#message")).to_contain_text("Камера отключена")
            denied = ctx.new_page()
            denied.add_init_script("""navigator.mediaDevices.getUserMedia = async () => {
                 throw new DOMException("Denied","NotAllowedError") }""")
            denied.goto(server.url)
            denied.click("#toCapture")
            denied.locator("#start").click()
            expect(denied.locator("#message")).to_contain_text("Доступ закрыт")
            expect(denied.locator("#start")).to_be_enabled()
            assert server.studio.owner is None
            assert not faults, faults
            recovered = replay(clip, base=VAR / "from-browser")
            assert len(recovered.active) == 5
            if handwriting:
                export_demo(stored, folder, recovered, clip)
            print(
                f"Chrome · 5 разворотов, 10 страниц, из видео повторно извлечено {len(recovered.active)}"
            )
            print(
                "Просмотр, поворот, ручная съёмка, повтор, отключение и отказ в доступе проверены."
            )
        finally:
            if not page.is_closed():
                print(
                    "Проверка частоты кадров",
                    page.evaluate("""()=> {
                  const a=window.frameTimes || [];
                  const v=document.querySelector("video");
                  return [document.visibilityState,document.hasFocus(),a.length,a.slice(0,8).map(pair=>pair.map(Math.round)),
                  v.currentTime,v.readyState,v.getVideoPlaybackQuality().totalVideoFrames, v.srcObject?.getVideoTracks()[0]?.muted];
                }"""),
                )
            browser.close()
            server.shutdown()
            thread.join(3)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--handwriting", action="store_true")
    parser.add_argument("--native-rate", action="store_true")
    args = parser.parse_args()
    main(args.handwriting, args.native_rate)
