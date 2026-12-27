"""Adapter between native Mac sessions and the shared field journal.

The regular library stays readable without a peer. File ids never contain a remote
path. The journal points at immutable local hard links. A prepared transaction can
be replayed after a crash before the engine lets the window read the library.
"""

from __future__ import annotations

import base64
import datetime
import hashlib
import os
import re
import secrets
import shutil
import tempfile
from pathlib import Path

import cv2 as cv
import numpy as np
from PIL import Image

from .files import atomic_write, dump, load, private_dir
from .library import FRAME, SESSION, SIDES, checked, current, folder_for, leaf_id, readings
from .photos import decode_photo
from .sync_log import MEDIA, Log, empty, files, now_ms, require, uid
from .vision import encode, fit

COLORS = {
    "moss": "#345c53",
    "clay": "#975542",
    "blue": "#3e536c",
    "plum": "#655270",
    "sand": "#82775c",
    "honey": "#b17e34",
}
MAC_COLORS = {v: k for k, v in COLORS.items()}


def checksum(path):
    with path.open("rb") as inp:
        return base64.b64encode(hashlib.file_digest(inp, "sha256").digest()).decode("ascii")


def validate_picture(path):
    with Image.open(path) as im:
        require(im.format in ("PNG", "JPEG") and 0 < im.width * im.height <= 52_000_000)
        im.verify()


def book_id(key):
    return "" if key == "inbox" else "b-" + key


def answer(record):
    return dict(
        text=record["text"],
        number=record.get("pageNumber") or "",
        model=record["model"],
        partial=record["incomplete"],
        cover=bool(record.get("coverHint")),
    )


def scan_path(folder, side):
    path = checked(folder / (side + "-scan.png"))
    return path if path.is_file() else checked(folder / (side + ".png"))


def sides_for(ids):
    return dict(zip(("single",) if len(ids) == 1 else ("left", "right"), ids, strict=True))


class Transaction:
    """Stage new versions next to the library, publish once, replay only after intent."""

    def __init__(self, store):
        self.store = store
        self.path = Path(tempfile.mkdtemp(prefix="prepare-", dir=store.root))
        self.targets = []
        self.discard = []

    def stage(self, path):
        rel = str(path.relative_to(self.store.base))
        self.targets.append(rel)
        return self.path / rel

    def retire(self, path):
        self.discard.append(str(path.relative_to(self.store.base)))

    def commit(self):
        dump(
            self.store.pending,
            dict(stage=self.path.name, targets=self.targets, discard=self.discard),
        )
        self.store.recover()


