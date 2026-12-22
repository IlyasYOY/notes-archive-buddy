"""Render only the fixed public and synthetic benchmarks. Never enumerate camera sessions."""

from __future__ import annotations

import html
import os
from collections import Counter
from statistics import mean
from urllib.parse import quote

from .files import ROOT, VAR, atomic_write, dump, load, within
from .metrics import pct

DATASETS = {
    "public": "Почерк из открытых наборов",
    "demo": "Через виртуальную камеру Chrome",
    "processing": "Этапы обработки разворота",
    "projected": "Разделённые страницы",
    "sideways": "Один лист боком",
    "fixtures": "Печатный контроль",
}
ENGINES = {
    "pp": "PP-OCRv5",
    "pp6": "PP-OCRv6 · кириллица",
    "vision": "Apple Vision",
    "crnn": "CRNN",
    "crnn-tight": "CRNN · узкая рамка",
    "vl": "PaddleOCR-VL",
    "qwen": "Qwen3-VL · черновик",
    "orb": "ORB",
    "featureprint": "FeaturePrint",
}
VARIANTS = {
    "original": "Исходник",
    "bright": "Светлое фото",
    "dark": "Тёмное фото",
    "raw-spread": "Весь кадр",
    "deskew": "Выровненный разворот",
    "video1080": "По страницам",
    "light": "По страницам + свет",
    "sideways1080": "Лист боком",
    "browser": "Из браузера",
    "replay": "Повтор ролика",
}
NOTES = {
    "public": "HWR200 · RU — сканы и два фото каждого листа. GNHK · EN — фотографии. CRNN для русского языка на EN служит отрицательным контролем.",
    "demo": "По 10 страниц HWR200 в каждом прогоне. Браузер сохраняет с камеры JPEG, повтор извлекает кадры из записи. Стабильный кадр может приходиться на разные моменты.",
    "processing": "Одни и те же кадры из смоделированного видео 1080p. Эталон целого разворота читается сначала слева, затем справа. Результаты по отдельным страницам ниже.",
    "projected": "Смоделированное видео 1080p. После исправления перспективы левая и правая страницы читаются независимо.",
    "sideways": "Русские сканы помещены по одному в смоделированный кадр 1080p с поворотом на 90°. Использовался JPEG вместо MJPEG.",
    "fixtures": "Вымышленные страницы набраны шрифтом. Они проверяют правила извлечения полей. Смешанные тексты здесь обозначены MIXED.",
}
COLOURS = {
    "forest": "green",
    "ochre": "warm",
    "twin-a": "blue",
    "twin-b": "blue",
    "other": "green",
    "other-blue": "blue",
}


def number(v):
    if v is None:
        return "—"
    if isinstance(v, float):
        return f"{v:.2f}".replace(".", ",")
    return str(v)


def collect(root):
    """Keep transcripts, paths, camera identifiers and individual predictions out of aggregates."""
    data = {"ocr": {}, "identity": {}, "geometry": {}, "capture": [], "cold": {}}
    for name in DATASETS:
        folder = within(root, name)
        if not (folder / "scores.json").exists():
            continue
        groups = load(folder / "scores.json")["groups"]
        data["ocr"][name] = sorted(
            groups,
            key=lambda r: (
                list(VARIANTS).index(r["variant"]),
                r["language"] != "ru",
                r["language"],
                r["cer"] if r["cer"] is not None else float("inf"),
            ),
        )
        for engine in sorted({r["engine"] for r in groups}):
            if engine not in ENGINES:
                raise ValueError("Незнакомый движок в отчёте")
            setup = folder / "results" / engine / "engine.json"
            if setup.is_file():
                data["cold"].setdefault(name, {})[engine] = load(setup)["initMs"]
    demo = root / "demo" / "clip.json"
    if demo.is_file():
        clip = load(demo)
        if clip["file"] in ("turns.webm", "turns.mp4") and (demo.parent / clip["file"]).exists():
            data["demo"] = {
                k: clip[k] for k in ("file", "width", "height", "frameRate", "matched", "frames")
            }
    capture = root / "projected" / "capture.json"
    if capture.is_file():
        fields = ["lang", "captures", "pages", "review", "warnings", "matched"]
        data["capture"] = [{k: row[k] for k in fields} for row in load(capture)]
    covers = root / "identity" / "results.json"
    if covers.is_file():
        for name, run in load(covers).items():
            hold = [r for r in run["items"] if r["split"] == "holdout"]
            correct = sum(COLOURS.get(r["book"]) == r["colour"] for r in hold)
            data["identity"][name] = {**run["metrics"], "colourHits": correct}
        geo = covers.with_name("geometry.json")
        if geo.is_file() and "featureprint" in data["identity"]:
            frames = load(geo)
            for method in ("portable", "vision"):
                errors = [x[method] for x in frames if x[method] is not None]
                if errors:
                    data["geometry"][method] = {
                        "success": len(errors),
                        "n": len(frames),
                        "meanPx": round(mean(errors), 2),
                    }
    return data


