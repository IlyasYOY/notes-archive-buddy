"""Command-line entry point for Notes Archive Buddy's local experiments."""

from __future__ import annotations

import argparse
import os
import sys
from pathlib import Path

from .files import ROOT, VAR, data_path, dump, load, verified_model


def session_images(folder):
    """Use only the explicitly selected session. Replaced images are preserved but excluded."""
    session = load(folder / "session.json")
    if not session.get("closed"):
        raise ValueError("Заверши съёмку перед распознаванием")
    rows = []
    for frame in session["items"]:
        if frame.get("superseded") or frame["mode"] == "cover" or not frame["pages"]:
            continue
        path = folder / frame["id"]
        for side, name in frame["pages"].items():
            for variant, file in [("corrected", name), ("light", side + "-light.png")]:
                rows.append(
                    {
                        "id": f"{frame['id']}-{side}-{variant}",
                        "source": session["source"],
                        "variant": variant,
                        "page": f"{frame['id']}-{side}",
                        "path": str(data_path(path / file).relative_to(VAR)),
                    }
                )
        rows.append(
            {
                "id": frame["id"] + "-original",
                "source": session["source"],
                "variant": "original",
                "page": frame["id"],
                "path": str(data_path(path / frame["original"]).relative_to(VAR)),
            }
        )
    if not rows:
        raise ValueError("В этой серии нет страниц")
    dump(folder / "inputs.json", rows)


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser(
        prog="margin", description="Локальная проверка веб-камеры и OCR"
    )
    cmd = parser.add_subparsers(dest="command", required=True)
    tool = cmd.add_parser("capture", help="запустить локальное окно захвата")
    tool.add_argument("--port", type=int, default=0)
    tool.add_argument("--no-open", action="store_true")
    tool = cmd.add_parser("replay", help="обработать локальное видео из var/")
    tool.add_argument("video")
    tool.add_argument("--mode", choices=["spread", "cover", "single"])
    tool.add_argument("--rotation", type=int, choices=[0, 90, 180, 270])
    tool = cmd.add_parser("models", help="проверить и при необходимости получить веса")
    tool.add_argument(
        "names", nargs="+", choices=["det", "rec", "vl", "crnn", "pp6", "qwen", "orientation"]
    )
    cmd.add_parser("samples", help="получить зафиксированные примеры почерка HWR200 и GNHK")
    tool = cmd.add_parser("recognize", help="обработать завершённую серию из var/sessions/")
    tool.add_argument("session")
    tool.add_argument(
        "--engines",
        nargs="+",
        default=["pp"],
        choices=["pp", "vision", "vl", "crnn", "crnn-tight", "pp6", "qwen"],
    )
    tool.add_argument("--all-variants", action="store_true")
    tool = cmd.add_parser("score", help="рассчитать ошибки и собрать сравнение")
    tool.add_argument("dataset")
    args = parser.parse_args()
    if args.command == "capture":
        from .server import serve

        serve(args.port, not args.no_open)
    elif args.command == "replay":
        from .capture import replay
        from .edges import EdgeFinder

        finder = EdgeFinder()
        try:
            session = replay(
                data_path(args.video), mode=args.mode, rotation=args.rotation, fallback=finder
            )
        finally:
            finder.close()
        print(session.path)
        print(session.summary())
    elif args.command == "models":
        for name in args.names:
            print(f"✓ {verified_model(name, download=True)}")
    elif args.command == "samples":
        from .public import prepare
        from .sources import download

        download(ROOT / "samples.lock.json")
        prepare()
    else:
        from .metrics import evaluate

        if args.command == "recognize":
            from .runner import infer

            folder = data_path(Path("sessions") / args.session)
            if folder.parent != VAR / "sessions":
                raise ValueError("Нужен идентификатор серии")
            session_images(folder)
            variants = None if args.all_variants else ["corrected"]
            for engine in args.engines:
                infer(folder, engine, variants)
        else:
            folder = data_path(args.dataset)
        for row in evaluate(folder):
            print(row["engine"], row["variant"], row["language"], row["n"], "CER", row["cer"], "%")
        print(folder / "compare.html")


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, RuntimeError) as e:
        sys.exit(f"Notes Archive Buddy · {e}")
