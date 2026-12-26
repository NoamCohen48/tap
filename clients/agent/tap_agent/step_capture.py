"""Record public agent intent once, not its SDK implementation calls or polling.

Every action and wait of a held session is recorded into the session's history
(``records.RecordStore``) and run as one ``tap_e2e.step``, whose id is stored with it."""
from __future__ import annotations

import contextlib
import contextvars
import functools
import inspect
import os
import time
import uuid
from collections.abc import Callable, Iterator
from typing import TYPE_CHECKING, Any, TypeVar
from warnings import warn

from tap_e2e import (
    CommandError,
    DeviceBusyError,
    DeviceQuarantinedError,
    ErrorCode,
    FailureReason,
    ServerError,
    TapError,
    WaitTimeoutError,
)
from tap_e2e import step as tap_step

from .output import json_value
from .records import RecordError, RecordStore

if TYPE_CHECKING:
    from tap_e2e import CommandEvidence

    from .core import Agent

# Explicit policies make mixed read/write commands reviewable. A coverage test classifies every
# public Agent method, so new methods cannot accidentally disappear from recordings.
ACTIONS = frozenset({"tap", "fill", "clear", "scroll", "swipe", "fling", "pinch", "submit", "progress", "drag", "type", "panel", "rotate", "location", "push", "media", "scroll_until", "emulator_camera"})
WAITS = frozenset({"wait", "settle", "toast", "watch_first"})
CONDITIONAL = frozenset({"key", "action", "keyboard", "screen", "condition", "clipboard", "notification", "permission", "app", "app_data", "emulator_network", "emulator_action", "microphone"})
EXCLUDED = frozenset({"close", "reporting_deaths", "noting_deaths", "observing_events", "watch", "deaths", "wait_for_death", "attach", "sessions", "release", "detach", "devices", "unquarantine", "server_info", "device_info", "capabilities", "snapshot", "inspect", "exists", "count", "elements", "screenshot", "screenshot_export", "evidence", "record_screens", "capture", "recording", "listen", "play_microphone", "perf", "trace", "profile", "heap", "analyze", "pull", "activity", "history", "map", "connect_wifi", "wifi_networks", "scan_wifi", "avds", "emulator_start", "emulator_wait", "emulator_stop"})
INTERNAL_ACTIONS = frozenset({"_run_script"})


def _word(value: Any) -> Any:
    """The policy reads an option as the method will, so " STATE " is not mistaken for input."""
    return value.strip().lower() if isinstance(value, str) else value


def category(name: str, parameters: dict[str, Any]) -> str | None:
    parameters = {key: _word(value) if key == "action" else value for key, value in parameters.items()}
    if name in ACTIONS or name in INTERNAL_ACTIONS:
        return "action"
    if name in WAITS:
        return None if name == "toast" and not parameters.get("wait") else "wait"
    if name == "emulator_network":
        return "action" if any(parameters.get(field) is not None for field in ("upload_bps", "download_bps", "min_ms", "max_ms")) else None
    if name == "emulator_action":
        return None if _word(parameters["action"]).replace("-", "_") in ("sensor_list", "sensor_get", "battery_get", "call_list") else "action"
    if name == "action":
        return "action" if parameters["name"] is not None else None
    if name == "key":
        return None if parameters.get("list_keys") else "action"
    if name in ("keyboard", "screen"):
        return "action" if parameters["action"] not in (None, "") else None
    if name == "condition":
        return "action" if parameters["value"] is not None else None
    if name == "microphone":
        return None if parameters["action"] == "status" else "action"
    if name == "clipboard":
        return "action" if parameters["text"] is not None else None
    if name == "notification":
        if parameters["action"] not in (None, ""):
            return "action"
        return "wait" if parameters.get("wait") else None
    if name == "permission":
        return "wait" if parameters["choice"] is None else "action"
    if name == "app":
        action = parameters["action"]
        if action in ("installed", "process", "running", "granted") or (action == "locale" and parameters["argument"] is None):
            return None
        return "wait" if action == "visible" else "action"
    if name == "app_data":
        return "action" if parameters["action"] in ("write", "delete", "import-db") else None
    return None


