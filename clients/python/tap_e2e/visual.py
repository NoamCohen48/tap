"""Caller-owned capture of visual evidence from Tap commands."""
from __future__ import annotations

from collections.abc import Callable, Iterator
from contextlib import contextmanager
from contextvars import ContextVar
from dataclasses import dataclass
from itertools import count
from threading import Lock

from . import _gen as pb
from ._proto import command_evidence, describe_node, describe_selector, error_code
from .models import Bounds, CommandEvidence, ErrorCode

_OPERATIONS = frozenset(("tap", "wait_visible", "wait_state", "wait_gone"))


@dataclass(frozen=True)
class VisualFrame:
    """Original driver JPEG and its geometry in unscaled default-display pixels."""

    jpeg: bytes
    screen_width: int
    screen_height: int
    targets: tuple[Bounds, ...]
    touch: tuple[int, int] | None


@dataclass(frozen=True)
class VisualStep:
    """One command reply. A reply can carry a command error, a frame, or both."""

    index: int
    serial: str
    generation: int
    operation: str
    description: str
    duration_ms: int
    request_id: int
    started_monotonic_ns: int
    finished_monotonic_ns: int
    error: ErrorCode | None
    error_detail: str | None
    match_count: int | None
    observed_text: str | None
    frame: VisualFrame | None
    evidence: CommandEvidence | None = None


@dataclass(frozen=True)
class _VisualCapture:
    reserve: Callable[[], int | None]
    record: Callable[[VisualStep], None]


_active_capture: ContextVar[_VisualCapture | None] = ContextVar("tap_visual_capture", default=None)


@contextmanager
def capture_visual_checkpoints(on_checkpoint: Callable[[VisualStep], None]) -> Iterator[None]:
    """Deliver tap and element-wait replies to a caller-owned sink in the current context.

    The SDK writes no files and retains no frames. Callbacks run inline after each RPC
    that returned a command result, including command errors, and their exceptions
    propagate after the command has run. A nested scope supplies the sink for its
    own commands. Use a fast sink or enqueue work to keep file I/O off the command path.

    Indices start at one per scope. For threads, propagate the context explicitly with
    contextvars.copy_context() and make the sink safe for concurrent calls.
    """
    sequence = count(1)
    lock = Lock()

    def reserve() -> int:
        with lock:
            return next(sequence)

    token = _active_capture.set(_VisualCapture(reserve, on_checkpoint))
    try:
        yield
    finally:
        _active_capture.reset(token)


def _description(command: pb.Command, operation: str) -> str:
    if operation == "tap":
        return f"Tap {describe_selector(command.tap.selector)}"
    if operation == "wait_gone":
        return f"{describe_selector(command.wait_gone.selector)} is gone"
    if operation == "wait_state":
        wait = command.wait_state
        return f"{describe_selector(wait.selector)} satisfies {describe_node(wait.condition)}"
    wait = command.wait_visible
    selector = describe_selector(wait.selector)
    return f"Exactly one match for {selector}" if wait.exactly_one else f"{selector} is visible"


def _step(
    index: int, serial: str, generation: int, operation: str, command: pb.Command,
    result: pb.CommandResult, started_ns: int, finished_ns: int,
) -> VisualStep:
    visual = result.visual_checkpoint
    frame = None
    if (jpeg := visual.jpeg) and visual.screen_width > 0 and visual.screen_height > 0:
        frame = VisualFrame(
            jpeg, visual.screen_width, visual.screen_height,
            tuple(Bounds(b.left, b.top, b.right, b.bottom) for b in visual.targets),
            (visual.touch_x, visual.touch_y)
            if visual.HasField("touch_x") and visual.HasField("touch_y") else None,
        )
    error = result.error
    return VisualStep(
        index, serial, generation, operation, _description(command, operation), result.duration_ms,
        result.request_id, started_ns, finished_ns,
        error_code(error.code) if result.HasField("error") else None,
        error.detail if error.HasField("detail") else None,
        error.match_count if error.HasField("match_count") else None,
        visual.observed_text if visual.HasField("observed_text") else None,
        frame,
        command_evidence(result),
    )
