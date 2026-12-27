"""One read of the history over all its pages: which of the agent's steps, markers and captures each shows.

The server pages its own entries. The agent's steps are its own, so every page owns the time from where
the page before it ended, and a step belongs to one page: the first read one with a call of it, or, when it made
none, the one whose time it ended in. What the next page has to know for that travels in its position."""
from __future__ import annotations

import base64
import dataclasses
import datetime
import json
from dataclasses import dataclass
from typing import TYPE_CHECKING, Any

from tap_e2e import HistoryEntry, HistoryPage, HistoryRecording

from .records import RecordError
from .targets import UsageError

if TYPE_CHECKING:
    from .core import Agent

_VERSION = 3
_SLACK = 1.0
"""Seconds two clocks may be apart: the server's, which times its entries, and the agent's, which times its steps."""


@dataclass(frozen=True)
class Reading:
    """What a read asked for, and what its pages so far have shown."""

    backward: bool
    logs: bool
    devices: tuple[str, ...] = ()
    low: float | None = None
    """The read's start, None for the oldest."""
    high: float | None = None
    """Its end where the server does not know it: a kept range the agent's steps have to be in."""
    step: str | None = None
    """The one step it is about."""
    edge: float | None = None
    """Where the last page ended, None before the first."""
    seen: tuple[str, ...] = ()
    """Steps already shown whose calls can go on."""
    later: tuple[str, ...] = ()
    """Steps not shown yet that began on an earlier page."""

    def within(self, recording: HistoryRecording | None) -> Reading:
        if recording is None:
            return self
        low = recording.started_at if self.low is None else max(self.low, recording.started_at)
        return dataclasses.replace(self, low=low, high=recording.stopped_at)

    def position(self, cursor: str) -> str:
        """What ``--after`` takes. Opaque, as a shell argument without quotes."""
        fields = {name: value for name, value in dataclasses.asdict(self).items() if value not in (None, (), False)}
        data = json.dumps({"v": _VERSION, "cursor": cursor, **fields}, separators=(",", ":"))
        return base64.urlsafe_b64encode(data.encode()).decode().rstrip("=")

    @classmethod
    def resumed(cls, position: str) -> tuple[Reading, str]:
        """The read a position goes on with, and the server's cursor."""
        try:
            fields = json.loads(base64.urlsafe_b64decode(position + "=" * (-len(position) % 4)))
            if not isinstance(fields, dict) or fields.pop("v") != _VERSION:
                raise ValueError("another version")
            cursor = fields.pop("cursor")
            for name in ("devices", "seen", "later"):
                fields[name] = tuple(fields.get(name, ()))
            return cls(**{"backward": False, "logs": False, **fields}), cursor
        except (ValueError, KeyError, TypeError) as error:
            raise UsageError("--after needs the position a previous history printed after next: or older:; "
                             "one of another version starts again without it") from error

    def span(self, page: HistoryPage) -> tuple[float | None, float]:
        """The time ``page`` owns."""
        times = [entry.at for entry in page.entries]
        more = bool(page.next_cursor and times)
        if self.backward:
            low, high = min(times) if more else self.low, page.through if self.edge is None else self.edge
        else:
            low = self.edge if self.edge is not None else self.low if self.low is not None else min(times, default=None)
            high = max(times) + 0.001 if more else page.through
        if low is not None and self.low is not None:
            low = max(low, self.low)
        return low, high if self.high is None else min(high, self.high)


@dataclass(frozen=True)
class View:
    """One page with the agent's own records merged in."""

    page: HistoryPage
    entries: tuple[HistoryEntry, ...]
    """Oldest first."""
    steps: list[dict[str, Any]]
    markers: list[dict[str, Any]]
    artifacts: list[dict[str, Any]]
    continued: frozenset[str]
    """Steps an earlier page showed, with calls on this one."""
    next: Reading

    @property
    def position(self) -> str | None:
        return self.next.position(self.page.next_cursor) if self.page.next_cursor else None


def view(agent: Agent, page: HistoryPage, reading: Reading) -> View:
    entries = tuple(reversed(page.entries)) if reading.backward else page.entries
    low, high = reading.span(page)
    owners = {source.connection_id for source in page.sources}
    since, until = at(low) if low is not None else None, at(high)
    local = agent.records.timeline(start=since, until=until, limit=5000, devices=reading.devices)
    called = {entry.call.step for entry in entries if entry.call is not None and entry.call.step}
    here = {step["id"]: step for step in local["steps"]}
    for identifier in (*called, *reading.later, *reading.seen):  # steps that began on an earlier page
        if identifier not in here:
            try:
                here[identifier] = agent.records.resolve_step(identifier)
            except RecordError:
                pass  # a call of another client's step, or of one no longer kept

    def shown(step: dict[str, Any]) -> bool:
        if step["id"] in reading.seen or owners and step["connection_id"] not in owners or reading.step not in (None, step["id"]):
            return False
        # Backwards, what ran on into the page before and is not seen has no call there.
        return step["id"] in called or _ended(step, high) or reading.backward and reading.edge is not None

    steps = sorted(filter(shown, here.values()), key=lambda step: step["cursor"])
    markers = [] if reading.logs else [m for m in local["markers"] if not owners or m.get("connection_id") in owners]
    artifacts = [a for a in agent.records.artifact_references(start=since, until=until, devices=reading.devices)
                 if not owners or a["connection_id"] in owners]
    if reading.step is not None:
        wanted = here.get(reading.step)
        markers = [m for m in markers if wanted is not None and _during(m, wanted)]
        artifacts = [a for a in artifacts if wanted is not None and _during(a, wanted)]

    done = {step["id"] for step in steps} | set(reading.seen)
    first, last = (entries[0].at, entries[-1].at) if entries else (high, high)
    goes_on = [identifier for identifier in here if identifier in done and (
        seconds(here[identifier]["started_at"]) <= first + _SLACK if reading.backward else not _ended(here[identifier], last - _SLACK))]
    waits = [] if reading.backward else [identifier for identifier in here if identifier not in done]
    after = dataclasses.replace(reading, edge=(low if reading.backward else high) or page.through, seen=tuple(goes_on), later=tuple(waits))
    return View(page, entries, steps, markers, artifacts, frozenset(called & set(reading.seen)), after)


def at(moment: float | None) -> str:
    if moment is None:
        return "-"
    return datetime.datetime.fromtimestamp(moment, datetime.timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z")  # noqa: UP017 -- Python 3.10


def seconds(value: str) -> float:
    return datetime.datetime.fromisoformat(value.replace("Z", "+00:00")).timestamp()


def _ended(step: dict[str, Any], before: float) -> bool:
    end = step.get("finished_at")
    return end is not None and seconds(end) < before


def _during(thing: dict[str, Any], step: dict[str, Any]) -> bool:
    """It happened while the step ran (a step still running has no end yet)."""
    moment = seconds(thing["at"])
    return seconds(step["started_at"]) <= moment and (not step.get("finished_at") or moment <= seconds(step["finished_at"]))
