"""Evidence: the screen as it was when a step failed.

The server reads the structured screen and a picture right after a command fails, before anything
else can run on the device. The failure carries the evidence's id; reading it is a separate call,
so a failure nobody looks into costs no download::

    try:
        pay.tap()
    except tap_e2e.CommandError as error:
        evidence = device.evidence(error)
        evidence.save_to("artifacts")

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
from collections.abc import Iterator
from dataclasses import dataclass

from google.protobuf import json_format

from . import _gen as pb
from . import _proto
from .errors import CommandError, TapError, WaitTimeoutError
from .models import Artifact, EvidencePolicy, ImageFormat, ScreenNode, Screenshot

GET_TIMEOUT = 20.0
"""Longer than any capture can still be running for."""
CAPTURE_TIMEOUT = 5.0


_POLICY: contextvars.ContextVar[EvidencePolicy | None] = contextvars.ContextVar("tap_evidence_policy", default=None)


@contextlib.contextmanager
def evidence_policy(*, on_failure: bool | None = None, image: bool | None = None) -> Iterator[None]:
    """Overrides the devices' ``EvidencePolicy`` for the commands sent inside the block, on this
    thread (or task). For a loop that expects failures::

        with tap_e2e.evidence_policy(on_failure=False):
            while not try_tap(button): ...

    A block inside a block overrides only the fields it names."""
    token = _POLICY.set(EvidencePolicy(on_failure, image)._over(_POLICY.get()))
    try:
        yield
    finally:
        _POLICY.reset(token)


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


class ScreenEvidence(Artifact):
    """The screen captured around one command (``Device.evidence``, ``TapClient.evidence``).

    A part that could not be read is None, and ``screen_part`` / ``image_part`` say why. As an
    ``Artifact`` its ``bytes`` are the ``tap.v1.GetEvidenceResponse`` in proto3 JSON without the
    picture, which is ``image``."""

    media_type = "application/json"
    extension = "json"

    def __init__(self, response: pb.GetEvidenceResponse):
        data = response.evidence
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
        self.screen: EvidenceScreen | None = None
        if response.HasField("screen"):
            screen = response.screen
            self.screen = EvidenceScreen(
                tuple(map(_proto.screen_node, screen.nodes)), screen.rotation,
                screen.display_width, screen.display_height, screen.density_dpi,
            )
        self.image: Screenshot | None = (
            Screenshot(response.jpeg, ImageFormat.JPEG, data.image_width, data.image_height) if response.jpeg else None
        )
        """The picture, a JPEG at most 1280 pixels on its long edge. Not redacted."""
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

    def __repr__(self) -> str:
        def state(part: EvidencePart) -> str:
            return part.status.value if part.reason is None else f"{part.status.value} ({part.reason.value})"

        return f"ScreenEvidence({self.evidence_id} on {self.serial}: screen {state(self.screen_part)}, image {state(self.image_part)})"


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


def evidence_id_of(source: str | BaseException) -> str:
    """The evidence id of an error (or of the error that caused it), or ``source`` itself when it
    is an id. Raises ``TapError`` when the error has none, saying why."""
    if isinstance(source, str):
        return source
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
