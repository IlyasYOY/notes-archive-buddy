"""No credentials, network, real camera or private sessions in these tests."""

import base64
import hashlib
import io
import json
import subprocess
import sys
from types import SimpleNamespace
from unittest.mock import Mock

import numpy as np
import pytest
from PIL import Image, PngImagePlugin

from margin import remote
from margin.files import dump, load
from margin.fixtures import paper, scene
from margin.orientation import consensus
from margin.photos import PendingPhoto, decode_photo
from margin.studio import Conflict, Studio
from margin.vision import encode

ASTRA = "gpt-6.3-astra"
SOL = "gpt-6.2-sol"
LUNA = "gpt-6-luna"
FULL = [[0, 0], [1, 0], [1, 1], [0, 1]]


def answer(text="План\n□ [встреча?] · […]", status="completed"):
    return {
        "status": status,
        "output": [
            {"type": "reasoning", "summary": []},
            {"type": "message", "content": [{"type": "output_text", "text": text}]},
        ],
        "usage": {
            "input_tokens": 5000,
            "input_tokens_details": {"cached_tokens": 1000},
            "output_tokens": 1500,
        },
    }


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


@pytest.fixture(autouse=True)
def isolate(monkeypatch):
    monkeypatch.setattr(remote.http.client, "HTTPSConnection", Mock(side_effect=AssertionError))
    # No real Keychain access even on an accidental confirmation. HEIC tests still use sips.
    run = subprocess.run

    def safe_run(args, *a, **kwargs):
        assert args[0] == "/usr/bin/sips"
        return run(args, *a, **kwargs)

    monkeypatch.setattr(subprocess, "run", safe_run)


@pytest.fixture(scope="module")
def raw():
    return encode(scene(paper(0)[0], paper(1)[0], size=(1200, 800)), ".jpg")


@pytest.fixture
def lab(tmp_path, monkeypatch):
    studio = Studio(tmp_path)
    studio.finder.enabled = False
    send = Mock(return_value=answer())
    monkeypatch.setattr(remote, "send", send)

    def post(route, data=None, client="one", **headers):
        body = data if isinstance(data, bytes) else json.dumps(data or {}).encode()
        return studio.handle("/api/" + route, client, headers, body)

    return SimpleNamespace(studio=studio, post=post, send=send)


@pytest.fixture
def prepared(raw, lab):
    p = lab.post("photo", raw)
    assert p["corners"] and p["mode"] == "spread"
    b = lab.post("prepare", {"photo": p["photo"], "mode": "spread", "corners": p["corners"]})
    assert b["pages"] == 2 and not lab.send.called
    lab.image = dict(session=b["id"], id=b["item"]["id"], view="right")
    lab.folder = lab.studio.recent[1].path / b["item"]["id"]
    lab.req = dict(**lab.image, model=LUNA, sha256=digest(lab.post("image", lab.image)))
    return lab


def test_photo_preview_ownership_cancel_and_unusable_input(raw, lab, tmp_path):
    for invalid in (b"", b"pretend.jpeg", b"GIF89a"):
        with pytest.raises(ValueError):
            lab.post("photo", invalid)
    with pytest.raises(ValueError):
        lab.post("photo", raw, **{"X-Rotation": "33"})
    orig = lab.post("photo", raw)
    rotated = lab.post("photo", raw, **{"X-Rotation": "90"})
    assert rotated["width"] == orig["height"] and rotated["height"] == orig["width"]
    params = {"photo": rotated["photo"], "mode": "single", "corners": FULL}
    lab.post("photo/cancel", {"photo": orig["photo"]})
    lab.post("photo/cancel", params, client="two")
    assert lab.studio.pending_photo.token == rotated["photo"]
    with pytest.raises(Conflict):
        lab.post("prepare", params, client="two")
    for change in (
        dict(mode="spread"),
        dict(corners=[]),
        dict(mode="cover"),
        dict(corners=[[1, 1]] * 4),
    ):
        with pytest.raises(ValueError):
            lab.post("prepare", {**params, **change})
    lab.post("photo/cancel", params)
    assert lab.studio.pending_photo is None
    with pytest.raises(Conflict):
        lab.post("prepare", params)
    assert not any(tmp_path.iterdir())
    lab.send.assert_not_called()


