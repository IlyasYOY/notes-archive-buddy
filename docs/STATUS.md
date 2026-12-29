# Project status

Android and native Mac support offline notebook management, import, scanning, on-demand recognition and Wi-Fi sync between one pair of devices. The project is still a prototype. Keep a separate backup.

## What to check

- Start with `make setup && make check`. Tests process fictional pages and check edge adjustments, history, the queue and release safeguards.
- [Mac checks](../native/Mac/README.md#testing-with-synthetic-data) cover the window, app bundle, isolation from older archives and startup via Launch Services.
- [Phone checks](../mobile/README.md#emulator) use a dedicated test package. The [pairing test](SYNC.md#offline-checks) exercises pairing and repeated sync on an emulator.

In `make android-test`, `CarouselTest#neighbours` checks that the adjacent notebook edge appears before you lift your finger. It also covers quick swipes, cancellation in both directions and tapping a departing cover. `CarouselTest#interruptedOpen` interrupts loading with Back and immediately reopens the Stack. In `CarouselTest#wideCollections`, the first page is in landscape orientation. The test checks page proportions when opening the Stack and Recent Scans, keyboard focus and returning to the same cover using both the arrow and the system Back button.

In `make android-test`, `PageNumberTest` and `QueueTest` use a mock API to check rotation, the auto label, manually editing and clearing a number, retaining text if Decisions fails and recovering the queue without repeating a request. In `make test-sync-android`, the Mac receives the automatic number and a manual edit takes precedence on the return trip. Sync never triggers recognition.

Synthetic tests cannot measure real handwriting recognition or handheld capture quality. Check distribution signatures, unauthenticated downloads and Homebrew installation for each [release](RELEASE.md).
