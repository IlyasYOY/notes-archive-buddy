"""Prepare a single, explicitly chosen photo. Only the local browser sees the preview."""

from __future__ import annotations

import base64
import io
import secrets
import subprocess
import sys
import tempfile
from dataclasses import dataclass
from pathlib import Path

import cv2 as cv
import numpy as np
from PIL import Image, ImageOps

from .files import private_dir
from .orientation import orientation
from .vision import clockwise, detect, dimensions, encode, fit, page_layout


def from_heic(data, base):
    if sys.platform != "darwin":
        raise ValueError("На этом компьютере подготовь копию HEIC в PNG или JPEG.")
    with tempfile.TemporaryDirectory(dir=private_dir(base)) as name:
        source, target = Path(name) / "in.heic", Path(name) / "out.png"
        source.write_bytes(data)
        try:
            subprocess.run(
                ["/usr/bin/sips", "-s", "format", "png", str(source), "--out", str(target)],
                timeout=30,
                check=True,
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
            )
            return target.read_bytes()
        except (OSError, subprocess.SubprocessError):
            raise ValueError("Не удалось прочитать HEIC. Попробуй копию в PNG или JPEG.") from None


def decode_photo(data, base):
    heic = data[4:8] == b"ftyp" and data[8:12] in (b"heic", b"heix", b"mif1", b"hevc")
    try:
        with Image.open(io.BytesIO(from_heic(data, base) if heic else data)) as image:
            if (
                image.format not in ("JPEG", "PNG")
                or min(image.size) < 150
                or image.width * image.height > 52_000_000
                or getattr(image, "is_animated", False)
            ):
                raise ValueError("Выбери один снимок PNG, JPEG или HEIC до 52 Мп.")
            suffix = "heic" if heic else {"PNG": "png", "JPEG": "jpg"}[image.format]
            image.thumbnail((4608, 4608), Image.Resampling.LANCZOS)
            pixels = ImageOps.exif_transpose(image).convert("RGB")
            return cv.cvtColor(np.asarray(pixels), cv.COLOR_RGB2BGR), suffix
    except (Image.DecompressionBombError, OSError, SyntaxError):
        raise ValueError(
            "Не удалось открыть фото. Поддерживаются PNG, JPEG и HEIC на Mac."
        ) from None


@dataclass
class PendingPhoto:
    client: str
    token: str
    frame: np.ndarray
    original: bytes
    suffix: str
    rotation: int

    @classmethod
    def open(cls, client, data, base, rotation):
        if rotation not in (0, 90, 180, 270):
            raise ValueError("Проверь угол поворота.")
        frame, suffix = decode_photo(data, base)
        if rotation:
            frame = np.ascontiguousarray(np.rot90(frame, -(rotation // 90)))
        return cls(client, secrets.token_urlsafe(24), frame, data, suffix, rotation)

    def preview(self, finder, *, orient=False):
        h, w = self.frame.shape[:2]
        outline = detect(self.frame)
        if outline is None:
            outline = finder(self.frame, "single")
        turns = None
        if orient and outline is not None:
            try:
                turns = orientation(self.frame, outline)
            except Exception:
                # Unexpected runtime/driver failures must leave manual rotation available.
                turns = None
            if turns:
                self.frame = np.ascontiguousarray(np.rot90(self.frame, turns))
                self.rotation = (self.rotation - 90 * turns) % 360
                for _ in range(turns):
                    outline = np.column_stack((outline[:, 1], w - 1 - outline[:, 0]))
                    h, w = w, h
                outline = clockwise(outline)
        corners = None
        ratio = w / h
        if outline is not None:
            width, height = dimensions(outline)
            ratio = width / height
            corners = np.clip(outline / [w - 1, h - 1], 0, 1).tolist()
        return dict(
            photo=self.token,
            width=w,
            height=h,
            rotation=self.rotation,
            autoTurns=turns,
            corners=corners,
            mode=page_layout(ratio, 1),
            preview=base64.b64encode(encode(fit(self.frame, 1400), ".jpg", 92)).decode("ascii"),
        )