def test_raw_exif_orientation_and_output_metadata(tmp_path, lab):
    buf = io.BytesIO()
    source = Image.new("RGB", (720, 480), "white")
    exif = Image.Exif()
    exif[274] = 6
    exif[270] = "fictional-note-in-metadata"
    source.save(buf, format="JPEG", exif=exif)
    raw = buf.getvalue()
    f = lab.post("photo", raw)
    assert (f["width"], f["height"]) == (480, 720)
    shot = lab.post("prepare", dict(photo=f["photo"], mode="single", corners=FULL))
    path = tmp_path / shot["id"] / shot["item"]["id"]
    assert (path / "source.jpg").read_bytes() == raw
    assert "fictional-note-in-metadata" not in (path / "frame.json").read_text()
    for name in ("original.png", "single.png", "single-light.png"):
        with Image.open(path / name) as page:
            assert not page.info
    with pytest.raises(ValueError):
        decode_photo(encode(paper(1)[0][:80, :80]), tmp_path)
    with pytest.raises(ValueError):
        PendingPhoto.open("one", raw, tmp_path, 88)
    lab.send.assert_not_called()


@pytest.mark.skipif(
    sys.platform != "darwin", reason="HEIC is converted with the macOS system decoder"
)
def test_heic_roundtrip(tmp_path, lab, raw):
    source = tmp_path / "made-up.jpg"
    target = tmp_path / "made-up.heic"
    source.write_bytes(raw)
    subprocess.run(
        ["/usr/bin/sips", "-s", "format", "heic", str(source), "--out", str(target)],
        check=True,
        capture_output=True,
        timeout=30,
    )
    data = target.read_bytes()
    info = lab.post("photo", data)
    assert (info["width"], info["height"]) == (1200, 800)
    shot = lab.post(
        "prepare", dict(photo=info["photo"], mode="spread", corners=info["corners"] or FULL)
    )
    folder = tmp_path / shot["id"] / shot["item"]["id"]
    assert (folder / "source.heic").read_bytes() == data
    assert shot["pages"] == 2
    assert not list(tmp_path.glob("*/in.heic"))
    from margin.library import Library
    from margin.sync_log import Log
    from margin.sync_store import SyncStore

    sync = SyncStore(Library(tmp_path))
    log = Log(sync.snapshot()["doc"])
    frame = next(iter(log.of("f").values()))
    assert frame["original"].endswith(".heic")
    assert sync.file(frame["original"]).read_bytes() == data
    assert sync.file(frame["preview"]).read_bytes() == (folder / "original.png").read_bytes()
    lab.send.assert_not_called()


def test_distinct_crops_of_one_source_are_allowed(raw, prepared):
    lab = prepared
    preview = lab.post("photo", raw)
    args = dict(mode="spread", photo=preview["photo"], corners=preview["corners"])
    with pytest.raises(Conflict):
        lab.post("prepare", args)
    another = lab.post(
        "prepare", {**args, "mode": "single", "corners": [[0, 0], [0.5, 0], [0.5, 1], [0, 1]]}
    )
    assert another["pages"] == 3 and another["captures"] == 2
    lab.post("photo/close")
    assert lab.studio.recent[1].closed
    lab.send.assert_not_called()


def test_no_approval_for_invalid_sources_or_tabs(prepared):
    lab = prepared
    req = lab.req
    for changes in [
        dict(view="original"),
        dict(view="corrected"),
        dict(view="cover"),
        dict(view="../right"),
        dict(model="external"),
        dict(sha256="wrong"),
        dict(session="else"),
        dict(id="other"),
    ]:
        with pytest.raises(ValueError):
            lab.post("model/preview", {**req, **changes})
    with pytest.raises(ValueError):
        lab.post("model/preview", req, client="two")
    with pytest.raises(ValueError):
        lab.post("model/confirm", {**req, "ticket": "guessed"})
    approved = {**req, "ticket": lab.post("model/preview", req)["ticket"]}
    with pytest.raises(ValueError):
        lab.post("model/confirm", approved, client="two")
    lab.post("model/cancel", approved)
    with pytest.raises(ValueError):
        lab.post("model/confirm", approved)
    lab.send.assert_not_called()


def test_preview_pins_view_model_pixels_time_and_active_item(prepared, monkeypatch):
    lab = prepared
    right = lab.req
    left = {**right, "view": "left"}
    left["sha256"] = digest(lab.post("image", left))
    for changed in (left, {**right, "model": ASTRA}):
        offer = lab.post("model/preview", right)
        with pytest.raises(ValueError):
            lab.post("model/confirm", dict(changed, ticket=offer["ticket"]))
    offer = lab.post("model/preview", right)
    with monkeypatch.context() as m:
        m.setattr(remote.time, "monotonic", lambda: float("inf"))
        with pytest.raises(ValueError):
            lab.post("model/confirm", dict(right, ticket=offer["ticket"]))
    offer = lab.post("model/preview", right)
    (lab.folder / "right.png").write_bytes((lab.folder / "left.png").read_bytes())
    with pytest.raises(ValueError):
        lab.post("model/confirm", dict(right, ticket=offer["ticket"]))
    lab.studio.recent[1].items[0]["superseded"] = "002"
    with pytest.raises(ValueError):
        lab.post("model/preview", left)
    lab.send.assert_not_called()


