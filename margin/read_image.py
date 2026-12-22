"""Short-lived OCR process for an explicitly selected preview in the local camera tool."""

import json
import os
import sys

from .runner import single

if __name__ == "__main__":
    os.umask(0o077)
    record = single(sys.argv[1], sys.argv[2])
    print(json.dumps({k: record[k] for k in ("text", "metadata", "elapsedMs")}))
