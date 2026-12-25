"""What a runner tells tap-test while it lists or runs tests: one JSON object per line, whose ``type``
is a key of ``KINDS`` and whose other keys are the fields of that class. ``docs/test/runners.md``
describes them for people who write a runner."""

from __future__ import annotations

import dataclasses
import json
from dataclasses import dataclass


class BadEvent(Exception):
    """A line that is not one of these events, in words for the runner's author."""


@dataclass(frozen=True)
class Session:
    """Before anything else, when the defaults are not right."""

    root: str = ""
    """What file names and the ``project`` of Tap's ``BeginTest`` are relative to; empty: where the runner starts."""
    apps: list[str] = dataclasses.field(default_factory=list)
    """The apps whose screens the project keeps by its own settings."""


@dataclass(frozen=True)
class Test:
    id: str
    name: str = ""
    file: str = ""
    line: int = 0
    group: str = ""
    uses_device: bool = False


@dataclass(frozen=True)
class CollectError:
    """A file whose tests cannot be listed."""

    file: str
    text: str


@dataclass(frozen=True)
class Listed:
    """Every test has been told: without it a list that broke off would pass for a short one."""


@dataclass(frozen=True)
class Start:
    id: str


@dataclass(frozen=True)
class Failure:
    """Why a test fails, before its finish. Any number; the first gives the place."""

    id: str
    message: str = ""
    text: str = ""
    file: str = ""
    line: int = 0


@dataclass(frozen=True)
class Finish:
    id: str
    outcome: str
    message: str = ""
    """Why it was skipped, or why it failed when no ``Failure`` said it."""
    duration_ms: int = 0
    """How long it took, when the time between the events does not tell."""

    def __post_init__(self) -> None:
        if self.outcome not in OUTCOMES:
            raise BadEvent(f"outcome is {self.outcome!r}, not one of {', '.join(OUTCOMES)}")


Event = Session | Test | CollectError | Listed | Start | Failure | Finish
OUTCOMES = ("passed", "failed", "skipped")
KINDS: dict[str, type] = {
    "session": Session, "test": Test, "collect_error": CollectError, "listed": Listed,
    "start": Start, "failure": Failure, "finish": Finish,
}
_MAX_INT = 2**31 - 1
_TYPES = {"str": str, "int": int, "bool": bool, "list[str]": list}


def read(line: str) -> Event:
    try:
        fields = json.loads(line)
    except ValueError:
        fields = None
    if not isinstance(fields, dict):
        raise BadEvent(f"not a JSON object: {_short(line)}")
    kind = fields.pop("type", None)
    if not isinstance(kind, str) or kind not in KINDS:
        raise BadEvent(f"type is {kind!r}, not one of {', '.join(KINDS)}: {_short(line)}")
    known = {each.name: each for each in dataclasses.fields(KINDS[kind])}
    for name, value in fields.items():
        if name not in known:
            raise BadEvent(f"{kind!r} has no field {name!r}: {_short(line)}")
        wanted = _TYPES[str(known[name].type)]
        # Not isinstance: to Python, true is a number too.
        if type(value) is not wanted or (wanted is list and not all(isinstance(each, str) for each in value)):
            raise BadEvent(f"{name!r} is not {known[name].type}: {_short(line)}")
        if wanted is int and not 0 <= value <= _MAX_INT:
            raise BadEvent(f"{name!r} is out of range: {_short(line)}")
        # Half a surrogate pair is valid JSON, but no text that can be sent on.
        fields[name] = _text(value) if wanted is str else [_text(each) for each in value] if wanted is list else value
    missing = [
        name for name, each in known.items()
        if name not in fields and each.default is dataclasses.MISSING and each.default_factory is dataclasses.MISSING
    ]
    if missing or fields.get("id") == "":
        raise BadEvent(f"{kind!r} needs {' and '.join(missing or ['id'])}: {_short(line)}")
    if "\0" in fields.get("id", ""):  # it could not be given to the command
        raise BadEvent(f"'id' has a NUL character: {_short(line)}")
    return KINDS[kind](**fields)


def _text(value: str) -> str:
    return value.encode("utf-8", "replace").decode("utf-8")


def _short(line: str) -> str:
    return line if len(line) <= 200 else line[:200] + "…"
