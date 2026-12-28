"""In-process notebook commands shared with the native Mac bridge."""

from __future__ import annotations

import base64
import json
import math
import threading
import time

import cv2 as cv
import numpy as np

from . import keychain
from .capture import Session
from .edges import EdgeFinder
from .files import within
from .library import Library, readings
from .photos import PendingPhoto
from .remote import OnDemand, Page
from .vision import clockwise, decode_camera, dimensions, page_layout

MIB = 1024 * 1024


class Conflict(Exception):
    pass


def settings(obj):
    result = {}
    for name in (
        "width",
        "height",
        "frameRate",
        "exposureTime",
        "focusDistance",
        "aspectRatio",
        "rotation",
    ):
        v = obj.get(name)
        if type(v) in (int, float) and math.isfinite(v) and abs(v) < 1e7:
            result[name] = v
    for name in ("label", "exposureMode", "focusMode"):
        v = obj.get(name)
        if isinstance(v, str):
            result[name] = v[:90]
    return result


def manual_corners(value, frame):
    if not value:
        return None
    corners = np.float32(json.loads(value))
    if (
        corners.shape != (4, 2)
        or not np.isfinite(corners).all()
        or corners.min() < 0
        or corners.max() > 1
    ):
        raise ValueError("Укажи четыре угла на листе")
    h, w = frame.shape[:2]
    pts = clockwise(corners * np.float32([w - 1, h - 1]))
    if not cv.isContourConvex(pts) or cv.contourArea(pts) < 0.07 * w * h:
        raise ValueError("Укажи четыре разных угла листа")
    return pts


def thumbnails(result, folder):
    def encoded(name):
        return base64.b64encode((folder / name).read_bytes()).decode("ascii")

    result["thumbnails"] = {side: encoded(side + "-thumb.jpg") for side in result["item"]["pages"]}
    if not result["thumbnails"]:
        result["thumbnail"] = encoded("preview.jpg")


