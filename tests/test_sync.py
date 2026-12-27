"""Two isolated, non-empty archives. All images and text are synthetic."""

from contextlib import closing

import cv2 as cv
import numpy as np
import pytest

from margin.library import Library
from margin.sync_log import Log, empty, files, merge, uid
from margin.sync_store import SyncStore
from margin.vision import encode
from scripts.mac_engine import MacEngine


def add(log, k, stamp=0, **values):
    for field, val in values.items():
        log.write(k, field, val, stamp)


def phone(name="Поездка", stamp=0):
    log = Log()
    add(log, "b-phone", stamp, name=name, prompt="es", color="#345c53", cover="")
    add(
        log,
        "f-phone",
        original=uid() + ".jpg",
        created=1700000000000,
        active=["p-1", "p-2"],
        full=False,
    )
    for p in ["p-1", "p-2"]:
        add(log, p, frame="f-phone", book="b-phone", image=uid() + ".png", manual=None, trash=False)
    return log


def test_conflict_and_causality():
    base = phone().export()
    a, b = Log(base), Log(base)
    add(a, "p-1", 50, manual="12", turns=2)
    add(b, "p-1", 99, manual="14", book="")
    for one, two in ((a, b), (b, a)):
        union = merge(one.export(), two.export(), {})
        out = Log(union)
        assert out.entities["p-1"]["manual"] == "14"
        assert out.entities["p-1"]["turns"] == 2
        assert out.entities["p-1"]["book"] == ""
        assert len(out.heads["p-1.manual"]) == 1
        assert merge(union, base, {}) == union
        add(out, "p-1", 30, manual="17")
        assert Log(merge(out.export(), b.export(), {})).entities["p-1"]["manual"] == "17"


def test_equal_clocks_and_latest_independent_fields():
    base = phone().export()
    a, b = Log(base), Log(base)
    add(a, "b-phone", 300, name="Дорога", color="#82775c")
    add(b, "b-phone", 300, name="Маршрут", prompt="Сохраняй даты")
    latest = max((a, b), key=lambda log: log.head("b-phone.name")["id"])
    for first, second in ((a, b), (b, a)):
        out = Log(merge(first.export(), second.export(), {}))
        assert out.entities["b-phone"]["name"] == latest.entities["b-phone"]["name"]
        assert out.entities["b-phone"]["color"] == "#82775c"
        assert out.entities["b-phone"]["prompt"] == "Сохраняй даты"


def test_same_name_merges_one_time_only_and_respects_trash():
    mac = Log()
    add(mac, "b-mac", name=" ПОЕЗДКА ", prompt="", color="#975542", cover="")
    alias = {}
    remote = phone().export()
    combined = merge(mac.export(), remote, alias)
    out = Log(combined)
    assert alias == {"b-phone": "b-mac"}
    assert out.entities["b-mac"]["color"] == "#975542"
    assert out.entities["b-mac"]["prompt"] == "es"
    assert out.entities["p-2"]["book"] == "b-mac"
    assert len(out.of("b")) == 1
    add(out, "b-mac", 95, name="Отпуск")
    assert merge(out.export(), remote, alias) == out.export()
    hidden = phone()
    add(hidden, "b-phone", 100, bin=["p-1", "p-2"])
    assert len(Log(merge(mac.export(), hidden.export(), {})).of("b")) == 2


def test_purge_restore_and_opposite_halves():
    doc = phone()
    add(doc, "p-1", 110, trash=True)
    before = doc.export()
    doc.purge(120)
    assert Log(merge(doc.export(), before, {})).active("f-phone") == ["p-2"]
    restored = Log(before)
    add(restored, "p-1", 130, trash=False)
    assert Log(merge(doc.export(), restored.export(), {})).active("f-phone") == ["p-1", "p-2"]
    other = Log(before)
    add(other, "p-1", 115, trash=False)
    add(other, "p-2", 125, trash=True)
    other.purge(145)
    assert not files(merge(doc.export(), other.export(), {}))


def test_bad_paths_missing_references_and_payloads():
    for field, bad in (("manual", "evil"), ("image", "../../foo"), ("turns", 7)):
        with pytest.raises(ValueError):
            phone().write("p-1", field, bad)
    with pytest.raises(ValueError):
        merge(
            empty(),
            {
                **empty(),
                "edits": [{"id": "abc", "key": "settings.prompt", "value": "", "parents": []}],
            },
            {},
        )
    with pytest.raises(ValueError):
        merge(empty(), {**empty(), "edits": phone().export()["edits"][:-1]}, {})


