cask "notes-archive-buddy" do
  version "0.1.2"
  sha256 "be50ecf8a117c327903176f50ea45b903c1bb37e58739dd5876566df95d1655c"

  url "https://github.com/IlyasYOY/notes-archive-buddy/releases/download/macos-v#{version}/Notes-Archive-Buddy-macOS-arm64.zip"
  name "Notes Archive Buddy"
  desc "Scan and organise paper notebooks in a local archive"
  homepage "https://github.com/IlyasYOY/notes-archive-buddy"

  depends_on arch: :arm64
  app "Notes Archive Buddy.app"
  uninstall quit: "app.notesbuddy.mac"
end
