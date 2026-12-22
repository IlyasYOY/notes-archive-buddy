"""The private comparison must keep genuine OCR errors and separated pages intact."""

import json

import pytest

from margin import files
from margin.files import atomic_write, digest, dump, load
from margin.reader import build, compare_visual, visual_result
from margin.runner import signature


def prepare(folder, pages):
    data = folder / "sheets"
    rows = []
    for page, text in pages.items():
        path = data / f"{page}.png"
        atomic_write(path, str(path).encode())
        sha = digest(path)
        rows.append(dict(page=page, variant="color", path=str(path.relative_to(files.VAR))))
        dump(
            data / "results" / "pp" / f"{sha}.json",
            dict(text=text, elapsedMs=200.0, input=sha, signature=signature("pp")),
        )
    dump(data / "inputs.json", rows)


@pytest.fixture
def samples(tmp_path, monkeypatch):
    monkeypatch.setattr(files, "VAR", tmp_path)
    base = tmp_path / "private" / "reference"
    current = tmp_path / "private" / "test"
    prepare(base, {"a": "за-бОр", "b": "мост"})
    dump(base / "manual-review.json", {"a": ["забор", "15"], "b": ["мост", "лето"]})
    prepare(
        current,
        {
            "one": " ЗаБор\n15  </script><div> \n",
            "two": "Мост",
            "unique": "Новая страница, без пары",
            "extra": "separate-only",
        },
    )
    dump(
        current / "pairs.json",
        [
            dict(id="one", source="one", part="left", paired="a", match="paired", index=True),
            dict(id="two", source="one", part="right", paired="b", match="paired"),
            dict(id="unique", source="unmatched", part="single", paired=None, match="independent"),
            dict(id="extra", source="extra", part="single", paired=None, match="restricted"),
        ],
    )
    return current, base


def test_viewer_text_is_literal_and_separate_records_are_isolated(samples):
    current, base = samples
    main = build(current, base, methods=["pp"])
    html = main.read_text()
    assert "separate-only" not in html
    assert "separate-only" in (current / "separate/index.html").read_text()
    assert "</script><div>" not in html
    payload = html.split('id="data">')[1].split("</script>")[0]
    actual = json.loads(payload)
    expected = " ЗаБор\n15  </script><div> \n"
    assert "review" not in actual and not (main.parent / "texts/codex.txt").exists()
    assert actual["pages"][0]["phone"]["pp"]["text"] == expected
    for stem in ("pp", "all"):
        txt = (main.parent / f"texts/{stem}.txt").read_text()
        assert expected in txt and "separate-only" not in txt
        assert "Новая страница" in txt
        assert "separate-only" in (current / f"separate/texts/{stem}.txt").read_text()
    results = load(main.parent / "summary.json")["pp"]
    assert results["camera"]["n"] == results["phone"]["n"] == 4
    assert results["phone"]["hits"] == 3
    assert results["phone"]["longHits"] == 2
    assert results["phone"]["outsideHits"] == 1
    assert results["camera"]["hits"] == results["retained"] == 2
    assert not load(current / "separate/summary.json")
    assert main.stat().st_mode & 0o077 == 0


def test_wrong_pair_or_foreign_input_is_rejected(samples):
    current, base = samples
    path = current / "pairs.json"
    rows = load(path)
    dump(path, [*rows, rows[0]])
    with pytest.raises(ValueError, match="дважды"):
        build(current, base, methods=["pp"])
    dump(path, rows)
    p = current / "sheets/inputs.json"
    images = load(p)
    images[0]["path"] = "private/reference/sheets/a.png"
    dump(p, images)
    with pytest.raises(ValueError, match="за пределами"):
        build(current, base, methods=["pp"])


def test_reader_rejects_obsolete_or_missing_results(samples):
    current, base = samples
    out = current / "sheets/results/pp" / (digest(current / "sheets/one.png") + ".json")
    dump(out, {**load(out), "signature": {"old": True}})
    with pytest.raises(ValueError, match="Устаревший"):
        build(current, base, methods=["pp"])
    with pytest.raises(ValueError, match="Нет результата"):
        build(current, base, methods=["crnn"])
    assert not (current / "reader/index.html").exists()


