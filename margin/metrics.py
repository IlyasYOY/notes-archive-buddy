"""Score completed predictions against independent transcripts. No model calls."""

from __future__ import annotations

import html
import re
import unicodedata
from collections import defaultdict
from datetime import date
from urllib.parse import quote

import numpy as np
from rapidfuzz.distance import Levenshtein

from .files import atomic_write, data_path, digest, dump, load

DATE = re.compile(r"(?<![\d.,])(\d{1,2})\.(\d{1,2})(?:\.(\d{4}))?(?!\d|\.\d)")
NUMBER = re.compile(r"^\s*(?:стр\.?\s*|[pр]\.?\s*)?([1-9]\d{0,3})\s*$", re.I)


def normalize_text(text: str) -> str:
    """Canonical Unicode and whitespace only. Keep punctuation, case, е/ё and digits."""
    return " ".join(unicodedata.normalize("NFC", text).split())


def metadata(result):
    if result.get("generated"):
        return {"dates": [], "pageNumber": None, "topicCandidate": None, "notebook": None}
    rows = result.get("lines")
    if not rows:
        rows = [{"text": line} for line in result["text"].splitlines()]
    dates = []
    numbers = []
    titles = []
    for i, row in enumerate(rows):
        text = row["text"]
        box = row.get("box")
        for m in DATE.finditer(text):
            day, month, year = m.groups()
            try:
                date(int(year or "2000"), int(month), int(day))
            except ValueError:
                continue
            value = f"{int(day):02d}.{int(month):02d}" + (f".{year}" if year else "")
            dates.append(
                {
                    "value": value,
                    "year": int(year) if year else None,
                    "line": i,
                    "start": m.start(),
                    "end": m.end(),
                    "evidence": m[0],
                }
            )
        if box:
            x, y, x2, y2 = box
            match = NUMBER.fullmatch(text)
            if match and y > 0.82 and (x2 < 0.32 or x > 0.68):
                numbers.append({"value": int(match[1]), "line": i, "evidence": text})
            if (
                0.10 <= y <= 0.32
                and y2 - y > 0.018
                and not DATE.search(text)
                and 3 <= len(text) <= 80
                and any(c.isalpha() for c in text)
            ):
                titles.append(
                    {"value": text.strip(), "line": i, "evidence": text, "height": y2 - y}
                )
    return {
        "dates": dates,
        "pageNumber": numbers[0] if len(numbers) == 1 else None,
        "topicCandidate": max(titles, key=lambda x: x["height"], default=None),
        "notebook": None,
    }


def score(ref, pred):
    expected = normalize_text(ref["text"])
    got = normalize_text(pred["text"])
    edits = Levenshtein.editops(expected, got)
    words = expected.split()
    stats = {
        "chars": len(expected),
        "words": len(words),
        "charErrors": len(edits),
        "wordErrors": Levenshtein.distance(words, got.split()),
        "strictChars": len(ref["text"]),
        "strictErrors": Levenshtein.distance(ref["text"], pred["text"]),
        "deletions": sum(op.tag == "delete" for op in edits),
        "insertions": sum(op.tag == "insert" for op in edits),
        "substitutions": sum(op.tag == "replace" for op in edits),
    }
    fields = metadata(pred)
    if "dates" in ref:
        found = {v["value"] for v in fields["dates"]}
        truth = set(ref["dates"])
        stats.update(
            dateTotal=len(truth), dateHits=len(found & truth), dateExtra=len(found - truth)
        )
    if "pageNumber" in ref:
        found = fields["pageNumber"]
        number = found["value"] if found else None
        stats.update(
            numberTotal=int(ref["pageNumber"] is not None),
            numberHits=int(number is not None and number == ref["pageNumber"]),
            numberExtra=int(number is not None and number != ref["pageNumber"]),
        )
    if "topics" in ref:
        hint = fields["topicCandidate"]
        topics = {normalize_text(t).casefold() for t in ref["topics"]}
        stats.update(
            headings=len(topics),
            headingGuesses=int(bool(hint)),
            headingHits=int(bool(hint) and normalize_text(hint["value"]).casefold() in topics),
        )
    return stats


def pct(n, d):
    return round(n / d * 100, 2) if d else None


def summary(stats):
    def total(key):
        return sum(s.get(key, 0) for s in stats)

    def percentile(key, p):
        seq = [s[key] for s in stats if s.get(key) is not None]
        return round(float(np.percentile(seq, p)), 2) if seq else None

    return {
        "n": len(stats),
        "characters": total("chars"),
        "cer": pct(total("charErrors"), total("chars")),
        "wer": pct(total("wordErrors"), total("words")),
        "strictCer": pct(total("strictErrors"), total("strictChars")),
        "insertions": total("insertions"),
        "deletions": total("deletions"),
        "substitutions": total("substitutions"),
        "p50Ms": percentile("elapsedMs", 50),
        "p95Ms": percentile("elapsedMs", 95),
        "peakMiB": percentile("peakMiB", 100),
        "truncated": total("truncated"),
        "dateExact": pct(total("dateHits"), total("dateTotal")),
        "numberExact": pct(total("numberHits"), total("numberTotal")),
        "dateExtra": total("dateExtra"),
        "numberExtra": total("numberExtra"),
        "headingPrecision": pct(total("headingHits"), total("headingGuesses")),
        "headingRecall": pct(total("headingHits"), total("headings")),
        **{
            k: total(k)
            for k in (
                "dateTotal",
                "dateHits",
                "numberTotal",
                "numberHits",
                "headings",
                "headingHits",
                "headingGuesses",
            )
        },
    }


