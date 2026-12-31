"""Transient ink identity, duplicate and occlusion helpers for Mac capture."""

import cv2 as cv
import numpy as np


def obstructed(page):
    tiny = cv.resize(page, (64, 64), interpolation=cv.INTER_AREA).astype(np.int16)
    for side in (tiny, tiny.T):
        for edge in (side[1:16], side[-16:-1]):
            paper = np.minimum(edge[:, :44], edge[:, 20:])
            dark = cv.boxFilter(edge, -1, (7, 1), normalize=False)[:, 10:54]
            if ((dark < 7 * (paper - 50)).sum(0) >= 13).any():
                return True
    return False


def signature(page):
    small = cv.resize(page, (96, 96), interpolation=cv.INTER_AREA)
    ink = cv.subtract(cv.GaussianBlur(small, (9, 9), 2), small)
    return cv.threshold(ink, 6, 55, cv.THRESH_TOZERO)[1].clip(max=55)


def strokes(ink):
    return cv.GaussianBlur(ink[4:92, 4:92].copy(), (7, 7), 1.25)


def matches(reference, current, paused):
    original = strokes(reference)
    template = original[4:84, 4:84]
    if template.std() < 0.1:
        return not paused and cv.norm(original, current, cv.NORM_INF) <= 3
    scores = cv.matchTemplate(current, template, cv.TM_CCOEFF_NORMED)
    return scores.max() >= (0.8 if paused else 0.67)


def agreement(a, b, dx, dy):
    # Exclude the variable shadow at the spine. Compare blocks of 11x11
    # independently so that a shared journal template cannot hide new notes.
    left = a[4:92, 4:92].astype(np.float32)
    right = b[4 + dy : 92 + dy, 4 + dx : 92 + dx].astype(np.float32)
    left[:, 42:47] = right[:, 42:47] = 0

    def blocks(x):
        return x.reshape(8, 11, 8, 11).sum((1, 3))

    numerator = blocks(2 * left * right)
    energy = blocks(left * left + right * right)
    return np.divide(numerator, energy, out=np.full_like(energy, np.nan), where=energy >= 16000)


def changed_entries(a, b, x, y):
    blocks = agreement(a, b, x, y)
    aligned = np.count_nonzero(blocks > 0.92)
    changed = blocks < 0.65
    if aligned < 4 or changed.sum() < 2:
        return False
    for dx in (-1, 0, 1):
        for dy in (-1, 0, 1):
            changed &= ~(agreement(a, b, x + dx, y + dy) >= 0.65)
    return 2 <= changed.sum() <= aligned


def ink_vectors(images):
    batch = np.stack(images).astype(np.float32)
    batch[:, :, 42:47] = 0
    return batch.reshape(len(images), -1)


def repeated(saved, ink):
    if not saved:
        return False
    # Evaluate the 36 rotations/shifts once per frame, in bounded batches.
    # Only plausible matches need the more expensive local block comparison.
    variants = [
        (np.rot90(ink, k), dx, dy) for k in range(4) for dx in (-1, 0, 1) for dy in (-1, 0, 1)
    ]
    current = ink_vectors([b[4 + y : 92 + y, 4 + x : 92 + x] for b, x, y in variants])
    energy = (current * current).sum(1)
    smooth = strokes(ink)
    for end in range(len(saved), 0, -64):
        batch = saved[max(0, end - 64) : end][::-1]
        original = ink_vectors([a[4:92, 4:92] for a in batch])
        total = (original * original).sum(1)[:, None] + energy
        if total.min() < 3500:
            return True
        scores = (2 * (original @ current.T) / total).reshape(len(batch), 4, 9)
        for a, rotations in zip(batch, scores, strict=True):
            good = np.flatnonzero(rotations.max(1) > 0.66)
            if good.size:
                k = good[0]
                if not changed_entries(a, *variants[k * 9 + rotations[k].argmax()]):
                    return True
            elif matches(a, smooth, True):
                return True
    return False
