"""Android Vision and PageEdges geometry for the native Mac camera.

All lengths in the detector refer to an 800-pixel long edge. Only the final
rectification and the seam split operate at the original capture resolution.
"""

from typing import NamedTuple

import cv2 as cv
import numpy as np

from .vision import rectify

CLOSE = cv.getStructuringElement(cv.MORPH_RECT, (7, 7))
OPEN = cv.getStructuringElement(cv.MORPH_ELLIPSE, (17, 17))


def intensity_range(gray):
    sample = cv.resize(gray, (80, 60), interpolation=cv.INTER_AREA).ravel()
    levels = np.partition(sample, (95, 4704))
    return int(levels[4704]) - int(levels[95])


def ordered(points):
    points = points.reshape(4, 2)
    top, bottom = np.split(points[points[:, 1].argsort()], 2)
    return np.float32([*top[top[:, 0].argsort()], *bottom[bottom[:, 0].argsort()[::-1]]])


def inside(points, w, h):
    return (points >= 2).all() and (points <= (w - 3, h - 3)).all()


def contours(mask, solid=False):
    return cv.findContours(
        mask, cv.RETR_EXTERNAL if solid else cv.RETR_LIST, cv.CHAIN_APPROX_SIMPLE
    )[0]


def candidates(mask, solid):
    """Yield supported quads. A None quad marks a clipped paper region."""
    h, w = mask.shape
    for c in contours(mask, solid):
        area = cv.contourArea(c)
        if area < w * h * 0.12:
            continue
        x, y, dx, dy = cv.boundingRect(c)
        if x < 2 or y < 2 or x + dx > w - 2 or y + dy > h - 2:
            if solid:
                yield 0, None
            continue
        hull = cv.convexHull(c)
        poly = cv.approxPolyDP(hull, 0.026 * cv.arcLength(hull, True), True)
        if len(poly) != 4 or cv.contourArea(poly) < (0.88 if solid else 0.94) * cv.contourArea(
            hull
        ):
            if not solid or len(poly) < 4:
                continue
            rect = cv.minAreaRect(hull)
            size = rect[1][0] * rect[1][1]
            if area < 0.78 * size or cv.contourArea(hull) < 0.84 * size:
                continue
            poly = cv.boxPoints(rect)
            if not inside(poly, w, h):
                if area < dx * dy * 0.78:
                    continue
                poly = np.array(
                    [[x, y], [x + dx - 1, y], [x + dx - 1, y + dy - 1], [x, y + dy - 1]]
                )
        q = ordered(poly)
        if not inside(q, w, h) or not cv.isContourConvex(q):
            continue
        a, b, d, e = np.linalg.norm(np.roll(q, -1, axis=0) - q, axis=1)
        if not 0.44 <= a / b <= 2.25 or abs(d / a - 1) > 0.42 or abs(e / b - 1) > 0.42:
            continue
        size = cv.contourArea(q)
        if size > w * h * 0.145 and area >= size * 0.74:
            yield area * min(1, area / size), q


def support(gray, q, *, textured=False, boundary=False):
    """Compare paper with its surroundings beyond the width of a printed line."""
    h, w = gray.shape
    sides = np.roll(q, -1, axis=0) - q
    lengths = np.linalg.norm(sides, axis=1)
    if lengths.min() == 0:
        return False
    unit = sides / lengths[:, None]
    normals = np.column_stack((-unit[:, 1], unit[:, 0]))
    if not boundary:
        ratios = lengths / np.roll(lengths, -1)
        if (
            ratios.min() < 0.37
            or ratios.max() > 2.7
            or (normals * np.roll(unit, -1, axis=0)).sum(1).min() < 0.63
        ):
            return 0
    n = 10 if boundary else 16
    pts = q[:, None, :] + sides[:, None, :] * (np.arange(1, n) / n)[None, :, None]
    margin = np.minimum(pts, (w - 1, h - 1) - pts).min(2)
    reach = np.minimum(10 if boundary else 12, margin)
    delta = normals[:, None, :] * reach[:, :, None]

    def values(p):
        x, y = (p if boundary else p + 0.5).astype(int).T
        return gray[y, x].T.astype(np.int16)

    diff = values(pts + delta) - values(pts - delta)
    if boundary:
        hits = ((abs(diff) > 7) & (margin >= 11)).sum(1)
        return hits.min() >= 2 and (hits >= 4).sum() >= 2
    threshold = 5 if textured else 9
    hits = np.maximum((diff > threshold).sum(1), (diff < -threshold).sum(1))
    if textured:
        hits = np.maximum(hits, 8 * ((abs(diff) > threshold).sum(1) >= 10))
    return hits.sum() / 60 if hits.min() >= 8 else 0


