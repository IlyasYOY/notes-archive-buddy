#!/bin/bash
set -euo pipefail
[[ $(uname -m) == arm64 && ${MAC_VERSION:-} =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]
name='Notes Archive Buddy'
out=.build/macos
mkdir -p "$out/book.iconset"
swift -module-cache-path .build/clang scripts/mac-icon.swift
iconutil -c icns "$out/book.iconset"
uv run --offline --no-sync python -m PyInstaller --noconfirm --clean --windowed --onedir \
  --name "$name" --icon "$PWD/$out/book.icns" --osx-bundle-identifier app.notesbuddy.mac \
  --specpath "$out" --distpath "$out/dist" --workpath "$out/work" --paths "$PWD" \
  --add-data "$PWD/web:web" --add-data "$PWD/models.lock.json:." \
  --add-data "$PWD/var/models/orientation/inference.onnx:models/orientation" \
  --add-data "$PWD/var/models/orientation/inference.yml:models/orientation" \
  --add-binary "$PWD/.build/keychain:.build" --add-binary "$PWD/.build/vision:.build" \
  --hidden-import margin.read_image --collect-binaries onnxruntime \
  --exclude-module torch --exclude-module transformers --exclude-module playwright \
  scripts/mac_app.py
app="$out/dist/$name.app"
plist="$app/Contents/Info.plist"
plutil -replace CFBundleShortVersionString -string "$MAC_VERSION" "$plist"
plutil -replace CFBundleVersion -string "$MAC_VERSION" "$plist"
plutil -replace LSUIElement -bool YES "$plist"
codesign --force --sign - "$app"
"$app/Contents/MacOS/$name" --smoke-test
ditto -c -k --keepParent "$app" "$out/unsigned.zip"
