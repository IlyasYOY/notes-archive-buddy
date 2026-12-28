"""Include license files from the runtime actually packaged on this Mac."""

import shutil
import sys
from importlib.metadata import distribution
from pathlib import Path


def include(folder):
    for package in (
        "numpy",
        "opencv-python-headless",
        "onnxruntime",
        "pillow",
        "pyyaml",
        "certifi",
        "protobuf",
        "flatbuffers",
        "packaging",
    ):
        dist = distribution(package)
        for entry in dist.files or []:
            if not entry.name.lower().startswith(
                ("license", "copying", "thirdpartynotices", "notice")
            ):
                continue
            if ".." in entry.parts or entry.is_absolute():
                continue
            out = folder / package / entry
            out.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(dist.locate_file(entry), out)
    shutil.copyfile(Path(sys.base_prefix) / "lib/python3.13/LICENSE.txt", folder / "Python.txt")


if __name__ == "__main__":
    include(Path(sys.argv[1]))
