"""Shared capture storage and browser/video capture rules."""

from __future__ import annotations

import hashlib
import tempfile
import time
import uuid
from dataclasses import dataclass
from datetime import datetime
from pathlib import Path

import cv2 as cv
import numpy as np

from .files import VAR, atomic_write, dump, load, private_dir
from .mac_edges import portions, seam
from .orientation import upright
from .vision import (
    Analysis,
    analyze,
    archive_scan,
    duplicate,
    encode,
    fit,
    normalize,
    page_layout,
    rectify,
    split,
)

HOLD = 0.60
VIDEO_HOLD = 0.45
MAX_GAP = 0.85
HINTS = {
    "edges": "Покажи все четыре угла на контрастном фоне",
    "clipped": "Края обрезаны. Отодвинь тетрадь немного дальше",
    "small": "Поднеси тетрадь ближе",
    "partial": "В кадре должен быть весь разворот",
    "hand": "Убери руку с бумаги",
    "dark": "Добавь света",
    "blur": "Не хватает резкости. Замри на секунду",
    "plain": "Поднеси тетрадь ближе и добавь света",
    "moving": "Удерживай тетрадь неподвижно",
    "hold": "Сохраняю, не двигай тетрадь",
    "duplicate": "Уже снято. Можно листать дальше",
    "saved": "Готово. Можно листать дальше",
    "review": "Кадр обработан. Проверь качество снимка",
    "manual": "Нажми кнопку съёмки или пробел",
    "repeat": "Такой кадр уже есть",
}


@dataclass
class Candidate:
    timestamp: float
    frame: np.ndarray
    raw: bytes | None
    analysis: Analysis
    rotation: int = 0
    hand_crop: bool = False
    automatic: bool = False


def motion(prev, current):
    if (
        prev is None
        or prev.rotation != current.rotation
        or prev.hand_crop != current.hand_crop
        or prev.analysis.mode != current.analysis.mode
    ):
        return True
    if not 0 < current.timestamp - prev.timestamp <= MAX_GAP:
        return True
    a, b = prev.analysis, current.analysis
    scale = max(current.frame.shape[:2])
    if a.quad is None or np.max(np.linalg.norm(a.quad - b.quad, axis=1)) > scale * 0.016:
        return True
    # Page turns can occur without moving the notebook's outer corners.
    return not duplicate(a.marks, b.marks)


