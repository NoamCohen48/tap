"""One run of one test: its calls, and which kept screen belongs before and after each."""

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
NOT_KEPT = "No longer kept"
_MISSING = {
    evidence.EVIDENCE_MISSING_REASON_SECURE_WINDOW: "The app forbids pictures of this screen",
    evidence.EVIDENCE_MISSING_REASON_TIMED_OUT: "The app did not answer in time",
    evidence.EVIDENCE_MISSING_REASON_DRIVER_BUSY: "The driver was busy",
    evidence.EVIDENCE_MISSING_REASON_DRIVER_LOST: "The connection to the device was lost",
    evidence.EVIDENCE_MISSING_REASON_DETACHED: "The device was given back first",
    evidence.EVIDENCE_MISSING_REASON_CAPTURE_FAILED: "Android refused the picture",
    evidence.EVIDENCE_MISSING_REASON_TOO_LARGE: "The picture was too large",
    evidence.EVIDENCE_MISSING_REASON_UNSUPPORTED: "The driver cannot take pictures",
    evidence.EVIDENCE_MISSING_REASON_OTHER_APP: "Another app was on the screen",
    evidence.EVIDENCE_MISSING_REASON_STORAGE_LIMIT: "The daemon's storage was full",
    evidence.EVIDENCE_MISSING_REASON_EXPIRED: NOT_KEPT,
}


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

    @property
    def at_ns(self) -> int:
        return self.info.image.captured_monotonic_ns or self.info.screen.captured_monotonic_ns

    def screen(self, borrowed: bool, kept: bool) -> pb.Screen:
        info = self.info
        pictured = info.image.status == evidence.EVIDENCE_STATUS_CAPTURED
        missing = ""
        if self.gone or not kept:
            missing = NOT_KEPT
        elif not pictured:
            missing = _MISSING.get(info.image.reason, "") or info.image.detail or "No picture was taken"
        return pb.Screen(
            evidence_id=info.evidence_id, serial=info.serial,
            at_epoch_ms=info.image.captured_at_epoch_ms or info.screen.captured_at_epoch_ms,
            width=info.image_width if pictured else 0, height=info.image_height if pictured else 0,
            display_width=self.display_width, display_height=self.display_height, missing=missing, borrowed=borrowed,
        )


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
    _open: dict[tuple[str, int], int] = field(default_factory=dict)

    @property
    def duration_ms(self) -> int:
        if not self.finished_ms:
            return 0
        return max(0, self.finished_ms - self.started_ms) if self.told_ms is None else self.told_ms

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

    def steps(self, store: ScreenStore) -> list[pb.Step]:
        """The calls in order, each with the screen around it: the one read for it, else the
        nearest one read on that device before it began or after it ended."""
        by_device: dict[str, list[Capture]] = {}
        own: dict[tuple[int, bool], Capture] = {}
        for capture in sorted(self.captures.values(), key=lambda c: c.at_ns):
            info = capture.info
            if capture.at_ns:
                by_device.setdefault(info.serial, []).append(capture)
            if info.HasField("call_seq"):
                own[info.call_seq, info.moment == evidence.EVIDENCE_MOMENT_BEFORE_INPUT] = capture
        running = set(self._open.values())
        steps = []
        for index, call in enumerate(self.calls):
            step = pb.Step(event=call, running=index in running)
            captures = by_device.get(call.serial, [])
            before = self.captures.get(call.evidence.before_evidence_id) or own.get((call.seq, True))
            mine = before is not None
            if before is None and call.started_monotonic_ns:
                before = next((c for c in reversed(captures) if c.at_ns <= call.started_monotonic_ns), None)
            if before is not None:
                step.before.CopyFrom(before.screen(not mine, before.info.evidence_id in store))
            if not step.running:
                after = self.captures.get(call.evidence.after_evidence_id) or own.get((call.seq, False))
                mine = after is not None
                if after is None and call.finished_monotonic_ns:
                    after = next((c for c in captures if c.at_ns >= call.finished_monotonic_ns), None)
                if after is not None:
                    step.after.CopyFrom(after.screen(not mine, after.info.evidence_id in store))
            steps.append(step)
        return steps

    def latest(self, store: ScreenStore) -> list[pb.Screen]:
        newest: dict[str, Capture] = {}
        for capture in self.captures.values():
            held = newest.get(capture.info.serial)
            if held is None or capture.at_ns > held.at_ns:
                newest[capture.info.serial] = capture
        return [c.screen(False, c.info.evidence_id in store) for _, c in sorted(newest.items())]

    def message(self, store: ScreenStore) -> pb.Attempt:
        return pb.Attempt(
            id=self.id, test_id=self.test_id, running=self.running, outcome=self.outcome,
            started_at_epoch_ms=self.started_ms, duration_ms=self.duration_ms,
            external=self.external, serials=self.serials, steps=self.steps(store), failure=self.failure,
            failure_text=self.failure_text, latest=self.latest(store),
        )


def _key(call: event_log.LoggedEvent) -> tuple[str, int]:
    return call.serial, call.started_monotonic_ns
