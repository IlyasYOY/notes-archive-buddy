"""Local notebook settings and a read-only index of saved capture manifests."""

import hashlib
import hmac
import re
import secrets

import cv2 as cv
import numpy as np

from . import keychain
from .files import atomic_write, dump, load
from .orientation import upright
from .remote import DEFAULT_MODEL, MODELS, PROMPT, validate_options
from .vision import archive_scan, encode, fit, page_layout, split

SESSION = re.compile(r"[0-9]{8}-[0-9]{6}-[a-f0-9]{8}")
FRAME = re.compile(r"[0-9]{3,9}")
SIDES = ("single", "left", "right")
INBOX = {"name": "Без тетради", "prompt": "", "color": "stone"}


def checked(path):
    if path.resolve() != path:
        raise ValueError("Ссылка вместо данных серии")
    return path


def has_image(path):
    return not path.is_symlink() and path.is_file() and path.stat().st_size > 0


def text(value, maximum, required=False):
    if not isinstance(value, str) or len(value) > maximum or (required and not value.strip()):
        raise ValueError("Проверь название и длину инструкции.")
    return value.strip()


def current(folder, item):
    info = checked(folder / "layout.json")
    if not info.is_file():
        return folder, item
    layout = load(info)
    if not re.fullmatch("layout-[a-f0-9]{16}", layout["version"]):
        raise ValueError("Неизвестная версия скана")
    target = checked(folder / layout["version"])
    sides = (
        {"single": "single.png"}
        if layout["mode"] == "single"
        else {"left": "left.png", "right": "right.png"}
    )
    return target, {
        **item,
        "pages": sides,
        "mode": layout["mode"],
        "layoutVersion": 1,
        "version": layout["version"],
        "review": layout["review"],
    }


def reading_status(records):
    complete = [r for r in records if not r["incomplete"]]
    if any(r["text"].strip() for r in complete):
        return "done"
    if complete:
        return "empty"
    return "partial" if records else "ready"


def readings(folder, side):
    if side not in SIDES:
        raise ValueError("Выбери страницу")
    directory = checked(folder / "ocr")
    if not directory.is_dir():
        return []
    records = []
    for path in directory.glob(side + "-*.json"):
        if not re.fullmatch(r"(single|left|right)(-light|-scan)?-gpt-[\w.-]+\.json", path.name):
            continue
        try:
            record = load(checked(path))
            if record.get("model") not in MODELS or not isinstance(record.get("text"), str):
                continue
            if not isinstance(record.get("incomplete"), bool) or not isinstance(
                record.get("usd"), (float, int)
            ):
                continue
            record.setdefault("view", path.name.split("-gpt-")[0])
            records.append((path.stat().st_mtime_ns, record))
        except (OSError, ValueError, AttributeError, TypeError):
            continue
    return [v for _, v in sorted(records, key=lambda r: r[0], reverse=True)]


