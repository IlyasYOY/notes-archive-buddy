"""Independent synthetic checks for the POC 0.6 Mac path (no physical camera)."""

import base64
from contextlib import closing
from pathlib import Path

import cv2 as cv
import numpy as np
import pytest

from margin import mac_models, mac_single
from margin.files import MODELS
from margin.fixtures import paper, scene
from margin.studio import Conflict
from margin.vision import decode_camera, encode, fit
from scripts.mac_engine import MacEngine

HAS_MODEL = (MODELS / "page" / mac_models.MODEL_FILE).is_file()
model_test = pytest.mark.skipif(not HAS_MODEL, reason="Run make models-page-mac")


def capture(index, **kwargs):
    return encode(scene(paper(index)[0], size=(1500, 1000), **kwargs), ".jpg", 94)


@model_test
def test_single_page_fresh_then_full_resolution(tmp_path):
    with closing(MacEngine(tmp_path)) as engine:
        engine.request("start", {})
        raw = capture(5)
        for now in (0, 160, 320):
            report = engine.request("frame", {"timeMs": now}, raw)
        assert report["status"] == "confirming" and report["pages"] == 0
        # Same sensor timestamp must never satisfy confirmation.
        report = engine.request("frame", {"timeMs": 320}, raw)
        assert report["status"] != "processing"
        for now in (480, 640, 800):
            report = engine.request("frame", {"timeMs": now}, raw)
        if report["status"] != "processing":
            report = engine.request("frame", {"timeMs": 960}, raw)
        assert report["status"] == "processing"
        result = engine.request("commit-frame", {})
        assert result["pages"] == 1 and result["captures"] == 1
        item = result["item"]
        assert item["mode"] == "single" and list(item["pages"]) == ["single"]
        assert Path(engine.studio.current.path, item["id"], item["original"]).read_bytes() == raw
        assert engine.request("frame", {"timeMs": 2500}, raw)["status"] == "duplicate"
        engine.request("end", {})
        assert engine.gate is None and engine.camera_generation is None


@model_test
def test_newer_confirmation_uses_fixed_geometry_not_global_search(monkeypatch):
    raw = capture(5)
    image = decode_camera(raw)
    gate = mac_single.SingleGate()
    for now in (0, 820, 1640):
        result = gate.inspect(image, now, raw)
    assert result["status"] == "confirming" and gate.pending is None
    # Even when each initial search is slow, a newer fixed-quad proof can
    # finish promptly. It requires original-pixel physical edges + strict ink.
    with monkeypatch.context() as scoped:

        def no_global_search(*args, **kwargs):
            raise AssertionError("Confirmation must not re-run the global detector")

        scoped.setattr(mac_single, "candidates", no_global_search)
        assert gate.inspect(image, 2460, raw)["status"] == "processing"
    assert gate.verify(gate.pending) is not None
    gate = mac_single.SingleGate()
    for now in (0, 820, 1640):
        gate.inspect(image, now, raw)
    different = capture(7)
    assert gate.inspect(decode_camera(different), 2460, different)["status"] != "processing"
    assert gate.pending is None


@model_test
def test_manual_review_retry_and_no_archive_until_save(tmp_path):
    with closing(MacEngine(tmp_path)) as engine:
        engine.request("start", {})
        a, b = capture(6), capture(9)
        for now in (0, 160, 320, 480):
            assert engine.request("frame", {"timeMs": now, "automatic": False}, a)["pages"] == 0
        report = engine.request("frame", {"timeMs": 640, "manual": True, "automatic": False}, a)
        assert report["status"] == "review" and report["reviewImage"]
        assert report["pages"] == 0 and not engine.studio.current.items
        engine.request("discard-frame", {})
        assert engine.gate.pending is None
        report = engine.request("frame", {"timeMs": 800, "manual": True}, b)
        assert report["status"] == "review" and report["reviewImage"]
        result = engine.request("commit-frame", {})
        assert result["pages"] == 1
        folder = Path(engine.studio.current.path, result["item"]["id"])
        saved = cv.imread(str(folder / "single-scan.png"))
        assert base64.b64decode(report["reviewImage"]) == encode(fit(saved, 720), ".jpg", 92)
        assert (
            Path(engine.studio.current.path, result["item"]["id"], "original.jpg").read_bytes() == b
        )


