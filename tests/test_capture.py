"""Replay, rejection cases, immutable originals and corrections without a real camera."""

import hashlib
import io

import cv2 as cv
import numpy as np
import pytest
from PIL import Image

from margin.capture import Session, replay
from margin.files import load
from margin.fixtures import movie, paper, scene
from margin.vision import (
    analyze,
    archive_scan,
    center_fold,
    decode_camera,
    encode,
    normalize,
    split,
)


@pytest.fixture(scope="module")
def pages():
    return [paper(i)[0] for i in range(10)]


def shot(pages, i=0, **kwargs):
    return scene(*pages[2 * i : 2 * i + 2], size=(960, 540), **kwargs)


def test_repeated_turns(pages, tmp_path):
    source = movie(tmp_path, pages, size=(960, 540))
    session = replay(source, base=tmp_path / "out")
    assert session.closed
    assert session.summary()["captures"] == 5
    assert session.summary()["pages"] == 10
    assert len({f["sha256"] for f in session.items}) == 5
    assert [x["timestamp"] // 1 for x in session.items] == [0, 2, 5, 10, 12]
    assert {"duplicate", "blur", "hand", "hold", "saved"} <= {
        event["code"] for event in session.events
    }
    for item in session.items:
        base = session.path / item["id"]
        assert (base / item["original"]).is_file()
        full = cv.imread(str(base / "corrected.png"))
        left, right = [cv.imread(str(base / f"{name}.png")) for name in ("left", "right")]
        assert np.array_equal(archive_scan(np.hstack([left, right])), full)
        scans = [cv.imread(str(base / f"{name}-scan.png")) for name in ("left", "right")]
        assert np.array_equal(np.hstack(scans), full)
        assert 0.45 < left.shape[1] / full.shape[1] < 0.55
        assert (base / "left-light.png").is_file()
    assert load(session.path / "session.json")["closed"]


def test_motion_and_focus_restart_dwell(pages, tmp_path):
    s = Session(tmp_path)
    frame = shot(pages)
    assert s.feed(frame, t=0)["status"] == "moving"
    assert s.feed(frame, t=0.25)["status"] == "hold"
    assert s.feed(shot(pages, blur=5), t=0.47)["status"] == "blur"
    assert s.feed(frame, t=0.55)["status"] == "moving"
    assert s.feed(shot(pages, i=1), t=0.8)["status"] == "moving"
    assert s.feed(frame, t=1.7)["status"] == "moving"
    assert s.feed(frame, t=2)["status"] == "hold"
    assert s.feed(frame, t=2.35)["status"] == "saved"
    assert s.feed(shot(pages, jitter=1, light=0.83), t=3)["status"] == "duplicate"
    assert s.finish(3)["pages"] == 2
    with pytest.raises(ValueError):
        s.feed(frame)


@pytest.mark.parametrize(
    ("options", "reason"),
    [
        ({"hand": True}, "hand"),
        ({"blur": 5}, "blur"),
        ({"light": 0.2}, "dark"),
        ({"partial": True}, "partial"),
    ],
)
def test_bad_frames_do_not_save(options, reason, tmp_path, pages):
    frame = shot(pages, **options)
    s = Session(tmp_path)
    for t in (0, 0.35, 0.75):
        status = s.feed(frame, t=t)["status"]
        assert status in {reason, "edges"}
    assert s.finish(1)["captures"] == 0
    assert len(s.issues) == 1
    assert not list(s.path.glob("*/original.*"))


def test_preserve_exact_jpeg_and_retake(pages, tmp_path):
    s = Session(tmp_path)
    raw = encode(shot(pages), ".jpg")
    frame = decode_camera(raw)
    a = s.feed(frame, action="manual", raw=raw, t=0)["item"]
    original = s.path / a["id"] / a["original"]
    assert original.read_bytes() == raw
    assert a["sha256"] == hashlib.sha256(raw).hexdigest()
    assert s.feed(frame, action="manual", raw=raw, t=0.1)["status"] == "repeat"
    b = s.feed(shot(pages, i=1), action="manual", t=0.2)["item"]
    assert s.feed(frame, action="retake", raw=raw, t=0.3)["status"] == "repeat"
    c = s.feed(shot(pages, i=1, light=0.9), action="retake", t=0.5)["item"]
    assert c["replaces"] == b["id"] and b["superseded"] == c["id"]
    assert (s.path / b["id"] / b["original"]).is_file()
    assert s.finish(1)["pages"] == 4


def test_same_template_different_writing_and_backtrack(tmp_path, pages):
    s = Session(tmp_path)
    a = shot(pages)
    # Only one page changes, the other is byte-identical.
    b = scene(pages[0], pages[3], size=(960, 540))
    for t, current in enumerate([a, b, a]):
        for delta in [0, 0.35, 0.70]:
            result = s.feed(current, t=t + delta)
        assert result["status"] == ("saved" if t < 2 else "duplicate")
    assert len(s.active) == 2


def test_single_cover_and_rejected_manual_capture(tmp_path, pages):
    s = Session(tmp_path)
    page = scene(pages[0], size=(960, 540))
    a = s.feed(page, mode="cover", action="manual", t=0)["item"]
    assert not a["pages"] and a["mode"] == "cover"
    assert s.feed(page, mode="single", action="manual", t=0.5)["status"] == "repeat"
    second = scene(pages[1], size=(960, 540))
    b = s.feed(second, mode="single", action="manual", t=1)["item"]
    assert list(b["pages"]) == ["single"]
    blank = np.full((640, 900, 3), 90, np.uint8)
    assert s.feed(blank, t=1.3)["status"] == "edges"
    for action in ("manual", "retake"):
        result = s.feed(blank, action=action, mode="single", t=2)
        assert not result["item"] and result["status"] == "edges"
        assert s.active[-1] == b and not (s.path / "003").exists()
    assert (s.path / b["id"] / "single-scan.png").is_file()
    assert s.finish(3)["pages"] == 1


def test_failed_processing_leaves_no_partial_frame(tmp_path, pages, monkeypatch):
    s = Session(tmp_path)
    first = s.feed(shot(pages), action="manual")["item"]
    before = set(s.path.iterdir())

    def fail(_):
        raise OSError("scan failed")

    monkeypatch.setattr("margin.capture.archive_scan", fail)
    with pytest.raises(OSError, match="scan failed"):
        s.feed(shot(pages, 1), action="retake")
    assert set(s.path.iterdir()) == before
    assert s.active == [first] and "superseded" not in first


@pytest.mark.parametrize(
    ("width", "height", "reason"), [(140, 120, "small"), (360, 430, "partial")]
)
def test_manual_rejects_unusable_spread(tmp_path, pages, width, height, reason):
    s = Session(tmp_path)
    rect = np.array([[0, 0], [width, 0], [width, height], [0, height]], dtype=np.float32)
    result = s.feed(shot(pages), action="manual", quad=rect)
    assert result["status"] == reason and not result["item"]
    assert not s.items and not (s.path / "001").exists()


def test_manual_preview_never_autosaves(pages, tmp_path):
    s = Session(tmp_path)
    for t in (0, 1, 2):
        assert s.feed(shot(pages), t=t, action="preview")["status"] == "manual"
    assert s.finish(3)["captures"] == 0


def test_colour_is_preserved(pages):
    a = analyze(shot(pages))
    before = a.color.copy()
    gray = normalize(a.color)
    assert gray.ndim == 2
    assert np.array_equal(a.color, before)
    assert set(split(a.color, "spread")) == {"left", "right"}


def test_reject_unsupported_and_empty_files(tmp_path):
    out = io.BytesIO()
    Image.new("RGB", (320, 200)).save(out, format="PNG")
    with pytest.raises(ValueError):
        decode_camera(out.getvalue())
    with pytest.raises(ValueError):
        replay(tmp_path / "missing-video.avi", base=tmp_path)


def test_fold_tolerates_two_similarly_dark_bands():
    image = np.full((680, 920, 3), 198, np.uint8)
    # A photographed page margin is slightly darker than the actual crease.
    image[:, 424:434] = 160
    image[:, 457:464] = 162
    assert abs(center_fold(image) - 460) <= 3
    # Preserve a well-defined, truly off-centre fold.
    image[:, 457:464] = 198
    assert 424 <= center_fold(image) < 434
