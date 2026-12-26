"""The Tap server's native executable, ``tap``, for the platform this wheel was built for."""

from __future__ import annotations

import os
import pathlib
import sys

__all__ = ["binary"]


def binary() -> str:
    """The path of the packaged ``tap`` executable."""
    return str(pathlib.Path(__file__).with_name("bin") / "tap")


def main() -> None:
    """The ``tap`` command: becomes the executable, with the same arguments."""
    path = binary()
    os.execv(path, [path, *sys.argv[1:]])
