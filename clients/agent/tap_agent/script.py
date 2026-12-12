"""Run one Python program against a held connection, from either the CLI or MCP."""

from __future__ import annotations

import contextlib
import math
import os
import signal
import subprocess
import sys
import tempfile
import time
import uuid
from collections.abc import Sequence
from dataclasses import dataclass
from pathlib import Path
from typing import BinaryIO

from tap_e2e import Device, DeviceState, TapConnection, TapError, current_step

from .core import DEFAULT_IDLE, EXIT_FAILED, EXIT_USAGE, Agent, AgentError
from .records import RecordError
from .targets import format_duration

DEFAULT_RUN_TIMEOUT = 300.0
OUTPUT_LIMIT = 64 * 1024

RUN_VARIABLES = """\
device      Primary Device, or None when several are attached and no --device is given.
devices     List of all Device handles attached to the session.
app         Shortcut for device.app(package_name), or None when device is None.
connection  TapConnection for the held session.
client      TapClient for the daemon.
Selector    Selector type.
text        Match text.
desc        Match a content description.
res         Match a resource name.
res_id      Match a resource ID.
all_of      Combine selectors with AND.
any_of      Combine selectors with OR.
"""


@dataclass(frozen=True)
class RunResult:
    summary: str
    exit_code: int
    stdout: str = ""
    stderr: str = ""


@dataclass
class CallCounts:
    cursor: int
    total: int = 0
    failed: int = 0
    indeterminate: int = 0
    missing: bool = False

    def collect(self, connection: TapConnection, step_id: str, *, timeout: float = 10) -> None:
        page = connection.event_log(self.cursor, timeout=timeout)
        self.missing |= page.dropped > self.cursor
        for event in page.events:
            if event.step == step_id:
                self.total += 1
                self.failed += event.error is not None or event.failure is not None or event.indeterminate
                self.indeterminate += event.indeterminate
            self.cursor = event.seq

    def summary(self) -> str:
        result = f"{self.total} logged calls, {self.failed} failed"
        if self.indeterminate:
            result += f", {self.indeterminate} INDETERMINATE"
        if self.missing:
            result += " (some calls are missing from the event log)"
        return result


def _execute(
    agent: Agent, connection: TapConnection, device: Device | None, source: Path, filename: str, args: Sequence[str],
    timeout: float, settle: bool, stdout: BinaryIO | None, stderr: BinaryIO | None,
) -> str:
    step_id = current_step()
    assert step_id is not None
    before = connection.event_log()
    counts = CallCounts(before.events[-1].seq if before.events else before.dropped)
    endpoint = agent.client.endpoint
    env = dict(os.environ, TAP_SERVER=endpoint.address, TAP_AGENT_SESSION=agent.session)
    if endpoint.token:
        env["TAP_TOKEN"] = endpoint.token
    else:
        env.pop("TAP_TOKEN", None)
    invocation = [
        sys.executable, "-u", "-m", "tap_agent.script_child", str(source), filename,
        connection.id, agent.session, str(connection.hold or DEFAULT_IDLE),
        device.attached_device_id if device is not None else "", step_id, *args,
    ]
    posix = os.name == "posix"
    process = subprocess.Popen(
        invocation, env=env, start_new_session=posix,
        stdin=subprocess.DEVNULL if stdout is not None else None, stdout=stdout, stderr=stderr,
    )
    deadline = time.monotonic() + timeout
    interval = min(1.0, (connection.hold or DEFAULT_IDLE) / 3)
    timed_out = False
    renewal_error: TapError | None = None
    try:
        while True:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                timed_out = True
                break
            try:
                process.wait(timeout=min(interval, remaining))
                break
            except subprocess.TimeoutExpired:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    timed_out = True
                    break
                try:
                    # The incremental event-log read renews the connection while Python is idle.
                    counts.collect(connection, step_id, timeout=min(10, remaining))
                except TapError as error:
                    timed_out = time.monotonic() >= deadline
                    renewal_error = None if timed_out else error
                    break
    finally:
        with contextlib.suppress(ProcessLookupError):
            if posix:
                os.killpg(process.pid, signal.SIGKILL)
            elif process.poll() is None:
                process.kill()
        process.wait()

    try:
        counts.collect(connection, step_id)
    except TapError:
        counts.missing = True
    summary = f"run {filename}"
    if device is not None:
        summary += f" on {device.serial}"
    summary += f" (session {agent.session!r})"
    status = process.returncode
    if timed_out:
        summary += f" timed out after {format_duration(timeout)}"
        status = EXIT_FAILED
    elif renewal_error is not None:
        summary += f" stopped because the session could not be renewed ({renewal_error})"
        status = EXIT_FAILED
    else:
        status = 128 - status if status < 0 else status
        summary += f" exited {status}"
    summary += f" · {counts.summary()}"
    if timed_out or renewal_error is not None or counts.indeterminate:
        summary += "\nAn in-flight device mutation may be INDETERMINATE. Inspect the device before retrying."
    if settle and device is not None:
        summary += "\n" + agent._settled_after_input(device)
    if status:
        raise AgentError(summary, status)
    return summary


