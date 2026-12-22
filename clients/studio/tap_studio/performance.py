"""How the app performed during a replay: the numbers of one performance capture, per step.

The server samples (``Device.start_performance_capture``); this only splits what it returns. Each call
a step makes carries the step's name to the server's event log, which holds the call's times on the
capture's clock, so no clock of this process is involved.
"""

from __future__ import annotations

import secrets as random
from collections.abc import Iterator
from contextlib import contextmanager

from tap_e2e import Device, PerformanceCapture, PerformanceEventKind, TapError
from tap_e2e import step as named_step
from tap_e2e.performance import FrameTiming

from ._gen import studio_pb2 as studio

PROCESS_INTERVAL_SECONDS = 0.2
MAX_SECONDS = 3600
DEFAULT_PERIOD_NS = 16_666_667
"""A display's refresh period when neither the frame nor the capture names one: 60 Hz."""
_INCOMPLETE = {PerformanceEventKind.FRAMES_MAYBE_MISSED, PerformanceEventKind.READ_FAILED, PerformanceEventKind.LIMIT_REACHED}


class Measurement:
    """One replay's capture. Every method but ``step`` calls the device: run them on its thread."""

    def __init__(self, device: Device, package: str) -> None:
        self._device = device
        self._package = package
        self._steps: dict[str, str] = {}  # the name its calls carry -> the step's id
        self._name = random.token_hex(8)
        self.started = False

    def start(self) -> None:
        self._device.start_performance_capture(self._package, process_interval=PROCESS_INTERVAL_SECONDS, max_seconds=MAX_SECONDS)
        self.started = True

    @contextmanager
    def step(self, step_id: str) -> Iterator[None]:
        """Marks the calls made inside, on this thread, as the step's."""
        # Not the step's own id: an opened recording may hold one the server would refuse.
        name = f"{self._name}.{len(self._steps)}"
        self._steps[name] = step_id
        with named_step(name):
            yield

    def finish(self, result: studio.RunResult) -> None:
        """Ends the capture and adds the numbers to the run and its steps. A failure is kept as the
        problem: what the steps did stands either way."""
        performance = result.performance
        performance.package_name = self._package
        try:
            capture = self._device.stop_performance_capture()
            log = self._device.owner_connection.event_log()
        except TapError as error:
            performance.problem = f"the measurement was lost: {error}"
            return
        performance.total.CopyFrom(numbers(capture))
        problems = [f"{event.kind.name.lower().replace('_', ' ')}: {event.detail}" for event in capture.events if event.kind in _INCOMPLETE]
        if capture.frames and capture.device_clock is None:
            problems.append("the device's clock could not be read, so no frame could be placed in a step")
        if not capture.process and not capture.frames:
            problems.append(f"no process of {self._package} was seen")
        started: dict[str, int] = {}
        for event in log.events:
            if event.step in self._steps and event.clock_id == capture.clock_id and event.started_monotonic_ns is not None:
                known = started.get(event.step)
                started[event.step] = event.started_monotonic_ns if known is None else min(known, event.started_monotonic_ns)
        if log.dropped and len(started) < len(self._steps):
            problems.append(f"the server no longer holds the calls of {len(self._steps) - len(started)} steps, so they have no numbers")
        if problems:
            more = f" (and {len(problems) - 1} more)" if len(problems) > 1 else ""
            performance.problem = f"incomplete: {problems[0]}{more}"

        # A step lasts until the next one starts: what it set off, it is still part of.
        order = [(ns, self._steps[name]) for name, ns in started.items()]
        order.sort()
        ends = [ns for ns, _ in order[1:]] + [capture.finished_monotonic_ns]
        measured = {step_id: numbers(capture.between(ns, end - 1)) for (ns, step_id), end in zip(order, ends)}
        for step in result.steps:
            if step.step_id in measured:
                step.performance.CopyFrom(measured[step.step_id])


def numbers(capture: PerformanceCapture) -> studio.PerformanceNumbers:
    """What the page shows of a capture, or of a part of one. Frames Android leaves out of its own
    statistics (nonzero flags) are left out here too."""
    drawn = [frame for frame in capture.frames if frame.flags == 0]
    period = capture.display_refresh[-1].refresh_period_ns if capture.display_refresh else DEFAULT_PERIOD_NS
    result = studio.PerformanceNumbers(frames=len(drawn), late_frames=sum(late(frame, period) for frame in drawn))
    if drawn:
        result.slowest_frame_ms = max(frame.duration_ms for frame in drawn)
    usage = capture.cpu_usage()
    if usage:
        result.max_cpu_percent = max(sample.percent for sample in usage)
    if capture.process:
        result.max_rss_kb = max(sample.rss_kb for sample in capture.process)
    return result


def describe(measured: studio.PerformanceNumbers) -> str:
    parts = [f"{measured.frames} frames, {measured.late_frames} late"]
    if measured.HasField("slowest_frame_ms"):
        parts.append(f"slowest {measured.slowest_frame_ms:.1f} ms")
    if measured.HasField("max_cpu_percent"):
        parts.append(f"CPU up to {measured.max_cpu_percent:.0f}% of a core")
    if measured.HasField("max_rss_kb"):
        parts.append(f"memory (RSS) up to {measured.max_rss_kb / 1024:.0f} MB")
    return ", ".join(parts)


def late(frame: FrameTiming, period_ns: int) -> bool:
    """Completed after the deadline Android gave it (12+), else longer than one refresh period."""
    deadline = frame.frame_deadline_ns
    # Android prints a huge deadline when it has none.
    if deadline is not None and frame.intended_vsync_ns < deadline < frame.intended_vsync_ns + 1_000_000_000:
        return frame.frame_completed_ns > deadline
    return frame.frame_completed_ns - frame.intended_vsync_ns > period_ns
