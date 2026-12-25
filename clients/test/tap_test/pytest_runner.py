"""pytest as a runner: what tap-test uses when the project has no ``tap-test.toml``."""

from __future__ import annotations

import os
import pathlib
import shlex
import sys
from collections.abc import Mapping, Sequence
from dataclasses import dataclass

from .runner import Start

PLUGIN_DIR = pathlib.Path(__file__).parent / "_plugin"
PLUGIN = "tap_test_reporter"


def find_python(directory: pathlib.Path, environ: Mapping[str, str] = os.environ) -> str:
    """The Python the project's tests run with: the active environment's, else the project's
    ``.venv``, else the one ``tap-test`` runs in."""
    name = "Scripts/python.exe" if os.name == "nt" else "bin/python"
    active = environ.get("VIRTUAL_ENV")
    for home in (pathlib.Path(active) if active else None, directory / ".venv", directory / "venv"):
        if home is not None and (home / name).exists():
            return str(home / name)
    return sys.executable


@dataclass(frozen=True)
class PytestRunner:
    directory: pathlib.Path
    python: str = sys.executable
    paths: tuple[str, ...] = ()
    """What to collect; empty: pytest's own choice."""
    options: tuple[str, ...] = ()

    name = "pytest"
    watch = ("**/*.py", "**/pytest.ini", "**/pyproject.toml", "**/tox.ini", "**/setup.cfg")

    def watched_folder(self, root: pathlib.Path) -> pathlib.Path:
        return root

    def list(self) -> Start:
        return self._start(["--collect-only", "-q", *self.paths])

    def run(self, test_ids: Sequence[str] | None, root: pathlib.Path) -> Start:
        """pytest reads its arguments relative to where it starts, not to the ids' ``root``."""
        if test_ids is None:
            return self._start(self.paths)
        prefix = os.path.relpath(root, self.directory)
        return self._start(
            test_ids if prefix == "." else [f"{pathlib.PurePath(prefix).as_posix()}/{i}" for i in test_ids]
        )

    def _start(self, words: Sequence[str]) -> Start:
        python_path = os.pathsep.join(filter(None, [str(PLUGIN_DIR), os.environ.get("PYTHONPATH")]))
        return Start(
            [self.python, "-m", "pytest", "-p", PLUGIN, *self.options, *words],
            # Without the reporter, which only tap-test needs.
            shown=shlex.join([self.python, "-m", "pytest", *self.options, *words]),
            environment={"PYTHONPATH": python_path, "PYTHONUNBUFFERED": "1"},
            interrupt_all=False,  # pytest ends its own workers
        )

    def unlisted(self, test_id: str) -> tuple[str, str]:
        return test_id.split("::")[-1], test_id.split("::")[0]
