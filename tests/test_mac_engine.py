"""Native stdio contract. No real keys, personal files, camera, models or network."""

import base64
import hashlib
import io
import json
import threading
from contextlib import closing
from unittest.mock import Mock

import cv2 as cv
import numpy as np
import pytest

from margin import keychain, remote
from margin.fixtures import paper, scene
from margin.server import Conflict
from margin.vision import encode
from scripts.mac_engine import LENGTH, MacEngine, run, serve


@pytest.fixture(autouse=True)
def offline(monkeypatch):
    def unavailable(*args, **kwargs):
        pytest.fail("No external services in engine tests")

    monkeypatch.setattr(keychain, "_run", unavailable)
    monkeypatch.setattr(remote, "api_key", unavailable)
    monkeypatch.setattr(remote, "send", unavailable)


def packet(command, args=None, data=b"", size=None):
    raw = json.dumps(
        {"command": command, "args": args or {}, "size": len(data) if size is None else size}
    ).encode()
    return LENGTH.pack(len(raw)) + raw + data


def reply(stream):
    (size,) = LENGTH.unpack(stream.read(4))
    envelope = json.loads(stream.read(size))
    if envelope["size"]:
        return stream.read(envelope["size"])
    return envelope


@pytest.fixture(scope="module")
def photo():
    return encode(scene(paper(0)[0], paper(1)[0], size=(1500, 1000)), ".jpg")


def prepared(engine, photo):
    draft = engine.request("photo", {}, photo)
    assert not engine.request("library", {})["frames"]
    args = {"photo": draft["photo"], "corners": draft["corners"], "mode": "spread"}
    result = engine.request("prepare", args)
    assert set(result["thumbnails"]) == {"left", "right"}
    data = engine.request("library", {})
    frame = data["frames"][0]
    assert frame["captured"] > 0
    return {
        "id": frame["id"],
        "session": frame["session"],
        "access": data["access"],
        "revision": data["revision"],
        "view": "left-scan",
        "side": "left",
    }


@pytest.mark.parametrize(
    "invalid",
    [
        b"\x00\x00",
        LENGTH.pack(0),
        LENGTH.pack(3 << 20),
        packet("frame", size=13 << 20),
        packet("photo", size=33 << 20),
        packet("library", size=1),
        packet("photo", data=b"xx", size=10000),
        packet("library", size=True),
        LENGTH.pack(1) + b"[",
    ],
)
def test_malformed_frame_stops_protocol(invalid):
    engine = Mock()
    output = io.BytesIO()
    serve(engine, io.BytesIO(invalid + packet("library")), output)
    assert output.getvalue() == b""
    engine.request.assert_not_called()


def test_offline_probe_never_uses_keys_or_api(tmp_path):
    source = io.BytesIO(
        packet("recognize")
        + packet("key-status")
        + packet("settings", {"apiKey": "placeholder"})
        + packet("model/confirm")
        + packet("photo", data=b"invalid")
        + packet("library")
    )
    results = io.BytesIO()
    run(tmp_path, source, results, probe=True)
    stream = io.BytesIO(results.getvalue())
    for _ in range(5):
        assert reply(stream)["error"]
    assert reply(stream)["result"]["frames"] == []
    assert not (tmp_path / ".notebooks.json").exists()


def test_session_lock_and_orderly_eof(tmp_path, photo):
    with closing(MacEngine(tmp_path)) as engine:
        ref = prepared(engine, photo)
        stream = io.BytesIO()
        serve(
            engine,
            io.BytesIO(packet("image", dict(ref, view="original")) + packet("library")),
            stream,
        )
        stream.seek(0)
        assert reply(stream) == photo
        assert reply(stream)["result"]["frames"][0]["id"] == ref["id"]
    folder = tmp_path / ref["session"]
    assert json.loads((folder / "session.json").read_bytes())["closed"]

    class Reentry(io.BytesIO):
        def read(self, n):
            nested = io.BytesIO()
            run(tmp_path, io.BytesIO(packet("library")), nested)
            nested.seek(0)
            assert "другом экземпляре" in reply(nested)["error"]
            return super().read(n)

    run(tmp_path, Reentry(packet("library")), io.BytesIO())