@model_test
def test_spread_and_partial_and_motion_are_not_automatic(tmp_path):
    a, b = capture(4), capture(5)
    image = decode_camera(a)
    spread = scene(paper(4)[0], paper(5)[0], size=(1500, 1000))
    partial = decode_camera(capture(4, partial=True))
    for bad in (spread, partial, np.full_like(image, 180)):
        assert mac_single.candidates(bad, True).q is None
    gate = mac_single.SingleGate()
    for now in (0, 160, 320):
        result = gate.inspect(image, now, a)
    assert result["status"] == "confirming"
    result = gate.inspect(decode_camera(b), 480, b)
    assert result["status"] != "processing" and gate.pending is None
    for now in (640, 800):
        gate.inspect(decode_camera(b), now, b)
    result = gate.inspect(decode_camera(b), 2100, b)
    assert result["status"] != "processing"
    with closing(MacEngine(tmp_path)) as engine:
        engine.request("start", {})
        report = engine.request("frame", {"timeMs": 0, "manual": True}, encode(spread, ".jpg"))
        assert report["status"] == "manual-review" and not engine.studio.current.items


def test_geometry_and_independent_edges_do_not_invent_printed_box():
    img = np.full((800, 700, 3), 220, np.uint8)
    q = np.float32([[180, 90], [520, 90], [520, 710], [180, 710]])
    cv.polylines(img, [q.astype(np.int32)], True, (40, 40, 40), 3)
    assert not mac_single.enough(mac_single.evidence(img, q))
    img[:] = (50, 50, 50)
    cv.fillConvexPoly(img, q.astype(np.int32), (220, 220, 220))
    assert mac_single.enough(mac_single.evidence(img, q), True)


@model_test
def test_4k_low_contrast_and_original_resolution():
    image = scene(paper(8)[0], size=(3840, 2160))
    background = (image == [48, 69, 79]).all(axis=2)
    image[background] = 236
    raw = encode(image, ".jpg", 93)
    full = decode_camera(raw)
    reading = mac_single.candidates(full, True)
    assert reading.q is not None
    reading.raw = raw
    original, q = mac_single.SingleGate().verify(reading)
    assert original.shape == (2160, 3840, 3)
    assert np.linalg.norm(q - reading.q, axis=1).max() < 24
    assert q[:, 0].min() > 1100 and q[:, 0].max() < 2700


@model_test
def test_light_spread_without_visible_fold_is_not_one_page():
    unfolded = np.hstack((paper(3)[0], paper(7)[0]))
    image = scene(unfolded, size=(1500, 1000))
    assert mac_single.candidates(image, True).q is None


def test_ink_identity_rejects_changed_text_despite_static_page():
    a = cv.resize(cv.cvtColor(paper(3)[0], cv.COLOR_BGR2GRAY), (240, 320))
    b = cv.resize(cv.cvtColor(paper(7)[0], cv.COLOR_BGR2GRAY), (240, 320))
    assert mac_single.identity_agrees(a, a, True)
    assert not mac_single.identity_agrees(a, b, True)


@model_test
def test_clock_discontinuity_and_ui_generation_invalidate_confirmation(tmp_path):
    with closing(MacEngine(tmp_path)) as engine:
        engine.request("start", {})
        raw = capture(2)
        for now in (0, 160, 320):
            report = engine.request("frame", {"timeMs": now, "generation": 1}, raw)
        assert report["status"] == "confirming"
        report = engine.request("frame", {"timeMs": 480, "generation": 2}, raw)
        assert report["status"] == "hold" and report["progress"] == 0
        for now in (640, 800):
            report = engine.request("frame", {"timeMs": now, "generation": 2}, raw)
        assert report["status"] == "confirming"
        report = engine.request("frame", {"timeMs": 960, "generation": 2, "continuous": False}, raw)
        assert report["status"] == "hold" and report["progress"] == 0
        assert not engine.studio.current.items


@model_test
@pytest.mark.parametrize("k", range(4))
def test_physically_rotated_single_and_spread_same_landscape_viewport(k):
    leaf = np.ascontiguousarray(np.rot90(paper(6)[0], k))
    raw = encode(scene(leaf, size=(1500, 1000)), ".jpg", 94)
    image = decode_camera(raw)
    result = mac_single.candidates(image, True)
    assert result.q is not None, (k, result.status)
    result.raw = raw
    original, q = mac_single.SingleGate().verify(result)
    assert original.shape == image.shape and cv.contourArea(q) > 1500 * 1000 * 0.26
    joined = np.hstack((paper(6)[0], paper(11)[0]))
    # Both physical seam and virtually invisible fold must abstain.
    for crease in (False, True):
        spread = joined.copy()
        if crease:
            middle = spread.shape[1] // 2
            for x in range(-16, 17):
                spread[:, middle + x] = (
                    spread[:, middle + x] * (0.62 + 0.38 * abs(x) / 16)
                ).astype(np.uint8)
        scene_view = scene(np.ascontiguousarray(np.rot90(spread, k)), size=(1500, 1000))
        assert mac_single.candidates(scene_view, True).q is None, (k, crease)


def test_mac_model_normal_path_never_downloads_missing_model(tmp_path, monkeypatch):
    monkeypatch.setattr(mac_models, "MODELS", tmp_path)
    monkeypatch.setattr(
        mac_models.urllib.request, "urlopen", lambda *a, **k: pytest.fail("Unexpected network")
    )
    with pytest.raises(FileNotFoundError):
        mac_models.verified_page_model()


