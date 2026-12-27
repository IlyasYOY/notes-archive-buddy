"""Repeat Android ScannerTest scenarios without a camera or real documents."""

import cv2 as cv
import numpy as np
import pytest

from margin.mac_edges import intensity_range, outline, portions, seam
from margin.mac_scan import ScanGate, scale


def frame(x=70, ink=40, paper=220, background=50):
    image = np.full((640, 480), background, np.uint8)
    cv.rectangle(image, (x, 50), (x + 340, 580), paper, -1)
    for y in range(80, 480, 29):
        cv.putText(image, f"Notes {y}", (x + 30, y), cv.FONT_HERSHEY_SIMPLEX, 0.7, ink, 2)
    return image


def inspect(gate, image, ms):
    return gate.inspect(scale(image), ms)


def test_follow_only_the_last_measurement():
    gate = ScanGate()
    first = frame()
    shifted = frame(76)
    missing = shifted.copy()
    cv.rectangle(missing, (0, 50), (80, 580), 220, -1)
    initial = inspect(gate, first, 0)
    assert inspect(gate, first, 160)["progress"] == 0.5
    predicted = inspect(gate, missing, 320)
    assert predicted["status"] == "tracking"
    assert (predicted["outline"][0][0] - initial["outline"][0][0]) * 480 == pytest.approx(6, abs=2)
    assert predicted["progress"] == 0.5
    assert gate.pending is None
    assert inspect(gate, shifted, 480)["progress"] == 0.5
    assert inspect(gate, shifted, 640)["status"] == "processing"
    assert gate.pending is not None
    inspect(gate, first, 800)
    assert inspect(gate, missing, 960)["status"] == "tracking"
    assert inspect(gate, missing, 1240)["outline"] is None
    assert inspect(gate, first, 1400)["progress"] == 0