class Studio:
    def __init__(self, base):
        self.base = base.resolve()
        self.owner = None
        self.last_seen = 0.0
        self.current = None
        self.recent = None
        self.lock = threading.Lock()
        self.reader = threading.Lock()
        self.finder = EdgeFinder()
        self.remote = OnDemand(base)
        self.library = Library(base)
        self.pending_photo = None

    def end(self):
        result = {}
        if self.current:
            result = self.current.finish()
            self.recent = (self.owner, self.current)
            self.finder.close()
        self.current = None
        self.owner = None
        return result

    def finish_photos(self, client=None):
        if self.pending_photo and (client is None or self.pending_photo.client == client):
            self.pending_photo = None
        if self.recent and (client is None or self.recent[0] == client):
            session = self.recent[1]
            if session.source == "photo" and not session.closed:
                session.finish()
                self.finder.close()

    def import_photo(self, client, obj):
        pending = self.pending_photo
        if not pending or pending.client != client or pending.token != obj.get("photo"):
            raise Conflict("Снимок закрыт. Открой файл ещё раз.")
        mode = obj.get("mode", "auto")
        if mode not in ("auto", "spread", "single"):
            raise ValueError("Выбери разворот или одну страницу.")
        quad = (
            manual_corners(json.dumps(obj["corners"]), pending.frame)
            if obj.get("corners")
            else None
        )
        if quad is None:
            raise ValueError("Укажи четыре угла страницы.")
        w, h = dimensions(quad)
        if mode == "auto":
            mode = page_layout(w, h)
        if min(w, h) < 250:
            raise ValueError("Страница слишком мала. Выбери область крупнее.")
        if mode == "spread" and not 1.09 <= w / h <= 2.05:
            raise ValueError("Проверь границы разворота.")
        session = self.recent[1] if self.recent and self.recent[0] == client else None
        book = "inbox"
        if session is None or session.source != "photo" or session.closed or session.book != book:
            if session and not session.closed:
                session.finish()
            self.finish_other_import(client)
            session = Session(self.base, source="photo", book=book)
            self.recent = (client, session)
        result = session.feed(
            pending.frame,
            action="manual",
            quad=quad,
            mode=mode,
            rotation=pending.rotation,
            source_file=(pending.suffix, pending.original),
        )
        if not (item := result["item"]):
            if result["status"] == "repeat":
                raise Conflict("Это фото уже подготовлено.")
            raise ValueError(result["hint"])
        folder = session.path / item["id"]
        self.pending_photo = None
        thumbnails(result, folder)
        return result

    def finish_other_import(self, client):
        if self.recent and self.recent[0] != client:
            self.finish_photos(self.recent[0])

    def online(self, path, client, obj):
        with self.lock:
            if path == "/api/model/cancel":
                self.remote.cancel(client, obj.get("ticket"))
                return {}
            source = self.image(client, obj, page_only=True)
            book, prompt, options, revision = self.library.context(obj)
            if obj.get("revision", revision) != revision or any(
                obj.get(k, v) != v for k, v in options.items()
            ):
                raise ValueError("Настройки изменились. Открой страницу заново.")
            if obj.get("batch") and readings(source.parent, obj["view"].split("-")[0]):
                raise ValueError("Страница уже обработана. Обнови список.")
            page = Page.inspect(
                source,
                obj.get("view"),
                displayed=obj.get("sha256"),
                instructions=prompt,
                book=book,
                **options,
            )
            if path == "/api/model/preview":
                return self.remote.preview(client, page)
            self.remote.confirm(client, page, obj.get("ticket"))
            self.last_seen = time.monotonic()
            if not self.reader.acquire(blocking=False):
                raise Conflict("Дождись завершения распознавания и проверь страницу заново.")
        try:
            return self.remote.recognize(page)
        finally:
            self.reader.release()

    def handle(self, path, client, headers, data):
        if path in ("/api/model/preview", "/api/model/confirm", "/api/model/cancel"):
            return self.online(path, client, json.loads(data))
        if path == "/api/key-status":
            return {"configured": keychain.configured()}
        with self.lock:
            if path == "/api/previous":
                return self.library.previous(client, json.loads(data))
            if path in ("/api/trash", "/api/pages"):
                if self.owner or self.reader.locked():
                    raise Conflict("Сначала заверши съёмку или распознавание.")
                obj = json.loads(data)
                return self.library.edit_pages(
                    client, obj, "trash" if path == "/api/trash" else obj.get("action")
                )
            if path in ("/api/layout", "/api/preview-layout"):
                if self.owner or self.reader.locked():
                    raise Conflict("Сначала заверши съёмку или распознавание.")
                return self.library.layout(
                    client, json.loads(data), preview=path == "/api/preview-layout"
                )
            if path == "/api/library":
                return self.library.list(client)
            if path == "/api/settings":
                obj = json.loads(data)
                if "apiKey" in obj:
                    if obj.get("action") != "default" or obj.get("access") != self.library.token(
                        client
                    ):
                        raise ValueError("Открой настройки заново.")
                    if self.reader.locked():
                        raise Conflict("Дождись завершения распознавания.")
                return self.library.update(obj)
            if path == "/api/history":
                obj = json.loads(data)
                source = self.image(client, obj, page_only=True)
                book, _, _, revision = self.library.context(obj)
                return dict(
                    book=book,
                    revision=revision,
                    records=readings(source.parent, obj["view"].split("-")[0]),
                )
            if path == "/api/photo/close":
                self.finish_photos(client)
                self.remote.tickets.pop(client, None)
                return {}
            if path == "/api/photo/cancel":
                pending = self.pending_photo
                if (
                    pending
                    and pending.client == client
                    and pending.token == json.loads(data).get("photo")
                ):
                    self.pending_photo = None
                    if not self.owner:
                        self.finder.close()
                return {}
            if path == "/api/image":
                return self.image(client, json.loads(data)).read_bytes()
            if self.owner and self.owner != client and time.monotonic() - self.last_seen > 75:
                self.end()
            if path in ("/api/photo", "/api/prepare"):
                if self.owner:
                    raise Conflict("Перед импортом заверши съёмку.")
                if path == "/api/photo":
                    photo = PendingPhoto.open(
                        client, data, self.base, int(headers.get("X-Rotation", "0"))
                    )
                    result = photo.preview(self.finder, orient=headers.get("X-Auto-Orient") == "1")
                    self.pending_photo = photo
                    return result
                return self.import_photo(client, json.loads(data))
            if path == "/api/reserve":
                if self.owner and self.owner != client:
                    raise Conflict("Камера уже занята")
                self.finish_photos()
                self.owner = client
            if self.owner != client:
                raise Conflict("Включи камеру заново")
            self.last_seen = time.monotonic()
            if path == "/api/reserve":
                return {}
            if path == "/api/start":
                if self.current is None:
                    self.current = Session(
                        self.base,
                        settings=settings(json.loads(data)),
                        fallback=self.finder,
                        book="inbox",
                    )
                return self.current.summary()
            if path == "/api/end":
                return self.end()
            if not self.current:
                raise Conflict("Сначала включи камеру")
            if path == "/api/frame":
                result = self.current.feed(decode_camera(data), raw=data, mode="auto")
                if shot := result["item"]:
                    thumbnails(result, self.current.path / shot["id"])
                return result
            raise ValueError("Неизвестная команда")

    def image(self, client, obj, *, page_only=False):
        if obj.get("access"):
            return self.library.image(client, obj, page_only)
        # Without the archive capability, allow only this client's current/latest series.
        session = self.current if self.owner == client else None
        if not session and self.recent and self.recent[0] == client:
            session = self.recent[1]
        if session and session.id == obj.get("session"):
            for item in session.items:
                if item["id"] != obj.get("id"):
                    continue
                if page_only and ("superseded" in item or item["mode"] == "cover"):
                    raise ValueError("Выбери актуальную страницу.")
                options = dict(item["pages"])
                if not page_only:
                    options["original"] = item["original"]
                for side in item["pages"]:
                    options[side + "-light"] = side + "-light.png"
                    options[side + "-scan"] = side + "-scan.png"
                if not page_only and "corrected" in item:
                    options["corrected"] = item["corrected"]
                if name := options.get(obj.get("view")):
                    source = session.path / item["id"] / name
                    if within(session.path, source) != source:
                        raise ValueError("Нет подготовленной страницы.")
                    return source
        raise ValueError("Кадр недоступен. Открой серию на диске")
