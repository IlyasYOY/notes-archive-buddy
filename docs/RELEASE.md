# Releasing Notes Archive Buddy

## Before making the repository public

1. Check the origin of changes and the PR's CI results. Branch and PR checks run without signing keys. Merge the reviewed changes into private `main` first. Wait for checks on the final commit.
2. Repeat the audit of all remote branches, tags, PRs and messages, author email addresses, attachments, releases, artifacts and Actions logs. Look for images in deleted files and inside archives. Check every new illustration against the test data. Stop if you find personal notes. Squashing a PR does not erase earlier history. Review the [implications of changing visibility](https://docs.github.com/en/repositories/managing-your-repositorys-settings-and-features/managing-repository-settings/setting-repository-visibility).
3. Discuss findings with the owner before going public. Keep the raw report private. Rotate exposed keys first. Removing history, branches, tags, old runs or releases requires separate approval.
4. The owner decides whether to go public. Both new workflows skip signing and publishing while the repository is private. Changing visibility alone does not trigger publication.

## Enabling releases

Check branch protection for `main`, Actions permissions, separate `android-release` and `macos-release` environments restricted to `main`, and key availability. Keep trusted certificates unchanged for routine builds. Confirm the old workflow no longer runs. Check license notices and access to key backups.

Enable the relevant repository variables only with the owner's separate approval. The old `NAB_RELEASE_ENABLED` flag is unused. The first release requires a new reviewed push to public `main`. Do not push an empty commit to trigger a release.

### Android

- `NAB_PUBLIC_ANDROID=true` enables releases for changes listed in [android.yml](../.github/workflows/android.yml). Signing uses `NAB_STORE_BASE64`, `NAB_ALIAS`, `NAB_PASSWORD` and `NAB_KEY_PASSWORD` from the environment. A separate job without publishing permissions signs the APK.
- The build number is the run number plus 23. Check the highest APK build number already distributed before enabling releases. Recheck the offset and identifiers when changing workflows or transferring the repository. The `app.notesbuddy.preview` package is separate from `app.notesbuddy`.
- After checking the certificate, package, version and checksum, the automated release creates the `android-0.1.N` tag and updates `latest`. On a dedicated device with a fictional notebook, install the update over the previous signed APK. Never uninstall the app to make the test pass.

### macOS

- `NAB_PUBLIC_MACOS=true` enables signed DMG preparation in [macos.yml](../.github/workflows/macos.yml). The environment supplies `MAC_P12_BASE64` and `MAC_SIGNING_PASSWORD`. The app is locally signed without Apple notarization.
- Bump `MAC_LOCAL_VERSION` in the [client Makefile](../native/Mac/Makefile) before release. Wait for a successful push run on current `main`. The owner runs [Publish macOS release](../.github/workflows/macos-release.yml) with the version from `make mac-version` and the numeric macOS run ID. Actions retains the disk image for seven days.
- Publish the verified image. Checks cover source, run attempt, ZIP and DMG checksums, version, architecture and signature. The `macos-vX.Y.Z` tag does not take over `latest`. Inspect any leftover draft manually. Never replace a published tag or its files.

## Homebrew after release

The old Cask installed the browser prototype. Add the first native Cask in a separate PR after publishing the DMG. The generator checks the bundle before writing the definition.

```sh
set -eu
version=$(make -s mac-version)
mkdir -p Casks
tmp=$(mktemp)
bash scripts/mac-cask.sh "$version" > "$tmp"
ruby -c "$tmp"
mv "$tmp" Casks/notes-archive-buddy.rb
```

In the PR, compare the URL with the release and SHA-256 with `SHA256SUMS`. Check the identifier and minimum OS version. In a clean account without GitHub authentication, check [installation](../native/Mac/README.md#homebrew), `brew fetch --cask`, `brew audit --cask` and `brew livecheck --cask` using the fully qualified Cask name. At the next release, test upgrading and rolling back with a fictional archive. The first installation opens an empty profile. Subsequent updates must preserve the library, settings and pairing.
