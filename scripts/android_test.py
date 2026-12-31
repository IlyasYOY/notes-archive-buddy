"""Run against an explicitly selected disposable Android emulator only."""

import os
import re
import subprocess

from margin.files import ROOT

# Start each UI scenario in a separate instrumentation process. The camera,
# WorkManager and the React host must not leak across scenarios. Each group
# has its own deadline, so a hung test cannot hide the failing step.
GROUPS = (
    "LanguageTest#seedRestart",
    "LanguageTest#afterRestart",
    "StackTest#seedRestart",
    "StackTest#afterRestart",
    "StackTest#filtered",
    "StackTest#trashRestore",
    "StackTest#failedMove",
    "StackTest#emptyFilterOnReturn",
    "StackTest#previewPixels",
    "StackTest#responseOnShelf",
    "CarouselTest#neighbours",
    "CarouselTest#interruptedOpen",
    "CarouselTest#wideCollections",
    "CarouselTest#paperReturn",
    "CarouselTest#paperLayers",
    "RotationTest#seedRestart",
    "RotationTest#afterRestart",
    "RotationTest#frozen",
    "RotationTest#importPhoto",
    "RotationTest#closeWithoutCapture",
    "NotebookTest#removeWithQueue",
    "SettingsTest#optionalInstructions",
    "SettingsTest#seedRestart",
    "SettingsTest#afterRestart",
    "SettingsTest#rotateMenu",
    "SettingsTest#retention",
    "SettingsTest#export",
    "ExportTest#saveAndCopy",
    "ExportTest#unavailable",
    "ExportTest#recreateDuringSave",
    "NotebookTest#lifecycle",
    "NotebookTest#independent",
    "NotebookTest#emptyBook",
    "NotebookTest#seedRestart",
    "NotebookTest#afterRestart",
    "MotionTest#comparison",
    "MotionTest#viewer",
    "MotionTest#transfer",
    "MotionTest#pendingRemoved",
    "MotionTest#singleViewerAndTrash",
    "MotionTest#shelfAndText",
    "MotionTest#pair",
    "MotionTest#single",
    "MotionTest#rapid",
    "MotionTest#swipeHints",
    "MotionTest#reversal",
    "MotionTest#status",
    "MotionTest#filter",
    "ScannerTest",
    "singlepage.Engine02Test",
    "singlepage.Engine03Test",
    "singlepage.Engine05Test",
    "singlepage.Fresh06Test",
    "singlepage.SinglePageTest",
    "ScanTorchTest",
    "FlowTest#nativeArchive",
    "FlowTest#explicitSpread",
    "RetentionTest",
    "QueueTest",
    "PageNumberTest#seedRestart",
    "PageNumberTest#afterRestart",
    "PageNumberTest#batch",
    "PageNumberTest#blank",
    "PageNumberTest#existingNumber",
    "PageNumberTest#badgeRussian",
    "PageNumberTest#badgeEnglish",
    "PageNumberTest#clearedBeforeOcr",
    "PageNumberTest#manualDuringOcr",
    "PageNumberTest#offlineAndUnknown",
    "DiagnosticTest#causes",
    "DiagnosticTest#afterRestart",
    "QueueUiTest#gesturesWhileSending",
    "QueueUiTest#stopFromNotice",
    "QueueUiTest#stopInSettingsWithoutNotifications",
    "QueueUiTest#changedDuringRequest",
    "QueueUiTest#seedRestart",
    "QueueUiTest#afterRestart",
    "IssueUiTest#inspect",
    "IssueUiTest#filtersAndSelection",
    "IssueUiTest#inNotebook",
    "IssueUiTest#legacyAndKey",
    "RetryTest#mixed",
    "RetryTest#afterRestart",
    "RetryTest#history",
    "RetryTest#trashDuringRetry",
    "EdgesTest#mixed",
    "ImageRatiosTest",
    "OverviewTest#naturalAspectOverview",
    "OverviewTest#extremeAspectTouchTargets",
    "OverviewTest#mixedLowerRowResize",
    "OverviewTest#stack",
    "OverviewTest#notebook",
    "OverviewTest#cancellations",
    "OverviewTest#singleton",
    "OverviewTest#filter",
    "OverviewTest#accessibility",
    "OverviewTest#resize",
    "DeckTest#gestures",
    "DeckTest#rotation",
    "DeckTest#allStates",
    "DeckTest#shelfAndBook",
    "DeckTest#confirmTrash",
    "DeckTest#largeCollection",
    "CameraTest#quickExplanation",
    "CameraTest#torch",
    "CameraTest#manualReviewAndRetry",
    "CameraTest#manualAndAutoRace",
    "CameraTest#landscapeCapture",
    "CameraTest#feedbackBeforeCropAndCommit",
    "CameraTest#feedbackThenCropFailureKeepsOriginal",
    "CameraTest#feedbackDiscardIsDurable",
    "CameraTest#blockedWriteAndRetry",
    "CameraTest#quickSelectionAndRetake",
    "CameraTest#reviewWhileSending",
    "CameraTest#archiveFlow",
    "CameraTest#importDuringSave",
    "CarouselTest#empty",
    "CarouselTest#edges",
    "CarouselTest#seedRestart",
    "CarouselTest#afterRestart",
    "CarouselTest#recent",
    "CarouselTest#renamedAndRestored",
)


def main():
    serial = os.environ.get("ANDROID_SERIAL", "")
    if not re.fullmatch(r"emulator-[0-9]+", serial):
        raise SystemExit("Укажи ANDROID_SERIAL виртуального телефона")
    adb = ["adb", "-s", serial]
    folder = ROOT / "mobile/android/app/build/outputs/apk"
    for name in ("debug/app-debug.apk", "androidTest/debug/app-debug-androidTest.apk"):
        subprocess.run([*adb, "install", "-r", folder / name], check=True)
    total = 0
    second_camera = os.environ.get("NAB_SECOND_CAMERA") == "1"
    groups = GROUPS + (
        ("CameraTest#twoPages", "CameraTest#feedbackTwoCaptures") if second_camera else ()
    )
    failed = []
    for group in groups:
        print(f"== {group} ==", flush=True)
        # Never reset preview or the user's release package.
        # A second instrumentation invocation kills the previous process.
        # Keep its SQLite archive for this recovery assertion only.
        if not group.endswith("#afterRestart"):
            subprocess.run([*adb, "shell", "pm", "clear", "app.notesbuddy.uitest"], check=True)
        args = [
            "am",
            "instrument",
            "-w",
            "-e",
            "camera",
            "true",
            "-e",
            "secondCamera",
            str(second_camera).lower(),
            "-e",
            "class",
            f"app.notesbuddy.{group}",
            "app.notesbuddy.uitest.test/androidx.test.runner.AndroidJUnitRunner",
        ]
        result = subprocess.check_output([*adb, "shell", *args], text=True, timeout=180)
        print(result, flush=True)
        match = re.search(r"OK \(([1-9]\d*) tests?\)", result)
        if not match or "FAILURES" in result:
            failed.append(group)
            continue
        total += int(match[1])
    if failed:
        raise SystemExit("Не прошли группы " + ", ".join(failed))
    print(f"Проверено {total} тестов в {len(groups)} группах")


if __name__ == "__main__":
    main()