def attach_draft(current, texts, separate=False):
    directory = (current / "separate" if separate else current) / "self"
    pages = {}
    for page, text in texts.items():
        path = directory / f"{page}.txt"
        atomic_write(path, text.encode())
        pages[page] = dict(image=digest(current / f"sheets/{page}.png"), text=digest(path))
    dump(directory / "manifest.json", dict(version=1, pages=pages))
    return directory


def test_visual_draft_is_separate_and_never_changes_local_scores(samples):
    current, base = samples
    main = build(current, base, methods=["pp"])
    original = {p: p.read_bytes() for p in (main.parent / "texts").glob("*.txt")}
    summary = main.parent / "summary.json"
    original[summary] = summary.read_bytes()
    attach_draft(current, {"one": "Забор\n[15?] </script><img>", "two": "Мост лето", "unique": ""})
    attach_draft(current, {"extra": "private-draft-only"}, separate=True)
    build(current, base, methods=["pp"])
    assert all(p.read_bytes() == before for p, before in original.items())
    payload = main.read_text().split('id="data">')[1].split("</script>")[0]
    data = json.loads(payload)
    assert "private-draft-only" not in main.read_text()
    assert "</script><img>" not in main.read_text()
    assert data["pages"][0]["codex"]["text"] == "Забор\n[15?] </script><img>"
    assert data["pages"][2]["codex"]["text"] == ""
    assert "codex" not in data["methods"] and "codex" not in data["pages"][0]["camera"]
    isolated = current / "separate"
    assert "private-draft-only" in (isolated / "index.html").read_text()
    assert "private-draft-only" in (isolated / "texts/codex.txt").read_text()
    draft = main.parent / "texts/codex.txt"
    assert "private-draft-only" not in draft.read_text()
    assert "Забор\n[15?] </script><img>" in draft.read_text()
    assert draft.stat().st_mode & 0o077 == 0
    stats = load(main.parent / "codex-summary.json")
    assert stats == data["review"]
    assert stats["codex"]["hits"] == stats["codex"]["n"] == 4
    assert stats["codex"]["outsideHits"] == 2
    assert stats["certain"]["hits"] == stats["local"]["hits"] == 3
    assert stats["certain"]["longHits"] == 3
    assert load(isolated / "codex-summary.json")["codex"]["n"] == 0


@pytest.mark.parametrize("changed", ["text", "image", "pages"])
def test_reject_stale_or_mixed_drafts(samples, changed):
    current, base = samples
    directory = attach_draft(current, {"one": "1", "two": "2", "unique": ""})
    manifest = directory / "manifest.json"
    data = load(manifest)
    if changed == "text":
        atomic_write(directory / "one.txt", b"altered")
    elif changed == "image":
        data["pages"]["one"]["image"] = "stale"
    else:
        data["pages"]["extra"] = data["pages"]["one"]
    dump(manifest, data)
    with pytest.raises(ValueError, match="расшифровк"):
        build(current, base, methods=["pp"])
    assert not (current / "reader/index.html").exists()


def test_visual_matches_do_not_join_across_uncertainty_or_double_count_engines():
    labels = ["ЗаБор", "мост", "153"]
    result = visual_result("За[…]бор  [мост?] 1-5 3", labels)
    assert result["hits"] == [True, True, True]
    assert result["certain"] == [False, False, True]
    page = dict(
        pair="a",
        labels=labels,
        index=False,
        codex=result,
        phone={
            "p": {"hits": [True, False, False]},
            "q": {"hits": [True, False, True]},
        },
    )
    stats = compare_visual([page, {**page, "pair": None}])
    assert stats["local"]["hits"] == 2
    assert stats["local"]["longHits"] == 1
    assert stats["codex"]["n"] == 3
