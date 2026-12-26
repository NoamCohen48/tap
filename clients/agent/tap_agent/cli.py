"""``tap-agent <verb>``: one agent step per invocation; the session lives in the daemon."""

from __future__ import annotations

import argparse
import json
import os
import sys
from collections.abc import Sequence
from importlib import resources
from pathlib import Path

from . import render
from .core import (
    ACCURACIES,
    APP_ACTIONS,
    APP_SETTLES,
    APP_DATA_ACTIONS,
    CONDITIONS,
    DEFAULT_WAIT,
    EXIT_OK,
    EXIT_USAGE,
    KEYBOARD_ACTIONS,
    AUDIO_SOURCES,
    MICROPHONE_PRESETS,
    NOTIFICATION_ACTIONS,
    PANELS,
    PERMISSION_CHOICES,
    PINCHES,
    ROTATIONS,
    SCREEN_ACTIONS,
    WAIT_STATES,
    Agent,
    AgentError,
    AppDiedStep,
    command_timeout,
)
from . import goal as goals
from . import harness
from .events import KIND_NAMES as EVENT_KINDS
from .maps import ACTIONS as MAP_ACTIONS
from .output import json_text
from .script import DEFAULT_RUN_TIMEOUT, RUN_VARIABLES, run_python
from .targets import MODES, SELECTOR_KEYS, UsageError, parse_duration

DESCRIPTION = f"""\
Drive an Android device through a running Tap daemon (`tap start`), one step per call.

  tap-agent devices
  tap-agent attach emulator-5554
  tap-agent app cold-launch com.example.app
  tap-agent app launch com.example.app .ui.ItemActivity --extra item:long=42
  tap-agent snapshot                 # one line per node: @e3  [Button] "Log in"  id=login
  tap-agent tap @e3                  # act on a ref; prints what changed on screen
  tap-agent fill id=email me@example.com
  tap-agent do 'fill id=email me@example.com' 'fill id=password secret' 'tap id=login'   # in one call
  tap-agent tap @e7 --expect toast:saved   # the tap must show a toast containing "saved"
  tap-agent wait text=Welcome
  tap-agent release

A target is a ref from `snapshot` (@e3) or key=value terms joined by commas, all of which must
match: {SELECTOR_KEYS}. Exit codes: 0 ok, 1 the step failed, 2 usage, 3 no answer from the daemon
(an input may still have reached the device), 4 the step ran but a watched app crashed or stopped responding.

`tap-agent skill` prints the guide for an agent.
"""

TARGET_HELP = "a ref (@e3), comma-joined selector terms, or a JSON selector (all/any, relations, flags, text modes)"


def _duration(value: str) -> float:
    try:
        return parse_duration(value)
    except UsageError as error:
        raise argparse.ArgumentTypeError(str(error)) from None


def _whole_seconds(text: str) -> int:
    """A duration in whole seconds (``20s``, ``1m``), for the limits the server takes in seconds."""
    seconds = _duration(text)
    if not float(seconds).is_integer():
        raise argparse.ArgumentTypeError(f"{text!r} is not a whole number of seconds")
    return int(seconds)


def _command_duration(value: str) -> float:
    try:
        seconds = parse_duration(value)
        command_timeout(seconds)
        return seconds
    except (UsageError, AgentError) as error:
        raise argparse.ArgumentTypeError(str(error)) from None


