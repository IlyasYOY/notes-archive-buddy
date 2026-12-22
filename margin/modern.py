"""Russian handwriting control with identical PP-OCRv5 text regions and the Metrika reader."""

from __future__ import annotations

import math

import cv2 as cv
import numpy as np
import yaml

from .engines import Paddle
from .files import LOCK, verified_model


class ModernCyrillic(Paddle):
    """Keep the detector and ordering fixed. Adjust the recognizer's minimum padding width."""

    name = "pp6"

    def __init__(self):
        import onnxruntime as ort

        super().__init__()
        folder = verified_model("pp6")
        config = yaml.safe_load((folder / "inference.yml").read_text())
        self.rec = ort.InferenceSession(
            str(folder / "inference.onnx"),
            sess_options=self.det.get_session_options(),
            providers=["CPUExecutionProvider"],
        )
        self.labels = ["", *config["PostProcess"]["character_dict"], " "]
        if self.rec.get_outputs()[0].shape[-1] != len(self.labels):
            raise ValueError("Модель и словарь PP-OCRv6 не совпадают")
        self.info.update(
            models=[LOCK["det"]["revision"], LOCK["pp6"]["revision"]],
            languages=["ru"],
            minWidth=640,
            padding=1.5,
        )

    def recognize(self, image):
        h, w = image.shape[:2]
        width = min(3200, max(1, math.ceil(48 * w / h)))
        padded = max(self.info["minWidth"], math.ceil(self.info["padding"] * width))
        tensor = np.zeros((48, padded, 3), np.float32)
        tensor[:, :width] = cv.resize(image, (width, 48)).astype(np.float32) / 127.5 - 1
        pred = self.run(self.rec, tensor)
        ids = np.argmax(pred, axis=1)
        keep = (ids != 0) & (ids != np.r_[-1, ids[:-1]])
        if not keep.any():
            return "", 0.0
        return "".join(self.labels[i] for i in ids[keep]), float(pred.max(axis=1)[keep].mean())
