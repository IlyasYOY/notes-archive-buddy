"""Exercise CI routing and the required check without signing or publishing."""

import itertools
import subprocess
from pathlib import Path

import pytest
import yaml

from scripts import ci

BASE, HEAD = "a" * 40, "b" * 40
PUSH = {"before": BASE, "after": HEAD}
PR = {"pull_request": {"base": {"sha": BASE}, "head": {"sha": HEAD}}}
WORKFLOWS = Path(".github/workflows")


@pytest.mark.parametrize(
    ("diff", "expected"),
    [
        (b"mobile/src/App.tsx\0scripts/android_test.py\0docs/STATUS.md\0", "skip"),
        (b"mobile/a\nb\0scripts/android_assets.py\0", "skip"),
        (b"README.md\0native/Mac/README.md\0docs/images/macos.png\0", "skip"),
        (b"mobile/src/ui.tsx\0native/Mac/Camera.swift\0", "test"),
        (b"THIRD_PARTY_NOTICES.md\0", "test"),
        (b"margin/sync_log.py\0", "test"),
        (b"scripts/sync_android_test.py\0", "test"),
        (b"scripts/release.py\0", "test"),
        (b".github/workflows/macos.yml\0", "test"),
        (b"docs/build.py\0", "test"),
        (b"mobile-other/unknown\0", "test"),
        (b"mobile/x\0" * 350 + b"uv.lock\0", "test"),
        (b"mobile/truncated", "test"),
        (b"", "test"),
    ],
)
def test_allow_only_known_non_inputs(monkeypatch, diff, expected):
    monkeypatch.setattr(ci, "git", lambda *args: diff)
    assert ci.plan("push", PUSH, HEAD, "macos") == expected


@pytest.mark.parametrize(
    ("diff", "expected"),
    [
        (b"native/Mac/Camera.swift\0docs/STATUS.md\0", "skip"),
        (b"native/Mac/Makefile\0scripts/mac_engine.py\0", "skip"),
        (
            b"native/Mac/page-model.lock.json\0margin/mac_single.py\0margin/mac_models.py\0"
            b"margin/capture.py\0margin/mac_scan.py\0margin/mac_edges.py\0tests/test_mac_single.py\0",
            "skip",
        ),
        (
            b"margin/mac_single.py\0margin/capture.py\0THIRD_PARTY_NOTICES.md\0scripts/ci.py\0",
            "test",
        ),
        (b"margin/mac_single.py\0margin/files.py\0", "release"),
        (b"margin/mac_models.py\0models.lock.json\0", "release"),
        (b"margin/capture.py\0mobile/src/App.tsx\0", "release"),
        (b"margin/mac_single.py\0margin/vision.py\0", "release"),
        (b".github/workflows/macos.yml\0Casks/notes-archive-buddy.rb\0", "skip"),
        (b"mobile/README.md\0docs/STATUS.md\0", "skip"),
        (b"native/Vision.swift\0mobile/src/App.tsx\0", "release"),
        (b"mobile/src/ui.tsx\0", "release"),
        (b"scripts/android_assets.py\0", "release"),
        (b"margin/sync_log.py\0", "release"),
        (b".github/workflows/android.yml\0scripts/ci.py\0", "test"),
        (b"native/Mac/Notebook.swift\0unknown\0", "test"),
        (b"scripts/sync_android_test.py\0", "test"),
        (b"THIRD_PARTY_NOTICES.md\0", "test"),
        (b"", "test"),
    ],
)
def test_android_checks_and_publication(monkeypatch, diff, expected):
    monkeypatch.setattr(ci, "git", lambda *args: diff)
    assert ci.plan("push", PUSH, HEAD, "android") == expected
    group = {"merge_group": {"base_sha": BASE, "head_sha": HEAD}}
    assert ci.plan("merge_group", group, HEAD, "android") == (
        "skip" if expected == "skip" else "test"
    )


def test_move_and_delete_use_both_sides_of_real_git_diff(tmp_path, monkeypatch):
    monkeypatch.chdir(tmp_path)
    ci.git("init", "-q")

    def tree():
        ci.git("add", "-A")
        return ci.git("write-tree").decode().strip()

    source = Path("native.swift")
    source.write_text("example")
    original = tree()
    Path("mobile").mkdir()
    source.rename("mobile/copied.swift")
    moved = tree()
    Path("mobile/copied.swift").unlink()
    empty = tree()
    for before, after, expected in [
        (original, moved, "test"),
        (moved, original, "test"),
        (original, empty, "test"),
        (moved, empty, "skip"),
    ]:
        assert ci.plan("push", dict(before=before, after=after), after, "macos") == expected


def test_exact_event_endpoints(monkeypatch):
    ancestor = "c" * 40
    monkeypatch.setattr(ci, "git", lambda *args: ancestor.encode())
    assert ci.endpoints("pull_request", PR, "merge") == (ancestor, HEAD)
    assert ci.endpoints("push", PUSH, HEAD) == (BASE, HEAD)
    group = {"merge_group": {"base_sha": BASE, "head_sha": HEAD}}
    assert ci.endpoints("merge_group", group, HEAD) == (BASE, HEAD)
    monkeypatch.setattr(ci, "git", lambda *args: b"one\ntwo\n")
    assert ci.plan("pull_request", PR, HEAD, "macos") == "test"


