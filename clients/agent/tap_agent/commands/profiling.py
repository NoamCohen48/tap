"""Measuring an app, and reading what was measured."""

from typing import Annotated, Any, Literal

from ..core import Agent
from .common import Device, whole_seconds
from .media import Out
from .registry import Arg, command

SavedOut = Annotated[str | None, Arg("Additional new local output; a private canonical copy is retained.", flags=("-o", "--out"), mcp_name="path")]


def _ends_after(help: str) -> Arg:
    return Arg(help, mcp_name="max_seconds", flags=("--for",), metavar="DURATION", parse=whole_seconds, ge=1, le=3600, cli_help=f"{help} (at most 1h)")


def _every(help: str, **limits: Any) -> Arg:
    return Arg(help, unit="seconds", **limits)


@command("perf", help="Capture an app's frame timings, memory and CPU; stop saves it and prints a summary")
def perf(
    agent: Agent, device: Device, action: Literal["start", "stop"], package: Annotated[str | None, Arg("Start: the app to sample.")] = None, *,
    frames: Annotated[bool, Arg("Start: read frame timings (gfxinfo framestats).", cli_help="Start: do not read frame timings (gfxinfo)")] = True,
    frame_interval: Annotated[float | None, _every("Start: read frames this often, 500ms by default.", ge=.1, le=2)] = None,
    memory_interval: Annotated[float | None, _every("Start: meminfo this often; off by default, and each dump costs the app time.", ge=.25, le=60)] = None,
    process_interval: Annotated[float | None, _every("Start: /proc CPU time, threads and RSS this often; off by default.", ge=.05, le=60)] = None,
    duration: Annotated[int | None, _ends_after("Start: sampling ends by itself after this long, 10 minutes by default")] = None,
    out: Out = None, as_json: Annotated[bool, Arg("Stop: the summary as JSON.", flags=("--json",))] = False,
):
    """Performance capture of one app on an agent-owned device, nothing added to the app:
    per-frame render timings (Views/Compose, not SurfaceView/GL), meminfo and /proc samples,
    process restarts. Stop saves the whole capture as JSON privately and returns a summary
    (frame percentiles, memory first/last/peak, CPU). It measures; budgets are yours. Never
    replay start/stop on failure. One capture per device at a time."""
    return agent.perf(action, package, device, frames=frames, frame_interval=frame_interval, memory_interval=memory_interval,
                      process_interval=process_interval, max_seconds=duration, out=out, as_json=as_json)


@command("trace", help="Record a Perfetto system trace and save it privately on stop")
def trace(
    agent: Agent, device: Device, action: Literal["start", "stop"], *,
    app_packages: Annotated[list[str], Arg("Start: also record these apps' trace sections (android.os.Trace).",
                                           cli_help="Start: also record this app's trace sections (android.os.Trace); repeatable", flags=("--app",), metavar="PACKAGE")] = [],  # noqa: B006
    categories: Annotated[list[str], Arg("Start: atrace categories in place of the defaults (am, wm, gfx, view, input, dalvik, binder_driver, res).",
                                         cli_help="Start: an atrace category in place of the defaults (am wm gfx view input dalvik binder_driver res); repeatable",
                                         flags=("--category",), metavar="NAME")] = [],  # noqa: B006
    buffer_size_kb: Annotated[int | None, Arg("Start: ring buffer size, 32768 by default.", flags=("--buffer-kb",), metavar="KB", ge=1024, le=524288)] = None,
    duration: Annotated[int | None, _ends_after("Start: perfetto ends the trace by itself after this long, 60 seconds by default")] = None,
    config: Annotated[str | None, Arg("Start: path of a Perfetto text config file in place of Tap's; it must set duration_ms.", metavar="FILE")] = None,
    native_heap: Annotated[list[str], Arg(
        "Start: sample these apps' native allocations with heapprofd (Android 10+, profileable or debuggable apps); the profile is written as the trace ends.",
        cli_help="Start: sample this app's native allocations with heapprofd (Android 10+, profileable or debuggable app); repeatable", metavar="PACKAGE")] = [],  # noqa: B006
    java_heap: Annotated[list[str], Arg("Start: dump these apps' Java heap graphs as the trace starts (Android 11+, profileable or debuggable apps).",
                                        cli_help="Start: dump this app's Java heap graph as the trace starts (Android 11+, profileable or debuggable app); repeatable", metavar="PACKAGE")] = [],  # noqa: B006
    heap_sampling_bytes: Annotated[int | None, Arg("Start: one heapprofd sample per this many allocated bytes on average, 4096 by default.", metavar="BYTES", ge=1, le=16777216)] = None,
    out: Out = None,
):
    """A Perfetto system trace of an agent-owned device (Android 10+): scheduling, CPU
    frequency, Android's trace sections, process names and the frame timeline (Android 12+).
    Stop saves the verified .perfetto-trace privately; open it in ui.perfetto.dev or
    trace_processor. Never replay start/stop on failure. One trace per device at a time."""
    return agent.trace(action, device, app_packages=app_packages, categories=categories, buffer_size_kb=buffer_size_kb, max_seconds=duration,
                       config=config, out=out, native_heap=native_heap, java_heap=java_heap, heap_sampling_bytes=heap_sampling_bytes)


