"""Saving what the server streams, followed by its checksum, to a file."""

from __future__ import annotations

import hashlib
import os
import pathlib
import tempfile
from collections.abc import Callable
from typing import Any

from .client import mapped_errors
from .errors import TapError


def save(
    serial: str, call: Callable[[], Any], to: str | os.PathLike[str], *, prefix: str, what: str, failed: str,
) -> tuple[Any, pathlib.Path]:
    """Writes the chunks of ``call``'s stream to ``to``, replaced only once the checksum matches.
    Returns the stream's last message and the path. ``what`` and ``failed`` name the file in errors."""
    target = pathlib.Path(to).absolute()
    target.parent.mkdir(parents=True, exist_ok=True)
    stream = tempfile.NamedTemporaryFile(dir=target.parent, prefix=prefix, delete=False)
    partial = pathlib.Path(stream.name)
    try:
        digest = hashlib.sha256()
        result = None
        with stream, mapped_errors(serial):
            parts = call()
            try:
                for part in parts:
                    if result is not None:
                        raise TapError(f"unexpected data after the {what} checksum for {serial}")
                    if part.HasField("result"):
                        result = part.result
                    else:
                        digest.update(part.chunk)
                        stream.write(part.chunk)
            finally:
                parts.cancel()
        if result is None or digest.hexdigest() != result.sha256:
            raise TapError(f"{failed} failed its checksum")
        os.replace(partial, target)
    finally:
        partial.unlink(missing_ok=True)
    return result, target
