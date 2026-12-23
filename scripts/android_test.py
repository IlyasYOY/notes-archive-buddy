"""Run against an explicitly selected disposable Android emulator only."""

import os
import re
import subprocess

from margin.files import ROOT


def main():
    serial = os.environ.get("ANDROID_SERIAL", "")
    if not re.fullmatch(r"emulator-[0-9]+", serial):
        raise SystemExit("Укажи ANDROID_SERIAL виртуального телефона")
    adb = ["adb", "-s", serial]
    folder = ROOT / "mobile/android/app/build/outputs/apk"
    for name in ("debug/app-debug.apk", "androidTest/debug/app-debug-androidTest.apk"):
        subprocess.run([*adb, "install", "-r", folder / name], check=True)
    # Only the separate test application can be reset.
    subprocess.run([*adb, "shell", "pm", "clear", "app.notesbuddy.uitest"], check=True)
    args = ["am", "instrument", "-w", "-e", "camera", "true"]
    result = subprocess.check_output(
        [
            *adb,
            "shell",
            *args,
            "app.notesbuddy.uitest.test/androidx.test.runner.AndroidJUnitRunner",
        ],
        text=True,
        timeout=150,
    )
    print(result)
    if "OK (" not in result:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
