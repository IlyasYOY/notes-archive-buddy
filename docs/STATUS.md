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

The Android single-page camera uses the 0.6 standalone scanning prototype algorithms: local page-boundary model, one-page quality guards, stability plus actual fresh-frame confirmation, full-resolution still re-detection, sensor-space calibration and distributed image-feature identity verification. Curved-page dewarping is not included. The old import path is unchanged. The Mac camera is described separately below. A deliberate spread can be split in a failed single-page review only after the explicit Spread action and two-page preview, not automatically.

`singlepage.Engine02Test`, `Engine03Test`, `Engine05Test`, `Fresh06Test` and `SinglePageTest` verify synthetic stream geometry, different pages, blank/spread rejection, actual square pages, low contrast, stale frames, slow-result timing, motion, manual still preparation, exact original preservation and un-cropped full-photo fallback without invoking OCR. `CameraTest#manualReviewAndRetry` exercises the UI with Auto disabled, manual capture, original/scan review, retake and save; `CameraTest#manualNoPage` runs separately with `var/camera-blank.jpg` to exercise Keep photo. `CameraTest#manualSpread` runs separately against `var/camera-spread.jpg`; it and `FlowTest#explicitSpread` check explicit two-page preparation, review, and no automatic split. `CameraTest#manualAndAutoRace` checks that a concurrent auto/manual shot yields one archive commit. `CameraTest#landscapeCapture` exercises landscape auto capture and manual review. Native tests reject rotated seamless spreads and ambiguous wide blank images. Other camera tests exercise single-page auto capture, duplicate suppression, torch, save failure/retry, import during save, and switching virtual lenses. No real Fold or real notebook material is used by these tests.

On the emulator, `WifiTest` in `make test-sync-android` compares the size and position of the first letter of Sync and Settings. It checks that both system bars match the screen and request dark icons after camera permission is denied, after pairing and on return to Notebooks. The run without `NAB_QR_AVD` also checks the live preview before supplying the test invitation. With `NAB_QR_AVD`, CameraX reads the invitation directly from the virtual camera.

In `make android-test`, `SettingsTest` and `LanguageTest` sample the header and both system bars with the Model, Reasoning level and Language menus open. They check the shared tint, icon contrast settings and the return to the original background after selection or Back.

In `make android-test`, `OverviewTest` injects two touchscreen pointers into the open Stack and a notebook with 1, 20 or 100 synthetic pages. It checks the page ID after scrolling and tapping, the held thumbnail’s bounds and checked state, and transition frames for both entry paths. It also checks Back, rotation, filters, parallel movement, pinch-out, reversal and cancellation. The accessibility test activates the custom action with reduced motion. The resize test changes the available width during a pinch and after scrolling. Both run without modifying system settings. The archive revision and mock request count must stay unchanged.

In `make android-test`, `CameraTest#torch` opens the scanner from Notebooks and uses a simulated rear light with the virtual camera. It checks both button states, rotation, backgrounding, review and exit. With a second camera it also checks switching lenses and capturing another spread. `ScanTorchTest` covers repeated taps, disconnection, delayed results, failed commands and external switch-off. Verifying the LED and exposure on paper requires a phone.

In `make android-test`, `ScannerTest` checks that white and cream labels on dark blue and charcoal covers retain their colors. It also checks bright covers, dim paper with a reflection and shadowed pages with a bright edge in four orientations. These synthetic tests exercise image processing only. They cannot measure exposure on a phone.

In `make android-test`, `ExportTest` opens the viewer from the Stack, checks the same button changes action in place across tabs in portrait and landscape, compares downloaded JPEG and PNG files against the archive by SHA-256 and checks the visible Markdown against the emulator clipboard. It covers a separate original preview, a mismatched storage extension, picker cancellation, rotation, missing media and loss of the source during export. `ExportTest#recreateDuringSave` destroys and recreates the app activity behind the picker for both images and simulates a result without a pending source. Use a disposable emulator with clipboard sharing off and the default Downloads destination.

In `make android-test`, `CarouselTest#neighbours` checks that the adjacent notebook edge appears before you lift your finger. It also covers quick swipes, cancellation in both directions and tapping a departing cover. `CarouselTest#interruptedOpen` interrupts loading with Back and immediately reopens the Stack. In `CarouselTest#wideCollections`, the first page is in landscape orientation. The test checks page proportions when opening the Stack and Recent Scans, keyboard focus and returning to the same cover using both the arrow and the system Back button.

In `make android-test`, `MotionTest#swipeHints` checks screen pixels during a drag. Horizontal actions show an icon above the stack. Vertical drags turn pages without an icon in the stack and show the corresponding action icon in the viewer. The test covers diagonal movement, reversal and cancellation without sending or deleting a scan.

