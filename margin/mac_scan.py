"""Live Mac camera. Port of ScanGate and PageTracker in mobile/android.

The detector produces a display reading first. Only a fresh, measured reading
can be committed, and the original JPEG always travels with its own corners.
"""

import io
from dataclasses import dataclass

import cv2 as cv
import numpy as np
from PIL import Image

from .mac_edges import contours, intensity_range, outline
from .vision import MAX_PIXELS, decode_camera, rectify

HOLD_MS = 320
MAX_GAP_MS = 600
TRACK_MS = 420


def preview(raw):
    with Image.open(io.BytesIO(raw)) as image:
        if (
            image.format != "JPEG"
            or image.width * image.height > MAX_PIXELS
            or min(image.size) < 120
        ):
            raise ValueError("Неподдерживаемый размер кадра")
        longest = max(image.size)
    mode = (
        cv.IMREAD_REDUCED_GRAYSCALE_4
        if longest >= 3200
        else cv.IMREAD_REDUCED_GRAYSCALE_2
        if longest >= 1600
        else cv.IMREAD_GRAYSCALE
    )
    gray = cv.imdecode(np.frombuffer(raw, np.uint8), mode)
    if gray is None:
        raise ValueError("Не удалось прочитать кадр.")
    return scale(gray)


def scale(gray):
    ratio = 800 / max(gray.shape)
    return cv.resize(
        gray,
        None,
        fx=ratio,
        fy=ratio,
        interpolation=cv.INTER_AREA if ratio < 1 else cv.INTER_LINEAR,
    )


def missing_edge(gray, span):
    if gray.mean() < 45:
        return "dark"
    if span < 32:
        return "contrast"
    small = cv.resize(gray, (80, 60), interpolation=cv.INTER_AREA)
    mask = cv.threshold(small, 0, 255, cv.THRESH_OTSU)[1]
    for c in contours(mask, True):
        x, y, w, h = cv.boundingRect(c)
        area = cv.contourArea(c)
        if area < max(mask.size * 0.24, w * h * 0.72):
            continue
        edges = (x == 0, x + w == 80, y == 0, y + h == 60)
        if sum(edges) == 1:
            return ("left", "right", "top", "bottom")[edges.index(True)]
        if area > mask.size * 0.75:
            return "contrast"
    return "edges"


def obstructed(page):
    tiny = cv.resize(page, (64, 64), interpolation=cv.INTER_AREA).astype(np.int16)
    for side in (tiny, tiny.T):
        for edge in (side[1:16], side[-16:-1]):
            paper = np.minimum(edge[:, :44], edge[:, 20:])
            dark = cv.boxFilter(edge, -1, (7, 1), normalize=False)[:, 10:54]
            if ((dark < 7 * (paper - 50)).sum(0) >= 13).any():
                return True
    return False


def signature(page):
    small = cv.resize(page, (96, 96), interpolation=cv.INTER_AREA)
    ink = cv.subtract(cv.GaussianBlur(small, (9, 9), 2), small)
    return cv.threshold(ink, 6, 55, cv.THRESH_TOZERO)[1].clip(max=55)


def strokes(ink):
    return cv.GaussianBlur(ink[4:92, 4:92].copy(), (7, 7), 1.25)


def matches(reference, current, paused):
    original = strokes(reference)
    template = original[4:84, 4:84]
    if template.std() < 0.1:
        return not paused and cv.norm(original, current, cv.NORM_INF) <= 3
    scores = cv.matchTemplate(current, template, cv.TM_CCOEFF_NORMED)
    return scores.max() >= (0.8 if paused else 0.67)


def agreement(a, b, dx, dy):
    # Exclude the variable shadow at the spine. Compare blocks of 11x11
    # independently so that a shared journal template cannot hide new notes.
    left = a[4:92, 4:92].astype(np.float32)
    right = b[4 + dy : 92 + dy, 4 + dx : 92 + dx].astype(np.float32)
    left[:, 42:47] = right[:, 42:47] = 0

    def blocks(x):
        return x.reshape(8, 11, 8, 11).sum((1, 3))

    numerator = blocks(2 * left * right)
    energy = blocks(left * left + right * right)
    return np.divide(numerator, energy, out=np.full_like(energy, np.nan), where=energy >= 16000)


def changed_entries(a, b, x, y):
    blocks = agreement(a, b, x, y)
    aligned = np.count_nonzero(blocks > 0.92)
    changed = blocks < 0.65
    if aligned < 4 or changed.sum() < 2:
        return False
    for dx in (-1, 0, 1):
        for dy in (-1, 0, 1):
            changed &= ~(agreement(a, b, x + dx, y + dy) >= 0.65)
    return 2 <= changed.sum() <= aligned


def ink_vectors(images):
    batch = np.stack(images).astype(np.float32)
    batch[:, :, 42:47] = 0
    return batch.reshape(len(images), -1)


def repeated(saved, ink):
    if not saved:
        return False
    # Evaluate the 36 rotations/shifts once per frame, in bounded batches.
    # Only plausible matches need the more expensive local block comparison.
    variants = [
        (np.rot90(ink, k), dx, dy) for k in range(4) for dx in (-1, 0, 1) for dy in (-1, 0, 1)
    ]
    current = ink_vectors([b[4 + y : 92 + y, 4 + x : 92 + x] for b, x, y in variants])
    energy = (current * current).sum(1)
    smooth = strokes(ink)
    for end in range(len(saved), 0, -64):
        batch = saved[max(0, end - 64) : end][::-1]
        original = ink_vectors([a[4:92, 4:92] for a in batch])
        total = (original * original).sum(1)[:, None] + energy
        if total.min() < 3500:
            return True
        scores = (2 * (original @ current.T) / total).reshape(len(batch), 4, 9)
        for a, rotations in zip(batch, scores, strict=True):
            good = np.flatnonzero(rotations.max(1) > 0.66)
            if good.size:
                k = good[0]
                if not changed_entries(a, *variants[k * 9 + rotations[k].argmax()]):
                    return True
            elif matches(a, smooth, True):
                return True
    return False


