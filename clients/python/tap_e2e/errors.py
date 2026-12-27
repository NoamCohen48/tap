"""Exception hierarchy. Driver failures arrive as data (CommandResult.error) and become
CommandError; server-level failures arrive as gRPC status codes and are mapped in client.py."""

from __future__ import annotations

import contextlib
from collections.abc import Iterator, Sequence
from typing import TYPE_CHECKING

from . import _proto
from .models import AppDeath, CallOutcome, CommandEvidence, ConditionPart, ElementSnapshot, ErrorCode, FailureReason, InputOutcome, SelectorNarrowing, WaitReason

if TYPE_CHECKING:
    from . import _gen as pb
    from .scanning import ScanResult


class TapError(Exception):
    """Base class for everything this package raises deliberately."""

    outcome: CallOutcome = CallOutcome.UNKNOWN
    """What the failed call did to the device. Only ``CallOutcome.NOT_STARTED`` says that nothing was
    changed; after anything else look at the device before you repeat the call."""

    scan_partial: ScanResult | None = None
    """Detached partial observations when raised during a scan; otherwise None."""


@contextlib.contextmanager
def _after_change(changed: bool = True) -> Iterator[None]:
    """Around a later step of a call that already changed the device: its error is the call's, and must
    not say ``NOT_STARTED``, which promises that the whole call can be repeated."""
    try:
        yield
    except TapError as error:
        if changed and error.outcome is CallOutcome.NOT_STARTED:
            error.outcome = CallOutcome.FAILED_AFTER_START
        raise


class SettingsRestorationError(TapError):
    """One or more temporary settings could not be restored.

    ``failures`` contains ``(setting_name, exception)`` pairs in cleanup order. When the
    block or setup already failed, that original exception remains primary and this error
    is attached as ``settings_restoration_error`` (with a traceback note on Python 3.11+,
    or an error log on Python 3.10).
    """

    def __init__(self, failures: Sequence[tuple[str, BaseException]]):
        self.failures = tuple(failures)
        # Settings stay changed, whatever the last attempt to put one back did.
        unknown = any(getattr(error, "outcome", CallOutcome.UNKNOWN) is CallOutcome.UNKNOWN for _, error in self.failures)
        self.outcome = CallOutcome.UNKNOWN if unknown else CallOutcome.FAILED_AFTER_START
        super().__init__(
            "Could not restore temporary settings: "
            + "; ".join(f"{name}: {type(error).__name__}: {error}" for name, error in self.failures)
        )


class WifiError(TapError):
    """A Wi-Fi operation failed on the selected device or timed out waiting for results."""

    def __init__(self, message: str, outcome: CallOutcome = CallOutcome.UNKNOWN):
        super().__init__(message)
        self.outcome = outcome


class ServerError(TapError):
    """The host server rejected or failed a call (unknown connection or device, bad argument,
    driver start failure, ...). ``code`` is the gRPC status code name; ``reason`` is the server's
    structured ``FailureReason``, ``FailureReason.UNSPECIFIED`` when the failure did not come
    from the daemon."""

    def __init__(
        self,
        code: str,
        details: str,
        reason: FailureReason = FailureReason.UNSPECIFIED,
        outcome: CallOutcome = CallOutcome.UNKNOWN,
    ):
        super().__init__(f"{code}: {details}")
        self.code = code
        self.details = details
        self.reason = reason
        self.outcome = outcome


