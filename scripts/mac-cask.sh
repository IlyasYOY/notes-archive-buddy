#!/bin/bash
# Generate on stdout only after checking the actual published DMG.
set -euo pipefail
version=${1:?macOS version required}
[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]
dir=$(mktemp -d)
trap 'rm -rf "$dir"' EXIT
gh release download "macos-v$version" -R IlyasYOY/notes-archive-buddy \
  -p Notes-Archive-Buddy-macOS-arm64.dmg -p SHA256SUMS -D "$dir"
bash scripts/mac-verify.sh "$dir" "$version"
uv run --no-project --offline --no-cache python scripts/release.py cask "$version" "$dir"