def recover_sheet(gray):
    small = cv.GaussianBlur(
        cv.resize(gray, None, fx=0.5, fy=0.5, interpolation=cv.INTER_AREA), (5, 5), 1
    )
    h, w = small.shape
    gradient = cv.morphologyEx(small, cv.MORPH_GRADIENT, CLOSE)
    result = None
    best = 0
    seen = set()
    for level in (-9, -12, -24, -36, -72, 0, *range(51, 222, 17)):
        mask = (
            cv.threshold(gradient if level < 0 else small, abs(level), 255, cv.THRESH_BINARY)[1]
            if level
            else cv.Canny(small, 10, 28)
        )
        for c in contours(cv.morphologyEx(mask, cv.MORPH_CLOSE, CLOSE)):
            area = cv.contourArea(c)
            if area < small.size * (0.035 if level < -24 else 0.063) or (
                level >= 0 and area < best * 0.72
            ):
                continue
            x, y, dx, dy = cv.boundingRect(c)
            if min(x, y, w - x - dx, h - y - dy) < 2:
                continue
            hull = cv.convexHull(c)
            size = cv.contourArea(hull)
            poly = cv.approxPolyDP(hull, 0.037 * cv.arcLength(hull, True), True)
            if (
                len(poly) != 4
                or area < (0.075 if level < 0 else 0.8) * size
                or cv.contourArea(poly) < max(small.size * 0.07, 0.85 * size, best)
            ):
                continue
            textured = level < 0 and area > 0.72 * size
            key = poly.tobytes(), textured
            if key in seen:
                continue
            seen.add(key)
            q = ordered(poly)
            score = cv.contourArea(q) * support(small, q, textured=textured)
            if score > best:
                result, best = q * 2, score
    return result


def margin_fold(gray, span):
    """Mask the clipped neighbour only when there is a long dark crease."""
    blurred = cv.GaussianBlur(gray, (9, 9), 2)
    edges = cv.morphologyEx(blurred, cv.MORPH_BLACKHAT, np.ones((35, 35), np.uint8))
    mask = cv.threshold(edges, max(6, span * 0.075), 255, cv.THRESH_BINARY)[1]
    lines = cv.HoughLinesP(
        mask, 1, np.pi / 360, 75, minLineLength=min(gray.shape) * 0.4, maxLineGap=10
    )
    if lines is None:
        return None
    best = 0
    result = None
    for x, y, u, v in lines.reshape(-1, 4).tolist():
        vertical = abs(v - y) > abs(u - x)
        image = blurred.T if vertical else blurred
        if vertical:
            x, y, u, v = y, x, v, u
        h, w = image.shape
        length = abs(u - x)
        if length < max(w * 0.4, best):
            continue
        slope = (v - y) / (u - x)
        intercept = y - slope * x
        center = intercept + slope * w / 2
        if abs(slope) > 0.24 or not 0.045 <= min(center, h - center) / h <= 0.34:
            continue
        a = np.rint(np.linspace(x, u, 17)[1:-1]).astype(int)
        b = np.rint(intercept + a * slope).astype(int)
        valid = (b >= 18) & (b < h - 18)
        a, b = a[valid], b[valid]
        valley = image[b[:, None] + np.arange(-6, 7, 2), a[:, None]].min(1)
        paper = np.minimum(image[b - 17, a], image[b + 17, a]).astype(int)
        if np.count_nonzero(paper - valley > max(6, span * 0.055)) >= 9:
            best = length
            edge = 0 if center < h / 2 else h
            result = np.int32([[0, edge], [w, edge], [w, intercept + slope * w], [0, intercept]])
            if vertical:
                result = result[:, ::-1].copy()
    return result


class Line(NamedTuple):
    start: float
    end: float
    slope: float
    offset: float

    def at(self, x):
        return self.offset + self.slope * x

    def intersect(self, other):
        return (other.offset + other.slope * self.offset) / (1 - other.slope * self.slope)

    @property
    def length(self):
        return self.end - self.start


