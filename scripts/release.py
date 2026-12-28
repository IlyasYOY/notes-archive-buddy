"""Publication checks shared by CI and the local Cask generator. Standard library only."""

import hashlib
import json
import os
import re
import subprocess
import sys
import zipfile
from pathlib import Path

REPO = "IlyasYOY/notes-archive-buddy"
DMG = "Notes-Archive-Buddy-macOS-arm64.dmg"
APK = "NotesArchiveBuddy.apk"
SUMS = "SHA256SUMS"
ROOT = Path(__file__).resolve().parents[1]


def require(condition, message):
    if not condition:
        raise ValueError(message)


def digest(path):
    h = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def version(value):
    require(
        re.fullmatch(r"(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)", value, re.ASCII),
        "Invalid version",
    )
    return tuple(map(int, value.split(".")))


def api(endpoint):
    return json.loads(subprocess.check_output(["gh", "api", f"repos/{REPO}/{endpoint}"]))


def current():
    sha = os.environ["GITHUB_SHA"]
    require(
        os.environ["GITHUB_REPOSITORY"] == REPO and os.environ["GITHUB_REF"] == "refs/heads/main",
        "Unexpected source",
    )
    require(api("git/ref/heads/main")["object"]["sha"] == sha, "main advanced")
    return sha


def verify(folder, name):
    path = folder / name
    require(not path.is_symlink() and path.is_file() and path.stat().st_size, "Missing package")
    value = digest(path)
    require((folder / SUMS).read_text().strip() == f"{value}  {name}", "Checksum mismatch")
    return value


def select(run, artifacts, sha, release):
    version(release)
    require(
        run["path"] == ".github/workflows/macos.yml"
        and run["head_branch"] == "main"
        and run["event"] == "push"
        and run["conclusion"] == "success"
        and run["head_sha"] == sha
        and run["head_repository"]["full_name"] == REPO,
        "Untrusted build",
    )
    expected = f"mac-{release}-{run['run_attempt']}"
    matches = [a for a in artifacts if a["name"] == expected and not a["expired"]]
    require(len(matches) == 1, "No unique signed package for this attempt")
    return matches[0]


def fetch(run_id, release):
    require(re.fullmatch("[1-9][0-9]*", run_id), "Invalid run id")
    run = f"actions/runs/{run_id}"
    item = select(api(run), api(run + "/artifacts?per_page=100")["artifacts"], current(), release)
    path = Path("signed.zip")
    with path.open("xb") as out:
        subprocess.run(
            ["gh", "api", f"repos/{REPO}/actions/artifacts/{item['id']}/zip"],
            stdout=out,
            check=True,
        )
    require("sha256:" + digest(path) == item["digest"], "Artifact digest mismatch")
    with zipfile.ZipFile(path) as z:
        require(sorted(z.namelist()) == sorted([DMG, SUMS]), "Unexpected files")
        z.extractall()
    verify(Path.cwd(), DMG)


def check_tags(tags, prefix, release):
    target = version(release)
    for tag in tags:
        if tag.startswith(prefix):
            require(version(tag[len(prefix) :]) < target, "Version already used or superseded")


def publish(platform, release):
    require(platform in ("android", "macos"), "Unknown platform")
    mac = platform == "macos"
    prefix = "macos-v" if mac else "android-"
    name = DMG if mac else APK
    verify(Path.cwd(), name)
    files = [name, SUMS] if mac else [name, SUMS, "certificate.txt"]
    tags = subprocess.check_output(
        ["gh", "api", "--paginate", f"repos/{REPO}/tags?per_page=100", "--jq", ".[].name"],
        text=True,
    )
    check_tags(tags.splitlines(), prefix, release)
    tag = prefix + release
    sha = current()
    guide = f"https://github.com/{REPO}/blob/{tag}"
    notes = (
        "**Apple Silicon · macOS 15+**\n\n"
        f"Скачайте `{DMG}` и перенесите приложение в «Программы». "
        "Подпись локальная, без нотариального заверения Apple. macOS может заблокировать запуск.\n\n"
        "При первом переходе на нативную версию создаётся пустая библиотека. "
        "Старые архивы остаются на диске. Свяжите телефон заново.\n\n"
        f"[Установка и переход со старой версии]({guide}/native/Mac/README.md#homebrew)"
        if mac
        else "**Android 10+ · arm64**\n\n"
        f"Скачайте `{APK}` и откройте его на телефоне. Перед обновлением сохраните "
        "резервную копию архива. Установите новую версию поверх предыдущей.\n\n"
        f"[Проверка загрузки и подписи]({guide}/mobile/README.md#установка)"
    )
    notes += f" · [Синхронизация по Wi-Fi]({guide}/docs/SYNC.md)"
    cmd = ["gh", "release"]
    subprocess.run(
        [
            *cmd,
            "create",
            tag,
            *files,
            "--draft",
            "--repo",
            REPO,
            "--target",
            sha,
            "--title",
            tag,
            "--notes",
            notes,
        ],
        check=True,
    )
    info = json.loads(
        subprocess.check_output(
            [*cmd, "view", tag, "--repo", REPO, "--json", "assets,isDraft,targetCommitish"]
        )
    )
    require(info["isDraft"] and info["targetCommitish"] == sha, "Unexpected draft")
    require(
        {a["name"]: a["digest"] for a in info["assets"]}
        == {f: "sha256:" + digest(Path(f)) for f in files},
        "Uploaded asset mismatch",
    )
    current()
    subprocess.run(
        [
            *cmd,
            "edit",
            tag,
            "--repo",
            REPO,
            "--draft=false",
            "--latest=" + ("false" if mac else "true"),
        ],
        check=True,
    )


def cask(release, folder):
    version(release)
    checksum = verify(Path(folder), DMG)
    template = (ROOT / "scripts/notes-archive-buddy.rb.in").read_text()
    print(template.replace("@VERSION@", release).replace("@SHA256@", checksum), end="")


if __name__ == "__main__":
    {"fetch": fetch, "publish": publish, "cask": cask}[sys.argv[1]](*sys.argv[2:])
