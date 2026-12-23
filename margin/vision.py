"""Portable, deterministic capture heuristics. No OCR or annotations enter this module."""

from __future__ import annotations

import io
from dataclasses import dataclass

import cv2 as cv
import numpy as np
from PIL import Image

MODES = ("auto", "spread", "single", "cover")
MAX_PIXELS = 12_600_000
cv.setNumThreads(2)


def decode_camera(data: bytes) -> np.ndarray:
    with Image.open(io.BytesIO(data)) as im:
        if im.format != "JPEG" or im.width * im.height > MAX_PIXELS or min(im.size) < 120:
            raise ValueError("Неподдерживаемый размер кадра")
    frame = cv.imdecode(np.frombuffer(data, np.uint8), cv.IMREAD_COLOR)
    if frame is None:
        raise ValueError("Кадр не прочитан")
    return frame


def encode(image, ext=".png", quality=96) -> bytes:
    params = (
        [cv.IMWRITE_JPEG_QUALITY, quality] if ext == ".jpg" else [cv.IMWRITE_PNG_COMPRESSION, 2]
    )
    ok, data = cv.imencode(ext, image, params)
    if not ok:
        raise ValueError("Не удалось записать изображение")
    return data.tobytes()


def fit(image, longest):
    h, w = image.shape[:2]
    k = min(1, longest / max(h, w))
    return (
        cv.resize(image, (round(w * k), round(h * k)), interpolation=cv.INTER_AREA)
        if k < 1
        else image
    )


def clockwise(points):
    points = np.asarray(points, dtype=np.float32).reshape(4, 2)
    relative = points - points.mean(axis=0)
    pts = points[np.argsort(np.arctan2(relative[:, 1], relative[:, 0]))]
    return np.roll(pts, -np.argmin(pts.sum(axis=1)), axis=0).astype(np.float32)


def dimensions(quad) -> tuple[int, int]:
    a, b, c, d = np.linalg.norm(np.roll(quad, -1, axis=0) - quad, axis=1)
    return max(1, round(float(max(a, c)))), max(1, round(float(max(b, d))))


def rectify(frame, quad):
    # Reopening a prepared PNG as a full page must preserve its pixels exactly.
    height, width = frame.shape[:2]
    if np.array_equal(quad, [[0, 0], [width - 1, 0], [width - 1, height - 1], [0, height - 1]]):
        return frame
    w, h = dimensions(quad)
    target = np.float32([[0, 0], [w - 1, 0], [w - 1, h - 1], [0, h - 1]])
    matrix = cv.getPerspectiveTransform(quad, target)
    return cv.warpPerspective(
        frame, matrix, (w, h), flags=cv.INTER_LINEAR, borderMode=cv.BORDER_REPLICATE
    )


def contrasting_sides(frame, quad):
    # A dark block of text can look rectangular when the sheet itself is clipped.
    h, w = frame.shape[:2]

    def color(points):
        x, y = points.round().astype(int).T
        return np.median(frame[y.clip(0, h - 1), x.clip(0, w - 1)], axis=0)

    supported = 0
    for start, stop in zip(quad, np.roll(quad, -1, axis=0), strict=True):
        dx, dy = stop - start
        normal = np.float32([-dy, dx]) / np.linalg.norm(stop - start) * min(h, w) * 0.01
        line = np.linspace(start, stop, 40)[3:-3]
        if np.linalg.norm(color(line + normal) - color(line - normal)) > 24:
            supported += 1
    return supported


