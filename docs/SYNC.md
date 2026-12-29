# Wi-Fi sync between Android and Mac

[Android](../mobile/README.md) · [macOS](../native/Mac/README.md) · [Test coverage](STATUS.md)

Android and the native Mac app support one pair. Both store the entire archive. You can keep scanning and organizing notebooks offline. Sync only requires a shared Wi-Fi network that allows direct connections between devices. You need neither internet access nor an account.

## First connection

1. Try a few fictional pages first. If either device already holds important notes, back up each archive separately. On Android, export a ZIP from Settings. On Mac, quit with ⌘Q and copy the entire `~/Library/Application Support/app.notesbuddy.archive.mac/var/sessions/` directory, including hidden files. Keep the backups private. Android preview builds have a separate archive from the regular app.
2. Join the same network on both devices. On Mac, click the arrows above Trash or next to the button that shows the sidebar. Allow local network access if prompted.
3. On Android, tap the arrows to the left of the gear in the Notebooks header. Allow camera access if prompted. Point the camera at the code on the Mac. The QR code works once and expires in two minutes.
4. Compare the eight characters on both screens. If they match, click **Codes Match** on the Mac. Sync starts automatically. If they differ, cancel pairing and generate a new QR code.

Keep the Android app open and the phone unlocked. You can minimize the Mac window. Closing it, switching apps on the phone or losing Wi-Fi pauses sync. The devices resume automatically when you return. The arrows rotate while transferring changes. A checkmark briefly confirms success. Background checks without changes are silent. Tap the arrows to see the last sync time or choose **Sync Now**.

## What merges

| Action | Result on both devices |
| --- | --- |
| Capture a spread on the phone and add a photo on the Mac | Both originals and their scans appear in the archive. Two independent photos of the same page stay separate. |
| Create “Trip” and “ trip ” | Pages end up in one notebook. Matching ignores case and surrounding spaces. Renaming carries over to the other device. A notebook in Trash stays separate until restored. |
| Rotate a page offline and enter its number on the other device | Both edits survive. If both edits affect the same field, such as setting the number to 12 and later to 14, 14 wins. |
| Request recognition for a scan | The other device receives the resulting Markdown, including saved partial responses and the link to the scan version. |
| Move a notebook to Trash and restore it | Pages deleted together return together. Pages deleted separately beforehand stay in Trash. |

Sync transfers originals (including HEIC with a compatible viewing copy), scans, history, capture dates, notebooks, colors, covers, notebook instructions, page placement, numbers and rotation. Global model settings, API keys, the recognition queue, diagnostics and viewing position stay local. Sync never starts recognition.

**Trash is shared.** Pairing disables automatic 30-day cleanup on Android, even for older entries. Cleanup stays manual after unpairing. Once confirmed, emptying Trash removes the corresponding entries on both devices at the next sync. A shared original stays as long as any page needs it. An old copy or a late model response cannot bring back a deleted page. Explicitly restoring it on the other device after cleanup may bring it back if the files still exist there. Keep separate backups.

## Unpairing and pairing again

Tap the arrows on either device and select **Unpair**. Confirm to stop sync. Both archive copies remain intact. The other device receives notice on the next connection, usually within seconds. You can now generate a new QR code.

If the other device is unavailable, an hourglass appears. When both apps reopen on the same network, they finish unpairing automatically, even after a restart. A network error alone never breaks the pair.

If an earlier version left a pairing behind, select **Unpair** and then **Forget on This Device** on the device that still has the pairing record. This also helps if the other device is lost or confirmation never arrived. After forgetting locally, unpair the other device separately if it still has the old record. Update both apps for automatic unpairing.

## If sync does not start

