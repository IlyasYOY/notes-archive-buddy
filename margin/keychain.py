"""Separate, app-owned Keychain entries for the API and local pairing."""

import re
import subprocess

from .files import ROOT

HELPER = ROOT / ".build" / "keychain"


class KeychainError(ValueError):
    """Messages here are shown in Settings. Never include helper output."""


def _run(operation, value=b""):
    try:
        result = subprocess.run(
            [str(HELPER), operation],
            input=value,
            stdout=subprocess.PIPE if operation in ("read", "wifi-read") else subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            timeout=55,
            check=False,
        )
    except FileNotFoundError:
        raise KeychainError("Связка ключей недоступна. Проверь установку приложения.") from None
    except (OSError, subprocess.TimeoutExpired):
        raise KeychainError("Нет ответа от Связки ключей macOS.") from None
    if result.returncode == 2 and operation in ("status", "read", "wifi-read"):
        return None
    if result.returncode:
        raise KeychainError("Не удалось открыть Связку ключей macOS. Проверь доступ.")
    return result.stdout if operation in ("read", "wifi-read") else True


def configured():
    return _run("status") is True


def save(value):
    if not isinstance(value, str) or not re.fullmatch(r"sk-[A-Za-z0-9_-]{12,1021}", value.strip()):
        raise KeychainError(
            "Проверь ключ OpenAI API. Он должен начинаться с sk- и быть без пробелов."
        )
    _run("save", value.strip().encode("ascii"))


def read():
    key = _run("read")
    if not key or not re.fullmatch(rb"sk-[A-Za-z0-9_-]{12,1021}", key):
        raise KeychainError("Добавь ключ OpenAI API в «Настройках». Страница осталась на Mac.")
    return key.decode("ascii")
