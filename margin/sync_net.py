"""Single-peer foreground Wi-Fi transport. The browser API never listens on the LAN.

Pairing: pin the Mac from the QR, exchange the phone's certificate over that
connection and confirm on the Mac. No archive operations on a pairing socket.
All following sessions require a fresh, mutually authenticated TLS handshake.
"""

from __future__ import annotations

import base64
import contextlib
import hashlib
import hmac
import ipaddress
import json
import os
import secrets
import shutil
import socket
import ssl
import struct
import subprocess
import tempfile
import threading
import time
from pathlib import Path

from . import keychain
from .files import dump, load
from .library import checked
from .sync_log import Log, files, merge, now_ms, require, valid_id
from .sync_store import checksum

MIB = 1024 * 1024
MAX_MESSAGE = 32 * MIB
MAX_FILE = 80 * MIB
PROTOCOL = 1


def take(stream, size):
    result = bytearray()
    while len(result) < size:
        data = stream.recv(min(size - len(result), 65536))
        if not data:
            raise EOFError
        result.extend(data)
    return bytes(result)


def receive(stream, limit=MAX_MESSAGE):
    size = struct.unpack(">I", take(stream, 4))[0]
    require(1 <= size <= limit)
    body = json.loads(take(stream, size).decode("utf-8"))
    require(isinstance(body, dict))
    return body


def send(stream, **value):
    raw = json.dumps(value, ensure_ascii=False, separators=(",", ":"), allow_nan=False).encode()
    require(len(raw) <= MAX_MESSAGE)
    stream.sendall(struct.pack(">I", len(raw)))
    stream.sendall(raw)