@pytest.mark.parametrize("light", [38, 220])
def test_light_and_shade(light):
    gate = ScanGate()
    for i in range(3):
        page = frame(70 + i * 2, light // 2, light, light // 3)
        if light < 50:
            page = cv.GaussianBlur(page, (5, 5), 1.1)
        state = inspect(gate, page, i * 170)
        assert state["status"] == ("processing" if i == 2 else "hold")


def test_exposure_and_background():
    for change in (frame(73, 40, 220, 95), frame(68, 32, 176, 40)):
        for k in (0, 1):
            gate = ScanGate()
            a, b = np.rot90(frame(), k), np.rot90(change, k)
            inspect(gate, a, 0)
            assert inspect(gate, b, 160)["progress"] == 0.5
            assert inspect(gate, a, 320)["status"] == "processing"
            gate.saved.append(gate.pending.ink)
            assert inspect(gate, b, 2000)["status"] == "duplicate"


def test_changed_page_after_dimmed_dropout():
    gate = ScanGate()
    dim = frame(68, 32, 176, 40)
    cv.rectangle(dim, (0, 50), (80, 580), 176, -1)
    other = frame(ink=220)
    for y in range(103, 515, 33):
        cv.putText(other, f"Tasks {y}", (215, y), cv.FONT_HERSHEY_SIMPLEX, 0.7, 40, 2)
    inspect(gate, frame(), 0)
    inspect(gate, frame(), 160)
    assert inspect(gate, dim, 320)["status"] == "tracking"
    assert inspect(gate, other, 480)["progress"] == 0
    assert inspect(gate, other, 640)["progress"] == 0.5
    assert inspect(gate, other, 800)["status"] == "processing"


def test_reset_movement_expiry_and_three_measurements():
    gate = ScanGate()
    start = frame()
    moved = frame(10)
    inspect(gate, start, 100)
    assert inspect(gate, start, 260)["progress"] == 0.5
    assert inspect(gate, moved, 420)["progress"] == 0
    assert inspect(gate, moved, 1100)["progress"] == 0
    assert inspect(gate, np.zeros_like(start), 1260)["status"] == "dark"
    assert inspect(gate, start, 1420)["progress"] == 0
    assert inspect(gate, start, 1750)["progress"] == 0.95
    assert inspect(gate, start, 1920)["status"] == "processing"
    assert inspect(gate, start, 2080)["status"] == "hold"
    assert inspect(gate, np.rot90(start), 2240)["progress"] == 0


def test_missing_edges_obstruction_blur_and_printed_box():
    cropped = frame(-60)
    blocked = frame()
    cv.rectangle(blocked, (200, 400), (270, 598), 70, -1)
    blurred = cv.GaussianBlur(frame(), (31, 31), 7)
    box = np.full_like(cropped, 224)
    cv.rectangle(box, (66, 88), (414, 556), 45, 4)
    assert outline(box, intensity_range(box)) is None
    for page, status in [
        (cropped, "left"),
        (blocked, "blocked"),
        (blurred, "blur"),
        (np.full_like(box, 70), "contrast"),
    ]:
        gate = ScanGate()
        assert inspect(gate, page, 0)["status"] == status
        for i in range(6):
            assert (
                inspect(gate, page if i % 2 else frame(), 170 * (i + 1))["status"] != "processing"
            )


def test_different_entries_in_same_template():
    first = frame()
    second = first.copy()
    for y in [220, 270]:
        cv.putText(second, "Done", (260, y), cv.FONT_HERSHEY_SIMPLEX, 0.7, 30, 2)
    for a, b in [(first, second), (second, first)]:
        gate = ScanGate()
        for ms in (0, 160, 320):
            inspect(gate, a, ms)
        gate.saved.append(gate.pending.ink)
        for k in range(4):
            assert inspect(gate, np.rot90(a, k), 2000 + 160 * k)["status"] == "duplicate"
        assert inspect(gate, b, 3000)["status"] == "hold"


def test_page_at_margin_needs_fold():
    page = np.full((540, 720), 50, np.uint8)
    cv.rectangle(page, (70, 85), (630, 539), 220, -1)
    assert outline(page, intensity_range(page)) is None
    cv.line(page, (70, 425), (630, 445), 125, 6)
    q = outline(page, intensity_range(page))
    assert q[2:, 1] == pytest.approx([445, 425], abs=18)


def test_visible_single_leaf_all_orientations():
    page = np.full((800, 600), 190, np.uint8)
    cv.fillPoly(page, [np.int32([[0, 120], [145, 135], [520, 65], [565, 640], [0, 700]])], 222)
    for y in range(180, 620, 36):
        cv.putText(page, "Handwriting", (199, y), cv.FONT_HERSHEY_SIMPLEX, 0.86, 62, 2)
    cv.ellipse(page, (315, 680), (30, 47), -16, 0, 360, 108, -1)
    for mirror in (page, cv.flip(page, 1)):
        for k in range(4):
            result = inspect(ScanGate(), np.rot90(mirror, k), 0)
            assert result["status"] == "hold"
    assert outline(mirror[:, 100:], intensity_range(mirror[:, 100:])) is None


def test_landscape_needs_persistent_shadow():
    sheet = np.full((480, 680, 3), 210, np.uint8)
    assert list(portions(sheet, seam(sheet))) == ["single"]
    cv.rectangle(sheet, (80, 110), (340, 370), (20,) * 3, 4)
    assert seam(sheet) is None
    sheet.fill(210)
    cv.line(sheet, (325, 0), (351, 479), (206,) * 3, 12)
    assert seam(sheet) is None
    cv.line(sheet, (325, 0), (351, 479), (155,) * 3, 12)
    fold = seam(sheet)
    assert fold == pytest.approx((325, 351), abs=7)
    assert list(portions(sheet, fold)) == ["left", "right"]


def test_best_measured_frame_keeps_its_own_corners():
    gate = ScanGate()
    first = cv.GaussianBlur(frame(), (3, 3), 0.6)
    mid = frame(73)
    last = cv.GaussianBlur(frame(76), (3, 3), 0.6)
    gate.inspect(scale(first), 0, b"first")
    sharp = gate.inspect(scale(mid), 160, b"sharp")
    assert gate.inspect(scale(last), 320, b"last")["status"] == "processing"
    assert gate.pending.raw == b"sharp"
    assert gate.pending.time_ms == 160
    assert gate.pending.corners.round(6).tolist() == sharp["outline"]


def test_earlier_capture_in_long_series_is_still_a_duplicate():
    gate = ScanGate()
    inspect(gate, frame(), 0)
    earlier = gate.best.ink
    gate.saved = [earlier] + [np.zeros_like(earlier)] * 70
    assert inspect(gate, frame(), 160)["status"] == "duplicate"