def detect(frame):
    """Find a convex sheet on a contrasting background without inventing clipped edges."""
    small = fit(frame, 960)
    h, w = small.shape[:2]
    gray = cv.GaussianBlur(cv.cvtColor(small, cv.COLOR_BGR2GRAY), (5, 5), 0)
    edges = cv.Canny(gray, 28, 90)
    _, light = cv.threshold(gray, 0, 255, cv.THRESH_BINARY | cv.THRESH_OTSU)
    masks = (
        cv.morphologyEx(light, cv.MORPH_CLOSE, np.ones((9, 9), np.uint8)),
        cv.morphologyEx(edges, cv.MORPH_CLOSE, np.ones((5, 5), np.uint8)),
    )
    candidates = []
    for mask in masks:
        contours, _ = cv.findContours(mask, cv.RETR_LIST, cv.CHAIN_APPROX_SIMPLE)
        for c in sorted(contours, key=cv.contourArea, reverse=True)[:10]:
            area = cv.contourArea(c)
            if area < 0.105 * w * h:
                break
            hull = cv.convexHull(c)
            q = cv.approxPolyDP(hull, 0.023 * cv.arcLength(hull, True), True)
            if len(q) != 4 or not cv.isContourConvex(q) or area < 0.79 * cv.contourArea(q):
                continue
            pts = clockwise(q)
            if np.any(pts < [w * 0.008, h * 0.008]) or np.any(pts > [w * 0.992, h * 0.992]):
                continue
            sides = np.roll(pts, -1, axis=0) - pts
            unit = sides / np.maximum(1, np.linalg.norm(sides, axis=1, keepdims=True))
            if np.max(np.abs((unit * np.roll(unit, 1, axis=0)).sum(axis=1))) > 0.55:
                continue
            if contrasting_sides(small, pts) >= 3:
                candidates.append((area, pts))
    if not candidates:
        return None
    quad = max(candidates, key=lambda c: c[0])[1]
    return quad * np.float32([frame.shape[1] / w, frame.shape[0] / h])


def page_layout(width, height):
    """A rectified portrait notebook spans about 1.4:1 when open."""
    return "spread" if 1.09 <= width / height <= 2.05 else "single"