class Session:
    def __init__(
        self,
        base: Path = VAR / "sessions",
        *,
        source="camera",
        settings=None,
        fallback=None,
        book="inbox",
    ):
        self.fallback = fallback
        self.id = datetime.now().strftime("%Y%m%d-%H%M%S") + "-" + uuid.uuid4().hex[:8]
        self.path = private_dir(base / self.id)
        self.book = book
        self.settings = settings or {}
        self.source = source
        self.hold = VIDEO_HOLD if source == "video" else HOLD
        self.frames = 0
        self.items = []
        self.issues = []
        self.events = []
        self.clips = []
        self.clip_settings = {}
        self.prints = {}
        self._problem = None
        self._since = None
        self._last = None
        self._best = None
        self._samples = 0
        self.started = time.monotonic()
        self.closed = False
        self.checkpoint()

    @property
    def active(self):
        return [x for x in self.items if "superseded" not in x]

    def summary(self):
        items = self.active
        return {
            "id": self.id,
            "captures": len(items),
            "pages": sum(len(x["pages"]) for x in items),
            "covers": sum(x["mode"] == "cover" for x in items),
            "review": sum(x["review"] for x in items),
            "warnings": len(self.issues),
            "clips": len(self.clips),
        }

    def checkpoint(self):
        dump(
            self.path / "session.json",
            {
                "schema": 1,
                "source": self.source,
                "book": self.book,
                "settings": self.settings,
                **self.summary(),
                "frames": self.frames,
                "closed": self.closed,
                "items": self.items,
                "issues": self.issues,
                "events": self.events,
                "recordings": self.clips,
                "clipSettings": self.clip_settings,
            },
        )

    def reset(self):
        self._since = self._last = self._best = None
        self._samples = 0

    def _problem_end(self, t):
        if self._problem:
            if t - self._problem["start"] >= 0.65:
                self.issues.append({**self._problem, "end": round(t, 3)})
            self._problem = None

    def finish(self, t=None):
        if not self.closed:
            if self._last and self._since is not None:
                self.issues.append(
                    {"start": self._since, "end": self._last.timestamp, "reason": "short"}
                )
            self._problem_end(time.monotonic() - self.started if t is None else t)
            self.reset()
            self.closed = True
            self.checkpoint()
        return self.summary()

    def _can_prepare(self, analysis):
        # Photo corners and dimensions are validated before import. A crop may
        # cover less than 20% of a high-resolution photo and still be large enough.
        if analysis.color is None or analysis.reason in {"partial", "clipped", "edges"}:
            return False
        return analysis.reason != "small" or (
            self.source == "photo" and min(analysis.color.shape[:2]) >= 250
        )

    def save_camera_frame(self, frame, quad, raw, timestamp, sharpness):
        """Commit an already verified native camera measurement."""
        color = rectify(frame, quad)
        metrics = {
            "geometry": "camera",
            "sharpness": round(sharpness, 2),
            "width": color.shape[1],
            "height": color.shape[0],
            "fill": round(cv.contourArea(quad) / (frame.shape[0] * frame.shape[1]), 3),
        }
        analysis = Analysis(quad, color, {}, metrics, None, "single")
        item = self._save(
            Candidate(timestamp, frame, raw, analysis, automatic=True), verify_fold=True
        )
        self.checkpoint()
        return item

    def _save(self, shot, replace=False, source_file=None, *, verify_fold=False):
        frame, analysis = shot.frame, shot.analysis
        if not self._can_prepare(analysis):
            raise ValueError(HINTS[analysis.reason or "edges"])
        raw = shot.raw if shot.raw is not None else encode(frame)
        digest = hashlib.sha256(raw).hexdigest()
        previous = self.active[-1] if self.active else None
        if replace and (
            not previous or (previous["mode"] == "cover") != (analysis.mode == "cover")
        ):
            raise ValueError("Для пересъёмки выбери прежний формат кадра")
        # A deliberately re-cropped file is a new preparation. A camera burst is not.
        if not replace and any(
            x["sha256"] == digest
            and (
                self.source != "photo"
                or (x["mode"] == analysis.mode and x["outline"] == analysis.outline(frame))
            )
            for x in self.active
        ):
            return None
        idx = f"{len(self.items) + 1:03d}"
        rawname = "original.jpg" if shot.raw is not None else "original.png"
        item = {
            "id": idx,
            "timestamp": round(shot.timestamp, 3),
            "mode": analysis.mode,
            "sha256": digest,
            "original": rawname,
            "size": [frame.shape[1], frame.shape[0]],
            "outline": analysis.outline(frame),
            "rotation": shot.rotation,
            "manualCorners": shot.hand_crop,
            "quality": analysis.metrics,
            "review": bool(analysis.reason) or analysis.metrics.get("occlusion") == "margin",
            "reason": analysis.reason,
            "pages": {},
        }
        # Publish the complete frame only after all derived images are ready.
        with tempfile.TemporaryDirectory(dir=self.path) as staging:
            folder = Path(staging) / idx
            if source_file is not None:
                suffix, content = source_file
                if self.source != "photo" or suffix not in {"jpg", "png", "heic"}:
                    raise ValueError("Неизвестный формат фото.")
                item["file"] = "source." + suffix
                item["sourceSha256"] = hashlib.sha256(content).hexdigest()
                atomic_write(folder / item["file"], content)
            atomic_write(folder / rawname, raw)
            color = analysis.color
            item["layoutVersion"] = 1
            fold = None
            if shot.automatic:
                color, turns = upright(color)
                item["autoTurns"] = turns
                if turns is None:
                    item["review"] = True
                if verify_fold:
                    fold = seam(color)
                    item["mode"] = "spread" if fold else "single"
                else:
                    item["mode"] = page_layout(color.shape[1], color.shape[0])
            corrected = archive_scan(color) if analysis.mode != "cover" else color
            # Keep full derivatives only for benchmark replay and non-page frames.
            if self.source == "video" or analysis.mode == "cover":
                atomic_write(folder / "corrected.png", encode(corrected))
                item["corrected"] = "corrected.png"
            if analysis.mode != "cover":
                offset = 0
                parts = portions(color, fold) if verify_fold else split(color, item["mode"])
                scans = portions(corrected, fold) if verify_fold else None
                for side, image in parts.items():
                    atomic_write(folder / f"{side}.png", encode(image))
                    atomic_write(folder / f"{side}-light.png", encode(normalize(image)))
                    scan = scans[side] if scans else corrected[:, offset : offset + image.shape[1]]
                    offset += image.shape[1]
                    atomic_write(folder / f"{side}-scan.png", encode(scan))
                    atomic_write(folder / f"{side}-thumb.jpg", encode(fit(scan, 360), ".jpg", 85))
                    item["pages"][side] = f"{side}.png"
            thumb = fit(color, 300)
            atomic_write(folder / "preview.jpg", encode(thumb, ".jpg", 85))
            if replace:
                item["replaces"] = previous["id"]
            dump(folder / "frame.json", item)
            folder.rename(self.path / idx)
        if replace:
            previous["superseded"] = idx
            self.prints.pop(previous["id"], None)
        self.items.append(item)
        if analysis.marks:
            self.prints[idx] = analysis.marks
        return item

    def feed(
        self,
        frame,
        *,
        t=None,
        mode="spread",
        action="auto",
        raw=None,
        quad=None,
        rotation=0,
        source_file=None,
    ):
        if self.closed or action not in {"auto", "preview", "manual", "retake"}:
            raise ValueError("Серия завершена или команда не поддерживается")
        t = float(time.monotonic() - self.started if t is None else t)
        self.frames += 1
        analysis = analyze(frame, mode, quad, self.fallback)
        shot = Candidate(t, frame, raw, analysis, rotation, quad is not None, mode == "auto")
        code = analysis.reason
        saved = None
        progress = 0
        if action in {"manual", "retake"}:
            self._problem_end(t)
            old = self.active[-1]["id"] if action == "retake" and self.active else None
            if not self._can_prepare(analysis):
                code = analysis.reason or "edges"
            elif self.source != "photo" and any(
                idx != old and duplicate(analysis.marks, x) for idx, x in self.prints.items()
            ):
                code = "repeat"
            else:
                saved = self._save(shot, replace=action == "retake", source_file=source_file)
                code = "repeat" if not saved else ("review" if analysis.reason else "saved")
            self.reset()
        elif action == "preview":
            self.reset()
            self._problem = None
            code = code or "manual"
        elif code:
            if self._samples >= 2 and t - self._since > 0.3:
                self.issues.append({"start": self._since, "end": round(t, 3), "reason": "short"})
            self.reset()
            if self._problem is None:
                self._problem = {"start": round(t, 3), "reason": code}
            elif code != "edges":
                self._problem["reason"] = code
        elif any(duplicate(analysis.marks, x) for x in self.prints.values()):
            code = "duplicate"
            self._problem_end(t)
            self.reset()
        else:
            self._problem_end(t)
            if motion(self._last, shot):
                if self._samples >= 2 and self._since is not None and t - self._since > 0.3:
                    self.issues.append(
                        {"start": self._since, "end": round(t, 3), "reason": "short"}
                    )
                self._since = t
                self._samples = 0
                self._best = shot
            self._samples += 1
            if analysis.metrics["sharpness"] > self._best.analysis.metrics["sharpness"]:
                self._best = shot
            self._last = shot
            progress = min(1, (t - self._since) / self.hold)
            code = "moving" if self._samples == 1 else "hold"
            if progress >= 1 and self._samples >= 3:
                saved = self._save(self._best)
                code = "saved" if saved else "repeat"
                self.reset()

        if not self.events or self.events[-1]["code"] != code or saved:
            self.events.append({"at": round(t, 3), "code": code, "mode": mode})
        if saved or self.frames % 25 == 0:
            self.checkpoint()
        return {
            "status": code,
            "hint": "Сохранено. Проверь, виден ли текст у пальцев"
            if saved and code == "saved" and saved["review"]
            else HINTS[code],
            "progress": round(progress, 2),
            "outline": analysis.outline(frame),
            "quality": analysis.metrics,
            "item": saved,
            **self.summary(),
        }


