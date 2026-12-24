"""Evidence: the screen as it was when a step failed, or around every input.

The server reads the structured screen and a picture right after a command fails, before anything
else can run on the device. The failure carries the evidence's id; reading it is a separate call,
so a failure nobody looks into costs no download::

    try:
        pay.tap()
    except tap_e2e.CommandError as error:
        evidence = device.evidence(error)
        evidence.save_to("artifacts")

With ``EvidencePolicy(before_input=True)`` the server also keeps the screen every input was made on
in its history: ``client.history.read`` returns them as entries (``HistoryEntry.evidence``), linked
to their calls.

Text named as sensitive, and password fields, are masked in the structured screen. **Pictures are
not redacted.**
"""
# pyright: reportAttributeAccessIssue=false
from __future__ import annotations

import builtins
import contextlib
import contextvars
import enum
import json
import os
import pathlib
from collections.abc import Iterable, Iterator
from dataclasses import dataclass

from google.protobuf import json_format

from . import _gen as pb
from . import _proto
from .errors import CommandError, TapError, WaitTimeoutError
from .models import Artifact, Bounds, EvidencePolicy, ImageFormat, ScreenNode, Screenshot, Toast

GET_TIMEOUT = 20.0
"""Longer than any capture can still be running for."""
CAPTURE_TIMEOUT = 5.0


_POLICY: contextvars.ContextVar[EvidencePolicy | None] = contextvars.ContextVar("tap_evidence_policy", default=None)


@contextlib.contextmanager
def evidence_policy(
    *,
    on_failure: bool | None = None,
    image: bool | None = None,
    before_input: bool | None = None,
    after_input: bool | None = None,
    after_wait: bool | None = None,
    settle: float | None = None,
    packages: Iterable[str] | None = None,
    history_image: bool | None = None,
) -> Iterator[None]:
    """Overrides the devices' ``EvidencePolicy`` for the commands sent inside the block, on this
    thread (or task). For a loop that expects failures::

        with tap_e2e.evidence_policy(on_failure=False):
            while not try_tap(button): ...

    With ``before_input`` a block keeps the screens its own inputs were made on; the screen its last
    input led to is there only when a later input of the same policy, or ``after_input``, reads it.
    To record a whole stretch use ``Device.set_evidence_policy``.

    A block inside a block overrides only the fields it names."""
    chosen = EvidencePolicy(on_failure, image, before_input, after_input, after_wait, settle, _packages(packages), history_image)
    token = _POLICY.set(chosen._over(_POLICY.get()))
    try:
        yield
    finally:
        _POLICY.reset(token)


def _packages(packages: Iterable[str] | None) -> tuple[str, ...] | None:
    return packages if packages is None or isinstance(packages, str) else tuple(packages)  # type: ignore[return-value]


def _policy_for_command() -> pb.EvidencePolicy | None:
    policy = _POLICY.get()
    return None if policy is None else _proto.evidence_policy_message(policy)


def _wanted(attached: EvidencePolicy | None) -> EvidencePolicy:
    """The policy in force for a failure the client itself detects."""
    return (_POLICY.get() or EvidencePolicy())._over(attached)


class EvidenceMoment(str, enum.Enum):
    """When evidence was captured."""

    AFTER_FAILURE = "after_failure"
    ON_REQUEST = "on_request"
    BEFORE_INPUT = "before_input"
    """Just before an input was sent (``EvidencePolicy.before_input``)."""
    AFTER_INPUT = "after_input"
    """Right after an input succeeded (``EvidencePolicy.after_input``)."""
    AFTER_WAIT = "after_wait"
    """Right after a wait succeeded (``EvidencePolicy.after_wait``)."""
    CLOSING = "closing"
    """When ``before_input`` was switched off or the device was detached: the screen the last
    input led to."""
    UNKNOWN = "unknown"


class EvidenceStatus(str, enum.Enum):
    """Whether a part of the evidence is there."""

    CAPTURED = "captured"
    OFF = "off"
    """Not asked for."""
    MISSING = "missing"
    """Asked for and missing: ``EvidencePart.reason`` says why."""


class EvidenceMissingReason(str, enum.Enum):
    """Why a part of the evidence is missing."""

    SECURE_WINDOW = "secure_window"
    """A window on screen forbids capture (``FLAG_SECURE``); no picture, never a black one."""
    TIMED_OUT = "timed_out"
    DRIVER_BUSY = "driver_busy"
    DRIVER_LOST = "driver_lost"
    DETACHED = "detached"
    CAPTURE_FAILED = "capture_failed"
    TOO_LARGE = "too_large"
    UNSUPPORTED = "unsupported"
    OTHER_APP = "other_app"
    """The active window belonged to an app outside ``EvidencePolicy.packages``."""
    STORAGE_LIMIT = "storage_limit"
    """The server's history was at its hard storage limit."""
    EXPIRED = "expired"
    """It was kept, and retention has removed it since."""
    UNKNOWN = "unknown"


