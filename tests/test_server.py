import json

import numpy as np
import pytest

from margin.fixtures import paper, scene
from margin.server import Conflict, Studio, manual_corners
from margin.vision import encode


def test_lease_and_controlled_access(tmp_path):
    s = Studio(tmp_path)

    def send(client, path, params=None):
        return s.handle("/api/" + path, client, {}, json.dumps(params or {}).encode())

    a = "studio-a"
    b = "studio-b"
    send(a, "reserve")
    with pytest.raises(Conflict):
        send(b, "reserve")
    start = send(a, "start", {"deviceId": "should-stay-private", "width": 1280})
    assert s.current.settings == {"width": 1280}
    raw = encode(scene(paper(0)[0], paper(1)[0], size=(960, 540)), ".jpg")
    s.current.hold = 0.001
    for _ in range(3):
        output = s.handle("/api/frame", a, {"X-Mode": "cover", "X-Action": "manual"}, raw)
    assert output["item"]["mode"] == "spread"
    assert output["pages"] == 2
    image = {"session": start["id"], "view": "original", "id": output["item"]["id"]}
    assert send(a, "image", image) == raw
    for bad in [
        dict(image, id="../001"),
        dict(image, view="../../AGENTS.md"),
        dict(image, session="x"),
    ]:
        with pytest.raises(ValueError):
            send(a, "image", bad)
    with pytest.raises(ValueError):
        send(b, "image", image)
    assert send(a, "end")["captures"] == 1
    assert send(a, "image", image) == raw
    assert s.current is None
    send(b, "reserve")
    send(b, "end")
    assert s.owner is None


def test_invalid_input_and_camera_release(tmp_path):
    state = Studio(tmp_path)
    state.handle("/api/reserve", "one", {}, b"")
    state.handle("/api/start", "one", {}, b"{}")
    for url, data in (("/api/not-implemented", b"{}"), ("/api/clip", b"0000ftyp")):
        with pytest.raises(ValueError):
            state.handle(url, "one", {}, data)
    state.end()
    assert state.owner is None


def test_manual_corners_need_area_and_four_points():
    frame = np.ones((600, 900, 3), np.uint8)
    with pytest.raises(ValueError):
        manual_corners("[[0,0],[1,1]]", frame)
    with pytest.raises(ValueError):
        manual_corners("[[0,0],[1,1],[0.8,0.8],[0,0]]", frame)
    valid = manual_corners("[[.1,.1],[.9,.9],[.9,.1],[.1,.9]]".replace(".", "0."), frame)
    assert valid.shape == (4, 2)
    assert valid[0, 0] < valid[2, 0] and valid[0, 1] < valid[2, 1]
