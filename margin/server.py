"""Loopback-only capture tool. Local archive access is limited to capture manifests."""

from __future__ import annotations

import base64
import hmac
import json
import math
import re
import secrets
import subprocess
import sys
import threading
import time
import webbrowser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import cv2 as cv
import numpy as np
from PIL import UnidentifiedImageError

from . import keychain
from .capture import Session
from .edges import EdgeFinder
from .files import ROOT, VAR, atomic_write, within
from .library import Library, readings
from .photos import PendingPhoto
from .remote import OnDemand, Page, RemoteError
from .vision import clockwise, decode_camera, dimensions, page_layout

STATIC = ROOT / "web"
MIB = 1024 * 1024
MAX_CLIP = 48 * MIB
ID = re.compile(r"[a-zA-Z0-9-]{12,64}\Z")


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
            raise ValueError("Проверь границы разворота или выбери одну страницу.")
        session = self.recent[1] if self.recent and self.recent[0] == client else None
        book = self.library.book(obj.get("book", "inbox"))
        if session is None or session.source != "photo" or session.closed or session.book != book:
            if session and not session.closed:
                session.finish()
            self.finish_photos_for_other_tab(client)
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
                raise Conflict("Это фото уже подготовлено в текущей серии.")
            raise ValueError(result["hint"])
        folder = session.path / item["id"]
        self.pending_photo = None
        thumbnails(result, folder)
        return result

    def finish_photos_for_other_tab(self, client):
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
        if path == "/api/read":
            return self.read_text(client, json.loads(data))
        with self.lock:
            if path == "/api/trash":
                if self.owner or self.reader.locked():
                    raise Conflict("Сначала заверши съёмку или распознавание.")
                return self.library.trash(client, json.loads(data))
            if path == "/api/layout":
                if self.owner or self.reader.locked():
                    raise Conflict("Сначала заверши съёмку или распознавание.")
                return self.library.layout(client, json.loads(data))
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
                if obj.get("action") == "move" and obj.get("access") != self.library.token(client):
                    raise ValueError("Открой список страниц заново.")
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
                    raise Conflict("Камера уже открыта в другой вкладке")
                self.finish_photos()
                self.owner = client
            if self.owner != client:
                raise Conflict("Серия закрыта. Включи камеру заново")
            self.last_seen = time.monotonic()
            if path == "/api/reserve":
                return {}
            if path == "/api/start":
                if self.current is None:
                    self.current = Session(
                        self.base,
                        settings=settings(json.loads(data)),
                        fallback=self.finder,
                        book=self.library.book(json.loads(data).get("book", "inbox")),
                    )
                return self.current.summary()
            if path == "/api/end":
                return self.end()
            if not self.current:
                raise Conflict("Сначала включи камеру")
            if path == "/api/frame":
                rotation = int(headers.get("X-Rotation", "0"))
                if rotation not in (0, 90, 180, 270):
                    raise ValueError("Недопустимый угол поворота")
                frame = decode_camera(data)
                result = self.current.feed(
                    frame,
                    raw=data,
                    rotation=rotation,
                    mode=headers.get("X-Mode", "auto"),
                    action=headers.get("X-Action", "auto"),
                    quad=manual_corners(headers.get("X-Corners"), frame),
                )
                if shot := result["item"]:
                    thumbnails(result, self.current.path / shot["id"])
                return result
            if path == "/api/clip":
                if data.startswith(b"\x1aE\xdf\xa3"):
                    extension = "webm"
                elif data[4:8] == b"ftyp":
                    extension = "mp4"
                else:
                    raise ValueError("Браузер записал неизвестный формат видео")
                angle = int(headers.get("X-Rotation", "0"))
                mode = headers.get("X-Mode", "auto")
                if angle not in (0, 90, 180, 270) or mode not in (
                    "auto",
                    "cover",
                    "single",
                    "spread",
                ):
                    raise ValueError("Проверь настройки ролика")
                filename = f"clip-{len(self.current.clips) + 1:02d}.{extension}"
                atomic_write(self.current.path / filename, data)
                self.current.clips.append(filename)
                self.current.clip_settings[filename] = {"rotation": angle, "mode": mode}
                self.current.checkpoint()
                return self.current.summary()
            raise ValueError("Неизвестная команда")

    def image(self, client, obj, *, page_only=False):
        if obj.get("access"):
            return self.library.image(client, obj, page_only)
        # Without the archive capability, allow only this tab's current/latest series.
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

    def read_text(self, client, obj):
        with self.lock:
            path = self.image(client, obj)
            self.last_seen = time.monotonic()
        name = obj.get("engine")
        if name not in ("vision", "pp", "crnn", "pp6"):
            raise ValueError("Неизвестный движок")
        if not self.reader.acquire(blocking=False):
            raise Conflict("Дождись завершения распознавания")
        try:
            # Isolate native runtimes from the capture loop, including failures in drivers.
            try:
                run = subprocess.run(
                    [sys.executable, "-m", "margin.read_image", str(path), name],
                    cwd=ROOT,
                    stdout=subprocess.PIPE,
                    stderr=subprocess.DEVNULL,
                    timeout=120,
                    check=False,
                )
            except subprocess.TimeoutExpired as error:
                raise ValueError(
                    "Обработка заняла больше двух минут. Исходник сохранён."
                ) from error
            if run.returncode:
                target = {
                    "vision": "make vision",
                    "pp": "make setup",
                    "crnn": "make setup-vl models-crnn",
                    "pp6": "make models-pp6",
                }[name]
                raise ValueError(f"Не удалось запустить OCR. Проверь установку через {target}.")
            return json.loads(run.stdout)
        finally:
            self.reader.release()


