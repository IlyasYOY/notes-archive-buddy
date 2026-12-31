"""Single-page capture: DocAligner 1.1.1 + independent geometry and fresh-frame proof.

Mac webcams deliver one unmirrored full-resolution video stream. Unlike Android
there is no second sensor viewport: the full JPEG belonging to the confirmed
frame is retained, and the still is independently localized before archival.
"""

from dataclasses import dataclass
from functools import lru_cache
from itertools import product

import cv2 as cv
import numpy as np

from .mac_models import verified_page_model
from .mac_scan import changed_entries, obstructed, repeated, signature
from .orientation import orientation
from .vision import decode_camera, fit

HOLD_MS = 320
MAX_GAP_MS = 1000


@lru_cache(maxsize=1)
def detector():
    import onnxruntime as ort

    path = verified_page_model()
    ort.disable_telemetry_events()
    options = ort.SessionOptions()
    options.intra_op_num_threads = 2
    options.log_severity_level = 3
    return ort.InferenceSession(str(path), sess_options=options, providers=["CPUExecutionProvider"])


def ordered(q):
    center = q.mean(axis=0)
    q = q[np.argsort(np.arctan2(q[:, 1] - center[1], q[:, 0] - center[0]))]
    return np.roll(q, -np.argmin(q.sum(axis=1)), axis=0).astype(np.float32)


def detect(image):
    model = detector()
    # Same BGR, 256x256 FP32 NCHW input and heatmap centroids as POC 0.6.
    pixels = cv.resize(image, (256, 256), interpolation=cv.INTER_LINEAR)
    blob = np.ascontiguousarray(pixels.transpose(2, 0, 1)[None], dtype=np.float32) / 255
    maps = model.run(None, {model.get_inputs()[0].name: blob})[0][0]
    h, w = image.shape[:2]
    q = []
    for channel in maps:
        factor = min(1, 2400 / max(w, h))
        shape = (round(w * factor), round(h * factor))
        heat = cv.resize(channel, shape, interpolation=cv.INTER_LINEAR)
        mask = np.uint8(np.where(heat > 0.3, np.minimum(heat, 1), 0) * 255)
        binary = cv.threshold(mask, 0, 255, cv.THRESH_BINARY | cv.THRESH_OTSU)[1]
        contours = cv.findContours(binary, cv.RETR_EXTERNAL, cv.CHAIN_APPROX_SIMPLE)[0]
        if not contours:
            return None
        moments = cv.moments(max(contours, key=cv.contourArea))
        if not moments["m00"]:
            return None
        q.append(
            [
                moments["m10"] / moments["m00"] * w / shape[0],
                moments["m01"] / moments["m00"] * h / shape[1],
            ]
        )
    return ordered(np.float32(q))


def enhance(image, strength=1.8):
    lab = cv.cvtColor(image, cv.COLOR_BGR2LAB)
    lab[:, :, 0] = cv.createCLAHE(strength, (8, 8)).apply(lab[:, :, 0])
    return cv.cvtColor(lab, cv.COLOR_LAB2BGR)


