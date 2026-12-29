"""Exercise the isolated Android UI against a temporary Mac engine.

The AVD maps 10.0.2.2 to host loopback. The optional USB test supplies
its own verified disposable packages and physical Wi-Fi endpoint.
"""

import contextlib
import os
import re
import subprocess
import tempfile
import time
from pathlib import Path

import cv2 as cv
import numpy as np

from margin.files import ROOT
from margin.sync_log import Log, files
from scripts.mac_engine import MacEngine
from scripts.sync_test import LOCAL, fixture

PACKAGE = "app.notesbuddy.uitest"


def invitation_image(qr):
    generated = subprocess.check_output(
        [ROOT / ".build/native/NativeTests", "--wifi-qr"], input=qr.encode() + b"\n", timeout=15
    )
    # Match the white quiet zone provided by the SwiftUI popover.
    image = cv.imdecode(np.frombuffer(generated, np.uint8), cv.IMREAD_GRAYSCALE)
    return cv.copyMakeBorder(image, 24, 24, 24, 24, cv.BORDER_CONSTANT, value=255)


@contextlib.contextmanager
def imagefile_avd(profile, adb, serial, image):
    """Use an ephemeral, headless AVD with a static QR, never a hardware camera."""
    port = int(serial.split("-")[1])
    if not re.fullmatch("[A-Za-z0-9_.-]+", profile) or not 5554 <= port <= 5682 or port % 2:
        raise SystemExit("Проверь имя AVD и чётный порт эмулятора.")
    devices = subprocess.check_output(["adb", "devices"]).decode().split()
    if serial in devices:
        raise SystemExit("Для теста с QR-кодом нужен свободный порт эмулятора.")
    with tempfile.TemporaryDirectory() as folder:
        path = Path(folder) / "sensor.jpg"
        sensor = np.full((1600, 1200), 245, np.uint8)
        sensor[580:1020, 110:550] = cv.resize(image, (440, 440), interpolation=cv.INTER_NEAREST)
        assert cv.imwrite(str(path), sensor)
        args = [
            "emulator",
            "@" + profile,
            "-port",
            str(port),
            "-read-only",
            "-no-snapshot",
            "-no-window",
            "-no-audio",
            "-gpu",
            "host",
            "-camera-front",
            "none",
            "-camera-back",
            "imagefile:" + str(path),
        ]
        with subprocess.Popen(args, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL) as avd:
            try:
                deadline = time.monotonic() + 75
                while time.monotonic() < deadline and avd.poll() is None:
                    status = subprocess.run(
                        [*adb, "shell", "getprop", "sys.boot_completed"],
                        capture_output=True,
                        timeout=8,
                    )
                    if status.stdout.strip() == b"1":
                        break
                    time.sleep(0.4)
                else:
                    raise RuntimeError("Не запустился тестовый AVD.")
                yield
            finally:
                if avd.poll() is None:
                    avd.terminate()
                    try:
                        avd.wait(15)
                    except subprocess.TimeoutExpired:
                        avd.kill()


