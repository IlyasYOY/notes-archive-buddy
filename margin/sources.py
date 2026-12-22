"""Download a pinned, small, reproducible subset of public handwriting. Never fetch at runtime."""

from __future__ import annotations

import hashlib
import io
import os
import re
import tempfile
import time
import urllib.request
import zipfile
from pathlib import Path

from .files import VAR, atomic_write, digest, load, private_dir

PUBLIC = VAR / "public"
RU = ("AntiplagiatCompany/HWR200", "366a882a2b8d043d437126d2878bd3812ec55a94")
EN = ("staghado/GNHK-Dataset", "eaa67d396fd29b8b04e38d630da79f67db11b212")
ARCHIVES = {
    "ru": (RU, "hwr200_0_19.zip", 4_200_691_737),
    "en": (EN, "GNHK-dataset.zip", 1_010_143_400),
    "annotations": (RU, "annotations.zip", 10_713_719),
}


def fetch(name: str, start: int, end: int) -> bytes:
    (repo, commit), file, size = ARCHIVES[name]
    if not (0 <= start < end <= size and end - start <= 24_000_000):
        raise ValueError("Некорректный диапазон")
    url = f"https://huggingface.co/datasets/{repo}/resolve/{commit}/{file}"
    for attempt in range(3):
        try:
            headers = {"Range": f"bytes={start}-{end - 1}", "Accept-Encoding": "identity"}
            with urllib.request.urlopen(
                urllib.request.Request(url, headers=headers), timeout=60
            ) as res:
                if (
                    res.status != 206
                    or res.headers.get("Content-Range") != f"bytes {start}-{end - 1}/{size}"
                ):
                    raise OSError("Сервер не поддержал запрос части архива")
                data = res.read(end - start + 1)
                if len(data) != end - start:
                    raise OSError("Неполная загрузка")
                return data
        except OSError:
            if attempt == 2:
                raise
            time.sleep(1 + attempt)
    raise AssertionError


class RangeReader(io.RawIOBase):
    """A seekable ZIP source, keeping only the index and one member's bytes in memory."""

    def __init__(self, name: str):
        self.name = name
        self.size = ARCHIVES[name][2]
        self.start = self.size - min(1_048_576, self.size)
        path = PUBLIC / f"{name}.central"
        if not path.exists():
            atomic_write(path, fetch(name, self.start, self.size))
        self.tail = path.read_bytes()
        self.position = 0
        self.block_start = 0
        self.block = b""

    def seekable(self):
        return True

    def tell(self):
        return self.position

    def seek(self, offset, whence=0):
        self.position = (0, self.position, self.size)[whence] + offset
        return self.position

    def read(self, n=-1):
        start = self.position
        end = self.size if n < 0 else min(self.size, start + n)
        if start >= end:
            return b""
        if start >= self.start:
            data = self.tail[start - self.start : end - self.start]
        else:
            if start < self.block_start or end > self.block_start + len(self.block):
                self.block_start = start
                self.block = fetch(self.name, start, min(self.size, max(start + 8192, end)))
            data = self.block[start - self.block_start : end - self.block_start]
        self.position += len(data)
        return data


class PartialZip:
    """GNHK packs the test split as one nested deflated ZIP. Skip its training split."""

    def __init__(self, name: str):
        self.reader = RangeReader(name)
        self.index = zipfile.ZipFile(self.reader)
        if name == "en":
            path = PUBLIC / "gnhk-test.zip"
            if not path.exists():
                self._extract_test(path)
            self.index.close()
            self.index = zipfile.ZipFile(path)

    def _extract_test(self, path: Path):
        private_dir(path.parent)
        with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as f:
            tmp = Path(f.name)
            try:
                info = self.index.getinfo("test_data.zip")
                if info.file_size != 285_995_725:
                    raise ValueError("Размер GNHK изменился")
                with self.index.open(info) as inp:
                    while buf := inp.read(8 * 1024 * 1024):
                        f.write(buf)
                f.flush()
                os.replace(tmp, path)
            finally:
                tmp.unlink(missing_ok=True)

    def member(self, key: str) -> bytes:
        info = self.index.getinfo(key)
        if info.file_size > 24_000_000 or info.compress_size > 24_000_000 or info.is_dir():
            raise ValueError(key)
        if self.reader.name != "en":
            self.reader.block_start = info.header_offset
            self.reader.block = fetch(
                self.reader.name,
                info.header_offset,
                min(self.reader.size, info.header_offset + info.compress_size + 4096),
            )
        return self.index.read(info)


def download(lock: Path):
    sources = load(lock)
    archives = {}
    for entry in sources:
        if not re.fullmatch(r"[a-zA-Z0-9_.-]+", entry["dest"]) or entry["dest"].startswith("."):
            raise ValueError("Некорректное имя образца")
        dst = PUBLIC / "samples" / entry["dest"]
        if dst.exists() and digest(dst) == entry["sha256"]:
            continue
        archive = entry["archive"]
        if archive not in archives:
            archives[archive] = PartialZip(archive)
        data = archives[archive].member(entry["key"])
        if hashlib.sha256(data).hexdigest() != entry["sha256"]:
            raise ValueError("Контрольная сумма образца не совпала")
        print(entry["dest"], flush=True)
        atomic_write(dst, data)