def synthetic(log, store):
    img = np.zeros((420, 320, 3), np.uint8)
    cv.rectangle(img, (60, 110), (150, 310), (10, 190, 47), -1)
    for name in files(log.export()):
        store.file(name).write_bytes(encode(img, "." + name.split(".")[-1]))
    return img


def test_mobile_to_mac_rotation_markdown_trash_and_purge(tmp_path):
    with closing(MacEngine(tmp_path)) as mac:
        store = mac.sync_store
        state = store.snapshot()
        doc = phone()
        add(doc, "p-1", 15, manual="11", turns=1)
        value = dict(model="gpt-6-luna", text="Запись", number="", partial=True, cover=False)
        doc.write("p-1", "answer", value, 12, scan=doc.head("p-1.image")["id"])
        img = synthetic(doc, store)
        store.apply(state, doc.export())
        data = mac.request("library", {})
        assert data["books"]["phone"]["name"] == "Поездка"
        fr = data["frames"][0]
        assert fr["captured"] == 1700000000000000000
        assert fr["pages"]["left"]["status"] == "partial"
        assert fr["pages"]["left"]["number"] == "11"
        ref = dict(
            session=fr["session"],
            id=fr["id"],
            version=fr["version"],
            side="left",
            access=data["access"],
            view="left-scan",
        )
        assert np.array_equal(
            cv.imdecode(np.frombuffer(mac.request("image", ref), np.uint8), 1), np.rot90(img)
        )
        assert mac.request("history", ref)["records"][0]["text"] == value["text"]
        assert store.snapshot()["doc"] == doc.export()

        def edit(command, **kwargs):
            current = mac.request("library", {})
            return mac.request(
                command, dict(revision=current["revision"], access=current["access"], **kwargs)
            )

        edit("trash-sync", book="phone", remove=True)
        assert not mac.request("library", {})["frames"]
        edit("trash-sync", book="phone", remove=False)
        assert len(mac.request("library", {})["frames"]) == 1
        edit("pages", pages=[ref], action="trash", remove=True)
        edit("trash-sync", action="empty")
        assert set(mac.request("library", {})["frames"][0]["pages"]) == {"right"}
        assert len(files(store.snapshot()["doc"])) == 2
        edit("trash-sync", book="phone", remove=True)
        edit("trash-sync", action="empty")
        assert not store.snapshot()["doc"]["edits"]
        assert not list(store.media.iterdir())


def test_mac_to_mobile_preserves_original_and_ids(tmp_path):
    with closing(MacEngine(tmp_path)) as mac:
        original = encode(np.full((640, 440, 3), 200, np.uint8), ".jpg")
        prep = mac.request("photo", {}, original)
        mac.request(
            "prepare",
            dict(photo=prep["photo"], corners=[[0, 0], [1, 0], [1, 1], [0, 1]], mode="single"),
        )
        mac.studio.finish_photos()
        source = mac.sync_store
        first = source.snapshot()
        f = next(iter(first["frames"]))
        p = first["frames"][f]["sides"]["single"]
        index = Log(first["doc"])
        assert source.file(index.entities[f]["original"]).read_bytes() == original
        assert source.snapshot() == first
        data = mac.request("library", {})
        fr = data["frames"][0]
        ref = dict(
            session=fr["session"],
            id=fr["id"],
            side="single",
            access=data["access"],
            revision=data["revision"],
            turns=1,
            rotateScan=True,
        )
        mac.request("layout", {**ref, "digest": mac.request("preview-layout", ref)["digest"]})
        now = Log(source.snapshot()["doc"])
        assert now.entities[p]["turns"] == 1
        assert now.entities[p]["image"] == index.entities[p]["image"]
        assert now.head(p + ".turns")["stamp"] > 0


