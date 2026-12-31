"""Route client CI from the event's immutable commits. No API access for PRs."""

import json
import os
import re
import subprocess
import sys
from pathlib import Path

from scripts import release

# Only skip known documentation. THIRD_PARTY_NOTICES.md ships in both apps.
DOCS = {
    b".github/ISSUE_TEMPLATE.md",
    b"AGENTS.md",
    b"CONTRIBUTING.md",
    b"PRIVACY.md",
    b"README.md",
    b"SECURITY.md",
    b"native/Mac/README.md",
    b"mobile/README.md",
}

MAC_ONLY = {
    b".github/workflows/macos.yml",
    b".github/workflows/macos-release.yml",
    b"scripts/mac-cask.sh",
    b"scripts/mac-dmg.sh",
    b"scripts/mac-icon.swift",
    b"scripts/mac-native.sh",
    b"scripts/mac-sign.sh",
    b"scripts/mac-verify.sh",
    # The Python capture session is used by the native Mac/legacy local
    # engine. Android builds/fixtures import files, vision and fixtures,
    # not capture or the Mac-specific scanner/model modules.
    b"margin/capture.py",
    b"margin/mac_single.py",
    b"margin/mac_scan.py",
    b"margin/mac_edges.py",
    b"margin/mac_models.py",
    b"tests/test_mac_single.py",
    b"scripts/mac_engine.py",
    b"scripts/mac_notices.py",
    b"scripts/mac_test.py",
    b"tests/test_mac_engine.py",
    b"tests/test_mac_scan.py",
    b"scripts/notes-archive-buddy.rb.in",
    b"Casks/notes-archive-buddy.rb",
}

ANDROID_ONLY = {
    b".github/workflows/android.yml",
    b"scripts/android_assets.py",
    b"scripts/android_test.py",
}


def git(*args):
    return subprocess.check_output(["git", *args], stderr=subprocess.PIPE)


def endpoints(event, payload, sha):
    if event == "pull_request":
        pr = payload["pull_request"]
        base, head = pr["base"]["sha"], pr["head"]["sha"]
    elif event == "push":
        base, head = payload["before"], payload["after"]
    elif event == "merge_group":
        group = payload["merge_group"]
        base, head = group["base_sha"], group["head_sha"]
    else:
        raise ValueError("No diff for this event")

    for rev in (base, head):
        if not re.fullmatch("[0-9a-f]{40}", rev) or rev == "0" * 40:
            raise ValueError("No commit")
    if event == "pull_request":
        # Ambiguous ancestry must not pick an arbitrary merge base.
        (base,) = git("merge-base", "--all", base, head).decode("ascii").splitlines()
    elif head != sha:
        raise ValueError("Unexpected checkout")
    return base, head


def changed(base, head):
    # NUL preserves every filename. A move must show both deletion and addition.
    diff = git(
        "diff", "--name-only", "-z", "--no-renames", "--ignore-submodules=none", base, head, "--"
    )
    if not diff.endswith(b"\0"):
        raise ValueError("Empty or incomplete diff")
    return set(diff[:-1].split(b"\0"))


def documentation(path):
    return path in DOCS or re.fullmatch(rb"docs/[^/]+\.md|docs/images/[^/]+\.png", path)


def android_release_input(path):
    # Keep automatic publication narrower than verification. A shared
    # notice/CI change can require both builds alongside Mac-specific
    # processing, but must not publish an Android artifact by itself.
    if path in MAC_ONLY:
        return False
    return (
        path.startswith((b"mobile/", b"margin/"))
        or re.fullmatch(rb"scripts/android_[^/]*\.py", path)
        or path
        in {b"scripts/release.py", b"Makefile", b"models.lock.json", b"uv.lock", b"pyproject.toml"}
    )


def plan(event, payload, sha, client):
    if event == "workflow_dispatch":
        return "test"
    try:
        paths = changed(*endpoints(event, payload, sha))
        # Also check the tested merge in case upstream renamed a file.
        if event == "pull_request":
            if not re.fullmatch("[0-9a-f]{40}", sha):
                raise ValueError("Missing merge SHA")
            paths.update(changed(payload["pull_request"]["base"]["sha"], sha))
    except (KeyError, TypeError, ValueError, OSError, subprocess.CalledProcessError):
        print("Cannot establish exact change set, running tests.")
        return "test"

    paths = {path for path in paths if not documentation(path)}
    if client == "macos":
        if all(path.startswith(b"mobile/") or path in ANDROID_ONLY for path in paths):
            return "skip"
    elif client == "android":
        if all(path.startswith(b"native/") or path in MAC_ONLY for path in paths):
            return "skip"
        if event == "push" and any(android_release_input(path) for path in paths):
            return "release"
    else:
        raise ValueError("Unknown client")
    return "test"


def candidate(sha):
    """Only called on a trusted public main push, including a full rerun."""
    if release.api("git/ref/heads/main")["object"]["sha"] != sha:
        return None
    value = subprocess.check_output(["make", "-s", "mac-version"], text=True).strip()
    target = release.version(value)
    tags = subprocess.check_output(
        ["gh", "api", "--paginate", f"repos/{release.REPO}/tags?per_page=100", "--jq", ".[].name"],
        text=True,
    )
    for tag in tags.splitlines():
        if tag.startswith("macos-v") and release.version(tag.removeprefix("macos-v")) >= target:
            return None
    return value


if __name__ == "__main__":
    sha = os.environ["GITHUB_SHA"]
    if sys.argv[1] in {"macos", "android"}:
        event = os.environ["GITHUB_EVENT_NAME"]
        payload = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_bytes())
        result = plan(event, payload, sha, sys.argv[1])
        print(f"{sys.argv[1]} plan for {event} at {sha}: {result}")
        with open(os.environ["GITHUB_OUTPUT"], "a") as output:
            print(f"plan={result}", file=output)
    elif sys.argv[1] == "candidate":
        if value := candidate(sha):
            with open(os.environ["GITHUB_OUTPUT"], "a") as output:
                print(f"version={value}", file=output)
        else:
            print("No unpublished macOS version at the current main SHA.")
    else:
        raise SystemExit("Expected macos, android or candidate")
