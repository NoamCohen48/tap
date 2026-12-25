"""``tap-test.toml``: names the command that lists and runs the project's tests, for any framework."""

from __future__ import annotations

import pathlib
import shlex
import sys
from collections.abc import Sequence
from dataclasses import dataclass

from .runner import Start

if sys.version_info >= (3, 11):
    import tomllib
else:
    import tomli as tomllib

NAME = "tap-test.toml"


class BadConfig(Exception):
    """The file cannot be used, in words for its author."""


@dataclass(frozen=True)
class CommandRunner:
    """The project's own command, called with ``list`` or with ``run`` and the ids of the tests."""

    directory: pathlib.Path
    command: tuple[str, ...]
    watch: tuple[str, ...]

    name = f"The runner of {NAME}"

    def watched_folder(self, root: pathlib.Path) -> pathlib.Path:
        return self.directory

    def list(self) -> Start:
        return self._start("list")

    def run(self, test_ids: Sequence[str] | None, root: pathlib.Path) -> Start:
        return self._start("run", *(test_ids or ()))

    def _start(self, *words: str) -> Start:
        command = [*self.command, *words]
        return Start(command, shown=shlex.join(command))

    def unlisted(self, test_id: str) -> tuple[str, str]:
        return test_id, ""


def load(directory: pathlib.Path) -> CommandRunner | None:
    """The runner this folder's ``tap-test.toml`` names; None without the file. Only this folder's:
    a file further up, which someone else may have put there, must not decide what is run."""
    try:
        data = tomllib.loads((directory / NAME).read_text("utf-8"))
    except FileNotFoundError:
        return None
    except (OSError, UnicodeDecodeError, tomllib.TOMLDecodeError) as error:
        raise BadConfig(f"{NAME}: {error}") from None
    runner = data.pop("runner", None)
    if not isinstance(runner, dict) or data:
        raise BadConfig(f"{NAME}: it has one table, [runner]")
    if unknown := runner.keys() - {"command", "watch"}:
        raise BadConfig(f"{NAME}: [runner] has no {min(unknown)!r}, only command and watch")
    command = _words(runner.get("command"), "command", 'such as ["./my-runner"]')
    watch = _words(runner.get("watch"), "watch", 'such as ["src/**/*.kt"]')
    for pattern in watch:
        if pattern.startswith("/") or ".." in pattern.split("/"):
            raise BadConfig(f"{NAME}: watch is about files in this folder, not {pattern!r}; use --also-watch for others")
    return CommandRunner(directory, command, watch)


def _words(value: object, name: str, example: str) -> tuple[str, ...]:
    if not isinstance(value, list) or not value or not all(isinstance(word, str) and word for word in value):
        raise BadConfig(f"{NAME}: [runner] {name} must be a list of words, {example}")
    return tuple(value)
