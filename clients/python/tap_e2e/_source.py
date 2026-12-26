"""Which lines of the caller's project made a call (``LoggedEvent.source``)."""
from __future__ import annotations

import os
import sys
import traceback
from types import FrameType

from ._gen import event_log_pb2 as pb

# The ``tap-source-bin`` header: a serialized ``SourceStack``.
HEADER = "tap-source-bin"
# The server refuses longer stacks and names.
MAX_FRAMES = 8
_MAX_CHARS = 1024
_PACKAGE = os.path.dirname(os.path.abspath(__file__)) + os.sep
# Installed code that lives below a project's directory is not the project's.
_INSTALLED = (f"{os.sep}site-packages{os.sep}", f"{os.sep}dist-packages{os.sep}")


class SourceRoot:
    """A project directory; ``stack`` and ``raised`` give the frames of code below it."""

    def __init__(self, root: str | os.PathLike[str]):
        self._root = os.path.join(os.path.abspath(root), "")
        self._files: dict[str, str | None] = {}
        self.seen: dict[tuple[str, int], pb.SourceLocation] = {}
        """Every place ``stack`` and ``raised`` found, once, until someone clears it."""

    def stack(self) -> list[pb.SourceLocation]:
        """The running code's project frames, innermost first."""
        frames: list[pb.SourceLocation] = []
        frame: FrameType | None = sys._getframe(1)
        while frame is not None and len(frames) < MAX_FRAMES:
            self._add(frames, frame.f_code.co_filename, frame.f_lineno, frame.f_code.co_name)
            frame = frame.f_back
        return frames

    def raised(self, error: BaseException) -> list[pb.SourceLocation]:
        """The project frames ``error`` passed through, innermost first."""
        frames: list[pb.SourceLocation] = []
        for frame, line in reversed(list(traceback.walk_tb(error.__traceback__))):
            if len(frames) == MAX_FRAMES:
                break
            self._add(frames, frame.f_code.co_filename, line, frame.f_code.co_name)
        return frames

    def _add(self, frames: list[pb.SourceLocation], filename: str, line: int | None, function: str) -> None:
        if filename not in self._files:
            self._files[filename] = self._relative(filename)
        file = self._files[filename]
        if file is not None and line:
            place = pb.SourceLocation(file=file, line=line, function=function[:_MAX_CHARS])
            frames.append(place)
            self.seen[file, line] = place

    def text(self, file: str) -> str | None:
        """What a file of the project says now; None when it cannot be read."""
        try:
            with open(self._root + file, encoding="utf-8", errors="replace") as source:
                return source.read()
        except OSError:
            return None

    def _relative(self, filename: str) -> str | None:
        path = os.path.abspath(filename)
        if filename.startswith("<") or not path.startswith(self._root) or path.startswith(_PACKAGE):
            return None
        if any(part in path for part in _INSTALLED):
            return None
        # A name that is not UTF-8 holds surrogates, which a protobuf string cannot.
        relative = path[len(self._root):].replace(os.sep, "/").encode("utf-8", "replace").decode()
        return relative if len(relative) <= _MAX_CHARS else None
