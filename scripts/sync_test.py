"""Real loopback transport, synthetic archives, no system Keychain or camera."""

import base64
import contextlib
import hashlib
import socket
import ssl
import tempfile
import time
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

import numpy as np

from margin.sync_log import Log, files, uid
from margin.sync_net import Wifi, fingerprint, identity, receive, send, take
from margin.vision import encode
from scripts.mac_engine import MacEngine

LOCAL = dict(host="127.0.0.1", mask="255.0.0.0", available=True)


class Volatile:
    record = None

    def load(self):
        assert self.record
        return self.record

    def save(self, record):
        self.record = record

    def forget(self):
        self.record = None


def fixture(mac):
    mac.wifi.keys = Volatile()
    original = encode(np.full((640, 440, 3), 200, np.uint8), ".jpg")
    prep = mac.request("photo", {}, original)
    mac.request(
        "prepare",
        dict(photo=prep["photo"], corners=[[0, 0], [1, 0], [1, 1], [0, 1]], mode="single"),
    )
    mac.studio.finish_photos()


def meta(data):
    return dict(hash=base64.b64encode(hashlib.sha256(data).digest()).decode(), size=len(data))


def client(record, peer=None):
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.check_hostname = False
    ctx.load_verify_locations(cadata=record["cert"])
    if peer:
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "client.pem"
            path.write_text(peer["key"] + peer["cert"])
            ctx.load_cert_chain(path)
    return ctx


def rejected(operation):
    try:
        operation()
    except (OSError, EOFError):
        return
    raise AssertionError("Unexpected access")


