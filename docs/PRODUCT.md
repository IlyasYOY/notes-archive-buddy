# How the archive works

Each client keeps a full copy of the archive and works independently. Scanning saves both the original and the processed pages. You can leave the notebook and page numbers unset during capture. Splitting a spread again preserves its history.

## From photo to text

1. Capture one full page at a time in the Android camera, automatically or with the explicit Capture page button. The scanner validates the full photograph against the current view and prepares one page locally. A deliberate spread can still be split locally through an explicit review action if a single page was not identified. Imports and the Mac scanner retain their existing local perspective correction, orientation detection and spread splitting.
2. New pages go into the Stack. Move them into a notebook and optionally choose a page as its cover.
3. Request recognition for selected pages. Each response belongs to a specific scan version. Adjusting edges or requesting recognition again must preserve previous results.
4. Once you confirm pairing, [sync](SYNC.md) transfers originals, pages, notebooks and recognized text. The paid request queue and keys stay on the device.

## Code map

- [Android](../mobile/README.md) uses React Native and TypeScript for the interface, Java and CameraX for capture and SQLite for the archive.
- [Mac](../native/Mac/README.md) uses SwiftUI and a bundled local engine. The [bridge](../scripts/mac_engine.py) accepts commands over standard streams. [Studio](../margin/studio.py) manages imports and library changes. [Vision](../native/Vision.swift) detects page edges on a downscaled copy in memory.
- The [log](../margin/sync_log.py), [store](../margin/sync_store.py) and [network layer](../margin/sync_net.py) implement Mac sync. Compatibility tests use a synthetic archive.