def test_only_displayed_prepared_png_is_sent_once_and_saved(prepared, raw, tmp_path):
    lab = prepared
    req = {**lab.req, "view": "left-light"}
    selected = lab.post("image", req)
    req["sha256"] = digest(selected)
    old = lab.post("model/preview", req)
    offer = lab.post("model/preview", req)
    lab.post("model/cancel", old)
    assert "entry" not in offer and offer["estimate"] > 0 and not lab.send.called
    confirm = dict(req, ticket=offer["ticket"])
    record = lab.post("model/confirm", confirm)
    assert record["usd"] == pytest.approx(0.00116) and not record["reused"]
    assert record["text"] == answer()["output"][1]["content"][0]["text"]
    lab.send.assert_called_once()
    payload = lab.send.call_args.args[0]
    assert payload["store"] is False and payload["model"] == LUNA
    assert payload["service_tier"] == "default" and payload["reasoning"] == {"effort": "medium"}
    assert payload["prompt_cache_options"] == {"mode": "explicit"}
    assert set(payload) == {
        "prompt_cache_options",
        "instructions",
        "input",
        "service_tier",
        "reasoning",
        "store",
        "max_output_tokens",
        "model",
    }
    assert len(payload["input"]) == 1
    (image,) = payload["input"][0]["content"]
    assert image["type"] == "input_image" and image["detail"] == "original"
    assert (
        base64.b64decode(image["image_url"].removeprefix("data:image/png;base64,"))
        == selected
        != raw
    )
    assert lab.req["session"] not in json.dumps(payload)
    local = lab.folder / "ocr" / ("left-light-" + LUNA + ".txt")
    assert local.read_text() == record["text"] and local.stat().st_mode & 0o077 == 0
    assert load(local.with_suffix(".json"))["sha256"] == digest(selected)
    with pytest.raises(ValueError):
        lab.post("model/confirm", confirm)
    lab.studio.remote = remote.OnDemand(tmp_path)
    assert lab.post("model/preview", req)["result"]["reused"]
    with pytest.raises(ValueError):
        lab.post("model/preview", dict(req, model=ASTRA))
    assert "ticket" in lab.post("model/preview", lab.req)
    lab.send.assert_called_once()


def test_partial_or_failed_calls_require_a_new_confirmation(prepared):
    lab = prepared
    lab.send.side_effect = [remote.RemoteError("Ошибка"), answer("Начало", "incomplete")]
    confirm = dict(lab.req, ticket=lab.post("model/preview", lab.req)["ticket"])
    with pytest.raises(remote.RemoteError):
        lab.post("model/confirm", confirm)
    with pytest.raises(ValueError):
        lab.post("model/confirm", confirm)
    confirm["ticket"] = lab.post("model/preview", lab.req)["ticket"]
    assert lab.post("model/confirm", confirm)["incomplete"]
    assert "ticket" in lab.post("model/preview", lab.req)
    assert lab.send.call_count == 2


def test_reject_embedded_metadata_and_changed_files(tmp_path):
    image = Image.new("RGB", (640, 940), "blue")
    meta = PngImagePlugin.PngInfo()
    meta.add_text("Comment", "not for upload")
    path = tmp_path / "left.png"
    image.save(path, pnginfo=meta)
    with pytest.raises(ValueError):
        remote.Page.inspect(path, "left", ASTRA, digest(path.read_bytes()))
    image.save(path)
    page = remote.Page.inspect(path, "left", ASTRA, digest(path.read_bytes()))
    path.write_bytes(b"changed")
    with pytest.raises(ValueError):
        remote.OnDemand(tmp_path).recognize(page)


def test_parse_usage_and_ignore_untrusted_outputs():
    assert remote.cost(ASTRA, 5000, 0, 1500) == 0.1
    assert remote.cost(SOL, 5000, 0, 1500) == 0.025
    cached = answer()
    cached["usage"]["input_tokens_details"].update(
        cache_write_tokens=2000,
        cache_write_tokens_details=dict(ttl_30m_tokens=1500, ttl_12h_tokens=500),
    )
    assert remote.response_text(cached, ASTRA)["usd"] == pytest.approx(0.1014)
    assert remote.response_text(answer("<empty>"), SOL)["text"] == ""
    assert remote.response_text(answer("", "incomplete"), SOL)["incomplete"]
    refused = answer()
    refused["output"][1]["content"] = [{"type": "refusal", "refusal": "do not display"}]
    for bad in (
        refused,
        answer(""),
        {},
        None,
        dict(answer(), status="failed"),
        dict(answer(), usage={"input_tokens": -1, "output_tokens": 0}),
    ):
        with pytest.raises(remote.RemoteError) as exc:
            remote.response_text(bad, ASTRA)
        assert "do not display" not in str(exc.value)