def run(mac, resources, *, device=None, network=LOCAL):
    serial = os.environ.get("ANDROID_SERIAL", "")
    if not device and not re.fullmatch("emulator-[0-9]+", serial):
        raise SystemExit("Нужен одноразовый эмулятор.")
    adb = device or ["adb", "-s", serial]
    profile = "" if device else os.environ.get("NAB_QR_AVD", "")

    def settings(**values):
        info = mac.request("library", {})
        return mac.request(
            "settings", dict(access=info["access"], revision=info["revision"], **values)
        )

    book = settings(action="book", name="Mac fixture", color="sand", prompt="")["book"]
    notes = settings(action="book", name="ПОЛЕВЫЕ ЗАМЕТКИ", color="moss", prompt="Review dates")[
        "book"
    ]
    settings(action="default", prompt="MAC_ONLY")
    offer = mac.request("wifi", {**network, "action": "invite"})
    qr = offer["invite"].replace("127.0.0.1", "10.0.2.2")
    padded = invitation_image(qr)
    if profile:
        resources.enter_context(imagefile_avd(profile, adb, serial, padded))
    if not device:
        apks = ROOT / "mobile/android/app/build/outputs/apk"
        for path in ["debug/app-debug.apk", "androidTest/debug/app-debug-androidTest.apk"]:
            subprocess.run([*adb, "install", "-r", apks / path], check=True)
        subprocess.run([*adb, "shell", "pm", "clear", PACKAGE], check=True)
    run_as = [*adb, "shell", "-T", "run-as", PACKAGE]
    subprocess.run([*run_as, "mkdir", "-p", "files"], check=True)
    data = cv.imencode(".png", padded)[1].tobytes()
    subprocess.run(
        [*run_as, "tee", "files/invite.png"], input=data, stdout=subprocess.DEVNULL, check=True
    )
    assert subprocess.check_output([*run_as, "cat", "files/invite.png"]) == data
    args = [
        "shell",
        "am",
        "instrument",
        "-w",
        "-e",
        "qr",
        "device" if device else "imagefile" if profile else "fixture",
        "-e",
        "class",
        "app.notesbuddy.WifiTest",
        PACKAGE + ".test/androidx.test.runner.AndroidJUnitRunner",
    ]
    start = time.monotonic()
    accepted = changed = trashed = restored = False
    reissued = confirmed_again = released = False
    disconnected = False

    def signalled(name):
        return (
            subprocess.run([*run_as, "test", "-e", "files/" + name], capture_output=True).returncode
            == 0
        )

    with subprocess.Popen([*adb, *args], stdout=subprocess.PIPE, text=True) as process:
        while process.poll() is None:
            if disconnected:
                if not signalled("revoked"):
                    if time.monotonic() - start > 135:
                        process.kill()
                        raise TimeoutError("Android offline unlink")
                    time.sleep(0.15)
                    continue
                disconnected = False
            state = mac.request("wifi", network)
            if state["confirm"] and not accepted:
                mac.request("wifi", {**network, "action": "confirm", "pin": state["confirm"]})
                accepted = True
            if state["last"] and not changed and signalled("offline"):
                settings(action="book", book=book, name="OFFLINE_MAC", color="sand", prompt="")
                info = mac.request("library", {})
                frame = next(f for f in info["frames"] if f["captured"] == 1599999999999000000)
                page = frame["pages"]["single"]
                assert page["number"] == "38" and not page["manualNumber"]
                ref = dict(
                    session=frame["session"],
                    id=frame["id"],
                    version=frame["version"],
                    side="single",
                )
                mac.request(
                    "pages",
                    dict(
                        access=info["access"],
                        revision=info["revision"],
                        pages=[ref],
                        action="number",
                        number="14",
                    ),
                )
                subprocess.run([*run_as, "touch", "files/changed"], check=True)
                changed = True
            if changed and not state["busy"] and not trashed and signalled("check-trash"):
                info = mac.request("library", {})
                mac.request(
                    "trash-sync",
                    dict(access=info["access"], revision=info["revision"], book=notes, remove=True),
                )
                assert notes in mac.request("library", {})["trashedBooks"]
                trashed = True
            if trashed and not restored and notes in mac.request("library", {})["books"]:
                if not device:
                    # Remove the test service, without altering any radio or VPN settings.
                    assert mac.request("wifi", {"action": "stop"})["paired"]
                    disconnected = True
                subprocess.run([*run_as, "touch", "files/restored"], check=True)
                restored = True
            if restored and not reissued and not state["paired"] and signalled("first-unlink"):
                assert not state["unlinking"] and state["port"] == 0
                second = mac.request("wifi", {**network, "action": "invite"})
                code = second["invite"].replace("127.0.0.1", "10.0.2.2")
                assert code != qr
                image = cv.imencode(".png", invitation_image(code))[1].tobytes()
                subprocess.run(
                    [*run_as, "tee", "files/next.png"],
                    input=image,
                    stdout=subprocess.DEVNULL,
                    check=True,
                )
                subprocess.run([*run_as, "touch", "files/next-ready"], check=True)
                reissued = True
            if reissued and state["confirm"] and not confirmed_again:
                mac.request("wifi", {**network, "action": "confirm", "pin": state["confirm"]})
                confirmed_again = True
            if confirmed_again and not released and state["last"] and signalled("mac-unlink"):
                assert mac.request("wifi", {**network, "action": "unlink"})["unlinking"]
                released = True
            if time.monotonic() - start > 135:
                process.kill()
                raise TimeoutError("Android test")
            time.sleep(0.15)
        report = process.stdout.read()
        if "OK (1 test)" not in report:
            causes = re.findall(r"[\w.]+(?:Exception|Error)\b|Wifi\w+\.java:\d+", report)
            if "AssertionError: LOCKED" in report:
                raise RuntimeError("Экран телефона заблокировался во время проверки")
            print("Test checkpoints", causes[:12])
            raise AssertionError(
                f"Android failed, confirmed={accepted}, applied={state['applied']}"
            )
    assert (
        accepted
        and changed
        and restored
        and released
        and not mac.request("wifi", network)["paired"]
    )
    info = mac.request("library", {})
    assert len(info["frames"]) == 3 and len(info["books"]) == 3
    doc = mac.sync_store.snapshot()["doc"]
    log = Log(doc)
    log.validate()
    assert len(files(doc)) == 6 and "PHONE_ONLY" not in str(doc) and "MAC_ONLY" not in str(doc)
    assert log.versions("p-2")[0]["value"]["partial"]
    assert log.versions("p-1")[0]["value"]["number"] == "38"
    assert log.entities["p-1"]["manual"] == "14" and log.entities["p-1"]["turns"] == 1
    assert log.entities["p-1"]["book"] == log.entities["p-2"]["book"]
    assert len(log.of("b")) == 2
    source = "CameraX imagefile" if profile else "live preview + fixture decoder"
    print(
        f"Android + Mac OK: Swift QR ({source}), app UI, Android Keystore, mutual TLS on Wi-Fi, "
        "3 pages, 6 images, partial text, same-name books, pause, concurrent edits, resume, shared trash, restore, unlink both ways, re-pair, "
        "no repeated write or model calls."
    )


if __name__ == "__main__":
    with (
        tempfile.TemporaryDirectory() as folder,
        contextlib.closing(MacEngine(Path(folder))) as mac,
        contextlib.ExitStack() as resources,
    ):
        fixture(mac)
        run(mac, resources)
