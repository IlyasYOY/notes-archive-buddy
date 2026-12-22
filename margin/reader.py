"""Make an offline reading desk for explicitly selected pairs of private photos.

Inference runs separately. Each engine sees only its own input. This step is
allowed to consult the fragment list, and copies predictions verbatim.
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import json
import os
import re
from pathlib import Path
from statistics import median
from urllib.parse import quote

from .files import ROOT, atomic_write, data_path, digest, dump, load, private_dir, within
from .runner import signature

# Short names are also the permanent file names for plain-text exports.
READERS = {
    "vision": ("Apple Vision", "vision", "color"),
    "light": ("Vision · свет", "vision", "light"),
    "pp": ("PP-OCRv5", "pp", "color"),
    "pp6": ("PP-OCRv6", "pp6", "color"),
    "crnn": ("CRNN", "crnn", "color"),
    "qwen": ("Qwen3-VL 4B", "qwen", "color"),
}
SIDES = {"left": "слева", "right": "справа", "single": "отдельная страница"}


def canonical(s):
    return re.sub("[^а-яёa-z0-9]", "", s.lower())


class Readings:
    """Resolve a declared page, never scan camera folders or infer a page from its text."""

    def __init__(self, folder):
        self.folder = folder
        self.sheets = within(folder, "sheets")
        self.inputs = {}
        for item in load(within(self.sheets, "inputs.json")):
            key = (item["page"], item["variant"])
            if key in self.inputs:
                raise ValueError("Несколько изображений для одной страницы")
            self.inputs[key] = item["path"]
        self.checked = {}
        self.signatures = {}

    def image(self, page, variant):
        image = within(self.folder, data_path(self.inputs[page, variant]))
        if image not in self.checked:
            self.checked[image] = digest(image)
        return image, self.checked[image]

    def result(self, output, page, method, labels):
        _, engine, variant = READERS[method]
        image, sha = self.image(page, variant)
        source = within(self.sheets, f"results/{engine}/{sha}.json")
        if not source.is_file():
            raise ValueError(f"Нет результата {engine} для выбранного снимка")
        if engine not in self.signatures:
            self.signatures[engine] = signature(engine)
        item = load(source)
        if item.get("input") != sha or item.get("signature") != self.signatures[engine]:
            raise ValueError(f"Устаревший результат {engine}")
        text = item["text"]
        normal = canonical(text)
        stop = (
            "Повторяющийся вывод"
            if item.get("repeated")
            else "Достигнут лимит токенов"
            if item.get("truncated")
            else ""
        )
        return dict(
            text=text,
            image=quote(os.path.relpath(image, output)),
            hits=[bool(canonical(w)) and canonical(w) in normal for w in labels],
            elapsed=item["elapsedMs"],
            generated=bool(item.get("generated")),
            stop=stop,
        )


def visual_readings(folder, current, rows):
    """Load only explicitly indexed visual drafts, separately for each privacy group."""
    directory = within(folder, "self")
    manifest = within(directory, "manifest.json")
    if not manifest.exists():
        return {}
    data = load(manifest)
    if data.get("version") != 1 or set(data["pages"]) != {r["id"] for r in rows}:
        raise ValueError("Другой набор страниц в расшифровке")
    texts = {}
    for page, recorded in data["pages"].items():
        if not re.fullmatch(r"[a-zA-Z0-9_-]+", page):
            raise ValueError("Недопустимый идентификатор страницы")
        path = within(directory, page + ".txt")
        _, sha = current.image(page, "color")
        if sha != recorded["image"] or digest(path) != recorded["text"]:
            raise ValueError("Снимок или расшифровка изменились после сверки")
        texts[page] = path.read_bytes().decode("utf-8")
    return texts


def visual_result(text, labels):
    normal = canonical(text)
    # Do not join the words to either side of a gap when counting confident matches.
    certain = [canonical(s) for s in re.split(r"\[[^\]]*\]", text)]
    terms = [canonical(label) for label in labels]
    return dict(
        text=text,
        hits=[bool(word) and word in normal for word in terms],
        certain=[bool(word) and any(word in part for part in certain) for word in terms],
    )


def counts(fields):
    cyr = [v for w, v, _ in fields if len(canonical(w)) >= 4 and re.search("[а-яё]", canonical(w))]
    outside = [v for _, v, idx in fields if not idx]
    return dict(
        n=len(fields),
        hits=sum(v for _, v, _ in fields),
        long=len(cyr),
        longHits=sum(cyr),
        outside=len(outside),
        outsideHits=sum(outside),
    )


def compare_visual(pages):
    """A union is an upper bound for the local readers, not another OCR engine."""
    visual, certain, local = [], [], []
    for p in pages:
        if not p["pair"]:
            continue
        for i, label in enumerate(p["labels"]):
            visual.append((label, p["codex"]["hits"][i], p["index"]))
            certain.append((label, p["codex"]["certain"][i], p["index"]))
            hit = any(r["hits"][i] for r in p["phone"].values())
            local.append((label, hit, p["index"]))
    return dict(codex=counts(visual), certain=counts(certain), local=counts(local))


def summarize(pages, methods):
    paired = [p for p in pages if p["pair"] and p["labels"]]
    totals = {}
    for method in methods:
        sets = {}
        for key in ("camera", "phone"):
            records = [p[key][method] for p in paired]
            if not records:
                continue
            fields = [
                (a, hit, p["index"])
                for p, r in zip(paired, records, strict=True)
                for a, hit in zip(p["labels"], r["hits"], strict=True)
            ]
            sets[key] = dict(
                **counts(fields),
                stops=sum(bool(r["stop"]) for r in records),
                medianMs=round(median(r["elapsed"] for r in records), 2),
            )
        if sets:
            old = [v for p in paired for v in p["camera"][method]["hits"]]
            now = [v for p in paired for v in p["phone"][method]["hits"]]
            sets["retained"] = sum(a and b for a, b in zip(old, now, strict=True))
            totals[method] = sets
    return totals


def export_text(output, pages, methods):
    # Headers and separators live outside the raw OCR strings, including for truncated answers.
    texts = private_dir(within(output, "texts"))
    all_pages = []
    by_engine = {method: [] for method in methods}
    for page in pages:
        for method in methods:
            r = page["phone"][method]
            notes = [page["title"], READERS[method][0]]
            if r["generated"]:
                notes.append("генеративный черновик")
            if r["stop"]:
                notes.append(r["stop"])
            block = "── " + " · ".join(notes) + " ──\n\n" + r["text"]
            by_engine[method].append(block)
            all_pages.append(block)
    for key, blocks in {**by_engine, "all": all_pages}.items():
        atomic_write(within(texts, key + ".txt"), ("\n\n\n".join(blocks) + "\n").encode())


def export_visual(output, pages):
    blocks = [
        "Визуальная расшифровка Codex по фотографиям с телефона. Сверяй с оригиналом.\n"
        "[слово?] — предположение, […] — пропуск, ~~текст~~ — зачёркнуто в тетради.\n"
        "Возможны ошибки и в словах без пометок."
    ]
    for page in pages:
        text = page["codex"]["text"]
        blocks.append("── " + page["title"] + " ──\n\n" + (text or "[Нет читаемой записи]"))
    atomic_write(within(output, "texts/codex.txt"), ("\n\n\n".join(blocks) + "\n").encode())


def render(output, data):
    template = (ROOT / "web/reader.html").read_text()
    script = (ROOT / "web/reader.js").read_text()
    token = base64.b64encode(hashlib.sha256(script.encode()).digest()).decode()
    # OCR may contain any HTML, including the closing tag of a script element.
    payload = json.dumps(data, ensure_ascii=False, allow_nan=False).replace("<", r"\u003c")
    html = (
        template.replace("{{HASH}}", token)
        .replace("{{SCRIPT}}", script)
        .replace("{{DATA}}", payload)
    )
    atomic_write(within(output, "index.html"), html.encode())


def build(folder, reference, methods=None):
    methods = list(methods or READERS)
    private = data_path("private")
    folder = within(private, data_path(folder))
    reference = within(private, data_path(reference))
    current, old = Readings(folder), Readings(reference)
    labels = load(within(reference, "manual-review.json"))
    rows = load(within(folder, "pairs.json"))
    for key in ("id", "paired"):
        ids = [r[key] for r in rows if r[key]]
        if len(ids) != len(set(ids)):
            raise ValueError("Одна страница участвует в сравнении дважды")
    groups = {False: [], True: []}
    for row in rows:
        if row["match"] not in ("paired", "restricted", "independent", "sparse"):
            raise ValueError("Незнакомый тип страницы")
        if (row["match"] == "paired") != bool(row["paired"]):
            raise ValueError("Неоднозначное сопоставление страниц")
        groups[row["match"] == "restricted"].append(row)
    if not groups[False]:
        raise ValueError("Нет страниц для основного отчёта")
    for separate in [True, False]:
        if not groups[separate]:
            continue
        output = private_dir(within(folder, "separate" if separate else "reader"))
        visual = visual_readings(output if separate else folder, current, groups[separate])
        pages = []
        for row in groups[separate]:
            pair = row["paired"]
            anchors = labels.get(pair, []) if pair else []
            phone = {k: current.result(output, row["id"], k, anchors) for k in methods}
            camera = {k: old.result(output, pair, k, anchors) for k in methods} if pair else {}
            pages.append(
                dict(
                    id=row["id"],
                    title=f"{row['source']} · {SIDES[row['part']]}",
                    labels=anchors,
                    pair=pair,
                    phone=phone,
                    camera=camera,
                    sparse=row["match"] == "sparse",
                    index=bool(row.get("index")),
                )
            )
            if visual:
                pages[-1]["codex"] = visual_result(visual[row["id"]], anchors)
        stats = summarize(pages, methods)
        data = dict(
            pages=pages,
            stats=stats,
            separate=separate,
            others=bool(groups[True]),
            methods={k: READERS[k][0] for k in methods},
        )
        export_text(output, pages, methods)
        if visual:
            data["review"] = compare_visual(pages)
            dump(within(output, "codex-summary.json"), data["review"])
            export_visual(output, pages)
        render(output, data)
        dump(within(output, "summary.json"), stats)
    return within(folder, "reader/index.html")


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser()
    parser.add_argument("folder", type=Path)
    parser.add_argument("reference", type=Path)
    args = parser.parse_args()
    print(build(args.folder, args.reference))
