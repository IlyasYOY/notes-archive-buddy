# Notes Archive Buddy for macOS

A local app for Macs with Apple silicon running macOS 15 or later. The app alone handles viewing, importing, automatic capture and editing.

## Running the app

Run `make setup-mac-native` once from the project root. You need Command Line Tools with Swift 6.2 or later, Make and uv. Setup installs dependencies from `uv.lock` and verifies the orientation model and the pinned DocAligner 1.1.1 page-boundary model. Missing files require a network connection. The project stays on Python 3.12. For packaging and window tests, uv sets up a separate Python 3.13 in `.build/native/python/`. This lets the build check the minimum macOS version of every bundled library independently of Homebrew's Python build.

```sh
make mac-native
open "output/macos/Notes Archive Buddy.app"
```

You can also double-click the same file in Finder. The bundle includes all dependencies, including Python, the Vision adapter, the orientation model and the DocAligner page-boundary model. The local ad hoc signature is for debugging on this Mac. Quit the running copy with `⌘Q` before rebuilding. `make mac-native` checks the new bundle before replacing the previous one.

If the previous build is running, use `make MAC_VERSIONED=1 mac-native` to build into a separate `output/macos/0.3.2/` directory. Quit the old copy with `⌘Q` before launching the new one. Only one instance can use an archive at a time.

Start by trying **Open Photo** with a fictional page. You need neither a key nor camera access. Choose a JPEG, PNG or HEIC up to 32 MiB and 52 MP. Drag the corners to the paper edges, rotate if needed or choose **Entire Photo**. Click **Add to Stack** to save. Canceling leaves the archive unchanged.

## Homebrew

