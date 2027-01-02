"""Where the program keeps things: ``~/.tap/companion``, which only its owner can read."""

from __future__ import annotations

import contextlib
import os
import pathlib
import sys
from collections.abc import Iterator

from . import CompanionError


def folder() -> pathlib.Path:
    made = pathlib.Path.home() / ".tap" / "companion"
    made.mkdir(parents=True, exist_ok=True, mode=0o700)
    return made


def write(path: pathlib.Path, data: bytes) -> None:
    """Whole or not at all, and never readable by others."""
    new = path.with_suffix(".new")
    new.unlink(missing_ok=True)
    with os.fdopen(os.open(new, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "wb") as out:
        out.write(data)
    new.replace(path)

@contextlib.contextmanager
def exclusive(folder: pathlib.Path, name: str = "companion.lock") -> Iterator[None]:
    """Only one server or offline phone edit can own the saved state."""
    with (folder / name).open("ab") as lock:
        try:
            if sys.platform == "win32":
                import msvcrt

                msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl

                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError:
            raise CompanionError("tap-companion is already running or changing phones; try again shortly") from None
        yield
