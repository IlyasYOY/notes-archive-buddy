# Proposing a change

Describe the scenario, expected outcome and actual behavior. Use a fictional spread for demonstrations. Report security issues [privately](SECURITY.md).

| Area | Run from the project root |
| --- | --- |
| Shared logic, import, releases | `make setup`, then `make check` |
| Recognition without keys or network access | `make test-model` |
| [Android](mobile/README.md) | `make android-setup`, then `make android-check android-apk` |
| [Native Mac](native/Mac/README.md) | `make setup-mac-native`, then `make MAC_VERSIONED=1 test-mac-native` |
| [Device sync](docs/SYNC.md#offline-checks) | `make test-sync-local`, then `make test-sync-android` on a dedicated emulator |

Use uv and Python 3.12. Synthetic pages require Arial or DejaVu Sans. macOS tests require Apple silicon and a graphical session. Dependency setup requires network access. Keep personal data, physical cameras and paid APIs out of automated tests.

Include check results and any skipped scenarios in the PR. If you change file formats or sync, test both platforms, including a restart. [Release procedures](docs/RELEASE.md) are separate from PR checks.
