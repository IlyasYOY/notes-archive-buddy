"""Synthetic Mac acceptance. The GUI test host has neither API nor Keychain access."""

from __future__ import annotations

import base64
import hashlib
import json
import os
import subprocess
import sys
import tempfile
import time
from contextlib import contextmanager
from pathlib import Path
from unittest.mock import patch

import cv2 as cv

from margin import capture, keychain, mac_single, remote
from margin.files import ROOT, VAR, dump, load, private_dir
from margin.fixtures import paper, scene
from margin.vision import encode
from scripts.mac_engine import LENGTH, run

APP = ROOT / os.environ.get("NAB_TEST_MAC_OUTPUT", "output/macos") / "Notes Archive Buddy.app"
PROCESSOR = APP / "Contents/Resources/Processor/Processor"
TESTS = ROOT / ".build/native/NativeTests"
SCREENSHOTS = VAR / "acceptance/macos"
TEST_ROOT = VAR / "native-tests"
SAMPLE = (
    "Datum 12.11\n\n# Планы на май\n\nУтром пройтись по парку\n\n27.11\nПередать книги в библиотеку"
)


def spread(index):
    return encode(
        scene(paper(2 * index)[0], paper(2 * index + 1)[0], size=(1500, 1000)), ".jpg", 94
    )


def host(folder):
    """Run the real pipe adapter and archive with timestamped fixtures and a fake API."""
    if folder.resolve().parent != TEST_ROOT.resolve() or not (folder / ".synthetic").is_file():
        raise ValueError("Invalid fixture directory")
    saved_keys = []
    write = capture.atomic_write
    locate = mac_single.candidates

    def delayed_detector(image, live, expected=None):
        if live and (folder / "slow-detector").exists():
            time.sleep(0.620)
        return locate(image, live, expected)

    def delayed_write(path, data):
        if path.name == "single-scan.png" and (folder / "hold-single-commit").exists():
            (folder / "saving-single").touch()
            deadline = time.monotonic() + 15
            while not (folder / "stopped-single").exists():
                if time.monotonic() > deadline:
                    raise AssertionError("Single-page source did not stop during commit")
                time.sleep(0.01)
        write(path, data)

    def fake(body):
        content = body["input"][0]["content"]
        assert len(body["input"]) == len(content) == 1 and content[0]["type"] == "input_image"
        pixels = base64.b64decode(content[0]["image_url"].split(",")[1])
        with (folder / "calls").open("a") as out:
            out.write(hashlib.sha256(pixels).hexdigest() + "\n")
        mode = (folder / "mode").read_text()
        if mode == "hold-next":
            (folder / "mode").write_text("hold")
        if mode == "hold":
            deadline = time.monotonic() + 35
            while (folder / "mode").read_text() == "hold":
                if time.monotonic() > deadline:
                    raise AssertionError("UI did not release the test request")
                time.sleep(0.03)
        time.sleep(0.42)
        if mode == "error":
            raise remote.RemoteError("Ошибка тестового запроса")
        text = "<empty>" if mode == "empty" else "NAB|38|page\n" + SAMPLE
        return {
            "status": "incomplete" if mode == "partial" else "completed",
            "output": [
                {
                    "type": "message",
                    "content": [{"type": "output_text", "text": text}],
                }
            ],
            "usage": {"input_tokens": 5000, "output_tokens": 1500},
        }

    with (
        patch.object(remote, "api_key", side_effect=AssertionError("Unexpected API key access")),
        patch.object(keychain, "_run", side_effect=AssertionError("Unexpected Keychain access")),
        patch.object(keychain, "configured", side_effect=lambda: bool(saved_keys)),
        patch.object(keychain, "save", side_effect=saved_keys.append),
        patch.object(remote, "send", side_effect=fake),
        patch.object(capture, "atomic_write", delayed_write),
        patch.object(mac_single, "candidates", delayed_detector),
    ):
        run(folder / "sessions", sys.stdin.buffer, sys.stdout.buffer)


def window(folder):
    private_dir(SCREENSHOTS)
    (folder / ".synthetic").touch()
    (folder / "calls").touch()
    (folder / "mode").write_text("normal")
    (folder / "broken.jpg").write_bytes(b"not a jpeg")
    for i in range(5):
        (folder / f"scan-{i}.jpg").write_bytes(spread(i))
    subprocess.run(
        [TESTS, sys.executable, folder, SCREENSHOTS],
        cwd=ROOT,
        timeout=180,
        check=True,
    )
    subprocess.run(
        [TESTS, sys.executable, folder, SCREENSHOTS, "--language-relaunch"],
        cwd=ROOT,
        timeout=45,
        check=True,
    )
    check_layout(folder)
    with tempfile.TemporaryDirectory(dir=private_dir(TEST_ROOT)) as name:
        single_window(Path(name))