@model_test
def test_manual_can_start_without_live_outline(tmp_path):
    with closing(MacEngine(tmp_path)) as engine:
        engine.request("start", {})
        result = engine.request(
            "frame", {"timeMs": 10, "manual": True, "automatic": False}, capture(10)
        )
        assert result["status"] == "review" and result["reviewImage"] and result["captures"] == 0
        engine.request("discard-frame", {})
        assert engine.gate.pending is None


def test_fresh_ink_rejects_small_changes_in_same_template():
    page = np.full((420, 320), 235, np.uint8)
    for y in range(50, 360, 31):
        cv.putText(page, f"Notes {y}", (35, y), cv.FONT_HERSHEY_SIMPLEX, 0.55, 45, 1)
    next_page = page.copy()
    for y in (143, 236):
        cv.putText(next_page, "Done", (170, y), cv.FONT_HERSHEY_SIMPLEX, 0.60, 45, 2)
    assert mac_single.compatible(page, page, True)
    assert not mac_single.compatible(page, next_page, True)


@model_test
def test_camera_rejects_explicit_spread_mode_and_has_no_alternate_commit(tmp_path, monkeypatch):
    with closing(MacEngine(tmp_path)) as engine:
        raw = capture(5)
        with pytest.raises(ValueError):
            engine.request("start", {"format": "spread"})
        assert engine.gate is None and engine.studio.current is None
        engine.request("start", {})
        with pytest.raises(ValueError):
            engine.request("frame", {"timeMs": 0, "format": "spread"}, raw)
        for t in (0, 160, 320, 480):
            reading = engine.request("frame", {"timeMs": t}, raw)
        assert reading["status"] == "processing" and reading["pages"] == 0
        with monkeypatch.context() as scoped:
            scoped.setattr(mac_single.SingleGate, "verify", lambda *args: None)
            assert engine.request("commit-frame", {})["status"] == "edges"
        with pytest.raises(Conflict):
            engine.request("commit-frame", {})
        assert not engine.studio.current.items
        for t in (640, 800, 960, 1120):
            reading = engine.request("frame", {"timeMs": t}, raw)
        assert reading["status"] == "processing"
        assert engine.request("commit-frame", {})["pages"] == 1
        assert engine.request("end", {})["captures"] == 1
        with pytest.raises(Conflict):
            engine.request("frame", {"timeMs": 1300}, raw)


@model_test
def test_camera_fallback_is_single_only_after_rotation_and_legacy_import_still_explicit(tmp_path):
    raw = encode(scene(paper(2)[0], paper(3)[0], size=(1500, 1000)), ".jpg", 94)
    corners = [[0, 0], [1, 0], [1, 1], [0, 1]]
    with closing(MacEngine(tmp_path)) as engine:
        engine.request("start", {})
        for t in (0, 160, 320, 480):
            report = engine.request("frame", {"timeMs": t}, raw)
            assert report["status"] != "processing" and report["pages"] == 0
        report = engine.request("frame", {"timeMs": 640, "manual": True}, raw)
        assert report["status"] == "manual-review" and report["pages"] == 0
        assert engine.request("end", {})["captures"] == 0
        draft = engine.request("photo", {"singleOnly": True}, raw)
        assert draft["mode"] == "single" and draft["singleOnly"] and draft["corners"] is None
        # No route can reopen the same pending camera draft as a spread.
        with pytest.raises(Conflict):
            engine.request("start", {})
        for mode in ("auto", "spread"):
            with pytest.raises(ValueError):
                engine.request(
                    "prepare", {"photo": draft["photo"], "mode": mode, "corners": corners}
                )
        rotated = engine.request("photo", {"rotation": 90}, raw)
        assert rotated["singleOnly"] and rotated["mode"] == "single" and rotated["corners"] is None
        with pytest.raises(ValueError):
            engine.request(
                "prepare", {"photo": rotated["photo"], "mode": "spread", "corners": corners}
            )
        rotated = engine.request("photo", {"rotation": 0}, raw)
        result = engine.request(
            "prepare", {"photo": rotated["photo"], "mode": "single", "corners": corners}
        )
        assert result["pages"] == 1 and result["item"]["mode"] == "single"
        frame = result["item"]
        path = Path(tmp_path, result["id"], frame["id"], "source.jpg")
        assert path.read_bytes() == raw
        assert engine.single_photo_token is None
        legacy = engine.request("photo", {}, raw)
        assert not legacy.get("singleOnly")
        saved = engine.request(
            "prepare", {"photo": legacy["photo"], "mode": "spread", "corners": legacy["corners"]}
        )
        assert saved["item"]["mode"] == "spread" and len(saved["item"]["pages"]) == 2
