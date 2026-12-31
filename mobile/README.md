# Notes Archive Buddy for Android

A standalone phone app. Capture, rotation, browsing, sorting and restoring backups work offline without a Mac. The interface targets the outer screen of a folded phone.

## Installation

For arm64 devices running Android 10 or later, download [NotesArchiveBuddy.apk](https://github.com/IlyasYOY/notes-archive-buddy/releases/latest/download/NotesArchiveBuddy.apk). The [latest Android release](https://github.com/IlyasYOY/notes-archive-buddy/releases/latest) includes `SHA256SUMS` and `certificate.txt` alongside the APK. Open the APK in a file manager. If Android asks for installation permission, grant it only to that source.

To verify the download on Mac, save the APK and `SHA256SUMS` from the same release in one directory. Run `shasum -a 256 -c SHA256SUMS` there. If you have the Android SDK, check the signature with `apksigner verify --print-certs NotesArchiveBuddy.apk`. The SHA-256 certificate fingerprint must match `900882a94ced2cecc4457fddafae2baf739e3f31cf3af70f52c8f286e42ebd0c`.

The release package is `app.notesbuddy`. The local `app.notesbuddy.preview` build uses a separate archive and a debug signature. Installing the release alongside the preview does not transfer data. Uninstalling an app may delete its archive. Export a backup before updating.

## Notebooks

- Swipe horizontally through the cards. Tap a notebook to open it. To create one, swipe right from the first cover or left from the last and tap the plus card. An empty library shows a single plus card.
- The app starts on the first card. The carousel begins with the Stack, followed by favorites and other personal notebooks. Recent Scans comes last. Both the arrow and the system Back gesture return you from a collection or notebook to its card.
- The Stack holds all pages without a notebook, including recognized pages. Its card disappears when empty. Use **Move** to return a page to the Stack even when the card is hidden.
- The Stack and Recent Scans show one sheet, two sheets or a stack of three for three or more scans. Filters leave the thickness unchanged. Tapping opens the scan on top. Both collections remember their position separately for each filter during the current session.
- Filters appear only when both complete and incomplete pages exist. Moving or deleting the last match immediately shows all remaining pages. Recognition responses update page badges. The filtered set refreshes when you change filters or reopen the collection from the carousel.
- Press and hold a personal notebook cover to open the grid. Tap the star to move the notebook to the end of the favorites or back to the end of the regular group. Drag covers within each group. Leaving the grid keeps you on the same notebook. Order and favorites stay on this device outside the archive.
- Recent Scans appears after personal notebooks when at least one page is available. It includes pages from the Stack and notebooks, newest first, excluding covers and Trash. Moving a page keeps it here. Rotation, recognition and deletion affect the same page.

## Capturing and organizing pages

If the app stops after the capture vibration but before saving finishes, the validated original and its crop recipe remain in a local recovery journal. On the next launch the app completes the unfinished scan without another recognition request or duplicate archive entry.

For steady light, tap the lightning bolt at the top left before showing the page. **ON** means the torch is on. Tap again to turn it off. Switching cameras, opening review or import, closing the scanner or leaving the app turns it off. The button appears only when the active camera has a flash.

1. Tap the round camera button at the bottom of the carousel, allow camera access and show **one complete page**, leaving a little space around all four edges. Either phone orientation works. A sideways page needs independent, repeated writing-direction evidence and four clear physical edges; if the shape could equally be a spread (for example a blank wide rectangle), review the original instead. We look for a single leaf, not a spread or a piece of the adjacent page. The outline and status show whether the scanner needs light, focus or a steady frame. Losing the page or rotating the phone resets the stability timer.
2. **Auto** is on by default. The scanner checks the newest frame for motion before taking a full-resolution photo, then finds and validates the same page again on that photo. Wait for the green Captured message and one vibration before turning the page. At that point the exact original photograph is durable and its page has passed the still identity/quality check, even if perspective PNG encoding or saving is still running. A brief flight of that original towards the bottom-left stack makes capture visible; the pending spinner is not an archived page, and the stack updates only after the receipt. Reduce motion omits the flight. After saving, the scanner pauses for 1.5 seconds before the next exposure. You can turn Auto off and tap **Capture page** at any time; the manual shot independently finds the page. This is local capture/edge recognition, not paid text recognition. Review a manual capture, compare the original and scan, then Save or Retake. If a reliable page cannot be found, review the original and choose Retake or Keep photo (one full page). If the shot intentionally contains a spread, choose **Spread** in this review; only when both halves are identified does it offer two separate pages for explicit saving. The original is kept without invented boundaries. Saving a full original or deliberate spread returns to manual mode, since there is no verified single-page identity to suppress automatic duplicates. Turn Auto back on to continue.
3. The bottom-left thumbnail opens all Stack pages without a complete response, including earlier captures. Back returns to the camera. Closing the camera shows the Stack cover if there are new captures, otherwise the previous cover. Navigation waits for a frame being processed to finish saving. If saving fails, the pending scan stays reviewable so it can be saved again or discarded.
4. To import, tap the import arrow beside the capture button. Imported spreads can still be split by the existing local process. Choose a JPEG, PNG or HEIC up to 32 MiB. Import works without camera permission. Automatic capture pauses during selection and review. **Cancel** returns to the camera. **Save** opens the Stack on the new page with the filter cleared.
5. Each page keeps its scan proportions in the stack, even after rotation. Swipe down to send the top page to the bottom or up to bring the bottom page to the top. Pages cycle within the current filter without changing archive order. A quick flick turns one page. For a slow swipe, move about a quarter of the page height. Return your finger to the starting point before lifting to cancel. Tap to open the full page. Back and the system gesture put it back in place.

   In the Stack, a notebook or Recent Scans, pinch two fingers together on the top page to see the current pages in a grid. You can also use the **Page overview** accessibility action. Thumbnails keep the scan’s real proportions without extra borders or white backing; the wide screen shows four columns. Tap a thumbnail to bring that page to the top, or use Back to keep the previous page. Press and hold any thumbnail to start selecting pages where you are.

6. On an open page, swipe up to switch between scan and original. Swipe down to choose a notebook from the Stack or edit the page number inside a notebook. Pinch to zoom and pan with one finger. Horizontal swipes are disabled while zoomed in or in the selection grid. Text scrolls normally.
7. Press and hold the top page to open the grid with that page selected. Tap to toggle selection. Move selected pages to a notebook, request recognition or move them to Trash. In the Stack, notebooks and Recent Scans, crossed-out lines show pages without complete results, including queued, active and problematic pages. Lines with a checkmark show successfully recognized pages. Tap again to clear the filter.
8. Moving pages out of the Stack keeps you there while unsorted pages remain. Moving the last page or group to a notebook shows its cover in the carousel. Deleting the last pages opens the first available cover or the creation card.
9. In a notebook, tap the pencil and choose a page as its cover. That page stays hidden from the list until you replace or remove the cover. You can also do this while viewing the page.
10. Swipe left to move a page to Trash. Confirm the trash icon in the notebook editor to remove the entire notebook, including its cover and pages. Open Trash in Settings to restore items. A page deleted separately keeps its own status. Restoring it before the notebook returns it to the Stack. Manual cleanup requires confirmation. The original 30-day retention period applies until first pairing. Pairing makes cleanup manual for all Trash entries, even older ones. This persists after unpairing. A shared original stays while the other page needs it.

The single-page camera preserves original colors after straightening. For imports and an explicitly requested spread, the existing enhancement also preserves original colors when it detects a light label inside a mostly dark surface. This helps preserve faint writing on notebook covers. A small label or one touching the edge may go undetected. Choosing a cover later leaves the saved scan and original unchanged.

## Exporting one page

Open a page. The second button from the right in the top bar acts on the current tab.

- **Scan** — tap the download arrow to save the processed page.
- **Original** — the same arrow saves the full camera photo or imported image, which may include both sides of a spread.
- **Text** — the arrow changes to a copy icon. Tap it to copy the displayed Markdown, including any visible partial result. Copying never starts recognition.

For images, choose a name and location in the Android file picker. Both actions copy the stored bytes, including any embedded metadata. Rotating the view leaves the exported file unchanged. The button is disabled when the current image is unavailable or the Text tab has no recognized text.

## Recognition and backups

In Settings, open **Language** just above **Backups**. **System** follows your device by default. Selecting **English** or **Русский** changes the interface immediately and saves the choice on this device.

Capture and import run locally. Once paired, new entries sync automatically to the Mac over Wi-Fi. To request recognition, enter your key in Settings. Choose the model and reasoning level from the drop-down lists. Luna supports the **None** reasoning level. Switching to another model with **None** selected sets the level to **Medium**. The defaults are Luna, Medium and Fast off.

General instructions are optional. The field starts empty. Add instructions in Settings if needed, or clear the field and save to remove them. Each notebook can have its own instructions, even when the general field is empty.

Recognition incurs charges on your key even in preview builds. The OpenAI API receives the selected scan and instructions. One request per scan reads both the text and the page number. Opening, importing or syncing a scan never starts recognition.

A clear printed or handwritten page number can appear in gray to indicate automatic detection; manually entered numbers use the usual dark ink color. Check it against the scan. Swipe down in the viewer to correct it or clear the number. An explicit edit, including clearing the field, takes precedence. Android skips uncertain or missing numbers, covers, incomplete responses and numbers already used in the notebook, including variants with leading zeros. Moving a page while recognition is pending keeps its text but cancels automatic numbering for that attempt.

- Swipe a page right by a third of its width and release. For a page without a response or job, this requests recognition. For a complete or partial response, it opens the Markdown. Move your finger back to the center before releasing to cancel. The viewer also offers the original, manual numbering and previous versions.
- The circular arrow rotates the scan 90° counterclockwise. Text, status and number stay intact. The thumbnail and cover reflect the rotation. Scan and original files remain unchanged. The queue records the angle, model and instructions when you add a job. Rotation alone never starts recognition.
- An hourglass means waiting, a spinner means processing, a checkmark with text means ready, a yellow sign means a partial response and a red triangle means an error. Unrequested pages have no badge. Tap a red or yellow badge to see why, read any available fragment, open Settings or retry. The Text tab shows the same explanation.
- **Details** shows known facts about the attempt. **Copy Diagnostics** copies only those lines. Older versions may have no recorded reason. Without a confirmed response, resending may incur another charge.
- **Recognize Selected** immediately queues new pages and retries failed or partial attempts. The app checks the scan version and latest attempt before queuing. It skips pages with complete responses or active jobs. Previous fragments stay readable during retries and after errors. Replaced results move to history.
- Keep scanning, minimize the app or turn off the screen. To stop the queue after the current request, use the notification or Settings. Stopping clears waiting jobs and keeps the active request’s text without assigning a new number. Use Settings if notifications are disabled. After a network interruption, only unsent jobs resume when connectivity and Android restrictions permit. After force-stopping the app, check the queue in Settings.
- In Settings, create a ZIP or merge a backup into the archive. ZIPs contain unencrypted photos and text, including history and Trash. Store them securely. Backups exclude the key, jobs and attempt diagnostics. The app reads v1, v2 and v3 and writes v3. Keep a reference backup in the old format before updating. Restoring a new ZIP requires a build with v3 support.

## Sharing diagnostics

Open Settings, tap **Export Logs** and choose a destination in the Android system dialog. You can inspect `Notes-Logs-….json` before manually attaching it to a message. Saving works offline. The log includes the build version and up to 1024 event codes from the last seven days. It excludes photos, notebook names, page text, the key, instructions, paths and system log contents. Diagnostics stay separate from the ZIP. If an error predates the update, repeat the action to log it.

## Syncing with Mac

On the Notebooks screen, tap the arrows to the left of the gear. The camera opens directly in the sync panel. Point it at the QR code on the Mac and confirm the matching code on the computer. Once connected, the arrows open status and pairing controls. Keep the app open and the phone unlocked. Away from the shared network, the archive works locally. [Merge rules, shared Trash and troubleshooting](../docs/SYNC.md).

With a VPN active, the app uses the system route to the Mac on the same Wi-Fi subnet. The VPN must allow local network access. [Testing with a VPN and a separate test archive](../docs/SYNC.md#testing-a-vpn-over-wi-fi-on-a-phone).

Search and inner-screen layouts are deferred.

## Local build

You need JDK 17, Android SDK platform 36 and Build Tools 35.0.0, Node.js 22.11+ with npm, Make and uv. Export `ANDROID_HOME` and `JAVA_HOME`. Run commands from the project root.

```sh
make android-setup
make android-check
NAB_BUILD=26 make android-apk
```

The APK is at `mobile/android/app/build/outputs/apk/preview/app-preview.apk`. The standalone build bundles JavaScript, the orientation model for imports, and the single-page boundary model. Startup requires no Metro server. The build downloads [PP-LCNet](https://huggingface.co/PaddlePaddle/PP-LCNet_x1_0_doc_ori_onnx) weights by revision and verifies them against `models.lock.json` before packaging (Apache-2.0). The Android-only [DocAligner 1.1.1](https://github.com/DocsaidLab/DocAligner) page model is pinned independently by size and SHA-256 in [mobile/models.lock.json](models.lock.json). Keep weights out of Git.

- React Native and TypeScript handle screens, page versions and archive merging. `Session` serializes commands and checks the archive version. `Store` keeps the log, immutable image references and request state in SQLite. `Requests` and `RecognitionService` process the queue independently of the camera and UI. After restart, a saved response applies once. If delivery is uncertain, you must request a retry manually. Before pairing, `Expiry` clears expired Trash entries via WorkManager. Pairing disables this job and records manual cleanup in SQLite. Startup removes unfinished captures and canceled previews.
- `Scanner` owns CameraX and the archive receipt lifecycle. The isolated `singlepage` package contains DocAligner inference, single-leaf geometry and quality checks, temporal stability and duplicate suppression, sensor-space mapping, verified image-feature registration and fresh-frame confirmation. `ScanGuide` draws the outline and hold bar. The single-page camera prepares a full photograph and one perspective-corrected PNG. The existing `Vision` path still handles imported pages, color enhancement and spread splitting; the camera does not run OCR.
- Android uses Java modules for CameraX, OpenCV, ONNX Runtime, Android Keystore and the system file picker. Opening the scanner requests camera access. Microphone permission is unnecessary.
- Backups include `archive.json` and photos. Checks cover names, sizes, checksums, versions and references. Resolve conflicting edits to one field through **Review Changes** on the Notebooks screen. Independent photos of the same entry count as separate pages.

## Emulator

Prepare a disposable API 36 AVD. This example uses a local Mac profile. The test command clears only the dedicated `app.notesbuddy.uitest` package on the specified emulator. For a new virtual camera, create the fixture before starting the AVD.

Quick swipe tests are sensitive to rendering delays. Try a different emulator graphics mode if necessary.

```sh
make android-fixture
emulator @Phone_API_36 -port 5584 -read-only -no-snapshot -no-window -no-audio -gpu swiftshader_indirect -camera-front imagefile:"$PWD/var/camera-next.jpg" -camera-back imagefile:"$PWD/var/camera.jpg"
```

After boot, run `NAB_BUILD=26 NAB_SECOND_CAMERA=1 ANDROID_SERIAL=emulator-5584 make android-test` in another terminal. Tests use a virtual camera, fictional pages, a mock API and separate storage. Without a second camera, omit `NAB_SECOND_CAMERA=1` and start the emulator with `-camera-front none`. This skips only the scenario that uses two distinct single-page camera inputs. Groups run in separate processes. The database persists between `seedRestart` and `afterRestart` to test queue recovery.

- `StackTest` checks sorting down to the last page, filters, restoration, write failure and returning to the correct cover after moving pages.
- `CameraTest` covers automatic capture, the manual button and retake, concurrent auto/manual capture, the torch, quick viewing and waiting for a save before importing. To test separate failure and deliberate spread scenes, restart a disposable AVD with `var/camera-blank.jpg` or `var/camera-spread.jpg` as the back camera, install the same test APKs, clear only `app.notesbuddy.uitest`, then invoke `CameraTest#manualNoPage` or `CameraTest#manualSpread` with instrumentation argument `camera=true`. `FlowTest#explicitSpread` also exercises the exact legacy split output independently. `ScanTorchTest` checks the controller independently. The emulator tests simulate the LED.
- `CarouselTest` covers creation at both ends, favorites, order after restart, restoration and actions on recent scans.
- `DiagnosticTest`, `IssueUiTest` and `RetryTest` cover error handling, state after restart, the clipboard, selection and mock API call counts.
- `EdgesTest` checks visibility of all four edge markers, absence of extra margins and error button placement.
- `OverviewTest` covers two-finger gestures, page focus, holding a thumbnail after scrolling, filters, cancellation and rotation.
- `MotionTest` covers cycling through the stack, opening pages, viewer gestures, moving pages, hiding unavailable filters and status changes during gestures.
- `NotebookTest` and `RetentionTest` check covers, Trash and retention periods.
- `SettingsTest` checks settings and log export.
- `ExportTest` saves a photo and scan through the Android picker and checks the clipboard on the test emulator. Use a fresh AVD with Downloads selected and host clipboard sharing off.
- `RotationTest` checks files and rotation across restarts, queued image pixels and importing a page or spread without camera permission, including canceling the preview.

For a different virtual camera field of view, adjust margins in `scripts/android_assets.py`.

For upgrade testing, use `FlowTest#previewUpdate` with `preview` set to `seed` before upgrading or `check` after installing over the previous build. Add `-e release true` to check the main package. Use an empty disposable emulator with a test spread.

### Testing with a Mac webcam

Choose a camera number from `emulator -webcam-list`. Here the built-in Mac camera is `webcam0`. Start the emulator in a separate window with access to that camera.

```sh
emulator @Phone_API_36 -port 5586 -read-only -no-snapshot -no-audio -camera-front none -camera-back webcam0
```

Once Android boots, run these commands from the project root in another terminal.

```sh
NAB_BUILD=26 make android-apk
adb -s emulator-5586 install -r mobile/android/app/build/outputs/apk/preview/app-preview.apk
adb -s emulator-5586 shell am start -n app.notesbuddy.preview/app.notesbuddy.MainActivity
```

Tap the camera icon in Notebooks. Grant camera access if Android or macOS prompts you. Closing the emulator discards this disposable session. For automated tests, use a separate emulator with a fictional image.

## Release

See the [release guide](../docs/RELEASE.md) for signing, versioning and upgrade checks.
