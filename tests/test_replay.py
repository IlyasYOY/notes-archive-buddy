"""Non-uniform timestamps, rotation and camera preview fallback checks."""

import cv2 as cv
import numpy as np
import pytest

from margin import __main__ as cli
from margin import files
from margin.capture import Session, replay
from margin.files import dump, load
from margin.fixtures import paper, scene


def test_webm_timestamps_and_recorded_orientation(tmp_path, monkeypatch):
    path = tmp_path / "test.webm"
    path.touch()
    values = iter([0, 48, 185, 359, 567, 880, 904])
    rotated = cv.rotate(scene(paper(0)[0], size=(960, 540)), cv.ROTATE_90_CLOCKWISE)

    class Video:
        def isOpened(self):
            return True

        def get(self, prop):
            return 1000 if prop == cv.CAP_PROP_FPS else self.t

        def grab(self):
            self.t = next(values, None)
            return self.t is not None

        def retrieve(self):
            return True, rotated

        def release(self):
            self.closed = True

    fake = Video()
    dump(
        tmp_path / "session.json",
        {"clipSettings": {path.name: {"mode": "single", "rotation": 270}}},
    )
    monkeypatch.setattr(cv, "VideoCapture", lambda path: fake)
    session = replay(path, base=tmp_path / "out")
    assert fake.closed
    assert session.closed
    assert session.settings["rotation"] == 270
    assert session.settings["timing"] == "timestamps"
    assert session.summary()["pages"] == 1
    assert session.items[0]["size"] == [960, 540]
    assert session.items[0]["mode"] == "single"
    assert session.items[0]["rotation"] == 270


def test_explicit_session_ignores_legacy_original_only(tmp_path, monkeypatch):
    monkeypatch.setattr(files, "VAR", tmp_path)
    monkeypatch.setattr(cli, "VAR", tmp_path)
    s = Session(tmp_path / "sessions")
    untouched = np.full((640, 900, 3), 110, np.uint8)
    s.feed(untouched, action="manual")
    with pytest.raises(ValueError, match="Заверши"):
        cli.session_images(s.path)
    s.finish()
    manifest = load(s.path / "session.json")
    manifest["items"] = [dict(id="001", mode="single", pages={}, original="original.jpg")]
    dump(s.path / "session.json", manifest)
    with pytest.raises(ValueError, match="нет страниц"):
        cli.session_images(s.path)


def test_reject_invalid_rotation_before_decode(tmp_path):
    f = tmp_path / "video.mp4"
    f.touch()
    with pytest.raises(ValueError, match="положение"):
        replay(f, rotation=45, base=tmp_path)
