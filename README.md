# Notes Archive Buddy

[![Android](https://github.com/IlyasYOY/notes-archive-buddy/actions/workflows/android.yml/badge.svg?branch=main)](https://github.com/IlyasYOY/notes-archive-buddy/actions/workflows/android.yml)
[![macOS](https://github.com/IlyasYOY/notes-archive-buddy/actions/workflows/macos.yml/badge.svg?branch=main)](https://github.com/IlyasYOY/notes-archive-buddy/actions/workflows/macos.yml)

Scan paper notebooks on your phone or Mac. The Android camera finds one page at a time, automatically or with a capture button, straightens it and keeps the original. Imported photos and the Mac scanner can also split two-page spreads. Scan a whole notebook first, then sort the pages in the Stack.

<table>
<tr><th>Android</th><th>macOS</th></tr>
<tr>
<td><img src="docs/images/android.png" alt="Stack preview in the Android notebook carousel" width="180"></td>
<td><img src="docs/images/macos.png" alt="Recent Scans showing six fictional pages on Mac" width="590"></td>
</tr>
</table>

The screenshots show a test build with a shared fictional library. **This project is under development.** Keep your paper originals and a separate backup of the archive.

## Getting started

**Settings → Language** defaults to **System** until you choose a language on this device. The app uses the first supported language in your system preferences and falls back to English if neither is listed. Choose **English** or **Русский** to override the system on this device. Changes take effect immediately and persist across restarts. Notes and recognition instructions keep their original language.

1. Install the [Android app](mobile/README.md) or the [Mac app via Homebrew](native/Mac/README.md#homebrew). Each works independently.
2. Open a test photo of a spread. Check the four corners, choose a spread or a single page and send the result to the Stack.
3. Create a notebook and move the pages into it. You can still view the original after adjusting the edges.
4. To keep both copies up to date, [pair the devices over Wi-Fi](docs/SYNC.md). The apps exchange changes while both are open on the same network. Emptying the shared Trash also affects both copies.

Scanning, importing and syncing require no API key. When you request handwriting recognition, the app sends the selected scans and instructions to the OpenAI API at your expense. The same request reads the text and any clear page number. Opening, importing or syncing a scan never starts recognition. [Learn what the apps store and share](PRIVACY.md).

## Installation and builds

### macOS via Homebrew

Requires Apple silicon and macOS 15 or later. Review the [Cask](Casks/notes-archive-buddy.rb) first. The app is locally signed and has no Apple notarization. Gatekeeper may block it.

```sh
brew tap ilyasyoy/notes-archive-buddy https://github.com/IlyasYOY/notes-archive-buddy.git
brew trust --cask ilyasyoy/notes-archive-buddy/notes-archive-buddy
brew install --cask --require-sha ilyasyoy/notes-archive-buddy/notes-archive-buddy
```

Skip `brew trust` if your version of Homebrew does not support it. See [updates, limitations and migration](native/Mac/README.md#homebrew).

### Building from source

| Client | Requirements | Run from the project root |
| --- | --- | --- |
| [Android](mobile/README.md#local-build) | Android 10+, arm64. Build with JDK 17, SDK 36, Node.js 22.11+, Make and uv | `make android-setup`, then `NAB_BUILD=26 make android-apk` |
| [Mac](native/Mac/README.md#running-the-app) | Apple silicon, macOS 15+, Swift 6.2+, Make and uv | `make setup-mac-native`, then `make mac-native` |

Setup downloads dependencies and the [orientation model](models.lock.json). In [Releases](https://github.com/IlyasYOY/notes-archive-buddy/releases), choose the APK for Android or the DMG for the native Mac app. Build from source if there is no suitable release yet. Older Mac ZIPs launch the browser prototype.

**Migrating on Mac.** The native app starts with an empty library. Previous archives stay on disk. Pair your phone again to sync. See [Homebrew installation and migration](native/Mac/README.md#homebrew).

## Development

`make setup` prepares the Python environment. `make check` runs offline tests and Ruff. The [contributing guide](CONTRIBUTING.md) covers client checks, including sync on an emulator.

[Architecture](docs/PRODUCT.md) · [Checks](docs/STATUS.md) · [Releases](docs/RELEASE.md) · [Report a bug](https://github.com/IlyasYOY/notes-archive-buddy/issues/new) · [Security](SECURITY.md) · [MIT](LICENSE) · [Third-party notices](THIRD_PARTY_NOTICES.md)
