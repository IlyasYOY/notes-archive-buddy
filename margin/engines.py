"""Thin local adapters. Every engine receives only image paths in var/."""

from __future__ import annotations

import json
import math
import os
import subprocess
import sys
import time
from pathlib import Path

import cv2 as cv
import numpy as np
import yaml
from PIL import Image, ImageOps

from .files import LOCK, ROOT, data_path, verified_model
from .vision import clockwise, rectify


def peak_mib():
    try:
        import resource

        value = resource.getrusage(resource.RUSAGE_SELF).ru_maxrss
        return round(value / (1048576 if sys.platform == "darwin" else 1024), 2)
    except ImportError:
        return None


def lines_text(lines):
    return "\n".join(row["text"] for row in lines)


class Vision:
    name = "vision"

    def __init__(self):
        self.child = subprocess.Popen(
            [ROOT / ".build" / "vision"],
            cwd=ROOT,
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            text=True,
            encoding="utf-8",
        )
        try:
            self.info = self.call("info")
        except Exception:
            self.close()
            raise

    def call(self, op, path=None, **options):
        request = {"op": op, **options}
        if path is not None:
            request["path"] = str(data_path(path))
        self.child.stdin.write(json.dumps(request) + "\n")
        self.child.stdin.flush()
        line = self.child.stdout.readline()
        if not line:
            raise RuntimeError("Процесс Vision завершился")
        result = json.loads(line)
        if "error" in result:
            raise RuntimeError(f"Vision · {result['error']}")
        return result

    def read(self, path):
        result = self.call("ocr", path)
        return {
            "lines": result["lines"],
            "text": lines_text(result["lines"]),
            "peakMiB": result["rssMiB"],
        }

    def close(self):
        self.child.stdin.close()
        try:
            self.child.wait(timeout=5)
        except subprocess.TimeoutExpired:
            self.child.kill()
            self.child.wait()
        self.child.stdout.close()


def db_rectangles(scores, shape):
    """DB thresholding, polygon confidence and expansion for the line recognizer."""
    h, w = shape[:2]
    scale = np.float32([w / scores.shape[1], h / scores.shape[0]])
    contours, _ = cv.findContours(
        (scores > 0.3).astype(np.uint8), cv.RETR_LIST, cv.CHAIN_APPROX_SIMPLE
    )
    boxes = []
    for c in sorted(contours, key=cv.contourArea, reverse=True)[:1000]:
        center, (width, height), angle = cv.minAreaRect(c)
        if min(width, height) < 3:
            continue
        x, y, cw, ch = cv.boundingRect(c)
        mask = np.zeros((ch, cw), np.uint8)
        cv.fillPoly(mask, [c - np.int32([x, y])], 1)
        conf = float(cv.mean(scores[y : y + ch, x : x + cw], mask)[0])
        if conf < 0.60:
            continue
        extra = 1.5 * width * height / (width + height)
        rect = clockwise(cv.boxPoints((center, (width + extra, height + extra), angle)) * scale)
        rect[:, 0] = np.clip(rect[:, 0], 0, w - 1)
        rect[:, 1] = np.clip(rect[:, 1], 0, h - 1)
        boxes.append(rect)
    # Collect elements on the same baseline, then read left to right.
    boxes.sort(key=lambda b: float(b[:, 1].mean()))
    groups = []
    for rect in boxes:
        y = rect[:, 1].mean()
        if not groups or y - groups[-1][0][:, 1].mean() > 0.42 * np.ptp(rect[:, 1]):
            groups.append([])
        groups[-1].append(rect)
    return [rect for group in groups for rect in sorted(group, key=lambda b: b[:, 0].min())]


