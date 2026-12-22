"""Deterministic notebook fixtures and camera replays. They test plumbing, not handwriting."""

from __future__ import annotations

import json
import sys

import cv2 as cv
import numpy as np
from PIL import Image, ImageDraw, ImageFont

from .files import VAR, atomic_write, dump, load, private_dir
from .vision import encode

RU = (
    ("Планы на май", "Утром пройтись по парку", "Передать книги в библиотеку"),
    ("Поездка на север", "Проверить время поезда", "Собрать рюкзак и карту"),
    ("Список на вечер", "Купить красные яблоки", "Записаться к врачу"),
    ("Изучение языка", "Повторить новые слова", "Слушать рассказ о море"),
    ("Лекции по истории", "Найти план старого города", "Нарисовать схему улиц"),
    ("Выходные за городом", "Проверить прогноз погоды", "Подготовить велосипед"),
)
EN = (
    ("Baking bread", "Try a new recipe", "Buy flour on the way home"),
    ("Train to the lake", "Find a window seat", "See the lights at sunset"),
    ("Reading notes", "Return the library books", "Take the long way back"),
    ("Music practice", "Start with a warmup", "Play the piece slowly"),
    ("Plans for spring", "Sow basil by the window", "Mark the sunny days"),
    ("Packing list", "Bring a hat and a map", "Charge the camera"),
)


def font(size):
    for name in ("/System/Library/Fonts/Supplemental/Arial.ttf", "DejaVuSans.ttf", "arial.ttf"):
        try:
            return ImageFont.truetype(name, size)
        except OSError:
            pass
    raise RuntimeError("Для синтетических страниц нужен Arial или DejaVu Sans")


def paper(i):
    canvas = Image.new("RGB", (730, 1000), (248, 246, 238))
    d = ImageDraw.Draw(canvas)
    for y in range(40, 980, 28):
        for x in range(28, 710, 28):
            d.ellipse((x, y, x + 1, y + 1), fill="#ceccc4")
    index = i // 2 % len(RU)
    lang = ("ru", "en", "mixed")[i % 3]
    content = list((EN if lang == "en" else RU)[index])
    if lang == "mixed":
        content[-1] = EN[(index + 1) % len(EN)][-1]
    day = f"{12 + i % 14:02d}.{(11 + i // 6 - 1) % 12 + 1:02d}"
    dates = [day] if i % 7 != 6 else []
    if i % 4 == 0:
        dates.append("27.11")
    lines = []
    color = "#192d47"

    def line(x, y, txt, sz=34):
        d.text((x, y), txt, fill=color, font=font(sz))
        lines.append(txt)

    if dates:
        line(58, 55, "Datum " + dates[0], 30)
    line(57, 165, content[0], 40)
    w = round(d.textlength(content[0], font=font(40)))
    d.line([(58, 224), (58 + w, 224)], fill="#487d68", width=4)
    y = 285
    for j, text in enumerate(content[1:]):
        if j:
            y += 65 + 17 * (i % 5)
        if j and len(dates) > 1:
            line(58, y, dates[1])
            y += 70
        line(64, y, text)
        y += 51
    # Coloured underlines and an asymmetric, non-text sketch provide distinct page texture.
    rng = np.random.default_rng(100 + i)
    start = (87 + i * 29) % 430
    for _ in range(3 + i % 5):
        x = start + int(rng.integers(0, 155))
        y = int(rng.integers(701, 790))
        d.ellipse((x, y, x + 48, y + 48), outline="#557b67", width=4)
    number = 38 + i if i % 8 != 7 else None
    if number is not None:
        line(52 if not i % 2 else 634, 913, str(number), 30)
    return cv.cvtColor(np.asarray(canvas), cv.COLOR_RGB2BGR), {
        "text": "\n".join(lines),
        "lang": lang,
        "dates": dates,
        "pageNumber": number,
        "topics": [content[0]],
        "side": "left" if i % 2 == 0 else "right",
    }


