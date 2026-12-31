"""Private stdio bridge for the native Mac app. No HTTP listener or file paths in requests."""

from __future__ import annotations

import base64
import fcntl
import json
import os
import secrets
import struct
import sys
import tempfile
import threading
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import cv2 as cv
from PIL import UnidentifiedImageError

from margin import keychain
from margin.files import ROOT, VAR, private_dir
from margin.library import checked, readings
from margin.mac_single import SingleGate, detector
from margin.orientation import classifier, upright
from margin.remote import RemoteError
from margin.studio import MIB, Conflict, Studio, thumbnails
from margin.sync_net import Wifi
from margin.sync_store import SyncStore
from margin.vision import archive_scan, decode_camera, encode, fit, rectify

# One request at a time, with a binary tail for pictures. Recognition is the one
# operation that can wait for the network. The UI can keep reading while it runs.
LENGTH = struct.Struct(">I")
PICTURES = {"frame": 12 * MIB, "photo": 32 * MIB}
READS = {"library", "image", "history", "previous", "key-status"}
EDITS = {"pages", "settings", "layout", "preview-layout", "prepare", "photo/cancel"}
CAPTURE = {"frame", "commit-frame", "discard-frame", "end", "start", "photo"}


class MacEngine:
    def __init__(self, base, *, probe=False):
        self.probe = probe
        self.studio = Studio(base)
        self.studio.library.track_changes = True
        self.sync_store = SyncStore(self.studio.library)
        self.lane = threading.RLock()
        self.wifi = Wifi(self)
        self.client = secrets.token_hex(16)
        self.worker = ThreadPoolExecutor(max_workers=1)
        self.pending = None
        self.gate = None
        self.camera_generation = None
        self.single_photo_token = None

    def _camera(self, command, args, data):
        session = self.studio.current
        if not self.gate or not session or session.closed:
            raise Conflict("Сначала включи камеру.")
        if command == "discard-frame":
            self.gate.pending = None
            self.gate.reset()
            return {**self.gate.report("edges"), **session.summary()}
        if command == "frame":
            ms = args.get("timeMs")
            if type(ms) is not int or not 0 <= ms < 2**53 or not 0 < len(data) <= PICTURES["frame"]:
                raise ValueError("Проверь размер и время кадра.")
            manual = args.get("manual", False)
            automatic = args.get("automatic", True)
            if (
                args.get("format", "single") != "single"
                or type(manual) is not bool
                or type(automatic) is not bool
            ):
                raise ValueError("Проверь режим камеры.")
            generation = args.get("generation", 0)
            continuous = args.get("continuous", True)
            if (
                type(generation) is not int
                or not 0 <= generation < 2**53
                or type(continuous) is not bool
            ):
                raise ValueError("Проверь время кадра.")
            if self.camera_generation != generation or not continuous:
                self.camera_generation = generation
                self.gate.pending = None
                self.gate.reset()
            session.frames += 1
            image = decode_camera(data)
            result = self.gate.inspect(image, ms, data, automatic, manual)
            if manual and self.gate.pending:
                verified = self.gate.verify(self.gate.pending)
                if verified is None:
                    self.gate.pending = None
                    result = self.gate.report("manual-review")
                else:
                    frame, q = verified
                    # Save the exact independently verified geometry the
                    # user reviewed. The JPEG is immutable.
                    self.gate.pending.verified_quad = q.copy()
                    result["reviewImage"] = base64.b64encode(
                        encode(fit(archive_scan(upright(rectify(frame, q))[0]), 720), ".jpg", 92)
                    ).decode()
            aspect = image.shape[1] / image.shape[0]
            return {**result, "aspect": aspect, **session.summary()}
        shot, self.gate.pending = self.gate.pending, None
        if shot is None:
            raise Conflict("Нет подтверждённого кадра.")
        verified = (
            (decode_camera(shot.raw), shot.verified_quad)
            if shot.verified_quad is not None
            else self.gate.verify(shot)
        )
        if verified is None:
            return {**self.gate.report("edges"), **session.summary()}
        item = session.save_camera_frame(*verified, shot.raw, shot.timestamp / 1000, shot.sharpness)
        if not item:
            return {**self.gate.report("duplicate"), **session.summary()}
        self.gate.saved.append(shot.ink)
        result = {**self.gate.report("saved"), **session.summary(), "item": item}
        thumbnails(result, session.path / item["id"])
        return result

    def close(self):
        with self.lane:
            self.wifi.stop()
        self.worker.shutdown(wait=True)
        self.gate = None
        self.camera_generation = None
        self.single_photo_token = None
        self.studio.end()
        self.studio.finish_photos()
        self.studio.finder.close()

    def _call(self, command, args, data=None, headers=None):
        return self.studio.handle(
            "/api/" + command,
            self.client,
            headers or {},
            json.dumps(args).encode() if data is None else data,
        )

    def _recognize(self, args):
        if self.pending is not None or self.studio.owner:
            raise Conflict("Дождись завершения текущей операции.")
        if not args.get("sha256") or type(args.get("revision")) is not int:
            raise ValueError("Открой лист заново.")
        offer = self._call("model/preview", args)
        if "result" in offer:
            return {"running": False, "record": offer["result"]}
        # Only this explicit action may consume the one-use ticket. Both calls
        # recheck the exact PNG, options, notebook and current layout version.
        self.pending = self.worker.submit(
            self._call, "model/confirm", {**args, "ticket": offer["ticket"]}
        )
        return {"running": True}

    def request(self, command, args, data=b""):
        with self.lane:
            if command == "wifi":
                if self.probe:
                    raise ValueError("Синхронизация в тестовом архиве отключена.")
                return self.wifi.command(args)
            result = self._request(command, args, data)
            if command in (
                "pages",
                "layout",
                "prepare",
                "commit-frame",
                "trash-sync",
                "settings",
                "end",
            ) or (command in ("progress", "recognize") and not result["running"]):
                self.wifi.changed()
            return result

    def _request(self, command, args, data):
        if self.sync_store.pending.exists():
            self.sync_store.recover()
        if command == "trash-sync":
            if (
                self.pending is not None
                or self.studio.owner
                or args.get("access") != self.studio.library.token(self.client)
            ):
                raise Conflict("Обнови список листов.")
            if self.single_photo_token is not None:
                raise Conflict("Закрой снимок перед изменением архива.")
            self.studio.finish_photos()
            self.studio.recent = None
            return self.sync_store.trash(args)
        if self.probe and (command in {"recognize", "key-status"} or "apiKey" in args):
            raise ValueError("В тестовом архиве ключ и платное распознавание отключены.")
        if command == "recognize":
            return self._recognize(args)
        if command == "progress":
            if self.pending is None:
                raise Conflict("Нет активного распознавания.")
            if not self.pending.done():
                return {"running": True}
            job, self.pending = self.pending, None
            return {"running": False, "record": job.result()}
        if command not in READS | EDITS | CAPTURE:
            raise ValueError("Неизвестная команда.")
        if self.pending is not None and command not in READS:
            raise Conflict("Дождись завершения распознавания.")
        if command == "start":
            if args.get("format", "single") != "single":
                raise ValueError("Проверь режим камеры.")
            if self.single_photo_token is not None:
                raise Conflict("Закрой снимок перед съёмкой.")
            self._call("reserve", {})
            try:
                result = self._call(command, args)
                self.camera_generation = None
                self.gate = SingleGate()
                detector()
                return result
            except Exception:
                self.gate = None
                self.camera_generation = None
                self.studio.end()
                raise
        if command == "end":
            self.gate = None
            self.camera_generation = None
        if command in {"frame", "commit-frame", "discard-frame"}:
            return self._camera(command, args, data)
        if command == "history":
            # Covers and trash are read-only, including their previous transcripts.
            # Library.context, used for paid requests, deliberately rejects both.
            source = self.studio.library.image(self.client, args, page_only=True)
            return {"records": readings(source.parent, args["view"].split("-")[0])}
        if command == "image" and args.get("view") == "original":
            # Imported files can have EXIF orientation or a manual rotation. Show the untouched
            # file if present. Camera captures and older archives have only the full frame.
            frame = self.studio.library.image(self.client, args, page_only=False)
            for suffix in ("jpg", "png", "heic"):
                source = checked(frame.with_name("source." + suffix))
                if source.is_file():
                    return source.read_bytes()
            return frame.read_bytes()
        if command in PICTURES:
            if not 0 < len(data) <= PICTURES[command]:
                raise ValueError("Проверь размер снимка.")
            single_only = args.get("singleOnly", False)
            if type(single_only) is not bool:
                raise ValueError("Проверь режим снимка.")
            # Keep an unresolved camera draft constrained across manual
            # rotation, even if a caller omits the mode flag on re-prepare.
            single_only = single_only or self.single_photo_token is not None
            result = self._call(
                command,
                {},
                data,
                {
                    "X-Rotation": str(args.get("rotation", 0)),
                    "X-Auto-Orient": "1" if args.get("orient") else "0",
                },
            )
            if single_only:
                self.single_photo_token = result["photo"]
                result["singleOnly"] = True
                result["mode"] = "single"
                # The legacy file detector may identify a whole spread.
                # Do not advertise its rectangle as a verified camera leaf.
                result["corners"] = None
            return result
        is_camera_photo = (
            self.single_photo_token is not None and args.get("photo") == self.single_photo_token
        )
        if command == "prepare" and is_camera_photo and args.get("mode") != "single":
            raise ValueError("Разметь один лист или оставь исходное фото целиком.")
        result = self._call(command, args)
        if command in {"prepare", "photo/cancel"} and is_camera_photo:
            self.single_photo_token = None
        if command == "library":
            # Session names are only precise to one second and end in a random
            # suffix. Use the immutable frame file to order rapid imports.
            for frame in result["frames"]:
                path = self.studio.base / frame["session"] / frame["id"] / "frame.json"
                try:
                    frame["captured"] = path.stat(follow_symlinks=False).st_mtime_ns
                except OSError:
                    frame["captured"] = 0
            result["frames"].sort(key=lambda f: f["captured"])
        return result