def exercise(mac):
    def wifi(action="status", **args):
        return mac.request("wifi", {**LOCAL, "action": action, **args})

    def connect(context):
        raw = socket.create_connection(("127.0.0.1", port), timeout=5)
        return context.wrap_socket(raw)

    def pair(code, cancelled=False):
        with connect(guest) as stream:
            cert = ssl.PEM_cert_to_DER_cert(peer["cert"])
            send(stream, protocol=1, op="pair", code=code, cert=base64.b64encode(cert).decode())
            reply = receive(stream)
            assert reply == {"op": "confirm", "pin": fingerprint(peer)[:8].upper()}
            assert wifi()["confirm"] == reply["pin"]
            assert not wifi()["paired"]
            wifi("confirm", pin=reply["pin"])
            wifi("cancel")  # popover closed before the next status poll
            assert receive(stream) == {"op": "approved"}
            if cancelled:
                return
            send(stream, op="accept")
            assert receive(stream) == {"op": "paired"}

    def attempt(ctx, known=""):
        with connect(ctx) as stream:
            send(stream, protocol=1, op="sync", known=known)
            return receive(stream)["op"]

    def transfer(doc, *, corrupt=False, lose=False, race=False):
        nonlocal media
        with connect(paired) as stream:
            send(stream, protocol=1, op="sync")
            assert receive(stream)["op"] == "catalog"
            edits = {e["id"]: e for e in doc["edits"]}
            send(
                stream,
                ids=list(edits),
                removed=doc["removed"],
                purged=doc["purged"],
                media={k: meta(media[k]) for k in files(doc)},
            )
            want = receive(stream)["missing"]
            send(stream, edits=[edits[i] for i in want])
            plan = receive(stream)
            if plan["op"] == "full":
                return "full"
            assert plan["op"] == "plan"
            cached = [n for n, m in plan["download"].items() if n in media and meta(media[n]) == m]
            send(stream, op="ready", have=cached)
            for name in plan["upload"]:
                stream.sendall(b"x" * len(media[name]) if corrupt else media[name])
            assert receive(stream)["op"] == "files"
            for name, spec in plan["download"].items():
                assert name not in files(doc)
                if name in cached:
                    continue
                media[name] = take(stream, spec["size"])
                assert meta(media[name]) == spec
            if race:
                wifi("refresh")
            send(stream, op="commit")
            reply = receive(stream)
            if race:
                assert reply["op"] == "retry"
                return
            assert reply["op"] == "done"
            if lose:
                return
            updates = Log(
                dict(
                    version=3,
                    edits=[*doc["edits"], *plan["edits"]],
                    removed=plan["removed"],
                    purged=plan["purged"],
                )
            )
            updates.validate()
            send(stream, op="saved")
            plan["reused"] = cached
            return updates.export(), reply["token"], plan

    peer = identity()
    offer = wifi("invite")
    port = offer["port"]
    guest = client(mac.wifi.record)
    rejected(lambda: pair("x" * 43))
    rejected(lambda: attempt(guest))
    mac.wifi.until = time.monotonic() - 1
    rejected(lambda: pair(offer["invite"].split("|")[-1]))
    assert not wifi()["invite"]
    offer = wifi("invite")
    port = offer["port"]
    code = offer["invite"].split("|")[-1]
    guest = client(mac.wifi.record)
    pair(code, cancelled=True)
    for _ in range(100):
        if wifi()["port"] == 0:
            break
        time.sleep(0.01)
    assert not wifi()["paired"] and mac.wifi.keys.record is None
    offer = wifi("invite")
    port = offer["port"]
    code = offer["invite"].split("|")[-1]
    guest = client(mac.wifi.record)
    pair(code)
    assert wifi()["paired"] and not wifi()["invite"]
    rejected(lambda: pair(code))
    rejected(lambda: attempt(client(mac.wifi.record, identity())))
    paired = client(mac.wifi.record, peer)
    wifi(available=False)
    assert attempt(paired) == "retry"
    wifi()
    img = np.full((480, 320, 3), 173, np.uint8)
    scan, original = uid() + ".png", uid() + ".jpg"
    media = {scan: encode(img, ".png"), original: encode(img, ".jpg")}
    phone = Log()
    for entity, values in (
        ("f-test", dict(original=original, active=["p-test"], full=True, created=1723456789123)),
        ("p-test", dict(frame="f-test", image=scan, manual="16", trash=False, book="")),
    ):
        for field, value in values.items():
            phone.write(entity, field, value)
    doc = phone.export()
    with patch("margin.sync_net.shutil.disk_usage", return_value=SimpleNamespace(free=1)):
        assert transfer(doc) == "full"
    rejected(lambda: transfer(doc, corrupt=True))
    assert len(mac.request("library", {})["frames"]) == 1
    transfer(doc, race=True)
    assert len(mac.request("library", {})["frames"]) == 1
    transfer(doc, lose=True)
    assert len(mac.request("library", {})["frames"]) == 2
    doc, token, receipt = transfer(doc)
    assert not receipt["upload"] and len(receipt["download"]) == 2
    assert len(receipt["reused"]) == 2
    assert len(Log(doc).of("p")) == 2
    assert attempt(paired, token) == "unchanged"
    assert wifi()["last"] > 0
    assert wifi()["transfers"] == 1
    doc, _, receipt = transfer(doc)
    assert not receipt["edits"] and not receipt["upload"] and not receipt["download"]
    assert wifi()["transfers"] == 1 and not wifi()["busy"]
    wifi("stop")
    rejected(lambda: attempt(paired))
    with patch.object(mac.wifi.keys, "load", side_effect=ValueError("unavailable")) as keychain:
        assert wifi()["problem"] and wifi()["paired"] and keychain.call_count == 1
    port = wifi("refresh")["port"]
    assert attempt(paired, token) == "catalog"
    assert wifi()["transfers"] == 1
    # Mac interrupts an in-flight catalog. No more archive traffic even if
    # the phone polls before this archive can be reopened for editing.
    with connect(paired) as stream:
        send(stream, protocol=1, op="sync")
        assert receive(stream)["op"] == "catalog"
        assert wifi("unlink")["unlinking"]
        rejected(lambda: receive(stream))
    wifi("stop")
    mac.wifi = Wifi(mac, mac.wifi.keys)
    state = wifi(available=False)
    port = state["port"]
    assert state["unlinking"] and not state["busy"]
    assert attempt(paired) == "unlink"  # drop first receipt
    assert wifi()["unlinking"]

    def release(op):
        with connect(paired) as stream:
            send(stream, protocol=1, op=op)
            assert receive(stream)["op"] == "unlink"
            send(stream, op="unlinked")
        for _ in range(100):
            if not wifi()["paired"]:
                break
            time.sleep(0.01)
        assert not wifi()["paired"] and not wifi()["unlinking"]
        assert mac.wifi.keys.record is None

    release("sync")
    # A fresh QR rotates both identities. Old requests cannot release it.
    offer = wifi("invite")
    port = offer["port"]
    guest = client(mac.wifi.record)
    peer = identity()
    pair(offer["invite"].split("|")[-1])
    rejected(lambda: attempt(paired))
    paired = client(mac.wifi.record, peer)
    assert wifi()["paired"]
    wifi(available=False)
    release("unlink")
    offer = wifi("invite")
    port = offer["port"]
    guest = client(mac.wifi.record)
    pair(offer["invite"].split("|")[-1])
    # Also combine two independent offline revocations, with a cold Mac start.
    paired = client(mac.wifi.record, peer)
    wifi("stop")
    assert wifi("unlink", host="")["unlinking"]
    mac.wifi = Wifi(mac, mac.wifi.keys)
    assert wifi(host="")["unlinking"] and not wifi(host="")["port"]
    port = wifi()["port"]
    release("unlink")
    # Simulate a legacy phone that still polls but never sends a receipt.
    offer = wifi("invite")
    port = offer["port"]
    guest = client(mac.wifi.record)
    pair(offer["invite"].split("|")[-1])
    paired = client(mac.wifi.record, peer)
    wifi("unlink")
    assert attempt(paired) == "unlink"
    assert wifi()["unlinking"]
    wifi("forget")
    assert mac.wifi.keys.record is None and not wifi()["paired"]
    rejected(lambda: attempt(paired))
    assert len(mac.request("library", {})["frames"]) == 2
    print(
        "Loopback OK: expired/foreign/revoked rejected, mutual TLS, pause, checksum, race, "
        "disk full, lost receipt, restart, bidirectional and simultaneous unlink, re-pair and local fallback."
    )


if __name__ == "__main__":
    with (
        tempfile.TemporaryDirectory() as folder,
        contextlib.closing(MacEngine(Path(folder))) as mac,
    ):
        fixture(mac)
        exercise(mac)
