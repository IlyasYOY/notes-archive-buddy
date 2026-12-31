"""Mac ink/occlusion helpers retained from the old camera gate."""

import cv2 as cv
import numpy as np

from margin.mac_scan import changed_entries, obstructed, repeated, signature


def page():
    image = np.full((640, 480), 220, np.uint8)
    for y in range(80, 480, 35):
        cv.putText(image, f"Notes {y}", (40, y), cv.FONT_HERSHEY_SIMPLEX, 0.8, 40, 2)
    return image


def test_same_repeated_after_rotations_and_long_series():
    ink = signature(page())
    assert not repeated([], ink)
    for k in range(4):
        assert repeated([ink], np.rot90(ink, k))
    other = np.zeros_like(ink)
    assert repeated([ink] + [other] * 70, ink)


def test_different_entries_in_shared_template_are_not_duplicates():
    first = page()
    second = first.copy()
    for y in [220, 270]:
        cv.putText(second, "Done", (280, y), cv.FONT_HERSHEY_SIMPLEX, 0.8, 30, 2)
    a, b = signature(first), signature(second)
    assert changed_entries(a, b, 0, 0)
    assert not repeated([a], b)


def test_edge_obscuration_is_rejected():
    first = page()
    assert not obstructed(first)
    cv.rectangle(first, (200, 400), (270, 639), 70, -1)
    assert obstructed(first)
