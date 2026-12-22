"""Public handwriting cases, with labels in a separate, evaluation-only file."""

from __future__ import annotations

from collections import defaultdict

from .files import ROOT, VAR, digest, dump, load
from .sources import PUBLIC


def prepare():
    files = load(ROOT / "samples.lock.json")
    samples = PUBLIC / "samples"
    for entry in files:
        path = samples / entry["dest"]
        if not path.is_file() or digest(path) != entry["sha256"]:
            raise ValueError("Сначала выполни make samples")
    images = []
    truth = {}
    for entry in files:
        p = samples / entry["dest"]
        if p.suffix not in {".jpg", ".png"}:
            continue
        if entry["archive"] == "ru":
            key, kind = p.stem.rsplit("_", 1)
            lang = "ru"
            text = (samples / (key + ".txt")).read_text(encoding="utf-8-sig").strip()
            variant = "original" if kind == "scan" else kind
            source = "HWR200"
        else:
            key = p.stem
            lang = "en"
            lines = defaultdict(list)
            for word in load(p.with_suffix(".json")):
                lines[word["line_idx"]].append(word["text"])
            text = "\n".join(" ".join(lines[i]) for i in sorted(lines))
            variant = "original"
            source = "GNHK"
        images.append(
            {
                "id": p.stem,
                "path": str(p.relative_to(VAR)),
                "variant": variant,
                "page": key,
                "source": source,
            }
        )
        truth[p.stem] = {"text": text, "lang": lang}
    images.sort(key=lambda row: (row["variant"] != "original", row["variant"], row["id"]))
    # Interleave languages so even an interrupted run gives a useful first diagnostic.
    originals = [x for x in images if x["variant"] == "original"]
    n = len(originals) // 2
    images[: len(originals)] = [
        el for pair in zip(originals[:n], originals[n:], strict=True) for el in pair
    ]
    dump(PUBLIC / "inputs.json", images)
    dump(PUBLIC / "truth.json", truth)
    print(f"Открытый набор · {len(originals)} страниц, {len(images)} изображений")


if __name__ == "__main__":
    prepare()
