"""Optional on-device document segmentation for hands and cluttered backgrounds."""

from __future__ import annotations

import base64

import cv2 as cv
import numpy as np

from .engines import Vision
from .files import ROOT
from .vision import clockwise, dimensions, encode, fit


def corners(reply, frame, mode):
    """Reject implausible results. Edge-touching candidates still need manual review."""
    if not reply.get("quad") or reply.get("confidence", 0) < 0.80:
        return None
    q = np.float32(reply["quad"])
    if q.shape != (4, 2) or not np.isfinite(q).all() or q.min() < 0 or q.max() > 1:
        return None
    h, w = frame.shape[:2]
    quad = clockwise(q * np.float32([w, h]))
    if not cv.isContourConvex(quad) or not 0.17 <= cv.contourArea(quad) / (h * w) <= 0.96:
        return None
    width, height = dimensions(quad)
    if mode == "spread" and not 1.09 <= width / height <= 2.05:
        return None
    return quad


class EdgeFinder:
    """One lazy Vision process per capture session. Portable detection runs first."""

    def __init__(self):
        self.worker = None
        self.enabled = (ROOT / ".build" / "vision").is_file()

    def __call__(self, frame, mode):
        if not self.enabled:
            return None
        try:
            if self.worker is None:
                self.worker = Vision()
            preview = encode(fit(frame, 1280), ".jpg", 91)
            reply = self.worker.call("document", jpeg=base64.b64encode(preview).decode("ascii"))
            return corners(reply, frame, mode)
        except (ValueError, RuntimeError, OSError):
            self.enabled = False
            self.close()
            return None

    def close(self):
        if self.worker is not None:
            try:
                self.worker.close()
            except OSError:
                pass
            self.worker = None