def single_window(folder):
    private_dir(SCREENSHOTS)
    (folder / ".synthetic").touch()
    (folder / "calls").touch()
    (folder / "mode").write_text("normal")
    (folder / "scan-0.jpg").write_bytes(spread(0))
    for i in range(5):
        image = scene(paper(30 + i)[0], size=(1500, 1000))
        if i == 2:
            image[(image == [48, 69, 79]).all(2)] = 236
        (folder / f"single-{i}.jpg").write_bytes(encode(image, ".jpg", 94))
    subprocess.run(
        [TESTS, sys.executable, folder, SCREENSHOTS, "--single-scan"],
        cwd=ROOT,
        timeout=90,
        check=True,
    )


def check_layout(folder):
    """Compare actual ink, not the bounding frame of a flexible SwiftUI container."""
    for width, height in [(645, 590), (1110, 758)]:
        for side in ("open", "closed"):
            left = min(236, max(216, width * 0.213)) + 1 if side == "open" else 0
            columns = max(2, int((width - left) / 246))
            card = (width - left - 44 - (columns - 1) * 18) / columns
            for view in ("grid", "scan"):
                regions = {}
                if view == "grid":
                    # Interior of the first sheet, excluding the changing badges and number.
                    x = left + 22 + card / 2
                    regions["sheet"] = (x - 52, 177, x + 52, 126 + card - 43)
                else:
                    x = (left + width) / 2
                    regions["sheet"] = (x - 104, 165, x + 104, height - 90)
                if left:
                    regions["trash"] = (16, height - 47, left - 16, height - 15)
                reference = {}
                for phase in ("before", "during", "after"):
                    key = f"layout-{phase}-{width}-{side}-{view}"
                    image = cv.imread(str(folder / f"{key}.png"), cv.IMREAD_GRAYSCALE)
                    scale = image.shape[1] / width
                    assert abs(image.shape[0] - height * scale) < 1, key
                    for label, area in regions.items():
                        x1, y1, x2, y2 = [round(n * scale) for n in area]
                        crop = image[y1:y2, x1:x2]
                        assert cv.meanStdDev(crop)[1].item() > 4, (key, label, "no content")
                        baseline = reference.setdefault(label, crop)
                        delta = cv.mean(cv.absdiff(baseline, crop))[0]
                        assert delta < 0.75, (key, label, delta)
    print("OK · стабильная сетка, скан и корзина в 24 состояниях окна")


@contextmanager
def packaged(home):
    env = {"PATH": "/usr/bin:/bin", "HOME": str(home), "LC_CTYPE": "UTF-8"}
    with subprocess.Popen(
        [PROCESSOR], stdin=subprocess.PIPE, stdout=subprocess.PIPE, cwd="/", env=env
    ) as process:

        def call(command, args=None, data=b""):
            assert command not in {"recognize", "key-status"} and "apiKey" not in (args or {})
            header = json.dumps(
                {"command": command, "args": args or {}, "size": len(data)}
            ).encode()
            process.stdin.write(LENGTH.pack(len(header)) + header + data)
            process.stdin.flush()
            (count,) = LENGTH.unpack(process.stdout.read(4))
            reply = json.loads(process.stdout.read(count))
            assert "error" not in reply, reply.get("error")
            if reply["size"]:
                return process.stdout.read(reply["size"])
            return reply["result"]

        try:
            yield call
        finally:
            process.stdin.close()
            assert process.wait(timeout=12) == 0


