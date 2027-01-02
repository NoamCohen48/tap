"""How the other commands talk to the program that runs: over its own connection, with a key only its owner can read."""

from __future__ import annotations

import contextlib
import http.client
import json
import os
import pathlib
import secrets
import ssl
from collections.abc import Iterator

from . import CompanionError, files


def _file(folder: pathlib.Path) -> pathlib.Path:
    return folder / "running.json"


@contextlib.contextmanager
def running(folder: pathlib.Path, host: str, port: int) -> Iterator[str]:
    """Tells the other commands where this one listens, for as long as it does. Gives their key."""
    key = secrets.token_urlsafe(32)
    files.write(_file(folder), json.dumps({"host": "127.0.0.1" if host == "0.0.0.0" else host, "port": port, "key": key, "pid": os.getpid()}).encode())
    try:
        yield key
    finally:
        _file(folder).unlink(missing_ok=True)


def ask(folder: pathlib.Path, what: str, **more: str) -> dict | None:
    """The running program's answer, or None when none runs: a file left by one that was killed is no sign of it."""
    try:
        place = json.loads(_file(folder).read_text())
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        context.check_hostname = False  # Its certificate names no address, and is the only one that is trusted.
        context.load_verify_locations(folder / "computer.pem")
        connection = http.client.HTTPSConnection(place["host"], place["port"], context=context, timeout=5)
        try:
            connection.request("POST", f"/v1/computer/{what}", json.dumps(more), {"Authorization": f"Bearer {place['key']}"})
            reply = connection.getresponse()
            answer = json.loads(reply.read())
        finally:
            connection.close()
    except (OSError, ValueError, KeyError, http.client.HTTPException):
        return None
    if reply.status == 401:
        return None
    if reply.status != 200:
        raise CompanionError(answer.get("error", "the running tap-companion did not understand"))
    return answer
