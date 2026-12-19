"""Performance capture results: frame timings, memory and CPU samples of one app, and launch timing.

Tap measures and returns what Android printed; what counts as slow is the caller's decision.
Every ``*_monotonic_ns`` value is on the server clock ``clock_id`` (the clock of event-log entries
and recording timelines), so a capture can be sliced per step with ``PerformanceCapture.between``.
"""

from __future__ import annotations

import dataclasses
import enum
import math
from collections.abc import Mapping
from dataclasses import dataclass, field

from . import _gen as pb


@dataclass(frozen=True)
class LaunchTiming:
    """Android's own timing of one ``am start -W`` (``App.launch``, ``App.foreground``,
    ``App.cold_launch``), plus when the call ran on the server clock ``clock_id``.

    ``total_time_ms`` is the time until the launched activity first drew (logcat's ``Displayed``
    value); ``wait_time_ms`` adds the time ``am`` itself spent. Android prints no total time when
    no window was drawn (the activity was already in front), ``launch_state`` (``COLD``, ``WARM``,
    ``HOT``, ``RELAUNCH``) only on Android 10+, and ``this_time_ms`` only before Android 10."""

    status: str
    launch_state: str | None
    total_time_ms: int | None
    wait_time_ms: int | None
    this_time_ms: int | None
    clock_id: str
    started_monotonic_ns: int
    finished_monotonic_ns: int

    @staticmethod
    def _from_proto(timing: pb.LaunchTiming) -> LaunchTiming:
        return LaunchTiming(
            status=timing.status,
            launch_state=_opt(timing, "launch_state"),
            total_time_ms=_opt(timing, "total_time_ms"),
            wait_time_ms=_opt(timing, "wait_time_ms"),
            this_time_ms=_opt(timing, "this_time_ms"),
            clock_id=timing.clock_id,
            started_monotonic_ns=timing.started_monotonic_ns,
            finished_monotonic_ns=timing.finished_monotonic_ns,
        )


@dataclass(frozen=True)
class FrameTiming:
    """One frame the app drew, from ``dumpsys gfxinfo <package> framestats``. Timestamps are the
    device's CLOCK_MONOTONIC in nanoseconds; ``host_monotonic_ns`` is ``intended_vsync_ns`` on the
    capture's clock when the device clock could be mapped. Columns an Android version does not
    print are ``None``."""

    pid: int
    window: str
    """The window that drew it (one of ``PerformanceCapture.windows``)."""
    flags: int
    """Nonzero: Android leaves the frame out of its own statistics (first frame, resize, ...)."""
    intended_vsync_ns: int
    vsync_ns: int
    handle_input_start_ns: int
    animation_start_ns: int
    perform_traversals_start_ns: int
    draw_start_ns: int
    sync_queued_ns: int
    sync_start_ns: int
    issue_draw_commands_start_ns: int
    swap_buffers_ns: int
    frame_completed_ns: int
    oldest_input_event_ns: int | None = None
    newest_input_event_ns: int | None = None
    frame_deadline_ns: int | None = None
    gpu_completed_ns: int | None = None
    swap_buffers_completed_ns: int | None = None
    display_present_time_ns: int | None = None
    dequeue_buffer_duration_ns: int | None = None
    queue_buffer_duration_ns: int | None = None
    command_submission_completed_ns: int | None = None
    vsync_id: int | None = None
    input_event_id: int | None = None
    frame_start_ns: int | None = None
    frame_interval_ns: int | None = None
    host_monotonic_ns: int | None = None

    @property
    def duration_ms(self) -> float:
        """From the intended vsync to the render thread finishing the frame, in milliseconds."""
        return (self.frame_completed_ns - self.intended_vsync_ns) / 1_000_000


@dataclass(frozen=True)
class FrameCounters:
    """gfxinfo's own counters for one process at one read, counted since the process started;
    ``fields`` holds every summary line as Android printed it."""

    pid: int
    host_monotonic_ns: int
    total_frames: int
    janky_frames: int
    fields: Mapping[str, str] = field(default_factory=dict)


@dataclass(frozen=True)
class MemorySample:
    """One ``dumpsys meminfo <pid>`` App Summary in kilobytes; rows the Android version does not
    print are ``None`` (RSS needs Android 11+). ``fields`` holds every row read: PSS rows as
    ``"<row> Pss"``, RSS rows as ``"<row> Rss"``, plus the totals and object counts."""

    host_monotonic_ns: int
    pid: int
    java_heap_kb: int | None = None
    native_heap_kb: int | None = None
    code_kb: int | None = None
    stack_kb: int | None = None
    graphics_kb: int | None = None
    private_other_kb: int | None = None
    system_kb: int | None = None
    total_pss_kb: int | None = None
    total_swap_pss_kb: int | None = None
    total_rss_kb: int | None = None
    views: int | None = None
    view_roots: int | None = None
    app_contexts: int | None = None
    activities: int | None = None
    fields: Mapping[str, int] = field(default_factory=dict)


