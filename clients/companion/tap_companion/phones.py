"""The paired phones. Each has a key of its own, so that one can be removed without the others."""

from __future__ import annotations

import dataclasses
import hashlib
import hmac
import json
import pathlib
import secrets
import threading
import time

from . import CompanionError, files

FRESH = 60.0
"""When a phone was seen is written at most this often."""


@dataclasses.dataclass
class Phone:
    id: str
    name: str
    key: str
    """Only a hash, so that a copy of the file lets nobody in."""
    paired: float
    seen: float


def plain(name: object) -> str:
    """The name comes from the phone and is shown in a terminal: no control characters, and not too long."""
    return " ".join("".join(c if c.isprintable() else " " for c in str(name or "")).split())[:40] or "Phone"


def _hash(key: str) -> str:
    return hashlib.sha256(key.encode()).hexdigest()


class Phones:
    def __init__(self, folder: pathlib.Path):
        self._file = folder / "phones.json"
        self._lock = threading.Lock()
        saved = json.loads(self._file.read_text()) if self._file.exists() else []
        # The first builds kept nothing but the hash.
        self._all = [Phone(one[:12], "Phone", one, 0, 0) if isinstance(one, str) else Phone(**one) for one in saved]
        self._written = 0.0

    def all(self) -> list[Phone]:
        with self._lock:
            return [dataclasses.replace(phone) for phone in self._all]

    def add(self, name: object) -> tuple[Phone, str]:
        """The new phone and its key, which is not kept."""
        key, now = secrets.token_urlsafe(32), time.time()
        with self._lock:
            digest = _hash(key)
            phone = Phone(digest[:12], plain(name), digest, now, now)
            self._all.append(phone)
            self._write()
        return phone, key

    def of(self, key: str) -> Phone | None:
        given = _hash(key)
        with self._lock:
            found = [phone for phone in self._all if hmac.compare_digest(given, phone.key)]
            if not found:
                return None
            found[0].seen = time.time()
            if found[0].seen - self._written > FRESH:
                self._write()
            return found[0]

    def contains(self, id: str) -> bool:
        with self._lock:
            return any(phone.id == id for phone in self._all)

    def find(self, which: str) -> Phone:
        """By ID, or by a name that only one phone has."""
        phones = self.all()
        found = [one for one in phones if one.id == which.lower()] or [one for one in phones if one.name.lower() == which.lower()]
        if len(found) != 1:
            why = "several phones are called" if found else "there is no phone"
            raise CompanionError(f"{why} {which!r}: use an ID from tap-companion phones")
        return found[0]

    def remove(self, id: str) -> None:
        with self._lock:
            self._all = [phone for phone in self._all if phone.id != id]
            self._write()

    def rename(self, id: str, name: str) -> None:
        with self._lock:
            for phone in self._all:
                if phone.id == id:
                    phone.name = plain(name)
            self._write()

    def _write(self) -> None:
        self._written = time.time()
        files.write(self._file, json.dumps([dataclasses.asdict(phone) for phone in self._all]).encode())