def evidence(image, q):
    """Coherent original-luminance change on both sides of each proposed edge."""
    h, w = image.shape[:2]
    reduced = fit(image, 940)
    gray = cv.GaussianBlur(cv.cvtColor(reduced, cv.COLOR_BGR2GRAY), (3, 3), 0.65)
    sh, sw = gray.shape
    points = q * np.float32([sw / w, sh / h])
    radius = max(3, int(min(sw, sh) * 0.024))
    offsets = np.arange(-radius, radius + 1)
    scores = []
    for a, b in zip(points, np.roll(points, -1, axis=0), strict=True):
        length = np.linalg.norm(b - a)
        if length < 45:
            return np.zeros(4)
        t = (b - a) / length
        n = np.array([-t[1], t[0]])
        centers = a + np.linspace(0.10, 0.90, 26)[:, None] * (b - a)
        coords = (
            centers[:, None, None]
            + offsets[None, :, None, None] * n
            + np.arange(-2, 3)[None, None, :, None] * t
        )

        def sample(delta, coords=coords, n=n):
            p = coords + delta * n
            xy = np.rint(p).astype(np.int32)
            valid = ((xy >= 0) & (xy < [sw, sh])).all(axis=(2, 3))
            xy = np.clip(xy, [0, 0], [sw - 1, sh - 1])
            values = gray[xy[..., 1], xy[..., 0]].astype(np.float32).mean(axis=2)
            return np.where(valid, values, np.nan)

        g = sample(3) - sample(-3)
        broad = sample(7) - sample(-7)
        outer = sample(12) - sample(-12)
        rank = np.nan_to_num(
            abs(g) * 0.35
            + np.where(np.sign(g) == np.sign(broad), abs(broad) * 0.35, 0)
            + np.where(np.sign(g) == np.sign(outer), abs(outer) * 0.30, 0),
            nan=-1,
        )
        best = rank.argmax(axis=1)
        ix = np.arange(len(centers))
        g, broad, outer = g[ix, best], broad[ix, best], outer[ix, best]
        ok = (
            (abs(g) >= 3.5)
            & (abs(broad) >= 2.5)
            & (abs(outer) >= 2.5)
            & (np.sign(g) == np.sign(broad))
            & (np.sign(g) == np.sign(outer))
        )
        count = ok.sum()
        if count < 8:
            scores.append(0)
            continue
        selected = offsets[best[ok]]
        aligned = (abs(selected - np.median(selected)) <= max(3, radius * 0.48)).mean()
        coherent = max((g[ok] > 0).mean(), (g[ok] < 0).mean())
        wide = (abs(broad[ok]) >= 3.5).mean()
        scores.append(count / 26 * (0.32 + 0.26 * coherent + 0.20 * aligned + 0.22 * wide))
    return np.array(scores)


def enough(scores, strict=False):
    return (
        scores.min() >= (0.42 if strict else 0.31)
        and scores.mean() >= (0.60 if strict else 0.51)
        and (scores >= 0.62).sum() >= (3 if strict else 2)
    )


def warp(image, q, size=(320, 420)):
    w, h = size
    dst = np.float32([[0, 0], [w - 1, 0], [w - 1, h - 1], [0, h - 1]])
    return cv.warpPerspective(
        image, cv.getPerspectiveTransform(q, dst), size, borderMode=cv.BORDER_REPLICATE
    )


def folded(page):
    gray = cv.blur(cv.resize(page, (150, 140), interpolation=cv.INTER_AREA), (3, 9))
    gap = np.minimum(gray[:, 15:112], gray[:, 39:136]).astype(np.int16) - gray[:, 27:124]
    return (gap > 14).sum(axis=0).max() > 95


def rule_gap(page):
    # Repeated horizontal rules disappearing at an interior seam: never a
    # single hand-drawn line. Applied only to wide candidate pages.
    derivative = abs(cv.Sobel(cv.blur(page, (9, 1)), cv.CV_32F, 0, 1, ksize=3, scale=0.25))
    for x in range(64, 258, 2):
        a, b, c = [derivative[35:385, z - 3 : z + 4].mean(axis=1) for z in (x - 17, x + 17, x)]
        hits = np.flatnonzero((a >= 2.2) & (b >= 2.2))
        selected = []
        for y in hits:
            if not selected or y - selected[-1] >= 6:
                selected.append(y)
        if (
            len(selected) >= 8
            and (c[selected] < 0.48 * np.minimum(a[selected], b[selected])).mean() >= 0.67
            and c.sum() < 0.58 * min(a.sum(), b.sum())
        ):
            return True
    return False


def stripe_axis(gray):
    """A repeated row/column pattern is optional evidence, never one drawn line."""
    inner = gray[24:-24, 24:-24]
    ink = cv.subtract(cv.GaussianBlur(inner, (0, 0), 7), inner) > 24
    rows, cols = [np.minimum(ink.mean(axis=i), 0.3) for i in (1, 0)]

    def separated(profile):
        strong = np.flatnonzero(profile > max(0.025, float(np.median(profile)) + 0.025))
        return len(strong) > 0 and np.count_nonzero(np.diff(strong) > 4) >= 3

    if cols.std() > max(0.025, rows.std() * 1.8) and separated(cols):
        return 1
    if rows.std() > max(0.025, cols.std() * 1.8) and separated(rows):
        return 0
    return None


