#!/bin/bash
# Sign the prepared app in an isolated keychain. Never change user trust settings.
set -euo pipefail
umask 077
: "${MAC_P12_BASE64:?missing signing identity}" "${MAC_SIGNING_PASSWORD:?missing signing password}"
out=.build/macos
work=$(mktemp -d)
keychain="$work/signing.keychain-db"
cleanup() {
  if [[ -f "$work/search-list" ]]; then
    security list-keychains -d user -s "${previous[@]}"
  fi
  security delete-keychain "$keychain" >/dev/null 2>&1 || true
  rm -rf "$work"
}
trap cleanup EXIT
ssl="$(brew --prefix openssl@3)/bin/openssl"
# Convert the encrypted backup to the import format supported by security(1).
# Use a one-time password for the temporary keychain and import.
export IMPORT_PASS="$("$ssl" rand -hex 24)"
printf %s "$MAC_P12_BASE64" | base64 -D > "$work/backup.p12"
"$ssl" pkcs12 -in "$work/backup.p12" -passin env:MAC_SIGNING_PASSWORD -nokeys -out "$work/cert.pem"
"$ssl" pkcs12 -in "$work/backup.p12" -passin env:MAC_SIGNING_PASSWORD -nocerts -passout env:MAC_SIGNING_PASSWORD -out "$work/key.pem"
"$ssl" pkcs12 -export -macalg sha1 -keypbe PBE-SHA1-3DES -certpbe PBE-SHA1-3DES -in "$work/cert.pem" -inkey "$work/key.pem" -passin env:MAC_SIGNING_PASSWORD -passout env:IMPORT_PASS -out "$work/import.p12"
unset MAC_SIGNING_PASSWORD MAC_P12_BASE64
# Hosted macOS runners do not automatically search custom keychains.
if [[ ${GITHUB_ACTIONS:-} == true ]]; then
  previous=()
  while IFS= read -r path; do
    previous+=("$path")
  done < <(security list-keychains -d user | sed -E 's/^[[:space:]]*"//;s/"$//')
  touch "$work/search-list"
fi
security create-keychain -p "$IMPORT_PASS" "$keychain"
if [[ -f "$work/search-list" ]]; then
  security list-keychains -d user -s "$keychain" "${previous[@]}"
fi
security unlock-keychain -p "$IMPORT_PASS" "$keychain"
security import "$work/import.p12" -k "$keychain" -P "$IMPORT_PASS" -T /usr/bin/codesign
rm -f "$work/import.p12"
echo "Grant signing access in temporary keychain"
security set-key-partition-list -S apple-tool:,apple:,codesign: -k "$IMPORT_PASS" "$keychain" >/dev/null
unset IMPORT_PASS
ditto -x -k "$out/unsigned.zip" "$work"
app="$work/Notes Archive Buddy.app"
echo "Sign application"
codesign --force --deep --timestamp=none --keychain "$keychain" --sign 'Notes Archive Buddy Local Signing' "$app"
codesign --verify --strict --deep "$app"
codesign --display --extract-certificates="$work/cert" "$app"
test "$(shasum -a 256 "$work/cert0" | cut -d' ' -f1)" = da8d8b2da7dde27b3b4616e917b29dbe3409823b6b46b47e02041cb5bbff8690
zip=Notes-Archive-Buddy-macOS-arm64.zip
ditto -c -k --keepParent "$app" "$out/$zip"
(cd "$out" && shasum -a 256 "$zip" > SHA256SUMS)