def parser(kind: type[argparse.ArgumentParser] = argparse.ArgumentParser) -> argparse.ArgumentParser:
    common = argparse.ArgumentParser(add_help=False)
    common.add_argument("-s", "--session", help="session name (default: $TAP_AGENT_SESSION or 'agent')")
    on_device = argparse.ArgumentParser(add_help=False, parents=[common])
    on_device.add_argument("-d", "--device", help="serial; needed only when the session has several devices")
    # Shared event options for verbs that support step observation.
    observe = argparse.ArgumentParser(add_help=False)
    observe.add_argument(
        "--events", action="append", default=[], metavar="KINDS",
        help=f"also print events observed during the step, of these kinds (comma list; {', '.join(EVENT_KINDS)}); not proof of causality or complete capture",
    )
    observe.add_argument(
        "--expect", dest="expect_events", action="append", default=[], metavar="KIND[:TEXT]",
        help="require this event to be observed (TEXT: part of it, any case), e.g. toast:saved; unrelated events may match; repeat for several",
    )
    observe.add_argument(
        "--event-timeout", type=_command_duration, default=None, metavar="DURATION",
        help="how long --expect waits after the step, at most 120s; default 10s",
    )
    expect = argparse.ArgumentParser(add_help=False, parents=[observe])
    expect.add_argument(
        "--expect-death", action="store_true",
        help="the step must make a watched app crash or stop responding (within 10 s after it); a command failing because of it is no failure",
    )
    # These verbs can also settle after input.
    settle = argparse.ArgumentParser(add_help=False, parents=[expect])
    settle.add_argument("--settle", action=argparse.BooleanOptionalAction, default=None,
                        help="print what the input changed on screen, as soon as it can be read (the default for an input; --no-settle returns at once)")

    # A wait and the scroll loop print the screen too, but take no event options.
    changes = argparse.ArgumentParser(add_help=False)
    changes.add_argument("--settle", action=argparse.BooleanOptionalAction, default=None,
                         help="on success, also print what changed on screen since it was last printed (the default; --no-settle leaves it out)")

    budget = argparse.ArgumentParser(add_help=False)
    budget.add_argument("--timeout", type=_command_duration, help="command budget, at most 120s")

    root = kind(
        prog="tap-agent", description=DESCRIPTION, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    verbs = root.add_subparsers(dest="verb", required=True, metavar="<verb>")

    def verb(name: str, help: str, *parents: argparse.ArgumentParser) -> argparse.ArgumentParser:
        return verbs.add_parser(name, help=help, description=help, parents=list(parents))

    p = verb("attach", "attach a device to the session (created if needed)", common)
    p.add_argument("serial")
    p.add_argument("--driver-start", choices=("auto", "cold"), default="auto", help="cold: start fresh instrumentation; detach an existing attachment first")
    p.add_argument("--evidence", choices=("on-failure", "off"), help="off: do not capture the screen when a command fails (see `evidence`)")
    p.add_argument("--no-evidence-image", dest="evidence_image", action="store_false", default=None, help="capture that screen without a picture; pictures are never redacted")
    p.add_argument("--no-learn", dest="learn", action="store_false", help="keep this session out of the maps of learned apps (see `tap learn`)")
    p.add_argument("--idle", type=_duration, default=None, help="end the session after this long unused (default 15m)")
    p.add_argument("--wait-for-device", type=_duration, default=0, metavar="DURATION", help="wait this long for a device another session holds")
    p.add_argument(
        "--quarantined",
        dest="inspect_quarantined",
        action="store_true",
        help="attach a quarantined device to inspect and fix it (it stays quarantined until unquarantine)",
    )

    p = verb("sessions", "list sessions with their devices", common)
    p.add_argument("--json", dest="as_json", action="store_true", help="the SDK connections as JSON")
    verb("release", "end the session and detach its devices", common)
    p = verb("devices", "list devices, properties and who holds them; or unquarantine SERIAL: put a checked quarantined device back in service (retries its cleanup first)", common)
    p.add_argument("action", nargs="?", choices=("unquarantine",), help="omit to list")
    p.add_argument("serial", nargs="?", help="unquarantine: the device's serial")
    p.add_argument("--json", dest="as_json", action="store_true", help="list: the devices as JSON, each with held_by")
    verb("detach", "detach one device without ending its session", on_device)
    p = verb("server-info", "daemon version, compatibility and configuration", common)
    p.add_argument("--json", dest="as_json", action="store_true", help="structured JSON instead of text")
    p = verb("device-info", "the whole device state: display, screen and keyguard, keyboard, conditions, top activity", on_device)
    p.add_argument("--json", dest="as_json", action="store_true", help="structured JSON instead of text")
    verb("activity-stack", "Read tasks and activity lifecycle states in Android display order.", on_device)
    p = verb("fragment-stack", "Read the AndroidX fragments and fragment back stacks of a package's activities, top activity first.", on_device)
    p.add_argument("package_name")
    p = verb("list-services", "Read live services and their foreground status for a package.", on_device)
    p.add_argument("package_name")
    p = verb("list-jobs", "Read registered jobs, constraints and scheduler state for a package.", on_device)
    p.add_argument("package_name")
    p = verb("list-alarms", "Read scheduled and deferred alarms attributed to a package.", on_device)
    p.add_argument("package_name")
    p = verb("list-exit-reasons", "Read Android process exit history for a package on API 30 and above.", on_device)
    p.add_argument("package_name")
    p = verb("list-wake-locks", "Read the wake locks a package holds, including those a system process holds for it.", on_device)
    p.add_argument("package_name")
    p = verb("audio-usage", "Read a package's audio players, recorders and place in the audio focus stack.", on_device)
    p.add_argument("package_name")
    p = verb("list-location-requests", "Read the location requests a package has registered, or another app has made for it.", on_device)
    p.add_argument("package_name")
    p = verb("list-sensor-listeners", "Read the sensors a package listens to, except through direct channels.", on_device)
    p.add_argument("package_name")
    p = verb("list-app-ops", "Read a package's app operations (appops): modes, current use and last use.", on_device)
    p.add_argument("package_name")

    p = verb("kill-background-app", "Ask Android to kill background processes and show which observed process identities survived.", on_device)
    p.add_argument("package_name")

    p = verb("run-job", "Ask Android to start a scheduled job. Success means the request was accepted.", on_device)
    p.add_argument("package_name")
    p.add_argument("job_id", type=int)
    p.add_argument("--namespace")
    p.add_argument("--force", action="store_true")

    p = verb("set-doze", "Force deep Doze or release the force. Tap restores the baseline on detach.", on_device)
    p.add_argument("enabled", choices=("true", "false"))

    p = verb("set-standby-bucket", "Set an app standby bucket until detach.", on_device)
    p.add_argument("package_name")
    p.add_argument("bucket", choices=("ACTIVE", "WORKING_SET", "FREQUENT", "RARE", "RESTRICTED"))

    verb("unplug-battery", "Simulate battery unplugging until detach.", on_device)

    p = verb("set-battery-level", "Simulate an Android battery percentage until detach.", on_device)
    p.add_argument("percent", type=int)

    p = verb("send-trim-memory", "Send a trim-memory callback to the app process.", on_device)
    p.add_argument("package_name")
    p.add_argument("level", choices=("HIDDEN", "RUNNING_MODERATE", "RUNNING_LOW", "RUNNING_CRITICAL", "BACKGROUND", "MODERATE", "COMPLETE"))
    p.add_argument("--process-suffix")

    p = verb("start-intent-activity", "Open an Android activity with a structured intent and return the component Android reports.", on_device)
    p.add_argument("intent", help="Android intent as a JSON object")

    p = verb("send-broadcast", "Send an ordered Android broadcast and return its result code.", on_device)
    p.add_argument("intent", help="Android intent as a JSON object")

    p = verb("start-intent-service", "Start an explicit Android service, optionally as a foreground service.", on_device)
    p.add_argument("intent", help="Android intent as a JSON object")
    p.add_argument("--foreground", action="store_true")

    p = verb("stop-intent-service", "Stop an explicit Android service and report whether it was running.", on_device)
    p.add_argument("intent", help="Android intent as a JSON object")

    p = verb("capabilities", "read SDK operation support and prerequisites; no device changes", on_device)
    p.add_argument("--json", dest="as_json", action="store_true", help="structured capability entries")

    p = verb("deaths", "app crashes and ANRs since the device was attached (watched apps; --all for every app)", on_device)
    p.add_argument("--package", help="only this app's")
    p.add_argument("--all", dest="all_apps", action="store_true", help="also apps the session did not start or target")
    p.add_argument("--trace", type=int, metavar="SEQ", help="print one death's full stack trace")
    p.add_argument("--json", dest="as_json", action="store_true", help="structured entries")
    p.add_argument(
        "--wait", action="store_true",
        help="block until a watched app dies (exit 4), the session ends or --timeout (exit 0); "
        "run it in the background to be told; keeps no idle session alive",
    )
    p.add_argument("--timeout", type=parse_duration, help="with --wait: give up after this long (default: until the session ends)")

    p = verb("media-record", "record video/audio and save privately on stop", on_device)
    p.add_argument("action", choices=("start", "stop"))
    p.add_argument("--no-video", action="store_false", dest="video", help="start: audio only")
    p.add_argument("--audio", choices=AUDIO_SOURCES, help="start: also record this sound; auto: playback, or output below Android 13; output mutes the speakers; mic is the microphone")
    p.add_argument("--for", dest="duration", type=_duration, metavar="DURATION", help="start: stop after this long (10s, 1500ms; default: until stop)")
    p.add_argument("--max-size", type=int, help="start: video's long edge in pixels (default 1024; 0 for native resolution)")
    p.add_argument("-o", "--out", help="stop: additional new output; a private canonical copy is retained")

    p = verb("perf", "capture an app's frame timings, memory and CPU; stop saves it and prints a summary", on_device)
    p.add_argument("action", choices=("start", "stop"))
    p.add_argument("package", nargs="?", help="start: the app to sample")
    p.add_argument("--no-frames", action="store_false", dest="frames", help="start: do not read frame timings (gfxinfo)")
    p.add_argument("--frame-interval", type=_duration, metavar="DURATION", help="start: read frames this often, 100ms..2s (default 500ms)")
    p.add_argument("--memory-interval", type=_duration, metavar="DURATION", help="start: meminfo this often, 250ms..60s (default off; each dump costs the app time)")
    p.add_argument("--process-interval", type=_duration, metavar="DURATION", help="start: /proc CPU, threads and RSS this often, 50ms..60s (default off)")
    p.add_argument("--for", dest="duration", type=_whole_seconds, metavar="DURATION", help="start: sampling ends by itself after this long (default 10m, at most 1h)")
    p.add_argument("-o", "--out", help="stop: additional new JSON output; a private canonical copy is retained")
    p.add_argument("--json", dest="as_json", action="store_true", help="stop: the summary as JSON")

    p = verb("trace", "record a Perfetto system trace and save it privately on stop", on_device)
    p.add_argument("action", choices=("start", "stop"))
    p.add_argument("--app", dest="app_packages", action="append", default=[], metavar="PACKAGE", help="start: also record this app's trace sections (android.os.Trace); repeatable")
    p.add_argument("--category", dest="categories", action="append", default=[], metavar="NAME", help="start: an atrace category in place of the defaults (am wm gfx view input dalvik binder_driver res); repeatable")
    p.add_argument("--buffer-kb", dest="buffer_size_kb", type=int, metavar="KB", help="start: ring buffer size, 1024..524288 (default 32768)")
    p.add_argument("--for", dest="duration", type=_whole_seconds, metavar="DURATION", help="start: perfetto ends the trace by itself after this long (default 60s, at most 1h)")
    p.add_argument("--native-heap", dest="native_heap", action="append", default=[], metavar="PACKAGE", help="start: sample this app's native allocations with heapprofd (Android 10+, profileable or debuggable app); repeatable")
    p.add_argument("--heap-sampling-bytes", dest="heap_sampling_bytes", type=int, metavar="BYTES", help="start: one heapprofd sample per this many allocated bytes on average (default 4096)")
    p.add_argument("--java-heap", dest="java_heap", action="append", default=[], metavar="PACKAGE", help="start: dump this app's Java heap graph as the trace starts (Android 11+, profileable or debuggable app); repeatable")
    p.add_argument("--config", metavar="FILE", help="start: a Perfetto text config in place of Tap's; it must set duration_ms")
    p.add_argument("-o", "--out", help="stop: additional new output; a private canonical copy is retained")

    p = verb("profile", "profile an app's CPU (simpleperf, or ART's method tracer) and save it privately on stop", on_device)
    p.add_argument("action", choices=("start", "stop"))
    p.add_argument("package", nargs="?", help="start: the profileable or debuggable app")
    p.add_argument("--method-trace", dest="method_trace", action="store_true", help="start: ART's method tracer on the app's main process instead of simpleperf (Java/Kotlin only)")
    p.add_argument("--frequency", dest="frequency_hz", type=int, metavar="HZ", help="start: simpleperf samples per second, 1..20000 (default 1000)")
    p.add_argument("--event", metavar="EVENT", help="start: the perf event simpleperf samples (default cpu-clock)")
    p.add_argument("--call-graph", dest="call_graph", choices=("dwarf", "frame_pointer", "none"), help="start: how simpleperf unwinds stacks (default dwarf)")
    p.add_argument("--for", dest="duration", type=_whole_seconds, metavar="DURATION", help="start: simpleperf ends the profile by itself after this long (default 60s, at most 1h)")
    p.add_argument("--interval-us", dest="sampling_interval_us", type=int, metavar="US", help="start: method trace sampling interval, 100..1000000 (default 1000)")
    p.add_argument("--every-call", dest="every_call", action="store_true", help="start: trace every method call instead of sampling (much slower app)")
    p.add_argument("-o", "--out", help="stop: additional new output; a private canonical copy is retained")

    p = verb("heap", "dump a debuggable app's Java heap (Android 10+) and save it privately", on_device)
    p.add_argument("package")
    p.add_argument("--gc", dest="collect_garbage", action="store_true", help="run a garbage collection first, so only reachable objects are dumped")
    p.add_argument("-o", "--out", help="additional new output; a private canonical copy is retained")

    p = verb("analyze", "analyse a local trace, heap dump or CPU profile on the Tap server (Trace Processor, Shark, simpleperf)", common)
    p.add_argument("kind", choices=("trace", "leaks", "profile"), help="trace: Trace Processor queries over a system trace, method trace or heap dump; leaks: Shark over an Android heap dump; profile: the busiest functions and threads of a simpleperf profile")
    p.add_argument("file")
    p.add_argument("--startups", action="store_true", help="trace: every app startup with its time to initial and full display")
    p.add_argument("--frames", dest="frames_of", action="append", default=[], metavar="PACKAGE", help="trace: this app's frames and their jank (Android 12+); repeatable")
    p.add_argument("--heap-classes", dest="heap_classes", action="store_true", help="trace: instances and bytes per class of a heap dump or heap graph")
    p.add_argument("--heap", choices=("app", "zygote", "image", "all"), default="app", help="trace: the heap --heap-classes counts (default app)")
    p.add_argument("--unreachable", dest="include_unreachable", action="store_true", help="trace: --heap-classes counts uncollected garbage too")
    p.add_argument("--heap-package", dest="heap_package", metavar="PACKAGE", help="trace: --heap-classes of this process only (a trace's heap graph; an hprof names no process)")
    p.add_argument("--sql", action="append", default=[], metavar="SQL", help="trace: a PerfettoSQL query; repeatable, run in order")
    p.add_argument("--no-retained-size", dest="retained_size", action="store_false", help="leaks: skip computing what each leak retains (faster)")
    p.add_argument("--mapping", metavar="FILE", help="the build's R8 / ProGuard mapping.txt: original names in leaks, --heap-classes and profile")
    p.add_argument("--main-thread", dest="main_thread", action="store_true", help="profile: only the app's main (UI) thread")
    p.add_argument("--event", default="", metavar="EVENT", help="profile: the event to sum when several were recorded (default the first)")
    p.add_argument("--json", dest="as_json", action="store_true", help="the whole result as JSON")

    p = verb("snapshot", "print the screen, one node per line with its ref", on_device)
    level = p.add_mutually_exclusive_group()
    level.add_argument("-i", "--interactive", dest="level", action="store_const", const=render.INTERACTIVE, help="interactive controls with descendant context and labeled groups")
    level.add_argument("--all", dest="level", action="store_const", const=render.ALL, help="every node, layout containers too")
    p.add_argument("--json", dest="as_json", action="store_true", help="the complete structured snapshot with selector candidates; no view level or filter")
    p.add_argument("--package", help="only windows rooted in this package")
    p.add_argument("--window", type=int, help="only this one-based window ordinal from the snapshot header")
    p.add_argument("--keyboard", choices=render.WINDOW_VIEWS, default="collapse",
                   help="the keyboard window: one header line with a count (collapse, the default), its nodes (show), or nothing (omit)")
    p.add_argument("--system-bars", choices=render.WINDOW_VIEWS, default="collapse",
                   help="the status and navigation bars, as --keyboard; the shade and system dialogs always show")

    for name, help in (("inspect", "read one node's complete state"), ("exists", "whether any node matches now"), ("count", "count matching nodes now")):
        p = verb(name, help, on_device)
        p.add_argument("target", help=TARGET_HELP)
        if name == "exists":
            p.add_argument("--reachable", action="store_true", help="whether a tap would land on the one matching node: on screen, with nothing covering it")
        p.add_argument("--timeout", type=_command_duration, help="read budget, at most 120s")
        p.add_argument("--json", dest="as_json", action="store_true", help="structured JSON instead of text")

    p = verb("elements", "read all matching nodes in one bulk read, one line each", on_device, budget)
    p.add_argument("--json", dest="as_json", action="store_true", help="the SDK snapshots (or texts) as a JSON array")
    p.add_argument("target", help="written selector with optional pkg and relations; no refs, first or index")
    p.add_argument("--texts", action="store_true", help="return raw text values instead of element state; preserve nulls and empty strings")

    p = verb("do", "run several steps in one call, stopping at the first surprise; prints a line per step and the screen they led to", on_device)
    p.add_argument("steps", nargs="+", metavar="STEP",
                   help="a tap-agent command line as one argument, e.g. 'tap text=Apps' 'fill id=search maps' 'key enter': input verbs, wait, settle and scroll-until, with their own options; at most 20")
    p.add_argument("--save", metavar="NAME", help="keep the steps as a routine for `replay` when every one ran: from `app cold-launch PACKAGE` to a `wait` "
                                                  "for what shows that it worked. It runs them for real, like any `do`")
    p.add_argument("--about", default="", metavar="TEXT", help="with --save: what the routine does, for the list")
    p.add_argument("--value", dest="values", action="append", default=[], metavar="NAME=TEXT",
                   help="with --save: what {NAME} in the steps stands for, and its default later (repeatable). In a --sensitive step it is a secret: "
                        "the file has only its name")

    p = verb("replay", "run a saved routine again in one call, stopping before anything that is not as it was; without a name, list them", on_device)
    p.add_argument("name", nargs="?", default="", help="the routine (`do --save NAME`), a file in tap-routines/")
    p.add_argument("--value", dest="values", action="append", default=[], metavar="NAME=TEXT",
                   help="another value than the saved one (repeatable); a secret comes from here or from TAP_SECRET_NAME in the environment")

    p = verb("goal", "reach a goal on the device with Codex or Claude: the model picks the steps, a second look checks the result, and the way is kept so that the next run needs no model", on_device)
    p.add_argument("goal", help="what to do or find out, in words; name exact values")
    p.add_argument("--app", metavar="PACKAGE", help="cold-launch this app first, so that every run starts from the same screen")
    p.add_argument("--no-saved", dest="saved", action="store_false", help="neither use nor keep the steps of an earlier run")
    p.add_argument("--harness", default=harness.DEFAULT, choices=tuple(harness.HARNESSES),
                   help="what runs the model: codex (the installed Codex CLI, ChatGPT sign-in; the default) or claude (the Claude Agent SDK, an API key)")
    p.add_argument("--model", help="the harness's model (default " + ", ".join(f"{name}: {entry.model}" for name, entry in harness.HARNESSES.items()) + ")")
    p.add_argument("--effort", default="low", choices=harness.EFFORTS, help="its reasoning effort (default low)")
    p.add_argument("--timeout", type=parse_duration, default=300.0, help="for the whole goal (default 5m)")
    p.add_argument("--json", dest="as_json", action="store_true", help="the outcome as JSON")

    p = verb("tap", "tap a node", on_device, settle)
    p.add_argument("target", help=TARGET_HELP)
    kind = p.add_mutually_exclusive_group()
    kind.add_argument("--long", action="store_true", help="long-press instead")
    kind.add_argument("--double", action="store_true", help="double-tap instead")
    kind.add_argument("--outside-panel", action="store_true", help="tap outside the dialog, menu, drawer or sheet the target is in")
    p.add_argument("--allow-reach-below", action="store_true", help="with --outside-panel: send the touch even onto the screen under a panel that lets touches through")
    p.add_argument("--count", type=int, default=1, help="tap this many times, 1..100")
    p.add_argument("--interval", type=_duration, default=0.1, help="release-to-press gap for counted taps, 40ms..1s (default 100ms)")
    p.add_argument("--duration", type=_duration, help="hold the finger down for this duration, 1ms..30s (implies --long)")
    p.add_argument("--timeout", type=_command_duration, help="command budget, at most 120s; must cover the whole gesture")

    p = verb("fill", "replace a field's text (no key events)", on_device, settle, budget)
    p.add_argument("target", help=TARGET_HELP)
    p.add_argument("text")
    p.add_argument("--sensitive", action="store_true", help="a secret: the session's history never holds the text")

    p = verb("type", "type into the focused field, or into TARGET after tapping it and waiting for its focus", on_device, settle)
    p.add_argument("target", nargs="?", help="optional, first as for fill: " + TARGET_HELP)
    p.add_argument("text", help="the characters to type (alone: into the focused field)")
    p.add_argument("--no-await-focus", action="store_false", dest="await_focus", help="with a target: explicitly skip its SDK focus wait")
    p.add_argument("--timeout", type=_command_duration, help="per tap/type budget, at most 120s (not an overall deadline)")
    p.add_argument("--focus-timeout", type=_command_duration, help="target focus wait budget; SDK default 10s, at most 120s")
    p.add_argument("--sensitive", action="store_true", help="a secret: the session's history never holds the text")

    p = verb("clear", "clear a field's text", on_device, settle, budget)
    p.add_argument("target", help=TARGET_HELP)

    p = verb("submit", "run a focused field's keyboard action (Search, Go, Send, Done, …); API 30+", on_device, settle, budget)
    p.add_argument("target", help=TARGET_HELP)

    p = verb("action", "list a node's accessibility actions, or perform one as a screen reader does (no touch)", on_device, settle, budget)
    p.add_argument("target", help=TARGET_HELP)
    p.add_argument("name", nargs="?", help="a standard action (expand, collapse, dismiss, scroll-forward, ...) or, with --custom, a label")
    p.add_argument("--custom", action="store_true", help="NAME is a custom action's label (e.g. 'Archive')")
    p.add_argument("--json", dest="as_json", action="store_true", help="list: actions, custom_actions and range as JSON")

    p = verb("progress", "set a slider (SeekBar, Slider, RatingBar) to a value in its own units", on_device, settle, budget)
    p.add_argument("target", help=TARGET_HELP)
    p.add_argument("value", type=float)

    p = verb("keyboard", "whether a soft keyboard shows, or hide it", on_device, settle)
    p.add_argument("action", choices=KEYBOARD_ACTIONS, nargs="?", help="omit to read whether a soft keyboard shows")
    p.add_argument("--json", dest="as_json", action="store_true", help="read: {\"shown\": bool}")

    p = verb("location", "mock the device location until release", on_device)
    p.add_argument("latitude", type=float, help="-90..90")
    p.add_argument("longitude", type=float, help="-180..180")
    p.add_argument("--accuracy", type=float, help="in meters (default 5)")
    p.add_argument("--altitude", type=float, help="in meters")

    p = verb("activity", "print the activity on top of the screen (package/class)", on_device)
    p.add_argument("--json", dest="as_json", action="store_true", help="package_name and class_name, or null")

    p = verb("push", "copy a local file to the device until release", on_device)
    p.add_argument("local", help="the file on this machine")
    p.add_argument("device_path", help="absolute path on the device; its directory must exist (e.g. /sdcard/Download/a.pdf)")

    p = verb("pull", "copy a device file here and print the local path", on_device)
    p.add_argument("device_path", help="absolute path of a regular file on the device")
    p.add_argument("-o", "--out", help="file (default .tap/agent/<serial>-<time>-<name>)")

    p = verb("media", "add a photo or video to the device gallery until release", on_device)
    p.add_argument("local", help="the image or video on this machine (jpg, png, gif, webp, heic, bmp, mp4, 3gp, webm, mkv, mov)")
    p.add_argument("--name", help="file name on the device (default the local name)")

    p = verb("mic", "play a WAV to apps as if it reached the device microphone (experimental, Android 13+, or 10+ with adb root)", on_device)
    p.add_argument("local", metavar="{WAV | start WAV | stop | status}", nargs="+",
                   help="a 16-bit PCM WAV on this machine (mono or stereo, any rate, any length): waits until it all played; "
                   "start: returns once apps hear it, so that you can act while it plays; status: how far it is; stop: ends it")
    p.add_argument("--preset", choices=MICROPHONE_PRESETS, default="mic",
                   help="the recordings it replaces: an app's capture preset (default mic)")

    p = verb("listen", "record what the device plays, or its microphone, and say how loud it was", on_device)
    p.add_argument("action", nargs="?", choices=("start", "stop"), help="start: returns once it listens, so that you can cause the sound; stop: ends it and saves (default: listen for --for)")
    p.add_argument("--for", dest="duration", type=_duration, metavar="DURATION", help="how long to listen (5s, 1m)")
    p.add_argument("--source", choices=AUDIO_SOURCES,
                   help="auto (default): playback, or output below Android 13; playback: what apps play; output: everything, with the speakers muted; mic: the microphone, or audio injected with the mic preset")
    p.add_argument("-o", "--out", help="additional new output (with --for or stop); a private canonical copy is retained")

    p = verb("clipboard", "print the device clipboard, or set it", on_device)
    p.add_argument("text", nargs="?", help="put this on the clipboard (omit to print it)")
    p.add_argument("--json", dest="as_json", action="store_true", help="read: the text as a JSON string")

    for name, help in (
        ("scroll", "scroll a node towards a content edge (down reveals content below); says whether there is more"),
        ("swipe", "swipe across a node, the finger moving towards --finger"),
        ("fling", "fling a node towards a content edge, as for scroll, until the content stops (at most 5s)"),
    ):
        p = verb(name, help, on_device, settle)
        p.add_argument("target", help=TARGET_HELP)
        if name == "swipe":
            p.add_argument("--finger", required=True, choices=("up", "down", "left", "right"), help="where the finger moves (up reveals what is below)")
        else:
            p.add_argument("direction", choices=("up", "down", "left", "right"), help="the content to reveal (down: what is below; the finger moves up)")
        p.add_argument("--timeout", type=_command_duration, help="command budget, at most 120s")
        if name != "fling":
            p.add_argument("--percent", type=int, default=80, help="distance across the node, 1..100")

    p = verb("scroll-until", "bounded SDK scroll until a descendant target exists, then print what changed", on_device, changes)
    p.add_argument("target", help="scroll container: " + TARGET_HELP)
    p.add_argument("destination", help="descendant to find: " + TARGET_HELP)
    p.add_argument("--direction", choices=("up", "down", "left", "right"), default="down")
    p.add_argument("--max-scrolls", type=int, default=20, help="1..1000; also bounded by the SDK deadline")
    p.add_argument("--percent", type=int, default=80, help="scroll distance, 1..100")
    p.add_argument("--timeout", type=_command_duration, help="overall SDK loop budget, at most 120s")

    p = verb("drag", "long-press a node, move it onto another node and drop it", on_device, settle)
    p.add_argument("target", help=TARGET_HELP)
    p.add_argument("destination", help="where to drop it: " + TARGET_HELP)
    p.add_argument("--timeout", type=_command_duration, help="command budget, at most 120s")

    p = verb("pinch", "pinch a node open (fingers apart, zoom in) or closed", on_device, settle)
    p.add_argument("target", help=TARGET_HELP)
    p.add_argument("how", choices=PINCHES)
    p.add_argument("--percent", type=int, default=80, help="how far across the node, 1..100 (default 80)")
    p.add_argument("--timeout", type=_command_duration, help="command budget, at most 120s")

    p = verb("key", "press a key: any Android key name (back, home, enter, volume-up, media-play-pause, …) or code:N", on_device, settle)
    p.add_argument("name", nargs="?", help="a key name (`--list` prints them all; 0 .. 9 are the digit keys) or code:N for an Android key code")
    p.add_argument("--list", dest="list_keys", action="store_true", help="print every key name with its code (no device needed)")
    p.add_argument("--long", action="store_true", help="hold each press for the device's long-press timeout (Android's long press)")
    p.add_argument("--duration", type=_duration, help="hold each press this long, 1ms..30s, repeating as a held key does (implies --long)")
    p.add_argument("--count", type=int, default=1, help="press this many times, 1..100")
    p.add_argument("--interval", type=_duration, help="release-to-press gap for counted presses, 40ms..1s (default 100ms)")

    p = verb("panel", "open the notification shade or quick settings (key back closes it)", on_device, settle)
    p.add_argument("name", choices=PANELS)

    p = verb("rotate", "rotate the display and keep it there (auto: back to the sensor)", on_device, settle)
    p.add_argument("how", choices=ROTATIONS)

    p = verb("screen", "screen state, or turn it on/off, or wake it and dismiss a keyguard without a PIN", on_device, settle)
    p.add_argument("action", choices=SCREEN_ACTIONS, nargs="?", help="omit to read the screen and keyguard state")
    p.add_argument("--json", dest="as_json", action="store_true", help="read: screen_on, keyguard_locked, keyguard_secure")

    p = verb("condition", "device conditions (animations, dark mode, font scale, density, network switches, languages, stay awake, accessibility display): print or change until release", on_device)
    p.add_argument("name", choices=CONDITIONS, nargs="?", help="omit to print all")
    p.add_argument("value", nargs="?", help="animations/dark-mode/airplane-mode/wifi/mobile-data/stay-awake/ime-with-hard-keyboard/high-contrast-text/color-inversion/bold-text: on|off; font-scale: 0.5..2.0; density: dpi or reset; locale: comma-separated BCP-47 tags, e.g. fr-FR,en (omit to print)")
    p.add_argument("--json", dest="as_json", action="store_true", help="read: an object keyed by name (switches as booleans)")

    p = verb("avds", "list Android Virtual Devices on the daemon host", common)
    p.add_argument("--json", dest="as_json", action="store_true")
    p = verb("emulator-start", "start an AVD without attaching it; prints the launch id and the serial", common)
    p.add_argument("avd")
    p.add_argument("port", type=int, help="a free console port: even, 5554 to 5682")
    p.add_argument("launch_id", nargs="?", help="a UUID of your own (default: a new one, printed)")
    p.add_argument("--headless", action="store_true")
    p.add_argument("--no-snapshot", action="store_true")
    p = verb("emulator-wait", "wait for an emulator launch to be ready", common)
    p.add_argument("launch_id")
    p.add_argument("--timeout", type=_command_duration, default=120.0)
    p = verb("emulator-stop", "stop a Tap-launched emulator after detaching it", common)
    p.add_argument("launch_id")
    p = verb("emulator-network", "read shaping or set an explicit rate or latency pair", on_device)
    for field in ("upload-bps", "download-bps", "min-ms", "max-ms"):
        p.add_argument(f"--{field}", type=int)
    p = verb("emulator-camera", "set a local PNG or clear an attached emulator's VirtualScene poster", on_device)
    p.add_argument("slot", choices=("wall", "table"))
    p.add_argument("--png", help="local PNG file. Omit to clear")
    p.add_argument("--default-baseline", action="store_true", help="confirm the slot starts with its default poster")
    p = verb("emulator-action", "send a named action to the attached emulator", on_device)
    p.add_argument("action", help="hardware action such as battery-get, sensor-list, or posture")
    p.add_argument("--sensor", default="")
    p.add_argument("--axes", type=float, nargs="+", default=[])
    p.add_argument("--capacity-percent", type=int)
    p.add_argument("--ac-connected", action=argparse.BooleanOptionalAction)
    p.add_argument("--fingerprint-id", type=int, default=0)
    p.add_argument("--phone-number", default="")
    p.add_argument("--message", default="")
    p.add_argument("--posture-id", type=int, default=0)

    p = verb("wifi", "experimental: scan or list Wi-Fi networks, or switch on USB devices and local emulators", on_device)
    p.add_argument("action", choices=("scan", "list", "connect"))
    p.add_argument("ssid", nargs="?", help="connect: exact Wi-Fi network name")
    p.add_argument("--saved", action="store_true", help="list: show saved networks instead of the latest nearby scan results")
    p.add_argument("--wait", action="store_true", help="scan: wait for fresh results and print them")
    p.add_argument("--security", choices=("open", "owe", "wpa2", "wpa3"), help="join with this security type (omit to select a saved network in Settings)")
    p.add_argument("--password-stdin", action="store_true", help="read one password line from stdin, required with wpa2 or wpa3")
    p.add_argument("--timeout", type=_command_duration, help="time to wait for scan results with --wait or verify a connection (default 30s)")

    p = verb("permission", "list the permission dialog's buttons, or press one", on_device, settle)
    p.add_argument("choice", choices=PERMISSION_CHOICES, nargs="?", help="the button to press (omit to list them)")
    p.add_argument("--timeout", type=_command_duration, default=10.0, help="dialog wait/action budget, at most 120s (default 10s)")
    p.add_argument("--accuracy", choices=ACCURACIES, help="pick Precise or Approximate first (location dialog, Android 12+)")
    p.add_argument("--json", dest="as_json", action="store_true", help="list: package_name, choices and accuracies")

    p = verb("toast", "read retained toasts (oldest first, never consumes), or --wait for one", on_device)
    p.add_argument("text", nargs="?", help="part of the toast's text, any case; or what --mode says (omit for any toast)")
    p.add_argument("--mode", choices=MODES, help="how the text matches, case included; regex (RE2) must match the whole toast")
    p.add_argument("--ignore-case", action="store_true", help="with --mode: in any case")
    p.add_argument("--package", help="only this package's toasts (default: any app's)")
    p.add_argument("--wait", action="store_true", help="wait for a matching toast (one shown in the last 3.5 s counts)")
    p.add_argument("--after", metavar="CURSOR", help="read: the toasts after the cursor a previous read printed after next:")
    p.add_argument("--json", dest="as_json", action="store_true", help="read: structured observations and cursor metadata")
    p.add_argument("--timeout", type=_command_duration, help="with --wait only: at most 120s; default 10s")

    p = verb("notification", "list the device's notifications, --wait for one, or open or dismiss one (read as data; the shade stays closed)", on_device, settle)
    p.add_argument("action", choices=NOTIFICATION_ACTIONS, nargs="?", help="omit to list (or --wait)")
    p.add_argument("--wait", action="store_true", help="wait until one matches and print it")
    p.add_argument("--json", dest="as_json", action="store_true", help="list/--wait: the SDK notifications as JSON")
    p.add_argument("--title", help="the notification's title")
    p.add_argument("--text", help="the notification's text")
    p.add_argument("--mode", choices=MODES, help="how title/text match (default exact); regex (RE2) must match the whole string")
    p.add_argument("--ignore-case", action="store_true", help="title/text match in any case")
    p.add_argument("--package", help="only this package's notifications")
    p.add_argument("--button", help="open: press the action button with this title instead")
    p.add_argument("--timeout", type=_command_duration, default=10.0, help="command/wait budget, at most 120s; default 10s")

    p = verb("watch", "print device events as they happen, one per line, until stopped (Ctrl-C), --for ends or the device is detached; or --until-first KIND", on_device)
    p.add_argument("kinds", nargs="*", metavar="KIND", help=f"event kinds, each or comma lists: {', '.join(EVENT_KINDS)} (none with --until-first)")
    p.add_argument("--package", help="only this package's events (default: any app's)")
    p.add_argument("--for", dest="duration", type=_duration, default=None, metavar="DURATION", help="stop after this long (default: until stopped)")
    p.add_argument("--json", dest="as_json", action="store_true", help="one JSON object per line")
    p.add_argument("--until-first", choices=EVENT_KINDS, metavar="KIND", help="wait for the first event of this kind from now on, print it and stop (exit 1 on --timeout)")
    p.add_argument("--text", help="with --until-first: part of the event's text, any case: a toast's message, a window's title or class, a click's label, an edit's text")
    p.add_argument("--timeout", type=_command_duration, default=None, help="with --until-first: at most 120s; default 10s")

    p = verb("wait", "wait until a target is visible (or gone, or exactly one node), then print what changed", on_device, changes)
    p.add_argument("target", help=TARGET_HELP)
    state = p.add_mutually_exclusive_group()
    state.add_argument("--gone", dest="state", action="store_const", const="gone", help="until nothing matches")
    state.add_argument("--one", dest="state", action="store_const", const="one", help="until exactly one node matches")
    state.add_argument("--state", choices=WAIT_STATES, help="visibility, state, text, or count condition")
    state.add_argument(
        "--until", metavar="CONDITION",
        help="until the target's node satisfies CONDITION, in the target grammar: enabled=true,text=Pay or a JSON selector",
    )
    p.add_argument("--value", help="expected text or count for --state text/text-contains/count")
    p.add_argument("--stable-for", type=_command_duration, help="require consecutive matches for this duration")
    p.add_argument("--timeout", type=_command_duration, default=10.0, help="at most 120s; default 10s")

    p = verb("settle", "wait for the screen to stop changing, then print what changed", on_device)
    p.add_argument("--full", action="store_true", help="also print unchanged nodes (=)")
    p.add_argument("--package", help="explicit package; otherwise use the focused app")
    p.add_argument("--stable-for", type=_duration, default=0.5, help="quiet period, 1ms..30s, no greater than timeout")
    p.add_argument("--signal", choices=("tree", "pixels", "all"), default="tree", help="what must stop changing")
    p.add_argument("--timeout", type=_command_duration, default=10.0, help="at most 120s; default 10s")

    p = verb("screenshot", "save a PNG and print its path", on_device)
    p.add_argument("-o", "--out", help="new file, never overwritten (default .tap/agent/<serial>-<time>.png)")
    screenshot_mode = p.add_mutually_exclusive_group()
    screenshot_mode.add_argument("--crop-on", metavar="TARGET", help="crop to one target (selector or @ref)")
    screenshot_mode.add_argument("--overlay-refs", action="store_true", help="label interactive nodes from the paired snapshot")
    p.add_argument("--json", dest="as_json", action="store_true", help="print the path and image geometry as JSON")

    p = verb("evidence", "show the screen as it was when a command failed, by the id its error printed (or a recorded screen, by the id `history` prints), and save its picture", common)
    p.add_argument("evidence_id", metavar="ID")
    p.add_argument("-o", "--out", help="the picture's new file, never overwritten (default .tap/agent/evidence-<ID>.jpg)")
    evidence_mode = p.add_mutually_exclusive_group()
    evidence_mode.add_argument("-i", "--interactive", dest="level", action="store_const", const=render.INTERACTIVE, help="interactive controls only, as in `snapshot`")
    evidence_mode.add_argument("--all", dest="level", action="store_const", const=render.ALL, help="every node, layout containers too")
    evidence_mode.add_argument("--json", dest="as_json", action="store_true", help="the whole evidence as JSON (tap.v1.GetEvidenceResponse)")

    p = verb("record-screens", "record the screen around every input in the server's history (`history` lists them, `evidence ID` shows one), or stop", on_device)
    p.add_argument("state", choices=("on", "off"))
    p.add_argument("--after", action="store_true", help="the screen right after each input too, not only the one it was made on")
    p.add_argument("--waits", action="store_true", help="the screen that ended each wait too")
    p.add_argument("--settle", type=_duration, metavar="DURATION", help="with --after: wait up to DURATION, at most 5s, for the screen to stop changing first")
    p.add_argument("--package", dest="packages", action="append", default=[], help="keep only this app's screens (repeatable)")
    p.add_argument("--no-image", dest="image", action="store_false", help="record without pictures; pictures are never redacted")

    p = verb("capture", "save one evidence bundle (the screen, hierarchy, device/driver logs and activity/window state now, and the device's history as text and JSON); or list, show or clean the bundles taken", on_device)
    p.add_argument("action", nargs="?", choices=("list", "show", "clean"), help="omit to take a bundle; list, show NAME|ID or clean NAME|ID manage the ones taken")
    p.add_argument("target", nargs="?", metavar="NAME|ID", help="show/clean: the bundle's name, or its id (as `capture list -L` shows it)")
    p.add_argument("--name", help="taking: label the new bundle (1..80 letters, digits, dots, dashes, underscores)")
    p.add_argument("-o", "--out", help="new private directory, never overwrite (default .tap/agent/capture-<serial>[-NAME]-<time>)")
    since = p.add_mutually_exclusive_group()
    since.add_argument("--last", metavar="DURATION", help="taking: only the last DURATION of history (default: all that is kept)")
    since.add_argument("--from", dest="start", metavar="TIME", help="taking: history from this ISO time with a time zone")
    taken = p.add_mutually_exclusive_group()
    taken.add_argument("--newer-than", metavar="DURATION", help="list: bundles taken in the last DURATION")
    taken.add_argument("--since", metavar="TIME", help="list: bundles taken since this ISO time with a time zone")
    p.add_argument("-L", "--long", dest="long", action="store_true", help="list: id, folder, parts and failed parts")
    p.add_argument("--older-than", metavar="DURATION", help="clean: every bundle taken longer ago than DURATION")
    p.add_argument("--all", dest="all_captures", action="store_true", help="clean: every bundle")
    p.add_argument("--json", dest="as_json", action="store_true", help="list/show: structured JSON instead of text")

    p = verb("app", "app lifecycle: " + ", ".join(APP_ACTIONS) + " (foreground brings a running app back, background sends it away, visible waits until it owns the focused window)", on_device, settle)
    p.add_argument("action", choices=APP_ACTIONS)
    p.add_argument("package", help="the app's package name, e.g. com.example.app")
    p.add_argument("argument", nargs="?", help="activity (launch), URI (open-link), APK path (install), permission (grant, revoke, granted) or languages (locale: fr-FR,en or system)")
    p.add_argument("--any-app", action="store_true", help="open-link: let any app handle the link, not only this one")
    p.add_argument("--json", dest="as_json", action="store_true", help="reads (granted, running, locale, installed, process): the value as JSON")
    p.add_argument("--timeout", type=_command_duration, help="supported lifecycle/visibility/process actions: at most 120s")
    p.add_argument(
        "--extra",
        action="append",
        default=[],
        metavar="KEY[:TYPE]=VALUE",
        help="launch/cold-launch: an intent extra; TYPE is string (default), int, long, float or bool; repeat for more",
    )

    p = verb("app-data", "debuggable-app private files and SQLite bundles; stop the app explicitly first", on_device)
    p.add_argument("action", choices=APP_DATA_ACTIONS)
    p.add_argument("package", help="the debuggable app's package name")
    p.add_argument("path", nargs="?", default="", help="relative private path, or database basename; list defaults to root")
    p.add_argument("local", nargs="?", help="read/write: local file; export-db/import-db: local bundle directory")
    p.add_argument("--overwrite", action="store_true", help="write/import-db: explicitly replace existing remote data")

    p = verb("history", "what happened: calls, crashes, ANRs and (with --logs) device logs, with this agent's steps; or mark/redact held devices, or keep a named range past retention", common)
    p.add_argument("action", choices=("read", "mark", "redact", "keep"), nargs="?", default="read")
    p.add_argument("value", nargs="?", help="mark NAME, redact REGEX, or keep start|stop|list|clean")
    p.add_argument("name", nargs="?", help="keep start/stop/clean: the kept range's name (or its id, as `history keep list -L` shows it)")
    p.add_argument("-L", "--long", dest="long", action="store_true", help="keep list: state, id, connection, times and disk use")
    p.add_argument("-d", "--device", dest="history_devices", action="append", default=[], metavar="SERIAL", help="only these devices (repeatable); for mark/redact, these held devices")
    p.add_argument("--kept", metavar="NAME", help="only a kept range (`history keep start`), also after its session ended")
    start = p.add_argument_group("where to start (one; default: the newest entries)")
    start.add_argument("--from", dest="start", metavar="TIME", help="from this ISO time with a time zone, e.g. 2026-11-21T12:00:00Z")
    start.add_argument("--last", metavar="DURATION", help="everything in the last DURATION, e.g. 30s or 5m")
    start.add_argument("--since-marker", metavar="NAME", help="from the newest marker NAME (`history mark`)")
    start.add_argument("--step", metavar="STEP", help="one step, by the cursor or id history prints, with its device-log span")
    start.add_argument("--last-action", action="store_true", help="from the start of the newest step")
    start.add_argument("--after", metavar="POSITION", help="the next page: the position a previous history printed after next: or older:")
    p.add_argument("--until", metavar="TIME", help="up to this ISO time (excluded)")
    p.add_argument("--until-marker", metavar="NAME", help="through the newest marker NAME")
    p.add_argument("--logs", action="store_true", help="add the device logs (any log filter below implies it)")
    p.add_argument("--package", dest="packages", action="append", default=[], help="only this app's log lines (repeatable)")
    p.add_argument("--priority", help="log lines at least this severe: verbose, debug, info, warn, error, fatal")
    p.add_argument("--tag", dest="tags", action="append", default=[], help="only log lines with this tag (repeatable)")
    p.add_argument("--grep", metavar="REGEX", help="only log lines whose message matches (Java regex)")
    p.add_argument("--no-actions", dest="actions", action="store_false", help="leave Tap's own action entries out of the logs")
    p.add_argument("--driver-lines", action="store_true", help="keep the Tap driver's own logcat lines")
    p.add_argument("--details", action="store_true", help="show crash and ANR stack traces")
    p.add_argument("--save-screens", metavar="DIR", help="write the page's recorded screens (`record-screens on`) to DIR, as JSON and JPEG")
    p.add_argument("--limit", type=int, default=200, metavar="N", help="at most N server entries per page, 1 to 5000 (default 200); a step's calls print as its one line")
    p.add_argument("--json", dest="as_json", action="store_true", help="JSON (tap-history/2) instead of text, on stdout; keep list: the kept ranges")

    p = verb("map", "ask the app maps the server keeps: which screens an app has, how to come to one, where the device is, what a crawl left out; or save this session's recorded screens as a map", on_device)
    p.add_argument("action", nargs="?", default="list", choices=MAP_ACTIONS, help="list: the saved maps (default); show: the screens, or one; path: how to come to a screen; where: the device's screen; blocked: what a crawl did not open and why; save: this session's screens (`record-screens on`)")
    p.add_argument("value", nargs="?", metavar="NAME", help="show/path/blocked: a screen, by its name or words that only it has; save: the map (a new name makes one)")
    p.add_argument("--map", dest="map_name", metavar="MAP", help="the saved map; needed only when there are several")
    p.add_argument("--this-session", action="store_true", help="the screens this session recorded, saved or not")
    p.add_argument("--from", dest="from_screen", metavar="SCREEN", help="path: from this screen instead of the launch")
    p.add_argument("--here", action="store_true", help="path: from the screen the device shows")
    p.add_argument("--package", metavar="PKG", help="save, --this-session: the app (default: the one the session launched)")

    p = verb("run", "run a Python file, inline code, or stdin against a device", common)
    p.usage = "%(prog)s [options] (FILE.py | - | -c CODE) [ARGS ...]\n       %(prog)s variables"
    p.epilog = ("Use 'tap-agent run variables' to list the Python bindings. "
                "When several devices are attached, use devices or select a primary device with --device.")
    p.add_argument("-d", "--device", help="serial to attach or select as the primary device")
    p.add_argument("-c", dest="code", metavar="CODE", help="inline Python")
    p.add_argument("--for", dest="duration", type=_duration, default=DEFAULT_RUN_TIMEOUT, metavar="DURATION",
                   help="time limit for Python (default 5m)")
    p.add_argument("--settle", action="store_true", help="print what changed on screen after the script")
    p.add_argument("--keep", action="store_true", help="keep the device attached to the named session")
    p.add_argument("script_args", nargs=argparse.REMAINDER, metavar="SCRIPT [ARGS ...]",
                   help="Python file or - for stdin, followed by script arguments. "
                        "With -c, use -- before flag-like arguments. Use variables to list bindings.")

    p = verb("mcp", "run the MCP server on stdio (same sessions as the CLI)")
    p.add_argument("--allow-run", action="store_true", help="enable run_python, which executes Python on this host")
    p = verb("skill", "print the agent skill (SKILL.md) or one of its reference topics, or install the skill")
    p.add_argument("topic", nargs="?", choices=[*skill_topics(), "install"],
                   help="a reference topic of the skill; install: write SKILL.md where an agent reads skills "
                        "(default: .claude/skills in the current directory)")
    where = p.add_mutually_exclusive_group()
    where.add_argument("--user", action="store_true", help="install: into ~/.claude/skills, for every project")
    where.add_argument("--dir", dest="skills_dir", metavar="DIR", help="install: into this skills folder, for other agents")
    return root


# Verbs after which no app deaths are reported: they need no device or session (history
# and the inventory work without one), end the session, or report deaths themselves.
UNREPORTED = frozenset({"do", "replay", "watch", "attach", "sessions", "release", "devices", "server-info", "history", "map", "deaths", "evidence", "analyze", "avds", "emulator-start", "emulator-wait", "emulator-stop"})


def _reports_screen(args: argparse.Namespace) -> bool:
    """Whether to print what the step changed: asked for, or by default when it is an input, a wait or a scroll loop."""
    asked = getattr(args, "settle", False)
    if asked is not None:
        return asked
    if args.verb == "key":
        return not args.list_keys
    if args.verb == "app":
        return args.action in APP_SETTLES
    if args.verb == "action":
        return args.name is not None
    if args.verb in ("keyboard", "screen", "notification"):
        return args.action is not None
    return args.verb != "permission" or args.choice is not None


def run(args: argparse.Namespace, agent: Agent) -> str:
    v = args.verb
    device = getattr(args, "device", None)
    settle = _reports_screen(args)
    if v == "do":
        from . import routines, steps

        if args.save is not None:
            return routines.save(agent, args.save, args.steps, about=args.about, values=routines.parse_values(args.values), device=device)
        if args.about or args.values:
            raise UsageError("--about and --value go with --save")
        return steps.run(agent, args.steps, device)
    if v == "replay":
        from . import routines

        return routines.replay(agent, args.name, values=routines.parse_values(args.values), device=device)
    if v == "attach":
        return agent.attach(
            args.serial, idle=args.idle, wait_for_device=args.wait_for_device, inspect_quarantined=args.inspect_quarantined,
            driver_start=args.driver_start, evidence=args.evidence, evidence_image=args.evidence_image, learn=args.learn,
        )
    if v == "sessions":
        return agent.sessions(as_json=args.as_json)
    if v == "release":
        return agent.release()
    if v == "devices":
        if args.action is None:  # argparse gives a lone word to action, so serial is None here
            return agent.devices(as_json=args.as_json)
        if args.as_json:
            raise UsageError("--json goes with the device list")
        if args.serial is None:
            raise UsageError("devices unquarantine needs the device's SERIAL")
        return agent.unquarantine(args.serial)
    if v == "detach":
        return agent.detach(device)
    if v == "server-info":
        return agent.server_info(as_json=args.as_json)
    if v == "device-info":
        return agent.device_info(device, as_json=args.as_json)
    if v == "activity-stack":
        return agent._android_system("activity_stack", device)
    if v in {"fragment-stack", "list-services", "list-jobs", "list-alarms", "list-exit-reasons", "list-wake-locks", "audio-usage",
             "list-location-requests", "list-sensor-listeners", "list-app-ops"}:
        return agent._android_system(v.replace("-", "_"), device, package_name=args.package_name)
    if v == "kill-background-app":
        return agent._android_system("kill_background_app", device, package_name=args.package_name)
    if v == "run-job":
        return agent._android_system("run_job", device, package_name=args.package_name, job_id=args.job_id, namespace=args.namespace, force=args.force)
    if v == "set-doze":
        return agent._android_system("set_doze", device, enabled=args.enabled == "true")
    if v == "set-standby-bucket":
        return agent._android_system("set_standby_bucket", device, package_name=args.package_name, bucket=args.bucket)
    if v == "unplug-battery":
        return agent._android_system("unplug_battery", device)
    if v == "set-battery-level":
        return agent._android_system("set_battery_level", device, percent=args.percent)
    if v == "send-trim-memory":
        return agent._android_system("send_trim_memory", device, package_name=args.package_name, level=args.level, process_suffix=args.process_suffix)
    if v in {"start-intent-activity", "send-broadcast", "start-intent-service", "stop-intent-service"}:
        try:
            intent = json.loads(args.intent)
        except ValueError:
            raise UsageError("Intent must be a JSON object") from None
        if not isinstance(intent, dict):
            raise UsageError("Intent must be a JSON object")
        fields = {"foreground": args.foreground} if v == "start-intent-service" else {}
        return agent._android_system(v.replace("-", "_"), device, intent=intent, **fields)
    if v == "capabilities":
        return agent.capabilities(device, as_json=args.as_json)
    if v == "deaths":
        if args.wait:
            if args.trace is not None or args.as_json:
                raise UsageError("--wait does not take --trace or --json")
            return agent.wait_for_death(device, package=args.package, all_apps=args.all_apps, timeout=args.timeout)
        if args.timeout is not None:
            raise UsageError("--timeout needs --wait")
        return agent.deaths(device, package=args.package, all_apps=args.all_apps, trace=args.trace, as_json=args.as_json)
    if v == "media-record":
        return agent.recording(args.action, device, video=args.video, audio=args.audio, seconds=args.duration, max_size=args.max_size, out=args.out)
    if v == "perf":
        return agent.perf(args.action, args.package, device, frames=args.frames, frame_interval=args.frame_interval, memory_interval=args.memory_interval, process_interval=args.process_interval, max_seconds=args.duration, out=args.out, as_json=args.as_json)
    if v == "profile":
        return agent.profile(args.action, args.package, device, method_trace=args.method_trace, frequency_hz=args.frequency_hz, event=args.event, call_graph=args.call_graph, max_seconds=args.duration, sampling_interval_us=args.sampling_interval_us, every_call=args.every_call, out=args.out)
    if v == "analyze":
        return agent.analyze(
            args.kind, args.file, startups=args.startups, frames_of=args.frames_of, heap_classes=args.heap_classes, heap=args.heap,
            include_unreachable=args.include_unreachable, heap_package=args.heap_package, sql=args.sql, retained_size=args.retained_size, mapping=args.mapping,
            event=args.event, main_thread=args.main_thread,
            as_json=args.as_json,
        )
    if v == "heap":
        return agent.heap(args.package, device, collect_garbage=args.collect_garbage, out=args.out)
    if v == "trace":
        return agent.trace(args.action, device, app_packages=args.app_packages, categories=args.categories, buffer_size_kb=args.buffer_size_kb, max_seconds=args.duration, config=args.config, out=args.out, native_heap=args.native_heap, java_heap=args.java_heap, heap_sampling_bytes=args.heap_sampling_bytes)
    if v == "snapshot":
        return agent.snapshot(device, args.level or render.DEFAULT, as_json=args.as_json,
                              package=args.package, window=args.window, keyboard=args.keyboard,
                              system_bars=args.system_bars)
    if v == "exists":
        return agent.exists(args.target, device, args.timeout, reachable=args.reachable, as_json=args.as_json)
    if v in ("inspect", "count"):
        return getattr(agent, v)(args.target, device, args.timeout, as_json=args.as_json)
    if v == "elements":
        return agent.elements(args.target, device, args.timeout, texts=args.texts, as_json=args.as_json)
    if v == "tap":
        return agent.tap(args.target, device, long=args.long, settle=settle, double=args.double,
                         outside_panel=args.outside_panel, allow_reach_below=args.allow_reach_below,
                         count=args.count, interval=args.interval, duration=args.duration, timeout=args.timeout)
    if v == "fill":
        return agent.fill(args.target, args.text, device, settle=settle, sensitive=args.sensitive, timeout=args.timeout)
    if v == "type":
        return agent.type(args.text, device, settle=settle, sensitive=args.sensitive, target=args.target, await_focus=args.await_focus, timeout=args.timeout, focus_timeout=args.focus_timeout)
    if v == "clear":
        return agent.clear(args.target, device, settle=settle, timeout=args.timeout)
    if v == "submit":
        return agent.submit(args.target, device, settle=settle, timeout=args.timeout)
    if v == "action":
        return agent.action(args.target, args.name, device, custom=args.custom, settle=settle, timeout=args.timeout, as_json=args.as_json)
    if v == "progress":
        return agent.progress(args.target, args.value, device, settle=settle, timeout=args.timeout)
    if v == "keyboard":
        return agent.keyboard(args.action, device, settle=settle, as_json=args.as_json)
    if v == "location":
        return agent.location(args.latitude, args.longitude, args.accuracy, device, altitude=args.altitude)
    if v == "activity":
        return agent.activity(device, as_json=args.as_json)
    if v == "push":
        return agent.push(args.local, args.device_path, device)
    if v == "pull":
        return agent.pull(args.device_path, args.out, device)
    if v == "media":
        return agent.media(args.local, args.name, device)
    if v == "mic":
        action, *local = args.local if len(args.local) > 1 or args.local[0] in ("start", "stop", "status") else ("play", *args.local)
        if action not in ("play", "start", "stop", "status") or len(local) != (action in ("play", "start")):
            raise AgentError("use `mic WAV`, `mic start WAV`, `mic status` or `mic stop`", EXIT_USAGE)
        if action == "play":
            return agent.play_microphone(local[0], args.preset, device)
        return agent.microphone(action, *(local or [None]), args.preset, device)
    if v == "listen":
        return agent.listen(args.action, seconds=args.duration, source=args.source, device=device, out=args.out)
    if v == "clipboard":
        return agent.clipboard(args.text, device, as_json=args.as_json)
    if v == "notification":
        return agent.notification(
            args.action, args.title, args.text, device, mode=args.mode, ignore_case=args.ignore_case, package=args.package,
            button=args.button, timeout=args.timeout, settle=settle, wait=args.wait, as_json=args.as_json,
        )
    if v == "toast":
        return agent.toast(args.text, device, mode=args.mode, ignore_case=args.ignore_case, package=args.package, timeout=args.timeout,
                           wait=args.wait, after=args.after, as_json=args.as_json)
    if v == "scroll":
        return agent.scroll(args.target, args.direction, device, settle=settle, percent=args.percent, timeout=args.timeout)
    if v == "swipe":
        return agent.swipe(args.target, args.finger, device, settle=settle, percent=args.percent, timeout=args.timeout)
    if v == "fling":
        return agent.fling(args.target, args.direction, device, settle=settle, timeout=args.timeout)
    if v == "scroll-until":
        return agent.scroll_until(args.target, args.destination, args.direction, device, settle, max_scrolls=args.max_scrolls, percent=args.percent, timeout=args.timeout)
    if v == "drag":
        return agent.drag(args.target, args.destination, device, settle=settle, timeout=args.timeout)
    if v == "pinch":
        return agent.pinch(args.target, args.how, args.percent, device, settle=settle, timeout=args.timeout)
    if v == "key":
        return agent.key(args.name, device, settle=settle, list_keys=args.list_keys, long=args.long, duration=args.duration,
                         count=args.count, interval=args.interval)
    if v == "panel":
        return agent.panel(args.name, device, settle=settle)
    if v == "rotate":
        return agent.rotate(args.how, device, settle=settle)
    if v == "condition":
        return agent.condition(args.name, args.value, device, as_json=args.as_json)
    if v == "avds":
        return agent.avds(as_json=args.as_json)
    if v == "emulator-start":
        return agent.emulator_start(args.avd, args.port, launch_id=args.launch_id, headless=args.headless, no_snapshot=args.no_snapshot)
    if v == "emulator-wait":
        return agent.emulator_wait(args.launch_id, timeout=args.timeout)
    if v == "emulator-stop":
        return agent.emulator_stop(args.launch_id)
    if v == "emulator-network":
        return agent.emulator_network(device, upload_bps=args.upload_bps, download_bps=args.download_bps, min_ms=args.min_ms, max_ms=args.max_ms)
    if v == "emulator-camera":
        png = None
        if args.png is not None:
            try:
                with open(args.png, "rb") as source:
                    png = source.read(2 * 1024 * 1024 + 1)
            except OSError as error:
                raise AgentError(str(error)) from error
            if len(png) > 2 * 1024 * 1024:
                raise UsageError("camera PNG must be at most 2 MiB")
        return agent.emulator_camera(args.slot, device, png=png, default_baseline=args.default_baseline)
    if v == "emulator-action":
        return agent.emulator_action(args.action, device, sensor=args.sensor, axes=args.axes,
            capacity_percent=args.capacity_percent, ac_connected=args.ac_connected, fingerprint_id=args.fingerprint_id,
            phone_number=args.phone_number, message=args.message, posture_id=args.posture_id)
    if v == "wifi":
        if args.action != "connect" and (args.ssid is not None or args.security is not None or args.password_stdin):
            raise UsageError("SSID, --security and --password-stdin apply to wifi connect")
        if args.saved and args.action != "list":
            raise UsageError("--saved applies to wifi list")
        if args.wait and args.action != "scan":
            raise UsageError("--wait applies to wifi scan")
        if args.timeout is not None and args.action != "connect" and not args.wait:
            raise UsageError("--timeout requires wifi connect or wifi scan --wait")
        timeout = 30.0 if args.timeout is None else args.timeout
        if args.action == "scan":
            return agent.scan_wifi(device, wait_timeout=timeout if args.wait else None)
        if args.action == "list":
            return agent.wifi_networks(device, saved=args.saved)
        if args.ssid is None:
            raise UsageError("wifi connect requires an SSID")
        secured = args.security in ("wpa2", "wpa3")
        if secured != args.password_stdin:
            raise UsageError("--password-stdin is required for wpa2 or wpa3 and applies only to those security types")
        password = sys.stdin.readline().removesuffix("\n") if secured else None
        return agent.connect_wifi(args.ssid, device, security=args.security, password=password, timeout=timeout)
    if v == "screen":
        return agent.screen(args.action, device, settle=settle, as_json=args.as_json)
    if v == "permission":
        return agent.permission(args.choice, device, args.timeout, settle=settle, accuracy=args.accuracy, as_json=args.as_json)
    if v == "wait":
        return agent.wait(args.target, device, args.state or "visible", args.timeout, value=args.value, until=args.until, stable_for=args.stable_for, settle=settle)
    if v == "watch":  # --until-first; a plain watch streams from main
        if args.duration is not None or args.as_json or args.kinds:
            raise UsageError("--until-first KIND prints one event: it takes no other KIND, --for or --json")
        return agent.watch_first(args.until_first, args.text, device, package=args.package,
                                 timeout=DEFAULT_WAIT if args.timeout is None else args.timeout)
    if v == "settle":
        return agent.settle(device, full=args.full, timeout=args.timeout, package=args.package, stable_for=args.stable_for, signal=args.signal)
    if v == "screenshot":
        result = agent.screenshot_export(device, args.out, crop_on=args.crop_on, overlay_refs=args.overlay_refs)
        return json_text(result.metadata()) if args.as_json else result.text()
    if v == "evidence":
        shown = agent.evidence(args.evidence_id, args.out, level=args.level or render.DEFAULT)
        return json_text(shown.metadata()) if args.as_json else shown.text()
    if v == "record-screens":
        return agent.record_screens(args.state, device, after=args.after, waits=args.waits, settle=args.settle, packages=args.packages, image=args.image)
    if v == "capture":
        if args.action is not None and args.name is not None:
            raise UsageError(f"--name labels a new bundle; capture {args.action} takes NAME|ID")
        return agent.capture(args.action, args.target if args.action else args.name, device, args.out, last=args.last, start=args.start,
            long=args.long, older_than=args.older_than, all_captures=args.all_captures, as_json=args.as_json,
            newer_than=args.newer_than, since=args.since)
    if v == "map":
        return agent.map(args.action, args.value, map_name=args.map_name, this_session=args.this_session, from_screen=args.from_screen,
            here=args.here, package=args.package, device=device)
    if v == "history":
        return agent.history(args.action, args.value, start=args.start, until=args.until, last=args.last, limit=args.limit,
            logs=args.logs, as_json=args.as_json, details=args.details, devices=args.history_devices, packages=args.packages,
            priority=args.priority, tags=args.tags, grep=args.grep, actions=args.actions, driver_lines=args.driver_lines,
            since_marker=args.since_marker, until_marker=args.until_marker, step=args.step, last_action=args.last_action,
            kept=args.kept, after=args.after, name=args.name, long=args.long, save_screens=args.save_screens)
    if v == "app-data":
        return agent.app_data(args.action, args.package, args.path, args.local, device, overwrite=args.overwrite)
    if v == "app":
        return agent.app(args.action, args.package, args.argument, device, any_app=args.any_app, extras=args.extra, timeout=args.timeout, as_json=args.as_json, settle=settle)
    raise AssertionError(v)


def _observed(args: argparse.Namespace, agent: Agent) -> str:
    """The step, with the device events it causes when it was asked for them."""
    return agent.observing_events(
        lambda: run(args, agent), device=getattr(args, "device", None), events=getattr(args, "events", ()),
        expect=getattr(args, "expect_events", ()), timeout=getattr(args, "event_timeout", None),
    )


def skill_topics() -> list[str]:
    folder = resources.files("tap_agent").joinpath("skill")
    return sorted(entry.name.removesuffix(".md") for entry in folder.iterdir() if entry.name.endswith(".md"))


def skill_text(topic: str | None = None) -> str:
    """The skill an agent is given, or one of the reference topics it asks for."""
    root = resources.files("tap_agent")
    page = root.joinpath("skill", f"{topic}.md") if topic else root.joinpath("SKILL.md")
    return page.read_text(encoding="utf-8")


def install_skill(folder: Path) -> str:
    """Write the skill into an agent's skills folder, replacing an older copy, and say what was done.

    Only the core is written: the topics are read from the installed CLI, so they never go stale.
    """
    target = folder / "tap-android" / "SKILL.md"
    text = skill_text()
    try:
        old = target.read_text(encoding="utf-8") if target.exists() else None
        if old == text:
            return f"already up to date: {target}"
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text, encoding="utf-8")
    except (OSError, UnicodeError) as error:
        raise UsageError(f"cannot write {target}: {error}") from error
    return f"{'installed' if old is None else 'updated'}: {target}"