def test_rotate_only_the_delivered_scan(tmp_path, photo):
    def decoded(data):
        return cv.imdecode(np.frombuffer(data, dtype=np.uint8), cv.IMREAD_COLOR)

    with closing(MacEngine(tmp_path)) as engine:
        ref = prepared(engine, photo)
        scan = engine.request("image", ref)
        sibling = engine.request("image", dict(ref, view="right-scan"))
        thumb = engine.request("image", dict(ref, view="left-thumb"))
        for i in range(1, 5):
            turn = dict(ref, turns=1, rotateScan=True)
            preview = engine.request("preview-layout", turn)
            result = engine.request("layout", dict(turn, digest=preview["digest"]))
            with pytest.raises(ValueError):
                engine.request("layout", dict(turn, digest=preview["digest"]))
            ref["version"] = result["version"]
            current = engine.request("image", ref)
            assert np.array_equal(decoded(current), np.rot90(decoded(scan), i))
            assert engine.request("image", dict(ref, view="right-scan")) == sibling
            assert engine.request("image", dict(ref, view="original")) == photo
        assert current == scan
        assert engine.request("image", dict(ref, view="left-thumb")) == thumb

    with closing(MacEngine(tmp_path)) as engine:
        data = engine.request("library", {})
        assert data["frames"][0]["version"] == ref["version"]
        assert engine.request("image", dict(ref, access=data["access"])) == scan


def test_async_request_bound_to_pixels_and_settings(tmp_path, photo, monkeypatch):
    calls = []
    release = threading.Event()

    def fake(body):
        calls.append(body)
        assert release.wait(timeout=10)
        return {
            "status": "completed",
            "output": [
                {
                    "type": "message",
                    "content": [{"type": "output_text", "text": "NAB|17|page\n# Пример"}],
                }
            ],
            "usage": {"input_tokens": 5000, "output_tokens": 1500},
        }

    monkeypatch.setattr(remote, "send", fake)
    with closing(MacEngine(tmp_path)) as engine:
        ref = prepared(engine, photo)
        scan = engine.request("image", ref)
        args = dict(ref, sha256=hashlib.sha256(scan).hexdigest())
        for wrong in (
            dict(args, sha256="123"),
            dict(args, revision=23),
            dict(args, fast=True),
            dict(args, version="stale"),
            dict(args, view="original"),
        ):
            with pytest.raises(ValueError):
                engine.request("recognize", wrong)
        assert not calls
        try:
            assert engine.request("recognize", args)["running"]
            assert engine.request("progress", {})["running"]
            assert engine.request("library", {})["frames"]
            with pytest.raises(Conflict):
                engine.request("pages", {})
            with pytest.raises(Conflict):
                engine.request("recognize", args)
        finally:
            release.set()
        engine.pending.result(timeout=10)
        assert engine.request("progress", {})["record"]["text"] == "# Пример"
        assert len(calls) == 1
        content = calls[0]["input"][0]["content"]
        assert len(content) == 1
        assert base64.b64decode(content[0]["image_url"].split(",")[1]) == scan
        assert engine.request("recognize", args)["record"]["reused"]
        with pytest.raises(ValueError, match="уже обработана"):
            engine.request("recognize", dict(args, batch=True))
        assert len(calls) == 1

    with closing(MacEngine(tmp_path)) as reopened:
        data = reopened.request("library", {})
        assert data["frames"][0]["pages"]["left"]["number"] == "17"
        assert data["frames"][0]["pages"]["right"]["status"] == "ready"
        assert data["access"] != ref["access"]
        assert reopened.request("history", dict(ref, access=data["access"]))["records"]
        assert len(calls) == 1


def test_no_sensitive_detail_in_unexpected_failures():
    engine = Mock()
    engine.request.side_effect = RuntimeError("private detail")
    output = io.BytesIO()
    serve(engine, io.BytesIO(packet("library")), output)
    assert b"private detail" not in output.getvalue()
    output.seek(0)
    assert reply(output)["error"]


def test_live_capture_requires_commit_and_verified_original(tmp_path, photo, monkeypatch):
    from margin.mac_scan import Shot

    with closing(MacEngine(tmp_path)) as engine:
        engine.request("start", {})
        for t in (0, 160, 320):
            reading = engine.request("frame", {"timeMs": t}, photo)
        assert reading["status"] == "processing" and not reading["pages"]
        assert not engine.studio.current.items
        # A mismatched full-size image must not consume a duplicate slot.
        with monkeypatch.context() as scoped:
            scoped.setattr(Shot, "verify", lambda self: None)
            assert engine.request("commit-frame", {})["status"] == "edges"
        with pytest.raises(Conflict):
            engine.request("commit-frame", {})
        for t in (480, 640, 800):
            reading = engine.request("frame", {"timeMs": t}, photo)
        assert reading["status"] == "processing"
        result = engine.request("commit-frame", {})
        assert result["status"] == "saved" and result["pages"] == 2
        assert engine.request("frame", {"timeMs": 2500}, photo)["status"] == "duplicate"
        assert engine.request("end", {})["captures"] == 1
        with pytest.raises(Conflict):
            engine.request("frame", {"timeMs": 2700}, photo)