def content_axis(image, q, gray):
    try:
        result = orientation(image, q)
    except (ValueError, OSError, RuntimeError):
        result = None
    printed = stripe_axis(gray)
    if result is not None:
        # A strong, contradictory layout is ambiguous rather than permission
        # to rotate an entire spread into a plausible portrait crop.
        axis = result % 2
        return axis if printed is None or printed == axis else -1
    return printed


@dataclass
class Reading:
    status: str
    q: np.ndarray | None = None
    sharpness: float = 0.0
    page: np.ndarray | None = None
    raw: bytes = b""
    timestamp: int = 0
    confidence: float = 0.0
    area: float = 0.0
    verified_quad: np.ndarray | None = None

    def normal(self, shape):
        return None if self.q is None else self.q / np.float32(shape[1::-1])

    @property
    def ink(self):
        return signature(self.page)


def assess(image, q, live, expected=None, independent=False):
    if q is None or not np.isfinite(q).all():
        return Reading("edges")
    h, w = image.shape[:2]
    sides = np.linalg.norm(np.roll(q, -1, axis=0) - q, axis=1)
    a, b, c, d = sides
    area = cv.contourArea(q) / (w * h)
    norm = q / np.float32([w, h])
    if sides.min() < 30 or (live and sides.min() < 420):
        return Reading("edges")
    ratio = (a + c) / (b + d)
    # Physical rotations preserve leaf shape. The raw aspect alone cannot
    # distinguish a rotated leaf from an upright, seamless spread.
    aspect = min(ratio, 1 / ratio)
    landscape = ratio > 1.04
    target = expected is not None and np.linalg.norm(norm - expected, axis=1).max() <= 0.18
    if (
        not cv.isContourConvex(q)
        or aspect < 0.42
        or (not target and (abs(norm.mean(0) - 0.5) > [0.175, 0.22]).any())
    ):
        return Reading("edges")
    margin = np.minimum(q, [w, h] - q).min() / min(w, h)
    if margin < (0.015 if live else 0.003) or area < (0.26 if live else 0.18):
        return Reading("edges")
    if min(min(a, c) / max(a, c), min(b, d) / max(b, d)) < (0.65 if live else 0.55):
        return Reading("edges")
    # Require independent physical boundaries for every still, not only the
    # wide ones, so a candidate cannot finish in the neighboring leaf.
    strict = landscape or aspect >= 0.79
    scores = evidence(image, q) if strict or independent or not live else None
    if scores is not None and ((strict and margin < 0.022) or not enough(scores, strict)):
        return Reading("edges")
    gray = cv.cvtColor(warp(image, q), cv.COLOR_BGR2GRAY)
    if obstructed(gray):
        return Reading("blocked")
    sharp = float(cv.Laplacian(gray, cv.CV_32F).std())
    if sharp < 5:
        return Reading("blur")
    if gray.mean() < 65:
        return Reading("dark")
    if (gray > 251).mean() > 0.73:
        return Reading("contrast")
    axis = content_axis(image, q, gray)
    # A landscape-looking rectangle needs independent evidence of a
    # sideways portrait page. A portrait rectangle with sideways content
    # may actually be a rotated spread.
    if axis == -1 or (landscape and axis != 1) or (axis == 1 and 1 / ratio > 1.04):
        return Reading("edges")
    sideways = cv.rotate(gray, cv.ROTATE_90_CLOCKWISE)
    canonical = sideways if axis == 1 else gray
    other = gray if axis == 1 else sideways
    # A known upright layout lets us avoid mistaking a long horizontal
    # printed/drawn rule for a vertical book gutter. In ambiguous or square
    # layouts, inspect both axes and defer an uncertain capture.
    if folded(canonical) or ((axis is None or aspect >= 0.79) and folded(other)):
        return Reading("edges")
    if aspect >= 0.79 and (
        rule_gap(cv.resize(canonical, (320, 420)))
        or (axis is None and rule_gap(cv.resize(other, (320, 420))))
    ):
        return Reading("edges")
    return Reading(
        "hold", q, sharp, gray, confidence=0 if scores is None else float(scores.mean()), area=area
    )