def scene(
    left, right=None, *, size=(1920, 1080), jitter=0, blur=0, hand=False, light=1.0, partial=False
):
    """Project paper into a known camera plane with a mild keystone and a fold."""
    w, h = size
    spread = left.copy() if right is None else np.hstack((left, right))
    sh, sw = spread.shape[:2]
    if right is not None:
        x = left.shape[1]
        for i in range(-16, 17):
            spread[:, x + i] = (spread[:, x + i] * (0.62 + 0.38 * abs(i) / 16)).astype(np.uint8)
    src = np.float32([[0, 0], [sw - 1, 0], [sw - 1, sh - 1], [0, sh - 1]])
    width = min(0.9 * w, 0.888 * h * sw / sh)
    height = width * sh / sw
    x = (w - width) * 0.5
    y = (h - height) * 0.5
    dst = np.float32(
        [[x + 13, y], [x + width - 11, y + 10], [x + width, y + height - 5], [x, y + height]]
    )
    dst += [jitter, jitter / 2]
    if partial:
        dst[:, 0] -= x + width * 0.16
    img = cv.warpPerspective(
        spread, cv.getPerspectiveTransform(src, dst), (w, h), borderValue=(48, 69, 79)
    )
    if hand:
        cv.ellipse(
            img,
            (int(w * 0.29), int(h * 0.77)),
            (int(w * 0.081), int(h * 0.24)),
            30,
            0,
            360,
            (93, 148, 205),
            -1,
        )
    if light != 1:
        img = cv.convertScaleAbs(img, alpha=light)
    if blur:
        img = cv.GaussianBlur(img, (0, 0), blur)
    return img


def movie(directory, pages, *, size=(1280, 720), name="turns.avi", fps=8):
    path = directory / name
    private_dir(directory)
    video = cv.VideoWriter(str(path), cv.VideoWriter_fourcc(*"MJPG"), fps, size)
    if not video.isOpened():
        raise ValueError("Нет кодека MJPEG")
    try:
        for i in [0, 1, 2, 1, 3, 4]:
            a, b = pages[i * 2 : i * 2 + 2]
            sharp = scene(a, b, size=size)
            blurred = cv.GaussianBlur(sharp, (0, 0), 7)
            for _ in range(9 if i == 2 else 3):
                video.write(blurred)
            if i == 3:
                obstacle = scene(a, b, size=size, hand=True)
                for _ in range(8):
                    video.write(obstacle)
            for j in range(13):
                tx = (j % 3) - 1
                video.write(cv.warpAffine(sharp, np.float32([[1, 0, tx], [0, 1, 0]]), size))
    finally:
        video.release()
    return path


def synthetic():
    folder = VAR / "fixtures"
    rows = []
    truth = {}
    pages = []
    for i in range(24):
        image, label = paper(i)
        key = f"page-{i + 1:02d}"
        path = folder / (key + ".png")
        atomic_write(path, encode(image))
        pages.append(image)
        rows.append(
            {
                "id": key,
                "page": key,
                "source": "font",
                "variant": "original",
                "path": str(path.relative_to(VAR)),
            }
        )
        truth[key] = label
    dump(folder / "inputs.json", rows)
    dump(folder / "truth.json", truth)
    movie(folder, pages)
    print("Фикстуры · 24 страницы со шрифтом, 5 разворотов, возврат, смаз и препятствие")