Requires Apple silicon and macOS 15 or later. Review the Cask in the repository before trusting it in Homebrew. Skip `brew trust` if your version of Homebrew does not support it. The installer DMG is available in [macOS releases](https://github.com/IlyasYOY/notes-archive-buddy/releases). The [Cask](../../Casks/notes-archive-buddy.rb) lists its version and checksum. The app is locally signed without Apple notarization. If Gatekeeper blocks the downloaded app, build it from source.

```sh
brew tap ilyasyoy/notes-archive-buddy https://github.com/IlyasYOY/notes-archive-buddy.git
brew trust --cask ilyasyoy/notes-archive-buddy/notes-archive-buddy
brew install --cask --require-sha ilyasyoy/notes-archive-buddy/notes-archive-buddy
```

To update, quit the app, run `brew update`, then `brew upgrade --cask ilyasyoy/notes-archive-buddy/notes-archive-buddy`. To uninstall, run `brew uninstall --cask notes-archive-buddy`. The Cask leaves the archive in place.

**If you previously installed NAB or a local build**, keep the apps and separate backups of the data directories. Quit both versions. Uninstall any old Cask through Homebrew without `--zap`. For a manual installation, move the previous bundle from Applications to a backup folder. If the tap uses SSH, check `brew tap-info ilyasyoy/notes-archive-buddy` after uninstalling the old Cask. Reconnect the tap using `brew untap ilyasyoy/notes-archive-buddy` and the HTTPS command above.

The new profile starts empty. Archives from both earlier versions stay in place. Enter the key again and set up pairing again. If the phone still has an old pairing, [remove it](../../docs/SYNC.md#unpairing-and-pairing-again), then pair the devices. Once you confirm, notebooks from the phone appear on the Mac.

To roll back, quit the app, back up the new library, uninstall only the new Cask and restore the previous app from backup. Avoid replacing the archive automatically. You may have added entries since the backup.

## Library

- The **Stack** holds pages without a notebook. Move them from the page menu or select several first. The same menu can create a notebook for the selection. Moving the last page out of the Stack opens the destination notebook.
- **Recent Scans** shows pages from the Stack and notebooks, newest captures first. The left page of a spread comes first. Moving a page preserves its number, original and text.
- Use the notebook menu to edit its name, color and model instructions. Favorites come first. The window remembers your position in each collection for each filter.
- **All / With Text / Without Text** appears when both groups exist. Partial responses count as text. Empty responses count as no text. Recognition updates badges while keeping the current group stable until you change filters or reopen the collection. Deleting or moving the last match immediately shows all remaining pages.
- Hover over a thumbnail and click the circle at the top left to select it. After the first selection, circles appear on the other pages and group actions appear above the grid. Click the image itself to open the scan. The sidebar shows page counts.
- Choose **Set as Cover** in the page menu. The cover appears beside the notebook name and is excluded from the page count. Open it from the notebook menu. Replacing a cover returns the previous page to the notebook with its number and text.
- **Trash** holds deleted pages and notebooks until you restore them or manually empty it. Once confirmed, cleanup also affects the paired copy.
- Open **[Wi-Fi sync](../../docs/SYNC.md)** with the arrows above Trash. When the sidebar is hidden, the arrows sit beside the button that reveals it. Before pairing, the panel shows a QR code. Afterward it shows status and pairing controls. Once you confirm pairing, both open apps automatically merge their archives. Minimizing the window is fine. Closing it pauses sync.

| Action | Control |
|---|---|
| Create a notebook | `⌘N` |
| Open a photo | `⌘O` |
| Start the scanner | `⇧⌘S` |
| Open Settings | `⌘,` |
| Toggle the sidebar | `⌃⌘S` |
| Open a page | Click its thumbnail |
| Turn pages | Arrows at the top of the window or `←` and `→` |
| Return to thumbnails | `⌘[` or `Esc` |
| Select multiple pages | `⌘`-click, `Shift` for a range, `⌘A` for all pages visible under the current filter |
| Move to Trash | `Delete` |
| Zoom in | Double-click, pinch or use the buttons below the scan |
| Close and reopen the window | `⌘W`, then the Dock icon or `⌘1` |

## Scanning and rotation

**Scan** activates the camera. macOS asks for permission on first use. Choose a source if several cameras are available. The app records no audio.

The camera captures one page at a time. Center one leaf and show all four edges. A physically rotated portrait page can be captured when the content orientation independently corroborates it. An ambiguous landscape sheet or rotated spread with no reliable orientation evidence goes to the explicit crop editor rather than guessing. The local DocAligner model finds the boundary; quality, geometry, a persistent interior fold and independent edge evidence reject clipped, blurry or two-page candidates. Low-contrast localization can use CLAHE, bounded context crops or Hough line candidates, but validation and the final crop use original pixels only. The camera needs a sufficiently large, sharp page in its actual video stream. The local orientation model helps distinguish a rotated page from a spread and orient the confirmed still; no experimental curvature correction is applied.

When **Auto Capture** is on, the preview must remain steady and a strictly newer frame must corroborate the same page's geometry and ink before saving. The progress bar, green outline and hourglass indicate holding, confirming and processing. The independently localized full JPEG is preserved and warped to a single scan. Wait for the green checkmark before turning the page. The next automatic capture is delayed 1.5 seconds; a double arrow means the page was already captured. No camera setting switches to spread capture.

Turn Auto Capture off for manual scanning. Click **Capture Page** even without a detected outline. The next fresh frame is held for review, with Scan and Original tabs. Save to commit the scan, Retry to discard it, or Adjust Manually to open the original in the existing crop editor. If no reliable boundary is found, the original remains available for adjustment, not automatic archival. Manual camera adjustment can crop one leaf or keep the entire original as one item; it never automatically splits a spread. Existing spread archives and deliberate legacy file import remain supported. No recognition request or API key is used by capture.

Click the cross at the top right or press `Esc` to stop capture. Hiding or minimizing the window or losing the camera also stops the source. The app waits for any write in progress and updates the Stack.

The **Scan** tab shows the processed page. Rotate Left immediately saves a 90° counterclockwise turn. The number, notebook, text, adjacent page and original stay intact. View previous splits, if any, from **Split History**.

## Text and settings

The **Text** tab shows only Markdown at any window width. Select and copy text as needed. If several responses exist, choose one at the top. **Original** shows the shared frame or the imported file. Edit or clear the paper page number in the page menu.

The top right of each thumbnail shows status. It stays empty until the first request. An hourglass means queued, a spinning arc means active, lines with a checkmark mean text is ready and crossed-out lines mean an empty response. Click the amber partial-response badge or red error triangle for details.

New OpenAI requests incur charges. In Settings, choose a model, set the reasoning level and turn Fast on or off. The optional general instructions field starts empty. Enter your own instructions or clear the field and save to remove them. Notebook instructions also work on their own. The app stores the key in the local macOS Keychain under `Notes Archive Buddy Local`, account `OpenAI API`. Leaving the field blank keeps the existing key.

Confirming **Recognize** authorizes sending a processed PNG of one side and the instructions. The app reuses a previous complete result for identical pixels and settings. Groups run one page at a time and include only pages without a previous response. You can browse the library during a request. Editing is temporarily unavailable. Progress appears above **Trash** or on the sidebar button when collapsed. If other pages are queued, the square inside a circle cancels waiting jobs. The active request finishes and the app saves its response. The current tab stays open. An error or partial response stops the queue. Sending does not resume automatically after a restart.

## Data locations

- The local build stores notebooks, originals, scans, split history and responses in `~/Library/Application Support/app.notesbuddy.archive.mac/var/sessions/`. Responses go into `ocr/` alongside the corresponding scan version. Before backing up, quit the app and copy the entire directory, including hidden files.
- The former NAB menu app uses `~/Library/Application Support/Notes Archive Buddy/var/`. The older local build uses `~/Library/Application Support/Notes Archive Buddy Local/var/`. Neither version participates in sync.
- The window communicates with a child process through standard input and output pipes. [mac_engine.py](../../scripts/mac_engine.py) implements the protocol and archive lock. No browser or browser HTTP server starts. For pairing, the engine opens a separate TLS socket only on the Wi-Fi address.

## Testing with synthetic data

```sh
make check
make test-model
make test-mac-native
```

`test-model` mocks the API and needs no keys. `test-mac-native` runs three checks in a graphical Mac session.

| Command | Coverage |
|---|---|
| `make test-mac-window` | SwiftUI, mouse and keyboard, legacy import and viewing of five synthetic spreads, a one-page fixture camera and stopping during a write, rotation, window layout comparisons, mock API and Keychain |
| `make test-mac-bundle` | Bundled engine, temporary home directory, JPEG, PNG, HEIC, rebuilding and reading a fictional legacy archive |
| `make test-mac-launch` | Launching the built app via Launch Services with a temporary archive, Dock presence and termination of both processes |

Test window screenshots go into `var/acceptance/macos/` outside Git. These checks cannot measure handheld capture or real handwriting recognition quality.
