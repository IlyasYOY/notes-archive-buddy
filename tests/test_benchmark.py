"""Reproducibility, separation of labels and results, and local reports."""

from __future__ import annotations

import pytest

from margin import files, metrics, runner
from margin.files import atomic_write, digest, dump, load
from margin.report import build


@pytest.fixture
def dataset(tmp_path, monkeypatch):
    monkeypatch.setattr(files, "VAR", tmp_path)
    image = tmp_path / "fixtures/sample.png"
    atomic_write(image, b"test image")
    folder = image.parent
    entry = {
        "id": "page",
        "path": "fixtures/sample.png",
        "variant": "original",
        "source": "font",
        "page": "page",
    }
    dump(folder / "inputs.json", [entry])
    return folder, image


def test_reuse_only_unchanged_image_and_adapter(dataset, monkeypatch):
    folder, image = dataset
    model_calls = []

    class Reader:
        info = {"test": True}

        def read(self, file):
            assert file == image
            model_calls.append(file)
            return {"text": "<script>demo</script>", "lines": None}

        def close(self):
            pass

    monkeypatch.setitem(runner.ENGINES, "pp", Reader)
    atomic_write(folder / "truth.json", b"<invalid>")
    runner.infer(folder, "pp")
    runner.infer(folder, "pp")
    assert len(model_calls) == 1
    dump(folder / "truth.json", {"page": {"text": "demo", "lang": "ru"}})
    assert metrics.evaluate(folder)[0]["n"] == 1
    gallery = (folder / "compare.html").read_text()
    assert "&lt;script&gt;demo&lt;/script&gt;" in gallery
    assert '<section id="page">' in gallery
    target = folder / "results" / "pp" / (digest(image) + ".json")
    dump(target, {**load(target), "signature": {"stale": True}})
    with pytest.raises(ValueError, match="Нет актуальных"):
        metrics.evaluate(folder)
    runner.infer(folder, "pp")
    atomic_write(image, b"changed")
    runner.infer(folder, "pp")
    assert len(model_calls) == 3
    assert metrics.evaluate(folder)[0]["n"] == 1


def test_no_labels_no_scores_and_no_sessions_in_report(dataset, tmp_path):
    folder, image = dataset
    sha = digest(image)
    dump(
        folder / "results" / "pp" / (sha + ".json"),
        {
            "text": "hidden transcript",
            "elapsedMs": 12,
            "input": sha,
            "signature": runner.signature("pp"),
        },
    )
    assert metrics.evaluate(folder) == []
    assert "Без эталона" in (folder / "compare.html").read_text()
    with pytest.raises(ValueError, match="Нет готовых"):
        build(tmp_path)
    dump(
        folder / "truth.json",
        {"page": {"text": "hidden reference", "lang": "mixed", "dates": ["12.11"]}},
    )
    metrics.evaluate(folder)
    atomic_write(tmp_path / "sessions" / "scores.json", b"invalid session data")
    build(tmp_path)
    for name in ("report.html", "report.md", "report.json"):
        data = (tmp_path / name).read_text()
        assert "hidden transcript" not in data and "hidden reference" not in data
        assert "invalid session" not in data
    assert "PP-OCRv5" in (tmp_path / "report.html").read_text()
    assert load(tmp_path / "report.json")["ocr"]["fixtures"][0]["dateHits"] == 0


def test_duplicate_input_ids_are_rejected(dataset):
    folder, _ = dataset
    data = load(folder / "inputs.json")
    dump(folder / "inputs.json", data + data)
    with pytest.raises(ValueError, match="уникальными"):
        runner.inputs(folder)