@command("profile", help="Profile an app's CPU (simpleperf, or ART's method tracer) and save it privately on stop")
def profile(
    agent: Agent, device: Device, action: Literal["start", "stop"], package: Annotated[str | None, Arg("Start: the profileable or debuggable app.")] = None, *,
    method_trace: Annotated[bool, Arg("Start: ART's method tracer on the app's main process (Java/Kotlin only) instead of simpleperf.")] = False,
    frequency_hz: Annotated[int | None, Arg("Start: simpleperf samples per second, 1000 by default.", flags=("--frequency",), metavar="HZ", ge=1, le=20000)] = None,
    event: Annotated[str | None, Arg("Start: the perf event simpleperf samples, cpu-clock by default.")] = None,
    call_graph: Annotated[Literal["dwarf", "frame_pointer", "none"] | None, Arg("Start: how simpleperf unwinds stacks, dwarf by default.")] = None,
    duration: Annotated[int | None, _ends_after("Start: simpleperf ends the profile by itself after this long, 60 seconds by default")] = None,
    sampling_interval_us: Annotated[int | None, Arg("Start: method trace sampling interval in microseconds, 1000 by default.", flags=("--interval-us",), metavar="US", ge=100, le=1000000)] = None,
    every_call: Annotated[bool, Arg("Start: trace every method call instead of sampling; the app runs much slower.")] = False,
    out: Out = None,
):
    """An app CPU profile on an agent-owned device (Android 10+, a profileable or debuggable
    app): simpleperf's sampled native and Java call stacks (.perf.data), or ART's method trace
    (.trace). Stop saves the verified file privately. Never replay start/stop on failure.
    One profile per device at a time."""
    return agent.profile(action, package, device, method_trace=method_trace, frequency_hz=frequency_hz, event=event, call_graph=call_graph,
                         max_seconds=duration, sampling_interval_us=sampling_interval_us, every_call=every_call, out=out)


@command("heap", help="Dump a debuggable app's Java heap (Android 10+) and save it privately")
def heap(
    agent: Agent, device: Device, package: Annotated[str, Arg("The debuggable app whose Java heap to dump.")], *,
    collect_garbage: Annotated[bool, Arg("Run a garbage collection first, so only reachable objects are dumped.", flags=("--gc",))] = False,
    out: SavedOut = None,
):
    """A Java heap dump (hprof) of a debuggable app on an agent-owned device (Android 10+, or
    any app on a userdebug/eng build). The app pauses while Android writes it. Open it in
    ui.perfetto.dev or Android Studio. Not retried on failure."""
    return agent.heap(package, device, collect_garbage=collect_garbage, out=out)


@command("analyze", help="Analyse a local trace, heap dump or CPU profile on the Tap server (Trace Processor, Shark, simpleperf)", deaths=False)
def analyze(
    agent: Agent,
    kind: Annotated[Literal["trace", "leaks", "profile"], Arg(
        "trace: Trace Processor queries over a system trace, method trace or heap dump; leaks: Shark's leak search over an Android heap dump; "
        "profile: the busiest functions and threads of a simpleperf profile.")],
    path: Annotated[str, Arg("The local file: a saved trace, profile (.trace, .perf.data) or heap dump (.hprof).")], *,
    startups: Annotated[bool, Arg("trace: every app startup with its time to initial and full display.")] = False,
    frames_of: Annotated[list[str], Arg("trace: apps whose frames and jank to report (Android 12+).",
                                        cli_help="trace: this app's frames and their jank (Android 12+); repeatable", flags=("--frames",), metavar="PACKAGE")] = [],  # noqa: B006
    heap_classes: Annotated[bool, Arg("trace: instances and bytes per class of a heap dump or heap graph.")] = False,
    heap: Annotated[Literal["app", "zygote", "image", "all"], Arg("trace: the heap {heap_classes} counts.")] = "app",
    include_unreachable: Annotated[bool, Arg("trace: {heap_classes} counts uncollected garbage too.", flags=("--unreachable",))] = False,
    heap_package: Annotated[str | None, Arg("trace: {heap_classes} of this process only (a trace's heap graph; an hprof names no process).", metavar="PACKAGE")] = None,
    sql: Annotated[list[str], Arg("trace: PerfettoSQL queries, run in order; each may INCLUDE PERFETTO MODULE.",
                                  cli_help="trace: a PerfettoSQL query; repeatable, run in order", metavar="SQL")] = [],  # noqa: B006
    retained_size: Annotated[bool, Arg("leaks: compute what each leak retains (slower).", cli_help="leaks: skip computing what each leak retains (faster)")] = True,
    mapping: Annotated[str | None, Arg("The build's R8 / ProGuard mapping.txt: original names in leaks, {heap_classes} and profile.", metavar="FILE")] = None,
    event: Annotated[str, Arg("profile: the event to sum when several were recorded; the first by default.")] = "",
    main_thread: Annotated[bool, Arg("profile: only the app's main (UI) thread.")] = False,
    as_json: Annotated[bool, Arg("The whole result as JSON instead of a text summary.", flags=("--json",))] = False,
):
    """Analyse a local trace, heap dump or CPU profile on the Tap server: startups, frames and jank, heap
    classes and SQL through Perfetto's Trace Processor (the server needs --trace-processor or
    trace_processor_shell on its PATH), leaked activities, fragments and views with Shark, or a
    simpleperf profile's functions and threads (the server needs --simpleperf).
    Needs no device; uses the session's connection when there is one."""
    return agent.analyze(kind, path, startups=startups, frames_of=frames_of, heap_classes=heap_classes, heap=heap, include_unreachable=include_unreachable,
                         heap_package=heap_package, sql=sql, retained_size=retained_size, mapping=mapping, event=event, main_thread=main_thread, as_json=as_json)