def _skill(args: argparse.Namespace) -> str:
    if args.topic != "install":
        if args.user or args.skills_dir is not None:
            raise UsageError("--user and --dir go with skill install")
        return skill_text(args.topic)
    if args.skills_dir is not None:
        folder = Path(args.skills_dir).expanduser()
    else:
        folder = (Path.home() if args.user else Path.cwd()) / ".claude" / "skills"
    return install_skill(folder) + "\n"


def main(argv: Sequence[str] | None = None) -> int:
    args = parser().parse_args(argv)
    if args.verb == "mcp":
        from .mcp_server import serve

        serve(allow_run=args.allow_run)
        return EXIT_OK
    if args.verb == "skill":
        try:
            print(_skill(args), end="")
        except UsageError as error:
            print(f"error: {error}", file=sys.stderr)
            return EXIT_USAGE
        return EXIT_OK
    agent = Agent(args.session)
    try:
        if args.verb == "run":
            parts = args.script_args
            if parts[:1] == ["--"]:
                parts = parts[1:]
            if args.code is None and parts[:1] == ["variables"]:
                if len(parts) > 1:
                    raise UsageError("run variables takes no script arguments")
                print(RUN_VARIABLES, end="")
                return EXIT_OK
            if args.code is not None:
                path, code = None, args.code
            elif parts:
                path, *parts = parts
                code = None
            else:
                raise UsageError("run needs a Python file, -c CODE, or - for stdin")
            stdin_source = path == "-"
            if stdin_source:
                path, code = None, sys.stdin.buffer.read()
            result = run_python(
                agent, code=code, path=path, args=parts, device=args.device, timeout=args.duration,
                settle=args.settle, keep=args.keep, stdin_source=stdin_source,
            )
            print(result.summary, file=sys.stderr)
            return result.exit_code
        if args.verb == "goal":
            outcome = goals.run(
                agent, args.goal, app=args.app, device=args.device, saved=args.saved, harness=args.harness, model=args.model,
                effort=args.effort, timeout=args.timeout, say=lambda line: print(line, file=sys.stderr, flush=True),
            )
            print(json_text(outcome) if args.as_json else outcome.text())
            return outcome.exit_code
        if args.verb == "key" and args.list_keys:
            # A table, not a step: no server, device or death report, so it works without `tap start`.
            print(run(args, agent))
            return EXIT_OK
        if args.verb == "watch" and not args.until_first:
            if args.text is not None or args.timeout is not None:
                raise UsageError("--text and --timeout go with --until-first")
            if not args.kinds:
                raise UsageError(f"watch needs a KIND ({', '.join(EVENT_KINDS)}), or --until-first KIND")
            for line in agent.watch(args.kinds, getattr(args, "device", None), package=args.package, duration=args.duration, as_json=args.as_json):
                print(line, flush=True)
            return EXIT_OK
        if args.verb in UNREPORTED:
            print(run(args, agent))
        else:
            print(agent.reporting_deaths(lambda: _observed(args, agent), expect=getattr(args, "expect_death", False)))
        sys.stdout.flush()
        return EXIT_OK
    except KeyboardInterrupt:
        if args.verb == "watch":
            return EXIT_OK  # the way to stop a watch without --for
        raise
    except BrokenPipeError:
        # The reader went away (`history | head`): not an error of ours. Point stdout at nothing so
        # the interpreter's own flush at exit does not fail again.
        os.dup2(os.open(os.devnull, os.O_WRONLY), sys.stdout.fileno())
        return EXIT_OK
    except AppDiedStep as died:
        # The step ran: its output goes where a step's output goes, the exit code says the app died.
        print(died)
        return died.exit_code
    except AgentError as error:
        print(f"error: {error}", file=sys.stderr)
        if error.evidence is not None:
            print(json.dumps({"command_evidence": error.evidence.to_dict()}), file=sys.stderr)
        return error.exit_code
    except UsageError as error:
        print(f"error: {error}", file=sys.stderr)
        return EXIT_USAGE
    finally:
        agent.close()