- If you use a VPN, check that it allows local network connections. Android 0.1.22 and later can work with such a VPN enabled. If Android denies the connection, check permissions and VPN settings. A network failure alone does not require a new QR code. Generate a new invitation if the old one expires.
- Check that both apps are open, the phone is unlocked and both devices are on the same IPv4 Wi-Fi subnet. Guest networks with client isolation may block direct connections.
- Check local network access and incoming connections on Mac, phone permissions and Keychain access. Automatic discovery after an address change requires Bonjour (mDNS). If the router blocks discovery and the address changes, pair again.
- Finish any edits, imports or captures. Free up space on both devices as needed. Wait for the next attempt or tap **Sync Now**.

## How sync works

The phone checks that the Mac address is on the physical Wi-Fi subnet when reading the QR code, reconnecting and discovering the device. Without a VPN, the app binds the connection to Wi-Fi. With a VPN over Wi-Fi, Android chooses the route. Sync stops if the system reports cellular transport for the VPN, Wi-Fi loss or a Mac address outside the subnet. The VPN controls routing and its rules may block local addresses.

The Mac service listens only on the Wi-Fi address during pairing or while paired. The phone verifies the Mac certificate against the QR code. After confirmation, the apps use mutual TLS certificate verification, macOS Keychain and Android Keystore. Bonjour advertises a technical identifier without notebook names.

The [log](../margin/sync_log.py) tracks earlier versions of each field. A successor to a known version takes precedence. For independent edits, the clients compare save times, then identifiers. Clock differences offline can change the apparent order of independent actions. For two older versions without edit times, a populated value wins. If both have different populated values, the Mac value wins. Alternatives remain in history.

When changes exist, the devices compare identifiers and file lists. They transfer missing records and files, checking available space before transfer and checksums and the local archive version before applying changes. A version change triggers another comparison. Verified files can be reused after interruption. Each side commits changes locally. The next connection completes an interrupted sync.

## Offline checks

Set up the macOS and Android environments. Use a dedicated test emulator with Wi-Fi and host access via `10.0.2.2`. Run these commands from the project root.

```sh
make check
make test-model
make android-check
make test-sync-local
make MAC_VERSIONED=1 test-mac-native
NAB_BUILD=26 ANDROID_SERIAL=emulator-5584 make test-sync-android
```

The last command installs and clears only `app.notesbuddy.uitest` on the specified emulator. The test starts the embedded preview and passes a simulated QR scan result to the pairing handler. The Mac uses a temporary archive and a test key store.

To exercise the CameraX QR scanner, free port 5584 and run the following command. It starts the `Phone_API_36` profile in read-only mode with a test image as the camera source and shuts down the emulator afterward. The test covers denying camera access, reopening with permission, unpairing while the Mac is temporarily unavailable and reconnecting.

```sh
NAB_BUILD=26 NAB_QR_AVD=Phone_API_36 ANDROID_SERIAL=emulator-5584 make test-sync-android
```

## Testing a VPN over Wi-Fi on a phone

Connect one test phone over USB with debugging enabled, an active VPN and access to the Mac on the same private Wi-Fi network. Check the model with `adb -d shell getprop ro.product.model`. The build requires the Android SDK in `ANDROID_HOME` and Build Tools 35.0.0.

```sh
NAB_BUILD=26 NAB_USB_MODEL="$(adb -d shell getprop ro.product.model)" make test-sync-vpn
```

The test refuses to start if `app.notesbuddy.uitest` or its test package is already installed. It installs both temporary packages, sends the QR image over USB to the test decoder and compares codes. File transfers use Wi-Fi. The test then unpairs from the phone, pairs with a new QR code and unpairs from the Mac. The Mac uses a temporary directory and in-memory keys. The test removes the packages it installed. It leaves the regular archive, lock screen and camera alone.

To check the embedded preview with the owner's consent, unlock the phone and prefix the command with `NAB_FOLD_CAMERA=1`. The test opens the camera in a separate app, waits for frames to appear, closes it and opens it again. Pairing uses a test QR code decoded from a file. The test then checks sync, Trash, unpairing from the phone, pairing again and unpairing from the Mac. It saves no frames. Optical scanning from the computer display and rediscovery after a Mac address change require separate checks.