def respond(destination, *, result=None, error=None):
    binary = result if isinstance(result, bytes) else b""
    payload = {"size": len(binary)}
    if error is not None:
        payload["error"] = error
    elif not binary:
        payload["result"] = result
    raw = json.dumps(payload, ensure_ascii=False, allow_nan=False).encode()
    destination.write(LENGTH.pack(len(raw)))
    destination.write(raw)
    destination.write(binary)
    destination.flush()


def serve(engine, source, destination):
    """A bad length desynchronizes the stream. Fail closed instead of guessing at boundaries."""
    while prefix := source.read(LENGTH.size):
        if len(prefix) != LENGTH.size:
            break
        (length,) = LENGTH.unpack(prefix)
        if not 0 < length <= 2 * MIB:
            break
        try:
            request = json.loads(source.read(length))
            command = request["command"]
            args = request.get("args", {})
            size = request.get("size", 0)
            if (
                not isinstance(command, str)
                or not isinstance(args, dict)
                or type(size) is not int
                or not 0 <= size <= PICTURES.get(command, 0)
            ):
                break
            binary = source.read(size)
            if len(binary) != size:
                break
        except (KeyError, ValueError, TypeError):
            break
        try:
            result = engine.request(command, args, binary)
            respond(destination, result=result)
        except (RemoteError, Conflict, keychain.KeychainError) as exc:
            respond(destination, error=str(exc))
        except (UnidentifiedImageError, json.JSONDecodeError, cv.error):
            respond(destination, error="Не удалось прочитать изображение или данные листа.")
        except ValueError as exc:
            respond(destination, error=str(exc)[:180])
        except OSError:
            respond(
                destination, error="Не удалось открыть или сохранить файл. Проверь место на диске."
            )
        except Exception:
            # Never leak image bytes, provider errors, prompt text or keys into logs.
            respond(destination, error="Операция не завершена. Проверь архив и открой лист заново.")


def run(base, source, destination, *, probe=False):
    private_dir(base)
    # Also prevent two independent copies of the local build from writing simultaneously.
    with (base / ".native.lock").open("a") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            respond(destination, error="Архив открыт в другом экземпляре приложения.")
            return
        engine = MacEngine(base, probe=probe)
        try:
            serve(engine, source, destination)
        finally:
            engine.close()


def main():
    import certifi

    os.umask(0o077)
    os.environ["SSL_CERT_FILE"] = certifi.where()
    if sys.argv[1:] == ["--probe"]:
        if (
            classifier() is None
            or detector() is None
            or not all(
                os.access(ROOT / ".build" / name, os.X_OK) for name in ("vision", "keychain")
            )
        ):
            raise RuntimeError("Missing resources")
        with tempfile.TemporaryDirectory() as directory:
            run(Path(directory), sys.stdin.buffer, sys.stdout.buffer, probe=True)
    elif not sys.argv[1:] and getattr(sys, "frozen", False):
        run(VAR / "sessions", sys.stdin.buffer, sys.stdout.buffer)
    else:
        raise SystemExit(2)


if __name__ == "__main__":
    main()