def segments(lines, minimum):
    for x, y, u, v in lines.tolist():
        if abs(u - x) >= minimum and abs(v - y) < 0.56 * abs(u - x):
            slope = (v - y) / (u - x)
            yield Line(min(x, u), max(x, u), slope, y - slope * x)


def notches(lines, w, h):
    """Canonical PageEdges geometry: visible page to the right of the spine."""
    across = list(segments(lines, w * 0.075))
    upright = list(segments(lines[:, [1, 0, 3, 2]], h * 0.12))
    for neighbour in across:
        x = neighbour.end
        y = neighbour.at(x)
        if (
            abs(neighbour.slope) > 0.28
            or neighbour.start > w * 0.045
            or x > w * 0.44
            or not 6 <= y <= h * 0.47
        ):
            continue
        for top in across:
            if (
                abs(top.start - x) > w * 0.055
                or abs(top.at(x) - y) > h * 0.025
                or top.slope > neighbour.slope - 0.085
                or top.length < w * 0.085
            ):
                continue
            for side in upright:
                right = side.at(y)
                if (
                    right < max(w * 0.60, x + w * 0.36)
                    or abs(side.slope) > 0.27
                    or top.end > right + 8
                    or side.start > y + h * 0.22
                ):
                    continue
                far, tip, top_y = top.end, top.at(top.end), side.intersect(top)
                for part in across:
                    if (
                        part.start >= x + 0.23 * (right - x)
                        and far < part.end <= right + 8
                        and abs(part.at(part.start) - top.at(part.start)) <= h * 0.06
                        and top.slope - 0.10 <= part.slope <= 0.04
                        and part.at(part.end) <= y
                    ):
                        far, tip, top_y = part.end, part.at(part.end), side.intersect(part)
                if far < x + 0.35 * (right - x):
                    continue
                if top_y < 3 and tip > 6 and far > right - w * 0.18:
                    top_y = tip
                if not 3 <= top_y <= y + 0.15 * h or side.start < top_y - 15:
                    continue
                for bottom in across:
                    by = side.intersect(bottom)
                    bx = side.at(by)
                    height, width = by - top_y, side.at(top_y) - x
                    if (
                        height <= 0.46 * h
                        or by > h - 4
                        or not right - 0.23 * w <= bottom.end <= bx + 10
                        or bottom.length < 0.13 * w
                        or abs(bottom.slope - (top_y - y) / (right - x)) > 0.30
                    ):
                        continue
                    if (
                        not 0.5 <= width / height <= 0.91
                        or width * height < w * h * 0.2
                        or side.length < 0.23 * height
                    ):
                        continue
                    last = max(
                        [side.end]
                        + [
                            part.end
                            for part in upright
                            if abs(part.at(part.end) - side.at(part.end)) < w * 0.025
                            and abs(part.slope - side.slope) < 0.09
                            and part.end < by + 14
                        ]
                    )
                    if last < by - height * 0.18:
                        continue
                    tilt = side.slope * 0.82
                    lx = bottom.intersect(Line(0, h, tilt, x - y * tilt))
                    ly = bottom.at(lx)
                    if (
                        lx < 3
                        or ly > h - 4
                        or ly - y < 0.7 * height
                        or max(bx, side.at(top_y)) > w - 4
                    ):
                        continue
                    score = (
                        neighbour.length * 1.55
                        + width * 1.35
                        + height
                        + side.length * 0.22
                        + far * 0.25
                        + bottom.end * 0.4
                        - abs(bx - bottom.end) * 0.65
                        - abs(width / height - 0.707) * w * 0.5
                    )
                    yield score, np.float32([[x, y], [side.at(top_y), top_y], [bx, by], [lx, ly]])


def recover_page(gray):
    smooth = cv.GaussianBlur(gray, (5, 5), 1.5)
    for angle in (22.5, 15):
        lines = cv.createLineSegmentDetector(cv.LSD_REFINE_NONE, 0.8, 0.6, 0.65, angle).detect(
            smooth
        )[0]
        if lines is None:
            continue
        best = 0
        result = None
        for transform in range(8):
            h, w = gray.shape[::-1] if transform & 1 else gray.shape
            scale = np.array([-1 if transform & 2 else 1, -1 if transform & 4 else 1])
            offset = np.where(scale < 0, (w - 1, h - 1), 0)
            points = lines.reshape(-1, 2)
            if transform & 1:
                points = points[:, ::-1]
            normalized = (points * scale + offset).reshape(-1, 4)
            for score, q in notches(normalized, w, h):
                if score > best:
                    q = q * scale + offset
                    result = ordered(q[:, ::-1] if transform & 1 else q)
                    best = score
        if result is not None:
            return result
    return None


