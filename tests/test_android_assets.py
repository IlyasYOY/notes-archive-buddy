"""The Android-only model must be verified even in an offline build."""

import hashlib
import io
import json
import sys

import pytest

from scripts import android_assets


def fake_lock(monkeypatch, tmp_path):
    source = b"fake ONNX model"
    root = tmp_path / "project"
    (root / "mobile").mkdir(parents=True)
    entry = {
        "repository": "owner/project",
        "revision": "1.0",
        "file": "model.onnx",
        "size": len(source),
        "sha256": hashlib.sha256(source).hexdigest(),
    }
    (root / "mobile/models.lock.json").write_text(json.dumps({"page": entry}))
    base = tmp_path / "var"
    monkeypatch.setattr(android_assets, "ROOT", root)
    monkeypatch.setattr(android_assets, "VAR", base)
    return root, base / "models/page/model.onnx", source


def test_page_model_pin_and_offline_cache(monkeypatch, tmp_path):
    _, cached, expected = fake_lock(monkeypatch, tmp_path)
    calls = []

    def fetch(url, *, timeout):
        calls.append((url, timeout))
        return io.BytesIO(expected)

    monkeypatch.setattr(android_assets.urllib.request, "urlopen", fetch)
    with pytest.raises(FileNotFoundError, match="models-page"):
        android_assets.verified_page_model()
    assert not calls
    assert android_assets.verified_page_model(download=True) == cached
    assert cached.read_bytes() == expected
    assert calls == [("https://github.com/owner/project/releases/download/1.0/model.onnx", 90)]
    assert android_assets.verified_page_model() == cached
    assert len(calls) == 1


@pytest.mark.parametrize("corrupt", [b"too large to be the fake ONNX model!", b"fake ONNX modeL"])
def test_page_model_refuses_corruption(monkeypatch, tmp_path, corrupt):
    _, cached, _ = fake_lock(monkeypatch, tmp_path)
    cached.parent.mkdir(parents=True)
    cached.write_bytes(b"old invalid bytes")
    monkeypatch.setattr(
        android_assets.urllib.request,
        "urlopen",
        lambda *_args, **_kwargs: io.BytesIO(corrupt),
    )
    with pytest.raises(FileNotFoundError, match="models-page"):
        android_assets.verified_page_model()
    with pytest.raises(ValueError, match="размер|Размер|SHA-256"):
        android_assets.verified_page_model(download=True)
    assert cached.read_bytes() == b"old invalid bytes"
    assert list(cached.parent.iterdir()) == [cached]


def test_android_assets_contains_verified_page_model_and_license(monkeypatch, tmp_path):
    root, cached, expected = fake_lock(monkeypatch, tmp_path)
    cached.parent.mkdir(parents=True)
    cached.write_bytes(expected)
    orientation = tmp_path / "orientation"
    orientation.mkdir()
    (orientation / "inference.onnx").write_bytes(b"orientation")
    monkeypatch.setattr(android_assets, "verified_model", lambda _name: orientation)
    monkeypatch.setattr(sys, "argv", ["android_assets.py"])
    for name in (
        "LICENSE",
        "LICENSES/Apache-2.0.txt",
        "THIRD_PARTY_NOTICES.md",
        "mobile/node_modules/react/LICENSE",
        "mobile/node_modules/react-native/LICENSE",
    ):
        path = root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(name)
    android_assets.main()
    assets = root / "mobile/android/app/build/generated/assets"
    assert (assets / "page.onnx").read_bytes() == expected
    assert (assets / "orientation.onnx").read_bytes() == b"orientation"
    assert (assets / "licenses/NOTICE.md").read_text() == "THIRD_PARTY_NOTICES.md"
    assert (assets / "licenses/Apache-2.0.txt").read_text() == "LICENSES/Apache-2.0.txt"