def center_fold(color):
    """Locate a vertical valley near the centre. Avoid chasing ordinary lines of ink."""
    h, w = color.shape[:2]
    gray = cv.cvtColor(color, cv.COLOR_BGR2GRAY)
    strip = gray[h // 10 : 9 * h // 10, int(0.455 * w) : int(0.545 * w)]
    if min(strip.shape) < 4:
        return w // 2
    profile = np.percentile(strip, 66, axis=0).astype(np.float32)
    smooth = cv.GaussianBlur(profile[:, None], (1, 5), 0).reshape(-1)
    # When a photographed margin is as dark as the fold, prefer the middle.
    # A small camera shift must not move the split to the neighbouring band.
    distance = np.abs(np.arange(len(smooth)) + int(0.455 * w) - w // 2)
    x = int(np.argmin(smooth + 14 * distance / (0.045 * w)))
    if smooth[x] < np.median(smooth) - 9 and 0.04 * len(smooth) < x < 0.96 * len(smooth):
        return int(0.455 * w) + x
    return w // 2


def split(color, mode):
    if mode == "spread":
        fold = center_fold(color)
        return {"left": color[:, :fold], "right": color[:, fold:]}
    return {mode: color}


def deskew(page):
    """Undo a small, consistent tilt of ruled lines without cropping the corners."""
    small = fit(page, 1000)
    gray = cv.cvtColor(small, cv.COLOR_BGR2GRAY)
    h, w = gray.shape
    edges = cv.Canny(gray, 18, 55)
    edges[: h // 20] = edges[-h // 20 :] = 0
    lines = cv.HoughLinesP(edges, 1, np.pi / 720, 40, minLineLength=w * 0.26, maxLineGap=w * 0.025)
    if lines is None:
        return page
    segments = lines.reshape(-1, 4)
    dx, dy = (segments[:, 2:] - segments[:, :2]).T
    angles = np.degrees(np.arctan2(dy, dx))
    angles = angles[np.abs(angles) <= 8]
    if len(angles) < 4:
        return page
    angle = float(np.median(angles))
    if abs(angle) < 0.35 or np.mean(np.abs(angles - angle) < 0.7) < 0.7:
        return page
    h, w = page.shape[:2]
    matrix = cv.getRotationMatrix2D((w / 2, h / 2), angle, 1)
    width, height = np.ceil(np.abs(matrix[:, :2]) @ [w, h]).astype(int)
    matrix[:, 2] += [(width - w) / 2, (height - h) / 2]
    return cv.warpAffine(page, matrix, (width, height), borderValue=(248, 248, 248))


def archive_scan(page):
    """Lift broad shadows while keeping coloured ink and a little of the paper tint."""
    gray = cv.cvtColor(page, cv.COLOR_BGR2GRAY)
    small = fit(gray, 720)
    k = max(7, min(small.shape) // 24) | 1
    paper = cv.morphologyEx(small, cv.MORPH_CLOSE, cv.getStructuringElement(cv.MORPH_RECT, (k, k)))
    paper = cv.GaussianBlur(paper, (0, 0), k / 3)
    background = cv.resize(paper, (gray.shape[1], gray.shape[0]))
    # One luminance correction for all channels. Cap the gain over dark illustrations.
    lift = cv.subtract(242, background)
    delta = cv.addWeighted(lift, 0.68, cv.subtract(background, gray), -0.14, 0, dtype=cv.CV_16S)
    delta = np.clip(delta, -24, 55)
    return cv.add(page, cv.merge([delta] * 3), dtype=cv.CV_8U)


def normalize(page):
    """An additional contrast variant, never a replacement for the colour original."""
    gray = cv.cvtColor(page, cv.COLOR_BGR2GRAY)
    k = max(5, min(gray.shape) // 32) | 1
    light = cv.morphologyEx(gray, cv.MORPH_CLOSE, cv.getStructuringElement(cv.MORPH_RECT, (k, k)))
    return cv.divide(gray, np.maximum(light, 1), scale=246)


def obstruction(sheet):
    """A large warm blob touching a sheet is a reason to pause, not a hand classifier."""
    y, cr, cb = cv.split(cv.cvtColor(sheet, cv.COLOR_BGR2YCrCb))
    mask = ((cr > 137) & (cr < 182) & (cb < 124) & (cb > 75) & (y > 42) & (y < 245)).astype(
        np.uint8
    )
    mask = cv.morphologyEx(mask, cv.MORPH_OPEN, np.ones((5, 5), np.uint8))
    _, labels, stats, _ = cv.connectedComponentsWithStats(mask)
    at_edge = False
    height, width = mask.shape
    for label, (x, top, w, h, area) in enumerate(stats[1:], 1):
        margin = min(x, top, width - x - w, height - top - h)
        # A coloured sticky note in the middle of the paper is not an occlusion.
        if (
            0.012 < area / mask.size < 0.48
            and min(w, h) > min(mask.shape) * 0.09
            and margin < 0.025 * min(mask.shape)
        ):
            # Gripping a notebook by the sides is common in front of a webcam.
            # Warn without blocking if the intrusion is confined to a narrow margin.
            inset = round(width * 0.08)
            interior = np.count_nonzero(labels[:, inset:-inset] == label)
            if (
                min(x, width - x - w) < 0.025 * width
                and area / mask.size < 0.04
                and interior / mask.size < 0.009
            ):
                at_edge = True
            elif area / mask.size > 0.024:
                return "blocked"
    return "margin" if at_edge else None


def low_detail(page):
    """Flat paper or faint bleed-through, as opposed to a page of defocused strokes."""
    h, w = page.shape[:2]
    core = page[h // 16 : h - h // 16, w // 7 : w - w // 7]
    gray = cv.cvtColor(core, cv.COLOR_BGR2GRAY)
    response = cv.subtract(cv.GaussianBlur(gray, (0, 0), 11), gray)
    return np.count_nonzero(response > 10) / response.size < 0.012


def quality(sheet):
    # Exclude the strong outer edge of the paper and the spine from focus estimates.
    h, w = sheet.shape[:2]
    roi = sheet[max(1, h // 24) : h - h // 24, max(1, w // 24) : w - w // 24]
    gray = cv.cvtColor(roi, cv.COLOR_BGR2GRAY)
    lap = cv.Laplacian(gray, cv.CV_32F)
    p90 = float(np.percentile(gray, 90))
    contrast = float(np.percentile(gray, 90) - np.percentile(gray, 4))
    # Robust local gradient in the most detailed 1% of the document.
    energy = float(np.percentile(np.abs(lap), 99))
    return {"sharpness": round(energy, 2), "light": round(p90, 2), "contrast": round(contrast, 2)}


def fingerprint(page):
    # High-pass thumbnails keep matching independent of most illumination changes.
    gray = cv.cvtColor(page, cv.COLOR_BGR2GRAY)
    small = cv.resize(gray, (192, 240), interpolation=cv.INTER_AREA)
    small = cv.GaussianBlur(small, (3, 3), 0.75)
    diff = cv.subtract(cv.GaussianBlur(small, (11, 11), 3), small)
    return diff[7:-7, 7:-7].copy()


def same_print(a, b):
    if a.std() < 1 or b.std() < 1:
        return float(cv.absdiff(a, b).mean()) < 1.2
    corr = cv.matchTemplate(a, b[5:-5, 5:-5], cv.TM_CCOEFF_NORMED)
    return float(corr.max()) > 0.81


def duplicate(a, b):
    return a.keys() == b.keys() and all(same_print(a[k], b[k]) for k in a)


@dataclass
class Analysis:
    quad: np.ndarray | None
    color: np.ndarray | None
    marks: dict
    metrics: dict
    reason: str | None
    mode: str

    def outline(self, frame):
        if self.quad is None:
            return None
        return (self.quad / [frame.shape[1], frame.shape[0]]).round(5).tolist()


def sharp_dark_sheet(frame, quad, sheet):
    """On a plain dark cover, measure focus at the physical edges."""
    h, w = sheet.shape[:2]
    if not 0.56 <= w / h <= 0.86:
        return False
    gray = cv.cvtColor(sheet, cv.COLOR_BGR2GRAY)
    median = float(np.median(gray))
    if not 24 <= median < 95 or np.mean(cv.absdiff(gray, median) <= 16) < 0.72:
        return False
    small = fit(frame, 960)
    quad = quad * np.float32([small.shape[1] / frame.shape[1], small.shape[0] / frame.shape[0]])
    if contrasting_sides(small, quad) < 4:
        return False
    gray = cv.cvtColor(small, cv.COLOR_BGR2GRAY)
    band = np.zeros_like(gray)
    cv.polylines(band, [quad.round().astype(np.int32)], True, 255, 9)
    edge = cv.convertScaleAbs(cv.Laplacian(gray, cv.CV_32F))
    return bool(np.percentile(edge[band > 0], 95) >= 18)


def analyze(frame, mode="spread", quad=None, fallback=None):
    if mode not in MODES:
        raise ValueError("Неизвестный формат")
    automatic = mode == "auto"
    method = "manual" if quad is not None else "opencv"
    quad = detect(frame) if quad is None else quad
    if quad is None and fallback is not None:
        quad = fallback(frame, mode)
        method = "vision"
    if quad is None:
        return Analysis(None, None, {}, {}, "edges", "single" if mode == "auto" else mode)
    relative = quad / [frame.shape[1], frame.shape[0]]
    clipped = method == "vision" and (relative.min() < 0.006 or relative.max() > 0.994)
    color = rectify(frame, quad)
    h, w = color.shape[:2]
    if mode == "auto":
        mode = page_layout(w, h)
    metrics = {
        "geometry": method,
        "width": w,
        "height": h,
        "fill": round(float(cv.contourArea(quad) / np.prod(frame.shape[:2])), 3),
    }
    if min(w, h) < 100:
        return Analysis(quad, None, {}, metrics, "small", mode)
    sheet = fit(color, 920)
    parts = split(sheet, mode)
    marks = {k: fingerprint(v) for k, v in parts.items()}
    by_side = {side: quality(part) for side, part in parts.items()}
    results = list(by_side.values())
    metrics.update({key: min(r[key] for r in results) for key in results[0]})
    metrics["sides"] = by_side
    if mode == "spread" and max(s["sharpness"] for s in results) >= 25:
        for side, values in by_side.items():
            if values["sharpness"] < 14 and low_detail(parts[side]):
                metrics["sparseSide"] = side
                metrics["sharpness"] = max(s["sharpness"] for s in results)
                marks[side] = np.zeros_like(marks[side])
    occlusion = obstruction(sheet) if mode != "cover" else None
    if occlusion:
        metrics["occlusion"] = occlusion
    reason = None
    if metrics["fill"] < 0.20 or min(w, h) < 250:
        reason = "small"
    elif mode == "spread" and not 1.09 <= w / h <= 2.05:
        reason = "partial"
    elif clipped:
        reason = "clipped"
    elif occlusion == "blocked":
        reason = "hand"
    elif automatic and mode == "single" and sharp_dark_sheet(frame, quad, sheet):
        metrics["edgeFocus"] = True
    elif mode != "cover" and metrics["light"] < 78:
        reason = "dark"
    elif mode != "cover" and metrics["sharpness"] < 14:
        reason = "blur"
    elif mode == "cover" and quality(sheet)["sharpness"] < 7:
        reason = "plain"
    return Analysis(quad, color, marks, metrics, reason, mode)