def bundle(home):
    """Exercise the installed processor without the source tree, user data or development PATH."""
    for locale in ("en", "ru"):
        strings = APP / "Contents/Resources" / f"{locale}.lproj/InfoPlist.strings"
        assert "NSCameraUsageDescription" in strings.read_text()
        assert "NSLocalNetworkUsageDescription" in strings.read_text()
    table = "en.lproj/Interface.strings"
    assert (APP / "Contents/Resources" / table).read_bytes() == (
        ROOT / "native/Mac" / table
    ).read_bytes()
    files = list(APP.rglob("*"))
    assert all(p.resolve(strict=True).is_relative_to(APP) for p in files if p.is_symlink())
    excluded = {"sessions", "session.json", ".native.lock", ".notebooks.json", "ocr", ".env"}
    assert not any(p.name in excluded for p in files)
    raw = spread(0)
    jpeg = home / "scan.jpg"
    jpeg.write_bytes(spread(1))
    other = []
    for kind in ("png", "heic"):
        dst = jpeg.with_suffix("." + kind)
        subprocess.run(
            ["/usr/bin/sips", "-s", "format", kind, jpeg, "--out", dst],
            stdout=subprocess.DEVNULL,
            check=True,
        )
        other.append(dst.read_bytes())
    support = home / "Library/Application Support"
    prototypes = [
        support / name / "var/sessions"
        for name in ("Notes Archive Buddy", "Notes Archive Buddy Local")
    ]
    for folder in prototypes:
        folder.mkdir(parents=True)
        (folder / "sentinel").write_text("previous")
    sessions = support / "app.notesbuddy.archive.mac/var/sessions"
    with packaged(home) as call:
        assert not call("library")["frames"]
        assert (sessions / ".native.lock").exists()
        # Exercise the bundled SSL/openssl stack without a real peer or Keychain.
        local = {"host": "127.0.0.1", "mask": "255.0.0.0", "available": True}
        qr = call("wifi", dict(local, action="invite"))
        assert qr["invite"].startswith("nab1|127.0.0.1|") and qr["port"] > 0
        assert not call("wifi", dict(local, action="cancel"))["port"]
        assert not (sessions / ".wifi" / "pair.json").exists()
        preview = call("photo", {"orient": True}, raw)
        request = {"photo": preview["photo"], "mode": "spread", "corners": preview["corners"]}
        assert call("prepare", request)["pages"] == 2
        initial = call("library")
        first = initial["frames"][0]
        ref = {"id": first["id"], "session": first["session"], "side": "left"}
        assert call("image", dict(ref, access=initial["access"], view="original")) == raw
        scan = call("image", dict(ref, access=initial["access"], view="left-scan"))
        assert scan.startswith(b"\x89PNG") and scan != raw
        for content in other:
            draft = call("photo", {"orient": True}, content)
            assert draft["corners"] and draft["preview"]
            item = call(
                "prepare", {"photo": draft["photo"], "corners": draft["corners"], "mode": "spread"}
            )
            assert len(item["thumbnails"]) == 2
            assert (
                call(
                    "image",
                    dict(ref, id=item["item"]["id"], access=initial["access"], view="original"),
                )
                == content
            )
    # Pre-layout legacy archives had no layoutVersion, enhanced scan or thumbnails.
    path = sessions / first["session"] / "session.json"
    manifest = load(path)
    assert manifest["closed"]
    manifest["items"][0].pop("layoutVersion")
    dump(path, manifest)
    frame = path.parent / first["id"]
    for name in ("left-thumb.jpg", "left-scan.png"):
        (frame / name).unlink()
    before = path.read_bytes()
    # Exercise replacement of the bundle, without carrying the user's data inside it.
    subprocess.run(["make", "mac-native"], cwd=ROOT, check=True)
    with packaged(home) as call:
        restored = call("library")
        assert restored["access"] != initial["access"]
        assert len(restored["frames"]) == 3 and restored["frames"][0]["legacy"]
        original = dict(ref, access=restored["access"], view="original")
        assert call("image", original) == raw
        assert call("image", dict(original, view="left")).startswith(b"\x89PNG")
        assert call("image", dict(original, view="preview")).startswith(b"\xff\xd8")
        for current, expected in zip(restored["frames"][1:], other, strict=True):
            assert call("image", dict(original, id=current["id"])) == expected
        assert before == path.read_bytes()
        call("start")
        for ms in (0, 160, 320, 480):
            reading = call("frame", {"timeMs": ms}, raw)
            assert reading["status"] != "processing" and reading["pages"] == 0
        manual = call("frame", {"timeMs": 640, "manual": True}, raw)
        assert manual["status"] == "manual-review" and manual["pages"] == 0
        call("end")
        # Verify the exact packaged model and default one-page path, not
        # an environment-dependent source-tree model.
        single = encode(scene(paper(11)[0], size=(1920, 1080)), ".jpg", 94)
        call("start")
        for ms, stage in [(0, "hold"), (160, "hold"), (320, "confirming"), (480, "processing")]:
            assert call("frame", {"timeMs": ms}, single)["status"] == stage
        receipt = call("commit-frame")
        assert receipt["pages"] == 1 and receipt["item"]["mode"] == "single"
        call("end")
        new = call("library")
        item = new["frames"][-1]
        assert (
            call(
                "image",
                {
                    "id": item["id"],
                    "session": item["session"],
                    "side": "single",
                    "access": new["access"],
                    "view": "original",
                },
            )
            == single
        )
        # Materialise the shared journal from the old and current layouts.
        info = call("library")
        call("trash-sync", dict(access=info["access"], revision=info["revision"], action="empty"))
        shared = sessions / ".wifi"
        journal = load(shared / "index.json")
        assert len(journal["frames"]) == 4
        frames = {
            e["key"]: e["value"] for e in journal["doc"]["edits"] if e["key"].startswith("f-")
        }
        chosen = [k for k in frames if k.endswith(".original") and frames[k].endswith(".heic")]
        assert len(chosen) == 1
        assert (shared / "files" / frames[chosen[0]]).read_bytes() == other[1]
        preview = shared / "files" / frames[chosen[0].replace(".original", ".preview")]
        assert preview.read_bytes().startswith(b"\x89PNG")
        assert len(call("library")["frames"]) == 4
    for folder in prototypes:
        assert list(folder.iterdir()) == [folder / "sentinel"]
        assert (folder / "sentinel").read_text() == "previous"
    assert not list(home.rglob("*.key"))
    print("OK · автономный обработчик .app, JPEG, PNG, HEIC, оригиналы, пересборка и старый формат")


if __name__ == "__main__":
    if sys.argv[1] == "host":
        host(Path(sys.argv[2]))
    else:
        os.umask(0o077)
        with tempfile.TemporaryDirectory(dir=private_dir(TEST_ROOT)) as tmp:
            {"window": window, "bundle": bundle, "single": single_window}[sys.argv[1]](Path(tmp))