def test_keychain_is_write_only_from_settings(lab, monkeypatch, tmp_path):
    key = "sk-example-not-a-real-key"
    run = Mock(return_value=SimpleNamespace(stdout=b"", returncode=2))
    monkeypatch.setattr(subprocess, "run", run)
    assert lab.post("key-status") == {"configured": False}
    with pytest.raises(remote.RemoteError, match="Настройках"):
        remote.api_key()
    access = lab.post("library")["access"]
    req = dict(action="default", revision=0, prompt="new", access=access)
    with pytest.raises(ValueError):
        lab.post("settings", dict(req, apiKey="bad"))
    with pytest.raises(ValueError):
        lab.post("settings", dict(req, apiKey=key), client="other")
    assert run.call_count == 2
    run.return_value = SimpleNamespace(stdout=key.encode(), returncode=0)
    saved = lab.post("settings", dict(req, apiKey=key))
    assert run.call_args.kwargs["input"] == key.encode()
    assert run.call_args.args[0][-1] == "save"
    assert key not in str(run.call_args.args)
    assert lab.post("key-status") == {"configured": True}
    assert run.call_args.args[0][-1] == "status"
    assert key not in str(saved) + str(lab.post("library"))
    assert key not in (tmp_path / ".notebooks.json").read_text()
    assert remote.api_key() == key
    assert run.call_args.args[0][-1] == "read"
    run.reset_mock()
    lab.post("settings", dict(req, revision=1))
    run.assert_not_called()
    run.return_value = SimpleNamespace(stdout=key.encode(), returncode=1)
    with pytest.raises(ValueError) as exc:
        lab.post("settings", dict(req, revision=2, apiKey=key))
    assert key not in str(exc.value)
    assert lab.post("library")["revision"] == 2
    lab.send.assert_not_called()


def test_trash_is_atomic_per_side_and_restorable(prepared):
    lab = prepared
    access = lab.post("library")["access"]
    ref = dict(session=lab.req["session"], id=lab.req["id"], side="right")
    req = dict(access=access, revision=0, pages=[ref], remove=True)
    for invalid in (dict(side="other"), dict(version="obsolete"), dict(id="999")):
        with pytest.raises(ValueError):
            lab.post("trash", dict(req, pages=[ref, dict(ref, **invalid)]))
    with pytest.raises(ValueError):
        lab.post("trash", req, client="other")
    assert lab.post("library")["revision"] == 0
    original = lab.post("image", lab.image)
    lab.post("trash", req)
    pages = lab.post("library")["frames"][0]["pages"]
    assert pages["right"]["trashed"] and not pages["left"]["trashed"]
    with pytest.raises(ValueError, match="корзин"):
        lab.post("model/preview", lab.req)
    with pytest.raises(ValueError, match="корзин"):
        lab.post("layout", dict(ref, access=access))
    with pytest.raises(ValueError):
        lab.post("trash", dict(req, remove=False))
    lab.post("trash", dict(req, revision=1, remove=False))
    assert not lab.post("library")["frames"][0]["pages"]["right"]["trashed"]
    assert lab.post("image", lab.image) == original
    lab.send.assert_not_called()


def test_batch_refuses_existing_transcript(prepared):
    lab = prepared
    ticket = lab.post("model/preview", lab.req)["ticket"]
    lab.post("model/confirm", dict(lab.req, ticket=ticket))
    with pytest.raises(ValueError, match="уже обработана"):
        lab.post("model/preview", dict(lab.req, batch=True))
    assert lab.send.call_count == 1