def _captured(stream: BinaryIO | None) -> str:
    if stream is None:
        return ""
    stream.seek(0)
    data = stream.read(OUTPUT_LIMIT + 1)
    output = data[:OUTPUT_LIMIT].decode("utf-8", errors="replace")
    return output + "\n[output truncated]" if len(data) > OUTPUT_LIMIT else output


def run_python(
    agent: Agent, *, code: str | bytes | None = None, path: str | None = None,
    args: Sequence[str] = (), device: str | None = None, timeout: float = DEFAULT_RUN_TIMEOUT,
    settle: bool = False, keep: bool = False, capture_output: bool = False, stdin_source: bool = False,
) -> RunResult:
    """Attach if needed, run Python, and release the attachment this invocation acquired."""
    if (code is None) == (path is None):
        raise AgentError("provide exactly one of inline code or a Python file", EXIT_USAGE)
    if not math.isfinite(timeout) or timeout <= 0:
        raise AgentError("the script time limit must be positive and finite", EXIT_USAGE)
    if path is not None and (Path(path).suffix != ".py" or not Path(path).is_file()):
        raise AgentError(f"expected a readable Python file (.py), got {path!r}", EXIT_USAGE)

    with contextlib.ExitStack() as files, agent._errors():
        if path is None:
            filename = "-" if stdin_source else "-c"
            source = Path(files.enter_context(tempfile.TemporaryDirectory(prefix="tap-python-"))) / "script.py"
            assert code is not None
            source.write_bytes(code.encode("utf-8") if isinstance(code, str) else code)
        else:
            filename = path
            source = Path(path).resolve()
        stdout = files.enter_context(tempfile.TemporaryFile()) if capture_output else None
        stderr = files.enter_context(tempfile.TemporaryFile()) if capture_output else None

        active = agent
        created: TapConnection | None = None
        attached: Device | None = None
        status = 0
        summary = ""
        try:
            with agent._errors():
                entry = agent._held()
                if entry is None and not keep:
                    name = f"run-{os.getpid()}-{uuid.uuid4().hex[:8]}"
                else:
                    name = agent.session
                # Reporting state belongs to this invocation, including on the shared MCP server.
                active = Agent(name, client=agent.client, out_dir=agent.out_dir)
                connection = TapConnection(active.client, entry.id, name=name, hold=entry.hold) if entry else None
                devices = connection.attached_devices() if connection is not None else []
                if device is None:
                    selected = devices[0] if len(devices) == 1 else None
                else:
                    selected = next((item for item in devices if item.serial == device), None)
                if selected is None and (device is not None or not devices):
                    if device is None:
                        free = [item.serial for item in active.client.devices() if item.state is DeviceState.FREE]
                        if len(free) != 1:
                            raise AgentError("pass --device to select a device; automatic selection requires one free device", EXIT_USAGE)
                        device = free[0]
                    if connection is None:
                        created = connection = active.client.connect(name, hold=DEFAULT_IDLE)
                    attached = selected = connection.attach_device(device)
                if settle and selected is None:
                    raise AgentError("--settle needs --device when the session has several attached devices", EXIT_USAGE)
                assert connection is not None
                summary = active.reporting_deaths(lambda: active._run_script(
                    Path(path).name if path is not None else filename, connection, selected,
                    lambda: _execute(active, connection, selected, source, filename, args, timeout, settle, stdout, stderr),
                    settle=settle,
                ))
        except AgentError as error:
            summary, status = str(error), error.exit_code
        finally:
            try:
                if created is not None and (not keep or attached is None):
                    created.close()
                    recording = active.records.active(active.session)
                    if recording is not None and recording["connection_id"] == created.id:
                        active.records.stop(recording["name"], active.session, reason="released")
                elif attached is not None and not keep:
                    quarantine = attached.detach()
                    if quarantine:
                        summary += f"\nWARNING: {attached.serial} was quarantined during cleanup ({quarantine})"
                        status = status or EXIT_FAILED
            except (TapError, OSError, RecordError) as error:
                summary += f"\nWARNING: cleanup of session {active.session!r} failed ({error})"
                status = status or EXIT_FAILED
        return RunResult(summary.strip(), status, _captured(stdout), _captured(stderr))