@dataclass(frozen=True)
class ProcessSample:
    """One ``/proc/<pid>/stat`` + ``status`` read: cumulative CPU ticks, threads and resident memory."""

    host_monotonic_ns: int
    pid: int
    user_ticks: int
    system_ticks: int
    ticks_per_second: int
    threads: int
    rss_kb: int
    rss_anon_kb: int | None = None
    rss_file_kb: int | None = None
    rss_shmem_kb: int | None = None
    swap_kb: int | None = None


@dataclass(frozen=True)
class CpuUsage:
    """CPU use of one process between two consecutive ``ProcessSample``s, in percent of one core."""

    pid: int
    from_monotonic_ns: int
    to_monotonic_ns: int
    percent: float


class PerformanceEventKind(enum.Enum):
    """What happened to a ``PerformanceEvent``'s source."""

    PROCESS_STARTED = "PROCESS_STARTED"
    """A process of the package appeared (the first one seen, or a new pid after a restart)."""
    PROCESS_GONE = "PROCESS_GONE"
    """A read found no process of the package."""
    FRAMES_MAYBE_MISSED = "FRAMES_MAYBE_MISSED"
    """Two frame reads of a window shared no frame: frames between them may be missing."""
    READ_FAILED = "READ_FAILED"
    """A read failed or its sampler ended early; the source may have stopped."""
    LIMIT_REACHED = "LIMIT_REACHED"
    """The source stopped at a sample limit or ``max_seconds``."""
    UNKNOWN = "UNKNOWN"


class PerformanceSource(enum.Enum):
    """Which sampler a ``PerformanceEvent`` comes from."""

    FRAMES = "FRAMES"
    MEMORY = "MEMORY"
    PROCESS = "PROCESS"
    UNKNOWN = "UNKNOWN"


@dataclass(frozen=True)
class PerformanceEvent:
    """A process change, possibly missed frames, a failed read or a limit; ``pid`` is 0 when none."""

    kind: PerformanceEventKind
    source: PerformanceSource
    host_monotonic_ns: int
    pid: int
    detail: str


@dataclass(frozen=True)
class DeviceClockMapping:
    """How the device's CLOCK_MONOTONIC maps onto the capture's clock:
    ``host = device - device_minus_host_ns``, within ``uncertainty_ns``. ``drift_ns`` is how far
    the offset moved between the capture's start and stop, when both were measured."""

    device_minus_host_ns: int
    uncertainty_ns: int
    drift_ns: int | None = None


@dataclass(frozen=True)
class FrameSummary:
    """Nearest-rank percentiles of frame durations in milliseconds (``PerformanceCapture.frame_summary``)."""

    count: int
    p50_ms: float
    p90_ms: float
    p95_ms: float
    p99_ms: float
    max_ms: float


@dataclass(frozen=True)
class PerformanceCapture:
    """What one performance capture (``Device.stop_performance_capture``) collected about one package."""

    clock_id: str
    attached_device_id: str
    package_name: str
    started_monotonic_ns: int
    finished_monotonic_ns: int
    frames: tuple[FrameTiming, ...]
    windows: tuple[str, ...]
    frame_counters: tuple[FrameCounters, ...]
    memory: tuple[MemorySample, ...]
    process: tuple[ProcessSample, ...]
    events: tuple[PerformanceEvent, ...]
    device_clock: DeviceClockMapping | None
    """``None`` when the device clock could not be read: frames then have no host time."""

    def between(self, start_ns: int, end_ns: int) -> PerformanceCapture:
        """The samples taken in ``[start_ns, end_ns]`` on ``clock_id``. Frames are kept by their
        host time, so frames without one (no ``device_clock``) are dropped."""

        def inside(ns: int | None) -> bool:
            return ns is not None and start_ns <= ns <= end_ns

        return dataclasses.replace(
            self,
            started_monotonic_ns=max(self.started_monotonic_ns, start_ns),
            finished_monotonic_ns=min(self.finished_monotonic_ns, end_ns),
            frames=tuple(f for f in self.frames if inside(f.host_monotonic_ns)),
            frame_counters=tuple(c for c in self.frame_counters if inside(c.host_monotonic_ns)),
            memory=tuple(m for m in self.memory if inside(m.host_monotonic_ns)),
            process=tuple(p for p in self.process if inside(p.host_monotonic_ns)),
            events=tuple(e for e in self.events if inside(e.host_monotonic_ns)),
        )

    def frames_over(self, threshold_ms: float, *, include_flagged: bool = False) -> list[FrameTiming]:
        """Frames whose duration exceeds ``threshold_ms``; flagged frames only on request."""
        return [f for f in self.frames if (include_flagged or f.flags == 0) and f.duration_ms > threshold_ms]

    def frame_summary(self, *, include_flagged: bool = False) -> FrameSummary | None:
        """Nearest-rank percentiles of frame durations; frames with nonzero flags are left out
        unless ``include_flagged``, as Android's own statistics do. ``None`` without frames."""
        durations = sorted(f.duration_ms for f in self.frames if include_flagged or f.flags == 0)
        if not durations:
            return None

        def rank(p: int) -> float:
            return durations[min(max(math.ceil(p * len(durations) / 100) - 1, 0), len(durations) - 1)]

        return FrameSummary(len(durations), rank(50), rank(90), rank(95), rank(99), durations[-1])

    def cpu_usage(self) -> list[CpuUsage]:
        """CPU use between consecutive ``process`` samples of the same pid."""
        usage = []
        for a, b in zip(self.process, self.process[1:]):
            elapsed = b.host_monotonic_ns - a.host_monotonic_ns
            if a.pid != b.pid or elapsed <= 0 or b.ticks_per_second <= 0:
                continue
            ticks = (b.user_ticks + b.system_ticks) - (a.user_ticks + a.system_ticks)
            usage.append(CpuUsage(b.pid, a.host_monotonic_ns, b.host_monotonic_ns, 100.0 * ticks * 1e9 / b.ticks_per_second / elapsed))
        return usage

    @staticmethod
    def _from_proto(capture: pb.PerformanceCapture) -> PerformanceCapture:
        windows = tuple(capture.windows)
        return PerformanceCapture(
            clock_id=capture.clock_id,
            attached_device_id=capture.attached_device_id,
            package_name=capture.package_name,
            started_monotonic_ns=capture.started_monotonic_ns,
            finished_monotonic_ns=capture.finished_monotonic_ns,
            frames=tuple(_frame(f, windows) for f in capture.frames),
            windows=windows,
            frame_counters=tuple(
                FrameCounters(c.pid, c.host_monotonic_ns, c.total_frames, c.janky_frames, dict(c.fields))
                for c in capture.frame_counters
            ),
            memory=tuple(_memory(m) for m in capture.memory),
            process=tuple(_process(p) for p in capture.process),
            events=tuple(
                PerformanceEvent(
                    _enum(PerformanceEventKind, pb.PerformanceEventKind.Name(e.kind), "PERFORMANCE_EVENT_"),
                    _enum(PerformanceSource, pb.PerformanceSource.Name(e.source), "PERFORMANCE_SOURCE_"),
                    e.host_monotonic_ns,
                    e.pid,
                    e.detail,
                )
                for e in capture.events
            ),
            device_clock=DeviceClockMapping(
                capture.device_clock.device_minus_host_ns,
                capture.device_clock.uncertainty_ns,
                _opt(capture.device_clock, "drift_ns"),
            )
            if capture.HasField("device_clock")
            else None,
        )


