"""Compare ORB and Vision FeaturePrint on independent synthetic cover sessions."""

from __future__ import annotations

import argparse
import os
import time
from collections import defaultdict

import cv2 as cv
import numpy as np

from .engines import Vision
from .files import VAR, atomic_write, dump
from .vision import encode, fit

BASE = VAR / "identity"
BOOKS = ("forest", "ochre", "twin-a", "twin-b", "other", "other-blue")
KNOWN = BOOKS[:4]
GROUPS = {"enrolment": 2, "validation": 4, "exploration": 6, "holdout": 6}


def make_cover(book):
    """The two blue twins and a previously unseen blue cover have the same appearance."""
    image = np.zeros((626, 444, 3), np.uint8)
    blue = book in ("twin-a", "twin-b", "other-blue")
    image[:] = (139, 86, 50) if blue else ((87, 100, 193) if book == "ochre" else (76, 113, 67))
    cv.rectangle(image, (9, 9), (434, 616), (138, 163, 179), 2)
    cv.line(image, (394, 1), (394, 625), (36, 63, 57), 9)
    if not blue:
        # Two different covers share a base colour. Colour alone cannot identify a book.
        rng = np.random.default_rng({"forest": 41, "other": 27, "ochre": 154}[book])
        for _ in range(49):
            x, y = map(int, rng.integers([90, 100], [340, 353]))
            radius = int(rng.integers(3, 21))
            cv.circle(
                image, (x, y), radius, (179, 209, 228), int(rng.choice([1, 2, 3])), cv.LINE_AA
            )
        cv.putText(
            image,
            book.upper(),
            (106, 466),
            cv.FONT_HERSHEY_PLAIN,
            2.5,
            (191, 218, 234),
            2,
            cv.LINE_AA,
        )
    return image


def make_samples():
    samples = []
    for session, (split, shots) in enumerate(GROUPS.items()):
        for i, book in enumerate(KNOWN if split == "enrolment" else BOOKS):
            cover = make_cover(book)
            for j in range(shots):
                rng = np.random.default_rng(5700 + 1000 * session + 90 * i + j)
                src = np.float32([[0, 0], [443, 0], [443, 625], [0, 625]])
                dst = src + np.float32([30, 36]) + rng.uniform(-24, 24, (4, 2)).astype(np.float32)
                img = cv.warpPerspective(
                    cover,
                    cv.getPerspectiveTransform(src, dst),
                    (504, 698),
                    borderValue=(85, 74, 59),
                )
                img = cv.convertScaleAbs(
                    img, alpha=rng.uniform(0.72, 1.16), beta=rng.uniform(-5, 16)
                )
                img = np.clip(img.astype(np.float32) + rng.normal(0, 2, img.shape), 0, 255).astype(
                    np.uint8
                )
                if split != "enrolment" and j == 1:
                    cv.ellipse(img, (432, 490), (67, 199), 30, 0, 360, (79, 136, 204), -1)
                path = BASE / split / f"{i}-{j}.jpg"
                atomic_write(path, encode(img, ".jpg", 91))
                samples.append(
                    {
                        "path": path,
                        "split": split,
                        "book": book,
                        "distinguishable": book in KNOWN[:2],
                        "unknown": book not in KNOWN,
                        "partial": split != "enrolment" and j == 1,
                    }
                )
    return samples


