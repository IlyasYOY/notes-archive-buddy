"""Reproduce a sparse spread, a side grip and a partial document without using private photos."""

import cv2 as cv
import numpy as np
import pytest

from margin import vision
from margin.capture import Session
from margin.edges import corners
from margin.fixtures import paper, scene
from margin.metrics import metadata


def test_sparse_side_only_passes_when_other_page_is_sharp():
    left = paper(1)[0]
    blank = np.full_like(left, 244)
    result = vision.analyze(scene(left, blank, size=(960, 540)))
    assert result.reason is None
    assert result.metrics["sparseSide"] == "right"
    assert not result.marks["right"].any()
    assert result.marks["left"].any()
    assert vision.analyze(scene(blank, blank, size=(960, 540))).reason in {"blur", "edges"}


def test_grip_in_margin_and_hand_over_writing():
    frame = np.full((600, 900, 3), 245, np.uint8)
    frame[155:355, :67] = [102, 145, 205]
    assert vision.obstruction(frame) == "margin"
    frame[155:355, :380] = [102, 145, 205]
    assert vision.obstruction(frame) == "blocked"


@pytest.mark.parametrize(
    ("quad", "confidence"),
    [
        ([[0.1, 0.1], [0.9, 0.1], [0.9, 0.9], [0.1, 0.9]], 0.6),
        ([[0.1, 0.1], [0.9, 0.1], [0.9, 1.1], [0.1, 0.9]], 0.99),
        ([[0.1, 0.1], [0.2, 0.1], [0.2, 0.2], [0.1, 0.2]], 0.99),
        ([[0.1, 0.1], [0.2, 0.1], [0.2, 0.2]], 0.99),
    ],
)
def test_unreliable_document_is_ignored(quad, confidence):
    frame = np.zeros((540, 960, 3), np.uint8)
    assert corners({"quad": quad, "confidence": confidence}, frame, "spread") is None


def test_clipped_document_requires_valid_corners(monkeypatch, tmp_path):
    frame = scene(paper(1)[0], paper(2)[0], size=(960, 540))
    monkeypatch.setattr(vision, "detect", lambda _: None)
    reply = {"quad": [[0.12, 0], [0.88, 0], [0.88, 0.94], [0.12, 0.94]], "confidence": 0.99}
    session = Session(tmp_path, fallback=lambda image, mode: corners(reply, image, mode))
    for t in [0, 0.35, 0.7]:
        assert session.feed(frame, t=t)["status"] == "clipped"
    assert not session.items
    result = session.feed(frame, t=0.9, action="manual")
    assert result["status"] == "clipped" and not result["item"]
    quad = np.array([[120, 24], [840, 24], [840, 514], [120, 514]], dtype=np.float32)
    result = session.feed(frame, t=0.95, action="manual", quad=quad)
    assert result["item"]["quality"]["geometry"] == "manual"
    assert session.finish(1)["pages"] == 2


def test_generated_draft_cannot_populate_fields():
    assert metadata({"text": "15.08.2020\n42", "generated": True}) == {
        "dates": [],
        "pageNumber": None,
        "topicCandidate": None,
        "notebook": None,
    }


@pytest.mark.parametrize("label", [True, False])
def test_auto_dark_cover_needs_visible_sharp_edges(tmp_path, label):
    frame = np.full((800, 1100, 3), 220, np.uint8)
    frame[65:735, 310:790] = [79, 63, 49]
    if label:
        frame[245:335, 450:650] = 225
        cv.putText(frame, "Notes", (470, 300), cv.FONT_HERSHEY_SIMPLEX, 1, (25, 25, 25), 2)
    session = Session(tmp_path)
    for i, invalid in enumerate((frame[:, 350:750], cv.GaussianBlur(frame, (41, 41), 6))):
        for t in (0, 0.4, 0.8):
            assert not session.feed(invalid, t=i + t, mode="auto")["item"]
    assert not session.items and not list(session.path.glob("*/original.*"))
    for t in (2, 2.4, 2.8):
        result = session.feed(frame, t=t, mode="auto")
    assert result["item"]["mode"] == "single"
    assert (session.path / "001" / "single-scan.png").exists()
    assert session.finish(3)["pages"] == 1


def test_deskew_keeps_all_margins():
    page = np.full((670, 480, 3), 250, np.uint8)
    for y in range(80, 600, 40):
        cv.line(page, (35, y), (440, y + 20), (30, 30, 30), 2)
    fixed = vision.deskew(page)
    assert fixed.shape[0] > 670 and fixed.shape[1] > 480
    assert np.count_nonzero(fixed[:, :, 0] < 100, axis=1).max() > 300
