"""Isolated file → crop → per-page review → simulated Responses API in Chrome."""

from __future__ import annotations

import base64
import re
import tempfile
import threading
import time
from pathlib import Path
from unittest.mock import patch

import cv2 as cv
from playwright.sync_api import expect, sync_playwright

from margin import keychain, remote
from margin.files import ROOT
from margin.fixtures import paper, scene
from margin.server import CaptureServer
from margin.vision import encode

SAMPLE = "```mermaid\nflowchart LR\nA --> B\n```\n|día|день|\nПлан на неделю\n□ Проверить [срок?] · […]\n<x>просто текст</x>"
OUTPUT = ROOT / "output/playwright"


def run():
    OUTPUT.mkdir(parents=True, exist_ok=True)
    calls, external, errors = [], [], []
    saved_keys = []
    raw = encode(scene(paper(0)[0], paper(1)[0], size=(1500, 1000)), ".jpg")
    upload = {"name": "fictional.jpg", "mimeType": "image/jpeg", "buffer": raw}

    def fake(body):
        calls.append(body)
        time.sleep(0.65)
        if len(calls) in (2, 3):
            raise remote.RemoteError("Для теста ключ недоступен. Снимок остался на компьютере.")
        return {
            "status": "completed",
            "output": [
                {
                    "type": "message",
                    "content": [{"type": "output_text", "text": "NAB|67|page\n" + SAMPLE}],
                }
            ],
            "usage": {"input_tokens": 5000, "output_tokens": 1500},
        }

    with (
        tempfile.TemporaryDirectory() as name,
        CaptureServer(0, Path(name)) as server,
        patch.object(remote, "api_key", side_effect=AssertionError("No key access in test")),
        patch.object(keychain, "configured", side_effect=lambda: bool(saved_keys)),
        patch.object(keychain, "save", side_effect=saved_keys.append),
        patch.object(remote, "send", side_effect=fake),
        sync_playwright() as driver,
    ):
        server.studio.finder.enabled = False
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        browser = driver.chromium.launch(
            channel="chrome",
            headless=True,
            args=["--disable-background-networking", "--use-fake-device-for-media-stream"],
        )
        try:
            ctx = browser.new_context(viewport={"width": 1280, "height": 840}, locale="ru-RU")
            ctx.add_init_script("""window.cameraCalls=0;
                navigator.mediaDevices.getUserMedia = async () => {
                    window.cameraCalls++; throw Error("no camera");
                };""")
            page = ctx.new_page()
            page.on("pageerror", lambda exc: errors.append(str(exc)))

            def allow_local(route):
                url = route.request.url
                if url.startswith((server.url + "/", "blob:", "data:")):
                    route.continue_()
                else:
                    external.append(url)
                    route.abort()

            ctx.route("**/*", allow_local)
            page.set_default_timeout(7000)
            page.goto(server.url)
            loc = page.locator

            def snap(stage):
                page.screenshot(path=OUTPUT / f"model-{stage}.png")

            def fits(selector):
                assert loc(selector).evaluate("el=>el.scrollWidth<=el.clientWidth+1"), selector

            expect(loc("#welcome")).to_be_visible()
            snap("home")
            page.click("#newBook")
            page.fill("#bookName", "Испанский · A2")
            page.select_option("#preset", "spanish")
            page.click("#applyPreset")
            page.click("#saveSettings")
            expect(loc("#bookTitle")).to_have_text("Испанский · A2")
            page.click("#toCapture")
            expect(loc("#destination,#createHere,#bookFilter,#clearSelected,.local")).to_have_count(
                0
            )
            snap("scanner")
            with page.expect_file_chooser() as chooser:
                page.click("#openPhoto")
            chooser.value.set_files(upload)
            expect(loc("#preparePhoto")).to_be_enabled()
            expect(loc("#photoSpread,#photoSingle")).to_have_count(0)
            expect(loc("#photoAuto")).to_be_enabled()
            snap("prepare")
            page.click("#turnPhoto")
            expect(loc("#photoPreview")).to_have_js_property("naturalHeight", 1400)
            page.click("#discardPhoto")
            expect(loc("#photoDialog")).to_be_hidden()
            assert not calls and not list(Path(name).glob("*/*/frame.json"))
            page.set_input_files("#photoFile", upload)
            expect(loc("#preparePhoto")).to_be_enabled()
            page.click("#preparePhoto")
            expect(loc("#grid .tile")).to_have_count(2)
            expect(loc("#grid .ready")).to_have_count(2)
            expect(loc("#nPages")).to_have_text("2")
            expect(loc("#bookTitle")).to_have_text("Стопка")
            expect(loc("#grid strong")).to_have_text(["Лист", "Лист"])
            page.click("#toShelf")
            expect(loc(".paperStack i")).to_have_count(2)
            page.wait_for_function(
                "() => [...document.querySelectorAll('#latest img')].every(img=>img.naturalWidth)"
            )
            snap("stack")
            page.click(".paperStack")
            loc("#grid .pick").first.check()
            page.select_option("#targetBook", index=1)
            page.click("#moveSelected")
            expect(loc("#grid .tile")).to_have_count(1)
            page.click("#grid .tile")
            page.click("#correct")
            expect(loc("#layoutMode")).to_be_hidden()
            page.click("#cancelFix")
            page.click("#close")
            page.check("#selectAll")
            page.select_option("#targetBook", index=1)
            page.click("#moveSelected")
            expect(loc("#grid .tile")).to_have_count(0)
            page.click("#toShelf")
            page.click(".volume")
            expect(loc("#grid .tile")).to_have_count(2)
            assert not calls
            page.click("#toSettings")
            expect(loc("#modelName")).to_have_value("gpt-6-luna")
            expect(loc("#modelName option")).to_have_count(5)
            expect(loc("#effort")).to_have_value("medium")
            expect(loc("#fast")).not_to_be_checked()
            expect(loc("#apiKey")).to_have_count(0)
            expect(loc("#keyState")).to_contain_text("пока нет")
            page.click("#changeKey")
            expect(loc("#apiKey")).to_have_attribute("type", "password")
            expect(loc("#apiKey")).to_have_attribute("autocomplete", "off")
            page.fill("#apiKey", "sk-first-fictional-key")
            page.select_option("#effort", "none")
            page.select_option("#modelName", "gpt-6.3-astra")
            expect(loc("#effort")).to_have_value("medium")
            expect(loc('#effort option[value="none"]')).to_have_count(0)
            page.select_option("#effort", "high")
            page.check("#fast")
            page.click("#saveSettings")
            expect(loc("#preferences")).to_be_hidden()
            page.click("#toSettings")
            expect(loc("#apiKey")).to_have_count(0)
            expect(loc("#effort")).to_have_value("high")
            expect(loc("#fast")).to_be_checked()
            expect(loc("#keyState")).to_contain_text("Сохранён")
            snap("settings")
            page.click("#changeKey")
            expect(loc("#apiKey")).to_have_value("")
            page.fill("#apiKey", "discarded")
            page.click("#changeKey")
            expect(loc("#apiKey")).to_have_count(0)
            page.click("#changeKey")
            expect(loc("#apiKey")).to_have_value("")
            page.fill("#apiKey", "sk-second-fictional-key")
            page.click("#saveSettings")
            expect(loc("#preferences")).to_be_hidden()
            assert saved_keys == ["sk-first-fictional-key", "sk-second-fictional-key"]
            assert "fictional-key" not in (Path(name) / ".notebooks.json").read_text()
            assert not calls
            loc("#grid .tile").last.click()
            expect(loc("#recognize")).to_be_enabled()
            expect(loc("#views button")).to_have_text(["Оригинал", "Выровненный кадр"])
            expect(
                loc("#inspect #modelName,#inspect #instructions,#modelQuote,#lab")
            ).to_have_count(0)
            page.click('[data-view="original"]')
            expect(loc("#online")).to_be_hidden()
            page.click('[data-view="corrected"]')
            expect(loc("#recognize")).to_be_visible()
            assert not calls
            snap("ready")
            page.click("#recognize")
            expect(loc("#readingProgress")).to_be_visible()
            expect(loc("#recognize")).to_be_disabled()
            expect(loc("#scanState")).to_have_text("Распознано")
            assert loc("#transcript").text_content() == SAMPLE and not loc("#transcript *").count()
            assert len(calls) == 1 and calls[0]["model"] == "gpt-6.3-astra"
            assert (
                calls[0]["reasoning"] == {"effort": "high"} and calls[0]["service_tier"] == "fast"
            )
            assert (
                "Испанский словарь" in calls[0]["instructions"]
                and "mermaid" in calls[0]["instructions"]
            )
            shot = server.studio.recent[1].path / "001"
            sent = calls[0]["input"][0]["content"][0]
            assert (
                base64.b64decode(sent["image_url"].split(",", 1)[1])
                == (shot / "right-scan.png").read_bytes()
            )
            assert (shot / "source.jpg").read_bytes() == raw
            assert not (shot / "corrected.png").exists()
            assert (shot / "ocr/right-scan-gpt-6.3-astra.md").read_text() == SAMPLE
            expect(loc("#paperNumber")).to_have_value("67")
            page.fill("#paperNumber", "")
            expect(loc("#saveNumber")).to_be_visible()
            page.fill("#paperNumber", "82")
            page.click("#saveNumber")
            expect(loc("#caption")).to_have_text("Страница 82")
            snap("result")
            page.click("#makeCover")
            expect(loc("#grid .tile")).to_have_count(1)
            expect(loc("#bookCover img")).to_be_visible()
            page.click("#uncover")
            expect(loc("#grid .tile")).to_have_count(2)
            loc("#grid .tile").last.click()
            expect(loc("#paperNumber")).to_have_value("82")
            page.click("#correct")
            expect(loc("#layoutMode")).to_be_hidden()
            page.click("#turnRight")
            expect(loc("#fixLayout")).to_be_enabled()
            snap("correction")
            page.click("#fixLayout")
            expect(loc("#inspect")).to_be_hidden()
            loc("#grid .tile").last.click()
            expect(loc("#transcript")).to_have_text(SAMPLE)
            page.click("#close")
            page.reload()
            expect(loc(".volume small")).to_have_text("Листов 2 · с текстом 1")
            snap("books")
            page.click(".volume")
            expect(loc("#grid .done")).to_have_count(1)
            expect(loc("#grid .ready")).to_have_count(1)
            for thumbnail in loc("#grid img").all():
                expect(thumbnail).to_have_attribute("src", re.compile("^blob:"))
                assert thumbnail.evaluate(
                    "async img=>{await img.decode();return img.naturalWidth>0}"
                )
            snap("pages")
            page.click('[data-state="done"]')
            page.click("#grid .tile")
            expect(loc("#transcript")).to_have_text(SAMPLE)
            expect(loc("#recognize")).to_be_hidden()
            page.click("#close")
            page.set_viewport_size({"width": 390, "height": 844})
            page.click('[data-state="ready"]')
            page.click("#grid .tile")
            expect(loc("#recognize")).to_be_visible()
            assert len(calls) == 1
            fits("#inspect")
            snap("mobile")
            page.click("#recognize")
            expect(loc("#modelStatus")).to_contain_text("ключ недоступен")
            expect(loc("#recognize")).to_be_enabled()
            assert calls[1]["model"] == "gpt-6.3-astra"
            page.click("#close")
            fits("body")
            page.click('[data-state="all"]')
            page.check("#selectAll")
            page.select_option("#targetBook", "inbox")
            page.click("#moveSelected")
            expect(loc("#grid .tile")).to_have_count(0)
            page.click("#toCapture")
            page.set_input_files("#photoFile", upload)
            expect(loc("#preparePhoto")).to_be_enabled()
            fits("#photoDialog")
            page.click("#photoFull")
            page.click("#preparePhoto")
            expect(loc("#grid .tile")).to_have_count(4)
            loc("#grid .tile").last.click()
            page.click("#correct")
            page.select_option("#layoutMode", "single")
            expect(loc("#fixLayout")).to_be_enabled()
            page.click("#fixLayout")
            expect(loc("#grid .tile")).to_have_count(3)
            loc("#grid .tile").last.click()
            page.click("#correct")
            page.select_option("#layoutMode", "spread")
            expect(loc("#previewImages img")).to_have_count(2)
            fits("#correction")
            snap("split")
            page.click("#cancelFix")
            expect(loc("#grid .tile")).to_have_count(3)
            page.click("#correct")
            page.select_option("#layoutMode", "spread")
            page.click("#fixLayout")
            expect(loc("#grid .tile")).to_have_count(4)
            loc("#grid .tile").last.click()
            expect(loc("#recognize")).to_be_visible()
            page.click("#previous")
            expect(loc("#versionPages img")).to_have_count(1)
            page.select_option("#versionIndex", "1")
            expect(loc("#versionPages img")).to_have_count(2)
            fits("#versions")
            page.click("#closeVersions")
            page.keyboard.press("Escape")
            page.click("#toCapture")
            # Only the second import belongs to the series started after reload.
            expect(loc("#nPages")).to_have_text("2")
            expect(loc("#items .shot")).to_have_count(2)
            for index in (0, 1):
                loc("#items .shot").nth(index).click()
                expect(loc("#recognize")).to_be_visible()
                expect(loc("#large")).to_have_js_property("complete", True)
                page.click("#close")
            if (ROOT / "var/models/orientation/inference.onnx").is_file():
                sample = scene(paper(0)[0], paper(1)[0], size=(1500, 1000))
                sideways = encode(cv.rotate(sample, cv.ROTATE_90_CLOCKWISE))
                page.set_input_files(
                    "#photoFile", dict(name="turned.png", mimeType="image/png", buffer=sideways)
                )
                expect(loc("#photoInfo")).to_contain_text("Автоповорот на 90° влево")
                expect(loc("#photoSpread,#photoSingle")).to_have_count(0)
                expect(loc("#photoPreview")).to_have_js_property("naturalWidth", 1400)
                snap("turned")
                page.click("#turnPhoto")
                expect(loc("#photoPreview")).to_have_js_property("naturalHeight", 1400)
                page.click("#discardPhoto")
            # No guessed whole-frame approval when paper edges aren't visible.
            blank = encode(paper(0)[0][:512, :380] * 0 + 240)
            page.set_input_files(
                "#photoFile", {"name": "blank.png", "mimeType": "image/png", "buffer": blank}
            )
            expect(loc("#photoInfo")).to_contain_text("Границы не найдены")
            expect(loc("#preparePhoto")).to_be_disabled()
            expect(loc("#photoAuto")).to_be_disabled()
            page.click("#photoFull")
            expect(loc("#preparePhoto")).to_be_enabled()
            page.keyboard.press("Escape")
            expect(loc("#photoDialog")).to_be_hidden()
            assert len(calls) == 2 and not external and not errors, (external, errors)
            page.click("#toPages")
            expect(loc("#grid .pick")).to_have_count(4)
            loc("#grid .pick").first.check()
            loc("#grid .pick").nth(1).check()
            expect(loc("#readSelected")).to_have_text("Распознать · 1")
            fits("body")
            snap("bulk-mobile")
            page.click("#trashSelected")
            expect(loc("#grid .tile")).to_have_count(2)
            expect(loc("#items .shot")).to_have_count(2)
            page.reload()
            expect(loc(".volume:has(.paperStack) small")).to_have_text("Листов 2 · с текстом 0")
            page.click(".paperStack")
            page.click('[data-state="trash"]')
            expect(loc("#grid .tile")).to_have_count(2)
            page.check("#selectAll")
            expect(loc("#readSelected")).to_be_hidden()
            page.click("#restoreSelected")
            expect(loc("#grid .tile")).to_have_count(0)
            page.click('[data-state="all"]')
            expect(loc("#grid .tile")).to_have_count(4)
            expect(loc("#grid .done")).to_have_count(1)
            assert len(calls) == 2
            page.click("#toSettings")
            page.select_option("#modelName", "gpt-6-luna")
            page.select_option("#effort", "none")
            page.uncheck("#fast")
            fits("#preferences")
            snap("settings-mobile")
            page.click("#saveSettings")
            expect(loc("#preferences")).to_be_hidden()
            assert len(saved_keys) == 2
            page.check("#selectAll")
            expect(loc("#readSelected")).to_have_text("Распознать · 3")
            page.click('[data-state="ready"]')
            expect(loc(".pick:checked")).to_have_count(0)
            page.check("#selectAll")
            page.click("#readSelected")
            expect(loc("#batchProgress")).to_be_visible()
            expect(loc("#batchResult")).to_contain_text("ключ недоступен")
            assert len(calls) == 3
            expect(loc("#grid .ready")).to_have_count(3)
            page.check("#selectAll")
            page.click("#readSelected")
            until = time.monotonic() + 4
            while len(calls) < 4 and time.monotonic() < until:
                page.wait_for_timeout(20)
            page.click("#stopBatch")
            expect(loc("#batchResult")).to_contain_text("Остановлено · 1 из 3")
            assert len(calls) == 4
            page.set_viewport_size({"width": 1280, "height": 840})
            page.click('[data-state="all"]')
            page.check("#selectAll")
            expect(loc("#readSelected")).to_have_text("Распознать · 2")
            snap("bulk")
            page.click("#readSelected")
            expect(loc("#batchResult")).to_contain_text("Готово · 2 из 2")
            expect(loc("#grid .done")).to_have_count(4)
            assert len(calls) == 6 and not external and not errors, (len(calls), external, errors)
            page.check("#selectAll")
            expect(loc("#readSelected")).to_be_hidden()
            assert all(
                b["model"] == "gpt-6-luna"
                and b["service_tier"] == "default"
                and b["reasoning"] == {"effort": "none"}
                for b in calls[2:]
            )
            page.click("#toPages")
            expect(loc("#localNote")).to_have_count(0)
            expect(loc("#bookFilter")).to_have_count(0)
            expect(loc("#grid strong").nth(1)).to_have_text("Страница 82")
            page.wait_for_function("""() => {
                const images = [...document.querySelectorAll("#grid img")];
                return images.length===4 && images.every(img=>img.naturalWidth>0);
            }""")
            snap("filter")
            page.set_viewport_size({"width": 360, "height": 740})
            page.click("#toShelf")
            page.click("#newBook")
            long_name = "Испанский язык · слова для путешествий и общения с друзьями"
            page.fill("#bookName", long_name)
            page.click("#saveSettings")
            expect(loc("#bookTitle")).to_have_text(long_name)
            fits("body")
            snap("filter-mobile")
            assert page.evaluate("window.cameraCalls") == 0
            assert not external and not errors, (external, errors)
            print(
                "OK · фото, поворот, границы, две страницы, модель в настройках, Markdown, точное изображение, повторное открытие и разделение, замена ключа, корзина, восстановление, групповая обработка, остановка и ошибка, мобильный экран. Без камеры и сети."
            )
        finally:
            browser.close()
            server.shutdown()
            thread.join(timeout=3)


if __name__ == "__main__":
    run()
