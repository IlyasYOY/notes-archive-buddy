"""Merge immutable Android field edits. Only the Mac resolves concurrent heads.

A wire log never contains local settings, filesystem paths, API credentials, queue
jobs or diagnostics. Every id is stable across connections, retries and renames.
"""

from __future__ import annotations

import re
import time
import unicodedata
import uuid

ID = re.compile(r"[a-z0-9-]{3,100}")
MEDIA = re.compile(r"[0-9a-f-]{36}\.(?:png|jpg|heic)")
TYPES = {
    "p": "image frame book trash turns manual answer",
    "f": "original preview active full created",
    "b": "name color prompt cover bin",
}
MAX_SAFE = 2**53 - 1


def now_ms():
    return time.time_ns() // 1_000_000


def uid():
    return str(uuid.uuid4())


def require(condition):
    if not condition:
        raise ValueError("Некорректные данные синхронизации.")


def valid_id(value, prefix=""):
    return isinstance(value, str) and value.startswith(prefix) and ID.fullmatch(value)


def moment(value):
    return type(value) is int and 0 < value <= MAX_SAFE


def valid_value(field, value):
    if field in ("original", "image", "preview"):
        return (
            isinstance(value, str)
            and MEDIA.fullmatch(value)
            and (field == "original" or not value.endswith(".heic"))
        )
    if field == "frame":
        return valid_id(value, "f-")
    if field == "book":
        return value == "" or valid_id(value, "b-")
    if field == "cover":
        return value == "" or valid_id(value, "p-")
    if field == "manual":
        return value is None or (isinstance(value, str) and re.fullmatch("[0-9]{0,6}", value))
    if field in ("trash", "full"):
        return type(value) is bool
    if field == "turns":
        return type(value) is int and 0 <= value < 4
    if field in ("active", "bin"):
        if field == "bin" and value is None:
            return True
        return (
            isinstance(value, list)
            and (field == "bin" or 1 <= len(value) <= 2)
            and all(valid_id(i, "p-") for i in value)
            and len(set(value)) == len(value)
        )
    if field == "created":
        return moment(value)
    if field == "name":
        return isinstance(value, str) and 0 < len(value.strip()) <= 256
    if field == "color":
        return isinstance(value, str) and re.fullmatch("#[a-fA-F0-9]{6}", value)
    if field == "prompt":
        return isinstance(value, str) and len(value) <= 64000
    if field == "answer":
        return value is None or (
            isinstance(value, dict)
            and value.keys() == {"text", "model", "partial", "number", "cover"}
            and isinstance(value["text"], str)
            and len(value["text"]) <= 1_000_000
            and isinstance(value["model"], str)
            and len(value["model"]) <= 128
            and type(value["partial"]) is bool
            and type(value["cover"]) is bool
            and isinstance(value["number"], str)
            and re.fullmatch("[0-9]{0,6}", value["number"])
        )
    return False


def validate_edit(e):
    require(
        isinstance(e, dict)
        and e.keys() <= {"key", "id", "parents", "value", "at", "stamp", "legacy", "scan"}
    )
    require({"key", "id", "parents", "value"} <= e.keys() and valid_id(e["id"]))
    require(isinstance(e["key"], str) and "." in e["key"])
    entity, field = e["key"].split(".", 1)
    require(
        valid_id(entity) and entity[:2] in ("p-", "f-", "b-") and field in TYPES[entity[0]].split()
    )
    require(valid_value(field, e["value"]))
    require(isinstance(e["parents"], list) and all(valid_id(i) for i in e["parents"]))
    require("stamp" not in e or moment(e["stamp"]))
    require("legacy" not in e or e["legacy"] is True)
    if (field == "bin" and e["value"] is not None) or (field == "trash" and e["value"]):
        require(moment(e.get("at")))
    else:
        require("at" not in e)
    if field == "answer":
        require(valid_id(e.get("scan")) or (e.get("legacy") and "scan" not in e))
    else:
        require("scan" not in e)
    return entity, field


def title(name):
    return unicodedata.normalize("NFC", name.strip()).casefold()


def empty():
    return {"version": 3, "edits": [], "removed": [], "purged": {}}


def files(doc):
    return {
        e["value"] for e in doc["edits"] if e["key"].endswith((".image", ".original", ".preview"))
    }


def copy_book_edit(edit, target):
    # Keep both versions in the canonical book, with distinct stable ids. If
    # the first acknowledgment is lost, newer edits to the old id still attach
    # to exactly the same ancestry on the next connection.
    def moved(key):
        return str(uuid.uuid5(uuid.NAMESPACE_URL, "nab-book/" + target + "/" + key))

    return {
        **edit,
        "id": moved(edit["id"]),
        "key": target + "." + edit["key"].split(".")[1],
        "parents": [moved(key) for key in edit["parents"]],
    }


