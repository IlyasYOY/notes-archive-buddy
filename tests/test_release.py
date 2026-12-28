"""Exercise publication guards without GitHub credentials or a signing identity."""

import hashlib
import subprocess

import pytest

from scripts import release as r


def test_cask_uses_verified_release(tmp_path, capsys):
    data = b"synthetic package"
    (tmp_path / r.DMG).write_bytes(data)
    sha = hashlib.sha256(data).hexdigest()
    (tmp_path / r.SUMS).write_text(f"{sha}  {r.DMG}\n")
    r.cask("0.3.1", tmp_path)
    text = capsys.readouterr().out
    assert sha in text and 'version "0.3.1"' in text
    assert "macos-v#{version}/" + r.DMG in text
    assert "app.notesbuddy.archive.mac" in text
    (tmp_path / r.DMG).write_bytes(b"changed")
    with pytest.raises(ValueError, match="Checksum"):
        r.cask("0.3.1", tmp_path)


def test_trust_only_current_push_and_attempt():
    run = dict(
        path=".github/workflows/macos.yml",
        head_branch="main",
        event="push",
        conclusion="success",
        head_sha="abc",
        head_repository={"full_name": r.REPO},
        run_attempt=2,
    )
    package = dict(name="mac-0.3.1-2", expired=False)
    assert r.select(run, [package], "abc", "0.3.1") == package
    for override in [
        dict(head_branch="topic"),
        dict(event="pull_request"),
        dict(head_sha="def"),
        dict(run_attempt=3),
        dict(head_repository={"full_name": "other/fork"}),
        dict(conclusion="cancelled"),
        dict(path="android.yml"),
    ]:
        with pytest.raises(ValueError):
            r.select(run | override, [package], "abc", "0.3.1")
    for artifacts in [[], [package, package], [dict(package, expired=True)]]:
        with pytest.raises(ValueError):
            r.select(run, artifacts, "abc", "0.3.1")


@pytest.mark.parametrize(
    "value", ["0.1.23", "0.1.9", "0.1.03", "0.1.24/extra", "0.1.24\n", "0.1.x"]
)
def test_refuse_existing_older_or_malformed_tags(value):
    with pytest.raises(ValueError):
        r.check_tags(["android-0.1.23", "macos-v0.3.1"], "android-", value)


def test_release_must_match_main_and_uploaded_bytes(tmp_path, monkeypatch):
    monkeypatch.chdir(tmp_path)
    monkeypatch.setenv("GITHUB_REPOSITORY", r.REPO)
    monkeypatch.setenv("GITHUB_REF", "refs/heads/main")
    monkeypatch.setenv("GITHUB_SHA", "abc")
    monkeypatch.setattr(r, "api", lambda _: {"object": {"sha": "old"}})
    with pytest.raises(ValueError, match="advanced"):
        r.current()
    monkeypatch.setattr(r, "api", lambda _: {"object": {"sha": "abc"}})
    (tmp_path / r.DMG).write_bytes(b"example")
    (tmp_path / r.SUMS).write_text(f"{r.digest(tmp_path / r.DMG)}  {r.DMG}\n")
    commands = []
    monkeypatch.setattr(subprocess, "run", lambda args, check: commands.append(args))
    monkeypatch.setattr(
        subprocess,
        "check_output",
        lambda args, **kw: (
            "macos-v0.1.3"
            if args[1] == "api"
            else b'{"isDraft":true,"targetCommitish":"abc","assets":[]}'
        ),
    )
    with pytest.raises(ValueError, match="asset mismatch"):
        r.publish("macos", "0.3.1")
    assert len(commands) == 1 and "--draft" in commands[0]