def test_pr_also_checks_the_result_of_the_merge(monkeypatch):
    merge = "d" * 40
    paths = {(BASE, HEAD): b"mobile/old\0", (BASE, merge): b"native/new\0"}

    def compare(command, *args):
        if command == "merge-base":
            return BASE.encode()
        return paths[args[-3:-1]]

    monkeypatch.setattr(ci, "git", compare)
    assert ci.plan("pull_request", PR, merge, "macos") == "test"
    paths[BASE, merge] = b"mobile/new\0"
    assert ci.plan("pull_request", PR, merge, "macos") == "skip"


@pytest.mark.parametrize("client", ["macos", "android"])
def test_uncertain_or_manual_runs_require_tests(monkeypatch, client):
    monkeypatch.setattr(ci, "git", lambda *args: b"mobile/file\0")
    for event, payload in [
        ("workflow_dispatch", {}),
        ("unknown", PUSH),
        ("push", {}),
        ("push", PUSH | {"before": "0" * 40}),
        ("push", PUSH | {"before": "--stat"}),
        ("push", PUSH | {"after": BASE}),
    ]:
        assert ci.plan(event, payload, HEAD, client) == "test"

    def missing(*args):
        raise subprocess.CalledProcessError(128, args)

    monkeypatch.setattr(ci, "git", missing)
    assert ci.plan("push", PUSH, HEAD, client) == "test"
    assert ci.plan("pull_request", PR, HEAD, client) == "test"


def test_candidate_requires_current_main_and_unused_version(monkeypatch):
    monkeypatch.setattr(ci.release, "api", lambda _: {"object": {"sha": HEAD}})
    tags = "macos-v0.3.9\nandroid-0.4.0\n"

    def output(args, **kwargs):
        if args == ["make", "-s", "mac-version"]:
            return "0.3.10\n"
        assert "--paginate" in args
        return tags

    monkeypatch.setattr(subprocess, "check_output", output)
    assert ci.candidate(BASE) is None
    assert ci.candidate(HEAD) == "0.3.10"
    tags += "macos-v0.3.10\n"
    assert ci.candidate(HEAD) is None
    tags = "macos-v1.0.0\n"
    assert ci.candidate(HEAD) is None
    tags = "macos-vinvalid\n"
    with pytest.raises(ValueError):
        ci.candidate(HEAD)


def test_tag_lookup_failure_stops_release(monkeypatch):
    monkeypatch.setattr(ci.release, "api", lambda _: {"object": {"sha": HEAD}})

    def unavailable(args, **kwargs):
        if args[0] == "make":
            return "0.4.0"
        raise subprocess.CalledProcessError(1, args)

    monkeypatch.setattr(subprocess, "check_output", unavailable)
    with pytest.raises(subprocess.CalledProcessError):
        ci.candidate(HEAD)


def test_recover_pending_mac_release_after_android_push(monkeypatch):
    monkeypatch.setattr(ci, "git", lambda *args: b"mobile/src/App.tsx\0")
    assert ci.plan("push", PUSH, HEAD, "macos") == "skip"
    monkeypatch.setattr(ci.release, "api", lambda _: {"object": {"sha": HEAD}})
    tags = "macos-v0.3.2\n"
    monkeypatch.setattr(
        subprocess, "check_output", lambda args, **kw: "0.3.3" if args[0] == "make" else tags
    )
    # On a full rerun the owner can prepare the same version at the new main tip.
    assert ci.candidate(BASE) is None
    assert ci.candidate(HEAD) == "0.3.3"
    run = dict(
        path=".github/workflows/macos.yml",
        head_branch="main",
        head_repository={"full_name": ci.release.REPO},
        head_sha=HEAD,
        event="push",
        conclusion="success",
        run_attempt=2,
    )
    package = dict(name="mac-0.3.3-2", expired=False)
    assert ci.release.select(run, [package], HEAD, "0.3.3") == package
    for change in (dict(head_sha=BASE), dict(run_attempt=3), dict(event="workflow_dispatch")):
        with pytest.raises(ValueError):
            ci.release.select(run | change, [package], HEAD, "0.3.3")
    tags += "macos-v0.3.3\n"
    assert ci.candidate(HEAD) is None


@pytest.mark.parametrize("client", ["macOS", "Android"])
def test_required_check_runs_the_gate_even_on_failure_or_skip(client):
    jobs = yaml.safe_load((WORKFLOWS / f"{client.lower()}.yml").read_text())["jobs"]
    gate = jobs["verify"]
    assert gate["name"] == f"{client} build and tests"
    assert gate["needs"] == ["route", "build"] and gate["if"] == "always()"
    assert gate["steps"][-1] == {"if": "cancelled()", "run": "exit 1"}
    results = ["success", "failure", "cancelled", "skipped"]
    for route, plan, build in itertools.product(results, ["test", "release", "skip", ""], results):
        result = subprocess.run(
            ["bash", "-e", "-c", gate["steps"][0]["run"]],
            env=dict(ROUTE=route, PLAN=plan, BUILD=build),
            capture_output=True,
        )
        expected = route == "success" and (
            (plan == "skip" and build == "skipped")
            or (plan in {"test", "release"} and build == "success")
        )
        assert (result.returncode == 0) == expected, (route, plan, build)