def winner_key(edit, mac_ids):
    # An unrecorded timestamp is older than an actual edit. On the first import
    # of two legacy values prefer non-empty, then the Mac, then stable id order.
    t = edit.get("stamp", edit.get("at", 0))
    return (
        t,
        not t and edit["value"] not in (None, ""),
        not t and edit["id"] in mac_ids,
        edit["id"],
    )


class Log:
    """Indexed edit DAG. Parents always precede their children, including old scans."""

    def __init__(self, doc=None):
        doc = doc or empty()
        require(doc["version"] == 3 and isinstance(doc["removed"], list))
        for i in doc["removed"]:
            require(valid_id(i) and i.startswith(("p-", "b-", "f-")))
        self.removed = set(doc["removed"])
        self.purged = dict(doc.get("purged", {}))
        require(all(i in self.removed and moment(t) for i, t in self.purged.items()))
        self.edits = {}
        self.heads = {}
        self.entities = {}
        self.images = {}
        self.answers = {}
        self.leaves = {}
        for edit in doc["edits"]:
            self.add(edit)

    def export(self):
        return {
            "version": 3,
            "edits": list(self.edits.values()),
            "removed": sorted(self.removed),
            "purged": self.purged.copy(),
        }

    def add(self, e):
        entity, field = validate_edit(e)
        if entity in self.removed:
            return
        key = e["key"]
        if old := self.edits.get(e["id"]):
            require(old == e)
            return
        for parent in e["parents"]:
            prev = self.edits.get(parent)
            require(prev and prev["key"] == key)
            if "scan" in prev:
                require(prev["scan"] == e.get("scan"))
        if "scan" in e:
            require(self.edits.get(e["scan"], {}).get("key") == entity + ".image")
        self.edits[e["id"]] = e
        target = self.entities.setdefault(entity, {})
        if field == "frame":
            self.leaves.setdefault(e["value"], {})[entity] = None
        if field == "image":
            self.images.setdefault(entity, []).append(e)
        if field == "answer":
            self.answers.setdefault(entity, []).append(e)
            key += ":" + e.get("scan", "")
        heads = self.heads.setdefault(key, {})
        for p in e["parents"]:
            heads.pop(p, None)
        heads[e["id"]] = e
        if field != "answer":
            target[field] = e["value"]

    def head(self, key):
        return next(iter(self.heads.get(key, {}).values()), None)

    def write(self, entity, field, value, stamp=0, *, scan=None, force=False):
        key = entity + "." + field
        group = key + ":" + scan if scan else key
        parents = self.heads.get(group, {})
        if not force and len(parents) == 1 and self.head(group)["value"] == value:
            if not stamp or self.head(group).get("stamp") == stamp:
                return self.head(group)
        e = dict(key=key, id=uid(), parents=list(parents), value=value)
        if stamp:
            e["stamp"] = stamp
        if scan:
            e["scan"] = scan
        if (field == "bin" and value is not None) or (field == "trash" and value):
            e["at"] = stamp or now_ms()
        self.add(e)
        return e

    def of(self, prefix):
        return {k: v for k, v in self.entities.items() if k.startswith(prefix + "-")}

    def versions(self, page, scan=None):
        images = self.images.get(page, [])
        if not images:
            return []
        scan = scan or self.head(page + ".image")["id"]
        sources = [im for im in images if im.get("legacy")]

        def matches(e):
            return e.get("scan") == scan or (
                "scan" not in e and len(sources) == 1 and sources[0]["id"] == scan
            )

        answers = [e for e in self.answers.get(page, []) if matches(e) and e["value"]]
        current = self.head(page + ".answer:" + scan)
        return (
            [current, *[e for e in reversed(answers) if e != current]]
            if current and current["value"]
            else list(reversed(answers))
        )

    def active(self, f):
        return [i for i in self.entities[f]["active"] if i not in self.removed]

    def validate(self):
        books = self.of("b")
        frames = self.of("f")
        pages = self.of("p")
        reachable = set()
        for v in books.values():
            require({"name", "prompt", "cover", "color"} <= v.keys())
            require(not v["cover"] or v["cover"] in pages or v["cover"] in self.removed)
            require(all(p in pages or p in self.removed for p in v.get("bin") or []))
        for v in frames.values():
            require({"original", "active", "full", "created"} <= v.keys())
            require(not v["original"].endswith(".heic") or "preview" in v)
        for e in self.edits.values():
            if e["key"].endswith(".active"):
                for p in e["value"]:
                    if p not in self.removed:
                        require(p in pages and pages[p].get("frame") == e["key"].split(".")[0])
                        reachable.add(p)
            if e["key"].endswith(".frame"):
                require(pages[e["key"].split(".")[0]]["frame"] == e["value"])
        for p, v in pages.items():
            require({"image", "frame", "book", "trash", "manual"} <= v.keys() and p in reachable)
            require(
                v["frame"] in frames
                and (not v["book"] or v["book"] in books or v["book"] in self.removed)
            )

    def delete(self, ids, stamp):
        ids = set(ids) - self.removed
        if not ids:
            return
        for i in ids:
            self.removed.add(i)
            if stamp:
                self.purged[i] = stamp
        for f in self.of("f"):
            if not self.active(f):
                self.removed.add(f)
        for p, v in self.of("p").items():
            if v["frame"] in self.removed:
                self.removed.add(p)
        if stamp:
            for i in self.removed - set(self.purged):
                if i in self.entities:
                    self.purged[i] = stamp
        self.__init__(self.export())

    def purge(self, stamp):
        books = self.of("b")
        ids = {k for k, b in books.items() if b.get("bin") is not None}
        for p, v in self.of("p").items():
            if v["trash"] or p in (books.get(v["book"], {}).get("bin") or []):
                ids.add(p)
        self.delete(ids, stamp)
        self.tidy()

    def tidy(self):
        books = self.of("b")
        pages = self.of("p")
        for p, v in pages.items():
            book = v["book"]
            if book in self.removed or (
                book
                and books[book].get("bin") is not None
                and p not in books[book]["bin"]
                and not v["trash"]
            ):
                self.write(p, "book", "")
        for k, b in books.items():
            cover = b["cover"]
            if not cover:
                continue
            v = pages.get(cover)
            if not v or v["book"] != k or v["trash"] or cover not in self.active(v["frame"]):
                self.write(k, "cover", "")

    def combine_books(self, mac_ids, aliases):
        groups = {}
        for k, b in self.of("b").items():
            if b.get("bin") is None:
                groups.setdefault(title(b["name"]), []).append(k)
        for group in groups.values():
            if len(group) < 2:
                continue
            keep, *others = sorted(
                group, key=lambda k: (self.head(k + ".name")["id"] not in mac_ids, k)
            )
            for field in ("name", "prompt", "color", "cover", "bin"):
                options = [self.head(k + "." + field) for k in group if self.head(k + "." + field)]
                if not options:
                    continue
                best = max(options, key=lambda e: winner_key(e, mac_ids))
                other_keys = {k + "." + field for k in others}
                for previous in list(self.edits.values()):
                    if previous["key"] in other_keys:
                        self.add(copy_book_edit(previous, keep))
                self.write(keep, field, best["value"], best.get("stamp", 0))
            aliases.update(dict.fromkeys(others, keep))
            for p, v in self.of("p").items():
                if v["book"] in others:
                    self.write(p, "book", keep, self.head(p + ".book").get("stamp", 0))
            self.delete(others, 0)
        # An interrupted first exchange may leave the phone using an older id.
        for p, v in self.of("p").items():
            target = v["book"]
            seen = set()
            while target in aliases:
                require(target not in seen)
                seen.add(target)
                target = aliases[target]
            if target in self.entities and target != v["book"]:
                self.write(p, "book", target, self.head(p + ".book").get("stamp", 0))


