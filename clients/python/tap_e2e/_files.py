"""Moving files to and from a device in chunks."""

from __future__ import annotations

import os
import tempfile
from collections.abc import Callable, Iterable, Iterator

from .errors import TapError

MAX_FILE_BYTES = 512 << 20
"""Largest file ``push_file``, ``pull_file`` and ``add_media`` move (512 MiB)."""

FILE_CHUNK_BYTES = 1 << 20
"""Size of each chunk the file uploads stream."""

FILE_DEADLINE = 600.0
"""A file transfer's whole-call deadline: the server's 5-minute adb transfer plus the upload."""


def source(
    content: bytes | bytearray | memoryview | str | os.PathLike[str],
) -> tuple[int, Callable[[], Iterator[bytes]]]:
    """The size and a chunk reader of file content (bytes) or a local file (a path)."""
    if isinstance(content, (bytes, bytearray, memoryview)):
        data = bytes(content)
        size = len(data)

        def from_bytes() -> Iterator[bytes]:
            for start in range(0, size, FILE_CHUNK_BYTES):
                yield data[start : start + FILE_CHUNK_BYTES]

        reader = from_bytes
    elif isinstance(content, (str, os.PathLike)):
        path = os.fspath(content)
        size = os.path.getsize(path)  # raises for a missing file before any RPC

        def from_file() -> Iterator[bytes]:
            with open(path, "rb") as file:
                while chunk := file.read(FILE_CHUNK_BYTES):
                    yield chunk

        reader = from_file
    else:
        raise TypeError(f"file content is bytes or a local path, not {type(content).__name__}")
    if size > MAX_FILE_BYTES:
        raise ValueError(f"at most {MAX_FILE_BYTES} bytes are sent, not {size}")
    return size, reader


def upload(header, chunks: Callable[[], Iterator[bytes]], part: Callable[[bytes], object]) -> Iterator:
    yield header
    for chunk in chunks():
        yield part(chunk)


def receive(parts: Iterable, write: Callable[[bytes], object], device_path: str, serial: str) -> None:
    """Writes a ``PullFile`` stream and checks that all of the file arrived."""
    expected, received = -1, 0
    for part in parts:
        if expected < 0:
            expected = part.size_bytes
        received += len(part.chunk)
        write(part.chunk)
    if received != expected:
        raise TapError(f"pulled {received} of {expected} bytes of {device_path} from {serial}")


def replace(to: str | os.PathLike[str], fill: Callable[[Callable[[bytes], object]], object]) -> None:
    """Writes the local file ``to`` with ``fill``; it is replaced only once ``fill`` returned."""
    target = os.path.abspath(os.fspath(to))
    handle, partial = tempfile.mkstemp(prefix=os.path.basename(target), suffix=".part", dir=os.path.dirname(target))
    try:
        with os.fdopen(handle, "wb") as out:
            fill(out.write)
        os.replace(partial, target)
    finally:
        if os.path.exists(partial):
            os.remove(partial)