@dataclass(frozen=True)
class EvidencePart:
    """The structured screen or the picture: whether it was read, and when."""

    status: EvidenceStatus
    reason: EvidenceMissingReason | None
    detail: str
    captured_monotonic_ns: int | None
    """On the server's monotonic clock, the one of ``CommandEvidence`` and of recordings."""
    captured_at: float | None
    """Unix seconds."""
    after_command_ms: int | None
    """How long after the command ended it was read, measured on the device. None without a
    command."""


@dataclass(frozen=True)
class EvidenceScreen:
    """The structured screen of a ``ScreenEvidence``. Its nodes have no ``ref``: refs belong to
    ``Device.screen_snapshot()``. A node has no ``selector`` when masking changed it."""

    nodes: tuple[ScreenNode, ...]
    rotation: int
    display_width: int
    display_height: int
    density_dpi: int
    font_scale: float = 0.0
    """The device's font scale, dark mode and locales; an app may override them for itself."""
    night_mode: bool = False
    locales: str = ""
    """BCP 47 tags, comma separated."""
    toasts: tuple[Toast, ...] = ()
    """The toasts shown since the previous evidence, oldest first, at most 10; with
    ``EvidencePolicy.before_input`` since the screen before the previous input. One may be gone from
    the screen and the picture by now."""


@dataclass(frozen=True)
class AppVersion:
    """The installed version of an app: ``versionName`` and ``versionCode`` of its manifest."""

    name: str
    code: int


@dataclass(frozen=True)
class InputTarget:
    """What an input aimed at, in pixels of the default display, as the command found it."""

    bounds: tuple[Bounds, ...]
    """The visible bounds of the matched element; of the first matches when it was ambiguous."""
    touch: tuple[int, int] | None
    """Where the finger went down; None when no touch was sent."""


class EvidenceInfo:
    """What a capture is about and whether its parts were read, without the parts themselves:
    a ``HistoryEntry.evidence``. ``TapClient.evidence(info)`` reads them."""

    def __init__(self, data: pb.ScreenEvidence):
        self.evidence_id: str = data.evidence_id
        self.serial: str = data.serial
        self.attached_device_id: str = data.attached_device_id
        self.generation: int = data.session_generation
        self.request_id: int | None = data.request_id if data.HasField("request_id") else None
        """The command, as ``CommandEvidence.request_id`` names it; None for a capture on request,
        a wait the server ran itself and a command the driver never received."""
        self.step: str | None = data.step if data.HasField("step") else None
        """The ``step()`` the command ran in."""
        self.moment: EvidenceMoment = _proto._named(
            EvidenceMoment, pb.EvidenceMoment, data.moment, "EVIDENCE_MOMENT_", EvidenceMoment.UNKNOWN
        )
        self.clock_id: str = data.clock_id
        self.commands_between: int = data.commands_between
        """Commands other callers ran between the command and the capture. Not 0: the screen may
        no longer be the one the command left."""
        self.screen_part: EvidencePart = _part(data.screen)
        self.image_part: EvidencePart = _part(data.image)
        self.call_seq: int | None = data.call_seq if data.HasField("call_seq") else None
        """In history: the call it belongs to, ``LoggedEvent.seq`` of the same connection. None for
        ``CLOSING``."""
        self.target: InputTarget | None = None
        """In history: what the call aimed at. None for keys and other input without an element."""
        if data.HasField("target"):
            target = data.target
            self.target = InputTarget(
                tuple(Bounds(b.left, b.top, b.right, b.bottom) for b in target.bounds),
                (target.touch_x, target.touch_y) if target.HasField("touch_x") else None,
            )
        self.image_sha256: str | None = data.image_sha256 or None
        """The picture's SHA-256 in hex: equal means the same picture. Kept after the picture itself
        expired."""
        self.package_name: str | None = data.package_name or None
        """The app the active window belonged to; None when the structured screen was not read."""
        self.settled: bool | None = data.settled if data.HasField("settled") else None
        """With ``EvidencePolicy.settle``: whether the screen's events paused before the read."""
        self.app_version: AppVersion | None = None
        """In history: the installed version of ``package_name`` at the time. None when it is not
        known."""
        if data.HasField("app_version"):
            self.app_version = AppVersion(data.app_version.name, data.app_version.code)
        self._info = json_format.MessageToDict(data, preserving_proto_field_name=True)

    def to_dict(self) -> dict:
        """``tap.v1.ScreenEvidence`` in proto3 JSON."""
        return self._info

    def __repr__(self) -> str:
        def state(part: EvidencePart) -> str:
            return part.status.value if part.reason is None else f"{part.status.value} ({part.reason.value})"

        return (f"{type(self).__name__}({self.evidence_id} {self.moment.value} on {self.serial}: "
            f"screen {state(self.screen_part)}, image {state(self.image_part)})")


