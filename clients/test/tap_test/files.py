"""Which files of the project changed, by looking at them: works the same on every system and disk."""

from __future__ import annotations

import os
import pathlib
import re
from collections.abc import Sequence

# Shown by the page wherever they are in the project; other files only when they are watched or a test names them.
SOURCES = (".py", ".kt", ".java")
_SKIPPED = {"node_modules", "__pycache__", "venv", "build", "dist", "tap-artifacts", "site-packages"}

Stamps = dict[str, tuple[int, int]]


def matcher(patterns: Sequence[str]) -> re.Pattern[str]:
    """Matches a path relative to the project, with ``/``: ``**/`` is any number of folders, ``*`` and
    ``?`` stay within one name."""
    words = {"**/": "(?:.*/)?", "**": ".*", "*": "[^/]*", "?": "[^/]"}
    parts = (re.split(r"(\*\*/|\*\*|\*|\?)", pattern) for pattern in patterns)
    return re.compile("|".join("".join(words.get(part, re.escape(part)) for part in each) for each in parts))


def scan(root: pathlib.Path, watched: re.Pattern[str], also: Sequence[pathlib.Path] = ()) -> Stamps:
    """Time and size of the project's files that ``watched`` matches, and of every file at or below
    ``also`` (an APK, a folder of test data). Hidden folders and environments are left out."""
    found: Stamps = {}
    pending = [str(root)]
    while pending:
        try:
            entries = list(os.scandir(pending.pop()))
        except OSError:
            continue
        # An environment with any name.
        if any(entry.name == "pyvenv.cfg" for entry in entries):
            continue
        for entry in entries:
            if entry.is_dir(follow_symlinks=False):
                if entry.name not in _SKIPPED and not entry.name.startswith("."):
                    pending.append(entry.path)
            elif watched.fullmatch(os.path.relpath(entry.path, root).replace(os.sep, "/")):
                _add(found, entry.path)
    for extra in also:
        if extra.is_dir():
            for path in extra.rglob("*"):
                if path.is_file():
                    _add(found, str(path))
        else:
            _add(found, str(extra))
    return found


def _add(found: Stamps, path: str) -> None:
    try:
        status = os.stat(path)
    except OSError:
        return
    found[path] = (status.st_mtime_ns, status.st_size)


class Changes:
    """Tells of a change once the files have stood still between two looks: a build that is still
    writing an APK is not a finished one."""

    def __init__(self, stamps: Stamps) -> None:
        self._told = self._last = stamps

    def look(self, stamps: Stamps) -> set[str]:
        """The files changed, added or removed since the last answer; empty while they still change."""
        settled = stamps == self._last
        self._last = stamps
        if not settled or stamps == self._told:
            return set()
        changed = {path for path in stamps.keys() | self._told.keys() if stamps.get(path) != self._told.get(path)}
        self._told = stamps
        return changed
