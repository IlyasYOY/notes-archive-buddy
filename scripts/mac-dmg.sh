#!/bin/bash
set -euo pipefail
app=$1
out=$2
version=$(plutil -extract CFBundleShortVersionString raw "$app/Contents/Info.plist")
codesign --verify --strict --deep "$app"
env -i PATH=/usr/bin:/bin LC_CTYPE=UTF-8 "$app/Contents/Resources/Processor/Processor" --probe </dev/null
mkdir -p "$out"
name=Notes-Archive-Buddy-macOS-arm64.dmg
hdiutil create -quiet -format UDZO -fs HFS+ -volname 'Notes Archive Buddy' -srcfolder "$app" "$out/$name"
(cd "$out" && shasum -a 256 "$name" > SHA256SUMS)
bash scripts/mac-verify.sh "$out" "$version" "${3:-}"