class CommandError(TapError):
    """A driver command's outcome was ``error``. ``code`` is an ErrorCode; ``detail`` refines it
    (e.g. NOT_FOUND/END_REACHED); TRANSPORT_LOST/INDETERMINATE carry the transmission state. A
    ``NOT_FOUND`` from a selector also carries ``narrowing``: which part of the selector ruled the
    nodes out, which the message shows on the lines after the first."""

    def __init__(
        self,
        code: ErrorCode,
        detail: str | None,
        driver_message: str | None,
        operation: str,
        serial: str,
        selector: str | None,
        request_id: int,
        generation: int,
        duration_ms: int,
        narrowing: SelectorNarrowing | None = None,
        app_death: AppDeath | None = None,
        evidence: CommandEvidence | None = None,
    ):
        self.code = code
        self.outcome = _command_outcome(evidence, code)
        self.detail = detail
        self.driver_message = driver_message
        self.operation = operation
        self.serial = serial
        self.selector = selector
        self.request_id = request_id
        self.generation = generation
        self.duration_ms = duration_ms
        self.narrowing = narrowing
        """Why the selector found no node, read on the device after a ``NOT_FOUND``; None
        otherwise."""
        self.evidence = evidence
        self.evidence_id = evidence.after_evidence_id if evidence is not None else None
        """The screen as it was when the command failed: ``Device.evidence(error)`` reads it. None
        when none was captured (``EvidencePolicy.on_failure``)."""
        self.input_outcome = evidence.input_outcome if evidence is not None else InputOutcome.UNKNOWN
        self.app_death = app_death
        """For ``AUT_CRASHED`` / ``AUT_ANR``: the app's death that replaced the code; None
        otherwise."""
        where = f" {selector}" if selector else ""
        detail = f"/{self.detail}" if self.detail else ""
        message = f": {self.driver_message}" if self.driver_message else ""
        super().__init__(
            f"{self.code.name}{detail} during {operation}{where} on {serial} "
            f"(request {self.request_id}, generation {self.generation}, {self.duration_ms} ms){message}"
            + _explained(narrowing)
        )


    @classmethod
    def _from_result(
        cls,
        result: pb.CommandResult,
        operation: str,
        serial: str,
        selector: str | None,
        selectors: Sequence[pb.Selector] = (),
    ) -> CommandError:
        """From a driver error result; ``selectors`` are the command's own, which its
        ``narrowing`` refers to."""
        error = result.error
        code = _proto.error_code(error.code)
        failure = (AppNotInstalledError if code is ErrorCode.AUT_NOT_INSTALLED else cls)(
            code,
            error.detail if error.HasField("detail") else None,
            error.message if error.HasField("message") else None,
            operation,
            serial,
            selector,
            result.request_id,
            result.session_generation,
            result.duration_ms,
            _proto.selector_narrowing(error, selectors),
            _proto.app_death(error.app_death, serial) if error.HasField("app_death") else None,
            _proto.command_evidence(result),
        )
        if failure.evidence is None and result.HasField("mutation_started") and not result.mutation_started:
            failure.outcome = CallOutcome.NOT_STARTED
        if isinstance(failure, AppNotInstalledError):
            failure.package_name = error.package_name
        return failure


class AppNotInstalledError(CommandError):
    """A command or wait found nothing because the app it names is not installed: a selector inside
    ``device.app(pkg)`` (or with ``pkg(...)``), ``App.await_visible``, or a toast or notification
    wait with a package. ``code`` is ``AUT_NOT_INSTALLED`` and ``detail`` the code it replaced
    (``NOT_FOUND``, ``WAIT_TIMEOUT``). No input was sent."""

    package_name: str = ""
    """The package that is not installed."""


class AppDiedError(TapError):
    """A watched app crashed or stopped responding during a ``guard()`` block, or during a test
    (the pytest plugin's end-of-test check). Each line names the device (``[serial]``). ``deaths`` are the deaths, oldest first; ``death``
    the first. ``failure`` is what the block raised, if anything: the ``CommandError`` that
    carried the death, or the block's own failure. It is also the exception's ``__cause__``.
    """

    def __init__(self, deaths: Sequence[AppDeath], failure: BaseException | None = None):
        self.deaths: tuple[AppDeath, ...] = tuple(deaths)
        """The deaths, oldest first."""
        self.failure = failure
        """What the block (or test) raised, if anything."""
        self.outcome = getattr(failure, "outcome", CallOutcome.UNKNOWN)
        first = self.deaths[0]
        def located(death: AppDeath) -> str:
            return f"[{death.serial}] {death.summary}"

        lines = [f"{len(self.deaths)} app deaths; first: {located(first)}" if len(self.deaths) > 1 else located(first)]
        lines += [line for line in first.stack_trace.splitlines()[:12] if line.strip()]
        lines += [f"then {located(death)}" for death in self.deaths[1:]]
        super().__init__("\n".join(lines))

    @property
    def death(self) -> AppDeath:
        """The first death."""
        return self.deaths[0]