In `make android-test`, `PageNumberTest` and `QueueTest` cover single-request numbering, rotation, the auto label, edits and explicit clearing. `QueueUiTest#seedRestart` and `#afterRestart` use two Android processes and synthetic SQLite rows from the previous queue format. They verify one archive revision per saved answer, no replay after uncertain delivery and one dispatch with the original options for the unsent job. A saved separate number survives and an interrupted lookup leaves the number blank even if the OCR header contains digits. This exercise does not install an older APK. Stopping from Settings or the notification drops waiting jobs and keeps the current text without assigning a new number. In `make test-sync-android`, the Mac receives the automatic number and a manual edit takes precedence on the return trip. Sync never triggers recognition.

Synthetic tests cannot measure real handwriting recognition or handheld capture quality. Check distribution signatures, unauthenticated downloads and Homebrew installation for each [release](RELEASE.md).

### macOS single-page capture

`make setup-mac-native` pins the same DocAligner 1.1.1 weights as the Android POC in a [Mac-only model lock](../native/Mac/page-model.lock.json). The exact Mac-only capture/model paths skip Android CI unless a genuine common input changes. Shared notices and CI policy still trigger verification, but do not publish Android for a Mac-only capture change. `tests/test_mac_single.py` exercises the actual model with synthetic one-page, 4K low-contrast, all four physical rotations in a fixed camera viewport, rotated spread with and without a fold, clipped, duplicate and changed-page inputs; the test requires the pinned model. It checks a bounded provisional search (at most 1 s), strict newer-frame confirmation on fixed geometry without repeating global search (800 ms commit age limit), an independent full JPEG check, preservation of original bytes, no archive write before a manual Save, and Retry. The independent physical-edge test rejects a thin printed box. `make test-mac-window` exercises the scanner through an injected fixture video source, including legacy spread import/read (not camera capture), single-only manual crop/retain-original, manual review, automatic capture, a deliberately delayed 620 ms detector (including a page turn during analysis and an expired confirmation), failed-boundary fallback and stop during a pending archive write. No camera or paid service is used. Actual webcam exposure, optical resolution and handwritten-page accuracy still require an owner-approved physical check.

### Checking page numbers

Run `make android-fixture` after setup to generate 24 JPEGs and `truth.json` under `mobile/android/app/src/androidTest/assets/numbers/`. The [generator](../scripts/android_assets.py) uses printed digits and hand-drawn stroke paths, rotations, dates, list items, a cover, a blank page, missing or ambiguous numbers, a partially hidden number and a bogus instruction. Keep the labels out of the prompt. The last sheet visibly says `007` but the first sheet already has `7` in this notebook.

In `make android-test`, `PageNumberTest#batch` selects the entire notebook in the UI. The mock returns scripted headers. The test expects 24 distinct calls for 24 images, retained text, one cover hint and 15 assigned numbers. This verifies the app's handling of responses. Model accuracy remains unknown.

**Optional paid comparison for the owner only.** Agree on a budget before running either arm. Use the same frozen JPEGs in manifest order and a fresh test notebook per run. Keep the same model, effort, service tier, empty optional prompts and orientation. Record the exact builds and date. Compare Android 0.1.60 (`aef71bda`, OCR plus eligible Decisions calls) with this build (OCR alone). Use one attempt per sheet in each arm, no retries. The two arms together can cost up to 72 requests. Do not send personal scans or labels.

Record each returned candidate before the archive checks and the final automatic number separately. Compare candidates with `visible` (16 numbered sheets) and final values with `assigned` (15 eligible sheets). Match strings exactly, including leading zeros. Report the counts alongside each ratio.

- Precision equals correct assignments divided by all assignments. Report it as undefined if none were assigned.
- Coverage equals correct assignments divided by eligible sheets. Count missed numbers and wrong digits separately.
- Count assignments on the nine sheets that must stay blank, including the duplicate. Report these errors separately from wrong digits on eligible sheets.
- Compare request counts, cost, elapsed time, incomplete responses and missing text. Inspect each disagreement before release. A small synthetic sample cannot establish accuracy on real notebooks.

## Interface language and optional instructions

On Android, `LanguageTest` in `make android-test` checks the drop-down between Save Settings and Backups, selects all three language options and dismisses the menu with Back. It checks the unsaved reasoning level, an active notification and its channel, then reopens the app in a new process. On macOS, `make test-mac-window` opens Settings with `⌘,`, changes the language, checks the menu and page counts, and relaunches the test app. `make test-mac-bundle` verifies the packaged language resources.

With no saved choice, verify that System selects the first supported language in the system list. In an isolated test profile, try German followed by Russian and English, then German alone. Expect Russian and then English. Verify that a manual choice survives a change in system language and a restart. Switch back to System to resume following the device.

Open Settings, add instructions, save and reopen. Clear the field, save again and verify it stays empty. Use the mock API to check that notebook instructions still apply independently. An exact match for the old built-in text is treated as an empty field. Edited text and past recognition results are preserved.

For a manual check, pair two test profiles with different interface languages. Switch languages while paired and compare notebook names, page text, prompts and archive revisions. Changing the interface should leave the archive and pairing intact and send no recognition requests.