class CaptureServer(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = False
    request_queue_size = 64

    def __init__(self, port=0, base=VAR / "sessions"):
        super().__init__(("127.0.0.1", port), Handler)
        self.address = f"127.0.0.1:{self.server_port}"
        self.url = f"http://{self.address}"
        self.token = secrets.token_urlsafe(32)
        self.studio = Studio(base)

    def server_close(self):
        with self.studio.lock:
            self.studio.end()
            self.studio.finish_photos()
            self.studio.finder.close()
        super().server_close()


class Handler(BaseHTTPRequestHandler):
    server_version = "NotesArchiveBuddy"
    sys_version = ""
    timeout = 20

    def log_message(self, *_):
        pass

    def reply(self, code, body, mime="application/json; charset=utf-8"):
        if not isinstance(body, bytes):
            body = json.dumps(body, ensure_ascii=False).encode()
        self.send_response(code)
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("Cross-Origin-Resource-Policy", "same-origin")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("X-Frame-Options", "DENY")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header("Permissions-Policy", "camera=(self), microphone=(), geolocation=()")
        self.send_header(
            "Content-Security-Policy",
            "default-src 'none'; base-uri 'none'; frame-ancestors 'none'; "
            "form-action 'none'; script-src 'self'; style-src 'self'; img-src 'self' data: blob:; "
            "connect-src 'self'; media-src 'self' blob:; worker-src 'self'; object-src 'none'",
        )
        self.end_headers()
        try:
            self.wfile.write(body)
        except (ConnectionError, TimeoutError):
            pass

    def do_GET(self):
        if self.headers.get("Host") != self.server.address:
            return self.reply(403, {})
        if self.path == "/":
            page = (STATIC / "index.html").read_text().replace("{{TOKEN}}", self.server.token)
            return self.reply(200, page.encode(), "text/html; charset=utf-8")
        if self.path in (
            "/library.js",
            "/shelf.css",
            "/style.css",
            "/studio.js",
            "/model.js",
            "/photos.js",
            "/encoder.js",
            "/mark.svg",
        ):
            mime = {
                "/library.js": "text/javascript",
                "/shelf.css": "text/css",
                "/style.css": "text/css",
                "/studio.js": "text/javascript",
                "/encoder.js": "text/javascript",
                "/model.js": "text/javascript",
                "/photos.js": "text/javascript",
                "/mark.svg": "image/svg+xml",
            }
            return self.reply(
                200, (STATIC / self.path[1:]).read_bytes(), mime[self.path] + "; charset=utf-8"
            )
        self.reply(404, {})

    def do_POST(self):
        client = self.headers.get("X-Client", "")
        if (
            self.headers.get("Host") != self.server.address
            or self.headers.get("Origin") != self.server.url
            or not hmac.compare_digest(
                self.headers.get("X-Margin", "").encode(), self.server.token.encode()
            )
            or not ID.fullmatch(client)
            or self.headers.get("Transfer-Encoding")
        ):
            return self.reply(403, {"error": "Неверная сессия. Обнови страницу"})
        try:
            maximum = {
                "/api/trash": 2 * MIB,
                "/api/settings": 64 * 1024,
                "/api/clip": MAX_CLIP,
                "/api/frame": 12 * MIB,
                "/api/photo": 32 * MIB,
            }.get(self.path, 4096)
            n = int(self.headers.get("Content-Length", "-1"))
            if not 0 <= n <= maximum:
                return self.reply(413, {"error": "Файл слишком большой"})
            data = self.rfile.read(n)
            if len(data) != n:
                raise ValueError("Передан неполный файл")
            result = self.server.studio.handle(self.path, client, self.headers, data)
            if isinstance(result, bytes):
                return self.reply(
                    200, result, "image/png" if result.startswith(b"\x89PNG") else "image/jpeg"
                )
            self.reply(200, result)
        except RemoteError as e:
            self.reply(502, {"error": str(e)})
        except Conflict as e:
            self.reply(409, {"error": str(e)})
        except (
            UnidentifiedImageError,
            cv.error,
            json.JSONDecodeError,
            TypeError,
            AttributeError,
            OverflowError,
        ):
            self.reply(400, {"error": "Не удалось прочитать кадр или параметры"})
        except ValueError as e:
            self.reply(400, {"error": str(e)[:150]})
        except OSError:
            self.reply(500, {"error": "Проверь свободное место и доступ к папке var"})


def serve(port=0, open_window=True, base=VAR / "sessions"):
    with CaptureServer(port, base) as server:
        print(
            f"Notes Archive Buddy · {server.url}\nДанные · {base}\nОстановка · Ctrl+C", flush=True
        )
        address = VAR / "running.url"
        try:
            if open_window:
                atomic_write(address, (server.url + "\n").encode())
                webbrowser.open(server.url)
            server.serve_forever()
        except KeyboardInterrupt:
            pass
        finally:
            if open_window and address.is_file() and address.read_text().strip() == server.url:
                address.unlink(missing_ok=True)