def controlled():
    """Same handwriting at scan/photo resolution and inside a 1080p two-page frame."""
    folder = VAR / "projected"
    public = VAR / "public"
    originals = [x for x in load(public / "inputs.json") if x["variant"] == "original"]
    labels = load(public / "truth.json")
    rows = []
    truth = {}
    statistics = []
    for lang in ("ru", "en"):
        selected = [row for row in originals if labels[row["id"]]["lang"] == lang]
        pages = []
        for row in selected:
            image = cv.imread(str(VAR / row["path"]))
            h, w = image.shape[:2]
            scale = min(870 / w, 1220 / h)
            shrunk = cv.resize(
                image, (round(w * scale), round(h * scale)), interpolation=cv.INTER_AREA
            )
            page = np.full((1250, 900, 3), 245, np.uint8)
            h, w = shrunk.shape[:2]
            page[(1250 - h) // 2 : (1250 - h) // 2 + h, (900 - w) // 2 : (900 - w) // 2 + w] = (
                shrunk
            )
            pages.append(page)
        if lang == "ru":
            sideways(selected, pages, labels)
        path = movie(folder, pages, size=(1920, 1080), name=lang + ".avi")
        from .capture import replay

        s = replay(path, base=folder / "sessions")
        ordered = []
        # Sample by time slots, not by success ordinal, so a miss cannot shift the ground truth.
        slot = 0
        for index in [0, 1, 2, 1, 3, 4]:
            stop = slot + 16 + (6 if index == 2 else 0) + (8 if index == 3 else 0)
            candidates = [e for e in s.active if slot / 8 <= e["timestamp"] < stop / 8]
            if index not in ordered and len(candidates) == 1:
                item = candidates[0]
                for j, side in enumerate(("left", "right")):
                    if side not in item["pages"]:
                        continue
                    original = selected[index * 2 + j]
                    key = original["id"]
                    pagepath = s.path / item["id"] / item["pages"][side]
                    rows.append(
                        {
                            "id": key,
                            "page": original["page"],
                            "source": original["source"],
                            "variant": "video1080",
                            "path": str(pagepath.relative_to(VAR)),
                        }
                    )
                    truth[key] = labels[key]
            ordered.append(index)
            slot = stop
        statistics.append(
            {"lang": lang, **s.summary(), "matched": sum(t["lang"] == lang for t in truth.values())}
        )
    dump(folder / "inputs.json", rows)
    dump(folder / "truth.json", truth)
    dump(folder / "capture.json", statistics)
    print(json.dumps(statistics, ensure_ascii=False))


def processing():
    """Measure page order, perspective and illumination on the exact same video frames."""
    projected = VAR / "projected"
    images = load(projected / "inputs.json")
    labels = load(projected / "truth.json")
    rows, truth = [], {}
    groups = {}
    for row in images:
        page = VAR / row["path"]
        groups.setdefault(page.parent, {})[page.stem] = row
        light = page.with_name(page.stem + "-light.png")
        rows.append({**row, "variant": "light", "path": str(light.relative_to(VAR))})
        truth[row["id"]] = labels[row["id"]]
    for folder, pages in groups.items():
        if set(pages) != {"left", "right"}:
            raise ValueError("Сравнивать можно только полные развороты")
        left, right = pages["left"], pages["right"]
        a, b = labels[left["id"]], labels[right["id"]]
        if a["lang"] != b["lang"] or left["source"] != right["source"]:
            raise ValueError("Перепутаны источники разворота")
        combined = {"text": a["text"] + "\n" + b["text"], "lang": a["lang"]}
        manifest = load(folder / "frame.json")
        for key, variant in [("original", "raw-spread"), ("corrected", "deskew")]:
            path = folder / manifest[key]
            pair = left["page"] + "--" + right["page"]
            image_id = pair + "-" + variant
            rows.append(
                {
                    "id": image_id,
                    "variant": variant,
                    "source": left["source"],
                    "page": pair,
                    "path": str(path.relative_to(VAR)),
                }
            )
            truth[image_id] = combined
    dest = VAR / "processing"
    dump(dest / "inputs.json", rows)
    dump(dest / "truth.json", truth)
    print(f"Варианты · {len(groups)} разворотов, {len(rows)} изображений")


def sideways(originals, pages, labels):
    """Same physical height in landscape, one sheet on its side instead of a spread."""
    from .vision import analyze, decode_camera

    folder = VAR / "sideways"
    inputs = []
    truth = {}
    for row, page in zip(originals, pages, strict=True):
        frame = scene(cv.rotate(page, cv.ROTATE_90_CLOCKWISE))
        corrected = cv.rotate(
            decode_camera(encode(frame, ".jpg", 93)), cv.ROTATE_90_COUNTERCLOCKWISE
        )
        analysis = analyze(corrected, mode="single")
        if analysis.reason is not None:
            print(f"Одна страница · пропуск {row['id']} · {analysis.reason}")
            continue
        filename = folder / (row["id"] + ".png")
        atomic_write(filename, encode(analysis.color))
        inputs.append({**row, "path": str(filename.relative_to(VAR)), "variant": "sideways1080"})
        truth[row["id"]] = labels[row["id"]]
    dump(folder / "inputs.json", inputs)
    dump(folder / "truth.json", truth)


if __name__ == "__main__":
    if "processing" in sys.argv:
        processing()
    elif "projected" in sys.argv:
        controlled()
    else:
        synthetic()