def examples(root):
    """Three points and one upper quartile per language, chosen by error, including failures."""
    src = root / "public"
    if not all((src / f).is_file() for f in ("inputs.json", "scores.json", "compare.html")):
        return ""
    items = load(src / "scores.json")["items"]
    rows = {r["id"]: r for r in load(src / "inputs.json")}
    cards = []
    for lang, preferred in [("ru", "crnn"), ("en", "vision")]:
        values = [
            x for x in items if x["lang"] == lang and x["variant"] == "original" and x.get("chars")
        ]
        engine = preferred if any(x["engine"] == preferred for x in values) else "pp"
        chosen = sorted(
            (x for x in values if x["engine"] == engine), key=lambda x: x["charErrors"] / x["chars"]
        )
        for i in sorted({round(f * (len(chosen) - 1)) for f in (0, 0.5, 0.75, 1) if chosen}):
            row = chosen[i]
            key = row["id"]
            path = within(root, rows[key]["path"])
            url = quote(path.relative_to(root.resolve()).as_posix())
            label = f"{lang.upper()} · {ENGINES[engine]} · {number(pct(row['charErrors'], row['chars']))}%"
            cards.append(
                f'<a class="card" href="public/compare.html#{quote(key, safe="")}">'
                f'<img alt="Образец {html.escape(key)}" src="{url}"><span>{label}</span></a>'
            )
    if not cards:
        return ""
    return (
        '<section><h2>Примеры почерка</h2><p>От лучшего результата до худшего по выбранному движку. Нажми на лист, чтобы сверить все варианты с эталоном.</p><div class="cards">'
        + "".join(cards)
        + "</div></section>"
    )


def tables(data):
    """One source of numbers for both human-readable formats."""
    for name, groups in data["ocr"].items():
        if not groups:
            continue
        rows = []
        for r in groups:
            rows.append(
                [
                    VARIANTS[r["variant"]],
                    r["language"].upper(),
                    ENGINES[r["engine"]],
                    r["n"],
                    r["cer"],
                    r["wer"],
                    r["strictCer"],
                    r["p50Ms"],
                    r["p95Ms"],
                    r["peakMiB"],
                    r["insertions"],
                    r["deletions"],
                    r["substitutions"],
                    r["truncated"],
                ]
            )
        yield (
            name,
            DATASETS[name],
            NOTES[name],
            [
                "Вход",
                "Язык",
                "Движок",
                "N",
                "CER, %",
                "WER, %",
                "До очистки, %",
                "p50, мс",
                "p95, мс",
                "MiB",
                "Вставки",
                "Пропуски",
                "Замены",
                "Лимит",
            ],
            rows,
        )
    if data["capture"]:
        yield (
            "capture",
            "Съёмка из видео",
            "В каждый ролик включены смаз, возврат назад и перекрытие листа. Сопоставление выполняется по времени появления страницы.",
            ["Язык", "Развороты", "Страницы", "Сопоставлены", "На проверку", "Предупреждения"],
            [
                [
                    r["lang"].upper(),
                    r["captures"],
                    r["pages"],
                    r["matched"],
                    r["review"],
                    r["warnings"],
                ]
                for r in data["capture"]
            ],
        )
    if data["identity"]:
        yield (
            "covers",
            "Обложки",
            "Отложенная серия с искусственными обложками. Ранжирование оценивается на различимых знакомых экземплярах. Остальные требуют подтверждения.",
            [
                "Метод",
                "Кадры",
                "Различимы",
                "Топ-1",
                "Топ-2",
                "Авто",
                "Вручную",
                "Ошибки авто",
                "Цвет верно",
                "p50, мс",
                "p95, мс",
            ],
            [
                [
                    ENGINES[k],
                    r["n"],
                    r["distinct"],
                    r["distinctTop1"],
                    r["distinctTop2"],
                    r["auto"],
                    r["manual"],
                    r["incorrect"],
                    r["colourHits"],
                    r["p50Ms"],
                    r["p95Ms"],
                ]
                for k, r in data["identity"].items()
            ],
        )
    if data["geometry"]:
        yield (
            "geometry",
            "Границы листа",
            "Среднее отклонение четырёх углов от исходной проекции на смоделированных кадрах. Незначительный сдвиг при имитации движения входит в ошибку.",
            ["Метод", "Найдено", "Всего", "Пиксели"],
            [
                ["OpenCV" if k == "portable" else "Apple Vision", r["success"], r["n"], r["meanPx"]]
                for k, r in data["geometry"].items()
            ],
        )
    groups = data["ocr"].get("fixtures", [])
    if groups:
        totals = {}
        for g in groups:
            totals.setdefault(g["engine"], Counter()).update(
                {k: v for k, v in g.items() if isinstance(v, int)}
            )
        yield (
            "fields",
            "Даты и номера",
            "Только печатный контроль. Заголовок проверяется буквальным сравнением. Смысловая оценка тем и проверка событий остаются открытыми.",
            ["Движок", "Даты", "Лишние", "Номера", "Лишние", "Точность заголовка, %", "Полнота, %"],
            [
                [
                    ENGINES[k],
                    f"{r['dateHits']} / {r['dateTotal']}",
                    r["dateExtra"],
                    f"{r['numberHits']} / {r['numberTotal']}",
                    r["numberExtra"],
                    pct(r["headingHits"], r["headingGuesses"]),
                    pct(r["headingHits"], r["headings"]),
                ]
                for k, r in totals.items()
            ],
        )
    if data["cold"]:
        yield (
            "cold",
            "Загрузка движков",
            "Инициализация до первой страницы в отдельном процессе. Файлы могли остаться в системном кеше. Время импорта самого скрипта исключено.",
            ["Набор", "Движок", "мс"],
            [
                [DATASETS[k], ENGINES[engine], v]
                for k, values in data["cold"].items()
                for engine, v in values.items()
            ],
        )


