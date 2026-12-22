import pytest

from margin.files import atomic_write, load, within
from margin.identity import calibrate, decision
from margin.metrics import metadata, normalize_text, score, summary


def field(text, box):
    return {"text": text, "box": box}


def test_date_is_visible_without_inferred_year_or_invalid_day():
    r = metadata({"text": "Datum 12.11\nВечер 7.6.2024\n31.02, 00.03 и 01.13\n29.02"})
    assert [(v["value"], v["year"]) for v in r["dates"]] == [
        ("12.11", None),
        ("07.06.2024", 2024),
        ("29.02", None),
    ]
    assert r["pageNumber"] is None
    assert r["notebook"] is None
    assert r["dates"][0]["evidence"] == "12.11"


def test_page_number_needs_a_unique_margin():
    data = {
        "lines": [
            field("Идеи для зимы", [0.1, 0.14, 0.6, 0.2]),
            field("44", [0.34, 0.46, 0.38, 0.55]),
            field("42", [0.04, 0.93, 0.10, 0.99]),
        ]
    }
    result = metadata(data)
    assert result["pageNumber"]["value"] == 42
    assert result["topicCandidate"]["line"] == 0
    data["lines"].append(field("16", [0.78, 0.94, 0.91, 0.99]))
    assert metadata(data)["pageNumber"] is None
    assert metadata({"text": "168"})["pageNumber"] is None


def test_metrics_keep_case_punctuation_and_contradictions():
    assert normalize_text("  A\n Б\tЕ\u0308 ") == "A Б Ё"
    ref = {"text": "Кот 12.11", "dates": ["12.11"], "pageNumber": None}
    pred = {"text": "Кит 12.11 5.3"}
    s = score(ref, pred)
    assert s["dateHits"] == 1 and s["dateExtra"] == 1
    assert s["charErrors"] == s["insertions"] + s["deletions"] + s["substitutions"]
    assert s["wordErrors"] == 2
    assert s["numberTotal"] == 0
    assert summary([s])["dateExact"] == 100
    assert summary([s])["numberExact"] is None
    assert summary([score({"text": "а"}, {"text": "аааа"})])["cer"] == 300


def test_aggregate_uses_all_characters():
    r = [score({"text": "abc"}, {"text": "axc"}), score({"text": "defghij"}, {"text": ""})]
    assert summary(r)["cer"] == 80


def test_no_guess_for_identical_covers():
    twins = [{"book": "a", "score": 0.95}, {"book": "b", "score": 0.95}]
    assert decision(twins, 0.8, 0) == "ambiguous"
    val = [
        {"split": "validation", "ranking": twins, "book": "a", "distinguishable": False},
        {
            "split": "validation",
            "ranking": [{"book": "a", "score": 0.91}, {"book": "b", "score": 0.2}],
            "book": "a",
            "distinguishable": True,
        },
    ]
    t = calibrate(val)
    assert decision(twins, *t) not in {"a", "b"}
    assert decision(val[-1]["ranking"], *t) == "a"
    with pytest.raises(ValueError):
        calibrate([dict(val[0], split="holdout")])


def test_local_file_boundary_and_atomic_write(tmp_path):
    folder = tmp_path / "files"
    atomic_write(folder / "value.json", b"{}")
    assert load(folder / "value.json") == {}
    assert (folder / "value.json").stat().st_mode & 0o077 == 0
    with pytest.raises(ValueError):
        within(folder, "../outside.jpg")
    (folder / "alias").symlink_to(tmp_path, target_is_directory=True)
    with pytest.raises(ValueError):
        within(folder, "alias/secret.json")