_FRAME_REQUIRED = (
    "flags", "intended_vsync_ns", "vsync_ns", "handle_input_start_ns", "animation_start_ns",
    "perform_traversals_start_ns", "draw_start_ns", "sync_queued_ns", "sync_start_ns",
    "issue_draw_commands_start_ns", "swap_buffers_ns", "frame_completed_ns",
)
_FRAME_OPTIONAL = (
    "oldest_input_event_ns", "newest_input_event_ns", "frame_deadline_ns", "gpu_completed_ns",
    "swap_buffers_completed_ns", "display_present_time_ns", "dequeue_buffer_duration_ns",
    "queue_buffer_duration_ns", "command_submission_completed_ns", "vsync_id", "input_event_id",
    "frame_start_ns", "frame_interval_ns", "host_monotonic_ns",
)
_MEMORY_OPTIONAL = (
    "java_heap_kb", "native_heap_kb", "code_kb", "stack_kb", "graphics_kb", "private_other_kb",
    "system_kb", "total_pss_kb", "total_swap_pss_kb", "total_rss_kb", "views", "view_roots",
    "app_contexts", "activities",
)


def _opt(message, name: str):
    return getattr(message, name) if message.HasField(name) else None


def _enum(kind, name: str, prefix: str):
    try:
        return kind(name.removeprefix(prefix))
    except ValueError:
        return kind.UNKNOWN


def _frame(f: pb.FrameTiming, windows: tuple[str, ...]) -> FrameTiming:
    return FrameTiming(
        pid=f.pid,
        window=windows[f.window] if 0 <= f.window < len(windows) else "",
        **{name: getattr(f, name) for name in _FRAME_REQUIRED},
        **{name: _opt(f, name) for name in _FRAME_OPTIONAL},
    )


def _memory(m: pb.MemorySample) -> MemorySample:
    return MemorySample(
        host_monotonic_ns=m.host_monotonic_ns,
        pid=m.pid,
        **{name: _opt(m, name) for name in _MEMORY_OPTIONAL},
        fields=dict(m.fields),
    )


def _process(p: pb.ProcessSample) -> ProcessSample:
    return ProcessSample(
        host_monotonic_ns=p.host_monotonic_ns,
        pid=p.pid,
        user_ticks=p.user_ticks,
        system_ticks=p.system_ticks,
        ticks_per_second=p.ticks_per_second,
        threads=p.threads,
        rss_kb=p.rss_kb,
        rss_anon_kb=_opt(p, "rss_anon_kb"),
        rss_file_kb=_opt(p, "rss_file_kb"),
        rss_shmem_kb=_opt(p, "rss_shmem_kb"),
        swap_kb=_opt(p, "swap_kb"),
    )


class PerformanceRun:
    """Handed out by ``App.capture_performance``: ``capture`` is set once the ``with`` block ends."""

    def __init__(self) -> None:
        self.capture: PerformanceCapture | None = None
