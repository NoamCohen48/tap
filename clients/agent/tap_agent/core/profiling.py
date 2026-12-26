"""Performance captures, traces, profiles and heap dumps, and the analysis of their files."""

from __future__ import annotations

import os
import pathlib
import uuid
from collections.abc import Sequence
from typing import Any

from tap_e2e import HeapClassesQuery, HeapLeak, JavaHeap, TapConnection, TapError  # pyright: ignore[reportMissingImports]

from ..output import json_text, save_private
from .base import AgentBase
from .common import EXIT_USAGE, AgentError, _hint, _integer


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


class Profiling(AgentBase):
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