def outline(gray, span):
    if span < 9:
        return None
    smooth = cv.GaussianBlur(gray, (5, 5), 0)
    level = cv.threshold(smooth, 0, 255, cv.THRESH_OTSU)[0]
    step = max(2, round(span * 0.10))

    def paper(value):
        mask = cv.threshold(smooth, value, 255, cv.THRESH_BINARY)[1]
        return cv.morphologyEx(cv.morphologyEx(mask, cv.MORPH_CLOSE, CLOSE), cv.MORPH_OPEN, OPEN)

    best = 0
    result = None
    touches = False
    for offset in (0, step, -step):
        for score, q in candidates(paper(level + offset), True):
            if q is None:
                touches = True
            elif score > best:
                best, result = score, q
    if touches and (result is None or cv.contourArea(result) < 0.45 * gray.size):
        if result is not None and span > 45 and not support(smooth, result, boundary=True):
            best, result = 0, None
        fold = margin_fold(gray, span)
        if fold is not None:
            mask = paper(level)
            cv.fillConvexPoly(mask, fold, 0)
            for score, q in candidates(mask, True):
                if score > best:
                    best, result = score, q
    edges = cv.Canny(smooth, max(5, span * 0.13), max(14, span * 0.38))
    for score, q in candidates(cv.morphologyEx(edges, cv.MORPH_CLOSE, CLOSE), False):
        if score > best and (not touches or support(smooth, q, boundary=True)):
            best, result = score, q
    if result is None and touches:
        result = recover_page(gray)
    if result is None:
        return recover_sheet(gray)
    if best and cv.contourArea(result) < gray.size * 0.62:
        wider = recover_sheet(gray)
        if wider is not None and cv.contourArea(wider) > cv.contourArea(result) * 1.26:
            return wider
    return result


def seam(sheet):
    """Score sloping valleys with paper on both sides, including both ends."""
    h, w = sheet.shape[:2]
    if w <= 1.09 * h:
        return None
    small = cv.resize(sheet, (480, 320), interpolation=cv.INTER_AREA)
    bands = cv.resize(
        cv.cvtColor(small, cv.COLOR_BGR2GRAY), (480, 16), interpolation=cv.INTER_AREA
    ).astype(np.int32)
    top, drift = np.mgrid[201:280, -32:33:2].reshape(2, -1)
    keep = (top + drift >= 201) & (top + drift <= 279)
    top, drift = top[keep], drift[keep]
    y = np.arange(16)
    x = top[:, None] + np.floor(0.5 + (y + 0.5) * drift[:, None] / 16).astype(int)
    mean = cv.blur(bands.astype(np.float32), (9, 1))
    paper = np.minimum(mean[y, x - 15], mean[y, x + 15])
    shadow = paper - bands[y, x]
    shoulders = paper - (bands[y, x - 2] + bands[y, x + 2]) * 0.5
    hits = (shadow >= 8) & (shoulders >= 3)
    scores = (
        (hits * (np.minimum(42, shadow) + np.minimum(15, shoulders))).sum(1)
        - abs(2 * top + drift - 480)
        - abs(drift) * 0.4
    )
    scores[(hits.sum(1) < 11) | ~hits[:, :4].any(1) | ~hits[:, -4:].any(1)] = 0
    i = scores.argmax()
    if scores[i] <= 0:
        return None
    return round(w * int(top[i]) / 480), round(w * int(top[i] + drift[i]) / 480)


def portions(sheet, fold):
    if fold is None:
        return {"single": sheet}
    top, bottom = fold
    if top == bottom:
        return {"left": sheet[:, :top], "right": sheet[:, top:]}
    h, w = sheet.shape[:2]
    return {
        "left": rectify(sheet, np.float32([[0, 0], [top - 1, 0], [bottom - 1, h - 1], [0, h - 1]])),
        "right": rectify(
            sheet, np.float32([[top, 0], [w - 1, 0], [w - 1, h - 1], [bottom, h - 1]])
        ),
    }
