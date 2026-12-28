cask "notes-archive-buddy" do
  version "0.3.2"
  sha256 "172282829e9754e89c5828c7fb9a00338b72440950901b722de8fd79413abf6a"

  url "https://github.com/IlyasYOY/notes-archive-buddy/releases/download/macos-v#{version}/Notes-Archive-Buddy-macOS-arm64.dmg"
  name "Notes Archive Buddy"
  desc "Scan and organise paper notebooks in a local archive"
  homepage "https://github.com/IlyasYOY/notes-archive-buddy"

  livecheck do
    url :homepage
    regex(/^macos-v(\d+\.\d+\.\d+)$/i)
    strategy :git
  end

  depends_on arch: :arm64
  depends_on macos: :sequoia

  app "Notes Archive Buddy.app"

  uninstall quit: "app.notesbuddy.archive.mac"
end