INTRO = (
    "CER и WER показывают число исправлений на 100 знаков и слов эталона. Меньше — лучше. "
    "Пробелы и переносы нормализованы, регистр и пунктуация сохранены. Вставки могут поднять CER выше 100%. "
    "N — число входных изображений. Время указано на изображение, память — пиковый RSS процесса. "
    "Физическая камера и личные записи в эти измерения не входят."
)


def highlights(data):
    """Choose only complete runs on the same original sample for each language."""
    cards = []
    for dataset, lang, caption in [
        ("public", "ru", "Русский · сканы"),
        ("public", "en", "Английский · фото"),
        ("demo", "ru", "Русский · виртуальная камера"),
    ]:
        rows = [
            r
            for r in data["ocr"].get(dataset, [])
            if r["language"] == lang
            and r["variant"] in ("original", "browser")
            and r["n"] == 10
            and r["cer"] is not None
        ]
        if not rows:
            continue
        best = min(rows, key=lambda r: r["cer"])
        note = "В пределах цели" if best["cer"] <= 15 else "Выше цели"
        cards.append(
            f'<a href="#{dataset}"><small>{caption}</small><b>{number(best["cer"])}%</b><span>{ENGINES[best["engine"]]} · {note.lower()}</span></a>'
        )
    if not cards:
        return ""
    return (
        '<div class="highlights">'
        + "".join(cards)
        + '</div><p class="legend">Лучший CER на десяти страницах в каждом опыте. Цель — не больше 15%. На новом почерке оценка может измениться.</p>'
    )


def render(root, data):
    sections = []
    md = ["# Notes Archive Buddy · измерения", "", INTRO, ""]
    for name, title, note, headers, rows in tables(data):
        link = ""
        if name in DATASETS and (root / name / "compare.html").exists():
            link = f'<a class="more" href="{name}/compare.html">Сверить с эталоном ↗</a>'
        table = ['<div class="scroll" tabindex="0"><table><thead>']
        md.extend(["## " + title, "", note, ""])
        for i, row in enumerate([headers, *rows]):
            tag = "th" if i == 0 else "td"
            cells = [number(v) for v in row]
            table.append(
                "<tr>" + "".join(f"<{tag}>{html.escape(v)}</{tag}>" for v in cells) + "</tr>"
            )
            md.append("| " + " | ".join(cells) + " |")
            if not i:
                table.append("</thead><tbody>")
                md.append("|" + "---|" * len(cells))
        table.append("</tbody></table></div>")
        md.append("")
        sections.append(
            f'<section id="{name}"><div class="title"><h2>{title}</h2>{link}</div><p>{note}</p>{"".join(table)}</section>'
        )
    if not sections:
        raise ValueError("Нет готовых замеров. Выполни make benchmark.")
    document = (ROOT / "web" / "report.html").read_text(encoding="utf-8")
    movie = ""
    if demo := data.get("demo"):
        settings = (
            f"{int(demo['width'])} × {int(demo['height'])} · {int(demo['frameRate'])} кадров/с"
        )
        movie = (
            f'<section class="movie"><video src="demo/{demo["file"]}" poster="demo/poster.jpg" controls muted playsinline preload="metadata"></video>'
            f"<div><h2>Пять разворотов в движении</h2><p>Виртуальная камера Chrome · {settings}</p>"
            "<p>Рукописи из HWR200 помещены в кадр с перспективой, смазом и перекрытием. Второй разворот появляется дважды.</p>"
            f"<b>Сверено {int(demo['matched'])} из 10 страниц</b><p>Проверены порядок листов в браузере и результат повторного чтения ролика. Точность текста измеряется отдельно.</p></div></section>"
        )
    document = document.replace("{{MOVIE}}", movie).replace("{{HIGHLIGHTS}}", highlights(data))
    return document.replace("{{INTRO}}", INTRO).replace("{{EXAMPLES}}", examples(root)).replace(
        "{{TABLES}}", "".join(sections)
    ), "\n".join(md)


def build(root=VAR):
    data = collect(root)
    page, md = render(root, data)
    dump(root / "report.json", data)
    atomic_write(root / "report.html", page.encode())
    atomic_write(root / "report.md", md.encode())


if __name__ == "__main__":
    os.umask(0o077)
    build()
    print(VAR / "report.html")