class Paddle:
    name = "pp"

    def __init__(self):
        import onnxruntime as ort

        ort.disable_telemetry_events()
        options = ort.SessionOptions()
        options.intra_op_num_threads = 3
        options.inter_op_num_threads = 1
        options.log_severity_level = 3
        det, rec = verified_model("det"), verified_model("rec")

        def model(p):
            return ort.InferenceSession(
                str(p / "inference.onnx"), sess_options=options, providers=["CPUExecutionProvider"]
            )

        self.det = model(det)
        self.rec = model(rec)
        dictionary = yaml.safe_load((rec / "inference.yml").read_text())["PostProcess"][
            "character_dict"
        ]
        self.labels = ["", *dictionary, " "]
        if self.rec.get_outputs()[0].shape[-1] != len(self.labels):
            raise ValueError("Словарь не соответствует модели")
        self.info = {
            "version": ort.__version__,
            "device": "CPU",
            "models": [LOCK[k]["revision"] for k in ("det", "rec")],
            "languages": ["ru", "en"],
            "longSide": 960,
            "height": 48,
        }

    @staticmethod
    def run(model, arr):
        return model.run(
            None, {model.get_inputs()[0].name: np.ascontiguousarray(arr.transpose(2, 0, 1)[None])}
        )[0][0]

    def detect(self, image):
        h, w = image.shape[:2]
        k = 960 / max(h, w)
        shape = (max(32, round(w * k / 32) * 32), max(32, round(h * k / 32) * 32))
        bgr = cv.resize(image, shape).astype(np.float32) / 255
        bgr = (bgr - np.float32([0.485, 0.456, 0.406])) / np.float32([0.229, 0.224, 0.225])
        scores = self.run(self.det, bgr)[0]
        return db_rectangles(scores, image.shape)

    def recognize(self, image):
        h, w = image.shape[:2]
        width = min(3200, max(1, math.ceil(48 * w / h)))
        tensor = np.zeros((48, max(320, width), 3), np.float32)
        tensor[:, :width] = cv.resize(image, (width, 48)).astype(np.float32) / 127.5 - 1
        pred = self.run(self.rec, tensor)
        ids = np.argmax(pred, axis=1)
        keep = (ids != 0) & (ids != np.r_[-1, ids[:-1]])
        if not keep.any():
            return "", 0.0
        text = "".join(self.labels[i] for i in ids[keep])
        return text, float(pred.max(axis=1)[keep].mean())

    def read(self, path):
        im = cv.imread(str(data_path(path)))
        if im is None:
            raise ValueError("Изображение не открывается")
        h, w = im.shape[:2]
        lines = []
        for box in self.detect(im):
            piece = rectify(im, box)
            if piece.shape[0] > 1.6 * piece.shape[1]:
                piece = cv.rotate(piece, cv.ROTATE_90_COUNTERCLOCKWISE)
            text, confidence = self.recognize(piece)
            if text.strip():
                coords = np.r_[box.min(axis=0), box.max(axis=0)] / [w, h, w, h]
                lines.append(
                    {
                        "text": text,
                        "confidence": round(confidence, 5),
                        "box": coords.round(6).tolist(),
                    }
                )
        return {"text": lines_text(lines), "lines": lines, "peakMiB": peak_mib()}

    def close(self):
        pass


class PaddleVL:
    name = "vl"

    def __init__(self):
        os.environ.update(
            HF_HUB_OFFLINE="1", HF_HUB_DISABLE_TELEMETRY="1", TOKENIZERS_PARALLELISM="false"
        )
        import torch
        import transformers
        from transformers import AutoModelForImageTextToText, AutoProcessor

        self.torch = torch
        torch.set_num_threads(4)
        p = verified_model("vl")
        self.processor = AutoProcessor.from_pretrained(
            p, local_files_only=True, trust_remote_code=False
        )
        self.model = (
            AutoModelForImageTextToText.from_pretrained(
                p, dtype=torch.float32, local_files_only=True, trust_remote_code=False
            )
            .to("cpu")
            .eval()
        )
        self.info = {
            "torch": torch.__version__,
            "transformers": transformers.__version__,
            "device": "CPU",
            "threads": 4,
            "model": LOCK["vl"]["revision"],
            "maxPixels": 1003520,
            "maxTokens": 4096,
            "prompt": "OCR:",
        }

    def read(self, path):
        with Image.open(data_path(path)) as im:
            rgb = ImageOps.exif_transpose(im).convert("RGB")
        prompt = [
            {
                "role": "user",
                "content": [
                    {"type": "image", "image": rgb},
                    {"type": "text", "text": self.info["prompt"]},
                ],
            }
        ]
        inputs = self.processor.apply_chat_template(
            prompt,
            add_generation_prompt=True,
            tokenize=True,
            return_dict=True,
            return_tensors="pt",
            processor_kwargs={
                "images_kwargs": {
                    "size": {"shortest_edge": 112896, "longest_edge": self.info["maxPixels"]}
                }
            },
        )
        with self.torch.inference_mode():
            result = self.model.generate(
                **inputs, max_new_tokens=self.info["maxTokens"], do_sample=False, use_cache=True
            )
        ids = result[0][inputs["input_ids"].shape[-1] :]
        text = self.processor.decode(ids, skip_special_tokens=True)
        return {
            "text": text,
            "lines": None,
            "tokens": len(ids),
            "truncated": len(ids) >= self.info["maxTokens"],
            "peakMiB": peak_mib(),
        }

    def close(self):
        pass


ENGINES = {"pp": Paddle, "vision": Vision, "vl": PaddleVL}


def timed_read(engine, path: Path):
    start = time.perf_counter()
    result = engine.read(path)
    result["elapsedMs"] = round((time.perf_counter() - start) * 1000, 2)
    return result
