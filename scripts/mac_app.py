"""Menu bar entry point for the bundled, loopback-only Mac application."""

import os
import runpy
import sys
import tempfile
import threading
import urllib.request
import webbrowser
from pathlib import Path

import certifi
import rumps

from margin.files import ROOT, VAR, private_dir
from margin.orientation import classifier
from margin.server import CaptureServer


def run(base, smoke):
    with CaptureServer(0, base) as server:
        worker = threading.Thread(target=server.serve_forever, daemon=True)
        worker.start()
        try:
            if smoke:
                for route in ("/", "/studio.js", "/style.css"):
                    with urllib.request.urlopen(server.url + route, timeout=8) as response:
                        if not response.read():
                            raise RuntimeError(route)
                if classifier() is None or not all(
                    os.access(ROOT / ".build" / name, os.X_OK) for name in ("vision", "keychain")
                ):
                    raise RuntimeError("Missing bundled resources")
                return
            menu = rumps.App("Notes Archive Buddy", title="NAB", quit_button="Завершить")
            menu.menu = [
                rumps.MenuItem("Открыть архив", callback=lambda _: webbrowser.open(server.url))
            ]
            webbrowser.open(server.url)
            menu.run()
        finally:
            server.shutdown()
            worker.join()


if __name__ == "__main__":
    os.umask(0o077)
    os.environ.setdefault("SSL_CERT_FILE", certifi.where())
    if sys.argv[1:3] == ["-m", "margin.read_image"]:
        del sys.argv[1:3]
        runpy.run_module("margin.read_image", run_name="__main__")
    elif "--smoke-test" in sys.argv:
        with tempfile.TemporaryDirectory() as directory:
            run(Path(directory) / "sessions", True)
    else:
        run(private_dir(VAR) / "sessions", False)