def line_candidates(image):
    """POC 0.5/0.6 bounded Hough recovery, with original-pixel evidence later."""
    small = fit(image, 760)
    h, w = small.shape[:2]
    sy, sx = np.float32(image.shape[:2]) / small.shape[:2]
    gray = cv.GaussianBlur(cv.cvtColor(small, cv.COLOR_BGR2GRAY), (5, 5), 1)
    raw = cv.HoughLinesP(
        cv.Canny(gray, 18, 54),
        1,
        np.pi / 180,
        40,
        minLineLength=0.23 * min(w, h),
        maxLineGap=0.045 * min(w, h),
    )
    if raw is None:
        return []
    horizontal, vertical = [], []
    for x, y, u, v in raw.reshape(-1, 4):
        d = np.float32([u - x, v - y])
        if abs(d[0]) > 2 * abs(d[1]):
            horizontal.append((np.float32([x, y]), d, (y + v) / 2, np.linalg.norm(d)))
        elif abs(d[1]) > 1.8 * abs(d[0]):
            vertical.append((np.float32([x, y]), d, (x + u) / 2, np.linalg.norm(d)))

    def limited(lines, low, high):
        out = []
        for line in sorted(lines, key=lambda item: -item[3]):
            if low <= line[2] <= high and all(abs(old[2] - line[2]) >= 9 for old in out):
                out.append(line)
                if len(out) == 5:
                    break
        return out

    def cross(a, b):
        p, r, *_ = a
        q, s, *_ = b
        den = r[0] * s[1] - r[1] * s[0]
        if abs(den) < 1e-6:
            return np.float32([-1, -1])
        diff = q - p
        return p + r * ((diff[0] * s[1] - diff[1] * s[0]) / den)

    plausible = []
    for left, right, top, bottom in product(
        limited(vertical, 0.01 * w, 0.42 * w),
        limited(vertical, 0.58 * w, 0.99 * w),
        limited(horizontal, 0.01 * h, 0.36 * h),
        limited(horizontal, 0.64 * h, 0.99 * h),
    ):
        q = np.float32(
            [cross(left, top), cross(right, top), cross(right, bottom), cross(left, bottom)]
        )
        if (
            (q < np.float32([0.007 * w, 0.007 * h])) | (q > np.float32([0.993 * w, 0.993 * h]))
        ).any():
            continue
        area = cv.contourArea(q) / (w * h)
        sides = np.linalg.norm(np.roll(q, -1, axis=0) - q, axis=1)
        if not 0.21 <= area <= 0.90 or sides.min() < 40:
            continue
        aspect = (sides[0] + sides[2]) / (sides[1] + sides[3])
        if min(aspect, 1 / aspect) < 0.42:
            continue
        rank = (
            sum(
                min(1, line[3] / side)
                for line, side in zip((top, right, bottom, left), sides, strict=True)
            )
            + 0.65 * area
        )
        plausible.append((rank, q * np.float32([sx, sy])))
    return [q for _, q in sorted(plausible, key=lambda item: -item[0])[:14]]


def roi(image, expected):
    h, w = image.shape[:2]
    lo = expected.min(0)
    hi = expected.max(0)
    if (hi - lo < 0.20).any():
        return None
    start = np.maximum(0, np.floor((lo - 0.23 * (hi - lo)) * [w, h]).astype(int))
    end = np.minimum([w, h], np.ceil((hi + 0.23 * (hi - lo)) * [w, h]).astype(int))
    if ((end - start) < 100).any() or np.prod(end - start) > 0.93 * w * h:
        return None
    view = image[start[1] : end[1], start[0] : end[0]]
    local = detect(view)
    if local is None:
        return None
    bounds = np.float32(view.shape[1::-1])
    if ((local < 0.015 * bounds) | (local > 0.985 * bounds)).any():
        return None
    return local + start