def _value(value: Any) -> Any:
    if isinstance(value, os.PathLike):
        return os.fsdecode(value)
    if isinstance(value, dict):
        return {str(key): _value(item) for key, item in value.items()}
    if isinstance(value, (tuple, list)):
        return [_value(item) for item in value]
    return json_value(value)


def _has_text_predicate(value: Any) -> bool:
    if isinstance(value, dict):
        match = value.get("match")
        if isinstance(match, dict) and match.get("property") not in ("PROPERTY_PACKAGE_NAME", "PROPERTY_CLASS_NAME"):
            return True
        return any(_has_text_predicate(item) for item in value.values())
    if isinstance(value, list):
        return any(_has_text_predicate(item) for item in value)
    return False


class Capture:
    def __init__(self, store: RecordStore, identifier: str, sequence: int, sensitive: bool, connection_id: str):
        self.store, self.identifier, self.sequence, self.sensitive = store, identifier, sequence, sensitive
        self.connection_id = connection_id
        self.inputs = 0  # SDK calls that send device input, started
        self.returned = 0  # ... and returned normally
        self.compound = False  # one of them may send several inputs

    def device(self, serial: str, connection_id: str, attached_device_id: str) -> None:
        if connection_id != self.connection_id:
            raise RecordError("held connection changed during recording; no new input was sent")
        self.store.device(self.identifier, self.sequence, serial, attached_device_id)

    def target(self, slot: str, selector: Any) -> None:
        value = json_value(selector)
        if self.sensitive and _has_text_predicate(value):
            value = {"redacted": True}
        self.store.target(self.identifier, self.sequence, slot, value)


CURRENT: contextvars.ContextVar[Capture | None] = contextvars.ContextVar("tap_agent_step_capture", default=None)
# The recorded steps that ended inside the running Agent.reporting_deaths, for the deaths noticed
# after them. Per call, not per Agent: the MCP server runs one agent's steps on several threads.
FINISHED: contextvars.ContextVar[list[tuple[str, int]] | None] = contextvars.ContextVar("tap_agent_finished", default=None)


# Driver codes the protocol contract marks "may have mutated: no": nothing was sent, or the
# command was refused before its input. Every other code, including AUT_CRASHED (which replaces
# a no-mutation code when the app died) and INDETERMINATE, leaves the outcome unknown.
_NO_INPUT_CODES = frozenset({
    "INVALID_REQUEST", "INVALID_SELECTOR", "UNSUPPORTED", "UNAUTHENTICATED", "SESSION_MISMATCH",
    "DUPLICATE_OR_STALE", "OVERLOADED", "AUT_MISMATCH", "NOT_FOUND", "AMBIGUOUS", "NOT_INTERACTABLE",
    "STALE_BEFORE_INPUT", "WAIT_TIMEOUT", "CANCELLED", "DEADLINE_EXCEEDED", "AUT_NOT_INSTALLED",
    "SYNC_PROVIDER_UNAVAILABLE", "DRIVER_UNHEALTHY", "TRANSPORT_LOST",
})
# Server refusals made before the call touches the device (server-api.md, status mapping).
# DEVICE_SETTING, DEVICE_FILE, APP_LIFECYCLE, APP_DATA, DRIVER_COMMAND, timeouts and transport
# failures can follow a change, and a status without the daemon's reason came from elsewhere.
_NO_INPUT_REASONS = frozenset({
    FailureReason.INVALID_ARGUMENT, FailureReason.UNAUTHENTICATED, FailureReason.UNKNOWN_CLIENT_CONNECTION,
    FailureReason.UNKNOWN_ATTACHED_DEVICE, FailureReason.NOT_OWNER, FailureReason.DEVICE_BUSY,
    FailureReason.DEVICE_QUARANTINED, FailureReason.DRIVER_BUILD_MISMATCH, FailureReason.DAEMON_PRECONDITION,
    FailureReason.UNKNOWN_REF, FailureReason.REF_NOT_ADDRESSABLE, FailureReason.UNSUPPORTED_API,
    # Checked before every call once the driver connection is lost (DeviceSession.checkUsable).
    FailureReason.SESSION_UNUSABLE,
})


def _tap_error(error: BaseException | None) -> TapError | None:
    """The SDK error behind the agent's wrapping, if any."""
    for _ in range(8):
        if error is None or isinstance(error, TapError):
            return error
        error = error.__cause__
    return None


