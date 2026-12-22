"""Choose an initial photo rotation locally. No OCR or on-demand downloads."""

from __future__ import annotations

from functools import lru_cache

import cv2 as cv
import numpy as np

from .files import verified_model
from .vision import fit, rectify


@lru_cache(maxsize=1)
def classifier():
    try:
        path = verified_model("orientation") / "inference.onnx"
    except OSError:
        return None
    import onnxruntime as ort

    ort.disable_telemetry_events()
    options = ort.SessionOptions()
    options.intra_op_num_threads = 2
    options.log_severity_level = 3
    return ort.InferenceSession(str(path), sess_options=options, providers=["CPUExecutionProvider"])


def consensus(scores):
    """Undo each test rotation in score space, then require agreement and confidence."""
    if scores.shape != (4, 4) or not np.isfinite(scores).all():
        return None
    votes = np.stack([np.roll(row, k) for k, row in enumerate(scores)])
    means = votes.mean(axis=0)
    winner = int(means.argmax())
    if means[winner] < 0.70 or np.count_nonzero(votes.argmax(axis=1) == winner) < 3:
        return None
    return winner


def orientation(frame, outline):
    """Counterclockwise quarter turns. Use the entire sheet, including margins."""
    model = classifier()
    if model is None or outline is None:
        return None
    small = fit(frame, 1080)
    xy_scale = np.float32([small.shape[1] / frame.shape[1], small.shape[0] / frame.shape[0]])
    sheet = rectify(small, outline * xy_scale)
    rgb = cv.resize(sheet, (224, 224), interpolation=cv.INTER_AREA)[:, :, ::-1]
    if rgb.std(axis=(0, 1)).max() < 4:
        return None
    rgb = (rgb.astype(np.float32) / 255.0 - np.float32([0.485, 0.456, 0.406])) / np.float32(
        [0.229, 0.224, 0.225]
    )
    batch = np.stack([np.rot90(rgb, k) for k in range(4)]).transpose(0, 3, 1, 2)
    scores = model.run(None, {model.get_inputs()[0].name: np.ascontiguousarray(batch)})[0]
    return consensus(scores)


def upright(sheet):
    """Run on a saved candidate, never on every video frame."""
    small = fit(sheet, 1080)
    h, w = small.shape[:2]
    quad = np.float32([[0, 0], [w - 1, 0], [w - 1, h - 1], [0, h - 1]])
    try:
        turns = orientation(small, quad)
    except Exception:
        turns = None
    if turns is None:
        # A5 and its open spread have reciprocal aspect ratios. Text line
        # projections hint at the axis, but cannot distinguish top from bottom.
        gray = cv.cvtColor(small, cv.COLOR_BGR2GRAY)
        ink = cv.subtract(cv.GaussianBlur(gray, (0, 0), 7), gray) > 28
        inner = ink[h // 12 : -h // 12, w // 12 : -w // 12]
        rows, cols = (np.minimum(inner.mean(axis=a), 0.3).std() for a in (1, 0))
        if cols > max(0.025, rows * 1.8):
            turns = 1
    return np.ascontiguousarray(np.rot90(sheet, turns or 0)), turns
