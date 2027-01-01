"""App crashes and ANRs: reported after every step, listed, or waited for."""

from __future__ import annotations

import contextlib
import json
import time
from collections.abc import Callable, Sequence
from dataclasses import dataclass

from tap_e2e import AppDeath, CommandError, Device, TapError  # pyright: ignore[reportMissingImports]

from .. import deaths as deaths_output
from ..records import RecordError
from ..step_capture import FINISHED
from ..targets import format_duration
from .base import AgentBase
from .common import DEFAULT_WAIT, AgentError, AppDiedStep, _lines

# Seconds of each server-side wait of `deaths --wait`; it asks again until its own timeout.
DEATH_WAIT_CHUNK = 600.0


class Deaths(AgentBase):
    def reporting_deaths(self, step: Callable[[], str], *, expect: bool = False, expect_timeout: float | None = None, fast: bool = False) -> str:
        """Runs one user step, then appends the session's watched app deaths not reported yet
        (``!`` lines with the top frames and a trace file) and takes them (``AppDeath.handled``),
        so they explain no later failure. A step that ran but reported such a death raises
        ``AppDiedStep`` (exit code 4) with its output: a script or an agent must not go on as if
        the app were alive. With ``expect``, the step must make a watched app die, during it or
        within ``expect_timeout`` seconds after it (default the wait timeout): that death is
        printed with ``✓``, a command failing because of it does not fail the step, and no death
        fails it. ``fast`` does not wait for the log after a step that ran: a crash it caused may then be
        reported by the next step. The CLI and the MCP server wrap every step that uses a session in this."""
        marks = self._run(self._death_marks) if expect else {}
        finished: list[tuple[str, int]] = []
        token = FINISHED.set(finished)
        failure: AgentError | None = None
        result = ""
        try:
            result = step()
        except AgentError as error:
            failure = error
        finally:
            FINISHED.reset(token)
        carried = _carried_death(failure)
        if expect and failure is not None and carried is None:
            raise failure
        timeout = DEFAULT_WAIT if expect_timeout is None else expect_timeout
        try:
            report = self._death_report(marks if expect else None, carried, named=failure is not None and not expect, timeout=timeout, finished=finished,
                                        fast=fast and failure is None and not expect)
        except AgentError as error:
            if expect and failure is None:
                raise
            report = _DeathReport(problem=str(error))
        except Exception as error:  # noqa: BLE001 - said in the output: a crash may have gone unseen
            report = _DeathReport(problem=str(error) or type(error).__name__)
        if failure is not None and (not expect or not report.expected):
            output = _lines(str(failure), report.text)
            # A step that ended the device's attachment reports its deaths itself (detach).
            raise (AppDiedStep(output) if isinstance(failure, AppDiedStep) else AgentError(output, failure.exit_code)) from failure
        if expect and not report.expected:
            if report.problem:
                raise AgentError(_lines(result, f"the step ran, but whether a watched app died could not be checked ({report.problem}); do not repeat its input to find out: `deaths` lists them", report.text))
            raise AgentError(_lines(f"expected a watched app to crash or stop responding within {format_duration(timeout)}; none did", report.text))
        warning = f"WARNING: app deaths could not be checked ({report.problem}); `deaths` lists them" if report.problem else ""
        output = _lines(result, report.text, warning)
        if report.unexpected:
            raise AppDiedStep(output)
        return output

    def noting_deaths(self, step: Callable[[], str]) -> str:
        """``reporting_deaths`` for a call that promises to change nothing (MCP's read-only tools):
        names the watched deaths not reported yet and leaves them to the next step that takes them."""
        try:
            return _lines(step(), self._noted_deaths())
        except AgentError as error:
            raise AgentError(_lines(str(error), self._noted_deaths()), error.exit_code) from error

    def _noted_deaths(self) -> str:
        try:
            devices = self._session_devices() or []
            seen = deaths_output.Cursors(self.out_dir, self.session).load()
            open_ = [(d, death) for d in devices for death in d.app_deaths(seen.get(d.attached_device_id, 0)) if death.watched and not death.handled]
        except Exception as error:  # noqa: BLE001 - the read itself is answered
            return f"WARNING: app deaths could not be checked ({error}); `deaths` lists them"
        return "\n".join(
            f"! {deaths_output.listing(death, d.serial if len(devices) > 1 else None)}; the next step reports it, `deaths` has the stack trace"
            for d, death in open_
        )

    def _death_marks(self) -> dict[str, int]:
        """The latest death of each attachment, before a step that must cause a later one."""
        return {device.attached_device_id: device.death_sequence() for device in self._session_devices() or []}

    def _death_report(
        self, marks: dict[str, int] | None, carried: AppDeath | None, *, named: bool, timeout: float,
        finished: Sequence[tuple[str, int]] = (), devices: list[Device] | None = None, fast: bool = False,
    ) -> _DeathReport:
        """Takes the watched deaths of ``devices`` (default the session's) and describes them.
        With ``marks`` one after its attachment's mark is expected, and waited for. ``named``: the
        step's error already names ``carried``, so its block leaves the summary out. A death once
        taken is always in the text: writing its trace or the cursor may fail, reporting it not."""
        if devices is None:
            devices = self._session_devices()
        if devices is None:
            if marks is not None:
                raise AgentError(f"no session {self.session!r}; start one with `attach <serial>`")
            return _DeathReport()
        cursors = deaths_output.Cursors(self.out_dir, self.session)
        seen = cursors.load()
        deadline = time.monotonic() + timeout
        fresh: dict[tuple[str, int], tuple[Device, AppDeath]] = {}
        carried_key = None
        if carried is not None:
            owner = next((d for d in devices if d.serial == carried.serial), None)
            if owner is not None:
                carried_key = (owner.attached_device_id, carried.sequence)
                if carried.sequence > seen.get(owner.attached_device_id, 0):
                    fresh[carried_key] = (owner, carried)

        def caused(key: tuple[str, int]) -> bool:
            return marks is not None and key[1] > marks.get(key[0], 0)

        expected = carried_key if carried_key is not None and caused(carried_key) else None
        while True:
            problems = []
            for device in devices:
                try:
                    # Waits up to 300 ms after the step's input first: a crash it caused is logged shortly after.
                    taken = device.take_unhandled_deaths(seen.get(device.attached_device_id, 0), fast=fast)
                except Exception as error:  # noqa: BLE001 - another device's deaths are taken already
                    problems.append(f"{device.serial}: {error}")
                    continue
                for death in taken:
                    fresh.setdefault((device.attached_device_id, death.sequence), (device, death))
            if expected is None:
                expected = min((key for key in fresh if caused(key)), key=lambda key: key[1], default=None)
            if marks is None or expected is not None or carried is not None or time.monotonic() >= deadline:
                break
            time.sleep(0.2)
        for attachment, sequence in fresh:
            seen[attachment] = max(seen.get(attachment, 0), sequence)
        with contextlib.suppress(OSError):  # at worst a later step reports a carried death again
            cursors.save({key: value for key, value in seen.items() if key in {d.attached_device_id for d in devices}})
        blocks = []
        entries = []
        for key, (device, death) in sorted(fresh.items(), key=lambda item: item[0][1]):
            trace, unsaved = None, None
            try:
                trace = deaths_output.trace_file(self.out_dir, device.serial, device.attached_device_id, death)
            except OSError as error:
                unsaved = str(error)
            blocks.append(deaths_output.block(
                death, expected=key == expected, serial=device.serial if len(devices) > 1 else None, trace=trace,
                summary=not (named and key == carried_key), unsaved=unsaved,
            ))
            entries.append(deaths_output.record_entry(death, device.serial, key == expected))
        if entries and finished:
            with contextlib.suppress(RecordError):
                self.records.deaths(*finished[-1], entries)
        return _DeathReport("\n".join(blocks), any(key != expected for key in fresh), expected is not None, "; ".join(problems))

    def _last_deaths(self, devices: list[Device] | None = None) -> _DeathReport:
        """The deaths of ``devices`` (default the session's) no step reported yet, read before their attachments end: later nothing can.
        A failed read is said, and never keeps a device attached."""
        try:
            return self._death_report(None, None, named=False, timeout=0, devices=devices)
        except Exception as error:  # noqa: BLE001
            return _DeathReport(problem=str(error) or type(error).__name__)

    def deaths(self, device: str | None = None, *, package: str | None = None, all_apps: bool = False, trace: int | None = None, as_json: bool = False) -> str:
        """The crashes and ANRs since the device was attached, oldest first: the session's
        watched apps, or every app with ``all_apps``. ``trace`` prints one death's full stack
        trace instead. Read from the server's record; changes nothing."""

        def step() -> str:
            selected = self._device(device)
            listed = selected.app_deaths(package_name=package)
            if trace is not None:
                found = next((d for d in listed if d.sequence == trace), None)
                if found is None:
                    raise AgentError(f"no death #{trace} on {selected.serial}; `deaths` lists them")
                return f"{found.summary}\n\n{found.stack_trace or '(no stack trace: an ANR, or the crash buffer lost it)'}"
            shown = [d for d in listed if all_apps or d.watched]
            if as_json:
                return json.dumps([deaths_output.as_json(d, selected.serial) for d in shown], indent=2, ensure_ascii=False)
            if not shown:
                return f"no {'' if all_apps else 'watched '}app died on {selected.serial} since it was attached"
            return "\n".join(deaths_output.listing(d, None) for d in shown)

        return self._run(step)

    def wait_for_death(self, device: str | None = None, *, package: str | None = None, all_apps: bool = False, timeout: float | None = None) -> str:
        """Blocks until a watched app (any app with ``all_apps``; only ``package`` when given) dies
        on the device, the session ends, or ``timeout`` seconds pass (None: until the session
        ends). A death raises ``AppDiedStep`` (exit code 4) naming it; the other two return a line.
        Only notifies: the death stays unhandled, so the next step still reports and takes it. The
        wait runs on the server and keeps no idle session alive; meant to run in the background."""
        selected = self._run(lambda: self._device(device))
        serial = selected.serial
        mark = self._run(selected.death_sequence)
        deadline = None if timeout is None else time.monotonic() + timeout
        which = "" if all_apps else "watched "
        while True:
            left = DEATH_WAIT_CHUNK if deadline is None else deadline - time.monotonic()
            if left <= 0:
                return f"no {which}app died on {serial} within {format_duration(timeout or 0)}"
            try:
                listed = selected.await_app_deaths(mark, min(left, DEATH_WAIT_CHUNK), package_name=package)
            except TapError as error:
                if not self._attached(serial):
                    return f"session {self.session!r} ended; no {which}app died on {serial}"
                raise AgentError(f"could not wait for app deaths on {serial}: {error}") from error
            shown = [d for d in listed if all_apps or d.watched]
            if shown:
                lines = [deaths_output.listing(d, None) for d in shown]
                lines.append(f"  `tap-agent deaths --trace {shown[0].sequence}` for its stack trace; the next step reports it")
                raise AppDiedStep("\n".join(lines))
            if listed:
                mark = max(d.sequence for d in listed)


@dataclass(frozen=True)
class _DeathReport:
    """The watched deaths a step reports: their blocks, whether one was unexpected, whether the
    expected one is there, and why (some of) them could not be read."""

    text: str = ""
    unexpected: bool = False
    expected: bool = False
    problem: str = ""


def _ended(text: str, deaths: _DeathReport) -> str:
    """The output of a step that ended an attachment; raises ``AppDiedStep`` as any step that
    reports a death does."""
    output = _lines(text, deaths.text, f"WARNING: its app deaths could not be checked ({deaths.problem})" if deaths.problem else "")
    if deaths.unexpected:
        raise AppDiedStep(output)
    return output


def _carried_death(error: BaseException | None) -> AppDeath | None:
    """The app death a step's failure carried (a ``CommandError`` with ``app_death``), if any."""
    for _ in range(8):
        if error is None:
            return None
        if isinstance(error, CommandError):
            return error.app_death
        error = error.__cause__
    return None
