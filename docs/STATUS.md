# Project status

Android and native Mac support offline notebook management, import, scanning, on-demand recognition and Wi-Fi sync between one pair of devices. The project is still a prototype. Keep a separate backup.

## What to check

- Start with `make setup && make check`. Tests process fictional pages and check edge adjustments, history, the queue and release safeguards.
- [Mac checks](../native/Mac/README.md#testing-with-synthetic-data) cover the window, app bundle, isolation from older archives and startup via Launch Services.
- [Phone checks](../mobile/README.md#emulator) use a dedicated test package. The [pairing test](SYNC.md#offline-checks) exercises pairing and repeated sync on an emulator.

### Required checks

Both `Android build and tests` and `macOS build and tests` must pass on the current PR. Each required check runs on Linux and accepts a skipped build only after [routing](../scripts/ci.py) explicitly selected `skip`. For a PR, CI checks both the changes since the merge base and the resulting merge against the base branch. For a push or merge group, CI compares the exact before and after commits. Renames count on both sides.

Mac-only changes in `native/` or known Mac scripts skip Android. Android-only changes in `mobile/` or known Android scripts skip Mac. Documentation alone skips both builds. Ruff still runs on Linux whenever the Mac build is skipped. Shared code, sync tests, shared CI, packaged notices, unknown paths and missing or empty diffs get both builds. Use **Run workflow** on either client for full verification without release signing. The [release guide](RELEASE.md) covers signed builds.

`make check` exercises routing, version selection and the required check's shell conditions in [test_ci.py](../tests/test_ci.py). Run `actionlint .github/workflows/*.yml` after editing workflows.

### Android scenarios

In `make android-test`, `CarouselTest#neighbours` checks that the adjacent notebook edge appears before you lift your finger. It also covers quick swipes, cancellation in both directions and tapping a departing cover. `CarouselTest#interruptedOpen` interrupts loading with Back and immediately reopens the Stack. In `CarouselTest#wideCollections`, the first page is in landscape orientation. The test checks page proportions when opening the Stack and Recent Scans, keyboard focus and returning to the same cover using both the arrow and the system Back button.

In `make android-test`, `MotionTest#swipeHints` checks screen pixels during a drag. Horizontal actions show an icon above the stack. Vertical drags turn pages without an icon in the stack and show the corresponding action icon in the viewer. The test covers diagonal movement, reversal and cancellation without sending or deleting a scan.

In `make android-test`, `PageNumberTest` and `QueueTest` use a mock API to check rotation, the auto label, manually editing and clearing a number, retaining text if Decisions fails and recovering the queue without repeating a request. In `make test-sync-android`, the Mac receives the automatic number and a manual edit takes precedence on the return trip. Sync never triggers recognition.

Synthetic tests cannot measure real handwriting recognition or handheld capture quality. Check distribution signatures, unauthenticated downloads and Homebrew installation for each [release](RELEASE.md).

## Interface language and optional instructions

On Android, `LanguageTest` in `make android-test` switches the interface in Settings, checks an active notification and its channel, then reopens the app in a new process. On macOS, `make test-mac-window` opens Settings with `⌘,`, changes the language, checks the menu and page counts, and relaunches the test app. `make test-mac-bundle` verifies the packaged language resources.

With no saved choice, verify that System selects the first supported language in the system list. In an isolated test profile, try German followed by Russian and English, then German alone. Expect Russian and then English. Verify that a manual choice survives a change in system language and a restart. Switch back to System to resume following the device.

Open Settings, add instructions, save and reopen. Clear the field, save again and verify it stays empty. Use the mock API to check that notebook instructions still apply independently. An exact match for the old built-in text is treated as an empty field. Edited text and past recognition results are preserved.

For a manual check, pair two test profiles with different interface languages. Switch languages while paired and compare notebook names, page text, prompts and archive revisions. Changing the interface should leave the archive and pairing intact and send no recognition requests.
