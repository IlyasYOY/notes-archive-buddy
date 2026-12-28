#!/bin/bash
# Verify the published image without launching a customer app or touching user data.
set -euo pipefail
dmg=Notes-Archive-Buddy-macOS-arm64.dmg
dir=$1
version=$2
[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]
[[ $(cat "$dir/SHA256SUMS") == "$(cd "$dir" && shasum -a 256 "$dmg")" ]]
mount=$(mktemp -d)
trap 'hdiutil detach "$mount" >&2 || true; rmdir "$mount"' EXIT
hdiutil attach "$dir/$dmg" -readonly -nobrowse -mountpoint "$mount" >&2
app="$mount/Notes Archive Buddy.app"
plist="$app/Contents/Info.plist"
[[ $(plutil -extract CFBundleIdentifier raw "$plist") == app.notesbuddy.archive.mac ]]
[[ $(plutil -extract CFBundleShortVersionString raw "$plist") == "$version" ]]
[[ $(plutil -extract CFBundleVersion raw "$plist") == "$version" ]]
[[ $(plutil -extract CFBundleExecutable raw "$plist") == Notebook ]]
[[ $(plutil -extract LSMinimumSystemVersion raw "$plist") == 15.0 ]]
# Xcode 26.6 lipo treats every argument after -verify_arch as an architecture.
lipo "$app/Contents/MacOS/Notebook" -verify_arch arm64
codesign --verify --strict --deep "$app"
if [[ ${3:-} != --test-adhoc ]]; then
  cert=$(mktemp -d)
  codesign --display --extract-certificates="$cert/signing" "$app"
  [[ $(shasum -a 256 "$cert/signing0" | cut -d' ' -f1) == da8d8b2da7dde27b3b4616e917b29dbe3409823b6b46b47e02041cb5bbff8690 ]]
  rm -rf "$cert"
fi
