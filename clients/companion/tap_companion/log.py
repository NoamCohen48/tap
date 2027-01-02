"""What happened, in ``companion.log``: connections, which tools ran and how long they took, and what went wrong.

What the person said, what is on the phone's screen, the answers and every key stay out."""

from __future__ import annotations

import collections
import logging
import logging.handlers
import os
import pathlib
import sys
import time
from collections.abc import Iterator

NAME = "companion.log"
LARGEST = 1 << 20
log = logging.getLogger("tap-companion")


class _OneLine(logging.Formatter):
    def format(self, record: logging.LogRecord) -> str:
        return "".join(c if c.isprintable() else " " for c in super().format(record))


def begin(folder: pathlib.Path, show: bool) -> None:
    """Writes to the file from now on, and to the terminal too if ``show``."""
    end()
    (folder / NAME).touch(mode=0o600)
    handlers: list[logging.Handler] = [logging.handlers.RotatingFileHandler(folder / NAME, maxBytes=LARGEST, backupCount=1, encoding="utf-8")]
    if show:
        handlers.append(logging.StreamHandler(sys.stderr))
    for handler, when in zip(handlers, ("%Y-%m-%d %H:%M:%S", "%H:%M:%S")):
        handler.setFormatter(_OneLine("%(asctime)s  %(message)s", when))
        log.addHandler(handler)
    log.setLevel(logging.INFO)
    log.propagate = False


def end() -> None:
    for handler in list(log.handlers):
        log.removeHandler(handler)
        handler.close()


def last(folder: pathlib.Path, count: int) -> list[str]:
    lines: collections.deque[str] = collections.deque(maxlen=count)
    for path in (folder / f"{NAME}.1", folder / NAME):
        if path.exists():
            with path.open(encoding="utf-8", errors="replace") as text:
                lines.extend(line.rstrip("\n") for line in text)
    return list(lines)


def follow(folder: pathlib.Path, pause: float = 0.3) -> Iterator[str]:
    """New lines as they come, also after the file was full and a new one began."""
    path = folder / NAME
    path.touch(mode=0o600)
    text = path.open(encoding="utf-8", errors="replace")
    text.seek(0, os.SEEK_END)
    part = ""
    try:
        while True:
            # Looked at first: what was written before the change is then still read below.
            try:
                changed = not os.path.samestat(os.fstat(text.fileno()), path.stat())
            except FileNotFoundError:
                changed = False
            for piece in text:
                part += piece
                if part.endswith("\n"):
                    yield part.rstrip("\n")
                    part = ""
            if changed:
                text.close()
                text = path.open(encoding="utf-8", errors="replace")
            else:
                time.sleep(pause)
    finally:
        text.close()
