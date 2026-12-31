"""Reproducible local Mac-only page model. Never download during scanning."""

import json
import os
import tempfile
import urllib.request

from .files import MODELS, ROOT, digest, private_dir

LOCK_PATH = ROOT / "native/Mac/page-model.lock.json"
MODEL_FILE = "lcnet100_h_e_bifpn_256_fp32.onnx"


def verified_page_model(*, download=False):
    model = json.loads(LOCK_PATH.read_text())
    if model["file"] != MODEL_FILE:
        raise ValueError("Unexpected page-model filename")
    directory = MODELS / "page"
    path = directory / MODEL_FILE

    def valid(candidate):
        return (
            candidate.is_file()
            and candidate.stat().st_size == model["size"]
            and digest(candidate) == model["sha256"]
        )

    if valid(path):
        return path
    if not download:
        raise FileNotFoundError("Run make models-page-mac to install the verified page model")
    private_dir(directory)
    url = f"https://github.com/{model['repository']}/releases/download/{model['revision']}/{MODEL_FILE}"
    with tempfile.NamedTemporaryFile(dir=directory, delete=False) as output:
        tmp = directory / os.path.basename(output.name)
        try:
            with urllib.request.urlopen(url, timeout=90) as response:
                while chunk := response.read(1024 * 1024):
                    output.write(chunk)
                    if output.tell() > model["size"]:
                        raise ValueError("Page model exceeds the locked size")
            output.flush()
            if not valid(tmp):
                raise ValueError("Page model SHA-256 verification failed")
            os.replace(tmp, path)
        finally:
            tmp.unlink(missing_ok=True)
    return path
