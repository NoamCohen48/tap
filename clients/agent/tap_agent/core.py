"""The one implementation behind ``tap-agent <verb>`` and ``tap-agent mcp``.

Every method returns the short text to show. Device/session state lives in the daemon:
a session is a held connection named after it (``TapClient.connect(name, hold=...)``),
so any process — the next CLI call, an MCP server — resumes it by name. Each session's step
history (``records``) is client-owned durable intent under the private agent directory.
"""

from __future__ import annotations

import contextlib
import datetime
import json
import math
import os
import pathlib
import queue
import re
import time
import uuid
from collections.abc import Callable, Iterator, Sequence
from dataclasses import dataclass, replace
from typing import TYPE_CHECKING, Any, Literal, TypeVar

from tap_e2e import (  # pyright: ignore[reportMissingImports]
    App,
    AppDeath,
    CommandError,
    EvidencePolicy,
    ConnectionEntry,
    DatabaseBundle,
    Device,
    Direction,
    DisplayRotation,
    Element,
    ErrorCode,
    FailureReason,
    HeapClassesQuery,
    HeapLeak,
    JavaHeap,
    LaunchReportKind,
    LaunchTiming,
    LocationAccuracy,
    Long,
    MatchMode,
    Notification,
    Orientation,
    OutsideTouch,
    PermissionChoice,
    ScrollResult,
    ServerError,
    StabilitySignal,
    StandardAction,
    TapClient,
    TapConnection,
    TapError,
    WaitTimeoutError,
)
from tap_e2e.device import _responsive_device_commands

from . import deaths as deaths_output
from . import events as device_events
from . import render
from .after_input import AT_ONCE, BETWEEN, CONTROLS_STILL, Look, Shown, watch
from .output import json_text, json_value, save_private
from .records import RecordError, RecordStore
from .evidence import EvidenceExport
from .screenshots import ScreenshotExport, overlay
from .step_capture import CURRENT, FINISHED, command_evidence, instrument, lost_answer, may_have_run, sending, sent_nothing
from .targets import (
    Target,
    UsageError,
    format_duration,
    parse_condition,
    parse_int32,
    parse_key,
    parse_mode,
    parse_target,
)
from .toast_inbox import ToastInbox

if TYPE_CHECKING:
    from tap_e2e import CommandEvidence, MicrophoneStatus, RecordingInfo, ScreenSnapshot

DEFAULT_SESSION = "agent"
DEFAULT_IDLE = 15 * 60.0
DEFAULT_WAIT = 10.0
# Seconds of each server-side wait of `deaths --wait`; it asks again until its own timeout.
DEATH_WAIT_CHUNK = 600.0
MAX_COMMAND_TIMEOUT = 120.0
MAX_LISTEN_SECONDS = 3600.0
"""One waiting ``listen`` call's bound; ``listen start`` has none."""
WAIT_STATES = ("visible", "gone", "one", "reachable", "enabled", "disabled", "checked", "unchecked", "focused", "text", "text-contains", "count")
AUDIO_SOURCES = ("auto", "playback", "output", "mic")
LISTENING = "tap-agent-listen"
"""The name of the recording between ``listen start`` and ``listen stop``."""
MEDIA_SUFFIXES = frozenset({".mp4", ".mkv", ".opus", ".ogg", ".wav"})
MICROPHONE_PRESETS = ("mic", "camcorder", "voice-recognition", "voice-communication")
SETTLE_STABLE_FOR = 0.5
SETTLE_TIMEOUT = 10.0
AFTER_INPUT_SETTLE_TIMEOUT = 3.0
"""The settle that follows a step's input (`--settle`, MCP's default) stops here: a screen that
keeps moving (a spinner, a video) would otherwise hold every step for SETTLE_TIMEOUT."""
LOOK_TIMEOUT = 0.75
"""One look at the screen around an input; a slower one counts as a changing screen."""
APP_SETTLES = ("launch", "cold-launch", "foreground", "open-link")
"""The `app` actions that bring a screen up, so take `--settle` (MCP: by default)."""
PANELS = ("notifications", "quick-settings")
"""The system panels `panel` opens."""
ROTATIONS = ("portrait", "landscape", "natural", "left", "upside-down", "right", "auto")
"""What `rotate` takes: a geometry, an exact rotation, or `auto` (back to the sensor)."""
SCREEN_ACTIONS = ("on", "off", "unlock")
"""What `screen` does: report, wake, sleep, or wake and dismiss a keyguard without a PIN."""
PERMISSION_CHOICES = tuple(choice.name.lower().replace("_", "-") for choice in PermissionChoice)
"""The permission-dialog buttons `permission` can press."""
PINCHES = ("open", "close")
# What a scroll or fling says about the content left, by ScrollResult.can_scroll_more.
SCROLL_ENDS = {True: "more to scroll", False: "at the end", None: "end unknown"}
STANDARD_ACTIONS = tuple(action.name.lower().replace("_", "-") for action in StandardAction)
ACCURACIES = tuple(accuracy.name.lower() for accuracy in LocationAccuracy)
EXTRA_TYPES = ("string", "int", "long", "float", "bool")


def launch_note(timing: LaunchTiming | None) -> str:
    """Android's own launch numbers as a suffix: `` (COLD, first frame 812 ms)``; empty when it printed none."""
    if timing is None:
        return ""
    parts = [timing.launch_state] if timing.launch_state else []
    if timing.total_time_ms is not None:
        parts.append(f"first frame {timing.total_time_ms} ms")
    return f" ({', '.join(parts)})" if parts else ""


def parse_extras(items: Sequence[str]) -> dict[str, str | bool | int | float | Long]:
    """Launch extras from ``KEY=VALUE`` (a string) or ``KEY:TYPE=VALUE`` with TYPE one of
    string, int (32-bit), long, float or bool, as ``am start --es/--ei/--el/--ef/--ez`` put them."""
    extras: dict[str, str | bool | int | float | Long] = {}
    for item in items:
        name, eq, value = item.partition("=")
        key, colon, kind = name.partition(":")
        kind = kind.strip().lower() if colon else "string"
        key = key.strip()
        if not eq or not key or kind not in EXTRA_TYPES:
            raise AgentError(f"an extra is KEY=VALUE or KEY:TYPE=VALUE (TYPE: {', '.join(EXTRA_TYPES)}), not {item!r}", EXIT_USAGE)
        if key in extras:
            raise AgentError(f"extra {key!r} is given twice", EXIT_USAGE)
        try:
            if kind == "string":
                extras[key] = value
            elif kind == "bool":
                if value.strip().lower() not in ("true", "false"):
                    raise ValueError
                extras[key] = value.strip().lower() == "true"
            elif kind == "float":
                number = float(value)
                if not math.isfinite(number):
                    raise ValueError
                extras[key] = number
            else:
                whole = int(value.strip())
                if kind == "int" and not -(2**31) <= whole < 2**31:
                    raise ValueError
                extras[key] = Long(whole) if kind == "long" else whole
        except ValueError:
            raise AgentError(f"extra {key!r}: {value!r} is not a {kind}", EXIT_USAGE) from None
    return extras
KEYBOARD_ACTIONS = ("hide",)
"""What `keyboard` does: report whether a soft keyboard shows, or hide it."""
KEYBOARD_GONE_SECONDS = 2.0
"""How long `keyboard hide` waits for the keyboard's window to go (it animates out for ~0.3 s)."""
CONDITIONS = (
    "animations", "dark-mode", "font-scale", "density", "airplane-mode", "wifi", "mobile-data", "locale",
    "stay-awake", "ime-with-hard-keyboard", "high-contrast-text", "color-inversion", "bold-text",
)
"""The device conditions `condition` reads or changes (restored on release)."""
CONDITION_FIELDS = {
    "animations": "animations_enabled", "dark-mode": "dark_mode", "font-scale": "font_scale", "density": "density_dpi",
    "airplane-mode": "airplane_mode", "wifi": "wifi_enabled", "mobile-data": "mobile_data_enabled", "locale": "system_locales",
    "stay-awake": "stay_awake", "ime-with-hard-keyboard": "show_ime_with_hard_keyboard",
    "high-contrast-text": "high_contrast_text", "color-inversion": "color_inversion", "bold-text": "bold_text",
}
"""The `DeviceInfo` field each condition reads; `condition` and `device-info` print them alike."""

# Exit codes shared by the CLI and reported in MCP error results.
EXIT_OK = 0
EXIT_FAILED = 1
EXIT_USAGE = 2
EXIT_NO_DAEMON = 3
# The step ran, but a watched app crashed or stopped responding unexpectedly (its output says which).
EXIT_APP_DIED = 4

T = TypeVar("T")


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


def _wav(local: str | os.PathLike[str]) -> pathlib.Path:
    """``local``, checked to be a WAV the microphone takes."""
    from tap_e2e import _microphone

    source = pathlib.Path(local)
    if not source.is_file():
        raise AgentError(f"{source} is not a file", EXIT_USAGE)
    try:
        _microphone.check(source)
    except (OSError, ValueError) as error:
        raise AgentError(f"{source}: {error}", EXIT_USAGE) from None
    return source


def _microphone_text(status: MicrophoneStatus) -> str:
    preset = f" ({status.preset.name.lower().replace('_', '-')} preset)" if status.preset is not None else ""
    match status.state.name:
        case "PLAYING":
            return f"playing: {status.played:.2f}s of {status.total:.2f}s{preset}"
        case "FINISHED":
            return f"played {status.total:.2f}s into the microphone{preset}"
        case "STOPPED":
            return f"stopped after {status.played:.2f}s of {status.total:.2f}s{preset}"
        case "FAILED":
            return f"microphone injection failed after {status.played:.2f}s of {status.total:.2f}s: {status.error}"
        case _:
            return "nothing was played into the microphone"


def _capturing(source: str | None) -> str:
    """The audio source a capture started with (the one ``auto`` chose) and its side effect."""
    if source is None:
        return ""
    return f" with {source} audio" + ("; the device speakers are silent meanwhile" if source == "output" else "")


def _sound(info: RecordingInfo) -> str:
    """How loud a recording was, and what is missing in it."""
    text = ""
    level = info.audio_level
    if level is not None:
        text = f"; silent (nothing above {level.peak_dbfs:.0f} dBFS)" if level.is_silent() else f"; peak {level.peak_dbfs:.1f} dBFS, average {level.rms_dbfs:.1f} dBFS"
    if info.timeline is not None:
        for what, count in (("audio", info.timeline.audio_interruptions), ("video", info.timeline.video_interruptions)):
            if count:
                text += f"; {what} interrupted {count} time{'s' if count > 1 else ''}"
    return text


def _perf_summary(capture: Any) -> dict[str, Any]:
    """What an agent reads of a performance capture: numbers, never a verdict."""
    summary = capture.frame_summary()
    flagged = sum(1 for f in capture.frames if f.flags != 0)
    pss = [m.total_pss_kb for m in capture.memory if m.total_pss_kb is not None]
    usage = capture.cpu_usage()
    covered = sum(u.to_monotonic_ns - u.from_monotonic_ns for u in usage)
    events: dict[str, int] = {}
    for event in capture.events:
        events[event.kind.name] = events.get(event.kind.name, 0) + 1
    clock = capture.device_clock
    return {
        "package": capture.package_name,
        "seconds": round((capture.finished_monotonic_ns - capture.started_monotonic_ns) / 1e9, 3),
        "frames": None if summary is None and not flagged else {
            "count": summary.count if summary else 0, "flagged": flagged, "windows": len(capture.windows),
            **({f"{key}_ms": round(getattr(summary, f"{key}_ms"), 2) for key in ("p50", "p90", "p95", "p99", "max")} if summary else {}),
        },
        "memory": None if not pss else {
            "samples": len(capture.memory), "first_pss_kb": pss[0], "last_pss_kb": pss[-1], "peak_pss_kb": max(pss),
        },
        "cpu": None if not usage else {
            "samples": len(capture.process),
            "average_percent": round(sum(u.percent * (u.to_monotonic_ns - u.from_monotonic_ns) for u in usage) / covered, 1) if covered else None,
            "max_percent": round(max(u.percent for u in usage), 1),
            "max_threads": max(p.threads for p in capture.process),
        },
        "events": events,
        "clock_uncertainty_ms": None if clock is None else round(clock.uncertainty_ns / 1e6, 2),
    }


def _perf_text(summary: dict[str, Any]) -> str:
    lines = [f"{summary['package']}, {summary['seconds']:g}s"]
    frames = summary["frames"]
    if frames is None:
        lines.append("frames  none drawn (or not sampled)")
    else:
        percentiles = "  ".join(f"{key} {frames[f'{key}_ms']:g} ms" for key in ("p50", "p90", "p95", "p99", "max") if f"{key}_ms" in frames)
        lines.append(f"frames  {frames['count']} ({frames['flagged']} flagged, left out) in {frames['windows']} window{'' if frames['windows'] == 1 else 's'}  {percentiles}".rstrip())
    memory = summary["memory"]
    if memory is not None:
        lines.append(f"memory  total PSS first {memory['first_pss_kb']} KB, last {memory['last_pss_kb']} KB, peak {memory['peak_pss_kb']} KB ({memory['samples']} samples)")
    cpu = summary["cpu"]
    if cpu is not None:
        average = "" if cpu["average_percent"] is None else f"average {cpu['average_percent']:g}%, "
        lines.append(f"cpu     {average}max {cpu['max_percent']:g}% of one core, up to {cpu['max_threads']} threads ({cpu['samples']} samples)")
    if summary["events"]:
        lines.append("events  " + ", ".join(f"{kind} {count}" for kind, count in sorted(summary["events"].items())))
    if summary["clock_uncertainty_ms"] is not None:
        lines.append(f"clock   device-to-host uncertainty {summary['clock_uncertainty_ms']:g} ms")
    return "\n".join(lines)


NOTIFICATION_ACTIONS = ("open", "dismiss")


APP_DATA_ACTIONS = ("capabilities", "list", "read", "write", "delete", "export-db", "import-db")

APP_READS = ("granted", "running", "locale", "installed", "process", "launch-times")
APP_ACTIONS = (
    "launch", "cold-launch", "foreground", "background", "open-link",
    "stop", "clear", "install", "uninstall", "grant", "revoke", "granted", "running", "locale", "installed", "process", "visible",
    "launch-times",
)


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


DRIVER_PACKAGES = frozenset({"io.github.noamcohen48.tap.driver", "io.github.noamcohen48.tap.driver.test"})