class Library:
    def __init__(self, base):
        self.base = base.resolve()
        self.path = self.base / ".notebooks.json"
        self.secret = secrets.token_bytes(32)

    def settings(self):
        data = (
            load(self.path)
            if checked(self.path).is_file()
            else {"default": PROMPT, "books": {"inbox": INBOX.copy()}, "moves": {}, "revision": 0}
        )
        # The owner opted into Luna for existing archives too. Apply the new defaults
        # in memory until the next settings write, then respect subsequent choices.
        if "effort" not in data:
            data.update(model=DEFAULT_MODEL, effort="medium", fast=False)
        return data

    def book(self, key):
        if not isinstance(key, str) or key not in self.settings()["books"]:
            raise ValueError("Выбери тетрадь")
        return key

    def update(self, obj):
        data = self.settings()
        if data["revision"] != obj.get("revision"):
            raise ValueError("Настройки изменились в другом окне. Обнови страницу.")
        recipient = None
        if obj.get("action") == "default":
            data["default"] = text(obj.get("prompt"), 4000, True)
            model = obj.get("model", data["model"])
            effort = obj.get("effort", data["effort"])
            fast = obj.get("fast", data["fast"])
            validate_options(model, effort, fast)
            data.update(model=model, effort=effort, fast=fast)
            # Only the explicitly whitelisted settings above can reach the archive.
            if "apiKey" in obj:
                keychain.save(obj["apiKey"])
        elif obj.get("action") == "book":
            recipient = self.book(obj["book"]) if obj.get("book") else secrets.token_hex(10)
            name = text(obj.get("name"), 60, True)
            color = obj.get("color")
            if recipient == "inbox" or color not in ("moss", "blue", "clay", "plum", "honey"):
                raise ValueError("Выбери цвет тетради")
            if any(
                b["name"].casefold() == name.casefold() and k != recipient
                for k, b in data["books"].items()
            ):
                raise ValueError("Тетрадь с таким названием уже есть.")
            data["books"][recipient] = {
                "name": name,
                "prompt": text(obj.get("prompt"), 4000),
                "color": color,
            }
        elif obj.get("action") == "move":
            self.frame(obj)
            data["moves"][obj["session"] + "/" + obj["id"]] = self.book(obj.get("book"))
        else:
            raise ValueError("Неизвестная настройка")
        data["revision"] += 1
        dump(self.path, data)
        return {"book": recipient}

    def trash(self, client, obj):
        """Toggle individual page records in one atomic write, preserving shared originals."""
        if obj.get("access") != self.token(client):
            raise ValueError("Открой список страниц заново.")
        data = self.settings()
        if data["revision"] != obj.get("revision"):
            raise ValueError("Архив изменился. Обнови список страниц.")
        refs, remove = obj.get("pages"), obj.get("remove")
        if not isinstance(refs, list) or not refs or type(remove) is not bool:
            raise ValueError("Выбери страницы.")
        trash = data.setdefault("trash", {})
        sessions = {}
        for ref in refs:
            sid, frame, side = ref.get("session"), ref.get("id"), ref.get("side")
            if sid not in sessions:
                sessions[sid] = {
                    i["id"]: i for i in self.manifest(sid)["items"] if "superseded" not in i
                }
            item = sessions[sid].get(frame)
            if not item or not FRAME.fullmatch(frame) or item["mode"] == "cover":
                raise ValueError("Кадр недоступен.")
            _, item = current(checked(self.base / sid / frame), item)
            if (
                side not in SIDES
                or side not in item["pages"]
                or item.get("version") != ref.get("version")
            ):
                raise ValueError("Страницы изменились. Обнови список.")
            key = f"{sid}/{frame}/{side}"
            if remove:
                trash[key] = True
            else:
                trash.pop(key, None)
        data["revision"] += 1
        dump(self.path, data)
        return {}

    def token(self, client):
        return hmac.new(self.secret, client.encode(), hashlib.sha256).hexdigest()

    def manifest(self, sid):
        if not isinstance(sid, str) or not SESSION.fullmatch(sid):
            raise ValueError("Неизвестная серия")
        path = checked(self.base / sid / "session.json")
        if not path.is_file():
            raise ValueError("Нет серии")
        session = load(path)
        if session.get("id") != sid or session.get("schema") != 1:
            raise ValueError("Неизвестная версия серии")
        return session

    def frame(self, obj):
        session = self.manifest(obj.get("session"))
        for item in session["items"]:
            if (
                item["id"] == obj.get("id")
                and FRAME.fullmatch(item["id"])
                and "superseded" not in item
            ):
                folder, item = current(checked(self.base / session["id"] / item["id"]), item)
                if item.get("version") != obj.get("version"):
                    raise ValueError("Скан изменился. Обнови список страниц.")
                return session, item, folder
        raise ValueError("Кадр недоступен")

    def layout(self, client, obj):
        if obj.get("access") != self.token(client):
            raise ValueError("Открой список страниц заново.")
        session, item, folder = self.frame(obj)
        if not item["pages"] or item["mode"] == "cover":
            raise ValueError("Нет страниц для выравнивания")
        if obj.get("legacy") and (
            item.get("layoutVersion") or any(readings(folder, s) for s in item["pages"])
        ):
            return {}
        trash = self.settings().get("trash", {})
        if any(f"{session['id']}/{item['id']}/{side}" in trash for side in item["pages"]):
            raise ValueError("Перед правкой кадра восстанови его страницы из корзины.")
        source = checked(self.base / session["id"] / item["id"])
        images = []
        for side in SIDES:
            if side in item["pages"]:
                image = cv.imread(str(checked(folder / (side + ".png"))))
                if image is None:
                    raise ValueError("Не удалось прочитать страницу")
                images.append(image)
        full = np.hstack(images)
        angle = obj.get("turns", "auto")
        if angle == "auto":
            full, turns = upright(full)
        elif type(angle) is int and angle in (0, 1, 2, 3):
            turns = angle
            full = np.ascontiguousarray(np.rot90(full, turns))
        else:
            raise ValueError("Проверь поворот")
        mode = obj.get("mode", "auto")
        if mode == "auto":
            mode = page_layout(full.shape[1], full.shape[0])
        if (
            obj.get("legacy")
            and not turns
            and mode == item["mode"]
            and (folder / (next(iter(item["pages"])) + "-scan.png")).is_file()
        ):
            dump(source / "layout-checked.json", {"version": 1})
            return {}
        if mode not in ("single", "spread"):
            raise ValueError("Проверь формат")
        version = "layout-" + secrets.token_hex(8)
        target = checked(source / version)
        corrected = archive_scan(full)
        offset = 0
        for side, image in split(full, mode).items():
            scan = corrected[:, offset : offset + image.shape[1]]
            offset += image.shape[1]
            atomic_write(target / (side + ".png"), encode(image))
            atomic_write(target / (side + "-scan.png"), encode(scan))
            atomic_write(target / (side + "-thumb.jpg"), encode(fit(scan, 360), ".jpg", 85))
        dump(
            source / "layout.json",
            dict(
                version=version,
                mode=mode,
                turns=turns,
                review=turns is None or bool(item.get("reason")),
            ),
        )
        return {"version": version, "mode": mode}

    @staticmethod
    def assigned(data, session, item):
        return data["moves"].get(session["id"] + "/" + item["id"], session.get("book", "inbox"))

    def context(self, obj):
        session, item, _ = self.frame(obj)
        data = self.settings()
        side = obj["view"].split("-")[0]
        if f"{session['id']}/{item['id']}/{side}" in data.get("trash", {}):
            raise ValueError("Страница в корзине. Сначала восстанови её.")
        key = self.assigned(data, session, item)
        book = data["books"][key]
        prompt = data["default"]
        if book["prompt"]:
            prompt += "\n\nОсобенности этой тетради\n" + book["prompt"]
        return key, prompt, {k: data[k] for k in ("model", "effort", "fast")}, data["revision"]

    def image(self, client, obj, page_only):
        if obj.get("access") != self.token(client):
            raise ValueError("Открой список страниц заново.")
        session, item, folder = self.frame(obj)
        names = {}
        if not page_only:
            names = {
                "original": "original.jpg"
                if item["original"] == "original.jpg"
                else "original.png",
                "preview": "preview.jpg",
                "corrected": "corrected.png",
            }
        if item["mode"] != "cover":
            for side in item["pages"]:
                if side in SIDES:
                    for suffix in ("", "-scan", "-light"):
                        names[side + suffix] = side + suffix + ".png"
                    if not page_only:
                        names[side + "-thumb"] = side + "-thumb.jpg"
        if obj.get("view") in ("original", "preview"):
            folder = checked(self.base / session["id"] / item["id"])
        name = names.get(obj.get("view"))
        if not name or not checked(folder / name).is_file():
            raise ValueError("Нет подготовленной страницы")
        return folder / name

    def list(self, client):
        data = self.settings()
        frames = []
        skipped = 0
        for path in sorted(self.base.glob("*"), key=lambda p: p.name):
            if not SESSION.fullmatch(path.name):
                continue
            try:
                session = self.manifest(path.name)
                group = []
                for item in session["items"]:
                    if "superseded" in item or not FRAME.fullmatch(item["id"]):
                        continue
                    folder, item = current(checked(path / item["id"]), item)
                    key = self.assigned(data, session, item)
                    if key not in data["books"]:
                        raise ValueError
                    sides = {}
                    for side in SIDES:
                        if side not in item["pages"] or item["mode"] == "cover":
                            continue
                        has_scan = has_image(folder / f"{side}-scan.png")
                        if not has_scan and not has_image(folder / f"{side}.png"):
                            continue
                        records = readings(folder, side)
                        sides[side] = dict(
                            scan=has_scan,
                            thumb=has_image(folder / f"{side}-thumb.jpg"),
                            status=reading_status(records),
                            trashed=f"{path.name}/{item['id']}/{side}" in data.get("trash", {}),
                        )
                    if not sides and item["mode"] != "cover":
                        continue
                    group.append(
                        dict(
                            session=path.name,
                            id=item["id"],
                            book=key,
                            mode=item["mode"],
                            version=item.get("version"),
                            legacy=bool(sides)
                            and not (folder / "layout-checked.json").exists()
                            and not item.get("layoutVersion")
                            and all(
                                side["status"] == "ready" and not side["trashed"]
                                for side in sides.values()
                            ),
                            corrected=bool(item.get("corrected")),
                            review=item["review"],
                            pages=sides,
                        )
                    )
                frames.extend(group)
            except (ValueError, TypeError, AttributeError, KeyError, OSError):
                skipped += 1
        return dict(
            models={
                key: {"label": value.label, "efforts": value.efforts}
                for key, value in MODELS.items()
            },
            model=data["model"],
            effort=data["effort"],
            fast=data["fast"],
            default=data["default"],
            factory=PROMPT,
            books=data["books"],
            frames=frames,
            revision=data["revision"],
            access=self.token(client),
            skipped=skipped,
        )