class SyncStore:
    def __init__(self, library):
        self.library = library
        self.base = library.base
        self.root = checked(self.base / ".wifi")
        self.pending = self.root / "pending.json"
        self.index = self.root / "index.json"
        self.media = self.root / "files"
        self.hashes = {}
        self.recover()
        if self.media.exists():
            for tmp in self.media.glob("incoming-*"):
                checked(tmp).unlink(missing_ok=True)

    def recover(self):
        if not self.root.exists():
            return
        if self.pending.is_file():
            task = load(checked(self.pending))
            require(re.fullmatch("prepare-[a-z0-9_]+", task["stage"]))
            path = checked(self.root / task["stage"])

            def resolve(parent, rel):
                require(not Path(rel).is_absolute() and ".." not in Path(rel).parts)
                return checked(parent / rel)

            for rel in task["targets"]:
                src = resolve(path, rel)
                dst = resolve(self.base, rel)
                if src.exists():
                    private_dir(dst.parent)
                    os.replace(src, dst)
                else:
                    require(dst.exists())
            for rel in task["discard"]:
                old = resolve(self.base, rel)
                if old.is_dir():
                    shutil.rmtree(old)
                else:
                    old.unlink(missing_ok=True)
            self.pending.unlink()
        for path in self.root.glob("prepare-*"):
            shutil.rmtree(checked(path))

    def file(self, name):
        require(isinstance(name, str) and MEDIA.fullmatch(name))
        return checked(self.media / name)

    def link(self, source):
        source = checked(source)
        require(source.suffix in (".png", ".jpg", ".heic"))
        name = uid() + source.suffix
        os.link(source, self.file(name))
        return name

    def _import_side(self, log, f, folder, side, manual, turns=0):
        p = "p-" + uid()
        image = scan_path(folder, side)
        if turns:
            raw = cv.imread(str(image))
            require(raw is not None)
            name = uid() + ".png"
            atomic_write(self.file(name), encode(np.ascontiguousarray(np.rot90(raw, -turns))))
        else:
            name = self.link(image)
        for key, value in dict(frame=f, image=name, manual=manual, book="", trash=False).items():
            log.write(p, key, value)
        return p

    def _ingest(self, log, session, item, settings):
        sid = session["id"]
        base = checked(self.base / sid / item["id"])
        f = "f-" + uid()
        source = base / item["original"]
        for suffix in ("jpg", "png", "heic"):
            candidate = checked(base / ("source." + suffix))
            if candidate.is_file():
                source = candidate
                break
        log.write(f, "original", self.link(source))
        if source.suffix == ".heic":
            # The native importer already saved an upright, compatible PNG.
            log.write(f, "preview", self.link(base / item["original"]))
        log.write(
            f, "created", max(1, checked(base / "frame.json").stat().st_mtime_ns // 1_000_000)
        )
        log.write(f, "full", False)
        for past in reversed(item.get("history", [])):
            folder = folder_for(base, past["version"])
            ids = []
            for side in SIDES:
                if side not in past["numbers"]:
                    continue
                p = self._import_side(log, f, folder, side, past["numbers"][side])
                ids.append(p)
                self._read_answers(log, p, folder, side)
            if ids:
                log.write(f, "active", ids)
        folder = folder_for(base, item.get("version"))
        sides = {}
        for side in SIDES:
            if side not in item["pages"]:
                continue
            key = leaf_id(sid, item, side)
            manual = settings.get("numbers", {}).get(key)
            sides[side] = self._import_side(
                log, f, folder, side, manual, item.get("syncTurns", {}).get(side, 0)
            )
        log.write(f, "active", list(sides.values()))
        return f, dict(key=sid + "/" + item["id"], sides=sides, generation=item.get("generation"))

    def _read_answers(self, log, p, folder, side):
        known = [e["value"] for e in log.versions(p)]
        for r in reversed(readings(folder, side)):
            value = answer(r)
            if value in known:
                known.remove(value)
                continue
            log.write(
                p,
                "answer",
                value,
                r.get("savedAt", 0),
                scan=log.head(p + ".image")["id"],
                force=True,
            )

    def snapshot(self):
        """Called inside the serial engine lane. Persist ids before sending the first byte."""
        self.recover()
        private_dir(checked(self.media))
        state = (
            load(checked(self.index))
            if self.index.exists()
            else {"doc": empty(), "frames": {}, "aliases": {}}
        )
        log = Log(state["doc"])
        frames = state["frames"]
        by_path = {v["key"]: f for f, v in frames.items()}
        settings = self.library.settings()
        times = settings.get("editTimes", {})
        keys = {}
        seen = set()
        for path in sorted(self.base.iterdir()):
            if not SESSION.fullmatch(path.name):
                continue
            session = self.library.manifest(path.name)
            for raw in session["items"]:
                if "superseded" in raw or not FRAME.fullmatch(raw["id"]):
                    continue
                folder, item = current(checked(path / raw["id"]), raw)
                if item["mode"] == "cover" or not item["pages"]:
                    continue
                f = by_path.get(path.name + "/" + item["id"])
                if not f:
                    f, frames[f] = self._ingest(log, session, item, settings)
                seen.add(f)
                if item.get("generation"):
                    frames[f]["generation"] = item["generation"]
                for side, p in frames[f]["sides"].items():
                    require(side in item["pages"] and scan_path(folder, side).is_file())
                    key = leaf_id(path.name, item, side)
                    keys[key] = p
                    book = self.library.assigned(settings, session, item, side)
                    values = dict(
                        book=book_id(book),
                        trash=key in settings.get("trash", {}),
                        manual=(settings["numbers"][key] or "")
                        if key in settings.get("numbers", {})
                        else None,
                    )
                    for field, value in values.items():
                        log.write(p, field, value, times.get(key, {}).get(field, 0))
                    angle = item.get("syncTurns", {}).get(side, 0)
                    if angle or "turns" in log.entities[p] or side in item.get("turnedAt", {}):
                        log.write(p, "turns", angle, item.get("turnedAt", {}).get(side, 0))
                    self._read_answers(log, p, folder, side)
        require(seen == set(frames))
        for k, b in settings["books"].items():
            if k == "inbox":
                continue
            entity = book_id(k)
            cover = settings.get("covers", {}).get(k)
            color = COLORS[b["color"]]
            if (
                MAC_COLORS.get(log.entities.get(entity, {}).get("color", "").lower(), "moss")
                == b["color"]
                and entity in log.entities
            ):
                color = log.entities[entity]["color"]
            values = dict(
                name=b["name"], color=color, prompt=b["prompt"], cover=keys.get(cover, "")
            )
            if k in settings.get("bins", {}):
                values["bin"] = [keys[i] for i in settings["bins"][k] if i in keys]
            elif entity in log.entities and "bin" in log.entities[entity]:
                values["bin"] = None
            for field, val in values.items():
                log.write(entity, field, val, times.get(k, {}).get(field, 0))
        log.validate()
        doc = log.export()
        if state["doc"] != doc or not self.index.exists():
            state["doc"] = doc
            dump(self.index, state)
        return state

    def inventory(self, doc):
        result = {}
        for name in sorted(files(doc)):
            path = self.file(name)
            stat = path.stat()
            version = (stat.st_ino, stat.st_mtime_ns, stat.st_size)
            if self.hashes.get(name, (None,))[0] != version:
                self.hashes[name] = (version, checksum(path))
            result[name] = {"size": stat.st_size, "hash": self.hashes[name][1]}
        return result

    def collect(self, doc):
        # Keep verified files across interrupted attempts. Only discard unused
        # links after a complete merge, never during a simultaneous transfer.
        keep = files(doc)
        for path in self.media.iterdir():
            if MEDIA.fullmatch(path.name) and path.name not in keep:
                checked(path).unlink(missing_ok=True)
                self.hashes.pop(path.name, None)

    @staticmethod
    def _render_key(log, f):
        if f not in log.entities:
            return None
        active = log.active(f)
        return active, [
            (
                p,
                log.entities[p]["image"],
                log.entities[p].get("turns", 0),
                [e["id"] for e in log.images[p]],
                [e["id"] for e in log.answers.get(p, [])],
            )
            for p in log.leaves[f]
        ]

    def _render_side(self, log, p, folder, side, scan=None):
        private_dir(folder)
        v = log.entities[p]
        image = self.file(scan["value"] if scan else v["image"])
        validate_picture(image)
        pixels = cv.imread(str(image))
        require(pixels is not None)
        turns = 0 if scan else v.get("turns", 0)
        dest = folder / f"{side}-scan.png"
        if turns or image.suffix != ".png":
            pixels = np.ascontiguousarray(np.rot90(pixels, turns))
            atomic_write(dest, encode(pixels))
        else:
            os.link(image, dest)
        os.link(dest, folder / f"{side}.png")
        atomic_write(folder / f"{side}-thumb.jpg", encode(fit(pixels, 360), ".jpg", 85))
        versions = log.versions(p, scan["id"] if scan else None)
        for index, e in enumerate(versions):
            a = e["value"]
            path = folder / "ocr" / f"{side}-scan-gpt-wifi-{index}.json"
            dump(
                path,
                dict(
                    view=side + "-scan",
                    model=a["model"],
                    text=a["text"],
                    pageNumber=a["number"] or None,
                    incomplete=a["partial"],
                    coverHint=a["cover"],
                    usd=0,
                    fromArchive=True,
                ),
            )
            # Native history is sorted by mtime, newest first.
            ts = 1_600_000_000 - index
            os.utime(path, (ts, ts))

    def _render(self, tx, log, f, entry, root):
        # Do not renumber the surviving half of a spread.
        active = log.active(f)
        sides = entry["sides"]
        if set(active) <= set(sides.values()):
            sides = {s: p for s, p in sides.items() if p in active}
        else:
            sides = sides_for(active)
        entry["sides"] = sides
        history = []
        for p in log.leaves[f]:
            v = log.entities[p]
            for scan in log.images[p]:
                if p in active and scan == log.head(p + ".image"):
                    continue
                old = "layout-" + secrets.token_hex(8)
                self._render_side(log, p, tx.stage(root / old), "single", scan)
                history.insert(0, dict(version=old, numbers={"single": v["manual"]}))
        version = "layout-" + secrets.token_hex(8)
        target = tx.stage(root / version)
        for s, p in sides.items():
            self._render_side(log, p, target, s)
        mode = "single" if len(active) == 1 else "spread"
        layout = dict(
            version=version,
            mode=mode,
            generation=entry.get("generation"),
            review=False,
            history=history,
            pages={k: k + ".png" for k in sides},
            syncTurns={s: log.entities[p].get("turns", 0) for s, p in sides.items()},
        )
        dump(tx.stage(root / "layout.json"), layout)
        return layout

    def _new_session(self, tx, log, f):
        fr = log.entities[f]
        date = datetime.datetime.fromtimestamp(fr["created"] / 1000, datetime.UTC)
        sid = date.strftime("%Y%m%d-%H%M%S-") + secrets.token_hex(4)
        require(not (self.base / sid).exists())
        root = self.base / sid / "001"
        entry = {"key": sid + "/001", "sides": sides_for(log.active(f))}
        original = self.file(fr["original"])
        # A photo picked on Android may contain HEIF bytes in an older .jpg.
        # Never transcode the source. Only the image used for display is decoded.
        with original.open("rb") as source:
            is_heic = source.read(12)[4:8] == b"ftyp"
        display = self.file(fr["preview"]) if fr.get("preview") else original
        if is_heic or display != original:
            suffix = ".heic" if is_heic else original.suffix
            dest = tx.stage(root / ("source" + suffix))
            private_dir(dest.parent)
            os.link(original, dest)
        if is_heic and display == original:
            pixels, _ = decode_photo(original.read_bytes(), self.root)
            original_name = "original.png"
            atomic_write(tx.stage(root / original_name), encode(pixels))
        else:
            validate_picture(display)
            original_name = "original" + display.suffix
            dest = tx.stage(root / original_name)
            private_dir(dest.parent)
            os.link(display, dest)
        layout = self._render(tx, log, f, entry, root)
        item = dict(
            id="001",
            mode=layout["mode"],
            review=False,
            pages=layout["pages"],
            original=original_name,
            layoutVersion=1,
        )
        if is_heic or display != original:
            item["file"] = "source" + suffix
        path = tx.stage(root / "frame.json")
        dump(path, item)
        ns = fr["created"] * 1_000_000
        os.utime(path, ns=(ns, ns))
        dump(
            tx.stage(root.parent / "session.json"),
            dict(id=sid, schema=1, book="inbox", closed=True, source="wifi", items=[item]),
        )
        return entry

    def _retire_content(self, tx, root, whole):
        # This is a user-confirmed purge, including superseded renders and
        # cached model replies. The shared full-frame original stays for siblings.
        for ocr in [root / "ocr", *root.glob("layout-*/ocr")]:
            for path in checked(ocr).glob("*.json"):
                identity = load(checked(path)).get("identity")
                if isinstance(identity, str) and re.fullmatch("[a-f0-9]{64}", identity):
                    tx.retire(self.base / ".readings" / (identity + ".json"))
        if whole:
            tx.retire(root)
        else:
            for child in root.iterdir():
                if re.fullmatch(
                    r"layout-[0-9a-f]{16}|ocr|(?:single|left|right)(?:-light|-scan|-thumb)?\.(?:png|jpg)",
                    child.name,
                ):
                    tx.retire(child)

    def apply(self, state, doc):
        """Install the merged snapshot. Caller checks revision and holds the engine lane."""
        old = Log(state["doc"])
        log = Log(doc)
        log.validate()
        require(all(self.file(n).is_file() for n in files(doc)))
        tx = Transaction(self)
        settings = self.library.settings()
        entries = state["frames"]
        removed = {}
        for f in list(entries):
            entry = entries[f]
            root = checked(self.base / entry["key"])
            if f not in log.entities:
                removed.setdefault(root.parent.name, set()).add(root.name)
                self._retire_content(tx, root, True)
                del entries[f]
            elif self._render_key(old, f) != self._render_key(log, f):
                if set(old.active(f)) & log.removed:
                    self._retire_content(tx, root, False)
                self._render(tx, log, f, entry, root)
        # Old sessions can have a notebook-wide fallback, even after later
        # per-leaf moves. Keep the session readable when it is removed.
        sessions = set(removed) | {v["key"].split("/")[0] for v in entries.values()}
        for sid in sessions:
            session = self.library.manifest(sid)
            ids = removed.get(sid, set())
            fallback = book_id(session.get("book", "inbox"))
            if fallback and fallback not in log.entities:
                session["book"] = "inbox"
            elif not ids:
                continue
            session["items"] = [it for it in session["items"] if it["id"] not in ids]
            dump(tx.stage(self.base / sid / "session.json"), session)
        for f in log.of("f"):
            if f not in entries:
                entries[f] = self._new_session(tx, log, f)
        keys = {}
        for v in entries.values():
            prefix = v["key"] + ("/" + v["generation"] if v.get("generation") else "")
            keys.update({p: prefix + "/" + s for s, p in v["sides"].items()})
        books = {"inbox": settings["books"]["inbox"]}
        covers = {}
        bins = {}
        for k, b in log.of("b").items():
            local = k[2:]
            require(local not in ("inbox", "recent", "trash", ""))
            books[local] = dict(
                name=b["name"], color=MAC_COLORS.get(b["color"].lower(), "moss"), prompt=b["prompt"]
            )
            if b["cover"] in keys:
                covers[local] = keys[b["cover"]]
            if b.get("bin") is not None:
                bins[local] = [
                    keys[i] for i in b["bin"] if i in keys and log.entities[i]["book"] == k
                ]
        moves = {}
        numbers = {}
        trash = {}
        for p, key in keys.items():
            v = log.entities[p]
            moves[key] = v["book"][2:] if v["book"] else "inbox"
            if v["manual"] is not None:
                numbers[key] = v["manual"] or None
            if v["trash"]:
                trash[key] = True
        settings.update(
            books=books,
            covers=covers,
            bins=bins,
            moves=moves,
            numbers=numbers,
            trash=trash,
            revision=settings["revision"] + 1,
            editTimes={},
        )
        state["doc"] = doc
        dump(tx.stage(self.library.path), settings)
        dump(tx.stage(self.index), state)
        for name in files(old.export()) - files(doc):
            tx.retire(self.file(name))
        tx.commit()

    def trash(self, args):
        data = self.library.settings()
        require(args.get("revision") == data["revision"])
        state = self.snapshot()
        log = Log(state["doc"])
        if args.get("action") == "empty":
            log.purge(now_ms())
        else:
            k = book_id(self.library.book(args.get("book")))
            require(k and type(args.get("remove")) is bool)
            pages = [
                p
                for f in log.of("f")
                for p in log.active(f)
                if log.entities[p]["book"] == k and not log.entities[p]["trash"]
            ]
            require(args["remove"] == (log.entities[k].get("bin") is None))
            log.write(k, "bin", pages if args["remove"] else None, now_ms())
        log.combine_books(set(log.edits), state["aliases"])
        log.tidy()
        self.apply(state, log.export())
        return {}