def test_fixed_https_destination_and_no_retry_or_error_leaks(monkeypatch):
    fake_key = "sk-example-not-a-real-key"
    monkeypatch.setattr(remote, "api_key", lambda: fake_key)
    content = remote.request_body(SOL, b"example")
    response = Mock(status=200)
    response.read.return_value = json.dumps(answer()).encode()
    client = Mock()
    client.getresponse.return_value = response
    create = Mock(return_value=client)
    monkeypatch.setattr(remote.http.client, "HTTPSConnection", create)
    assert remote.send(content) == answer()
    create.assert_called_once_with("api.openai.com", timeout=135)
    assert client.request.call_args.args == ("POST", "/v1/responses")
    assert json.loads(client.request.call_args.kwargs["body"]) == content
    assert client.request.call_args.kwargs["headers"]["Authorization"] == "Bearer " + fake_key
    response.read.return_value = ("private provider output " + fake_key).encode()
    for status in (200, 302, 400, 401, 403, 404, 429, 500):
        response.status = status
        before = client.request.call_count
        with pytest.raises(remote.RemoteError) as exc:
            remote.send(content)
        assert "private" not in str(exc.value) and fake_key not in str(exc.value)
        assert client.request.call_count == before + 1
    client.request.side_effect = TimeoutError(fake_key)
    with pytest.raises(remote.RemoteError, match="оплачен"):
        remote.send(content)
    assert client.request.call_count == client.close.call_count == 10


def test_can_reopen_prepared_page_later_without_resampling_or_payment(prepared):
    lab = prepared
    original = lab.post("image", lab.image)
    ticket = lab.post("model/preview", lab.req)["ticket"]
    result = lab.post("model/confirm", dict(lab.req, ticket=ticket))
    lab.post("photo/close")
    reopen = lab.post("photo", original)
    new = lab.post("prepare", dict(photo=reopen["photo"], mode="single", corners=FULL))
    assert new["id"] != lab.req["session"]
    req = dict(
        session=new["id"], id=new["item"]["id"], view="single", model=LUNA, sha256=digest(original)
    )
    assert lab.post("image", req) == original
    assert new["item"]["sourceSha256"] == digest(original)
    existing = lab.post("model/preview", req)["result"]
    assert existing["reused"] and existing["text"] == result["text"]
    lab.send.assert_called_once()


def test_rotation_consensus_and_manual_override(raw, lab, monkeypatch):
    for turns in range(4):
        scores = np.eye(4)[[(turns - i) % 4 for i in range(4)]]
        assert consensus(scores) == turns
    assert consensus(np.full((4, 4), 0.25)) is None
    assert consensus(np.zeros((3, 4))) is None
    assert consensus(np.eye(4)) is None
    guess = Mock(return_value=1)
    monkeypatch.setattr("margin.photos.orientation", guess)
    preview = lab.post("photo", raw, **{"X-Auto-Orient": "1"})
    assert preview["autoTurns"] == 1 and preview["rotation"] == 270
    assert (preview["width"], preview["height"]) == (800, 1200)
    assert preview["mode"] == "single"
    manual = lab.post("photo", raw, **{"X-Rotation": "0", "X-Auto-Orient": "0"})
    assert manual["mode"] == "spread" and manual["rotation"] == 0
    guess.assert_called_once()
    lab.send.assert_not_called()


def test_notebook_prompt_move_and_history(prepared, tmp_path):
    lab = prepared
    initial = lab.post("library")
    assert initial["frames"][0]["pages"]["right"]["status"] == "ready"
    req = dict(lab.req, access=initial["access"], view="right-scan")
    req["sha256"] = digest(lab.post("image", req))
    with pytest.raises(ValueError):
        lab.post("image", req, client="two")
    first = lab.post("model/preview", req)
    assert first["instructions"] == initial["default"] == ""
    new = lab.post(
        "settings",
        dict(action="book", revision=0, name="Словарь", color="clay", prompt="Учитывай ñ."),
    )
    lab.post(
        "pages",
        dict(
            action="move",
            revision=1,
            book=new["book"],
            access=initial["access"],
            pages=[dict(req, side="right")],
        ),
    )
    with pytest.raises(ValueError):
        lab.post("model/confirm", dict(req, ticket=first["ticket"]))
    lab.send.assert_not_called()
    offer = lab.post("model/preview", req)
    assert offer["instructions"] == "Учитывай ñ."
    lab.post("model/confirm", dict(req, ticket=offer["ticket"]))
    assert lab.send.call_args.args[0]["instructions"].startswith(offer["instructions"])
    lab.post("settings", dict(action="default", prompt="Новый общий текст", revision=2))
    with pytest.raises(ValueError):
        lab.post("settings", dict(action="default", prompt="Старая вкладка", revision=2))
    offer = lab.post("model/preview", req)
    assert offer["instructions"].startswith("Новый общий текст")
    lab.send.return_value = answer("Новая версия")
    lab.post("model/confirm", dict(req, ticket=offer["ticket"]))
    assert lab.send.call_count == 2
    server = Studio(tmp_path)

    def reopen(path, body):
        return server.handle("/api/" + path, "two", {}, json.dumps(body).encode())

    saved = reopen("library", {})
    frame = saved["frames"][0]
    assert frame["pages"]["right"]["book"] == new["book"]
    assert frame["pages"]["left"]["book"] == "inbox"
    assert frame["pages"]["left"]["status"] == "ready"
    assert frame["pages"]["right"]["status"] == "done"
    history = reopen("history", dict(req, access=saved["access"]))
    assert len(history["records"]) == 2
    assert {r["instructions"].splitlines()[0] for r in history["records"]} == {
        "Учитывай ñ.",
        "Новый общий текст",
    }
    assert lab.send.call_count == 2


