cask "notes-archive-buddy" do
  version "0.1.3"
  sha256 "d9cc5ec7bda0e0d9e1c3119889529581a1a5864dcc000d422f93ff3912c2a450"

  url "https://github.com/IlyasYOY/notes-archive-buddy/releases/download/macos-v#{version}/Notes-Archive-Buddy-macOS-arm64.zip"
  name "Notes Archive Buddy"
  desc "Scan and organise paper notebooks in a local archive"
  homepage "https://github.com/IlyasYOY/notes-archive-buddy"

  depends_on arch: :arm64
  app "Notes Archive Buddy.app"
  uninstall quit: "app.notesbuddy.mac"
end