def error_code(error: BaseException) -> str:
    """What a step's failure was, for its history: the driver's error code (``NOT_FOUND``,
    ``AMBIGUOUS``), ``WAIT_TIMEOUT``, the server's failure reason (``SESSION_UNUSABLE``) or gRPC
    status, else the error's class name (``AgentError`` for a refusal of the agent's own). Never
    the message, which can hold typed text."""
    cause = _tap_error(error)
    if isinstance(cause, CommandError):
        return getattr(cause.code, "name", str(cause.code))
    if isinstance(cause, WaitTimeoutError):
        return "WAIT_TIMEOUT"
    if isinstance(cause, ServerError):
        return cause.reason.name if cause.reason is not FailureReason.UNSPECIFIED else cause.code
    return type(cause or error).__name__


def command_evidence(error: BaseException) -> CommandEvidence | None:
    cause = _tap_error(error)
    return getattr(cause, "evidence", None) if isinstance(cause, (CommandError, WaitTimeoutError)) else None


def sent_nothing(error: BaseException) -> bool:
    """Whether a typed error code proves the one command sent changed nothing. Reads only codes
    and reasons, never exception text or command output."""
    cause = _tap_error(error)
    if isinstance(cause, (WaitTimeoutError, DeviceBusyError, DeviceQuarantinedError)):
        return True
    if isinstance(cause, CommandError):
        # The recorded step describes device state, which a watched app death can change
        # independently of whether the command dispatched any input.
        if cause.code in (ErrorCode.AUT_CRASHED, ErrorCode.AUT_ANR):
            return False
        evidence = getattr(cause, "evidence", None)
        if evidence is not None:
            return evidence.input_outcome == "not_sent"
        return getattr(cause.code, "name", None) in _NO_INPUT_CODES
    if isinstance(cause, ServerError):
        return cause.reason in _NO_INPUT_REASONS
    return False


def outcome(kind: str, failure: BaseException | None, capture: Capture) -> str:
    """A recorded step's status. ``failed`` promises that the device was not changed, so an
    action is ``failed`` only when it sent one plain command and the error code proves that
    command had no effect; with nothing sent it was ``rejected_before_input``; any other failure
    of an action is ``unknown``: the input may have happened, so it must not be repeated blindly."""
    if failure is None:
        return "succeeded"
    if not isinstance(failure, Exception):
        return "interrupted"
    if kind != "action":
        return "failed"
    if capture.inputs == 0:
        return "rejected_before_input"
    if capture.inputs == 1 and capture.returned == 0 and not capture.compound and sent_nothing(failure):
        return "failed"
    return "unknown"


@contextlib.contextmanager
def sending(*, compound: bool = False) -> Iterator[None]:
    """Wraps each SDK call of an agent method that sends device input (``compound``: one call
    that may send several, such as tap-then-type or a scroll loop). A failure after the call
    returned, in a read or settle that follows, leaves the step ``unknown``, not ``failed``.
    Marks the error of a call that failed, recorded or not, for :func:`may_have_run`."""
    capture = CURRENT.get()
    if capture is not None:
        capture.inputs += 1
        capture.compound = capture.compound or compound
    try:
        yield
    except TapError as error:
        setattr(error, _IN_INPUT, True)
        raise
    if capture is not None:
        capture.returned += 1


_IN_INPUT = "_tap_agent_in_input"


def lost_answer(error: BaseException) -> bool:
    """Whether the daemon did not answer, so what became of the call is not known."""
    return isinstance(error, ServerError) and error.code in ("UNAVAILABLE", "DEADLINE_EXCEEDED") and error.reason is FailureReason.UNSPECIFIED


def may_have_run(error: TapError) -> bool:
    """Whether the call that failed may have changed the device, so that repeating it could do it
    twice: it was wrapped in :func:`sending`, and nothing proves that it had no effect."""
    if isinstance(error, CommandError) and error.code is ErrorCode.INDETERMINATE:
        return True
    return getattr(error, _IN_INPUT, False) and (lost_answer(error) or (isinstance(error, CommandError) and not sent_nothing(error)))