def test_library_excludes_unprocessed_frames_without_deleting_sources(prepared):
    lab = prepared
    path = lab.folder.parent / "session.json"
    session = load(path)
    legacy = dict(session["items"][0], id="002", pages={})
    session["items"].append(legacy)
    dump(path, session)
    folder = lab.folder.parent / "002"
    folder.mkdir()
    original = folder / legacy["original"]
    original.write_bytes(b"legacy")
    for name in ("left.png", "left-scan.png"):
        (lab.folder / name).unlink()
    result = lab.post("library")
    assert not result["skipped"] and len(result["frames"]) == 1
    assert list(result["frames"][0]["pages"]) == ["right"]
    assert original.read_bytes() == b"legacy" and load(path) == session


def test_optional_instructions(prepared):
    lab = prepared
    lib = lab.studio.library
    assert lab.post("library")["default"] == ""
    legacy = dict(lib.settings(), default=remote.LEGACY_PROMPT)
    dump(lib.path, legacy)
    assert lab.post("library")["default"] == ""
    assert lab.post("model/preview", lab.req)["instructions"] == ""
    assert load(lib.path) == legacy
    custom = remote.LEGACY_PROMPT + " Keep dates."
    lab.post("settings", dict(action="default", revision=0, prompt=custom))
    assert Studio(lib.base).library.settings()["default"] == custom
    assert lab.post("model/preview", lab.req)["instructions"] == custom
    lab.post("settings", dict(action="default", revision=1, prompt="   "))
    assert Studio(lib.base).library.settings()["default"] == ""
    offer = lab.post("model/preview", lab.req)
    assert offer["instructions"] == ""
    lab.post("model/confirm", dict(lab.req, ticket=offer["ticket"]))
    assert lab.send.call_args.args[0]["instructions"] == remote.METADATA


def test_default_migration_and_options(lab):
    lib = lab.studio.library
    legacy = lib.settings()
    legacy.update(model=SOL, default="Моя инструкция")
    del legacy["effort"], legacy["fast"]
    dump(lib.path, legacy)
    data = lab.post("library")
    assert data["default"] == legacy["default"] and load(lib.path) == legacy
    assert (data["model"], data["effort"], data["fast"]) == (LUNA, "medium", False)
    request = dict(action="default", revision=data["revision"], prompt=data["default"])
    for options in (
        dict(model=SOL, effort="none"),
        dict(model=ASTRA, effort="none"),
        dict(fast="false"),
        dict(effort="unknown"),
    ):
        with pytest.raises(ValueError):
            lab.post("settings", dict(request, **options))
    lab.post("settings", dict(request, model=SOL, effort="high", fast=True))
    saved = Studio(lib.base).library.settings()
    assert (saved["model"], saved["effort"], saved["fast"]) == (SOL, "high", True)


def test_fast_and_effort_bound_to_ticket(prepared):
    lab = prepared
    req = lab.req
    ticket = lab.post("model/preview", req)["ticket"]
    lab.post(
        "settings",
        dict(action="default", revision=0, prompt="", effort="none", fast=True),
    )
    with pytest.raises(ValueError):
        lab.post("model/confirm", dict(req, ticket=ticket))
    lab.send.assert_not_called()
    ticket = lab.post("model/preview", req)["ticket"]
    result = lab.post("model/confirm", dict(req, ticket=ticket))
    body = lab.send.call_args.args[0]
    assert body["reasoning"] == {"effort": "none"} and body["service_tier"] == "fast"
    assert result["usd"] == pytest.approx(0.00232) and result["fast"]
    fallback = remote.response_text(dict(answer(), service_tier="default"), LUNA, fast=True)
    assert fallback["usd"] == pytest.approx(0.00116)
    lab.post(
        "settings",
        dict(action="default", revision=1, prompt="", effort="medium", fast=False),
    )
    assert "ticket" in lab.post("model/preview", req)