def appearance(image):
    """Report observed colour only. Neither a brand nor an instance follows from it."""
    small = fit(image, 420)
    h, w = small.shape[:2]
    patch = small[h // 5 : 4 * h // 5, w // 4 : 3 * w // 4]
    median = np.median(patch.reshape(-1, 3), axis=0).astype(np.uint8)
    hue, saturation, value = cv.cvtColor(median[None, None, :], cv.COLOR_BGR2HSV)[0, 0]
    if saturation < 36 or value < 35:
        return "neutral"
    if 34 <= hue < 89:
        return "green"
    if 89 <= hue < 135:
        return "blue"
    if 3 <= hue < 34:
        return "warm"
    return "other"


def descriptor(image):
    points, desc = cv.ORB_create(nfeatures=800, fastThreshold=16).detectAndCompute(
        cv.cvtColor(image, cv.COLOR_BGR2GRAY), None
    )
    return np.float32([p.pt for p in points]), desc


def similarity(query, ref):
    xyz, a = query
    uv, b = ref
    if a is None or b is None or min(len(a), len(b)) < 10:
        return 0.0
    matches = cv.BFMatcher(cv.NORM_HAMMING).knnMatch(a, b, k=2)
    good = [m for m, n in matches if m.distance < 0.72 * n.distance]
    if len(good) < 8:
        return 0.0
    left = np.float32([xyz[m.queryIdx] for m in good])
    right = np.float32([uv[m.trainIdx] for m in good])
    _, valid = cv.findHomography(left, right, cv.RANSAC, 4.0)
    if valid is None:
        return 0.0
    # Seven inliers on a plain cover with 14 features are not stronger evidence
    # than hundreds of spatially consistent matches on a distinctive cover.
    return float(valid.sum()) / 800


def ranked(scores, references):
    result = defaultdict(list)
    for score, ref in zip(scores, references, strict=True):
        result[ref["book"]].append(score)
    return sorted(
        ({"book": book, "score": max(values)} for book, values in result.items()),
        key=lambda item: -item["score"],
    )


def decision(candidates, minimum, margin):
    first, second = candidates[:2]
    if first["score"] < minimum:
        return "unknown"
    if first["score"] - second["score"] <= margin:
        return "ambiguous"
    return first["book"]


def calibrate(rows):
    """Choose both thresholds on validation only, including visually identical negatives."""
    if not rows or any(r["split"] != "validation" for r in rows):
        raise ValueError("Пороги подбираются только на validation")
    scores = {r["ranking"][0]["score"] for r in rows}
    margins = {r["ranking"][0]["score"] - r["ranking"][1]["score"] for r in rows}

    def cuts(values):
        values = sorted({0.0, *values, 1.0})
        return [0.0, *((a + b) / 2 for a, b in zip(values[:-1], values[1:], strict=True)), 1.0001]

    best = None
    for score in cuts(scores):
        for gap in cuts(margins):
            hits = 0
            for row in rows:
                assigned = decision(row["ranking"], score, gap)
                if assigned not in ("unknown", "ambiguous"):
                    if not row["distinguishable"] or row["book"] != assigned:
                        break
                    hits += 1
            else:
                best = max(best or (0.0, 0.0, 0.0), (hits, score, gap))
    return best[1:]


def measure(rows, thresholds):
    hold = [r for r in rows if r["split"] == "holdout"]
    distinguishable = [r for r in hold if r["distinguishable"]]
    for row in rows:
        row["decision"] = decision(row["ranking"], *thresholds)
    assigned = [r for r in hold if r["decision"] not in ("ambiguous", "unknown")]
    times = [r["ms"] for r in hold]
    return {
        "minScore": thresholds[0],
        "margin": thresholds[1],
        "n": len(hold),
        "auto": len(assigned),
        "manual": len(hold) - len(assigned),
        "incorrect": sum(r["decision"] != r["book"] for r in assigned),
        "indistinguishableAuto": sum(not r["distinguishable"] for r in assigned),
        "unknownAuto": sum(r["unknown"] for r in assigned),
        "distinct": len(distinguishable),
        "unknown": sum(r["unknown"] for r in hold),
        "distinctCorrect": sum(r["decision"] == r["book"] for r in distinguishable),
        "distinctTop1": sum(r["ranking"][0]["book"] == r["book"] for r in distinguishable),
        "distinctTop2": sum(
            r["book"] in [k["book"] for k in r["ranking"][:2]] for r in distinguishable
        ),
        "p50Ms": round(float(np.median(times)), 2),
        "p95Ms": round(float(np.percentile(times, 95)), 2),
    }


def benchmark(samples, apple=None):
    references = [x for x in samples if x["split"] == "enrolment"]
    ref_files = [str(r["path"]) for r in references]
    descriptors = [descriptor(cv.imread(p)) for p in ref_files] if not apple else []
    rows = []
    for sample in samples:
        if sample["split"] == "enrolment":
            continue
        path = sample["path"]
        begin = time.perf_counter()
        image = cv.imread(str(path))
        if apple:
            distances = apple.call("compare", path, references=ref_files)["distances"]
            scores = [1 / (1 + d) for d in distances]
        else:
            desc = descriptor(image)
            scores = [similarity(desc, r) for r in descriptors]
        ranking = ranked(scores, references)
        rows.append(
            {
                **sample,
                "path": str(path.relative_to(VAR)),
                "scores": scores,
                "ranking": ranking,
                "ms": round((time.perf_counter() - begin) * 1000, 2),
                "colour": appearance(image),
            }
        )
    thresholds = calibrate([r for r in rows if r["split"] == "validation"])
    return {"metrics": measure(rows, thresholds), "items": rows}


def geometry(apple):
    """Compare document edges on the same original 1080p frames, including misses."""
    stats = []
    for clip in sorted((VAR / "projected").glob("*.avi")):
        video = cv.VideoCapture(str(clip))
        from .vision import detect

        try:
            for frame_id in (10, 26, 49, 87, 105):
                video.set(cv.CAP_PROP_POS_FRAMES, frame_id)
                ok, image = video.read()
                if not ok:
                    continue
                h, w = image.shape[:2]
                dst = BASE / "frames" / f"{clip.stem}-{frame_id}.png"
                atomic_write(dst, encode(image))
                result = apple.call("document", dst)
                quad = detect(image)
                observed = quad / [w, h] if quad is not None else None
                # Ground truth is only consulted after both detectors return.
                width = 0.888 * h * 1800 / 1250
                x = (w - width) * 0.5
                y = h * (1 - 0.888) / 2
                reference = np.float32(
                    [
                        [x + 13, y],
                        [x + width - 11, y + 10],
                        [x + width, y + 0.888 * h - 5],
                        [x, y + 0.888 * h],
                    ]
                )

                def error(q, w=w, h=h, reference=reference):
                    if q is None:
                        return None
                    return round(
                        float(np.linalg.norm(np.float32(q) * [w, h] - reference, axis=1).mean()), 2
                    )

                stats.append(
                    {
                        "source": clip.stem,
                        "frame": frame_id,
                        "vision": error(result["quad"]),
                        "portable": error(observed),
                        "confidence": result.get("confidence"),
                    }
                )
        finally:
            video.release()
    dump(BASE / "geometry.json", stats)


def main(vision=False):
    os.umask(0o077)
    samples = make_samples()
    rows = {"orb": benchmark(samples)}
    if vision:
        apple = Vision()
        try:
            rows["featureprint"] = benchmark(samples, apple)
            rows["featureprint"]["revision"] = apple.info["featureRevision"]
            geometry(apple)
        finally:
            apple.close()
    dump(BASE / "results.json", rows)
    for name, item in rows.items():
        print(name, item["metrics"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--vision", action="store_true")
    main(parser.parse_args().vision)
