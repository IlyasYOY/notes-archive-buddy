"""Local notebook settings, leaf assignments and versioned scan corrections."""

import base64
import hashlib
import hmac
import re
import secrets
import shutil
import time

import cv2 as cv
import numpy as np

from . import keychain
from .files import atomic_write, dump, load
from .orientation import upright
from .remote import DEFAULT_MODEL, LEGACY_PROMPT, MODELS, validate_options
from .vision import archive_scan, deskew, encode, fit, page_layout, split

SESSION = re.compile(r"[0-9]{8}-[0-9]{6}-[a-f0-9]{8}")
FRAME = re.compile(r"[0-9]{3,9}")
SIDES = ("single", "left", "right")
INBOX = {"name": "Стопка", "prompt": "", "color": "stone"}


def checked(path):
    if path.resolve() != path:
        raise ValueError("Ссылка вместо данных серии")
    return path


def has_image(path):
    return not path.is_symlink() and path.is_file() and path.stat().st_size > 0


def general_instructions(data):
    # Old clients saved the factory text alongside unrelated model settings.
    # Leave the stored value and previously recognized pages untouched on read.
    return "" if data["default"] == LEGACY_PROMPT else data["default"]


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
    sides = layout.get("pages") or (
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
        "generation": layout.get("generation"),
        "history": layout.get("history", []),
        "baseVersion": layout.get("baseVersion", layout["version"]),
        "syncTurns": layout.get("syncTurns", {}),
        "turnedAt": layout.get("turnedAt", {}),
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
            if (
                record.get("model") not in MODELS and not record.get("fromArchive")
            ) or not isinstance(record.get("text"), str):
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


def leaf_id(sid, item, side):
    """Keep old keys until a re-split creates new leaves with distinct identities."""
    generation = item.get("generation")
    suffix = f"/{generation}" if generation else ""
    return f"{sid}/{item['id']}{suffix}/{side}"


def number_for(data, key, records):
    if key in data.get("numbers", {}):
        return data["numbers"][key]
    return next((r.get("pageNumber") for r in records if not r["incomplete"]), None)


def folder_for(root, version):
    if version is None:
        return root
    if not re.fullmatch("layout-[a-f0-9]{16}", version):
        raise ValueError("Неизвестная версия")
    return checked(root / version)


def preview_jpeg(image):
    return base64.b64encode(encode(fit(image, 1200), ".jpg", 92)).decode("ascii")


class Library:
    def __init__(self, base):
        self.base = base.resolve()
        self.path = self.base / ".notebooks.json"
        self.secret = secrets.token_bytes(32)

    def settings(self):
        data = (
            load(self.path)
            if checked(self.path).is_file()
            else {"default": "", "books": {"inbox": INBOX.copy()}, "moves": {}, "revision": 0}
        )
        # The owner opted into Luna for existing archives too. Apply the new defaults
        # in memory until the next settings write, then respect subsequent choices.
        if "effort" not in data:
            data.update(model=DEFAULT_MODEL, effort="medium", fast=False)
        data["books"]["inbox"].update(name=INBOX["name"])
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
            data["default"] = text(obj.get("prompt"), 4000)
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
            if recipient == "inbox" or color not in (
                "moss",
                "blue",
                "clay",
                "plum",
                "honey",
                "sand",
            ):
                raise ValueError("Выбери цвет тетради")
            if any(
                b["name"].casefold() == name.casefold()
                and k != recipient
                and k not in data.get("bins", {})
                for k, b in data["books"].items()
            ):
                raise ValueError("Тетрадь с таким названием уже есть.")
            previous = data["books"].get(recipient, {})
            data["books"][recipient] = {
                "name": name,
                "prompt": text(obj.get("prompt"), 4000),
                "color": color,
            }
            for field, value in data["books"][recipient].items():
                if previous.get(field) != value:
                    self.stamp(data, recipient, field)
        else:
            raise ValueError("Неизвестная настройка")
        data["revision"] += 1
        dump(self.path, data)
        return {"book": recipient}

    def stamp(self, data, key, field):
        if getattr(self, "track_changes", False):
            data.setdefault("editTimes", {}).setdefault(key, {})[field] = (
                time.time_ns() // 1_000_000
            )

    def edit_pages(self, client, obj, action):
        """Validate the entire selection before committing one settings revision."""
        if obj.get("access") != self.token(client):
            raise ValueError("Открой список страниц заново.")
        data = self.settings()
        if data["revision"] != obj.get("revision"):
            raise ValueError("Архив изменился. Обнови список страниц.")
        refs = obj.get("pages")
        if (
            not isinstance(refs, list)
            or not refs
            or (action not in ("move", "trash") and len(refs) != 1)
        ):
            raise ValueError("Выбери страницы.")
        if action == "move":
            target = self.book(obj.get("book"))
            if target in data.get("bins", {}):
                raise ValueError("Тетрадь в корзине.")
        if action == "trash" and type(obj.get("remove")) is not bool:
            raise ValueError("Уточни действие с корзиной.")
        trash = data.setdefault("trash", {})
        covers = data.setdefault("covers", {})
        sessions = {}
        for ref in refs:
            sid, frame, side = ref.get("session"), ref.get("id"), ref.get("side")
            if sid not in sessions:
                session = self.manifest(sid)
                sessions[sid] = (
                    session,
                    {i["id"]: i for i in session["items"] if "superseded" not in i},
                )
            session, items = sessions[sid]
            item = items.get(frame)
            if not item or not FRAME.fullmatch(frame) or item["mode"] == "cover":
                raise ValueError("Кадр недоступен.")
            folder, item = current(checked(self.base / sid / frame), item)
            if (
                side not in SIDES
                or side not in item["pages"]
                or item.get("version") != ref.get("version")
            ):
                raise ValueError("Страницы изменились. Обнови список.")
            key = leaf_id(sid, item, side)
            book = self.assigned(data, session, item, side)
            if key in data.get("bins", {}).get(book, []):
                raise ValueError("Сначала восстанови тетрадь.")
            if key in trash and action != "trash":
                raise ValueError("Сначала восстанови лист из корзины.")
            if key in covers.values() and action != "uncover":
                raise ValueError("Сначала верни обложку в тетрадь.")
            if action == "trash":
                self.stamp(data, key, "trash")
                if obj["remove"]:
                    trash[key] = True
                else:
                    trash.pop(key, None)
                    if book in data.get("bins", {}):
                        data["moves"][key] = "inbox"
                        self.stamp(data, key, "book")
            elif action == "move":
                data["moves"][key] = target
                self.stamp(data, key, "book")
            elif action == "number":
                value = obj.get("number")
                if value is not None and (
                    not isinstance(value, str) or not re.fullmatch(r"[0-9]{1,6}", value)
                ):
                    raise ValueError("Укажи номер от одной до шести цифр.")
                data.setdefault("numbers", {})[key] = value
                self.stamp(data, key, "manual")
            elif action == "cover":
                if book == "inbox" or not any(
                    has_image(folder / f"{side}{suffix}.png") for suffix in ("-scan", "")
                ):
                    raise ValueError("Выбери лист в тетради.")
                covers[book] = key
                self.stamp(data, book, "cover")
            elif action == "uncover" and covers.get(book) == key:
                del covers[book]
                self.stamp(data, book, "cover")
            else:
                raise ValueError("Неизвестное действие с листом.")
        data["revision"] += 1
        dump(self.path, data)
        return {"revision": data["revision"]}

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

    def can_split(self, data, session, item):
        return bool(item["pages"]) and all(
            self.assigned(data, session, item, s) == "inbox"
            and leaf_id(session["id"], item, s) not in data.get("trash", {})
            for s in item["pages"]
        )

    def previous(self, client, obj):
        if obj.get("access") != self.token(client):
            raise ValueError("Открой список заново.")
        session, item, _ = self.frame(obj)
        index = obj.get("index")
        history = item.get("history", [])
        if type(index) is not int or not 0 <= index < len(history):
            raise ValueError("Нет такой версии")
        entry = history[index]
        folder = folder_for(self.base / session["id"] / item["id"], entry["version"])
        pages = []
        for side, number in entry["numbers"].items():
            if side not in SIDES:
                raise ValueError("Неизвестная сторона")
            path = folder / f"{side}-scan.png"
            if not has_image(path):
                path = folder / f"{side}.png"
            im = cv.imread(str(checked(path)))
            if im is None:
                raise ValueError("Нет снимка")
            records = readings(folder, side)
            pages.append(
                dict(number=number, image=preview_jpeg(im), texts=[r["text"] for r in records])
            )
        return dict(pages=pages)

    def layout(self, client, obj, *, preview=False):
        if obj.get("access") != self.token(client):
            raise ValueError("Открой список страниц заново.")
        session, item, folder = self.frame(obj)
        data = self.settings()
        sid = session["id"]
        source = checked(self.base / sid / item["id"])
        sides = [s for s in SIDES if s in item["pages"]]
        if not sides or item["mode"] == "cover":
            raise ValueError("Нет страниц для выравнивания")
        legacy = obj.get("legacy") is True
        leaf = obj.get("side")
        if leaf is not None and leaf not in sides:
            raise ValueError("Выбери лист")
        if any(leaf_id(sid, item, s) in data.get("trash", {}) for s in ([leaf] if leaf else sides)):
            raise ValueError("Сначала восстанови страницы из корзины.")
        if not leaf and not self.can_split(data, session, item):
            raise ValueError("Для разделения верни все листы кадра в стопку.")
        if leaf and leaf_id(sid, item, leaf) in data.get("covers", {}).values():
            raise ValueError("Сначала верни обложку в тетрадь.")
        numbers = {s: number_for(data, leaf_id(sid, item, s), readings(folder, s)) for s in sides}
        if legacy:
            if preview:
                raise ValueError("Недоступно в предпросмотре.")
            if item.get("layoutVersion") or any(
                readings(folder, s) or numbers[s] is not None for s in sides
            ):
                return {}
            if leaf or set(obj) - {"access", "session", "id", "version", "legacy"}:
                raise ValueError("Неверные параметры обновления.")
        elif obj.get("revision") != data["revision"]:
            raise ValueError("Архив изменился. Открой лист заново.")

        # Re-split the intact rectified frame, never a mosaic of individually rotated leaves.
        base = folder_for(source, item.get("baseVersion"))
        images = []
        for side in [leaf] if leaf else sides:
            path = (folder if leaf else base) / f"{side}.png"
            if not has_image(path):
                path = path.with_name(f"{side}-scan.png")
            image = cv.imread(str(checked(path)))
            if image is None:
                raise ValueError("Не удалось прочитать страницу")
            images.append(image)
        full = np.hstack(images)
        angle = obj.get("turns", "auto")
        if angle == "auto":
            full, turns = upright(full)
            if leaf:
                full = deskew(full)
        elif type(angle) is int and 0 <= angle <= 3:
            turns = angle
            full = np.ascontiguousarray(np.rot90(full, turns))
        else:
            raise ValueError("Проверь поворот")
        mode = item["mode"] if leaf else obj.get("mode", "auto")
        if mode == "auto":
            mode = page_layout(full.shape[1], full.shape[0])
        if mode not in ("single", "spread"):
            raise ValueError("Проверь формат")
        if (
            legacy
            and not turns
            and mode == item["mode"]
            and all(has_image(folder / f"{s}-scan.png") for s in sides)
        ):
            dump(source / "layout-checked.json", {"version": 1})
            return {}
        parts = {leaf: full} if leaf else split(full, mode)
        if leaf and angle != "auto" and obj.get("rotateScan") is True:
            # Exposure was corrected across the entire spread before splitting.
            # Rotate the delivered pixels directly to avoid changing the lighting.
            path = folder / f"{leaf}-scan.png"
            scan = full
            if has_image(path):
                saved = cv.imread(str(checked(path)))
                if saved is None:
                    raise ValueError("Не удалось прочитать скан")
                scan = np.ascontiguousarray(np.rot90(saved, turns))
            scans = {leaf: scan}
        else:
            scans = {side: archive_scan(image) for side, image in parts.items()}
        digest = hashlib.sha256()
        for side, scan in scans.items():
            digest.update(f"{side}{scan.shape}".encode())
            digest.update(scan.tobytes())
        if preview:
            return dict(
                images=[preview_jpeg(scan) for scan in scans.values()],
                digest=digest.hexdigest(),
                turns=turns,
            )
        if not legacy and obj.get("digest") != digest.hexdigest():
            raise ValueError("Сначала проверь обновлённый предпросмотр.")

        version = "layout-" + secrets.token_hex(8)
        target = checked(source / version)
        history = item.get("history", [])
        if leaf:
            # Copy only prepared siblings and OCR records. Never copy a symlink or raw source.
            for other in sides:
                if other == leaf:
                    continue
                for suffix in (".png", "-light.png", "-scan.png", "-thumb.jpg"):
                    name = other + suffix
                    if has_image(folder / name):
                        atomic_write(target / name, (folder / name).read_bytes())
            for path in checked(folder / "ocr").glob("*"):
                if path.suffix in (".json", ".txt", ".md") and has_image(path):
                    dst = target / "ocr" / path.name
                    atomic_write(dst, path.read_bytes())
                    shutil.copystat(path, dst)
        elif not legacy:
            history = [dict(version=item.get("version"), numbers=numbers), *history]
        for side, image in parts.items():
            scan = scans[side]
            atomic_write(target / f"{side}.png", encode(image))
            atomic_write(target / f"{side}-scan.png", encode(scan))
            atomic_write(target / f"{side}-thumb.jpg", encode(fit(scan, 360), ".jpg", 85))
        sync = {}
        if leaf and getattr(self, "track_changes", False):
            angles = item.get("syncTurns", {}).copy()
            angles[leaf] = (angles.get(leaf, 0) + turns) % 4
            sync = dict(
                pages=item["pages"],
                syncTurns=angles,
                turnedAt={**item.get("turnedAt", {}), leaf: time.time_ns() // 1_000_000},
            )
        # Switch to the new version only when all of its files are in place.
        dump(
            source / "layout.json",
            dict(
                version=version,
                mode=mode,
                turns=turns,
                generation=item.get("generation") if leaf else version,
                baseVersion=item.get("baseVersion") if leaf else version,
                history=history,
                review=turns is None or bool(item.get("reason")),
                **sync,
            ),
        )
        return dict(version=version, mode=mode)

    @staticmethod
    def assigned(data, session, item, side=None):
        fallback = (
            "inbox"
            if item.get("generation")
            else data["moves"].get(session["id"] + "/" + item["id"], session.get("book", "inbox"))
        )
        if side is None:
            return fallback
        return data["moves"].get(leaf_id(session["id"], item, side), fallback)

    def context(self, obj):
        session, item, _ = self.frame(obj)
        data = self.settings()
        side = obj["view"].split("-")[0]
        if leaf_id(session["id"], item, side) in data.get("trash", {}) or self.assigned(
            data, session, item, side
        ) in data.get("bins", {}):
            raise ValueError("Страница в корзине. Сначала восстанови её.")
        if leaf_id(session["id"], item, side) in data.get("covers", {}).values():
            raise ValueError("Сначала верни обложку в тетрадь.")
        key = self.assigned(data, session, item, side)
        book = data["books"][key]
        prompt = general_instructions(data)
        if book["prompt"]:
            prompt = (prompt + "\n\nОсобенности этой тетради\n" if prompt else "") + book["prompt"]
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
                        leaf = leaf_id(path.name, item, side)
                        owner = self.assigned(data, session, item, side)
                        if leaf in data.get("bins", {}).get(owner, []):
                            continue
                        sides[side] = dict(
                            book=owner,
                            cover=data.get("covers", {}).get(owner) == leaf,
                            number=number_for(data, leaf, records),
                            manualNumber=leaf in data.get("numbers", {}),
                            coverHint=any(r.get("coverHint") for r in records),
                            scan=has_scan,
                            thumb=has_image(folder / f"{side}-thumb.jpg"),
                            status=reading_status(records),
                            latestPartial=bool(records and records[0]["incomplete"]),
                            trashed=leaf in data.get("trash", {}),
                        )
                    if not sides and item["mode"] != "cover":
                        continue
                    group.append(
                        dict(
                            session=path.name,
                            id=item["id"],
                            book=key,
                            history=len(item.get("history", [])),
                            canSplit=self.can_split(data, session, item),
                            mode=item["mode"],
                            version=item.get("version"),
                            legacy=bool(sides)
                            and self.can_split(data, session, item)
                            and all(s["number"] is None for s in sides.values())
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
            stack=True,
            models={
                key: {"label": value.label, "efforts": value.efforts}
                for key, value in MODELS.items()
            },
            model=data["model"],
            effort=data["effort"],
            fast=data["fast"],
            default=general_instructions(data),
            books={k: v for k, v in data["books"].items() if k not in data.get("bins", {})},
            trashedBooks={k: data["books"][k] for k in data.get("bins", {})},
            frames=frames,
            revision=data["revision"],
            access=self.token(client),
            skipped=skipped,
        )