def _wrap(method: Callable[..., str]) -> Callable[..., str]:
    signature = inspect.signature(method)
    name = method.__name__

    @functools.wraps(method)
    def invoke(agent: Agent, *args: Any, **kwargs: Any) -> str:
        if CURRENT.get() is not None:
            return method(agent, *args, **kwargs)
        bound = signature.bind(agent, *args, **kwargs)
        bound.apply_defaults()
        parameters = dict(bound.arguments)
        parameters.pop("self")
        kind = category(name, parameters)
        if kind is None:
            return method(agent, *args, **kwargs)
        # Every step of a held session is recorded: its history starts with its first step.
        held = agent._run(agent._held)
        if held is None:
            return method(agent, *args, **kwargs)  # no session: the method reports that itself
        recording = agent._run(lambda: agent.records.ensure(agent.session, held.id))
        step_id = uuid.uuid4().hex[:16]
        lease = agent.records.lease(recording["id"])
        with agent._errors():
            lease.__enter__()
        try:
            with agent._errors():
                sensitive = bool(parameters.get("sensitive")) or (name == "clipboard")
                # A script step records its label, never its source, arguments, or output.
                if name == "_run_script":
                    saved = {"script": parameters["script"]}
                elif name == "emulator_camera":
                    saved = _value({key: value for key, value in parameters.items() if key != "png"})
                    saved["operation"] = "set" if parameters["png"] is not None else "clear"
                elif name == "emulator_action":
                    fields = {key: value for key, value in parameters["fields"].items() if key not in {"phone_number", "message"}}
                    saved = _value({"action": parameters["action"], "device": parameters["device"], **fields})
                else:
                    saved = _value(parameters)
                # Never retain transient refs or raw selector strings. _element captures the
                # package-bound SDK selectors actually used, before any mutation is sent.
                for slot in ("target", "destination"):
                    if saved.get(slot) is not None:
                        saved[slot] = {"selector_ref": slot}
                if sensitive and "text" in saved:
                    saved["text"] = {"redacted": True}
                action = "run" if name == "_run_script" else name.replace("_", "-")
                sequence = agent.records.begin(recording, action, saved, kind=kind, step_id=step_id)
        except BaseException:
            lease.__exit__(None, None, None)
            raise
        capture = Capture(agent.records, recording["id"], sequence, sensitive, recording["connection_id"])
        token = CURRENT.set(capture)
        started = time.monotonic()
        failure: BaseException | None = None
        result = ""
        try:
            # The step's calls carry its id, so the server writes it on what they do in the device log.
            with tap_step(step_id):
                result = method(agent, *args, **kwargs)
        except BaseException as error:
            failure = error
        finally:
            CURRENT.reset(token)
        status = outcome(kind, failure, capture)
        if failure is None:
            if name == "settle" and result.startswith("(screen still changing after "):
                status = "wait_timeout"
            elif parameters.get("settle") and ("\n(screen still changing after " in result or "\n(screen still loading after " in result):
                status = "post_settle_timeout"
        warnings = []
        try:
            agent.records.finish(recording["id"], sequence, status, max(0, round((time.monotonic() - started) * 1000)), error_code(failure) if failure is not None else None)
            # The app deaths noticed after this step are added to it (Agent.reporting_deaths).
            finished = FINISHED.get()
            if finished is not None:
                finished.append((recording["id"], sequence))
        except RecordError:
            warnings.append("the step's outcome could not be saved to the session history; input may already have executed; do not repeat it")
        finally:
            try:
                lease.__exit__(None, None, None)
            except RecordError:
                warnings.append("history lease cleanup failed; do not repeat device input")
        warning = "\n".join(f"WARNING: {text}" for text in warnings)
        if failure is not None:
            if warning and len(failure.args) == 1 and isinstance(failure.args[0], str):
                failure.args = (failure.args[0] + "\n" + warning,)
            elif warning:
                warn(warning, RuntimeWarning, stacklevel=2)
            raise failure
        return f"{result}\n{warning}" if warning else result

    return invoke


C = TypeVar("C", bound=type)


def instrument(cls: C) -> C:
    """Wrap only declared high-level operations; helpers remain invisible to recordings."""
    for name in ACTIONS | WAITS | CONDITIONAL | INTERNAL_ACTIONS:
        setattr(cls, name, _wrap(getattr(cls, name)))
    return cls