def test_mac_full_turn_offline_overrides_earlier_phone_rotation(tmp_path):
    with closing(MacEngine(tmp_path)) as mac:
        state = mac.sync_store.snapshot()
        doc = phone()
        synthetic(doc, mac.sync_store)
        mac.sync_store.apply(state, doc.export())
        later = Log(doc.export())
        add(later, "p-1", 100, turns=1)
        # The Mac is offline for all four turns, including the return to zero.
        for _ in range(4):
            info = mac.request("library", {})
            fr = info["frames"][0]
            ref = dict(
                access=info["access"],
                revision=info["revision"],
                session=fr["session"],
                id=fr["id"],
                version=fr["version"],
                side="left",
                turns=1,
                rotateScan=True,
            )
            digest = mac.request("preview-layout", ref)["digest"]
            mac.request("layout", dict(ref, digest=digest))
        current = mac.sync_store.snapshot()["doc"]
        result = Log(merge(current, later.export(), {}))
        assert result.entities["p-1"]["turns"] == 0
        assert result.entities["p-1"]["image"] == doc.entities["p-1"]["image"]


def test_interrupted_install_recovers_before_window_reads(tmp_path, monkeypatch):
    store = SyncStore(Library(tmp_path))
    state = store.snapshot()
    remote = phone()
    synthetic(remote, store)

    def crash():
        raise OSError("interrupted")

    monkeypatch.setattr(store, "recover", crash)
    with pytest.raises(OSError):
        store.apply(state, remote.export())
    assert store.pending.exists()
    resumed = SyncStore(Library(tmp_path))
    assert resumed.snapshot()["doc"] == remote.export()
    assert not store.pending.exists()
    assert resumed.library.list("test")["frames"][0]["pages"]["left"]["book"] == "phone"


def test_same_name_history_survives_lost_receipt_and_later_rename():
    mac = Log()
    add(mac, "b-home", name="ПОЕЗДКА", prompt="Mac", color="#975542", cover="")
    old = phone()
    alias = {}
    first = merge(mac.export(), old.export(), alias)
    prompts = [e["value"] for e in first["edits"] if e["key"] == "b-home.prompt"]
    assert set(prompts) == {"es", "Mac"} and prompts[-1] == "Mac"
    assert merge(first, old.export(), alias) == first
    add(old, "b-phone", 100, name="Испания")
    second = merge(first, old.export(), alias)
    assert Log(second).entities["b-home"]["name"] == "Испания"
    assert merge(second, old.export(), alias) == second


def test_restore_whole_book_and_reject_late_paid_reply():
    log = phone()
    add(log, "b-phone", 200, bin=["p-1", "p-2"])
    backup = log.export()
    log.purge(300)
    erased = log.export()
    assert not files(erased)
    late = Log(backup)
    add(late, "p-2", 500, manual="5")
    answer = dict(model="synthetic", text="Late", number="", partial=False, cover=False)
    late.write("p-1", "answer", answer, 501, scan=late.head("p-1.image")["id"])
    assert not files(merge(erased, late.export(), {}))
    add(late, "b-phone", 700, bin=None)
    for a, b in ((erased, late.export()), (late.export(), erased)):
        restored = Log(merge(a, b, {}))
        assert set(restored.of("p")) == {"p-1", "p-2"}
        assert restored.of("b")["b-phone"]["bin"] is None
        assert not restored.removed


def test_generation_keeps_assignments_on_unrelated_exchange(tmp_path):
    from margin.files import dump, load

    store = SyncStore(Library(tmp_path))
    state = store.snapshot()
    incoming = phone()
    synthetic(incoming, store)
    store.apply(state, incoming.export())
    entry = state["frames"]["f-phone"]
    path = tmp_path / entry["key"] / "layout.json"
    data = load(path)
    generation = "layout-1234567890abcdef"
    dump(path, {**data, "generation": generation})
    settings = store.library.settings()
    settings["moves"] = {
        entry["key"] + "/" + generation + "/" + side: "phone" for side in ("left", "right")
    }
    dump(store.library.path, settings)
    state = store.snapshot()
    changed = Log(state["doc"])
    add(changed, "p-1", 500, manual="14", turns=1)
    store.apply(state, changed.export())
    assert store.snapshot()["doc"] == changed.export()
    info = store.library.list("test")["frames"][0]["pages"]
    assert info["left"]["number"] == "14" and info["right"]["book"] == "phone"


def test_previews_are_included_in_backup_and_released_with_last_leaf():
    log = phone()
    add(log, "f-phone", preview=uid() + ".png")
    assert len(files(log.export())) == 4
    add(log, "p-1", 10, trash=True)
    log.purge(20)
    assert len(files(log.export())) == 3
    add(log, "p-2", 30, trash=True)
    log.purge(40)
    assert not files(log.export())
