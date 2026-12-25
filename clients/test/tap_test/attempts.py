"""One run of one test: its calls and the screens kept for them. The page puts the two together."""

from __future__ import annotations

import uuid
from collections import OrderedDict
from collections.abc import Iterable
from dataclasses import dataclass, field

from tap_e2e.proto import event_log_pb2 as event_log
from tap_e2e.proto import evidence_pb2 as evidence
from tap_e2e.proto import test_pb2 as test

from ._gen import test_ui_pb2 as pb

SCREENS_BYTES = 256 * 1024 * 1024


class ScreenStore:
    """The screens of the runs shown, in memory: the daemon keeps its own only for a while. The
    ones not looked at for the longest leave first."""

    def __init__(self, max_bytes: int = SCREENS_BYTES) -> None:
        self.max_bytes = max_bytes
        self.bytes = 0
        self._kept: OrderedDict[str, tuple[bytes, bytes]] = OrderedDict()

    def put(self, response: evidence.GetEvidenceResponse) -> None:
        identifier = response.evidence.evidence_id
        self.drop([identifier])
        jpeg = response.jpeg
        response.ClearField("jpeg")
        self._kept[identifier] = (response.SerializeToString(), jpeg)
        self.bytes += _size(self._kept[identifier])
        while self.bytes > self.max_bytes and len(self._kept) > 1:
            self.bytes -= _size(self._kept.popitem(last=False)[1])

    def drop(self, identifiers: Iterable[str]) -> None:
        for identifier in identifiers:
            if (kept := self._kept.pop(identifier, None)) is not None:
                self.bytes -= _size(kept)

    def __contains__(self, identifier: str) -> bool:
        return identifier in self._kept

    def jpeg(self, identifier: str) -> bytes | None:
        kept = self._get(identifier)
        return kept[1] or None if kept else None

    def screen(self, identifier: str) -> evidence.GetEvidenceResponse | None:
        kept = self._get(identifier)
        return evidence.GetEvidenceResponse.FromString(kept[0]) if kept else None

    def _get(self, identifier: str) -> tuple[bytes, bytes] | None:
        if identifier in self._kept:
            self._kept.move_to_end(identifier)
        return self._kept.get(identifier)


def _size(kept: tuple[bytes, bytes]) -> int:
    return len(kept[0]) + len(kept[1])


@dataclass
class Capture:
    """A screen's description; its content is in the ``ScreenStore``."""

    info: evidence.ScreenEvidence
    display_width: int = 0
    display_height: int = 0
    gone: bool = False


@dataclass
class Attempt:
    test_id: str
    started_ms: int
    external: bool
    id: str = field(default_factory=lambda: uuid.uuid4().hex)
    tap_id: str = ""
    """The daemon's id of the attempt; empty until the test has a device."""
    connection_id: str = ""
    device_ids: list[str] = field(default_factory=list)
    serials: list[str] = field(default_factory=list)
    running: bool = True
    outcome: test.TestOutcome = test.TEST_OUTCOME_UNSPECIFIED
    finished_ms: int = 0
    told_ms: int | None = None
    """How long it took, when its start and end do not tell; 0 is unknown."""
    released_ms: int = 0
    """When the test gave its devices back."""
    failure: test.TestFailure | None = None
    failure_text: str = ""
    calls: list[event_log.LoggedEvent] = field(default_factory=list)
    captures: dict[str, Capture] = field(default_factory=dict)
    asked: set[str] = field(default_factory=set)
    """Evidence ids that were asked for."""
    sources: dict[str, str] = field(default_factory=dict)
    """The project files its calls came from, as they were then."""
    line: int = 0
    """Where the test begins in its file, as it was then."""
    _open: dict[tuple[str, int], int] = field(default_factory=dict)

    @property
    def duration_ms(self) -> int:
        if not self.finished_ms:
            return 0
        return max(0, self.finished_ms - self.started_ms) if self.told_ms is None else self.told_ms

    @property
    def savable(self) -> bool:
        """The daemon can make a file of it: it saw the test end."""
        return bool(self.tap_id) and bool(self.released_ms) and not self.running

    def started(self, call: event_log.LoggedEvent) -> None:
        self._open[_key(call)] = len(self.calls)
        self.calls.append(call)

    def ended(self, call: event_log.LoggedEvent) -> None:
        at = self._open.pop(_key(call), None)
        if at is None:
            self.calls.append(call)
        else:
            self.calls[at] = call

    def give_up(self) -> None:
        """Nothing it still had running will end."""
        self._open.clear()

    def message(self, store: ScreenStore) -> pb.Attempt:
        return pb.Attempt(
            id=self.id, test_id=self.test_id, running=self.running, outcome=self.outcome,
            started_at_epoch_ms=self.started_ms, duration_ms=self.duration_ms,
            external=self.external, serials=self.serials, calls=self.calls, running_calls=sorted(self._open.values()),
            screens=[
                pb.KeptScreen(
                    info=capture.info, display_width=capture.display_width, display_height=capture.display_height,
                    gone=capture.gone or capture.info.evidence_id not in store,
                )
                for capture in self.captures.values()
            ],
            failure=self.failure, failure_text=self.failure_text, savable=self.savable,
        )


def _key(call: event_log.LoggedEvent) -> tuple[str, int]:
    return call.serial, call.started_monotonic_ns
