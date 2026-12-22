"""Open the local public report like a user, without camera permission or network."""

from __future__ import annotations

from playwright.sync_api import expect, sync_playwright

from margin.files import VAR


def main():
    remote, errors = [], []
    with sync_playwright() as pw:
        browser = pw.chromium.launch(
            channel="chrome", headless=True, args=["--disable-background-networking"]
        )
        try:
            context = browser.new_context(permissions=[], offline=True)
            page = context.new_page()
            page.on("pageerror", lambda e: errors.append(str(e)))
            page.on(
                "request",
                lambda r: remote.append(r.url) if r.url.startswith(("http:", "https:")) else None,
            )
            page.set_default_timeout(10000)
            page.goto((VAR / "report.html").as_uri())
            expect(page.locator("h1")).to_have_text("Как читается почерк")
            for width in (320, 390, 800, 1440):
                page.set_viewport_size({"width": width, "height": 870})
                assert page.evaluate("document.documentElement.scrollWidth<=innerWidth"), width
            if page.locator("video").count():
                seconds = page.locator("video").evaluate("""async v=>{
                    v.muted=true;
                    await v.play();
                    await new Promise(ok=>v.addEventListener('timeupdate',ok,{once:true}));
                    v.pause();
                    return v.duration
                }""")
                assert 10 <= seconds <= 21
                print(f"Видео воспроизводится · {seconds:.2f} с")
            if page.locator("#public").count():
                cards = page.locator(".card")
                expect(cards).to_have_count(8)
                assert cards.locator("img").evaluate_all(
                    "async imgs=>{await Promise.all(imgs.map(i=>i.decode()));return imgs.every(i=>i.naturalWidth>100)}"
                )
                assert page.locator("a.more").count() >= 1
                cards.nth(2).click()
                target = page.locator("section:target")
                expect(target).to_have_count(1)
                expect(target.locator("article").first).to_be_visible()
                assert target.locator("img").evaluate(
                    "async i=>{await i.decode(); return i.naturalWidth>100}"
                )
                target.locator("summary").click()
                expect(target.locator("details pre")).to_be_visible()
                print(
                    "Все 8 иллюстраций, переход к выбранной странице и раскрытие эталона работают."
                )
            assert not errors and not remote, (len(errors), len(remote))
            print("Отчёт работает без сети. Проверены ширины 320, 390, 800, 1440.")
        finally:
            browser.close()


if __name__ == "__main__":
    main()
