# Data and privacy

Originals, scans and recognized text stay on the device. The app stores the API key separately using Android Keystore or macOS Keychain. Never publish your archive, exported ZIP, photos, diagnostic log, pairing invitation or keys.

## When data leaves the device

- **Sync.** Once you confirm pairing, the open apps automatically exchange archive data over the local network. The second copy includes originals, text and notebook instructions. API keys and the recognition queue stay local. Unpairing stops sync and preserves both copies. [Sync and shared Trash](docs/SYNC.md).
- **Recognition.** Only when you explicitly request recognition does the app send selected processed pages, instructions and request parameters to the OpenAI API. Your API key incurs charges. On Android, an eligible scan may also go to Decisions in a second paid request for the page number. Retrying can incur another charge. Scanning, opening, importing and syncing never initiate recognition. Review the [API data policies](https://platform.openai.com/docs/guides/your-data) before sending confidential notes.
- **Export.** Android backups and Mac library files contain readable data. Store them securely. Deleting records in the app does not erase existing backups.

Build tools download dependencies and the orientation model. Once installed, the app can process images without downloading the model again.