def detail(row, prediction):
    ref = prediction["text"]
    return {
        "id": row["id"],
        "source": row["source"],
        "variant": row["variant"],
        "elapsedMs": prediction["elapsedMs"],
        "peakMiB": prediction.get("peakMiB"),
        "truncated": bool(prediction.get("truncated")),
        "metadata": metadata(prediction),
        "normal": normalize_text(ref),
    }


def evaluate(dataset):
    base = data_path(dataset)
    from .runner import ENGINES, inputs, signature

    images = inputs(base)
    signatures = {}
    stale = 0
    truth = load(base / "truth.json") if (base / "truth.json").exists() else {}
    aggregates = defaultdict(list)
    details = []
    for row in images:
        ref = truth.get(row["id"])
        sha = digest(data_path(row["path"]))
        for dst in sorted((base / "results").glob("*/" + sha + ".json")):
            record = load(dst)
            if record.get("input") != sha:
                raise ValueError("Кадр изменился")
            engine = dst.parent.name
            if engine not in ENGINES:
                continue
            if engine not in signatures:
                signatures[engine] = signature(engine)
            if signatures[engine] != record.get("signature"):
                stale += 1
                continue
            item = detail(row, record)
            item.update(engine=engine, sha256=sha, lang=ref["lang"] if ref else None)
            if ref:
                item.update(score(ref, record))
                aggregates[engine, row["variant"], ref["lang"]].append(item)
            details.append(item)
    if stale:
        print(f"Устаревшие результаты исключены из сравнения · {stale}")
    if not details:
        raise ValueError("Нет актуальных результатов распознавания. Повтори запуск движка.")
    data = [
        {"engine": engine, "variant": variant, "language": lang, **summary(items)}
        for (engine, variant, lang), items in sorted(aggregates.items())
    ]
    dump(base / "scores.json", {"groups": data, "items": details, "stale": stale})
    gallery(base, images, details, truth)
    return data


def gallery(base, images, details, truth):
    """A standalone local comparison, without remote scripts, fonts or telemetry."""
    import os

    escape = html.escape
    blocks = []
    for row in images:
        id_ = row["id"]
        selected = [x for x in details if x["id"] == id_]
        if not selected:
            continue
        columns = []
        for item in selected:
            engine = item["engine"]
            result = load(base / "results" / engine / (item["sha256"] + ".json"))
            cer = pct(item.get("charErrors", 0), item.get("chars", 0))
            fields = item["metadata"]
            values = [v["value"] for v in fields["dates"]]
            number = fields["pageNumber"]
            label = f"CER {cer}%" if cer is not None else "Без эталона"
            if result.get("generated"):
                label += " · черновик модели, сверь с оригиналом"
            if item["truncated"]:
                label += " · достигнут лимит"
            columns.append(
                f"<article><h3>{escape(engine)} · {escape(label)}</h3>"
                f"<p>{item['elapsedMs']} мс · № {number['value'] if number else '—'} · "
                f"{escape(', '.join(values)) or 'даты не найдены'}</p>"
                f"<pre>{escape(result['text'])}</pre></article>"
            )
        img = quote(os.path.relpath(data_path(row["path"]), base))
        expected = truth.get(id_, {}).get("text")
        source = (
            f"<details><summary>Эталон</summary><pre>{escape(expected)}</pre></details>"
            if expected
            else ""
        )
        blocks.append(
            f'<section id="{escape(id_)}"><h2>{escape(id_)} · {escape(row["variant"])}</h2>'
            f'<div class="row"><article><a href="{img}"><img loading="lazy" alt="Страница" src="{img}"></a>{source}</article>'
            + "".join(columns)
            + "</div></section>"
        )
    doc = """<!doctype html><html lang="ru"><meta charset="utf-8">
    <meta name="viewport" content="width=device-width, initial-scale=1">
    <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; img-src 'self' file:;">
    <title>Notes Archive Buddy · Сравнение распознавания</title><style>
    body{font:15px/1.5 system-ui;background:#f5f5ed;color:#1c392e;margin:3vw}
    section{margin:2rem 0;scroll-margin-top:1rem}h2{font-weight:500;overflow-wrap:anywhere} h3{margin:0} p{color:#526859}
    summary,a{color:#15583e}summary{font-weight:650} section:target h2{color:#156044;font-weight:650}
    .row{display:grid;grid-auto-flow:column;grid-auto-columns:minmax(295px,1fr);gap:12px;overflow:auto}
    article{background:#fffefa;border:1px solid #dee1d6;border-radius:12px;padding:18px}
    pre{white-space:pre-wrap;overflow-wrap:anywhere;font:14px/1.55 system-ui;max-height:55vh;overflow:auto}
    img{width:100%;max-height:56vh;object-fit:contain}summary{cursor:pointer}
    @media(min-width:850px){.row article:first-child{position:sticky;left:0;box-shadow:3px 0px 0px #e4e9e0}}
    @media(max-width:650px){.row{grid-auto-flow:row;grid-template-columns:minmax(0,1fr)}article{min-width:0}}
    </style><h1>Notes Archive Buddy · Сравнение распознавания</h1>
    <p>Слева входной снимок. Нажми на него для увеличения. Значение CER показывает число правок на 100 знаков эталона. Меньше — лучше.</p>"""
    atomic_write(base / "compare.html", (doc + "".join(blocks) + "</html>").encode())
