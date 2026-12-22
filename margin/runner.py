"""Hash-addressed, interruptible OCR runs. This module never opens a label file."""

from __future__ import annotations

import argparse
import ast
import hashlib
import os
import platform
import time

from .cyrillic import Cyrillic, NarrowCyrillic
from .engines import ENGINES as BASE_ENGINES
from .engines import timed_read
from .files import LOCK, ROOT, data_path, digest, dump, load
from .mlx import MLX, Qwen
from .modern import ModernCyrillic

ENGINES = {
    **BASE_ENGINES,
    "crnn": Cyrillic,
    "crnn-tight": NarrowCyrillic,
    "pp6": ModernCyrillic,
    "qwen": Qwen,
}


def inputs(dataset):
    base = data_path(dataset)
    items = load(base / "inputs.json")
    if len({row["id"] for row in items}) != len(items):
        raise ValueError("Идентификаторы изображений должны быть уникальными")
    return items


def adapter_hash(filename):
    # Formatting and import order are irrelevant to the cached numerical result.
    tree = ast.parse((ROOT / "margin" / filename).read_text())
    tree.body = [n for n in tree.body if not isinstance(n, (ast.Import, ast.ImportFrom))]
    return hashlib.sha256(ast.dump(tree).encode()).hexdigest()


def signature(name):
    """Record the effective inference contract. Unrelated model changes do not invalidate a run."""
    models = {
        "pp": ["det", "rec"],
        "pp6": ["det", "pp6"],
        "crnn": ["det", "crnn"],
        "crnn-tight": ["det", "crnn"],
        "vl": ["vl"],
        "qwen": ["qwen"],
        "vision": [],
    }
    return {
        "engine": name,
        "interface": 1,
        **(
            {
                "worker": digest(MLX / "worker.py"),
                "mlx": digest(MLX / "uv.lock"),
                "reader": adapter_hash("mlx.py"),
            }
            if name == "qwen"
            else {}
        ),
        **({"modern": adapter_hash("modern.py")} if name == "pp6" else {}),
        "adapter": adapter_hash("engines.py"),
        "cyrillic": adapter_hash("cyrillic.py") if name.startswith("crnn") else None,
        "lock": digest(ROOT / "uv.lock"),
        "platform": platform.platform(),
        "vision": digest(ROOT / "native" / "Vision.swift") if name == "vision" else None,
        "revisions": {m: LOCK[m]["revision"] for m in models[name]},
    }


def single(file, engine):
    """One diagnostic reading with no access to transcripts or the rest of the session."""
    from .metrics import metadata

    file = data_path(file)
    if engine not in ("pp", "vision", "crnn", "pp6"):
        raise ValueError("Движок недоступен")
    meta = signature(engine)
    dst = file.parent / "ocr" / (file.stem + "-" + engine + ".json")
    sha = digest(file)
    old = load(dst) if dst.is_file() else {}
    if old.get("signature") == meta and old.get("input") == sha:
        return old
    worker = ENGINES[engine]()
    try:
        result = timed_read(worker, file)
        result.update(signature=meta, input=sha, metadata=metadata(result), settings=worker.info)
        dump(dst, result)
        return result
    finally:
        worker.close()


def infer(dataset, name, variants=None, max_items=None, force=False, source=None):
    folder = data_path(dataset)
    target = folder / "results" / name
    meta = signature(name)
    started = time.monotonic()
    tasks = [
        row
        for row in inputs(dataset)
        if (not variants or row["variant"] in variants) and (not source or row["source"] == source)
    ][:max_items]
    if not tasks:
        raise ValueError("Нет подходящих изображений")
    engine = None
    count = fail = 0
    try:
        for i, row in enumerate(tasks):
            file = data_path(row["path"])
            sha = digest(file)
            output = target / (sha + ".json")
            if not force and output.is_file():
                old = load(output)
                if old.get("signature") == meta and old.get("input") == sha:
                    continue
            if engine is None:
                begin = time.monotonic()
                engine = ENGINES[name]()
                setup = round((time.monotonic() - begin) * 1000, 2)
                dump(
                    target / "engine.json",
                    {"settings": engine.info, "initMs": setup, "signature": meta},
                )
            try:
                result = timed_read(engine, file)
            except (RuntimeError, ValueError, OSError) as err:
                fail += 1
                dump(
                    target / (sha + ".error.json"), {"error": type(err).__name__, "signature": meta}
                )
                print(f"{name} {i + 1}/{len(tasks)} · ошибка {type(err).__name__}", flush=True)
                if fail >= 3 and not count:
                    raise
                continue
            result.update({"signature": meta, "input": sha, "first": count == 0, "setupMs": setup})
            dump(output, result)
            count += 1
            print(
                f"{name} {i + 1}/{len(tasks)} · {result['elapsedMs'] / 1000:.2f} с · "
                f"{len(result['text'])} знаков" + (" · лимит" if result.get("truncated") else ""),
                flush=True,
            )
    finally:
        if engine is not None:
            engine.close()
    print(
        f"{name} · новых {count} · ошибок {fail} · {time.monotonic() - started:.1f} с", flush=True
    )
    if fail:
        raise RuntimeError("Часть страниц не распознана")


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("dataset")
    p.add_argument("engine", choices=ENGINES)
    p.add_argument("--variants", nargs="+")
    p.add_argument("--limit", type=int)
    p.add_argument("--source")
    p.add_argument("--force", action="store_true")
    args = p.parse_args()
    os.umask(0o077)
    infer(args.dataset, args.engine, args.variants, args.limit, args.force, args.source)