def candidates(image, live, expected=None):
    raw_quad = detect(image)
    primary = assess(image, raw_quad, live, expected)
    if primary.q is not None or primary.status != "edges":
        return primary
    if expected is not None:
        local = roi(image, expected)
        if local is not None:
            found = assess(image, local.astype(np.float32), False, expected, independent=True)
            if found.q is not None:
                return found
    # Candidate recovery is bounded. CLAHE improves localization, never
    # changes the pixels that are checked or saved.
    small = fit(image, 1400)
    sy, sx = np.float32(image.shape[:2]) / small.shape[:2]
    good = []
    for strength in (1.8,) if live else (1.8, 3.0):
        improved = enhance(small, strength)
        q = detect(improved)
        if q is not None:
            candidate = assess(image, q * np.float32([sx, sy]), live, expected, independent=True)
            if candidate.q is not None:
                good.append(candidate)
        if not good or not live:
            for fraction in (0.11, 0.15, 0.18):
                trim = int(small.shape[1] * fraction)
                for x in (0, trim):
                    subset = improved[:, x : x + small.shape[1] - trim]
                    local = detect(subset)
                    if (
                        local is not None
                        and (
                            (local[:, 0] > 0.02 * subset.shape[1])
                            & (local[:, 0] < 0.98 * subset.shape[1])
                        ).all()
                    ):
                        local[:, 0] += x
                        candidate = assess(
                            image, local * np.float32([sx, sy]), live, expected, independent=True
                        )
                        if candidate.q is not None:
                            good.append(candidate)
        if good and live:
            break
    if not good:
        for q in line_candidates(enhance(small)):
            candidate = assess(image, q * np.float32([sx, sy]), live, expected, independent=True)
            if candidate.q is not None and enough(evidence(image, candidate.q), True):
                good.append(candidate)
            if len(good) >= 4:
                break
    if not good and not live and expected is None and raw_quad is None:
        # Manual capture without a live outline can retry a centered view;
        # the complete candidate still has to exist in original pixels.
        h, w = image.shape[:2]
        for fraction in (0.86, 0.70):
            rw, rh = int(w * fraction), int(h * fraction)
            x, y = (w - rw) // 2, (h - rh) // 2
            local = detect(image[y : y + rh, x : x + rw])
            if (
                local is None
                or (
                    (local < 0.015 * np.float32([rw, rh])) | (local > 0.985 * np.float32([rw, rh]))
                ).any()
            ):
                continue
            q = local + np.float32([x, y])
            candidate = assess(image, q, False, independent=True)
            if candidate.q is not None:
                good.append(candidate)
    if not good:
        return primary
    good.sort(key=lambda r: r.confidence + 0.20 * r.area, reverse=True)
    best = good[0]
    for other in good[1:]:
        if (
            np.linalg.norm(best.normal(image.shape) - other.normal(image.shape), axis=1).max()
            > 0.085
            and best.confidence - other.confidence < 0.15
        ):
            return Reading("edges")
    return best


def identity(gray):
    small = cv.resize(gray, (96, 128), interpolation=cv.INTER_AREA)
    high = cv.subtract(cv.GaussianBlur(small, (7, 7), 1.5), small).astype(np.float32)
    return np.maximum(0, high - np.median(high, axis=1, keepdims=True) - 2)


def identity_agrees(first, second, strict):
    a, b = identity(first), identity(second)
    textured = [(v >= 5).sum() >= 100 for v in (a, b)]
    if not any(textured):
        return not strict
    if not all(textured):
        return False
    ref = a[4:-4, 4:-4]
    power = (ref * ref).sum()
    best = 0
    for y, x in product(range(9), repeat=2):
        crop = b[y : y + 120, x : x + 88]
        score = (crop * ref).sum() / np.sqrt(max(1, power * (crop * crop).sum()))
        best = max(best, score)
    return best >= (0.68 if strict else 0.54)


def compatible(a, b, strict=False):
    if a.shape != b.shape:
        return False
    # Distinct ink and optical flow are required to distinguish a stationary
    # page from a turn with an unchanged outline.
    first = cv.resize(a, (240, 320))
    second = cv.resize(b, (240, 320))
    kp = cv.goodFeaturesToTrack(first, 96, 0.012, 7)
    if kp is None or len(kp) < 10:
        return bool(not strict and cv.mean(cv.absdiff(first, second))[0] < 2)
    end, ok, err = cv.calcOpticalFlowPyrLK(first, second, kp, None, winSize=(15, 15), maxLevel=2)
    if end is None:
        return False
    mask = (ok.ravel() > 0) & (err.ravel() < 25)
    if mask.sum() < max(10, len(kp) * 0.74):
        return False
    delta = (end - kp).reshape(-1, 2)[mask]
    dis = np.linalg.norm(delta, axis=1)
    if (dis <= 4).mean() < 0.84 or dis.mean() > 3.5:
        return False
    movement = np.median(delta, axis=0)
    if strict and np.linalg.norm(movement) > 2:
        return False
    aligned = cv.warpAffine(
        second,
        np.float32([[1, 0, -movement[0]], [0, 1, -movement[1]]]),
        (240, 320),
        borderMode=cv.BORDER_REPLICATE,
    )
    diff = cv.absdiff(first, aligned)
    cells = cv.resize(diff, (8, 10), interpolation=cv.INTER_AREA)
    return bool(
        diff.mean() < 8.5
        and (cells > 16).mean() < 0.08
        and identity_agrees(first, aligned, strict)
        and (not strict or not changed_entries(signature(first), signature(aligned), 0, 0))
    )


