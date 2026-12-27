"""Exercise app transport on one USB phone over its active VPN, using disposable APKs."""

import contextlib
import ipaddress
import os
import re
import subprocess
import tempfile
import time
from pathlib import Path

import cv2 as cv

from margin.files import ROOT
from margin.sync_log import Log, files
from scripts.mac_engine import MacEngine
from scripts.sync_android_test import PACKAGE, invitation_image, run
from scripts.sync_test import fixture


def local_wifi():
    ports = subprocess.check_output(["networksetup", "-listallhardwareports"], text=True)
    interface = re.search(r"Hardware Port: Wi-Fi\nDevice: (en\d+)", ports)
    if not interface:
        raise SystemExit("Wi-Fi недоступен")
    config = subprocess.check_output(["ifconfig", interface[1]], text=True)
    addr = re.search(r"inet ([0-9.]+) netmask (0x[0-9a-f]+)", config)
    if not addr or not ipaddress.IPv4Address(addr[1]).is_private:
        raise SystemExit("Для теста нужна частная сеть Wi-Fi")
    mask = str(ipaddress.IPv4Address(int(addr[2], 16)))
    return dict(host=addr[1], mask=mask, available=True)


def check(device):
    def adb(*args, **options):
        return subprocess.check_output([*device, *args], timeout=60, **options)

    if adb("shell", "pm", "list", "packages", "-u", PACKAGE).strip():
        raise SystemExit("Тестовый пакет уже существует. Данные оставлены на месте.")
    apks = ROOT / "mobile/android/app/build/outputs/apk"
    aapt = Path(os.environ["ANDROID_HOME"]) / "build-tools/35.0.0/aapt2"
    builds = {
        PACKAGE: apks / "debug/app-debug.apk",
        PACKAGE + ".test": apks / "androidTest/debug/app-debug-androidTest.apk",
    }
    network = local_wifi()
    with contextlib.ExitStack() as resources:
        for name, path in builds.items():
            actual = subprocess.check_output([aapt, "dump", "packagename", path], text=True)
            if actual.strip() != name:
                raise SystemExit("Нужны изолированные пакеты -PuiTest")
            adb("install", "-t", "-R", path)
            resources.callback(adb, "uninstall", name)
        directory = resources.enter_context(tempfile.TemporaryDirectory())
        mac = resources.enter_context(contextlib.closing(MacEngine(Path(directory))))
        fixture(mac)

        def wifi(action="status", **args):
            return mac.request("wifi", dict(network, action=action, **args))

        if os.environ.get("NAB_FOLD_CAMERA") == "1":
            run(mac, resources, device=device, network=network)
            return
        image = invitation_image(wifi("invite")["invite"])
        run_as = ["shell", "-T", "run-as", PACKAGE]
        adb(*run_as, "mkdir", "-p", "files")
        adb(*run_as, "tee", "files/invite.png", input=cv.imencode(".png", image)[1].tobytes())
        cmd = [
            *device,
            "shell",
            "am",
            "instrument",
            "-w",
            "-e",
            "route",
            "vpn",
            "-e",
            "class",
            "app.notesbuddy.WifiRouteTest",
            PACKAGE + ".test/androidx.test.runner.AndroidJUnitRunner",
        ]
        with subprocess.Popen(cmd, stdout=subprocess.PIPE, text=True) as proc:
            deadline = time.monotonic() + 85
            accepted = first_exchange = second = released = False
            try:
                while proc.poll() is None:
                    if time.monotonic() > deadline:
                        raise TimeoutError("VPN test")
                    state = wifi()
                    pin = state["confirm"]
                    if state["transfers"] and not second:
                        first_exchange = True
                    if accepted and not second and not state["paired"] and not pin:
                        assert first_exchange and not state["unlinking"]
                        second = True
                        accepted = False
                        image = invitation_image(wifi("invite")["invite"])
                        adb(
                            *run_as,
                            "tee",
                            "files/second.png",
                            input=cv.imencode(".png", image)[1].tobytes(),
                        )
                        adb(*run_as, "touch", "files/ready")
                    if second and accepted and state["paired"] and not released:
                        assert wifi("unlink")["unlinking"]
                        adb(*run_as, "touch", "files/unlinking")
                        released = True
                    if pin and not accepted:
                        received = subprocess.run(
                            [
                                *device,
                                *run_as,
                                "cat",
                                "files/second-confirm" if second else "files/confirm",
                            ],
                            capture_output=True,
                            timeout=3,
                        )
                        if received.returncode == 0 and received.stdout:
                            if received.stdout != pin.encode():
                                raise RuntimeError("Коды не совпали")
                            wifi("confirm", pin=pin)
                            accepted = True
                    time.sleep(0.12)
            finally:
                if proc.poll() is None:
                    proc.kill()
            report = proc.stdout.read()
            if "OK (2 tests)" not in report:
                # No system logs, addresses or pairing material in a test report.
                causes = re.findall(r"[\w.]+(?:Exception|Error)\b|Wifi\w+\.java:\d+", report)
                raise AssertionError(f"Android VPN: confirm={accepted}, checks={causes[:14]}")
        assert accepted and first_exchange and released and not wifi()["paired"]
        doc = mac.sync_store.snapshot()["doc"]
        Log(doc).validate()
        assert len(files(doc)) == 4 and len(Log(doc).of("p")) == 2
    if adb("shell", "pm", "list", "packages", PACKAGE).strip():
        raise RuntimeError("Проверь удаление тестовых APK")
    print(
        "VPN OK: matched QR confirmation, TLS pin rejection, mutual TLS, 2 pages, "
        "4 files, unchanged reconnect, unlink from Fold, fresh QR, unlink from Mac. Disposable apps removed."
    )


if __name__ == "__main__":
    model = os.environ.get("NAB_USB_MODEL")
    if not model:
        raise SystemExit("Укажи NAB_USB_MODEL для одного USB-телефона")
    serial = subprocess.check_output(["adb", "-d", "get-serialno"], text=True).strip()
    device = ["adb", "-s", serial]
    actual = subprocess.check_output([*device, "shell", "getprop", "ro.product.model"], text=True)
    if model != actual.strip():
        raise SystemExit("Модель USB-телефона не совпадает")
    check(device)
