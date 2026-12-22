"""Optional, CLI-only reader. Keep the Apple MLX environment separate from CPU OCR."""

import json
import subprocess

from .files import ROOT, data_path, verified_model

MLX = ROOT / "native" / "mlx"


class Qwen:
    name = "qwen"

    def __init__(self):
        verified_model("qwen")
        self.child = subprocess.Popen(
            [MLX / ".venv/bin/python", "-I", MLX / "worker.py"],
            cwd=ROOT,
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            text=True,
            encoding="utf-8",
        )
        try:
            self.info = self.receive()
        except Exception:
            self.close()
            raise

    def receive(self):
        line = self.child.stdout.readline()
        if not line:
            raise RuntimeError("Процесс MLX завершился")
        result = json.loads(line)
        if "error" in result:
            raise RuntimeError("MLX · " + result["error"])
        return result

    def read(self, path):
        self.child.stdin.write(json.dumps({"path": str(data_path(path))}) + "\n")
        self.child.stdin.flush()
        return self.receive()

    def close(self):
        try:
            self.child.stdin.close()
            self.child.wait(timeout=5)
        except (BrokenPipeError, subprocess.TimeoutExpired):
            self.child.kill()
            self.child.wait()
        finally:
            self.child.stdout.close()