class SingleGate:
    def __init__(self):
        self.saved = []
        self.pending = None
        self.reset()

    def reset(self):
        self.last = None
        self.anchor = None
        self.count = 0
        self.since = 0
        self.confirm = False
        self.held = 0
        self.prior = None
        self.last_shape = None

    def report(self, status, corners=None):
        return {
            "status": status,
            "progress": 1 if status in {"processing", "review"} else min(0.95, self.held / HOLD_MS),
            "outline": None if corners is None else corners.round(6).tolist(),
        }

    def inspect(self, image, now, raw, automatic=True, manual=False):
        self.pending = None
        # Live frame dimensions are unchanged by camera aspect-fit.
        if not automatic and not manual:
            self.reset()
        prior = self.prior
        if prior is not None and not 0 < now - prior <= MAX_GAP_MS:
            self.reset()
        if automatic and not manual and self.confirm and self.last is not None:
            # Confirm on a genuinely newer image with the previous fixed quad.
            # Do not repeat the costly global search: a moving or changed leaf
            # must fail independent geometry and strict identity instead of
            # being re-centered. The eventual still is still redetected.
            if self.last_shape == image.shape:
                expected = self.last.normal(image.shape)
                proof = assess(image, self.last.q, True, expected, independent=True)
                if proof.q is not None and compatible(self.last.page, proof.page, strict=True):
                    proof.raw, proof.timestamp = raw, now
                    self.pending = proof
                    self.reset()
                    return self.report("processing", proof.normal(image.shape))
            self.reset()
        current = candidates(image, not manual)
        if current.q is None:
            self.reset()
            return self.report("manual-review" if manual else current.status)
        current.raw, current.timestamp = raw, now
        corners = current.normal(image.shape)
        if manual:
            self.reset()
            self.pending = current
            return self.report("review", corners)
        if not automatic:
            return self.report("manual", corners)
        if repeated(self.saved, current.ink):
            self.reset()
            return self.report("duplicate")
        stable = (
            self.last is not None
            and self.last_shape == image.shape
            and np.linalg.norm(corners - self.anchor, axis=1).max() < 0.045
            and compatible(self.last.page, current.page)
        )
        if not stable:
            self.reset()
            self.anchor = corners
            self.since = now
            self.count = 1
        else:
            self.count += 1
            self.held = now - self.since
            if self.count >= 3 and self.held >= HOLD_MS:
                self.confirm = True
        self.last, self.prior = current, now
        self.last_shape = image.shape
        return self.report("confirming" if self.confirm else "hold", corners)

    def verify(self, current):
        full = decode_camera(current.raw)
        small = fit(full, 1200)
        # Redetect independently on the full JPEG (at bounded analysis scale),
        # verify identity and physical edges, then map to untouched pixels.
        # The expected quad is derived from the same stream, unlike CameraX.
        expected = current.normal(full.shape)
        # current.q is already in full JPEG coordinates (the live engine
        # scales internally only for inference).
        found = candidates(small, False, expected)
        if (
            found.q is None
            or np.linalg.norm(found.normal(small.shape) - expected, axis=1).max() > 0.065
            or not compatible(current.page, found.page)
        ):
            return None
        q = (found.normal(small.shape) * np.float32(full.shape[1::-1])).astype(np.float32)
        checked = assess(full, q, False, expected, independent=True)
        if checked.q is None or not compatible(current.page, checked.page):
            return None
        return full, q
