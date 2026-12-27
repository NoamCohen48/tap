"""Saving what the server streams, followed by its checksum, to a file."""

from __future__ import annotations

import contextlib
import errno
import hashlib
import logging
import os
import pathlib
import tempfile
from collections.abc import Callable, Iterator
from types import TracebackType
from typing import IO, Any

from .client import mapped_errors
from .errors import TapError

_log = logging.getLogger("tap_e2e")


class Destination:
    """A file that appears at its path only when it is complete. Opened before the device starts
    what will be saved, so that a path that cannot be written fails while nothing runs yet. The
    path is made absolute then too: the test may change its directory meanwhile."""

    def __init__(self, path: str | os.PathLike[str], extensions: tuple[str, ...] = ()) -> None:
        """``extensions``: the ones ``finish`` may give the file, by its content."""
        self._target = pathlib.Path(path).absolute()
        self._extensions = extensions
        for target in [self._named(extension) for extension in extensions] or [self._target]:
            if target.is_dir():
                raise IsADirectoryError(errno.EISDIR, "a folder is in the place of the file", str(target))
        self._target.parent.mkdir(parents=True, exist_ok=True)
        self.stream: IO[bytes] = tempfile.NamedTemporaryFile(dir=self._target.parent, prefix=".tap-", delete=False)  # noqa: SIM115
        self._partial = pathlib.Path(self.stream.name)

    def _named(self, extension: str) -> pathlib.Path:
        """The path with ``extension``, instead of a known one it has, else added to it."""
        target = self._target
        replaces = target.suffix[1:].lower() in self._extensions
        return target.with_suffix(f".{extension}") if replaces else target.with_name(f"{target.name}.{extension}")

    def finish(self, extension: str | None = None) -> pathlib.Path:
        """Puts the file in its place, with the ``extension`` its content needs."""
        self.stream.close()
        target = self._target if extension is None else self._named(extension)
        os.replace(self._partial, target)
        return target

    def __enter__(self) -> Destination:
        return self

    def __exit__(self, kind: type[BaseException] | None, error: BaseException | None, traceback: TracebackType | None) -> None:
        """Removes what was written unless it was finished."""
        self.stream.close()
        self._partial.unlink(missing_ok=True)


@contextlib.contextmanager
def ended_by(end: Callable[[], None], what: str) -> Iterator[None]:
    """Runs ``end``, which stops something on the device, however the block ends. When the block
    failed, its error is the one to report, and one of ``end`` is logged."""
    try:
        yield
    except BaseException:
        try:
            end()
        except Exception as error:
            _log.warning("%s was not saved: %s", what, error)
        raise
    end()


def save(serial: str, call: Callable[[], Any], destination: Destination, *, what: str, failed: str) -> tuple[Any, pathlib.Path]:
    """Writes the chunks of ``call``'s stream to ``destination``, finished only once the checksum
    matches. Returns the stream's last message and the path. ``what`` and ``failed`` name the file
    in errors."""
    digest = hashlib.sha256()
    result = None
    with mapped_errors(serial):
        parts = call()
        try:
            for part in parts:
                if result is not None:
                    raise TapError(f"unexpected data after the {what} checksum for {serial}")
                if part.HasField("result"):
                    result = part.result
                else:
                    digest.update(part.chunk)
                    destination.stream.write(part.chunk)
        finally:
            parts.cancel()
    if result is None or digest.hexdigest() != result.sha256:
        raise TapError(f"{failed} failed its checksum")
    return result, destination.finish()
