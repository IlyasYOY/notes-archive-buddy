"""Russian line-recognition control. Architecture is specified by the model's config.
See docs/BENCHMARK.md for the Puigcerver CRNN citation and model card.
"""

from __future__ import annotations

import cv2 as cv
import numpy as np
from PIL import Image

from .engines import Paddle
from .files import LOCK, load, verified_model


def network(torch, config):
    nn = torch.nn
    channels = config["num_channels"]
    height = config["img_height"]
    blocks = []
    for out, pool in zip(config["cnn_filters"], config["cnn_poolsize"], strict=True):
        blocks.extend(
            [nn.Conv2d(channels, out, 3, padding=1), nn.BatchNorm2d(out), nn.LeakyReLU(0.2)]
        )
        if pool:
            blocks.append(nn.MaxPool2d(pool))
            height //= pool
        channels = out
    net = nn.Module()
    net.cnn = nn.Sequential(*blocks)
    net.rnn = nn.LSTM(
        channels * height, config["rnn_hidden"], config["rnn_layers"], bidirectional=True
    )
    net.fc = nn.Linear(2 * config["rnn_hidden"], config["num_classes"])
    return net


class Cyrillic(Paddle):
    """Keep PP's text boxes unchanged to compare only the line recognizer."""

    name = "crnn"

    def __init__(self):
        import torch

        super().__init__()
        self.torch = torch
        torch.set_num_threads(3)
        folder = verified_model("crnn")
        cfg = load(folder / "model_config.json")
        weights = torch.load(folder / "best_model.pt", weights_only=True, map_location="cpu")
        self.net = network(torch, cfg)
        self.net.load_state_dict(weights["model_state_dict"], strict=True)
        self.net.eval()
        self.labels = weights["idx2char"]
        self.info = {
            "model": LOCK["crnn"]["revision"],
            "boxes": LOCK["det"]["revision"],
            "torch": torch.__version__,
            "height": cfg["img_height"],
            "device": "CPU",
            "language": "ru",
        }

    def recognize(self, image):
        h, w = image.shape[:2]
        height = self.info["height"]
        width = max(8, min(8192, int(w * height / h)))
        line = Image.fromarray(cv.cvtColor(image, cv.COLOR_BGR2GRAY))
        values = np.asarray(
            line.resize((width, height), Image.Resampling.LANCZOS), dtype=np.float32
        )
        array = self.torch.from_numpy(values / 127.5 - 1)[None, None]
        with self.torch.inference_mode():
            features = self.net.cnn(array).permute(3, 0, 1, 2).flatten(2)
            states, _ = self.net.rnn(features)
            prob = self.net.fc(states[:, 0]).softmax(1)
            confidence, ids = prob.max(1)
            ids = ids.numpy()
            choose = (ids != 0) & (ids != np.r_[-1, ids[:-1]])
            if not choose.any():
                return "", 0.0
            return "".join(self.labels[int(i)] for i in ids[choose]), float(
                confidence.numpy()[choose].mean()
            )


class NarrowCyrillic(Cyrillic):
    """Ablation for dense pages: suppress neighbouring lines in overlapping DB boxes."""

    name = "crnn-tight"

    def __init__(self):
        super().__init__()
        self.info["marginCrop"] = 0.15

    def recognize(self, image):
        h, w = image.shape[:2]
        pad = int(h * self.info["marginCrop"]) if w >= h * 2 else 0
        return super().recognize(image[pad : h - pad])
