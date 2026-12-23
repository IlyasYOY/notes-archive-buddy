#!/bin/bash
set -euo pipefail
version=$1
[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]
zip=.build/macos/Notes-Archive-Buddy-macOS-arm64.zip
digest=$(shasum -a 256 "$zip" | cut -d' ' -f1)
mkdir -p Casks
cat > Casks/notes-archive-buddy.rb <<EOF
cask "notes-archive-buddy" do
  version "$version"
  sha256 "$digest"

  url "https://github.com/IlyasYOY/notes-archive-buddy/releases/download/macos-v#{version}/Notes-Archive-Buddy-macOS-arm64.zip"
  name "Notes Archive Buddy"
  desc "Scan and organise paper notebooks in a local archive"
  homepage "https://github.com/IlyasYOY/notes-archive-buddy"

  depends_on arch: :arm64
  app "Notes Archive Buddy.app"
  uninstall quit: "app.notesbuddy.mac"
end
EOF
