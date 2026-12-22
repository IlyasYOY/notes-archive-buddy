"""Reproduce a sparse spread, a side grip and a partial document without using private photos."""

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
