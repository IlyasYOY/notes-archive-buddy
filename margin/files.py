"""Local-only private storage and reproducible model downloads."""

from __future__ import annotations

import hashlib
import json
import os
import sys
import tempfile
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
if getattr(sys, "frozen", False):
    VAR = Path.home() / "Library" / "Application Support" / "Notes Archive Buddy" / "var"
    MODELS = ROOT / "models"
else:
    VAR = ROOT / "var"
    MODELS = VAR / "models"
LOCK = json.loads((ROOT / "models.lock.json").read_text())


def private_dir(path: Path) -> Path:
    path.mkdir(mode=0o700, parents=True, exist_ok=True)
    return path


def within(folder: Path, relative: str | Path) -> Path:
    path = (folder / relative).resolve()
    if not path.is_relative_to(folder.resolve()):
        raise ValueError("Путь за пределами каталога данных")
    return path


def data_path(relative: str | Path) -> Path:
    return within(VAR, relative)


def atomic_write(path: Path, data: bytes) -> None:
    private_dir(path.parent)
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as out:
        tmp = Path(out.name)
        try:
            out.write(data)
            out.flush()
            os.replace(tmp, path)
        finally:
            tmp.unlink(missing_ok=True)


def dump(path: Path, data) -> None:
    atomic_write(
        path, (json.dumps(data, ensure_ascii=False, indent=2, allow_nan=False) + "\n").encode()
    )


def load(path: Path):
    return json.loads(path.read_text(encoding="utf-8"))


def digest(path: Path) -> str:
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def verified_model(name: str, *, download: bool = False) -> Path:
    """No API tokens, external inference, Python model code or network on the normal path."""
    model = LOCK[name]
    directory = MODELS / name
    for filename, expected in model["files"].items():
        dst = directory / filename
        if (
            dst.is_file()
            and dst.stat().st_size == expected["size"]
            and digest(dst) == expected["sha256"]
        ):
            continue
        if not download:
            target = (
                f"models-{name}"
                if name in ("vl", "crnn", "pp6", "qwen", "orientation")
                else "models"
            )
            raise FileNotFoundError(
                f"Нет проверенного файла {name}/{filename}. Выполни make {target}."
            )
        private_dir(directory)
        url = f"https://huggingface.co/{model['repository']}/resolve/{model['revision']}/{filename}"
        print(f"↓ {name}/{filename}  {expected['size'] / 1_000_000:.2f} MB", flush=True)
        with tempfile.NamedTemporaryFile(dir=directory, delete=False) as f:
            tmp = Path(f.name)
            try:
                with urllib.request.urlopen(url, timeout=90) as response:
                    while chunk := response.read(1024 * 1024):
                        f.write(chunk)
                        if f.tell() > expected["size"]:
                            raise ValueError("Размер модели превышает указанный в models.lock.json")
                f.flush()
                if f.tell() != expected["size"] or digest(tmp) != expected["sha256"]:
                    raise ValueError(f"Ошибка проверки SHA-256 файла {filename}")
                os.replace(tmp, dst)
            finally:
                tmp.unlink(missing_ok=True)
    return directory