def merge(local, incoming, aliases):
    """Union the logs, resolving competing values per field, never by arrival time."""
    left = Log(local)
    right = Log(incoming)
    removed = left.removed | right.removed
    times = {i: max(left.purged.get(i, 0), right.purged.get(i, 0)) for i in removed}
    # Only explicit later restores can undo a dated purge. A stale backup, an
    # OCR response or another edit to a trashed page is not a restoration.
    for side in (left, right):
        for i in list(removed):
            if not times[i] or i not in side.entities:
                continue
            v = side.entities[i]
            field = "bin" if i.startswith("b-") else "trash"
            e = side.head(i + "." + field)
            if e and e["value"] in (False, None) and e["parents"] and e.get("stamp", 0) > times[i]:
                removed.discard(i)
                if field == "bin":
                    for p in side.of("p"):
                        if side.entities[p]["book"] == i and not side.entities[p]["trash"]:
                            removed.discard(p)
                            removed.discard(side.entities[p]["frame"])
                elif "frame" in v:
                    removed.discard(v["frame"])
    doc = empty()
    doc["removed"] = sorted(removed)
    doc["purged"] = {k: times[k] for k in removed if times[k]}
    out = Log(doc)
    mac_ids = set(left.edits)
    for e in [*left.edits.values(), *right.edits.values()]:
        out.add(e)
        original = e["key"].split(".")[0]
        seen = set()
        while original in aliases:
            require(original not in seen)
            seen.add(original)
            original = aliases[original]
            e = copy_book_edit(e, original)
        if seen and original not in removed:
            out.add(e)
    for heads in list(out.heads.values()):
        if len(heads) > 1:
            best = max(heads.values(), key=lambda e: winner_key(e, mac_ids))
            entity, field = best["key"].split(".")
            if field == "answer" and not best.get("scan"):
                continue
            out.write(
                entity,
                field,
                best["value"],
                best.get("stamp", best.get("at", 0)),
                scan=best.get("scan"),
            )
    orphan = {p for p, v in out.of("p").items() if v["frame"] in out.removed}
    orphan.update(f for f in out.of("f") if not out.active(f))
    out.delete(orphan, max(times.values(), default=0))
    out.validate()
    out.combine_books(mac_ids, aliases)
    out.tidy()
    out.validate()
    return out.export()