def test_library_is_limited_to_manifest_and_prepared_pages(prepared, tmp_path):
    lab = prepared
    access = lab.post("library")["access"]
    for view in ("original", "corrected", "preview", "right-thumb", "../../else"):
        with pytest.raises(ValueError):
            lab.post("model/preview", dict(lab.req, access=access, view=view))
    with pytest.raises(ValueError):
        lab.post("image", dict(lab.req, access=access, session="../outside"))
    with pytest.raises(ValueError):
        lab.post("settings", dict(action="default", revision=0, prompt=None))
    with pytest.raises(ValueError):
        lab.post("settings", dict(action="default", revision=0, prompt="A" * 4001))
    (lab.folder / "left-thumb.jpg").unlink()
    (lab.folder / "left-thumb.jpg").symlink_to(tmp_path / "private.jpg")
    with pytest.raises(ValueError):
        lab.post("image", dict(lab.req, access=access, view="left-thumb"))
    lab.send.assert_not_called()


def test_scan_preserves_colour_and_reduces_shading():
    from margin.vision import archive_scan

    paper = np.full((420, 600, 3), 235, np.uint8)
    paper[:, :230] = 180
    paper[220:224, 40:200] = (140, 80, 50)
    output = archive_scan(paper)
    assert output.shape == paper.shape
    assert 0 < int(output[50, 500, 0]) - int(output[50, 100, 0]) < 55
    assert output[222, 120, 0] > output[222, 120, 1] > output[222, 120, 2]
    assert int(output[200, 120, 1]) - int(output[222, 120, 1]) > 100


def test_auto_split_rotated_a5_and_upgrade_old_single(lab, tmp_path, monkeypatch, raw):
    import cv2 as cv

    from margin import orientation
    from margin.files import dump

    photo = lab.post("photo", raw)
    shot = lab.post("prepare", dict(photo=photo["photo"], mode="single", corners=photo["corners"]))
    lab.post("photo/close")
    folder = tmp_path / shot["id"]
    manifest = load(folder / "session.json")
    manifest["items"][0].pop("layoutVersion")
    dump(folder / "session.json", manifest)
    monkeypatch.setattr(orientation, "orientation", lambda *_: 0)
    library = lab.post("library")
    assert library["frames"][0]["legacy"]
    ref = dict(session=shot["id"], id="001", access=library["access"])
    original = lab.post("image", dict(ref, view="original"))
    update = lab.post("layout", dict(ref, legacy=True))
    assert update["mode"] == "spread"
    new = dict(ref, version=update["version"])
    assert lab.post("image", dict(new, view="original")) == original
    assert lab.post("image", dict(new, view="left-scan")) != lab.post(
        "image", dict(new, view="right-scan")
    )
    assert not lab.post("library")["frames"][0]["legacy"]
    with pytest.raises(ValueError):
        lab.post("image", dict(ref, view="single"))
    assert (folder / "001" / "single.png").is_file()

    # On a sideways spread the original stays sideways and both saved pages are upright.
    turned = cv.rotate(cv.imdecode(np.frombuffer(raw, np.uint8), 1), cv.ROTATE_90_CLOCKWISE)
    monkeypatch.setattr(orientation, "orientation", lambda *_: 1)
    lab.post("reserve")
    lab.post("start")
    lab.studio.current.hold = 0.001
    for _ in range(3):
        frame = lab.post("frame", encode(turned, ".jpg"))
    assert frame["pages"] == 2 and frame["item"]["autoTurns"] == 1
    assert list(frame["thumbnails"]) == ["left", "right"]
    lab.send.assert_not_called()