@instrument
class Agent:
    """Agent steps against the daemon, for one session name.

    ``client`` is used as given (tests pass one); otherwise one is created on first use from
    ``TAP_SERVER``/``daemon.json`` and closed by :meth:`close`. ``out_dir`` is where screenshots
    and captures go (default ``.tap/agent`` under the working directory, or ``TAP_AGENT_DIR``).
    """

    def __init__(
        self,
        session: str | None = None,
        *,
        client: TapClient | None = None,
        out_dir: str | os.PathLike[str] | None = None,
    ):
        self.session = session or os.environ.get("TAP_AGENT_SESSION") or DEFAULT_SESSION
        self._client = client
        self._owns_client = client is None
        self.out_dir = pathlib.Path(out_dir or os.environ.get("TAP_AGENT_DIR") or ".tap/agent")
        self.records = RecordStore(self.out_dir / "records")

    # --- plumbing -------------------------------------------------------------------------------

    @property
    def client(self) -> TapClient:
        client = self._client  # another thread may forget it between a check and a return
        if client is None:
            try:
                client = self._client = TapClient.create()
            except TapError as error:
                raise AgentError(f"{error}", EXIT_NO_DAEMON) from error
        return client

    def _forget_client(self) -> None:
        """Makes the next step look the server up again. A server that was restarted has another
        port and token, which a long-lived agent (the MCP server) must not miss. The old client is
        not closed: a step of another thread may still be using it."""
        if self._owns_client:
            self._client = None

    def close(self) -> None:
        client = self._client
        if client is not None and self._owns_client:
            client.close()
            self._client = None

    @contextlib.contextmanager
    def _errors(self) -> Iterator[None]:
        try:
            yield
        except AgentError as error:
            if error.exit_code == EXIT_NO_DAEMON:
                self._forget_client()
            raise
        except UsageError as error:
            raise AgentError(str(error), EXIT_USAGE) from error
        except RecordError as error:
            raise AgentError(str(error)) from error
        except ServerError as error:
            if lost_answer(error):
                self._forget_client()
                raise AgentError(
                    f"no answer from the tap daemon ({error.code}); is it running? `tap start`" + (MAY_HAVE_RUN if may_have_run(error) else ""),
                    EXIT_NO_DAEMON,
                ) from error
            if error.reason is FailureReason.UNAUTHENTICATED:
                self._forget_client()
            raise AgentError(_hint(error)) from error
        except TapError as error:
            evidence_id = getattr(error, "evidence_id", None)
            seen = f"\n`evidence {evidence_id}` shows the screen as it was when this failed" if evidence_id else ""
            raise AgentError(_hint(error) + (MAY_HAVE_RUN if may_have_run(error) else "") + seen) from error
        except OSError as error:
            raise AgentError(str(error)) from error

    def _run(self, step: Callable[[], T]) -> T:
        with self._errors():
            return step()

    def _run_script(
        self, script: str, connection: TapConnection, device: Device | None, execute: Callable[[], str], *, settle: bool,
    ) -> str:
        """Record subprocess activity on the selected connection as one action."""
        def run() -> str:
            capture = CURRENT.get()
            if capture is None or capture.connection_id != connection.id:
                raise AgentError("the session changed before the script started")
            if device is not None:
                self._selected_device(device)
                if settle:
                    device.screen_snapshot()
            with sending(compound=True):
                return execute()

        return self._run(run)

    # --- app deaths -----------------------------------------------------------------------------

    def reporting_deaths(self, step: Callable[[], str], *, expect: bool = False, expect_timeout: float | None = None) -> str:
        """Runs one user step, then appends the session's watched app deaths not reported yet
        (``!`` lines with the top frames and a trace file) and takes them (``AppDeath.handled``),
        so they explain no later failure. A step that ran but reported such a death raises
        ``AppDiedStep`` (exit code 4) with its output: a script or an agent must not go on as if
        the app were alive. With ``expect``, the step must make a watched app die, during it or
        within ``expect_timeout`` seconds after it (default the wait timeout): that death is
        printed with ``✓``, a command failing because of it does not fail the step, and no death
        fails it. The CLI and the MCP server wrap every step that uses a session in this."""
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
            report = self._death_report(marks if expect else None, carried, named=failure is not None and not expect, timeout=timeout, finished=finished)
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

    def _session_devices(self) -> list[Device] | None:
        """The held session's devices; None when there is no session."""
        entry = self._held()
        return None if entry is None else TapConnection(self.client, entry.id, name=entry.name, hold=entry.hold).attached_devices()

    def _death_marks(self) -> dict[str, int]:
        """The latest death of each attachment, before a step that must cause a later one."""
        return {device.attached_device_id: device.death_sequence() for device in self._session_devices() or []}

    def _death_report(
        self, marks: dict[str, int] | None, carried: AppDeath | None, *, named: bool, timeout: float,
        finished: Sequence[tuple[str, int]] = (), devices: list[Device] | None = None,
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
                    taken = device.take_unhandled_deaths(seen.get(device.attached_device_id, 0))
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

    def _attached(self, serial: str) -> bool:
        """Whether the session still holds ``serial``."""

        def step() -> bool:
            entry = self._held()
            return entry is not None and any(d.serial == serial for d in entry.attached_devices)

        return self._run(step)

    def _held(self) -> ConnectionEntry | None:
        return next(
            (c for c in self.client.connections() if c.hold is not None and c.name == self.session),
            None,
        )

    def _connection(self) -> TapConnection:
        entry = self._held()
        if entry is None:
            raise AgentError(f"no session {self.session!r}; start one with `attach <serial>`")
        return TapConnection(self.client, entry.id, name=entry.name, hold=entry.hold)

    def _device(self, serial: str | None) -> Device:
        devices = self._connection().attached_devices()
        if serial:
            for device in devices:
                if device.serial == serial:
                    return self._selected_device(device)
            raise AgentError(f"{serial} is not attached to session {self.session!r}; `attach {serial}`")
        if not devices:
            raise AgentError(f"session {self.session!r} has no device; `attach <serial>`")
        if len(devices) > 1:
            serials = ", ".join(d.serial for d in devices)
            raise AgentError(f"session {self.session!r} has several devices ({serials}); pass --device", EXIT_USAGE)
        return self._selected_device(devices[0])

    @staticmethod
    def _selected_device(device: Device) -> Device:
        capture = CURRENT.get()
        if capture is not None:
            capture.device(device.serial, device.owner_connection.id, device.attached_device_id)
        return device

    @staticmethod
    def _element(device: Device, target: str | Target, *, slot: str = "target") -> tuple[Element, str]:
        """The target as an element: a ref's selector on the whole screen (it already names the
        node's package when that is needed), a written selector in ``pkg``'s nodes or else on
        the whole screen."""
        parsed = parse_target(target) if isinstance(target, str) else target
        if parsed.ref:
            element = device.screen.element(device.resolve_ref(parsed.ref))
        else:
            assert parsed.selector is not None
            scope = device.app(parsed.package) if parsed.package else device.screen
            element = scope.element(parsed.selector)
        capture = CURRENT.get()
        if capture is not None:
            capture.target(slot, element.selector)
        return element, parsed.describe()

    def _settled(self, device: Device, level: str = render.DEFAULT, full: bool = False, timeout: float = SETTLE_TIMEOUT, *, package: str | None = None, stable_for: float = SETTLE_STABLE_FOR, signal: StabilitySignal = StabilitySignal.TREE) -> str:
        """Waits for the focused window's hierarchy to stop changing, then diffs a new snapshot
        against the previous one. A screen that keeps changing is reported, not an error."""
        note = self._wait_to_settle(device, timeout, package=package, stable_for=stable_for, signal=signal)
        # The wait already saw the screen stand still; a second idle wait would only repeat it.
        snapshot = device.screen_snapshot(responsive=True)
        between = BETWEEN.get()
        if between is not None:
            between.shown = Shown(snapshot)
            return note.strip()
        return self._with_toasts(device, note + (render.diff_text(snapshot, level, full) if full else render.changes_text(snapshot, level)))

    @staticmethod
    def _wait_to_settle(
        device: Device, timeout: float, *, package: str | None = None,
        stable_for: float = SETTLE_STABLE_FOR, signal: StabilitySignal = StabilitySignal.TREE,
    ) -> str:
        package = package or device.info().current_package
        if package is None:
            raise AgentError("no focused app to settle; use snapshot to inspect the screen", EXIT_FAILED)
        try:
            device.app(package).await_screen_stable(stable_for, timeout, signal)
        except WaitTimeoutError:
            longer = "; `settle` waits longer" if timeout < SETTLE_TIMEOUT else ""
            return f"(screen still changing after {format_duration(timeout)}{longer})\n"
        return ""

    def _settled_after_input(self, device: Device) -> str:
        """The settle that follows a step's input: evidence of what changed, never the step's
        outcome. The input was already sent, so a failed settle is reported in the output, not
        raised: raising would make a step that ran look failed, inviting a repeat."""
        try:
            return self._settled(device, timeout=AFTER_INPUT_SETTLE_TIMEOUT)
        except (AgentError, TapError) as error:
            return f"! not settled ({error}); the input was sent: use snapshot, do not repeat the step"

    def _before_input(self, device: Device, settle: bool) -> Look | None:
        """The screen just before an input, for ``_after_input``; None when nothing is to be
        reported or the screen could not be read (the input then falls back to a full settle)."""
        if not settle:
            return None
        between = BETWEEN.get()
        left = between.left if between is not None and between.judged is None else None
        if left is not None and left.look is not None and time.monotonic() - left.at < AT_ONCE:
            return left.look
        try:
            if between is not None and between.judged is not None:
                snapshot = between.judged
            else:
                snapshot = device.screen_snapshot(timeout=LOOK_TIMEOUT, responsive=True, peek=True)
                if snapshot.snapshot_id:
                    return None  # a server from before peeks answers with an ordinary snapshot
            first = Look.of(snapshot)
            now = device.screen_snapshot(timeout=LOOK_TIMEOUT, responsive=True, peek=True)
            second = Look.of(now)
        except TapError:
            return None
        if between is not None and between.judged is not None and (
            _window(now) != _window(between.judged) or second.moving and not first.moving
        ):
            raise NotSent("the window in front changed after the check")
        return replace(second, still=second.places == first.places and not second.moving)

    @staticmethod
    def _input(before: Look | None) -> contextlib.AbstractContextManager[None]:
        """Around an input's command: with the controls standing still, UiAutomator's own idle
        wait is skipped. It would hold every input for seconds on a screen with a running clock
        or a video, whose events never pause; a screen whose controls move still gets it."""
        return _responsive_device_commands() if before is not None and before.still else contextlib.nullcontext()

    def _after_input(self, device: Device, before: Look | None) -> str:
        """What the input changed, as soon as it can be read (``after_input.watch``)."""
        if before is None:
            return self._settled_after_input(device)

        between = BETWEEN.get()
        expected = between is not None and between.expected
        last: ScreenSnapshot | None = None

        def look() -> Look | None:
            nonlocal last
            try:
                last = device.screen_snapshot(timeout=LOOK_TIMEOUT, responsive=True, peek=True)
                return Look.of(last)
            except TapError:
                last = None
                return None

        try:
            effect = watch(before, look, controls_still=0 if expected else CONTROLS_STILL)
            # The next step's check starts from what the watch saw last; nobody else reads it.
            snapshot = last if expected and last is not None else device.screen_snapshot(responsive=True)
            notes = []
            if effect.kind in ("changing", "loading"):
                notes.append(f"(screen still {effect.kind} after {format_duration(round(effect.seconds, 1))}; `settle` waits longer)")
            elif effect.kind == "none":
                notes.append("(nothing on the screen changed after this input)")
            if effect.spinner and effect.kind != "loading":
                notes.append("(a progress bar appeared; if the page is still loading, `wait` for what you need)")
            if between is not None:
                now = Look.of(snapshot)
                still = not expected and last is not None and Look.of(last).places == now.places
                between.shown = Shown(snapshot, effect.kind, replace(now, still=True) if still else None)
                return "\n".join(notes)
            changes = render.changes_text(snapshot)
            if effect.kind == "none":
                if changes == "(no change)":
                    changes = ""
                else:
                    notes.append("changes since your last snapshot, from before the input:")
            return self._with_toasts(device, "\n".join([*notes, *([changes] if changes else [])]))
        except (AgentError, TapError) as error:
            return f"! not read ({error}); the input was sent: use snapshot, do not repeat the step"

    def _with_changes(self, device: Device, text: str, settle: bool, repeat: str) -> str:
        """``text``, then what is different from the last screen the agent was given, for a wait or
        a scroll loop that succeeded. Nothing is waited for: both end on a check of a screen at rest.
        The success stands when the screen cannot be read; ``repeat`` says what not to do again.
        Between the steps of ``steps`` nothing is read: whoever runs them reads the last screen."""
        if not settle or BETWEEN.get() is not None:
            return text
        try:
            return f"{text}\n{self._with_toasts(device, render.changes_text(device.screen_snapshot(responsive=True)))}"
        except (AgentError, TapError) as error:
            return f"{text}\n! not read ({error}); {repeat}"

    def _screen_text(self, device_serial: str | None, snapshot: ScreenSnapshot | None = None) -> str:
        """The whole screen (``snapshot`` when it was just taken), for a step that ends a series."""

        def step() -> str:
            device = self._device(device_serial)
            return self._with_toasts(device, render.snapshot_text(snapshot or device.screen_snapshot(responsive=True)))

        return self._run(step)

    def _screen_now(self, device_serial: str | None) -> ScreenSnapshot:
        return self._run(lambda: self._device(device_serial).screen_snapshot(responsive=True))

    def _act(self, device_serial: str | None, target: str, verb: str, action: Callable, settle: bool) -> str:
        def step() -> str:
            device = self._device(device_serial)
            element, described = self._element(device, target)
            before = self._before_input(device, settle)
            with sending(), self._input(before):
                result = action(element)
            text = f"{verb} {described}"
            if isinstance(result, ScrollResult):
                text += f"; {SCROLL_ENDS[result.can_scroll_more]}"
            return f"{text}\n{self._after_input(device, before)}" if settle else text

        return self._run(step)

    def inspect(self, target: str, device: str | None = None, timeout: float | None = None, *, as_json: bool = False) -> str:
        """One node's current state: its snapshot line, then package, bounds, state, the actions
        it offers and its range; ``as_json`` gives the complete SDK element snapshot. Ambiguity
        remains an error."""
        return self._query(target, device, "snapshot", timeout, as_json, render.element_text)

    def exists(
        self, target: str, device: str | None = None, timeout: float | None = None, *, reachable: bool = False,
        as_json: bool = False,
    ) -> str:
        """Whether at least one node matches now (``yes`` / ``no``); a read, not a wait. With
        ``reachable``: whether a tap would land on the one matching node, nothing covering it."""
        return self._query(target, device, "is_reachable" if reachable else "exists", timeout, as_json, lambda found: "yes" if found else "no")

    def count(self, target: str, device: str | None = None, timeout: float | None = None, *, as_json: bool = False) -> str:
        """The number of matches now, using the SDK's count semantics."""
        return self._query(target, device, "count", timeout, as_json, str)

    def elements(
        self, target: str, device: str | None = None, timeout: float | None = None, *, texts: bool = False,
        as_json: bool = False,
    ) -> str:
        """All matching nodes, one snapshot-style line each (``as_json``: the SDK snapshots as a
        JSON array); ``texts`` projects raw text instead (one quoted value a line, ``null`` for none).

        One fresh bulk device read, no diagnostic dump, scroll, wait or persistent handles.
        Accepts written selectors (including pkg and relations), not refs or first/index.
        Results follow accessibility order, not necessarily visual order. Only currently
        exposed nodes are read, sequentially rather than as an atomic UI transaction. Empty
        matches return []; staleness or overflow (1000 matches / 1 MiB) fails the whole read.
        Texts preserve duplicates, empty strings and null; hints match SDK text semantics.
        """
        timeout = command_timeout(timeout)

        def step() -> str:
            parsed = parse_target(target)
            if parsed.ref or parsed.selector is None:
                raise UsageError("elements needs a written selector, not a snapshot ref")
            if parsed.selector.to_proto().WhichOneof("pick") in ("first", "at"):
                raise UsageError("elements does not accept first/index; use inspect for one node")
            element, _ = self._element(self._device(device), parsed)
            collection = element.device.screen.elements(element.selector)
            values = collection.texts(timeout) if texts else collection.snapshots(timeout)
            if as_json:
                return json_text(values)
            if not values:
                return "no match"
            if texts:
                return "\n".join("null" if value is None else json.dumps(value, ensure_ascii=False) for value in values)
            return "\n".join(render.element_line(value) for value in values)

        return self._run(step)

    def _query(self, target: str, device: str | None, operation: str, timeout: float | None,
               as_json: bool, text: Callable[[Any], str]) -> str:
        timeout = command_timeout(timeout)

        def step() -> str:
            element, _ = self._element(self._device(device), target)
            value = getattr(element, operation)(timeout=timeout)
            return json_text(value) if as_json else text(value)

        return self._run(step)

    # --- sessions -------------------------------------------------------------------------------

    def attach(
        self,
        serial: str,
        idle: float | None = None,
        wait_for_device: float = 0,
        inspect_quarantined: bool = False,
        driver_start: Literal["auto", "cold"] = "auto",
        evidence: Literal["on-failure", "off"] | None = None,
        evidence_image: bool | None = None,
        learn: bool = True,
    ) -> str:
        """Attaches ``serial`` to the session, creating the session (a held connection with an
        ``idle`` timeout, default 15 minutes) when it does not exist. ``inspect_quarantined`` attaches a quarantined
        device to inspect and fix it; it stays quarantined after detach until ``unquarantine``.
        ``driver_start="cold"`` forces a fresh driver, independently of APK installation. Release
        an existing attachment first; cold mode never silently replaces an active session.
        ``evidence="off"`` captures no screen when a command fails (``evidence``);
        ``evidence_image=False`` captures it without a picture, which is never redacted.
        ``learn=False`` keeps this session out of the maps of the apps the server learns (``tap learn``).
        An existing session or attachment keeps its options: asking for others is refused."""

        def step() -> str:
            if driver_start not in ("auto", "cold"):
                raise AgentError("driver_start must be auto or cold", EXIT_USAGE)
            if evidence not in (None, "on-failure", "off"):
                raise AgentError("evidence must be on-failure or off", EXIT_USAGE)
            entry = self._held()
            created = entry is None
            if entry is None:
                connection = self.client.connect(self.session, hold=DEFAULT_IDLE if idle is None else idle)
            else:
                if idle is not None and entry.hold is not None and round(idle * 1000) != round(entry.hold * 1000):
                    raise AgentError(
                        f"session {self.session!r} already has an idle timeout of {format_duration(entry.hold)}; "
                        "release it first, or use another session", EXIT_USAGE)
                connection = TapConnection(self.client, entry.id, name=entry.name, hold=entry.hold)
                attached = next((d for d in entry.attached_devices if d.serial == serial), None)
                if attached is not None:
                    if driver_start == "cold":
                        raise AgentError("Release or detach the existing attachment before requesting a cold driver", EXIT_USAGE)
                    now = attached.evidence or EvidencePolicy()
                    wanted = (None if evidence is None else evidence == "on-failure", evidence_image)
                    if any(None not in (want, have) and want != have for want, have in zip(wanted, (now.on_failure, now.image), strict=True)):
                        raise AgentError(
                            f"{serial} is already attached with evidence {'on-failure' if now.on_failure else 'off'}, "
                            f"{'with' if now.image else 'without'} pictures; detach it first to change that", EXIT_USAGE)
                    if not learn and attached.learn:
                        raise AgentError(f"{serial} is already attached with learning on; detach it first to change that", EXIT_USAGE)
                    return f"{serial} is already attached to session {self.session!r}"
            try:
                device = connection.attach_device(
                    serial, wait_for_device=wait_for_device, inspect_quarantined=inspect_quarantined,
                    driver_start=driver_start,
                    evidence=EvidencePolicy(on_failure=evidence != "off", image=evidence_image is not False),
                    learn=learn,
                )
            except BaseException:
                if created:  # leave no empty session behind
                    with contextlib.suppress(Exception):
                        connection.close()
                raise
            text = (
                f"attached {serial} to session {self.session!r}, "
                f"idle timeout {format_duration(connection.hold or idle)}"
            )
            if device.quarantine_reason is not None:
                text += (
                    f"\n{serial} is quarantined ({device.quarantine_reason}): inspect and fix it; "
                    f"it stays quarantined after detach until `devices unquarantine {serial}`"
                )
            if device.learned_packages:
                text += f"\nlearning {', '.join(device.learned_packages)}: what is done there goes into the app's saved map"
            return text

        from . import routines

        return self._run(step) + routines.known()

    def unquarantine(self, serial: str) -> str:
        """Puts a quarantined device back in service once it was checked: the server retries the
        cleanup, then lifts the quarantine and says what is still off."""

        def step() -> str:
            result = self.client.unquarantine(serial)
            if not result.was_quarantined:
                return f"{serial} is not quarantined; nothing to do"
            lines = [f"{serial} is back in service (it was quarantined: {result.quarantine_reason})"]
            lines += [f"  - {line}" for line in result.cleaned]
            lines += [f"  - still off: {line}" for line in result.remaining]
            return "\n".join(lines)

        return self._run(step)

    def sessions(self, *, as_json: bool = False) -> str:
        """Held connections (agent sessions) with their idle time and devices (``as_json``: the SDK
        connections and how many other connections there are)."""

        def step() -> str:
            entries = self.client.connections()
            held = sorted((c for c in entries if c.hold is not None), key=lambda c: c.name)
            if as_json:
                return json_text({"sessions": held, "other_connections": len(entries) - len(held)})
            lines = []
            for c in held:
                devices = ", ".join(d.serial for d in c.attached_devices) or "no device"
                lines.append(
                    f"{c.name}  idle {format_duration(round(c.idle))} of {format_duration(c.hold or 0)}  {devices}"
                )
            others = len(entries) - len(held)
            if others:
                lines.append(f"({others} other connection{'s' if others > 1 else ''}, e.g. test runs)")
            return "\n".join(lines) or "no sessions"

        return self._run(step)

    def release(self) -> str:
        """Release the session and finalize protected capture, without exporting files."""
        from .history import release
        return release(self)

    def detach(self, device: str | None = None) -> str:
        """Detach only the selected device; retain the held session and its other devices."""
        def step() -> str:
            selected = self._device(device)
            deaths = self._last_deaths([selected])
            quarantine = selected.detach()
            text = f"detached {selected.serial} from session {self.session!r}"
            if quarantine is not None:
                text += f"\nWARNING: {selected.serial} was quarantined during cleanup ({quarantine})"
            return _ended(text, deaths)
        return self._run(step)

    def _last_deaths(self, devices: list[Device] | None = None) -> _DeathReport:
        """The deaths of ``devices`` (default the session's) no step reported yet, read before their attachments end: later nothing can.
        A failed read is said, and never keeps a device attached."""
        try:
            return self._death_report(None, None, named=False, timeout=0, devices=devices)
        except Exception as error:  # noqa: BLE001
            return _DeathReport(problem=str(error) or type(error).__name__)

    def server_info(self, *, as_json: bool = False) -> str:
        """Daemon version, compatibility and configuration, one ``name  value`` line each
        (``as_json``: the SDK object); no daemon startup."""
        return self._run(lambda: json_text(self.client.info()) if as_json else render.fields_text(json_value(self.client.info())))

    def device_info(self, device: str | None = None, *, as_json: bool = False) -> str:
        """The whole current device state, one ``name  value`` line each: the SDK device
        information (display, current package, screen and keyguard, keyboard) and the activity on
        top (``foreground-activity``, ``none`` when none is resumed), then every condition as
        ``condition`` prints it (``dark-mode off``). With ``as_json``: the SDK object plus
        ``foreground_activity`` (``package_name`` and ``class_name``, or null) and
        ``foreground_activity_error`` (why it could not be read, else null). A failed activity
        read never fails the rest."""
        def step() -> str:
            d = self._device(device)
            info = d.info()
            top, error = None, None
            try:
                top = d.foreground_activity()
            except TapError as failure:
                error = f"{type(failure).__name__}: {failure}"
            values = json_value(info)
            if as_json:
                return json_text(dict(values, foreground_activity=json_value(top), foreground_activity_error=error))
            conditions = set(CONDITION_FIELDS.values())
            shown = {key.replace("_", "-"): value for key, value in values.items() if key not in conditions}
            shown["foreground-activity"] = (f"unavailable ({error})" if error is not None
                else "none" if top is None else f"{top.package_name}/{top.class_name}")
            shown.update((name, _condition_text(name, getattr(info, CONDITION_FIELDS[name]))) for name in CONDITIONS)
            return render.fields_text(shown)
        return self._run(step)

    def _android_system(self, operation: str, device: str | None = None, **fields) -> str:
        """Run a typed Android system operation on the selected attachment."""
        from google.protobuf.json_format import MessageToDict

        def step() -> str:
            system = self._device(device).android
            method = getattr(system, operation)
            from tap_e2e.android_system import StandbyBucket, TrimMemoryLevel

            if "bucket" in fields:
                fields["bucket"] = StandbyBucket.Value("STANDBY_BUCKET_" + fields["bucket"])
            if "level" in fields and operation == "send_trim_memory":
                fields["level"] = TrimMemoryLevel.Value("TRIM_MEMORY_LEVEL_" + fields["level"])
            if "intent" in fields:
                from google.protobuf.json_format import ParseDict, ParseError
                from tap_e2e.android_system import AndroidIntent

                try:
                    fields["intent"] = ParseDict(fields["intent"], AndroidIntent())
                except (ParseError, TypeError):
                    raise UsageError("Invalid Android intent fields or value types") from None
            reads = operation.startswith("list_") or operation in ("activity_stack", "fragment_stack", "audio_usage")
            with contextlib.nullcontext() if reads else sending():
                result = method(**fields)
            if result is None:
                return "{}"
            if isinstance(result, list):
                return json_text([MessageToDict(item, preserving_proto_field_name=True, always_print_fields_with_no_presence=True) for item in result])
            return json_text(MessageToDict(result, preserving_proto_field_name=True, always_print_fields_with_no_presence=True))

        return self._run(step)

    def capabilities(self, device: str | None = None, *, as_json: bool = False) -> str:
        """Read SDK operation eligibility without input or implicit setup; not guaranteed success."""
        def step() -> str:
            capabilities = self._device(device).capabilities()
            if as_json:
                return json_text(capabilities)
            return "\n".join(
                f"{entry.id.name if entry.id.name != 'UNKNOWN' else f'UNKNOWN_{entry.raw_id}'}  "
                f"{entry.status.name}  {entry.detail}"
                for entry in capabilities.entries
            )
        return self._run(step)

    def devices(self, *, as_json: bool = False) -> str:
        """Every device ADB lists, its state, and the session holding it (``as_json``: the SDK
        devices, each with ``held_by``, the holding session's name or null)."""

        def step() -> str:
            names = {c.id: c.name for c in self.client.connections()}
            if as_json:
                return json_text([
                    {**json_value(d), "held_by": names.get(d.client_connection_id, d.client_connection_id) if d.client_connection_id else None}
                    for d in self.client.devices()
                ])
            lines = []
            for d in self.client.devices():
                line = f"{d.serial}  {d.state.name}"
                if d.properties is not None:
                    p = d.properties
                    line += f"  API {p.api_level}  {p.manufacturer} {p.model}  {'emulator' if p.emulator else 'physical'}"
                if d.client_connection_id:
                    line += f"  held by {names.get(d.client_connection_id, d.client_connection_id)!r}"
                if d.quarantine_reason:
                    line += f"  ({d.quarantine_reason})"
                if d.under_inspection:
                    line += "  under inspection"
                elif d.retry_on_attach:
                    line += "  retried on attach"
                lines.append(line)
            return "\n".join(lines) or "no devices (adb devices lists none)"

        return self._run(step)

    # --- the screen -----------------------------------------------------------------------------

    def snapshot(self, device: str | None = None, level: str = render.DEFAULT, *, as_json: bool = False,
                 package: str | None = None, window: int | None = None,
                 keyboard: str = "collapse", system_bars: str = "collapse") -> str:
        """Contextual ref-addressed outline, optionally filtered by window-root package or
        one-based window ordinal. ``keyboard`` says how an input-method window prints:
        ``collapse`` (one header line with a node count), ``show`` its nodes or ``omit`` it.
        ``system_bars`` does the same for the status and navigation bars; every other system
        window (the shade, quick settings, volume, system dialogs) always shows. Window kinds come
        from the server; unknown kinds stay visible. Filters never change refs or selectors.
        ``context`` is descriptive, not a target predicate. ``as_json`` returns the unfiltered
        structured SDK snapshot with selector candidates."""
        for name, value in (("keyboard", keyboard), ("system-bars", system_bars)):
            if value not in render.WINDOW_VIEWS:
                raise AgentError(f"--{name} takes {', '.join(render.WINDOW_VIEWS)}, not {value!r}", EXIT_USAGE)
        filters = render.SnapshotFilter(package, window, keyboard, system_bars)
        if window is not None and (isinstance(window, bool) or not isinstance(window, int) or window < 1):
            raise AgentError("window must be a positive one-based ordinal", EXIT_USAGE)
        if as_json and (level != render.DEFAULT or filters != render.SnapshotFilter()):
            raise AgentError("--json returns the complete structured snapshot; it takes no view level or filter", EXIT_USAGE)
        def step() -> str:
            selected = self._device(device)
            snapshot = selected.screen_snapshot(selector_candidates=as_json)
            output = json_text(snapshot) if as_json else render.snapshot_text(snapshot, level, filters=filters)
            return self._with_toasts(selected, output, structured=json_value(snapshot) if as_json else None)
        return self._run(step)

    def _with_toasts(self, device: Device, output: str, *, structured: dict | None = None) -> str:
        """Attach unread historical evidence, never replace a successful screen read with an inbox error."""
        def render_page(page) -> str:
            if structured is not None:
                return json_text({**structured, "toast_events": page})
            if not page.events and not page.gap:
                return output
            return output + "\n\nToast events since the previous inbox read (history, not current UI):\n" + _toast_history_text(page)
        try:
            return ToastInbox(self.out_dir).read(device, render_page)
        except (TapError, OSError, ValueError) as error:
            warning = f"toast inbox unavailable (cursor not advanced): {error}"
            if structured is not None:
                return json_text({**structured, "toast_events_error": warning})
            return output + "\n! " + warning

    def settle(self, device: str | None = None, full: bool = False, timeout: float = SETTLE_TIMEOUT, *, package: str | None = None, stable_for: float = SETTLE_STABLE_FOR, signal: str = "tree") -> str:
        """Wait for tree/pixel/both stability, then report a diff or an explicit changing-screen note."""
        command_timeout(timeout)
        if signal.upper() not in StabilitySignal.__members__:
            raise AgentError("signal must be tree, pixels or all", EXIT_USAGE)
        if isinstance(stable_for, bool) or not isinstance(stable_for, (int, float)) or not math.isfinite(stable_for) or not 0.001 <= stable_for <= min(30, timeout):
            raise AgentError("stable_for must be 1ms..30s and no greater than timeout", EXIT_USAGE)
        return self._run(lambda: self._settled(self._device(device), full=full, timeout=timeout, package=package, stable_for=stable_for, signal=StabilitySignal[signal.upper()]))

    def screenshot(
        self, device: str | None = None, out: str | os.PathLike[str] | None = None, *,
        crop_on: str | None = None, overlay_refs: bool = False,
    ) -> pathlib.Path:
        """Saves a PNG and returns its path."""
        path = self.screenshot_export(device, out, crop_on=crop_on, overlay_refs=overlay_refs).path
        assert path is not None
        return path

    def screenshot_export(
        self, device: str | None = None, out: str | os.PathLike[str] | None = None, *,
        crop_on: str | None = None, overlay_refs: bool = False, save: bool = True,
    ) -> ScreenshotExport:
        """Capture the selected PNG and its geometry, optionally writing it to disk."""
        if crop_on is not None and overlay_refs:
            raise AgentError("choose either crop-on or overlay-refs", EXIT_USAGE)
        if out and not save:
            raise AgentError("a screenshot path requires saving the PNG", EXIT_USAGE)
        _new_output(out)

        def step() -> ScreenshotExport:
            d = self._device(device)
            if crop_on is not None:
                element, _ = self._element(d, crop_on)
                shot = d.screenshot(element=element.selector)
            elif overlay_refs:
                shot = d.screenshot(include_snapshot=True)
            else:
                shot = d.screenshot()
            result = overlay(shot) if overlay_refs else ScreenshotExport(shot, shot)
            if save:
                path = pathlib.Path(out) if out else self.out_dir / f"{d.serial}-{_stamp()}.png"
                result = replace(result, path=save_private(path, result.image.bytes))
            return result

        return self._run(step)

    def evidence(
        self, evidence_id: str, out: str | os.PathLike[str] | None = None, *, level: str = render.DEFAULT, save: bool = True,
    ) -> EvidenceExport:
        """The screen as it was when a command failed or a wait gave up, by the id its error
        printed, or a screen ``record_screens`` kept, by the id history prints. The server captured it right then, so it does not matter what happened on the
        device since; its nodes have no refs, for the same reason. ``out`` names the picture's
        file; ``save=False`` writes none. The server keeps the newest 16
        failures of a session, and recorded screens as long as its history."""
        _new_output(out)

        def step() -> EvidenceExport:
            captured = self.client.evidence(evidence_id)
            path = None
            if save and captured.image is not None:
                path = pathlib.Path(out) if out else self.out_dir / f"evidence-{captured.evidence_id}.jpg"
                # Evidence never changes: shown again, its picture is already there.
                if out or not path.is_file() or path.read_bytes() != captured.image.bytes:
                    path = save_private(path, captured.image.bytes)
            return EvidenceExport(captured, path, level)

        return self._run(step)

    def record_screens(
        self, state: Literal["on", "off"], device: str | None = None, *, after: bool = False, waits: bool = False, settle: float | None = None,
        packages: Sequence[str] = (), image: bool = True,
    ) -> str:
        """Records the screen around every input from here on, in the server's history: the outline
        and a picture just before each input, and one more when it is switched off or the device
        is detached. ``after`` adds the screen right after each input, ``settle`` seconds (at most
        5) of waiting for it to stop changing; ``waits`` the screen that ended each wait; ``packages`` keeps only these apps' screens;
        ``image=False`` takes no pictures. ``history`` lists them and ``evidence ID`` shows one."""
        if state not in ("on", "off"):
            raise AgentError("record-screens takes on or off", EXIT_USAGE)
        if state == "off" and (after or waits or settle is not None or packages or not image):
            raise AgentError("record-screens off takes no other option", EXIT_USAGE)
        if settle is not None and (not after or not 0 <= settle <= 5):
            raise AgentError("--settle takes up to 5s and goes with --after", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            before = d.evidence_policy or EvidencePolicy()
            on = state == "on"
            # Either way what a failure captures stays as it was chosen at attach.
            d.set_evidence_policy(EvidencePolicy(
                on_failure=before.on_failure, image=before.image, history_image=image if on else None, before_input=on,
                after_input=after, after_wait=waits, settle=settle, packages=tuple(packages) or None,
            ))
            if not on:
                return f"stopped recording screens on {d.serial}; the screen the last input led to is recorded too"
            return (f"recording the screen before{' and after' if after else ''} every input{' and after every wait' if waits else ''} on {d.serial}: "
                    "`history` lists them, `evidence ID` shows one"
                    + ("; pictures are not redacted" if image else ""))
        return self._run(step)

    def capture(self, action: str | None = None, name: str | None = None, device: str | None = None,
                out: str | os.PathLike[str] | None = None, *, last: str | None = None, start: str | None = None,
                long: bool = False, older_than: str | None = None, all_captures: bool = False, as_json: bool = False,
                newer_than: str | None = None, since: str | None = None) -> str:
        """Without ``action``: one evidence bundle in a new private directory, labelled ``name``
        when given: the device's state now (screenshot, hierarchy, device info, driver log,
        logcat, crashes, activities, windows) and what happened on it, as ``history.txt``
        (``history --logs --details``) and ``history.json`` (``tap-history/2``): this session's
        whole kept history on the device, or from ``start`` (an ISO time) / the ``last``
        duration. A part that fails is reported and the rest are saved; the bundle is indexed
        in history. ``list`` (``long``, ``device``, ``newer_than`` a duration / ``since`` a time, ``as_json``) shows the
        bundles newest first; ``show NAME|ID`` its folder and files; ``clean NAME|ID`` (or
        ``older_than`` a duration, or ``all_captures``) deletes their files, never a file the
        agent did not save."""
        from .captures import capture
        return capture(self, action, name, device, None if out is None else str(out), last=last, start=start,
            long=long, older_than=older_than, all_captures=all_captures, as_json=as_json, newer_than=newer_than, since=since)

    def history(self, action: str = "read", value: str | None = None, *, start: str | None = None, until: str | None = None,
                last: str | None = None, limit: int = 200, logs: bool = False, as_json: bool = False, details: bool = False,
                devices: Sequence[str] = (), packages: Sequence[str] = (), priority: str | None = None, tags: Sequence[str] = (),
                grep: str | None = None, actions: bool = True, driver_lines: bool = False, since_marker: str | None = None,
                until_marker: str | None = None, step: str | int | None = None, last_action: bool = False,
                kept: str | None = None, after: str | None = None, name: str | None = None, long: bool = False,
                save_screens: str | os.PathLike[str] | None = None) -> str:
        """What happened: the server's calls, crashes, ANRs and gaps (``logs`` or any log filter
        adds device logs), merged with this agent's steps and capture bundles, oldest first.

        One start: ``start`` (ISO time), ``last`` (a duration such as ``30s``), ``since_marker``,
        ``step`` (a cursor or id), ``last_action`` or ``after`` (the position a previous page
        printed); without one, the newest ``limit`` entries. ``until`` / ``until_marker`` end it.
        ``kept`` reads a kept range's entries. ``mark``/``redact`` with ``value`` act on this
        session's held devices instead; ``keep`` with ``value`` start|stop|list|clean and ``name``
        keeps a named range past the server's retention (``long``: list details). ``save_screens``
        writes the page's recorded screens (``record_screens``) to that directory."""
        from .history import history
        return history(self, action, value, start=start, until=until, last=last, limit=limit, logs=logs, as_json=as_json, details=details,
            devices=devices, packages=packages, priority=priority, tags=tags, grep=grep, actions=actions, driver_lines=driver_lines,
            since_marker=since_marker, until_marker=until_marker, step=step, last_action=last_action, kept=kept, after=after, name=name, long=long,
            save_screens=save_screens)

    def map(self, action: str = "list", value: str | None = None, *, map_name: str | None = None, this_session: bool = False,
            from_screen: str | None = None, here: bool = False, package: str | None = None, device: str | None = None) -> str:
        """What the server's app maps know: the screens of an app and what led from one to the next,
        as tests, people and agents went. ``list`` the saved maps; ``show`` a map's screens, or one
        (``value``) with what it opens and the errors and changes it showed; ``path`` to the screen ``value``, from the launch, ``from_screen`` or ``here``;
        ``where`` the device is on the map; what a crawl left out (``blocked``); ``save`` this
        session's recorded screens under the name ``value``. ``map_name`` is needed only with
        several saved maps; ``this_session`` reads this session's own screens instead. Screens go by
        their names. Sends no input."""
        from .maps import app_map
        return self._run(lambda: app_map(self, action, value, map_name=map_name, this_session=this_session, from_screen=from_screen,
                                         here=here, package=package, device=device))

    def _end_ended_histories(self) -> bool:
        """Stops each live step history whose held connection the server no longer has (an idle
        timeout, a daemon restart), so it is never shown or exported as live. False when the
        server could not be asked; a stopped history needs no server."""
        live = [row for row in self.records.list() if row["state"] == "recording"]
        if not live:
            return True
        try:
            current = {entry.id for entry in self.client.connections()}
        except (AgentError, TapError, OSError):
            return False
        for row in live:
            if row["connection_id"] not in current:
                with contextlib.suppress(RecordError):
                    self.records.stop(row["name"], row["session"], reason="connection ended")
        return True

    def recording(self, action: str, device: str | None = None, *, video: bool = True, audio: str | None = None, seconds: float | None = None, max_size: int | None = None, out: str | None = None) -> str:
        """Save verified recording bytes privately; never replay start/stop."""
        if action not in ("start", "stop"):
            raise AgentError("recording action must be start or stop", EXIT_USAGE)
        if not isinstance(video, bool) or audio not in (None, *AUDIO_SOURCES):
            raise AgentError(f"choose video and/or audio {', '.join(AUDIO_SOURCES)}", EXIT_USAGE)
        if action == "start":
            if out is not None or (not video and audio is None):
                raise AgentError("start needs a track; --out is only for stop", EXIT_USAGE)
            if seconds is not None:
                _seconds(seconds, 2**31 - 1)
            if max_size is not None:
                _integer(max_size, "max_size", 0, 2**31 - 1)
                if not video:
                    raise AgentError("max_size requires video", EXIT_USAGE)
        elif not video or audio is not None or seconds is not None or max_size is not None:
            raise AgentError("track, duration and resolution options are only for start", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            if action == "start":
                chosen = self._start_recording(d, video=video, audio=audio, seconds=seconds, max_size=max_size)
                return f"recording started{_capturing(chosen)}"
            saved, info = self._stop_recording(d, "", out)
            timeline = info.timeline
            clock = f"\nclock {timeline.clock_id}: started {timeline.started_monotonic_ns}, finished {timeline.finished_monotonic_ns}" if timeline else ""
            return f"saved recording to {saved}{_sound(info)}{clock}"
        return self._run(step)

    def _start_recording(self, d: Device, **options: Any) -> str | None:
        try:
            return d.start_recording(**options)
        except TapError as error:
            name = options.get("name")
            raise self._control_failed("listen" if name else "media-record", "start", error, stops=name in (None, LISTENING)) from error

    def _control_failed(self, verb: str, action: str, error: Exception, *, stops: bool = True) -> AgentError:
        """A failed start or stop of something that runs on the device. Unlike an input, it can be
        looked at only by its other half, so the error names that (``stops``: a stop reaches it)."""
        if lost_answer(error):
            self._forget_client()
            if action == "stop":
                unknown = "it may have stopped already: do not repeat it blindly"
            else:
                unknown = "it may be running: " + (f"`{verb} stop` ends it" if stops else "it ends by itself")
            return AgentError(f"no answer from the tap daemon to {verb} {action}; does the daemon run? `tap start`\n{unknown}", EXIT_NO_DAEMON)
        detail = _hint(error) if isinstance(error, TapError) else str(error)
        refused = sent_nothing(error)
        return AgentError(f"{verb} {action} failed: {detail}" + ("" if refused else f"; do not repeat {action} automatically"))

    def _stop_recording(self, d: Device, name: str, out: str | os.PathLike[str] | None) -> tuple[str, RecordingInfo]:
        """Where the recording was saved, described, and what is known of it."""
        target = pathlib.Path(out) if out is not None else None
        if target is not None and os.path.lexists(target):
            raise AgentError("local output already exists; choose a new path", EXIT_USAGE)
        # Establish a private canonical destination before stopping. A later custom-copy
        # error must not make the caller repeat the device stop to recover the artifact.
        directory = self.out_dir / f"recording-{d.serial}-{uuid.uuid4().hex}"
        directory.mkdir(mode=0o700, parents=True)
        pending = directory / "recording"
        try:
            info = d.stop_recording(to=pending, name=name)
        except (TapError, ValueError, OSError) as error:
            with contextlib.suppress(OSError):
                directory.rmdir()
            raise self._control_failed("listen" if name else "media-record", "stop", error) from error
        canonical = directory / f"recording.{info.format}"
        try:
            pending.rename(canonical)
        except OSError as error:
            raise AgentError(f"recording stopped but local artifact save failed: {error}; do not repeat stop") from error
        if target is None:
            return str(canonical), info
        # A name that says another format gets the recorded one's: a player trusts the name.
        if target.suffix.lower() in MEDIA_SUFFIXES and target.suffix.lower() != f".{info.format}":
            target = target.with_suffix(f".{info.format}")
        try:
            save_private(target, canonical)
        except OSError as error:
            raise AgentError(f"recording stopped; artifact is saved at {canonical}; custom output failed: {error}") from error
        return f"{target} (private canonical copy: {canonical})", info

    def perf(self, action: str, package: str | None = None, device: str | None = None, *, frames: bool = True, frame_interval: float | None = None, memory_interval: float | None = None, process_interval: float | None = None, max_seconds: int | None = None, out: str | None = None, as_json: bool = False) -> str:
        """A performance capture of one package: start, then stop saves the whole capture as
        JSON privately and prints its summary; never replay start/stop. Measures only."""
        if action not in ("start", "stop"):
            raise AgentError("perf action must be start or stop", EXIT_USAGE)
        options = not frames or any(v is not None for v in (frame_interval, memory_interval, process_interval, max_seconds))
        if action == "start":
            if not package:
                raise AgentError("perf start needs the package to sample", EXIT_USAGE)
            if out is not None or as_json:
                raise AgentError("--out and --json are only for stop", EXIT_USAGE)
            if not frames and memory_interval is None and process_interval is None:
                raise AgentError("sample frames, memory (--memory-interval) or the process (--process-interval)", EXIT_USAGE)
            for value, name, low, high in ((frame_interval, "frame_interval", .1, 2), (memory_interval, "memory_interval", .25, 60), (process_interval, "process_interval", .05, 60)):
                if value is not None and (isinstance(value, bool) or not isinstance(value, (int, float)) or not low <= value <= high):
                    raise AgentError(f"{name} must be {low} to {high} seconds", EXIT_USAGE)
            if max_seconds is not None:
                _integer(max_seconds, "max_seconds", 1, 3600)
            if frame_interval is not None and not frames:
                raise AgentError("frame_interval needs frames", EXIT_USAGE)
        elif package is not None or options:
            raise AgentError("the package and sampling options are only for start", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            if action == "start":
                try:
                    d.start_performance_capture(
                        package, frames=frames, frame_interval=frame_interval or .5,
                        memory_interval=memory_interval, process_interval=process_interval,
                        max_seconds=max_seconds or 600,
                    )
                except TapError as error:
                    raise self._control_failed("perf", "start", error) from error
                sources = [f"frames every {frame_interval or .5:g}s"] if frames else []
                sources += [f"memory every {memory_interval:g}s"] if memory_interval is not None else []
                sources += [f"process every {process_interval:g}s"] if process_interval is not None else []
                return f"performance capture of {package} started ({', '.join(sources)}); sampling ends by itself after {max_seconds or 600}s"
            target = pathlib.Path(out) if out is not None else None
            if target is not None and os.path.lexists(target):
                raise AgentError("local output already exists; choose a new path", EXIT_USAGE)
            try:
                capture = d.stop_performance_capture()
            except TapError as error:
                raise self._control_failed("perf", "stop", error) from error
            # The capture exists only in this process now: save it privately before anything else.
            directory = self.out_dir / f"perf-{d.serial}-{uuid.uuid4().hex}"
            canonical = directory / "capture.json"
            try:
                directory.mkdir(mode=0o700, parents=True)
                save_private(canonical, json_text(capture).encode())
            except OSError as error:
                raise AgentError(f"perf stopped but saving the capture failed: {error}; do not repeat stop") from error
            saved = str(canonical)
            if target is not None:
                try:
                    save_private(target, canonical)
                except OSError as error:
                    raise AgentError(f"perf stopped; the capture is saved at {canonical}; custom output failed: {error}") from error
                saved = str(target)
            summary = _perf_summary(capture)
            if as_json:
                return json_text({"path": saved, "canonical_path": str(canonical), **summary})
            return f"saved performance capture to {saved}" + (f" (private canonical copy: {canonical})" if target is not None else "") + "\n" + _perf_text(summary)
        return self._run(step)

    def trace(self, action: str, device: str | None = None, *, app_packages: Sequence[str] = (), categories: Sequence[str] = (), buffer_size_kb: int | None = None, max_seconds: int | None = None, config: str | None = None, out: str | None = None, native_heap: Sequence[str] = (), java_heap: Sequence[str] = (), heap_sampling_bytes: int | None = None) -> str:
        """A Perfetto system trace: start, then stop saves the verified trace privately; never
        replay start/stop. ``native_heap`` / ``java_heap`` add heapprofd profiles and Java heap
        graphs of those apps."""
        if action not in ("start", "stop"):
            raise AgentError("trace action must be start or stop", EXIT_USAGE)
        if any(isinstance(names, str) for names in (app_packages, categories, native_heap, java_heap)):
            raise AgentError("app_packages, categories and the heap packages are lists of names", EXIT_USAGE)
        built_in = (
            bool(app_packages or categories or native_heap or java_heap)
            or buffer_size_kb is not None or max_seconds is not None or heap_sampling_bytes is not None
        )
        if action == "start":
            if out is not None:
                raise AgentError("--out is only for stop", EXIT_USAGE)
            if config is not None and built_in:
                raise AgentError("a config file replaces the app, category, heap, buffer and duration options", EXIT_USAGE)
            if heap_sampling_bytes is not None:
                _integer(heap_sampling_bytes, "heap_sampling_bytes", 1, 16777216)
                if not native_heap:
                    raise AgentError("--heap-sampling-bytes is for --native-heap", EXIT_USAGE)
            if buffer_size_kb is not None:
                _integer(buffer_size_kb, "buffer_size_kb", 1024, 524288)
            if max_seconds is not None:
                _integer(max_seconds, "max_seconds", 1, 3600)
            config_text = None
            if config is not None:
                try:
                    config_text = pathlib.Path(config).read_text(encoding="utf-8")
                except (OSError, UnicodeDecodeError) as error:
                    raise AgentError(f"cannot read the trace config: {error}", EXIT_USAGE) from error
        elif built_in or config is not None:
            raise AgentError("app, category, heap, buffer, duration and config options are only for start", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            if action == "start":
                try:
                    if config_text is not None:
                        d.start_system_trace(config_text=config_text)
                        return "system trace started with the given config; it ends at its duration_ms"
                    d.start_system_trace(
                        app_packages=list(app_packages), categories=list(categories),
                        buffer_size_kb=buffer_size_kb or 32768, max_seconds=max_seconds or 60,
                        native_heap_packages=list(native_heap), java_heap_packages=list(java_heap),
                        native_heap_sampling_bytes=heap_sampling_bytes or 4096,
                    )
                except TapError as error:
                    raise self._control_failed("trace", "start", error) from error
                return f"system trace started; perfetto ends it by itself after {max_seconds or 60}s"
            target = pathlib.Path(out) if out is not None else None
            if target is not None and os.path.lexists(target):
                raise AgentError("local output already exists; choose a new path", EXIT_USAGE)
            # A private canonical destination first, as for recordings: a failed custom copy
            # must not make the caller repeat the device stop to recover the trace.
            directory = self.out_dir / f"trace-{d.serial}-{uuid.uuid4().hex}"
            directory.mkdir(mode=0o700, parents=True)
            canonical = directory / "trace.perfetto-trace"
            try:
                trace = d.stop_system_trace(canonical)
            except (TapError, ValueError, OSError) as error:
                raise self._control_failed("trace", "stop", error) from error
            ended = "; perfetto had already ended it at its time limit" if trace.ended_before_stop else ""
            summary = f"{trace.size_bytes} bytes{ended}; open it in https://ui.perfetto.dev"
            if target is not None:
                try:
                    save_private(target, canonical)
                except OSError as error:
                    raise AgentError(f"trace stopped; it is saved at {canonical}; custom output failed: {error}") from error
                return f"saved system trace to {target} (private canonical copy: {canonical}), {summary}"
            return f"saved system trace to {canonical}, {summary}"
        return self._run(step)

    def profile(self, action: str, package: str | None = None, device: str | None = None, *, method_trace: bool = False, frequency_hz: int | None = None, event: str | None = None, call_graph: str | None = None, max_seconds: int | None = None, sampling_interval_us: int | None = None, every_call: bool = False, out: str | None = None) -> str:
        """An app CPU profile: start simpleperf sampling (or with ``method_trace`` ART's method
        tracer), then stop saves the verified file privately; never replay start/stop."""
        if action not in ("start", "stop"):
            raise AgentError("profile action must be start or stop", EXIT_USAGE)
        sampling = frequency_hz is not None or event is not None or call_graph is not None or max_seconds is not None
        tracing = sampling_interval_us is not None or every_call
        if action == "start":
            if not package:
                raise AgentError("profile start needs the app's package", EXIT_USAGE)
            if out is not None:
                raise AgentError("--out is only for stop", EXIT_USAGE)
            if method_trace and sampling:
                raise AgentError("frequency, event, call graph and duration are simpleperf options, not --method-trace ones", EXIT_USAGE)
            if not method_trace and tracing:
                raise AgentError("--interval-us and --every-call are for --method-trace", EXIT_USAGE)
            if frequency_hz is not None:
                _integer(frequency_hz, "frequency_hz", 1, 20000)
            if max_seconds is not None:
                _integer(max_seconds, "max_seconds", 1, 3600)
            if sampling_interval_us is not None:
                _integer(sampling_interval_us, "sampling_interval_us", 100, 1_000_000)
            if call_graph is not None and call_graph not in ("dwarf", "frame_pointer", "none"):
                raise AgentError("call_graph must be dwarf, frame_pointer or none", EXIT_USAGE)
        elif package or method_trace or sampling or tracing:
            raise AgentError("the package and profiler options are only for start", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            if action == "start":
                try:
                    if method_trace:
                        pid = d.start_method_trace(package, sampling_interval_us=sampling_interval_us or 1000, every_call=every_call)
                        how = "every method call" if every_call else f"a sample every {sampling_interval_us or 1000}us"
                        return f"method trace of {package} (pid {pid}) started, {how}; ART writes it at stop"
                    d.start_cpu_profile(
                        package, frequency_hz=frequency_hz or 1000, event=event or "cpu-clock",
                        call_graph=call_graph or "dwarf", max_seconds=max_seconds or 60,
                    )
                except TapError as error:
                    raise self._control_failed("profile", "start", error) from error
                return f"CPU profile of {package} started; simpleperf ends it by itself after {max_seconds or 60}s"
            target = pathlib.Path(out) if out is not None else None
            if target is not None and os.path.lexists(target):
                raise AgentError("local output already exists; choose a new path", EXIT_USAGE)
            directory = self.out_dir / f"profile-{d.serial}-{uuid.uuid4().hex}"
            directory.mkdir(mode=0o700, parents=True)
            partial = directory / "profile"
            try:
                profile = d.stop_app_profile(partial)
            except (TapError, ValueError, OSError) as error:
                raise self._control_failed("profile", "stop", error) from error
            perf = profile.format == "simpleperf-perf-data"
            canonical = partial.with_name("profile.perf.data" if perf else "profile.trace")
            partial.rename(canonical)
            ended = "; it had already ended at its time limit" if profile.ended_before_stop else ""
            opener = (
                "read it with `analyze profile`, simpleperf report or Android Studio" if perf
                else "open it in Android Studio or https://ui.perfetto.dev"
            )
            last = profile.profiler_output.strip().splitlines()[-1:] if perf else []
            said = f" ({last[0]})" if last else ""
            summary = f"{profile.size_bytes} bytes of {profile.package_name} ({profile.format}){said}{ended}; {opener}"
            if target is not None:
                try:
                    save_private(target, canonical)
                except OSError as error:
                    raise AgentError(f"profile stopped; it is saved at {canonical}; custom output failed: {error}") from error
                return f"saved app profile to {target} (private canonical copy: {canonical}), {summary}"
            return f"saved app profile to {canonical}, {summary}"
        return self._run(step)

    def heap(self, package: str, device: str | None = None, *, collect_garbage: bool = False, out: str | None = None) -> str:
        """A Java heap dump of a debuggable app (Android 10+), saved privately as hprof; the app
        pauses while Android writes it. Never replayed: a failed dump is reported, not retried."""
        if not package:
            raise AgentError("heap needs the app's package", EXIT_USAGE)
        target = pathlib.Path(out) if out is not None else None
        if target is not None and os.path.lexists(target):
            raise AgentError("local output already exists; choose a new path", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            directory = self.out_dir / f"heap-{d.serial}-{uuid.uuid4().hex}"
            directory.mkdir(mode=0o700, parents=True)
            canonical = directory / "heap.hprof"
            try:
                dump = d.dump_heap(package, canonical, collect_garbage=collect_garbage)
            except (TapError, ValueError, OSError) as error:
                detail = _hint(error) if isinstance(error, TapError) else str(error)
                raise AgentError(f"heap dump failed: {detail}") from error
            summary = (
                f"{dump.size_bytes} bytes of {package} (pid {dump.pid}, Android hprof); open it in "
                "https://ui.perfetto.dev or Android Studio, or convert it with hprof-conv"
            )
            if target is not None:
                try:
                    save_private(target, canonical)
                except OSError as error:
                    raise AgentError(f"heap dumped; it is saved at {canonical}; custom output failed: {error}") from error
                return f"saved heap dump to {target} (private canonical copy: {canonical}), {summary}"
            return f"saved heap dump to {canonical}, {summary}"
        return self._run(step)

    def analyze(self, kind: str, path: str, *, startups: bool = False, frames_of: Sequence[str] = (), heap_classes: bool = False,
                heap: str = "app", include_unreachable: bool = False, heap_package: str | None = None, sql: Sequence[str] = (),
                retained_size: bool = True, mapping: str | None = None, event: str = "", main_thread: bool = False,
                timeout: float = 600.0, as_json: bool = False) -> str:
        """Analysis of a local file by the Tap server: ``trace`` loads a system trace, method trace
        or heap dump into Perfetto's Trace Processor (the server's ``--trace-processor``) and runs
        the queries asked for; ``leaks`` has Shark find leaked objects in an Android heap dump;
        ``profile`` sums a simpleperf profile per function and thread (the server's ``--simpleperf``).
        Uses the session's connection when there is one, else a short-lived one; no device."""
        if kind not in ("trace", "leaks", "profile"):
            raise AgentError("analyze takes trace, leaks or profile", EXIT_USAGE)
        file = pathlib.Path(path)
        if not file.is_file():
            raise AgentError(f"{path} is not a readable file", EXIT_USAGE)
        if kind != "trace" and (startups or frames_of or heap_classes or sql):
            raise AgentError(f"analyze {kind} takes no trace queries", EXIT_USAGE)
        if kind != "profile" and (event or main_thread):
            raise AgentError("--event and --main-thread are for analyze profile", EXIT_USAGE)
        if mapping is not None and not pathlib.Path(mapping).is_file():
            raise AgentError(f"mapping {mapping} is not a readable file", EXIT_USAGE)
        if mapping is not None and kind == "trace" and not heap_classes:
            raise AgentError("analyze trace --mapping restores --heap-classes names only", EXIT_USAGE)
        if kind == "trace" and not (startups or frames_of or heap_classes or sql):
            raise AgentError("analyze trace needs --startups, --frames, --heap-classes or --sql", EXIT_USAGE)

        def analyse(connection: TapConnection) -> str:
            try:
                if kind == "leaks":
                    leaks = connection.analysis.leaks(file, compute_retained_size=retained_size, mapping=mapping, timeout=timeout)
                    return json_text(leaks) if as_json else _leaks_text(leaks)
                if kind == "profile":
                    report = connection.analysis.cpu_profile(file, event=event, main_thread_only=main_thread, stacks=as_json, mapping=mapping, timeout=timeout)
                    return json_text(report) if as_json else _profile_text(report)
                query = HeapClassesQuery(JavaHeap(heap), include_unreachable, heap_package) if heap_classes else None
                result = connection.analysis.trace(file, startups=startups, frames_of=frames_of, heap_classes=query, sql=sql, mapping=mapping, timeout=timeout)
            except (TapError, ValueError, OSError) as error:
                detail = _hint(error) if isinstance(error, TapError) else str(error)
                raise AgentError(f"analysis failed: {detail}") from error
            return json_text(result) if as_json else _trace_text(result)

        def step() -> str:
            if self._held() is not None:
                return analyse(self._connection())
            with self.client.connect("tap-agent-analyze") as connection:
                return analyse(connection)
        return self._run(step)

    def scroll_until(self, target: str, destination: str, direction: str = "down", device: str | None = None, settle: bool = False, *, max_scrolls: int = 20, percent: int = 80, timeout: float | None = None) -> str:
        """Use the bounded SDK container/descendant loop, never transport-level mutation replay.
        ``settle`` adds what changed on the screen since it was last printed."""
        resolved = _direction(direction)
        _integer(max_scrolls, "max_scrolls", 1, 1000)
        _integer(percent, "percent", 1, 100)
        timeout = command_timeout(timeout)
        def step() -> str:
            d = self._device(device)
            container, described = self._element(d, target)
            wanted, destination_description = self._element(d, destination, slot="destination")
            if container.selector._has_pick:
                raise UsageError("scroll-until needs a container that is not picked by first/index (a ref can be, when nothing else tells "
                                 "the node apart): select it by what it is or contains, or use scroll")
            with sending(compound=True):
                container.scroll_until(wanted.selector, resolved, max_scrolls, percent, timeout)
            return self._with_changes(d, f"found {destination_description} inside {described}", settle,
                                      "the target was found: use snapshot, do not repeat the scroll")
        return self._run(step)

    # --- actions --------------------------------------------------------------------------------

    def tap(
        self, target: str, device: str | None = None, long: bool = False, settle: bool = False, double: bool = False,
        *, count: int = 1, interval: float = 0.1, duration: float | None = None, timeout: float | None = None,
        outside_panel: bool = False, allow_reach_below: bool = False,
    ) -> str:
        """Tap once or ``count`` times, double-tap, hold for ``duration`` seconds, or tap outside
        the panel (dialog, menu, drawer, sheet) the target is in.
        ``interval`` is the release-to-press gap in seconds for counted taps.
        """
        if isinstance(count, bool) or not isinstance(count, int) or not 1 <= count <= 100:
            raise AgentError("count must be an integer in 1..100", EXIT_USAGE)
        if isinstance(interval, bool) or not math.isfinite(interval) or not 0.04 <= interval <= 1:
            raise AgentError("interval must be in 0.04..1 seconds", EXIT_USAGE)
        if count * 50 + (count - 1) * round(interval * 1000) > 30_000:
            raise AgentError("the tap sequence must not exceed 30 seconds", EXIT_USAGE)
        timeout = command_timeout(timeout)
        if duration is not None:
            if isinstance(duration, bool) or not math.isfinite(duration) or not 0.001 <= duration <= 30:
                raise AgentError("duration must be in 0.001..30 seconds", EXIT_USAGE)
            long = True
        if long and double:
            raise AgentError("tap is either long or double, not both", EXIT_USAGE)
        if allow_reach_below and not outside_panel:
            raise AgentError("allow_reach_below needs outside_panel", EXIT_USAGE)
        if outside_panel:
            if long or double or count != 1 or interval != 0.1:
                raise AgentError("outside_panel is a single tap: it cannot be combined with long, double, duration, count or interval", EXIT_USAGE)
            touched: list[OutsideTouch] = []
            text = self._act(device, target, "tapped outside the panel of", lambda e: touched.append(e.tap_outside_panel(timeout, allow_reach_below=allow_reach_below)), settle)
            where = f" at ({touched[0].x}, {touched[0].y}): {touched[0].panel}" if touched else ""
            first, _, rest = text.partition("\n")
            return f"{first}{where}" + (f"\n{rest}" if rest else "")
        if (long or double) and (count != 1 or interval != 0.1):
            raise AgentError("count/interval cannot be combined with long, duration or double", EXIT_USAGE)
        if long:
            return self._act(device, target, "long-tapped", lambda e: e.long_tap(timeout, duration=duration), settle)
        if double:
            return self._act(device, target, "double-tapped", lambda e: e.double_tap(timeout), settle)
        return self._act(device, target, "tapped" if count == 1 else f"tapped {count} times", lambda e: e.tap(timeout, count=count, interval=interval), settle)

    def fill(
        self, target: str, text: str, device: str | None = None, settle: bool = False, sensitive: bool = False, *, timeout: float | None = None
    ) -> str:
        """Replaces the node's text (accessibility SET_TEXT, no key events). ``sensitive``: the
        daemon logs the call without the text, so ``history`` never shows it."""
        timeout = command_timeout(timeout)
        return self._act(device, target, "filled", lambda e: e.set_text(text, timeout, sensitive=sensitive), settle)

    def clear(self, target: str, device: str | None = None, settle: bool = False, *, timeout: float | None = None) -> str:
        timeout = command_timeout(timeout)
        return self._act(device, target, "cleared", lambda e: e.clear_text(timeout), settle)

    def scroll(self, target: str, direction: str, device: str | None = None, settle: bool = False, *, percent: int = 80, timeout: float | None = None) -> str:
        """One bounded SDK scroll towards ``direction``'s content (``down`` reveals what is below:
        the finger moves up), and whether there is more in that direction, as far as the node said."""
        resolved = _direction(direction)
        _integer(percent, "percent", 1, 100)
        timeout = command_timeout(timeout)
        return self._act(device, target, f"scrolled {_content(resolved)}", lambda e: e.scroll(resolved, percent, timeout), settle)

    def swipe(self, target: str, finger: str, device: str | None = None, settle: bool = False, *, percent: int = 80, timeout: float | None = None) -> str:
        """One bounded SDK swipe, the finger moving towards ``finger`` (``up``: the content follows
        the finger up, revealing what is below)."""
        resolved = _direction(finger)
        _integer(percent, "percent", 1, 100)
        timeout = command_timeout(timeout)
        return self._act(device, target, f"swiped finger {resolved.name.lower()}", lambda e: e.swipe(resolved, percent, timeout), settle)

    def fling(self, target: str, direction: str, device: str | None = None, settle: bool = False, *, timeout: float | None = None) -> str:
        """One fast swipe towards ``direction``'s content edge, reported as for scroll once the node
        stops reporting movement (at most 5 s)."""
        resolved = _direction(direction)
        timeout = command_timeout(timeout)
        return self._act(device, target, f"flung {_content(resolved)}", lambda e: e.fling(resolved, timeout), settle)

    def pinch(self, target: str, how: str, percent: int = 80, device: str | None = None, settle: bool = False, *, timeout: float | None = None) -> str:
        """Two fingers moving apart (``open``, zoom in) or together (``close``) across ``percent`` of the node."""
        how = how.strip().lower()
        if how not in PINCHES:
            raise AgentError(f"pinch must be open or close, not {how!r}", EXIT_USAGE)
        _integer(percent, "percent", 1, 100)
        timeout = command_timeout(timeout)
        if how == "open":
            return self._act(device, target, f"pinched open {percent}%", lambda e: e.pinch_open(percent, timeout), settle)
        return self._act(device, target, f"pinched closed {percent}%", lambda e: e.pinch_close(percent, timeout), settle)

    def submit(self, target: str, device: str | None = None, settle: bool = False, *, timeout: float | None = None) -> str:
        """Runs a focused text field's keyboard action (Search, Go, Send, Done, ...) as the
        keyboard's action key does. API 30+."""
        timeout = command_timeout(timeout)
        return self._act(device, target, "submitted", lambda e: e.ime_action(timeout), settle)

    def action(
        self, target: str, name: str | None = None, device: str | None = None, custom: bool = False, settle: bool = False, *,
        timeout: float | None = None, as_json: bool = False,
    ) -> str:
        """Without ``name``: lists the accessibility actions the node offers (and its range;
        ``as_json``: ``actions``, ``custom_actions`` and ``range``). With one: performs that
        standard action (expand, collapse, dismiss, scroll-forward, ...), or with ``custom`` the
        custom action labelled ``name``, as a screen reader does (no touch)."""
        timeout = command_timeout(timeout)
        if as_json and name is not None:
            raise AgentError("--json goes with the list (no action name)", EXIT_USAGE)
        if name is None:
            if custom:
                raise AgentError("action --custom needs the action's label", EXIT_USAGE)

            def listing() -> str:
                d = self._device(device)
                element, described = self._element(d, target)
                snapshot = element.snapshot(timeout)
                if as_json:
                    return json_text({
                        "actions": [a.name.lower().replace("_", "-") for a in snapshot.actions],
                        "custom_actions": list(snapshot.custom_actions),
                        "range": snapshot.range,
                    })
                offered = [a.name.lower().replace("_", "-") for a in snapshot.actions] + [repr(c) for c in snapshot.custom_actions]
                text = f"{described} offers: {', '.join(offered) if offered else 'no actions Tap can perform'}"
                if snapshot.range is not None:
                    r = snapshot.range
                    text += f"\nrange {r.min:g}..{r.max:g}, now {r.current:g} ({r.type.name.lower()})"
                return text

            return self._run(listing)
        if custom:
            return self._act(device, target, f"performed {name!r} on", lambda e: e.perform_custom_action(name, timeout), settle)
        key = name.strip().upper().replace("-", "_")
        if key not in StandardAction.__members__:
            raise AgentError(f"action takes {', '.join(STANDARD_ACTIONS)} (or --custom LABEL), not {name!r}", EXIT_USAGE)
        standard = StandardAction[key]
        return self._act(device, target, f"performed {name.strip().lower()} on", lambda e: e.perform_action(standard, timeout), settle)

    def progress(self, target: str, value: float, device: str | None = None, settle: bool = False, *, timeout: float | None = None) -> str:
        """Sets a slider (SeekBar, Slider, RatingBar) to ``value`` in its own units, exactly."""
        timeout = command_timeout(timeout)
        return self._act(device, target, f"set progress {value:g} on", lambda e: e.set_progress(value, timeout), settle)

    def drag(self, target: str, destination: str, device: str | None = None, settle: bool = False, *, timeout: float | None = None) -> str:
        """Long-press target, move to destination and drop once; never replay after uncertainty."""
        timeout = command_timeout(timeout)

        def step() -> str:
            d = self._device(device)
            source, described = self._element(d, target)
            onto, onto_described = self._element(d, destination, slot="destination")
            before = self._before_input(d, settle)
            with sending(), self._input(before):
                source.drag_to(onto.selector, timeout)
            text = f"dragged {described} onto {onto_described}"
            return f"{text}\n{self._after_input(d, before)}" if settle else text

        return self._run(step)

    def type(self, text: str, device: str | None = None, settle: bool = False, sensitive: bool = False, *, target: str | None = None, await_focus: bool = True, timeout: float | None = None, focus_timeout: float | None = None) -> str:
        """SDK tap/focus-wait/type: timeout is per input; focus_timeout bounds its separate wait."""
        timeout = command_timeout(timeout)
        focus_timeout = command_timeout(focus_timeout)
        if focus_timeout is not None and (target is None or not await_focus):
            raise AgentError("focus_timeout requires a target with await_focus", EXIT_USAGE)
        if not await_focus and target is None:
            raise AgentError("await_focus is only configurable with a target", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            before = self._before_input(d, settle)
            if target is None:
                with sending(), self._input(before):
                    d.type_text(text, timeout, sensitive=sensitive)
            else:
                element, _ = self._element(d, target)
                with sending(compound=True), self._input(before):  # tap, focus wait, then type
                    element.type_text(text, timeout, await_focus=await_focus, focus_timeout=focus_timeout, sensitive=sensitive)
            return f"typed {len(text)} characters\n{self._after_input(d, before)}" if settle else f"typed {len(text)} characters"

        return self._run(step)

    def key(self, name: str | None = None, device: str | None = None, settle: bool = False, *, list_keys: bool = False,
            long: bool = False, duration: float | None = None, count: int = 1, interval: float | None = None) -> str:
        """Presses a key: any Android key name (back, home, enter, volume-up, media-play-pause, ...)
        or ``code:N`` for an Android key code, with ``tap``'s names for the press: ``long`` holds
        each press for the device's long-press timeout (the repeat Android reports as a long
        press); ``duration`` seconds holds it that long, repeating as a held key does (implies
        ``long``). ``count`` presses it that often, ``interval`` seconds (default 0.1) from each
        release to the next press. ``list_keys`` prints every name with its code instead, without
        a device; whether a key does anything is up to the device and the app in front."""
        modes = long or duration is not None or count != 1 or interval is not None
        if list_keys:
            if name is not None or settle or modes:
                raise AgentError("key --list takes no key, press option or --settle", EXIT_USAGE)
            return key_listing()
        if name is None:
            raise AgentError("key needs a key name or code:N (`key --list` prints the names)", EXIT_USAGE)
        if isinstance(count, bool) or not isinstance(count, int) or not 1 <= count <= 100:
            raise AgentError("--count must be in 1..100", EXIT_USAGE)
        if interval is not None and count == 1:
            raise AgentError("--interval is the gap between presses: give --count N too", EXIT_USAGE)
        if duration is not None and not 0.001 <= duration <= 30:
            raise AgentError("--duration must be in 1ms..30s", EXIT_USAGE)
        if interval is not None and not 0.04 <= interval <= 1:
            raise AgentError("--interval must be in 40ms..1s", EXIT_USAGE)
        held = duration is not None or long
        # As the server counts it: a long press at its worst case, 1.5 s.
        press = duration if duration is not None else 1.5 if long else 0.0
        if press * count + (interval or 0.1) * (count - 1) > 30:
            raise AgentError("the key sequence must not exceed 30s (a long press counts 1.5s)", EXIT_USAGE)
        done = (f"{'long-pressed' if held else 'pressed'} {name}" + (f" for {format_duration(duration)}" if duration is not None else "")
                + (f" x{count}" if count != 1 else ""))

        try:
            code = parse_key(name)
        except UsageError as error:
            raise AgentError(str(error), EXIT_USAGE) from error

        def step() -> str:
            d = self._device(device)
            gap = 0.1 if interval is None else interval
            before = self._before_input(d, settle)
            with sending():
                if held:
                    d.long_press_key(code, duration=duration, count=count, interval=gap)
                else:
                    d.press_key(code, count=count, interval=gap)
            return f"{done}\n{self._after_input(d, before)}" if settle else done

        return self._run(step)

    def panel(self, name: str, device: str | None = None, settle: bool = False) -> str:
        """Opens the notification shade (``notifications``) or ``quick-settings``; ``key back``
        closes it. Its nodes belong to ``com.android.systemui``."""
        panel = name.strip().lower().replace("_", "-")
        if panel not in PANELS:
            raise AgentError(f"panel must be {' or '.join(PANELS)}, not {name!r}", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            before = self._before_input(d, settle)
            with sending():
                if panel == "quick-settings":
                    d.open_quick_settings()
                else:
                    d.open_notifications()
            return f"opened {panel}\n{self._after_input(d, before)}" if settle else f"opened {panel}"

        return self._run(step)

    def rotate(self, how: str, device: str | None = None, settle: bool = False) -> str:
        """Rotates the display (``portrait``/``landscape`` geometry or an exact ``natural``/``left``/
        ``upside-down``/``right``) and keeps it there, or hands it back to the sensor (``auto``).
        Reports where the display is afterwards: the app may pin its own orientation."""
        how = how.strip().lower().replace("_", "-")
        if how not in ROTATIONS:
            raise AgentError(f"rotate takes {', '.join(ROTATIONS)}, not {how!r}", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            with sending():
                if how == "auto":
                    d.unfreeze_rotation()
                elif how in ("portrait", "landscape"):
                    d.set_orientation(Orientation[how.upper()])
                else:
                    d.set_display_rotation(DisplayRotation[how.upper().replace("-", "_")])
            info = d.info()
            text = (
                f"rotated {how}: display {info.orientation.name.lower()}, "
                f"{info.display_rotation.name.lower().replace('_', '-')} ({info.display_width}x{info.display_height})"
            )
            return f"{text}\n{self._settled_after_input(d)}" if settle else text

        return self._run(step)

    def screen(self, action: str | None = None, device: str | None = None, settle: bool = False, *, as_json: bool = False) -> str:
        """Without ``action``: reports whether the screen is on and the keyguard showing
        (``as_json``: ``screen_on``, ``keyguard_locked``, ``keyguard_secure``). ``on``
        wakes it, ``off`` turns it off, ``unlock`` wakes it and dismisses a keyguard without a
        PIN, pattern or password (a secure one is refused, never unlocked); each then reports
        the state read back."""
        action = _device_action("screen", action, SCREEN_ACTIONS, settle, as_json)

        def step() -> str:
            d = self._device(device)
            if action in ("on", "unlock"):
                with sending():
                    d.wake()
            if action == "off":
                with sending():
                    d.sleep()
            if action == "unlock":
                with sending():
                    d.dismiss_keyguard()
            info = d.info()
            if as_json:
                return json_text({"screen_on": info.screen_on, "keyguard_locked": info.keyguard_locked, "keyguard_secure": info.keyguard_secure})
            keyguard = "not showing"
            if info.keyguard_locked:
                keyguard = "showing (secure: needs the PIN, pattern or password)" if info.keyguard_secure else "showing"
            text = f"screen {'on' if info.screen_on else 'off'}, keyguard {keyguard}"
            return f"{text}\n{self._settled_after_input(d)}" if settle else text

        return self._run(step)

    def keyboard(self, action: str | None = None, device: str | None = None, settle: bool = False, *, as_json: bool = False) -> str:
        """Without ``action``: reports whether a soft keyboard is on screen (``as_json``:
        ``{"shown": bool}``). ``hide`` hides it
        (one Back key, sent only when a keyboard shows) and reports the state read back once the
        keyboard's window has gone, waiting up to ``KEYBOARD_GONE_SECONDS``: right after the key
        it is still on screen while it animates out, and a second hide would send Back to the app."""
        action = _device_action("keyboard", action, KEYBOARD_ACTIONS, settle, as_json)

        def step() -> str:
            d = self._device(device)
            before = self._before_input(d, settle)
            if action == "hide":
                with sending():
                    d.hide_keyboard()
                deadline = time.monotonic() + KEYBOARD_GONE_SECONDS
                while d.keyboard_shown():
                    if time.monotonic() >= deadline:
                        text = (f"keyboard still shown {format_duration(KEYBOARD_GONE_SECONDS)} after Back; "
                                "read it again (keyboard) before hiding again, which would send Back to the app")
                        return f"{text}\n{self._after_input(d, before)}" if settle else text
                    time.sleep(0.1)
                text = "keyboard hidden"
            elif as_json:
                return json_text({"shown": d.keyboard_shown()})
            else:
                text = f"keyboard {'shown' if d.keyboard_shown() else 'hidden'}"
            return f"{text}\n{self._after_input(d, before)}" if settle else text

        return self._run(step)

    def condition(self, name: str | None = None, value: str | None = None, device: str | None = None, *, as_json: bool = False) -> str:
        """Without ``name``: reports every device condition. With ``name`` (animations on|off,
        dark-mode on|off, font-scale 0.5..2.0, density DPI|reset, airplane-mode / wifi /
        mobile-data on|off, locale TAGS: the device languages as comma-separated BCP-47 tags,
        stay-awake on|off: the screen stays on while plugged in, ime-with-hard-keyboard on|off: the soft
        keyboard shows while a hardware keyboard is connected, high-contrast-text /
        color-inversion / bold-text on|off: accessibility display, bold text API 31+) and
        ``value``: changes it until release, which restores what the device had. Reports the value
        read back. A read prints one ``name value`` line each; ``as_json`` gives an object keyed by
        name, switches as booleans, ``font-scale`` a number, ``density`` the dpi and ``locale`` a
        list of tags."""
        if name is not None:
            name = name.strip().lower().replace("_", "-")
            if name not in CONDITIONS:
                raise AgentError(f"condition takes {', '.join(CONDITIONS)}, not {name!r}", EXIT_USAGE)
        change = None if value is None else _condition_change(name or "", value.strip())
        if as_json and change is not None:
            raise AgentError("--json goes with a read, not a change", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            if change is not None:
                with sending():
                    change(d)
            info = d.info()
            names = CONDITIONS if name is None else (name,)
            if as_json:
                return json_text({key: getattr(info, CONDITION_FIELDS[key]) for key in names})
            shown = {key: _condition_text(key, getattr(info, CONDITION_FIELDS[key])) for key in names}
            if name is None:
                return "\n".join(f"{key} {shown[key]}" for key in CONDITIONS)
            return f"{name} {shown[name]}" + (" (restored on release)" if change is not None else "")

        return self._run(step)

    def scan_wifi(self, device: str | None = None, *, wait_timeout: float | None = None) -> str:
        def step() -> str:
            attached = self._device(device)
            output = attached.scan_wifi() if wait_timeout is None else attached.scan_wifi(wait=True, timeout=wait_timeout)
            return "Wi-Fi scan requested" if output is None else output

        return self._run(step)

    def avds(self, *, as_json: bool = False) -> str:
        def step() -> str:
            names = self.client.list_avds()
            return json_text(names) if as_json else "\n".join(names) or "(no AVDs)"
        return self._run(step)

    def emulator_start(
        self, avd: str, port: int, *, launch_id: str | None = None, headless: bool = False, no_snapshot: bool = False,
    ) -> str:
        launch = launch_id or str(uuid.uuid4())  # made here, so that it is known when the answer is lost
        asked = False

        def step() -> str:
            nonlocal asked
            with self.client.connect(f"{self.session}-emulator") as connection:
                asked = True
                return json_text(connection.start_emulator(avd, port, launch_id=launch, headless=headless, no_snapshot=no_snapshot))

        try:
            return self._run(step)
        except AgentError as error:
            if asked and error.exit_code == EXIT_NO_DAEMON:
                raise AgentError(f"{error}\nthe emulator may have started: `emulator-wait {launch}` or `emulator-stop {launch}`", EXIT_NO_DAEMON) from error
            raise

    def emulator_wait(self, launch_id: str, *, timeout: float = 120) -> str:
        def step() -> str:
            with self.client.connect(f"{self.session}-emulator") as connection:
                return connection.wait_emulator_ready(launch_id, timeout=timeout)
        return self._run(step)

    def emulator_stop(self, launch_id: str) -> str:
        def step() -> str:
            with self.client.connect(f"{self.session}-emulator") as connection:
                connection.stop_emulator(launch_id)
            return "emulator stopped"
        return self._run(step)

    def emulator_network(
        self, device: str | None = None, *, upload_bps: int | None = None, download_bps: int | None = None,
        min_ms: int | None = None, max_ms: int | None = None,
    ) -> str:
        def step() -> str:
            speed = upload_bps is not None or download_bps is not None
            latency = min_ms is not None or max_ms is not None
            if speed and latency:
                raise UsageError("set speed and latency in separate calls")
            attached = self._device(device)
            if speed:
                if upload_bps is None or download_bps is None:
                    raise UsageError("supply both upload_bps and download_bps")
                with sending():
                    result = attached.set_emulator_network_speed(upload_bps, download_bps)
            elif latency:
                if min_ms is None or max_ms is None:
                    raise UsageError("supply both min_ms and max_ms")
                with sending():
                    result = attached.set_emulator_network_latency(min_ms, max_ms)
            else:
                result = attached.get_emulator_network()
            return json_text(result)
        return self._run(step)

    def emulator_camera(
        self, slot: str, device: str | None = None, *, png: bytes | None = None, default_baseline: bool = False,
    ) -> str:
        def step() -> str:
            attached = self._device(device)
            from tap_e2e import EmulatorPosterSlot

            poster = EmulatorPosterSlot(slot.upper())
            if png is None:
                if default_baseline:
                    raise UsageError("default_baseline applies to setting a PNG")
                with sending():
                    attached.clear_emulator_camera_image(poster)
                return f"cleared {slot} camera poster"
            if not default_baseline:
                raise UsageError("confirm the poster's default baseline before setting a PNG")
            with sending():
                attached.set_emulator_camera_image(poster, png, default_baseline=True)
            return f"set {slot} camera poster"
        return self._run(step)

    def emulator_action(self, action: str, device: str | None = None, **fields: Any) -> str:
        def step() -> str:
            attached = self._device(device)
            from tap_e2e import EmulatorAction

            try:
                kind = EmulatorAction(action.upper().replace("-", "_"))
            except ValueError:
                raise UsageError("unknown emulator action. Choose " + ", ".join(item.value for item in EmulatorAction)) from None
            with sending():
                return attached.emulator_action(kind, **fields) or "emulator command accepted"
        return self._run(step)

    def wifi_networks(self, device: str | None = None, *, saved: bool = False) -> str:
        return self._run(lambda: self._device(device).list_wifi_networks(saved=saved))

    def connect_wifi(
        self, ssid: str, device: str | None = None, *, security: str | None = None,
        password: str | None = None, timeout: float = 30.0,
    ) -> str:
        def step() -> str:
            d = self._device(device)
            try:
                with sending():
                    d.connect_wifi(ssid, security=security, password=password, timeout=timeout)
            except ValueError as error:
                raise UsageError(str(error)) from error
            return f"connected to Wi-Fi {ssid!r}"

        return self._run(step)

    def location(
        self,
        latitude: float,
        longitude: float,
        accuracy: float | None = None,
        device: str | None = None,
        altitude: float | None = None,
    ) -> str:
        """Mocks the device location at ``latitude``, ``longitude`` (``accuracy`` and ``altitude``
        in meters) until release, which ends the mock and restores the device's location setting."""
        if not -90 <= latitude <= 90 or not -180 <= longitude <= 180:
            raise AgentError(f"location takes a latitude -90..90 and a longitude -180..180, not {latitude}, {longitude}", EXIT_USAGE)
        if accuracy is not None and not accuracy > 0:
            raise AgentError(f"accuracy must be a positive number of meters, not {accuracy}", EXIT_USAGE)
        if altitude is not None and not math.isfinite(altitude):
            raise AgentError(f"altitude must be a finite number of meters, not {altitude}", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            with sending():
                d.set_location(latitude, longitude, accuracy_m=accuracy, altitude_m=altitude)
            shown = (
                f"{latitude:g}, {longitude:g}"
                + (f" ±{accuracy:g} m" if accuracy is not None else "")
                + (f", {altitude:g} m up" if altitude is not None else "")
            )
            return f"location mocked at {shown} (ends on release)"

        return self._run(step)

    def activity(self, device: str | None = None, *, as_json: bool = False) -> str:
        """The activity on top of the screen (package/class), or that none is resumed (the
        keyguard is showing, or one is starting). Changes nothing. ``as_json``: ``package_name``
        and ``class_name``, or null when none is resumed."""

        def step() -> str:
            top = self._device(device).foreground_activity()
            if as_json:
                return json_text(top)
            return "no activity is resumed" if top is None else f"{top.package_name}/{top.class_name}"

        return self._run(step)

    def push(self, local: str | os.PathLike[str], device_path: str, device: str | None = None) -> str:
        """Copies the local file ``local`` to ``device_path`` on the device until release (its
        directory must exist; a file already there that Tap did not push is refused)."""
        source = pathlib.Path(local)
        if not source.is_file():
            raise AgentError(f"{source} is not a file", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            with sending():
                d.push_file(device_path, source)
            return f"pushed {source.stat().st_size} bytes to {device_path} (removed on release)"

        return self._run(step)

    def pull(self, device_path: str, out: str | os.PathLike[str] | None = None, device: str | None = None) -> str:
        """Copies the device file ``device_path`` to ``out`` (default ``.tap/agent/<name>``) and
        returns that path."""

        def step() -> str:
            d = self._device(device)
            name = device_path.rstrip("/").rsplit("/", 1)[-1] or "pulled"
            target = pathlib.Path(out) if out else self.out_dir / f"{d.serial}-{_stamp()}-{name}"
            target.parent.mkdir(parents=True, exist_ok=True)
            d.pull_file(device_path, target)
            return str(target)

        return self._run(step)

    def media(self, local: str | os.PathLike[str], name: str | None = None, device: str | None = None) -> str:
        """Adds the local photo or video ``local`` to the device's gallery (as ``name``, default
        its own name) until release, and returns its device path."""
        source = pathlib.Path(local)
        if not source.is_file():
            raise AgentError(f"{source} is not a file", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            with sending():
                path = d.add_media(source, name)
            return f"added {path} to the gallery (removed on release)"

        return self._run(step)

    def microphone(self, action: str, local: str | os.PathLike[str] | None = None, preset: str = "mic", device: str | None = None) -> str:
        """``start``: the server plays the local 16-bit PCM WAV ``local`` (any length) to apps as
        if it reached the device microphone (experimental, Android 13+, or 10+ with
        ``adb root``); an app recording with ``preset`` hears it. Returns once apps hear it, so the
        next steps run while it plays. ``status``: how far it is. ``stop``: ends it now."""
        if action not in ("start", "stop", "status"):
            raise AgentError("mic action must be start, stop or status", EXIT_USAGE)
        if (action == "start") != (local is not None):
            raise AgentError("start takes a WAV file; stop and status take none", EXIT_USAGE)
        source = None if local is None else _wav(local)
        if preset not in MICROPHONE_PRESETS:
            raise AgentError(f"unknown preset {preset!r}; one of {', '.join(MICROPHONE_PRESETS)}", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            if action == "status":
                return _microphone_text(d.microphone_status())
            if source is None:
                with sending():
                    return _microphone_text(d.stop_microphone())
            try:
                with sending():
                    status = d.start_microphone(source, preset)
            except ValueError as error:  # the file changed after the check
                raise AgentError(f"{source}: {error}", EXIT_USAGE) from None
            return f"playing {status.total:.2f}s into the microphone ({preset} preset); `mic status` follows it, `mic stop` ends it"

        return self._run(step)

    def play_microphone(self, local: str | os.PathLike[str], preset: str = "mic", device: str | None = None) -> str:
        """``microphone("start")``, then waits until all of it played (real time). Other steps of
        the session can run meanwhile; interrupting it stops the sound."""
        self.microphone("start", local, preset, device)

        def follow() -> str:
            d = self._device(device)
            try:
                status = d.microphone_status()
                started = status.started_monotonic_ns
                while status.playing and status.started_monotonic_ns == started:
                    time.sleep(min(max(status.total - status.played, 0.05), 0.5))
                    status = d.microphone_status()
                replaced = status.started_monotonic_ns != started
            except BaseException:
                with contextlib.suppress(Exception):
                    d.stop_microphone()
                raise
            if replaced:
                raise AgentError(f"another injection replaced {local} before it was played out")
            if status.state.name == "FAILED":
                raise AgentError(_microphone_text(status))
            return _microphone_text(status)

        return self._run(follow)

    def listen(self, action: str | None = None, *, seconds: float | None = None, source: str | None = None, device: str | None = None, out: str | os.PathLike[str] | None = None) -> str:
        """Records what the device plays, or its microphone, and says how loud it was: for
        ``seconds``, or from ``start`` until ``stop`` with other steps in between. ``start`` returns
        once the capture runs, so nothing after it is missed. Runs alongside a recording and
        ``mic``; the ``mic`` source hears audio injected with the mic preset."""
        if action not in (None, "start", "stop"):
            raise AgentError("listen action must be start or stop, or none with a duration", EXIT_USAGE)
        if source is not None and source not in AUDIO_SOURCES:
            raise AgentError(f"source must be one of {', '.join(AUDIO_SOURCES)}", EXIT_USAGE)
        if (action is None) != (seconds is not None):
            raise AgentError("give a duration, or start and later stop", EXIT_USAGE)
        if action == "stop" and source is not None:
            raise AgentError("the source is chosen at start", EXIT_USAGE)
        if action == "start" and out is not None:
            raise AgentError("the output is chosen at stop", EXIT_USAGE)
        if seconds is not None:
            _seconds(seconds, MAX_LISTEN_SECONDS)
        if out is not None and os.path.lexists(out):
            raise AgentError("local output already exists; choose a new path", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            if action == "stop":
                saved, info = self._stop_recording(d, LISTENING, out)
                return f"saved what was heard to {saved}{_sound(info)}"
            name = LISTENING if seconds is None else f"{LISTENING}-{uuid.uuid4().hex[:8]}"
            chosen = self._start_recording(d, video=False, audio=source or "auto", seconds=seconds, name=name)
            if seconds is None:
                return f"listening{_capturing(chosen)}; `listen stop` ends it and saves what was heard"
            try:
                time.sleep(seconds)
            finally:  # also when interrupted: the recording must not go on
                saved, info = self._stop_recording(d, name, out)
            return f"heard {seconds:g}s of {chosen} audio, saved to {saved}{_sound(info)}"

        return self._run(step)

    def clipboard(self, text: str | None = None, device: str | None = None, *, as_json: bool = False) -> str:
        """Without ``text``: prints the device clipboard (``as_json``: as a JSON string, so an
        empty clipboard and trailing whitespace show). With it: puts it on the clipboard."""
        if as_json and text is not None:
            raise AgentError("--json goes with a read, not with text to set", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            if text is None:
                return json_text(d.clipboard()) if as_json else d.clipboard()
            with sending():
                d.set_clipboard(text)
            return f"clipboard set ({len(text)} characters)"

        return self._run(step)

    def toast(
        self,
        text: str | None = None,
        device: str | None = None,
        mode: str | None = None,
        ignore_case: bool = False,
        package: str | None = None,
        timeout: float | None = None,
        *, wait: bool = False, after: str | None = None, as_json: bool = False,
    ) -> str:
        """Reads the retained toast observations immediately, oldest first, of any app (only
        ``package``'s when given) whose text contains ``text``, ignoring case (the rule
        ``watch --text`` and ``--expect toast:TEXT`` use), or matches it under ``mode`` (an SDK
        match mode, case-sensitive unless ``ignore_case``);
        ``after`` is the opaque cursor a previous read printed (``next: --after CURSOR``; JSON
        ``next``), read without consuming anything. History is not current UI state.
        With ``wait``: waits instead for a matching toast shown in the last 3.5 s or arriving
        within ``timeout`` (default ``DEFAULT_WAIT``)."""
        timeout = command_timeout(timeout)
        if timeout is not None and not wait:
            raise AgentError("toast --timeout goes with --wait", EXIT_USAGE)
        timeout = DEFAULT_WAIT if timeout is None else timeout
        if text is None and (mode is not None or ignore_case):
            raise AgentError("toast --mode and --ignore-case need a text", EXIT_USAGE)
        # Without a mode: part of the text, any case.
        match_mode, any_case = (MatchMode.CONTAINS, True) if mode is None else (parse_mode(mode), ignore_case)
        if wait and (after is not None or as_json):
            raise AgentError("--after and --json read toast history; --wait takes neither", EXIT_USAGE)
        stream, after_seq = _toast_cursor(after)
        matches = None if text is None or wait else _text_filter(text, match_mode, any_case)

        def step() -> str:
            d = self._device(device)
            if not wait:
                page = d.toast_history(after_seq, stream_id=stream)
                kept = tuple(e for e in page.events if (package is None or e.toast.package_name == package)
                             and (matches is None or matches(e.toast.text)))
                page = replace(page, events=kept)
                if as_json:
                    return json_text(dict(json_value(page), next=_toast_next(page)))
                return _toast_history_text(page)
            seen = d.await_toast(text, match_mode, ignore_case=any_case, package_name=package, timeout=timeout)
            return f"toast {seen.text!r} from {seen.package_name}"

        return self._run(step)

    # --- device events ----------------------------------------------------------------------------

    def observing_events(
        self,
        step: Callable[[], str],
        *,
        device: str | None = None,
        events: Sequence[str] = (),
        expect: Sequence[str] = (),
        timeout: float | None = None,
    ) -> str:
        """Runs one step while listening for device events, then appends an ``events:`` block
        with what was observed: the kinds in ``events`` (names or comma lists: ``toast,window``)
        and those the ``expect`` specs name (``KIND`` or ``KIND:TEXT``, TEXT a case-insensitive
        part of the event). Listening starts before the step, without guaranteeing complete
        capture or causality, and goes on ``GRACE_SECONDS`` after it, or with ``expect`` until every expectation was
        met or ``timeout`` seconds (default the wait timeout) passed: then the step fails, its
        output saying what did happen. A step that fails is reported as it is. The CLI and the
        MCP server wrap supported input steps in this when either option is given."""
        if not events and not expect:
            return step()
        wait = command_timeout(DEFAULT_WAIT if timeout is None else timeout)
        assert wait is not None

        def start() -> tuple[device_events.Observation, list[device_events.Expectation]]:
            classes = device_events.kinds(events)
            expectations = [device_events.Expectation.parse(spec) for spec in expect]
            classes += [x.kind for x in expectations if x.kind not in classes]
            return device_events.Observation(self._device(device), classes), expectations

        observation, expectations = self._run(start)
        try:
            result = step()
            if expectations:
                unmet = observation.wait(expectations, wait)
            else:
                unmet = []
                time.sleep(device_events.GRACE_SECONDS)
        finally:
            observation.close()
        report = device_events.block(observation.snapshot(), expectations, observation.lost())
        output = f"{result}\n{report}" if result else report
        if unmet:
            missing = ", ".join(str(x) for x in unmet)
            raise AgentError(f"{output}\nexpected event did not happen within {format_duration(wait)}: {missing}")
        return output

    def watch_first(
        self,
        kinds: str | Sequence[str],
        text: str | None = None,
        device: str | None = None,
        package: str | None = None,
        timeout: float = DEFAULT_WAIT,
    ) -> str:
        """``watch --until-first``: waits up to ``timeout`` for the first event of one kind
        (``toast``, ``window``, ``content``, ``click``, ``scroll``, ``text``) from now on, whose
        subject contains ``text`` (ignoring case) when given, from ``package`` only when given,
        and prints it. Only events after the call count: for what an input causes, use
        ``--expect`` on it."""
        command_timeout(timeout)
        names = [name.strip() for part in ([kinds] if isinstance(kinds, str) else kinds) for name in part.split(",") if name.strip()]
        if len(names) != 1:
            raise AgentError(f"--until-first waits for one event kind, not {len(names)}", EXIT_USAGE)
        kind = names[0]

        def step() -> str:
            expectation = device_events.Expectation(device_events.kind(kind), text or None)
            event = self._device(device).events.wait_for(expectation.kind, where=expectation.matches, package=package, timeout=timeout)
            return device_events.line(event)

        return self._run(step)

    def watch(
        self,
        kinds: Sequence[str],
        device: str | None = None,
        package: str | None = None,
        duration: float | None = None,
        as_json: bool = False,
    ) -> Iterator[str]:
        """Yields one line per device event of ``kinds`` as it happens (a JSON object per line
        with ``as_json``), for ``duration`` seconds or, without one, until the device is detached
        or the caller stops iterating. Read-only: other steps run meanwhile, from this session
        or another process. A last line says why it ended when that was not ``duration``."""
        if duration is not None and duration <= 0:
            raise AgentError("watch duration must be positive", EXIT_USAGE)
        arrived: queue.Queue[device_events.DeviceEvent] = queue.Queue()

        def start() -> list:
            classes = device_events.kinds(kinds)
            if not classes:
                raise UsageError(f"name at least one event kind: {', '.join(device_events.KIND_NAMES)}")
            d = self._device(device)
            registrations = []
            try:
                for cls in classes:
                    registrations.append(d.events.register(cls, arrived.put, package=package))
            except BaseException:
                for registration in registrations:
                    registration.close()
                raise
            return registrations

        registrations = self._run(start)
        deadline = None if duration is None else time.monotonic() + duration
        try:
            while True:
                remaining = None if deadline is None else deadline - time.monotonic()
                if remaining is not None and remaining <= 0:
                    return
                try:
                    event = arrived.get(timeout=0.2 if remaining is None else min(remaining, 0.2))
                except queue.Empty:
                    ended = [r for r in registrations if not r.active]
                    if ended:
                        errors = [str(r.error) for r in ended if r.error is not None]
                        yield f"(watch ended: {errors[0]})" if errors else "(watch ended: the device was detached)"
                        return
                    continue
                yield json.dumps(device_events.json_event(event), ensure_ascii=False) if as_json else device_events.line(event)
        finally:
            for registration in registrations:
                registration.close()

    def notification(
        self,
        action: str | None = None,
        title: str | None = None,
        text: str | None = None,
        device: str | None = None,
        mode: str | None = None,
        ignore_case: bool = False,
        package: str | None = None,
        button: str | None = None,
        timeout: float = DEFAULT_WAIT,
        settle: bool = False,
        *, wait: bool = False, as_json: bool = False,
    ) -> str:
        """The device's notifications, read as data (the shade stays closed). Without ``action``:
        every active one, newest first; with ``wait``: wait until one matches and print it.
        ``open``: open the one that matches as a tap does (or press its ``button``); ``dismiss``:
        swipe it away. ``title`` / ``text`` match under ``mode`` (an SDK match
        mode, exact by default), in any case with ``ignore_case``; ``package`` narrows to one app. Notification access is given to the driver for the
        session. ``as_json`` (reads only): the SDK notifications, or the one waited for."""
        command_timeout(timeout)
        action = action or None
        if action is not None and action not in NOTIFICATION_ACTIONS:
            raise AgentError(f"notification takes {' or '.join(NOTIFICATION_ACTIONS)}, or nothing to read, not {action!r}", EXIT_USAGE)
        if wait and action is not None:
            raise AgentError(f"--wait reads; it does not go with {action}", EXIT_USAGE)
        if as_json and action is not None:
            raise AgentError(f"--json goes with a read, not {action}", EXIT_USAGE)
        if settle and action is None:
            raise AgentError("--settle goes with open or dismiss, not a read", EXIT_USAGE)
        if (mode is not None or ignore_case) and title is None and text is None:
            raise AgentError("notification --mode and --ignore-case need a title or text", EXIT_USAGE)
        if button is not None and action != "open":
            raise AgentError("--button is for notification open", EXIT_USAGE)
        match_mode = MatchMode.EXACT if mode is None else parse_mode(mode)

        def step() -> str:
            d = self._device(device)
            if action is None and not wait:
                shown = d.notifications(timeout=timeout)
                if package is not None:
                    shown = [n for n in shown if n.package_name == package]
                if as_json:
                    return json_text(shown)
                return "\n".join(_notification_line(n) for n in shown) or "no notifications"
            if action is None:
                found = d.await_notification(title, text, match_mode, ignore_case=ignore_case, package_name=package, timeout=timeout)
                return json_text(found) if as_json else _notification_line(found)
            if action == "open":
                with sending():
                    d.open_notification(
                        title, text, match_mode, ignore_case=ignore_case, package_name=package, action=button, timeout=timeout
                    )
                done = f"pressed {button!r} on the notification" if button else "opened the notification"
            else:
                with sending():
                    d.dismiss_notification(title, text, match_mode, ignore_case=ignore_case, package_name=package, timeout=timeout)
                done = "dismissed the notification"
            return f"{done}\n{self._settled_after_input(d)}" if settle else done

        return self._run(step)

    def permission(
        self,
        choice: str | None = None,
        device: str | None = None,
        timeout: float = DEFAULT_WAIT,
        settle: bool = False,
        accuracy: str | None = None,
        *, as_json: bool = False,
    ) -> str:
        """Without ``choice``: waits for a runtime-permission dialog and lists the buttons it
        offers (``as_json``: ``package_name``, ``choices`` and ``accuracies``). With one (``allow``, ``allow-foreground-only``, ``deny``, ...): presses it, after
        picking ``accuracy`` (precise or approximate) on a location dialog that offers it."""
        command_timeout(timeout)
        if as_json and choice is not None:
            raise AgentError("--json goes with the list, not a choice to press", EXIT_USAGE)
        chosen = None
        if choice is not None:
            name = choice.strip().upper().replace("-", "_")
            if name not in PermissionChoice.__members__:
                raise AgentError(f"permission takes {', '.join(PERMISSION_CHOICES)}, not {choice!r}", EXIT_USAGE)
            chosen = PermissionChoice[name]
        picked = None
        if accuracy is not None:
            if chosen is None:
                raise AgentError("permission --accuracy needs a choice to press", EXIT_USAGE)
            if accuracy.strip().upper() not in LocationAccuracy.__members__:
                raise AgentError(f"accuracy must be {' or '.join(ACCURACIES)}, not {accuracy!r}", EXIT_USAGE)
            picked = LocationAccuracy[accuracy.strip().upper()]

        def step() -> str:
            d = self._device(device)
            if chosen is None:
                prompt = d.await_permission_prompt(timeout)
                if as_json:
                    return json_text({
                        "package_name": prompt.package_name,
                        "choices": [c.name.lower().replace("_", "-") for c in prompt.choices],
                        "accuracies": [a.name.lower() for a in prompt.accuracies],
                    })
                offered = ", ".join(c.name.lower().replace("_", "-") for c in prompt.choices)
                text = f"permission dialog ({prompt.package_name}) offers: {offered}"
                if prompt.accuracies:
                    text += f"; accuracy: {', '.join(a.name.lower() for a in prompt.accuracies)}"
                return text
            before = self._before_input(d, settle)
            with sending():
                d.choose_permission(chosen, picked, timeout=timeout)
            text = f"pressed {choice}" + (f" ({picked.name.lower()})" if picked else "")
            return f"{text}\n{self._after_input(d, before)}" if settle else text

        return self._run(step)

    def wait(
        self, target: str, device: str | None = None, state: str = "visible", timeout: float = DEFAULT_WAIT, *,
        value: str | int | None = None, until: str | None = None, stable_for: float | None = None, settle: bool = False,
    ) -> str:
        """Wait for visibility, uniqueness, state, text or count using SDK waits (no input). With
        ``until`` (a condition in the target grammar, such as ``enabled=true,text=Pay``), wait until
        the one node the target picks satisfies it: ``ElementWait.until``, polled on the device.
        ``settle`` adds what changed on the screen since it was last printed."""
        command_timeout(timeout)
        if stable_for is not None and not 0.001 <= stable_for <= timeout:
            raise AgentError("stable duration must be at least 1 ms and fit within the wait timeout", EXIT_USAGE)

        def held(d: Device, text: str) -> str:
            return self._with_changes(d, text, settle, "the wait succeeded: use snapshot, do not repeat it")

        def wait_for(element):
            wait = element.wait(timeout)
            return wait.stable_for(stable_for) if stable_for is not None else wait

        if until is not None:
            if state != "visible" or value is not None:
                raise AgentError("wait --until takes no --state or --value", EXIT_USAGE)
            try:
                condition = parse_condition(until)
            except UsageError as error:
                raise AgentError(f"--until: {error}", EXIT_USAGE) from error

            def satisfied() -> str:
                d = self._device(device)
                element, described = self._element(d, target)
                wait_for(element).until(condition)
                return held(d, f"{described} satisfies {until}")

            return self._run(satisfied)
        if state not in WAIT_STATES:
            raise AgentError(f"state must be one of {', '.join(WAIT_STATES)}", EXIT_USAGE)
        if state in ("text", "text-contains") and not isinstance(value, str):
            raise AgentError(f"wait {state} needs a string value", EXIT_USAGE)
        count_value: int | None = None
        if state == "count":
            try:
                count_value = parse_int32(value, "wait count value")
                if not 0 <= count_value <= 1000:
                    raise UsageError("wait count value must be in 0..1000")
            except UsageError as error:
                raise AgentError(str(error), EXIT_USAGE) from error
        elif state not in ("text", "text-contains") and value is not None:
            raise AgentError(f"wait {state} does not take a value", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            element, described = self._element(d, target)
            waiting = wait_for(element)
            if state == "count":
                assert count_value is not None
                waiting.count(count_value)
            elif state == "text":
                waiting.text_equals(str(value))
            elif state == "text-contains":
                waiting.text_contains(str(value))
            else:
                getattr(waiting, state)()
            label = 'exactly one node' if state == 'one' else state
            return held(d, f"{described} is {label}" + (f" {value!r}" if value is not None else ""))

        return self._run(step)

    def app_data(
        self, action: str, package: str, path: str = "", local: str | None = None,
        device: str | None = None, *, overwrite: bool = False,
    ) -> str:
        """Debuggable-app private data: capabilities, list [PATH], read PATH LOCAL,
        write PATH LOCAL, delete PATH, export-db NAME DIRECTORY, import-db NAME DIRECTORY.
        Paths are relative private paths; database names are basenames. Except capabilities,
        requires a stopped app: stop/relaunch explicitly. Never prints contents. Downloads
        create owner-only files and refuse existing outputs; exports require a new directory.
        Overwrite is explicit for remote write/import only. Bundles keep WAL/journal, not SHM.
        After interrupted import, repair/clear data before launch; never retry blindly."""
        if action not in APP_DATA_ACTIONS:
            raise AgentError("unknown app-data action", EXIT_USAGE)
        transfers = ("read", "write", "export-db", "import-db")
        if action != "capabilities" and action != "list" and not path:
            raise AgentError(f"app-data {action} needs a private path or database name", EXIT_USAGE)
        if (action in transfers) != (local is not None):
            raise AgentError(f"app-data {action}: local path {'required' if action in transfers else 'not accepted'}", EXIT_USAGE)
        if action == "capabilities" and path:
            raise AgentError("app-data capabilities takes no path", EXIT_USAGE)
        if overwrite and action not in ("write", "import-db"):
            raise AgentError("--overwrite is only for remote write/import-db", EXIT_USAGE)
        if action in ("export-db", "import-db") and (
            pathlib.PurePosixPath(path).name != path or path in (".", "..") or "\\" in path
            or path.endswith(("-wal", "-journal", "-shm"))
        ):
            raise AgentError("database name must be a basename, not a path or sidecar", EXIT_USAGE)

        def load(source: pathlib.Path, limit: int = 64 * 1024 * 1024) -> bytes:
            with source.open("rb") as stream:
                data = stream.read(limit + 1)
            if len(data) > limit:
                raise AgentError("private-data transfer exceeds 64 MiB", EXIT_USAGE)
            return data

        def save(destination: pathlib.Path, data: bytes) -> None:
            destination.parent.mkdir(parents=True, exist_ok=True)
            fd = os.open(destination, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            with os.fdopen(fd, "wb") as stream:
                stream.write(data)

        def step() -> str:
            data = self._device(device).app(package).data
            if action == "capabilities":
                access = data.capabilities()
                return "private data available (run-as)" if access.available else f"private data unavailable: {access.reason}"
            if action == "list":
                return "\n".join(f"{'link' if e.is_symlink else 'dir' if e.is_directory else 'file'} {e.size_bytes} {json.dumps(e.name, ensure_ascii=False)}" for e in data.list(path)) or "(empty)"
            if action == "delete":
                with sending():
                    data.delete(path)
                return "deleted private file"
            target = pathlib.Path(local or "")
            if action == "read":
                if target.exists():
                    raise AgentError("local output already exists; choose a new path", EXIT_USAGE)
                save(target, data.read(path))
                return f"saved private file to {target}"
            if action == "write":
                payload = load(target)
                with sending():
                    data.write(path, payload, overwrite=overwrite)
                return "wrote private file"
            if action == "export-db":
                if target.exists():
                    raise AgentError("database export needs a new local directory", EXIT_USAGE)
                bundle = data.export_database(path)
                target.mkdir(mode=0o700, parents=True)
                for suffix, contents in (("", bundle.database), ("-wal", bundle.wal), ("-journal", bundle.journal)):
                    if contents is not None:
                        save(target / (path + suffix), contents)
                return f"saved database bundle to {target} (keep database and sidecars together)"
            base = load(target / path)
            remaining = 64 * 1024 * 1024 - len(base)
            sidecars: list[bytes | None] = []
            for suffix in ("-wal", "-journal"):
                source = target / (path + suffix)
                contents = load(source, remaining) if source.exists() else None
                if contents is not None:
                    remaining -= len(contents)
                sidecars.append(contents)
            with sending():
                data.import_database(DatabaseBundle(path, base, *sidecars), overwrite=overwrite)
            return "imported database bundle; app remains stopped"

        return self._run(step)

    def app(
        self,
        action: str,
        package: str,
        argument: str | None = None,
        device: str | None = None,
        any_app: bool = False,
        extras: Sequence[str] = (),
        *, timeout: float | None = None, as_json: bool = False, settle: bool = False,
    ) -> str:
        """App lifecycle for ``package``: launch [activity], cold-launch
        [activity] (both with ``extras`` on the intent, ``KEY[:TYPE]=VALUE``), foreground, background, open-link URI (``any_app``: any app may handle it),
        stop, clear, install APK, uninstall, grant PERMISSION, revoke PERMISSION, granted PERMISSION, running,
        locale [TAGS] (prints the app's languages; comma-separated BCP-47 tags set them, ``system``
        makes the app follow the system again; API 33+, restored on release), installed, process,
        launch-times (Android's logged Displayed / Fully drawn times; ``timeout`` waits that long
        for a Fully drawn line). The reads print a sentence; ``as_json`` prints the value instead. ``settle`` (launch,
        cold-launch, foreground, open-link) then waits for the screen and prints what changed."""
        if action not in APP_ACTIONS:
            raise AgentError(f"unknown app action {action!r} (known: {', '.join(APP_ACTIONS)})", EXIT_USAGE)
        if settle and action not in APP_SETTLES:
            raise AgentError(f"--settle goes with app {', '.join(APP_SETTLES)}, not {action}", EXIT_USAGE)
        needs = {"install": "APK path", "grant": "permission", "revoke": "permission", "granted": "permission", "open-link": "URI"}
        if action in needs and not argument:
            raise AgentError(f"app {action} needs an argument ({needs[action]})", EXIT_USAGE)
        if extras and action not in ("launch", "cold-launch"):
            raise AgentError(f"extras go with launch and cold-launch, not {action}", EXIT_USAGE)
        timeout = command_timeout(timeout)
        timed = {"launch", "cold-launch", "foreground", "open-link", "stop", "clear", "install", "process", "visible", "launch-times"}
        if timeout is not None and action not in timed:
            raise AgentError(f"app {action} uses the SDK's fixed/default budget, not --timeout", EXIT_USAGE)
        if any_app and action != "open-link":
            raise AgentError("--any-app is only for open-link", EXIT_USAGE)
        if as_json and action not in APP_READS:
            raise AgentError(f"--json goes with the reads ({', '.join(APP_READS)}), not {action}", EXIT_USAGE)
        if action in ("installed", "process", "visible", "launch-times") and argument is not None:
            raise AgentError(f"app {action} takes no argument", EXIT_USAGE)
        intent = parse_extras(extras)

        def step() -> str:
            d = self._device(device)
            done = lifecycle(d.app(package))
            return f"{done}\n{self._settled_after_input(d)}" if settle else done

        def lifecycle(app: App) -> str:
            name = app.package_name
            if action == "installed":
                installed = app.is_installed()
                return json_text(installed) if as_json else f"{name} is {'installed' if installed else 'not installed'}"
            if action == "process":
                process = app.process(timeout)
                return json_text(process) if as_json else f"{name} pid {process.pid} (start {process.start_token})"
            if action == "visible":
                app.await_visible(timeout)
                return f"{name} is visible"
            if action == "launch-times":
                reports = app.launch_reports(await_fully_drawn=timeout or 0)
                if as_json:
                    return json_text(reports)
                if not reports:
                    return f"Android logged no launch times for {name} (logcat may have rotated them out)"
                lines = [
                    f"{'Fully drawn' if r.kind is LaunchReportKind.FULLY_DRAWN else 'Displayed'} {r.activity} +{r.duration_ms} ms"
                    for r in reports
                ]
                return "\n".join([f"{name} launch times (oldest first):", *lines])
            if action == "launch":
                with sending():
                    timing = app.launch(argument, timeout, extras=intent)
                return f"launched {name}{launch_note(timing)}"
            if action == "cold-launch":
                with sending():
                    process = app.cold_launch(argument, timeout, extras=intent)
                return f"cold-launched {name} (pid {process.pid}){launch_note(process.launch_timing)}"
            if action == "foreground":
                with sending():
                    timing = app.foreground(timeout)
                return f"brought {name} to the foreground{launch_note(timing)}"
            if action == "background":
                with sending():
                    app.background()
                return f"sent {name} to the background (pressed home)"
            if action == "open-link":
                assert argument is not None  # Validated before admitting the step.
                with sending():
                    activity = app.open_link(argument, any_app=any_app, timeout=timeout)
                return f"opened {argument}" + (f" in {activity}" if activity else "")
            if action == "stop":
                with sending():
                    app.force_stop(timeout)
                return f"stopped {name}"
            if action == "clear":
                with sending():
                    app.clear_data(timeout)
                return f"cleared data of {name}"
            if action == "install":
                assert argument is not None
                with sending():
                    app.install(argument, timeout)
                return f"installed {argument}"
            if action == "uninstall":
                with sending():
                    app.uninstall()
                return f"uninstalled {name}"
            if action == "grant":
                assert argument is not None
                with sending():
                    app.grant_permission(argument)
                return f"granted {argument} to {name}"
            if action == "revoke":
                assert argument is not None
                with sending():
                    app.revoke_permission(argument)
                return f"revoked {argument} from {name} (Android stops its process)"
            if action == "granted":
                assert argument is not None
                granted = app.is_permission_granted(argument)
                if as_json:
                    return json_text(granted)
                return f"{argument} is {'granted' if granted else 'not granted'} to {name}"
            if action == "locale":
                if argument is not None:
                    tags = [] if argument.strip().lower() == "system" else [t.strip() for t in argument.split(",") if t.strip()]
                    with sending():
                        app.set_locales(tags)
                locales = app.locales()
                if as_json:
                    return json_text(list(locales))
                return f"{name} languages: {', '.join(locales)}" if locales else f"{name} follows the system language"
            running = app.is_running()
            return json_text(running) if as_json else f"{name} is {'running' if running else 'not running'}"

        return self._run(step)


def _text_filter(text: str, mode: MatchMode, ignore_case: bool) -> Callable[[str], bool]:
    """A match mode applied here, to texts already read (the device matches the ones it waits
    for). ``REGEX`` must match the whole text, as on the device; Python's syntax stands in for
    RE2, which has no backreferences or lookaround."""
    if mode is MatchMode.REGEX:
        try:
            pattern = re.compile(text, re.IGNORECASE if ignore_case else 0)
        except re.error as error:
            raise AgentError(f"invalid regex {text!r}: {error}", EXIT_USAGE) from error
        return lambda seen: pattern.fullmatch(seen) is not None
    fold = str.casefold if ignore_case else str
    wanted = fold(text)
    compare = {
        MatchMode.EXACT: str.__eq__,
        MatchMode.CONTAINS: str.__contains__,
        MatchMode.STARTS_WITH: str.startswith,
        MatchMode.ENDS_WITH: str.endswith,
    }[mode]
    return lambda seen: compare(fold(seen), wanted)


def _window(snapshot: ScreenSnapshot) -> tuple[str, bool, str] | None:
    """Which window is in front; a number in its title may count up."""
    front = snapshot.front
    return None if front is None else (front.package_name, front.popup, re.sub(r"\d+", "#", front.title or ""))


def _device_action(command: str, action: str | None, actions: tuple[str, ...], settle: bool, as_json: bool = False) -> str | None:
    """The normalized action, None for a read; ``settle`` only goes with an action, ``as_json``
    only with a read."""
    if action is None or not action.strip():
        if settle:
            raise AgentError(f"--settle goes with a {command} action ({', '.join(actions)}), not a read", EXIT_USAGE)
        return None
    action = action.strip().lower()
    if action not in actions:
        raise AgentError(f"{command} takes {' or '.join(actions)}, or nothing to read, not {action!r}", EXIT_USAGE)
    if as_json:
        raise AgentError(f"--json goes with a read, not {command} {action}", EXIT_USAGE)
    return action


def key_listing() -> str:
    """Every key name with its code, by code; an alias says what it stands for."""
    from .targets import CODES, KEY_ALIASES
    by_code: dict[int, str] = {}
    for key, code in CODES.items():
        by_code.setdefault(code, key)
    rows = [f"{key}  {code}" for key, code in sorted(CODES.items(), key=lambda kv: (kv[1], kv[0]))]
    rows += [f"{alias}  {code}  (= {by_code.get(code, code)})" for alias, code in KEY_ALIASES.items()]
    return "\n".join(rows)


def _condition_change(name: str, value: str) -> Callable[[Device], None]:
    """The device call that sets condition ``name`` to ``value``, checked before any call."""
    if not name:
        raise AgentError("condition: name the condition to change", EXIT_USAGE)
    if name == "locale":
        tags = [tag.strip() for tag in value.split(",") if tag.strip()]
        if not tags:
            raise AgentError("locale takes comma-separated BCP-47 tags, e.g. fr-FR,en", EXIT_USAGE)
        return lambda d: d.set_system_locales(tags)
    value = value.lower()
    if name in ("animations", "dark-mode", "airplane-mode", "wifi", "mobile-data", "stay-awake", "ime-with-hard-keyboard", "high-contrast-text",
                "color-inversion", "bold-text"):
        if value not in ("on", "off"):
            raise AgentError(f"{name} takes on or off, not {value!r}", EXIT_USAGE)
        enabled = value == "on"
        switch = {
            "animations": lambda d: d.set_animations(enabled),
            "dark-mode": lambda d: d.set_dark_mode(enabled),
            "airplane-mode": lambda d: d.set_network(airplane_mode=enabled),
            "wifi": lambda d: d.set_network(wifi=enabled),
            "mobile-data": lambda d: d.set_network(mobile_data=enabled),
            "stay-awake": lambda d: d.set_stay_awake(enabled),
            "ime-with-hard-keyboard": lambda d: d.set_show_ime_with_hard_keyboard(enabled),
            "high-contrast-text": lambda d: d.set_accessibility_display(high_contrast_text=enabled),
            "color-inversion": lambda d: d.set_accessibility_display(color_inversion=enabled),
            "bold-text": lambda d: d.set_accessibility_display(bold_text=enabled),
        }
        return switch[name]
    if name == "font-scale":
        try:
            scale = float(value)
        except ValueError:
            raise AgentError(f"font-scale takes a number (1.0 = default), not {value!r}", EXIT_USAGE) from None
        return lambda d: d.set_font_scale(scale)
    if value == "reset":
        return lambda d: d.set_density(None)
    try:
        dpi = int(value)
    except ValueError:
        raise AgentError(f"density takes a dpi or reset, not {value!r}", EXIT_USAGE) from None
    return lambda d: d.set_density(dpi)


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


def _lines(*parts: str) -> str:
    return "\n".join(part for part in parts if part)


def _carried_death(error: BaseException | None) -> AppDeath | None:
    """The app death a step's failure carried (a ``CommandError`` with ``app_death``), if any."""
    for _ in range(8):
        if error is None:
            return None
        if isinstance(error, CommandError):
            return error.app_death
        error = error.__cause__
    return None


def _toast_history_text(page) -> str:
    lines = []
    if page.reset:
        lines.append("! toast stream reset; earlier observations are unavailable")
    elif page.gap:
        lines.append(f"! toast history gap; first retained sequence is {page.oldest_sequence}")
    for event in page.events:
        note = " [text truncated]" if event.text_truncated else ""
        lines.append(f"#{event.sequence} {event.at_epoch_ms} toast {event.toast.text!r} from {event.toast.package_name!r}{note}")
    if not page.events:
        lines.append("No retained toasts matched.")
    lines.append(f"next: --after {_toast_next(page)}")
    return "\n".join(lines)


def _toast_next(page) -> str:
    """The cursor after ``page``: its stream and sequence, opaque to the reader (``toast --after``)."""
    return f"{page.stream_id}:{page.next_sequence}"


def _toast_cursor(after: str | None) -> tuple[str, int]:
    """``(stream, after_sequence)`` from a cursor ``_toast_next`` printed; none starts at the beginning."""
    if after is None:
        return "", 0
    stream, colon, sequence = after.rpartition(":") if isinstance(after, str) else ("", "", "")
    if not colon or not sequence.isascii() or not sequence.isdigit() or len(stream) > 128 or int(sequence) > 2**63 - 1:
        raise AgentError(f"--after takes the cursor a previous toast read printed after next:, not {after!r}", EXIT_USAGE)
    return stream, int(sequence)


def _notification_line(n: Notification) -> str:
    parts = [n.package_name + ":", repr(n.title) if n.title is not None else "(no title)"]
    if n.text is not None:
        parts.append(f"- {n.text!r}")
    if n.actions:
        parts.append("[" + ", ".join(n.actions) + "]")
    if not n.clearable:
        parts.append("(ongoing)")
    return " ".join(parts)


def _switch(value: bool | None) -> str:
    return "unknown" if value is None else "on" if value else "off"


def _condition_text(name: str, value: Any) -> str:
    """A condition's value as ``condition`` prints it: on/off (unknown), a scale, dpi, tags."""
    if name == "font-scale":
        return f"{value:g}"
    if name == "density":
        return f"{value} dpi"
    if name == "locale":
        return ",".join(value) or "unknown"
    return _switch(value)


def _direction(name: str) -> Direction:
    try:
        return Direction[name.strip().upper()]
    except KeyError:
        raise AgentError(f"direction must be up, down, left or right, not {name!r}", EXIT_USAGE) from None


_OPPOSITE = {Direction.UP: Direction.DOWN, Direction.DOWN: Direction.UP, Direction.LEFT: Direction.RIGHT, Direction.RIGHT: Direction.LEFT}


def _content(direction: Direction) -> str:
    """A content direction and the finger movement that produces it: ``down (finger up)``."""
    return f"{direction.name.lower()} (finger {_OPPOSITE[direction].name.lower()})"


def _new_output(out: str | os.PathLike[str] | None) -> None:
    """Refuses an output path that is taken, before the device is asked for anything."""
    if out and os.path.lexists(out):
        raise AgentError("local output already exists; choose a new path", EXIT_USAGE)


def _stamp() -> str:
    return datetime.datetime.now().strftime("%Y%m%d-%H%M%S-%f")[:-3]


_ANALYSIS_ROWS = 25


def _ms(ns: int | None) -> str:
    return "-" if ns is None else f"{ns / 1e6:.1f} ms"


def _trace_text(result) -> str:
    """A trace analysis as lines: startups, a frame summary per app, the largest heap classes and
    the first rows of each SQL result (``--json`` has everything)."""
    lines = [f"trace processor  {result.trace_processor_version}"]
    for s in result.startups:
        lines.append(f"startup  {s.package_name} {s.startup_type or '?'} {_ms(s.duration_ns)} "
                     f"(initial display {_ms(s.time_to_initial_display_ns)}, full display {_ms(s.time_to_full_display_ns)})")
    for package, frames in result.frames.items():
        janky = [f for f in frames if f.janky]
        reasons: dict[str, int] = {}
        for frame in janky:
            for reason in frame.jank_types:
                reasons[reason] = reasons.get(reason, 0) + 1
        why = ", ".join(f"{reason} {count}" for reason, count in sorted(reasons.items(), key=lambda r: -r[1]))
        slowest = max((f.duration_ns for f in frames), default=None)
        lines.append(f"frames  {package}: {len(frames)} frames, {len(janky)} janky" + (f" ({why})" if why else "")
                     + (f"; slowest {_ms(slowest)}" if slowest is not None else ""))
    if result.heap_classes:
        lines.append("heap classes  shallow bytes, native bytes, instances, class (heap)")
        for c in result.heap_classes[:_ANALYSIS_ROWS]:
            lines.append(f"  {c.shallow_bytes}  {c.native_bytes}  {c.instances}  {c.class_name} ({c.heap})")
        if len(result.heap_classes) > _ANALYSIS_ROWS:
            lines.append(f"  ... {len(result.heap_classes) - _ANALYSIS_ROWS} more classes (--json for all)")
    for index, rows in enumerate(result.sql, 1):
        lines.append(f"sql {index}  {len(rows.rows)} rows: " + "\t".join(rows.columns))
        for row in rows.rows[:_ANALYSIS_ROWS]:
            lines.append("  " + "\t".join("NULL" if v is None else (f"<{len(v)} bytes>" if isinstance(v, bytes) else str(v)) for v in row))
        if len(rows.rows) > _ANALYSIS_ROWS:
            lines.append(f"  ... {len(rows.rows) - _ANALYSIS_ROWS} more rows (--json for all)")
    return "\n".join(lines)


def _profile_text(report) -> str:
    """A CPU profile as lines: a summary, the busiest threads and functions by their own time."""
    def share(count: int) -> str:
        return f"{100 * count / report.event_count:.1f}%" if report.event_count else "-"

    lines = [f"{report.samples} samples of {report.event or 'no event'} in {report.package_name or 'unknown app'}, {report.lost_samples} lost "
             f"(API {report.android_api or 'unknown'}, simpleperf {report.simpleperf_version})"]
    for t in report.threads[:10]:
        lines.append(f"thread  {share(t.event_count)}  {t.name or '?'} ({t.thread_id}{', main' if t.is_main else ''})")
    if len(report.threads) > 10:
        lines.append(f"  ... {len(report.threads) - 10} more threads (--json for all)")
    if report.functions:
        lines.append("functions  self, total, function (file)")
    for f in report.functions[:_ANALYSIS_ROWS]:
        lines.append(f"  {share(f.self_event_count)}  {share(f.total_event_count)}  {f.name or '[no symbol]'} ({f.file})")
    if len(report.functions) > _ANALYSIS_ROWS:
        lines.append(f"  ... {len(report.functions) - _ANALYSIS_ROWS} more functions (--json for all, with call stacks)")
    return "\n".join(lines)


def _leak_text(kind: str, leak: HeapLeak) -> list[str]:
    retained = "" if leak.retained_heap_bytes is None else f", retains {leak.retained_heap_bytes} bytes in {leak.retained_object_count} objects"
    lines = [f"{kind}  {leak.short_description} ({len(leak.traces)} traces{retained}; signature {leak.signature})"]
    if leak.library_description:
        lines.append(f"  known: {leak.library_description}")
    if leak.traces:
        lines.extend("  " + line for line in leak.traces[0].splitlines() if line.strip())
    return lines


def _leaks_text(leaks) -> str:
    """Leaks as lines: a summary, then each leak with its first reference path."""
    sdk = leaks.metadata.get("Build.VERSION.SDK_INT")
    lines = [f"{len(leaks.application_leaks)} application leaks, {len(leaks.library_leaks)} library leaks, "
             f"{leaks.unreachable_objects} unreachable objects; analysed in {leaks.analysis_duration_ms} ms"
             + (f" (API {sdk})" if sdk else "")]
    for leak in leaks.application_leaks:
        lines.extend(_leak_text("application leak", leak))
    for leak in leaks.library_leaks:
        lines.extend(_leak_text("library leak", leak))
    return "\n".join(lines)