def identity():
    with tempfile.TemporaryDirectory() as folder:
        cert, key = Path(folder) / "cert.pem", Path(folder) / "key.pem"
        subprocess.run(
            [
                "/usr/bin/openssl",
                "req",
                "-x509",
                "-newkey",
                "rsa:2048",
                "-nodes",
                "-subj",
                "/CN=Notes Archive Buddy",
                "-days",
                "3650",
                "-sha256",
                "-keyout",
                key,
                "-out",
                cert,
            ],
            timeout=20,
            check=True,
            stdin=subprocess.DEVNULL,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        return dict(cert=cert.read_text(), key=key.read_text())


def fingerprint(record):
    return hashlib.sha256(ssl.PEM_cert_to_DER_cert(record["cert"])).hexdigest()


def server_context(record):
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    ctx.options |= ssl.OP_NO_TICKET
    with tempfile.TemporaryDirectory() as folder:
        pem = Path(folder) / "identity.pem"
        with pem.open("x") as out:
            os.chmod(pem, 0o600)
            out.write(record["key"] + record["cert"])
        ctx.load_cert_chain(pem)
    if "peer" in record:
        ctx.verify_mode = ssl.CERT_REQUIRED
        ctx.verify_flags |= ssl.VERIFY_X509_PARTIAL_CHAIN
        ctx.load_verify_locations(cadata=record["peer"])
    return ctx


def check_meta(file):
    require(isinstance(file, dict) and type(file["size"]) is int and 0 < file["size"] <= MAX_FILE)
    require(len(base64.b64decode(file["hash"], validate=True)) == 32)


def receive_file(stream, path, meta):
    with tempfile.NamedTemporaryFile(dir=path.parent, prefix="incoming-", delete=False) as target:
        temp = Path(target.name)
        try:
            remaining = meta["size"]
            digest = hashlib.sha256()
            while remaining:
                data = take(stream, min(remaining, 65536))
                digest.update(data)
                target.write(data)
                remaining -= len(data)
            require(base64.b64encode(digest.digest()).decode() == meta["hash"])
            target.flush()
            os.fsync(target.fileno())
            # Never replace an existing immutable file by name.
            os.link(temp, path)
        finally:
            temp.unlink(missing_ok=True)


def exchange(stream, store, state, commit, transferring):
    """Metadata first, then only the missing immutable bytes. No archive lock over I/O."""
    doc = state["doc"]
    known = Log(doc)
    send(stream, op="catalog")
    offer = receive(stream)
    ids = offer["ids"]
    require(isinstance(ids, list) and len(ids) <= 400000 and all(valid_id(i) for i in ids))
    offered = set(ids)
    require(len(offered) == len(ids))
    need = [i for i in ids if i not in known.edits]
    send(stream, op="request", missing=need)
    reply = receive(stream)
    require(isinstance(reply["edits"], list) and [e["id"] for e in reply["edits"]] == need)
    idx = known.edits | {e["id"]: e for e in reply["edits"]}
    remote = dict(
        version=3, edits=[idx[i] for i in ids], removed=offer["removed"], purged=offer["purged"]
    )
    Log(remote).validate()
    incoming = offer["media"]
    require(isinstance(incoming, dict) and set(incoming) == files(remote))
    merged = merge(doc, remote, state["aliases"])
    local = store.inventory(doc)
    uploads = []
    downloads = {}
    for name in sorted(files(merged)):
        target = store.file(name)
        if name not in incoming:
            downloads[name] = local[name]
            check_meta(local[name])
            continue
        meta = incoming[name]
        check_meta(meta)
        if name in local:
            require(meta == local[name])
        elif target.exists():
            require(target.stat().st_size == meta["size"] and checksum(target) == meta["hash"])
        else:
            uploads.append(name)
    if shutil.disk_usage(store.root).free < sum(incoming[n]["size"] for n in uploads) + 8 * MIB:
        send(stream, op="full")
        return
    delta = [e for e in merged["edits"] if e["id"] not in offered]
    changed = bool(
        delta
        or need
        or uploads
        or downloads
        or set(merged["removed"]) != set(offer["removed"])
        or merged["purged"] != offer["purged"]
        or set(merged["removed"]) != set(doc["removed"])
        or merged["purged"] != doc["purged"]
    )
    if changed:
        transferring()
    send(
        stream,
        op="plan",
        changed=changed,
        upload=uploads,
        download=downloads,
        edits=delta,
        removed=merged["removed"],
        purged=merged["purged"],
    )
    ack = receive(stream)
    require(ack.get("op") == "ready")
    have = ack.get("have", [])
    require(isinstance(have, list) and set(have) <= downloads.keys())
    for name in have:
        downloads.pop(name, None)
    for name in uploads:
        receive_file(stream, store.file(name), incoming[name])
    send(stream, op="files")
    for name in downloads:
        with store.file(name).open("rb") as f:
            while data := f.read(65536):
                stream.sendall(data)
    require(receive(stream, 1024).get("op") == "commit")
    revision = commit(merged)
    if not revision:
        send(stream, op="retry")
        return
    send(stream, op="done", token=revision)
    # The phone sends this receipt only after committing its own revision.
    require(receive(stream, 1024).get("op") == "saved")
    return True


class PairingKeys:
    def load(self):
        raw = keychain._run("wifi-read")
        if not raw:
            raise ValueError("Свяжи телефон заново.")
        return json.loads(raw)

    def save(self, record):
        keychain._run("wifi-save", json.dumps(record).encode())

    def forget(self):
        keychain._run("wifi-forget")


def disconnect(stream):
    if stream is not None:
        with contextlib.suppress(OSError):
            stream.shutdown(socket.SHUT_RDWR)
        with contextlib.suppress(OSError):
            stream.close()


class Wifi:
    """One instance per Mac archive. Caller serialises UI commands with engine.lane."""

    def __init__(self, engine, keys=None):
        self.engine = engine
        self.store = engine.sync_store
        self.marker = self.store.root / "pair.json"
        self.keys = keys or PairingKeys()
        self.record = None
        self.context = None
        self.revision = secrets.token_hex(16)
        self.applied = 0
        self.transfers = 0
        self.listener = None
        self.stream = None
        self.host = self.mask = ""
        self.key_blocked = False
        self.port = 0
        self.available = False
        self.code = ""
        self.until = 0
        self.candidate = ""
        self.answer = threading.Event()
        self.problem = ""
        self.busy = False
        saved = load(checked(self.marker)) if self.marker.exists() else {}
        self.unlinking = saved.get("unlinking", False)
        self.last = saved.get("last", 0)
        self.preferred = saved.get("port", 0)

    def changed(self):
        self.revision = secrets.token_hex(16)

    def stop(self):
        listener, stream = self.listener, self.stream
        self.listener = self.stream = None
        self.available = False
        self.port = 0
        self.code = self.candidate = ""
        self.until = 0
        self.answer.set()
        self.record = self.context = None
        self.key_blocked = False
        self.busy = False
        disconnect(listener)
        disconnect(stream)

    def _start(self, host, mask, record):
        subnet = ipaddress.IPv4Network((host, mask), strict=False)
        require(subnet.prefixlen > 0)
        context = server_context(record)
        listener = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        try:
            # Preserve the QR endpoint on restart when the router blocks mDNS.
            # If the port has been taken, advertise a new ephemeral one.
            preferred = self.preferred if "peer" in record else 0
            try:
                listener.bind((host, preferred))
            except OSError:
                if not preferred:
                    raise
                listener.bind((host, 0))
            listener.listen(3)
            listener.settimeout(1)
        except Exception:
            listener.close()
            raise
        self.record = record
        self.context = context
        self.host, self.mask = host, mask
        self.port = listener.getsockname()[1]
        self.listener = listener
        self.problem = ""
        self.changed()
        threading.Thread(target=self._listen, args=(listener, subnet), daemon=True).start()

    def _revoke(self):
        # Persist the barrier before notifying the peer. Only the final
        # acknowledgement can use this identity after a restart.
        dump(self.marker, dict(last=self.last, port=self.preferred, unlinking=True))
        self.unlinking = True
        self.busy = False
        self.problem = ""

    def _forget(self):
        self.stop()
        if self.marker.exists():
            self.keys.forget()
            self.marker.unlink()
        self.unlinking = False
        self.last = self.preferred = 0
        self.problem = ""

    def command(self, args):
        action = args.get("action", "status")
        host = args.get("host", "")
        if action == "forget":
            self._forget()
        elif action == "unlink" and self.marker.exists():
            self._revoke()
            stream, self.stream = self.stream, None
            disconnect(stream)
        elif action in ("stop", "cancel"):
            # Dismissing the QR popover can race the successful confirmation.
            # Acknowledgement must reach the phone even if that UI goes away.
            if action == "stop" or (not self.marker.exists() and not self.answer.is_set()):
                self.stop()
                self.problem = ""
        else:
            if self.listener and (
                host != self.host
                or self.mask != args.get("mask")
                or (self.until and time.monotonic() > self.until)
            ):
                self.stop()
            if action == "invite":
                require(host and not self.marker.exists())
                self.stop()
                self.code = secrets.token_urlsafe(32)
                self.until = time.monotonic() + 120
                self.answer = threading.Event()
                self._start(host, args["mask"], identity())
            elif action == "confirm":
                require(
                    self.candidate
                    and args["pin"] == self.candidate
                    and self.until > time.monotonic()
                )
                self.answer.set()
            elif action == "refresh":
                self.key_blocked = False
                self.changed()
            if host and self.listener is None and self.marker.exists() and not self.key_blocked:
                try:
                    record = self.keys.load()
                    self._start(host, args["mask"], record)
                except (ValueError, KeyError, ssl.SSLError):
                    # Never prompt for Keychain access on every heartbeat.
                    self.key_blocked = True
                    self.problem = (
                        "Нет доступа к ключу пары. Проверь Связку ключей и нажми «Обновить сейчас»."
                    )
                except OSError:
                    self.problem = "Нет доступа к Wi-Fi. Проверь разрешение на локальную сеть."
            self.available = args.get("available") is True
        paired = self.marker.exists()
        pin = fingerprint(self.record) if self.record else ""
        qr = f"nab1|{host}|{self.port}|{pin}|{self.code}" if self.code and self.listener else ""
        return dict(
            paired=paired,
            unlinking=self.unlinking,
            transfers=self.transfers,
            invite=qr,
            confirm=self.candidate,
            last=self.last,
            port=self.port,
            service="NAB-" + pin[:16] if pin else "",
            busy=self.busy,
            problem=self.problem,
            applied=self.applied,
        )

    def _pair(self, stream, request):
        require(request.get("op") == "pair" and self.code and time.monotonic() < self.until)
        require(hmac.compare_digest(self.code, request["code"]))
        cert = base64.b64decode(request["cert"], validate=True)
        require(100 <= len(cert) <= 8192)
        pin = hashlib.sha256(cert).hexdigest()[:8].upper()
        with self.engine.lane:
            require(self.stream is stream and self.code and time.monotonic() < self.until)
            pending = {**self.record, "peer": ssl.DER_cert_to_PEM_cert(cert)}
            context = server_context(pending)
            self.candidate = pin
            self.code = ""
            answer = self.answer
        send(stream, op="confirm", pin=pin)
        if not answer.wait(max(0, self.until - time.monotonic())):
            return
        # Confirm that the same foreground phone is still waiting. A cancelled
        # scan must not leave the Mac paired with a phone that has gone away.
        stream.settimeout(8)
        send(stream, op="approved")
        require(receive(stream, 1024).get("op") == "accept")
        with self.engine.lane:
            require(
                self.stream is stream and self.candidate == pin and self.until > time.monotonic()
            )
            self.keys.save(pending)
            self.preferred = self.port
            dump(self.marker, {"last": 0, "port": self.port})
            self.record = pending
            self.context = context
            self.candidate = ""
            self.until = 0
            self.changed()
        send(stream, op="paired")

    def _ready(self, stream):
        studio = self.engine.studio
        return (
            self.stream is stream
            and not self.unlinking
            and self.available
            and not studio.owner
            and not studio.pending_photo
            and self.engine.pending is None
            and self.marker.exists()
        )

    def _sync(self, stream, request, record):
        require(request.get("op") in ("sync", "unlink"))
        require(stream.getpeercert(binary_form=True) == ssl.PEM_cert_to_DER_cert(record["peer"]))
        with self.engine.lane:
            require(self.stream is stream and self.record is record and self.marker.exists())
            if self.unlinking or request["op"] == "unlink":
                if not self.unlinking:
                    self._revoke()
                status = "unlink"
            elif not self._ready(stream):
                status = "retry"
            elif request.get("known") == self.revision:
                self.problem = ""
                status = "unchanged"
            else:
                status = ""
                self.problem = ""
                revision = self.revision
                state = self.store.snapshot()
        if status:
            send(stream, op=status)
            if status == "unlink":
                # A lost receipt leaves the same revocation ready for retry.
                stream.settimeout(8)
                require(receive(stream, 1024).get("op") == "unlinked")
                with self.engine.lane:
                    if self.stream is stream and self.record is record and self.unlinking:
                        self._forget()
            return

        def transferring():
            with self.engine.lane:
                require(self._ready(stream))
                self.busy = True

        def commit(doc):
            with self.engine.lane:
                if not self._ready(stream) or self.revision != revision:
                    return None
                if state["doc"] != doc:
                    self.engine.studio.finish_photos()
                    self.engine.studio.recent = None
                    self.store.apply(state, doc)
                    self.changed()
                    self.applied += 1
                self.store.collect(doc)
                return self.revision

        if exchange(stream, self.store, state, commit, transferring):
            with self.engine.lane:
                if self.stream is stream:
                    if self.busy:
                        self.transfers += 1
                    self.last = now_ms()
                    self.preferred = self.port
                    dump(self.marker, dict(last=self.last, port=self.port))

    def _listen(self, listener, subnet):
        while self.listener is listener:
            try:
                raw, (address, _) = listener.accept()
            except TimeoutError:
                continue
            except OSError:
                return
            stream = raw
            authenticated = False
            try:
                require(ipaddress.ip_address(address) in subnet)
                with self.engine.lane:
                    require(self.listener is listener)
                    context, record = self.context, self.record
                    stream = context.wrap_socket(
                        raw, server_side=True, do_handshake_on_connect=False
                    )
                    self.stream = stream
                stream.settimeout(5)
                stream.do_handshake()
                stream.settimeout(45)
                request = receive(stream, 16384)
                require(request.get("protocol") == PROTOCOL)
                if "peer" not in record:
                    self._pair(stream, request)
                else:
                    authenticated = True
                    self._sync(stream, request, record)
            except Exception:
                # Never expose peer data, network exceptions, QR or credentials.
                with self.engine.lane:
                    if (
                        self.stream is stream
                        and not self.unlinking
                        and (authenticated or self.candidate)
                    ):
                        self.problem = "Обмен прерван. Проверь связь и свободное место."
                        if self.candidate:
                            self.stop()
            finally:
                disconnect(stream)
                with self.engine.lane:
                    if self.stream is stream:
                        self.stream = None
                        self.busy = False