class ScreenEvidence(EvidenceInfo, Artifact):
    """The screen captured around one command (``Device.evidence``, ``TapClient.evidence``).

    A part that could not be read is None, and ``screen_part`` / ``image_part`` say why. As an
    ``Artifact`` its ``bytes`` are the ``tap.v1.GetEvidenceResponse`` in proto3 JSON without the
    picture, which is ``image``."""

    media_type = "application/json"
    extension = "json"

    def __init__(self, response: pb.GetEvidenceResponse):
        data = response.evidence
        super().__init__(data)
        self.screen: EvidenceScreen | None = None
        if response.HasField("screen"):
            screen = response.screen
            self.screen = EvidenceScreen(
                tuple(map(_proto.screen_node, screen.nodes)), screen.rotation,
                screen.display_width, screen.display_height, screen.density_dpi,
                screen.font_scale, screen.night_mode, screen.locales,
                tuple(_proto.toast(shown.toast) for shown in screen.toasts),
            )
        self.image: Screenshot | None = (
            Screenshot(response.jpeg, ImageFormat.JPEG, data.image_width, data.image_height) if response.jpeg else None
        )
        """The picture, a JPEG at most 1280 pixels on its long edge, 640 around an input. Not
        redacted."""
        document = pb.GetEvidenceResponse(evidence=data)
        if response.HasField("screen"):
            document.screen.CopyFrom(response.screen)
        self._json = json_format.MessageToDict(document, preserving_proto_field_name=True)

    def to_dict(self) -> dict:
        """The evidence without its picture, as ``tap.v1.GetEvidenceResponse`` in proto3 JSON."""
        return self._json

    @property
    def bytes(self) -> builtins.bytes:
        return json.dumps(self._json, ensure_ascii=False, indent=2).encode()

    def save_to(self, directory: str | os.PathLike[str], prefix: str | None = None) -> list[pathlib.Path]:
        """Writes ``<prefix>.evidence.json`` and, when there is a picture,
        ``<prefix>.evidence.jpg`` (``prefix`` defaults to the serial) and returns the paths."""
        stem = pathlib.Path(directory) / (self.serial if prefix is None else prefix)
        parts: list[Artifact] = [self] if self.image is None else [self, self.image]
        return [part.save(f"{stem}.evidence.{part.extension}") for part in parts]


def _part(part: pb.EvidencePart) -> EvidencePart:
    status = _proto._named(EvidenceStatus, pb.EvidenceStatus, part.status, "EVIDENCE_STATUS_", EvidenceStatus.MISSING)
    captured = status is EvidenceStatus.CAPTURED
    return EvidencePart(
        status,
        _proto._named(
            EvidenceMissingReason, pb.EvidenceMissingReason, part.reason, "EVIDENCE_MISSING_REASON_", EvidenceMissingReason.UNKNOWN
        ) if status is EvidenceStatus.MISSING else None,
        part.detail,
        part.captured_monotonic_ns if captured else None,
        part.captured_at_epoch_ms / 1000 if captured else None,
        part.after_command_ms if part.HasField("after_command_ms") else None,
    )


def evidence_id_of(source: str | EvidenceInfo | BaseException) -> str:
    """The evidence id of an error (or of the error that caused it) or of a history entry's
    evidence, or ``source`` itself when it is an id. Raises ``TapError`` when the error has none,
    saying why."""
    if isinstance(source, str):
        return source
    if isinstance(source, EvidenceInfo):
        return source.evidence_id
    missing: str | None = None
    for error in _chain(source):
        if isinstance(error, (CommandError, WaitTimeoutError)):
            if error.evidence_id is not None:
                return error.evidence_id
            missing = missing or getattr(error, "evidence_missing", None)
    raise TapError(f"{type(source).__name__} has no evidence: " + (missing or "none was captured for it"))


def _chain(error: BaseException | None) -> Iterator[BaseException]:
    seen: set[int] = set()
    while error is not None and id(error) not in seen:
        seen.add(id(error))
        yield error
        error = error.__cause__ or (None if error.__suppress_context__ else error.__context__)
