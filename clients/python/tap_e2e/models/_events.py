"""The server's event log and the app deaths in it."""

from __future__ import annotations

import datetime
import enum
from dataclasses import dataclass


class AppDeathKind(enum.Enum):
    """How an app died (``AppDeath.kind``)."""

    CRASH = "crash"
    """A Java exception or a native crash ended the process."""
    ANR = "anr"
    """The app stopped answering input, or a broadcast or service, in time."""


@dataclass(frozen=True)
class AppDeath:
    """A crash or ANR of an app on the device, as Android logged it and the server recorded it
    (``Device.app_deaths()``, ``CommandError.app_death``, ``AppDiedError``).

    Only *watched* deaths (``watched``) explain command failures, end waits and fail tests: those
    of an app started through this attachment (``launch``, ``cold_launch``, ``foreground``,
    ``open_link``) or named by a command's selector (anything inside ``device.app(pkg)``), from
    then on.

    Attributes:
        sequence: Per attachment, from 1, in the order Android logged the deaths.
        kind: Crash or ANR.
        package_name: The app.
        process_name: ``package_name`` or ``package_name:suffix``.
        pid: The process id.
        at: The device clock when Android logged it, in Unix seconds.
        exception_class: A crash's exception class (``java.lang.IllegalStateException``, or
            ``Native crash``); empty for an ANR.
        message: A crash's exception message, or an ANR's reason.
        stack_trace: A crash's stack trace from the crash buffer (at most 32 KiB); empty when it
            scrolled out, and for an ANR.
        watched: Whether the app was watched when it died.
        handled: Whether a client already has it: a command's error carried it, or a ``guard()``,
            ``allow_deaths()`` or ``expect_death()`` block or an end-of-test check took it. A
            handled death explains no later failure, ends no wait and fails no test.
        serial: The serial of the device it died on.
    """

    sequence: int
    kind: AppDeathKind
    package_name: str
    process_name: str
    pid: int
    at: float
    exception_class: str
    message: str
    stack_trace: str
    watched: bool
    handled: bool
    serial: str

    @property
    def summary(self) -> str:
        """``com.shop crashed (pid 23554): java.lang.IllegalStateException: Out of stock``."""
        if self.kind is AppDeathKind.ANR:
            return f"{self.package_name} stopped responding (pid {self.pid}): {self.message}"
        what = ": ".join(part for part in (self.exception_class, self.message) if part)
        return f"{self.package_name} crashed (pid {self.pid}): {what}"


class CallOutcome(str, enum.Enum):
    """What a failed call did to the device (``TapError.outcome``)."""

    NOT_STARTED = "not_started"
    """Nothing that could change the device was sent: the call can be repeated."""
    FAILED_AFTER_START = "failed_after_start"
    """The device was changed, or answered a request to change it, and the call failed after that."""
    UNKNOWN = "unknown"
    """A change may have been sent and nothing says what became of it. Also what an error has when
    the server never answered."""


class InputOutcome(str, enum.Enum):
    """What Tap knows about input dispatch."""

    NOT_SENT = "not_sent"
    COMPLETED = "completed"
    UNKNOWN = "unknown"
    NOT_APPLICABLE = "not_applicable"


@dataclass(frozen=True)
class CommandEvidence:
    """A daemon-clock interval and request identity shared with the command event and logs."""

    clock_id: str
    attached_device_id: str
    generation: int
    request_id: int | None
    started_monotonic_ns: int
    finished_monotonic_ns: int
    input_outcome: InputOutcome
    after_evidence_id: str | None = None
    """The screen after the command ended (``Device.evidence``); None when none was asked for."""
    before_evidence_id: str | None = None
    """The screen the input was made on; None unless ``EvidencePolicy.before_input`` asked."""

    def to_dict(self) -> dict:
        """JSON-ready metadata with lossless 64-bit request IDs and times."""
        return {
            "clock_id": self.clock_id,
            "attached_device_id": self.attached_device_id,
            "session_generation": str(self.generation),
            "request_id": str(self.request_id) if self.request_id is not None else None,
            "started_monotonic_ns": str(self.started_monotonic_ns),
            "finished_monotonic_ns": str(self.finished_monotonic_ns),
            "input_outcome": self.input_outcome.value,
            "after_evidence_id": self.after_evidence_id,
            "before_evidence_id": self.before_evidence_id,
        }


@dataclass(frozen=True)
class LoggedEvent:
    """One device call from a connection's event log (``TapConnection.event_log()``).

    The call and its outcome are the server API's own messages in proto3 JSON form with the
    ``.proto`` field names, so any language's protobuf library can parse them: ``command`` is a
    ``tap.v1.Command`` (for Execute) and ``app`` a ``tap.v1.AppCall`` (for an app lifecycle call);
    exactly one is set. ``error`` is the ``tap.v1.Error`` the driver returned and ``failure`` the
    ``tap.v1.Failure`` of a call that failed as an RPC; both are None when the call succeeded.
    ``at`` is when the call started (Unix seconds); ``duration`` is in seconds."""

    seq: int
    at: float
    duration: float
    serial: str
    command: dict | None
    app: dict | None
    error: dict | None
    failure: dict | None
    step: str | None = None
    """The step the call was made in (``tap_e2e.step``), or None."""
    device: dict | None = None
    """Device-condition/file call, as a ``tap.v1.DeviceCall`` JSON object."""
    indeterminate: bool = False
    """Cancellation or loss of a terminal result leaves the effect unknown. Never replay it."""
    clock_id: str = ""
    started_monotonic_ns: int | None = None
    finished_monotonic_ns: int | None = None
    attached_device_id: str = ""
    """The original attachment identity, not a later attachment of the same serial."""
    evidence: dict | None = None

    @property
    def ok(self) -> bool:
        return not self.indeterminate and self.error is None and self.failure is None

    def to_dict(self) -> dict:
        """A JSON-ready dict: the fields above with ``at`` as an ISO 8601 UTC timestamp and
        ``duration_ms``; None fields are left out."""
        import datetime

        at = datetime.datetime.fromtimestamp(self.at, datetime.timezone.utc)
        out: dict = {
            "seq": self.seq,
            "at": at.isoformat(timespec="milliseconds").replace("+00:00", "Z"),
            "duration_ms": round(self.duration * 1000),
            "serial": self.serial,
            "ok": self.ok,
        }
        if self.indeterminate:
            out["indeterminate"] = True
        if self.clock_id:
            out["clock_id"] = self.clock_id
        if self.attached_device_id:
            out["attached_device_id"] = self.attached_device_id
        for key in ("started_monotonic_ns", "finished_monotonic_ns"):
            value = getattr(self, key)
            if value is not None:
                out[key] = str(value)
        for key in ("command", "app", "device", "error", "failure", "step", "evidence"):
            value = getattr(self, key)
            if value is not None:
                out[key] = value
        return out


@dataclass(frozen=True)
class EventLog:
    """``TapConnection.event_log()``: the kept events, oldest first, and how many older ones the
    server evicted (it keeps each connection's last 2000)."""

    events: tuple[LoggedEvent, ...]
    dropped: int
