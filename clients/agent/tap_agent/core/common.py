"""Exit codes, errors, limits and small checks every part of the agent uses."""

from __future__ import annotations

import datetime
import math
import os
from typing import TYPE_CHECKING

from tap_e2e import CommandError, ErrorCode, FailureReason, ServerError, TapError  # pyright: ignore[reportMissingImports]

from ..step_capture import command_evidence

if TYPE_CHECKING:
    from tap_e2e import CommandEvidence

DEFAULT_WAIT = 10.0
MAX_COMMAND_TIMEOUT = 120.0
# Exit codes shared by the CLI and reported in MCP error results.
EXIT_OK = 0
EXIT_FAILED = 1
EXIT_USAGE = 2
EXIT_NO_DAEMON = 3
# The step ran, but a watched app crashed or stopped responding unexpectedly (its output says which).
EXIT_APP_DIED = 4


class AgentError(Exception):
    """A step that failed, with the text to show and the CLI exit code."""

    def __init__(self, message: str, exit_code: int = EXIT_FAILED):
        super().__init__(message)
        self.exit_code = exit_code

    @property
    def evidence(self) -> CommandEvidence | None:
        return command_evidence(self)


class NotSent(AgentError):
    """The step stopped before its input: the screen is no longer the one it was checked against."""


class AppDiedStep(AgentError):
    """A step that ran, but reported an unexpected watched app death: the message is the step's
    whole output, deaths included; exit code ``EXIT_APP_DIED``."""

    def __init__(self, output: str):
        super().__init__(output, EXIT_APP_DIED)


def command_timeout(value: float | None) -> float | None:
    """Validate the existing driver budget before resolving a target or sending any input."""
    if value is None:
        return None
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise AgentError("timeout must be a number of seconds", EXIT_USAGE)
    try:
        number = float(value)
    except OverflowError:
        number = math.inf
    if not math.isfinite(number) or not 0.001 <= number <= MAX_COMMAND_TIMEOUT:
        raise AgentError("timeout must be at least 1ms and at most 120 seconds", EXIT_USAGE)
    return number


def _integer(value: int, name: str, low: int, high: int) -> int:
    if isinstance(value, bool) or not isinstance(value, int) or not low <= value <= high:
        raise AgentError(f"{name} must be an integer in {low}..{high}", EXIT_USAGE)
    return value


def _seconds(value: float, limit: float) -> None:
    if isinstance(value, bool) or not isinstance(value, (int, float)) or not 0 < value <= limit:
        raise AgentError(f"the duration must be more than 0 and at most {limit:g} seconds", EXIT_USAGE)


MAY_HAVE_RUN = "\nthe step may have been carried out all the same: check before you repeat it"


def _hint(error: TapError) -> str:
    """The error's message, plus what the agent can do about it when that is clear."""
    message = str(error)
    if isinstance(error, CommandError):
        if error.code is ErrorCode.NOT_FOUND:
            return f"{message}\nnothing matches now; run `snapshot` to see the screen"
        if error.code is ErrorCode.STALE_BEFORE_INPUT:
            return f"{message}\nthe node was re-rendered before any input; nothing changed, so run the same command again"
        if error.code is ErrorCode.AMBIGUOUS:
            return f"{message}\nseveral nodes match; use a ref from `snapshot` or a narrower selector"
        if error.code is ErrorCode.AUT_NOT_INSTALLED:
            return f"{message}\ninstall the app (`app install PATH`) or check the package name"
        if error.code is ErrorCode.AUT_CRASHED:
            return f"{message}\nthe app died, so nothing on its screen is there any more; launch it again"
        if error.code is ErrorCode.AUT_ANR:
            return f"{message}\nthe app hangs; stop it (`app stop PACKAGE`), then launch it again"
        if error.code is ErrorCode.NOT_INTERACTABLE and error.detail == "OBSCURED":
            return f"{message}\nanother window covers the node; close it (often `key back`) or scroll the node clear"
        if error.code is ErrorCode.NOT_INTERACTABLE and error.detail == "NO_OUTSIDE_POINT":
            return f"{message}\nthe target is not in a dialog, menu, drawer or sheet with room around it; target a node inside the panel"
        if error.code is ErrorCode.NOT_INTERACTABLE and error.detail == "TOUCH_REACHES_BELOW":
            return f"{message}\nthe panel lets touches through to the screen under it; add --allow-reach-below to touch there anyway"
    if isinstance(error, ServerError):
        if error.reason is FailureReason.UNKNOWN_REF:
            return f"{message}\nthat ref is not on the screen any more; run `snapshot` for current refs"
        if error.reason is FailureReason.REF_NOT_ADDRESSABLE:
            return f"{message}\nthis node has no selector; target a nearby node or write a selector"
    return message


def _lines(*parts: str) -> str:
    return "\n".join(part for part in parts if part)


def _new_output(out: str | os.PathLike[str] | None) -> None:
    """Refuses an output path that is taken, before the device is asked for anything."""
    if out and os.path.lexists(out):
        raise AgentError("local output already exists; choose a new path", EXIT_USAGE)


def _stamp() -> str:
    return datetime.datetime.now().strftime("%Y%m%d-%H%M%S-%f")[:-3]
