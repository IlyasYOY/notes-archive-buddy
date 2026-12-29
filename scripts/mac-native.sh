#!/bin/bash
set -euo pipefail
[[ $(uname -m) == arm64 && $1 =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]
out=output/macos
if [[ ${2:-0} == 1 ]]; then out="$out/$1"; fi
build=.build/native
mkdir -p "$out"
stage=$(mktemp -d "$out/.stage.XXXXXX")
name="Notes Archive Buddy.app"
app="$stage/$name"
contents="$app/Contents"
mkdir -p "$contents/MacOS" "$contents/Resources"
cp "$build/Notebook" "$contents/MacOS/"
cp "$build/book.icns" "$contents/Resources/"
cp -R native/Mac/en.lproj native/Mac/ru.lproj "$contents/Resources/"
plutil -lint "$contents"/Resources/*.lproj/*.strings
ditto --noextattr --norsrc "$build/dist/Processor" "$contents/Resources/Processor"
notices="$contents/Resources/Licenses"
mkdir -p "$notices"
cp LICENSE THIRD_PARTY_NOTICES.md LICENSES/*.txt "$notices/"
"$build/python/bin/python" scripts/mac_notices.py "$notices"
cp native/Mac/Info.plist "$contents/Info.plist"
plutil -insert CFBundleShortVersionString -string "$1" "$contents/Info.plist"
plutil -insert CFBundleVersion -string "$1" "$contents/Info.plist"
# The host's Homebrew interpreter may require a newer OS than the Swift window.
# Check the executable, embedded Python, extensions and libraries before replacing an app.
floor=$(plutil -extract LSMinimumSystemVersion raw "$contents/Info.plist")
find "$contents" -type f \( -name '*.so' -o -name '*.dylib' -o -name Python -o -perm -100 \) -print0 |
    xargs -0 otool -arch arm64 -l |
    awk -v target="$floor" '
        /:$/ { file=$0 }
        $1=="minos" && $2+0 > target+0 { print file, "requires macOS", $2 > "/dev/stderr"; bad=1 }
        END { exit bad }
    '
codesign --force --sign - "$app"
codesign --verify --strict --deep "$app"
# No development Python, working-directory dependency or access to the user's library.
processor="$PWD/$contents/Resources/Processor/Processor"
(cd / && env -i PATH=/usr/bin:/bin LC_CTYPE=UTF-8 "$processor" --probe </dev/null)

# Replace only a bundle produced by this target, after the new copy passed verification.
if [[ -e "$out/$name" ]]; then
    [[ ! -L "$out/$name" && $(plutil -extract CFBundleIdentifier raw "$out/$name/Contents/Info.plist") == app.notesbuddy.archive.mac ]]
    mv "$out/$name" "$stage/old.app"
fi
if ! mv "$app" "$out/$name"; then
    if [[ -d "$stage/old.app" ]]; then mv "$stage/old.app" "$out/$name"; fi
    exit 1
fi
if [[ -d "$stage/old.app" ]]; then rm -rf "$stage/old.app"; fi
rmdir "$stage"
printf 'Built · %s/%s/%s\n' "$PWD" "$out" "$name"