def follow(previous, current, corners):
    """Forward/backward optical flow from the last measurement, never a prediction."""
    h, w = previous.shape
    a = cv.resize(previous, (w // 2, h // 2), interpolation=cv.INTER_AREA)
    b = cv.resize(current, (w // 2, h // 2), interpolation=cv.INTER_AREA)
    mask = np.zeros_like(a)
    cv.fillConvexPoly(mask, (corners * 0.5).astype(np.int32), 255)
    before, after = cv.mean(a, mask)[0], cv.mean(b, mask)[0]
    if after < 8 or not before * 0.55 <= after <= before * 1.8:
        return None
    if abs(before - after) > 3:
        b = cv.convertScaleAbs(b, alpha=before / after)
    start = cv.goodFeaturesToTrack(a, 72, 0.018, 8, mask=mask)
    if start is None or len(start) < 8:
        return None
    end, ok, loss = cv.calcOpticalFlowPyrLK(a, b, start, None, winSize=(15, 15), maxLevel=1)
    back, reverse, _ = cv.calcOpticalFlowPyrLK(b, a, end, None, winSize=(15, 15), maxLevel=1)
    valid = (
        (ok > 0) & (reverse > 0) & (loss <= 20) & (np.linalg.norm(back - start, axis=2) <= 1.5)
    ).ravel()
    if valid.sum() < max(7, len(start) * 0.45):
        return None
    transform, inliers = cv.estimateAffinePartial2D(start[valid], end[valid])
    if transform is None or inliers.sum() < max(6, valid.sum() * 0.75):
        return None
    prediction = cv.transform(corners[None] * 0.5, transform)[0] * 2
    if (
        not (prediction >= 2).all()
        or not (prediction <= (w - 3, h - 3)).all()
        or np.linalg.norm(prediction - corners, axis=1).max() > 0.12 * max(w, h)
    ):
        return None
    return prediction


@dataclass
class Shot:
    time_ms: int
    sharpness: float
    raw: bytes
    corners: np.ndarray
    ink: np.ndarray

    def verify(self):
        frame = decode_camera(self.raw)
        gray = scale(cv.cvtColor(frame, cv.COLOR_BGR2GRAY))
        q = outline(gray, intensity_range(gray))
        if q is None or np.linalg.norm(q / gray.shape[::-1] - self.corners, axis=1).max() > 0.115:
            return None
        if obstructed(rectify(gray, q)):
            return None
        return frame, np.float32(q / gray.shape[::-1] * frame.shape[1::-1])


class ScanGate:
    def __init__(self):
        self.saved = []
        self.pending = None
        self.reset()

    def reset(self):
        self.previous = self.anchor = self.best = self.target = None
        self.held = self.count = 0
        self.paused = False

    def inspect(self, gray, now, raw=b""):
        self.pending = None
        span = intensity_range(gray)
        q = outline(gray, span)
        if self.previous is not None and (
            self.previous.shape != gray.shape or not 0 < now - self.prior <= MAX_GAP_MS
        ):
            self.reset()
        # A missing outer edge can leave a perfectly valid *half* spread.
        # Keep the whole book only if its marks still agree after tracking.
        shrunk = (
            q is not None
            and self.target is not None
            and cv.contourArea(q) < 0.68 * cv.contourArea(self.target)
        )
        if (q is None or shrunk) and self.previous is not None and now - self.prior <= TRACK_MS:
            prediction = follow(self.previous, gray, self.target)
            if prediction is not None and (
                not shrunk
                or matches(self.anchor, strokes(signature(rectify(gray, prediction))), True)
            ):
                self.paused = True
                return self.report("tracking", prediction / gray.shape[::-1])
        if q is None:
            self.reset()
            return self.report(missing_edge(gray, span))
        corners = q / gray.shape[::-1]
        page = rectify(gray, q)
        if obstructed(page):
            self.reset()
            return self.report("blocked")
        gain = min(7, max(1, 180 / span))
        sharpness = float(cv.Laplacian(page, cv.CV_32F).std()) * gain
        if sharpness < 4:
            self.reset()
            return self.report("blur", corners)
        if gain > 1:
            page = cv.addWeighted(page, gain, page, 0, 165 - page.mean() * gain)
        ink = signature(page)
        if repeated(self.saved, ink):
            self.reset()
            return self.report("duplicate")
        if (
            self.anchor is None
            or np.linalg.norm(q - self.target, axis=1).max() > 0.075 * max(gray.shape)
            or not matches(self.anchor, strokes(ink), self.paused)
        ):
            self.reset()
            self.anchor = ink
            self.count = 1
        elif self.paused:
            self.count = 2
        else:
            self.held += now - self.prior
            self.count += 1
        self.paused = False
        self.previous, self.target, self.prior = gray, q, now
        if self.best is None or self.best.sharpness < sharpness:
            self.best = Shot(now, sharpness, raw, corners, ink)
        if self.count >= 3 and self.held >= HOLD_MS:
            self.pending = self.best
            self.reset()
            return self.report("processing")
        return self.report("hold", corners)

    def report(self, status, corners=None):
        return {
            "status": status,
            "progress": 1 if status == "processing" else min(0.95, self.held / HOLD_MS),
            "outline": None if corners is None else corners.round(6).tolist(),
        }