class WaitTimeoutError(TapError):
    """A condition did not hold within its timeout; the message names the device, the
    condition and what was observed so a log line alone is diagnosable: ``reason`` and
    ``match_count`` for the waits the device runs (``visible``, ``one``, ``gone``, the state waits,
    ``App.await_visible``, ``App.await_screen_stable``), ``last_state`` for a state wait whose node
    never reached the state, ``last_observation`` and ``polls`` for the ones the client polls."""

    def __init__(
        self,
        description: str,
        serial: str,
        elapsed_ms: int,
        polls: int = 0,
        last: str | None = None,
        reason: WaitReason | None = None,
        match_count: int | None = None,
        last_state: ElementSnapshot | None = None,
        condition_parts: tuple[ConditionPart, ...] = (),
        narrowing: SelectorNarrowing | None = None,
        evidence: CommandEvidence | None = None,
        evidence_id: str | None = None,
        evidence_missing: str | None = None,
        outcome: CallOutcome | None = None,
    ):
        self.outcome = outcome or _command_outcome(evidence)
        self.evidence = evidence
        self.evidence_id = evidence_id or (evidence.after_evidence_id if evidence is not None else None)
        """The screen as it was when the wait gave up: ``Device.evidence(error)`` reads it. None
        when none was captured (``EvidencePolicy.on_failure``)."""
        self.evidence_missing = evidence_missing
        """For a wait the client polls: why the server could not be asked for evidence."""
        self.description = description
        self.serial = serial
        self.elapsed_ms = elapsed_ms
        self.polls = polls
        self.last_observation = last
        self.reason = reason
        """Why the device-side condition was still unmet at its last poll; None for client-polled
        waits."""
        self.match_count = match_count
        """Matches at the last poll of ``visible`` / ``one`` / ``gone`` (capped at 1000)."""
        self.last_state = last_state
        """A state wait's node as the device read it at the end (``reason`` ``STATE_NOT_REACHED``);
        None otherwise."""
        self.condition_parts = condition_parts
        """With ``STATE_NOT_REACHED``: each part of the condition on that same node, and whether it
        held. Empty otherwise."""
        self.narrowing = narrowing
        """With ``reason`` ``NO_MATCH`` from ``visible`` / ``one`` / ``reachable`` / a state wait: which part of
        the selector ruled the nodes out, read after the deadline. None otherwise."""
        why = ""
        if reason is not None:
            why = f"; {reason.value}" + (f" ({match_count} matches)" if match_count is not None else "")
        suffix = f"; last observed: {last}" if last else ""
        polled = f" after {polls} polls" if polls else ""
        super().__init__(
            f"Timed out after {elapsed_ms} ms{polled} waiting for {description} on {serial}{why}{suffix}"
            + "".join(
                f"\n  {p.part}: {'yes' if p.holds else 'no'}" + (f" ({p.observed})" if p.observed is not None and not p.holds else "")
                for p in condition_parts
            )
            + _explained(narrowing)
        )

    @classmethod
    def _from_result(
        cls,
        result: pb.CommandResult,
        description: str,
        serial: str,
        last: str | None = None,
        condition: pb.Node | None = None,
        selectors: Sequence[pb.Selector] = (),
    ) -> WaitTimeoutError:
        """From a device ``WAIT_TIMEOUT`` result: its ``detail``, ``match_count``, ``last_state``
        and, for the ``condition`` a state wait sent, ``condition_holds``."""
        error = result.error
        state = _proto.element_snapshot(error.last_state) if error.HasField("last_state") else None
        if last is None and state is not None:
            last = (
                f"text={state.text!r} enabled={state.enabled} checked={state.checked} focused={state.focused}"
            )
        if last is None and error.detail == "OBSCURED":
            last = error.message or None
        return cls(
            description,
            serial,
            result.duration_ms,
            last=last,
            reason=_proto.wait_reason(error.detail) if error.HasField("detail") else None,
            match_count=error.match_count if error.HasField("match_count") else None,
            last_state=state,
            condition_parts=(
                _proto.condition_parts(condition, error.condition_holds, error.last_state if error.HasField("last_state") else None)
                if condition is not None
                else ()
            ),
            narrowing=_proto.selector_narrowing(error, selectors),
            evidence=_proto.command_evidence(result),
        )


def _command_outcome(evidence: CommandEvidence | None, code: ErrorCode | None = None) -> CallOutcome:
    """What a failed driver command did, from the server's word on its input."""
    if evidence is None or code is ErrorCode.INDETERMINATE:
        return CallOutcome.UNKNOWN
    return {
        InputOutcome.NOT_SENT: CallOutcome.NOT_STARTED,
        InputOutcome.NOT_APPLICABLE: CallOutcome.NOT_STARTED,
        InputOutcome.COMPLETED: CallOutcome.FAILED_AFTER_START,
    }.get(evidence.input_outcome, CallOutcome.UNKNOWN)


def _explained(narrowing: SelectorNarrowing | None) -> str:
    return "" if narrowing is None else "\n" + narrowing.explain()


class AppDataError(TapError):
    """Private-app data was refused/failed. ``detail`` is a stable server token (e.g.
    ``APP_RUNNING``, ``SYMLINK``, ``EXISTS``); ``serial`` identifies the device.
    Never relaunch or retry an interrupted database import blindly.
    """

    def __init__(self, detail: str, serial: str, message: str):
        super().__init__(message)
        self.detail = detail
        self.serial = serial


class AppLifecycleError(TapError):
    """Install/launch/stop did not reach the verified end state."""


class DeviceBusyError(TapError):
    """Another session — in this process or any other — holds the device, and ``wait_for_device``
    was zero or ran out. The device is fine; try later or pick another serial."""


class DeviceOperationInProgressError(TapError):
    """An async device already has a command in flight. The new command was not sent."""

    def __init__(self, serial: str, active_operation: str, operation: str):
        self.serial = serial
        self.active_operation = active_operation
        self.operation = operation
        super().__init__(f"{serial} is running {active_operation}; await it before starting {operation}")


class DeviceQuarantinedError(TapError):
    """The device's session journal keeps it out of service (a mutation whose outcome could not
    be proven, a corrupt journal, an uncertain ADB cleanup). It stays unusable until an explicit
    reset; retrying or waiting does not help."""

    def __init__(self, serial: str, details: str):
        super().__init__(details)
        self.serial = serial