def test_preserve_leaf_and_history_on_resplit(prepared, tmp_path):
    lab = prepared
    lib = lab.post("library")
    ref = {**lab.image, "revision": 0, "access": lib["access"]}
    lab.send.return_value = answer("NAB|52|page\n# Buen día")
    offer = lab.post("model/preview", dict(ref, sha256=lab.req["sha256"]))
    lab.post("model/confirm", dict(ref, sha256=lab.req["sha256"], ticket=offer["ticket"]))
    assert lab.post("library")["frames"][0]["pages"]["right"]["number"] == "52"
    lab.post("pages", dict(ref, pages=[dict(ref, side="right")], action="number", number="25"))
    ref["revision"] = 1
    change = dict(ref, side="right", turns=1)
    preview = lab.post("preview-layout", change)
    assert len(preview["images"]) == 1
    with pytest.raises(ValueError):
        lab.post("layout", dict(change, digest="other"))
    assert not (lab.folder / "layout.json").exists()
    v = lab.post("layout", dict(change, digest=preview["digest"]))["version"]
    ref["version"] = v
    assert (lab.folder / v / "left-scan.png").read_bytes() == (
        lab.folder / "left-scan.png"
    ).read_bytes()
    right = lab.post("library")["frames"][0]["pages"]["right"]
    assert right["number"] == "25" and right["status"] == "done"
    for mode in ("single", "spread"):
        correction = dict(ref, turns=0, mode=mode)
        preview = lab.post("preview-layout", correction)
        assert len(preview["images"]) == (2 if mode == "spread" else 1)
        saved = lab.post("layout", dict(correction, digest=preview["digest"]))
        ref["version"] = saved["version"]
        with pytest.raises(ValueError):
            lab.post("layout", dict(correction, digest=preview["digest"]))
    studio = Studio(tmp_path)

    def reopen(route, body):
        return studio.handle("/api/" + route, "two", {}, json.dumps(body).encode())

    lib = reopen("library", {})
    frame = lib["frames"][0]
    assert frame["history"] == 2
    assert set(frame["pages"]) == {"left", "right"}
    for p in frame["pages"].values():
        assert p["book"] == "inbox" and p["status"] == "ready" and p["number"] is None
    old = reopen("previous", dict(ref, access=lib["access"], index=1))["pages"]
    assert old[1]["texts"] == ["# Buen día"] and old[1]["number"] == "25"
    assert base64.b64decode(old[1]["image"]).startswith(b"\xff\xd8")
    assert lab.send.call_count == 1


def test_leaf_setting_guards_and_cover_replacement(prepared):
    lab = prepared
    lib = lab.post("library")
    book = lab.post(
        "settings", dict(revision=0, action="book", name="Блокнот", color="moss", prompt="")
    )["book"]
    ref = dict(lab.image, access=lib["access"])
    left, right = [dict(ref, side=side) for side in ("left", "right")]

    def edit(action, revision, *refs, **extra):
        lab.post("pages", dict(ref, action=action, revision=revision, pages=refs, **extra))

    def pages():
        return lab.post("library")["frames"][0]["pages"]

    with pytest.raises(ValueError):
        edit("cover", 1, left)
    with pytest.raises(ValueError):
        edit("move", 1, left, dict(right, version="stale"), book=book)
    assert pages()["left"]["book"] == "inbox"
    edit("move", 1, left, book=book)
    with pytest.raises(ValueError):
        lab.post("preview-layout", dict(ref, revision=2, mode="single"))
    assert pages()["right"]["book"] == "inbox"
    edit("number", 2, left, number="001")
    edit("cover", 3, left)
    edit("move", 4, right, book=book)
    edit("cover", 5, right)
    assert pages()["right"]["cover"] and not pages()["left"]["cover"]
    assert pages()["left"]["number"] == "001"
    edit("uncover", 6, right)
    edit("move", 7, left, right, book="inbox")
    edit("trash", 8, left, remove=True)
    with pytest.raises(ValueError):
        lab.post("preview-layout", dict(ref, revision=9, mode="single"))
    assert not lab.send.called


def test_clear_number_overrides_metadata_even_on_repeat(prepared):
    lab = prepared
    ref = dict(lab.req, access=lab.post("library")["access"])
    lab.post(
        "pages",
        dict(ref, action="number", revision=0, pages=[dict(ref, side="right")], number=None),
    )
    lab.send.return_value = answer("NAB|56|page\nТекст")
    offer = lab.post("model/preview", ref)
    result = lab.post("model/confirm", dict(ref, ticket=offer["ticket"]))
    assert result["pageNumber"] == "56" and result["text"] == "Текст"
    assert lab.post("library")["frames"][0]["pages"]["right"]["number"] is None
    assert lab.post("model/preview", ref)["result"]["reused"]
    assert lab.send.call_count == 1


@pytest.mark.parametrize(
    ("header", "cover"), [("NAB|?|cover", True), ("NAB|?|page", False), ("NAB|02.12|page", False)]
)
def test_meta_header_is_not_markdown(header, cover):
    record = remote.response_text(answer(header + "\n## 23.10"), LUNA)
    assert record["pageNumber"] is None and record["coverHint"] == cover
    assert record["text"] == "## 23.10"


@pytest.mark.parametrize(
    ("raw", "status", "number"),
    [
        ("NAB|0038|page\r\n<empty>", "completed", "0038"),
        ("NAB|38|cover\nNotes", "completed", None),
        ("NAB|38|page\nNotes", "incomplete", None),
        ("NAB|38|page\n  ", "completed", None),
        ("NAB|38|page \nNotes", "completed", None),
    ],
)
def test_page_number_requires_complete_page(raw, status, number):
    assert remote.response_text(answer(raw, status), LUNA)["pageNumber"] == number