def replay(
    path: Path, *, mode=None, rotation=None, base=VAR / "sessions", fps_limit=6, fallback=None
):
    if not path.is_file() or path.suffix.lower() not in {".avi", ".webm", ".mp4", ".mov", ".mkv"}:
        raise ValueError("Нужен локальный видеофайл")
    meta = path.parent / "session.json"
    manifest = load(meta) if meta.is_file() else {}
    clip = manifest.get("clipSettings", {}).get(path.name, {})
    mode = mode or clip.get("mode", "spread")
    if rotation is None:
        rotation = clip.get("rotation", 0)
    if rotation not in (0, 90, 180, 270) or mode not in ("auto", "cover", "spread", "single"):
        raise ValueError("Неизвестное положение или формат тетради")
    video = cv.VideoCapture(str(path))
    if not video.isOpened():
        raise ValueError("Запись не открылась")
    try:
        fps = video.get(cv.CAP_PROP_FPS)
        # Chrome's WebM sometimes reports a 1000 Hz time base as its frame rate.
        # Follow presentation timestamps even if the nominal rate looks plausible.
        timed = path.suffix.lower() != ".avi" or not 0 < fps < 500
        if not 0 < fps < 500:
            fps = manifest.get("settings", {}).get("frameRate")
            if not isinstance(fps, (int, float)) or not 0 < fps < 500:
                fps = None
        session = Session(
            base,
            source="video",
            fallback=fallback,
            settings={
                "fps": fps,
                "step": 1 if timed else max(1, round(fps / fps_limit)),
                "timing": "timestamps" if timed else "constant",
                "rotation": rotation,
                "mode": mode,
            },
        )
        i = 0
        timestamp, next_sample = -1, 0
        while video.grab():
            if timed:
                current = video.get(cv.CAP_PROP_POS_MSEC) / 1000
                if not np.isfinite(current) or current < 0 or current <= timestamp:
                    if not fps:
                        raise ValueError("В записи нет ни меток времени, ни частоты кадров")
                    current = timestamp + 1 / fps if i else 0
                timestamp = current
            else:
                timestamp = i / fps
            if (timed and timestamp >= next_sample) or (
                not timed and i % session.settings["step"] == 0
            ):
                ok, frame = video.retrieve()
                if not ok:
                    raise ValueError("Не удалось прочитать кадр")
                if rotation:
                    frame = np.ascontiguousarray(np.rot90(frame, -(rotation // 90)))
                session.feed(frame, mode=mode, t=timestamp, rotation=rotation)
                next_sample = timestamp + 1 / fps_limit - 0.001
            i += 1
        if not i:
            raise ValueError("Пустая запись")
        session.finish(timestamp + (1 / fps if fps else 0))
        return session
    finally:
        video.release()
