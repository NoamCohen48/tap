"""A measured replay: the numbers of one capture split by step, and what a lost one leaves."""
from __future__ import annotations

import asyncio
import dataclasses
import json
import threading

import pytest
from connectrpc.errors import ConnectError

from tap_e2e import (
    Device,
    DeviceClockMapping,
    PerformanceCapture,
    PerformanceEvent,
    PerformanceEventKind,
    PerformanceSource,
    TapConnection,
    TapError,
)
from tap_e2e.performance import FrameTiming, ProcessSample
from tap_studio import headless
from tap_studio._gen import studio_pb2 as pb
from tap_studio.performance import late

from .test_headless import BACK, FAILING, HOME, factory, write  # noqa: F401 - fixture
from .test_operations import attached, back, blocked  # noqa: F401 - fixtures
from .test_runs import latest, replay_all

pytestmark = pytest.mark.anyio

MS = 1_000_000


def frame(at_ms: int, took_ms: float, **more) -> FrameTiming:
    start = at_ms * MS
    times = {f.name: start for f in dataclasses.fields(FrameTiming) if f.name.endswith("_ns") and f.default is dataclasses.MISSING}
    times["frame_completed_ns"] = start + int(took_ms * MS)
    return FrameTiming(**({"pid": 7, "window": "w", "flags": 0, "host_monotonic_ns": start} | times | more))


def sample(at_ms: int, ticks: int, rss_kb: int) -> ProcessSample:
    return ProcessSample(at_ms * MS, 7, ticks, 0, 100, 3, rss_kb)


CAPTURE = PerformanceCapture(
    clock_id="clock",
    attached_device_id="a",
    package_name="com.example",
    started_monotonic_ns=0,
    finished_monotonic_ns=1000 * MS,
    # Before the first step, two in it (one late), one Android does not count, one in the second.
    frames=(frame(50, 400), frame(110, 8), frame(150, 40), frame(160, 500, flags=1), frame(600, 10)),
    windows=("w",),
    frame_counters=(),
    memory=(),
    process=(sample(100, 0, 1000), sample(300, 10, 3000), sample(600, 10, 2000), sample(800, 11, 2000)),
    events=(),
    device_clock=DeviceClockMapping(0, 0),
)


@pytest.fixture
def measured(monkeypatch):
    """The device's capture, and an event log whose nth step started at 100 ms, 500 ms."""
    state = {"capture": CAPTURE, "started": [], "stopped": 0, "dropped": 0, "lose": 0}
    monkeypatch.setattr(Device, "start_performance_capture", lambda self, package, **options: state["started"].append(package))

    def stop(self):
        state["stopped"] += 1
        if isinstance(state["capture"], Exception):
            raise state["capture"]
        return state["capture"]

    monkeypatch.setattr(Device, "stop_performance_capture", stop)
    real = TapConnection.event_log

    def event_log(self, *args, **kwargs):
        log = real(self, *args, **kwargs)
        names = list(dict.fromkeys(e.step for e in log.events if e.step))
        events = tuple(
            dataclasses.replace(e, clock_id="clock", started_monotonic_ns=(100 + 400 * names.index(e.step)) * MS)
            for e in log.events
            if e.step and names.index(e.step) >= state["lose"]
        )
        return dataclasses.replace(log, events=events, dropped=state["dropped"])

    monkeypatch.setattr(TapConnection, "event_log", event_log)
    return state


async def test_a_measured_replay_splits_the_numbers_by_step(attached, measured):  # noqa: F811
    await attached.perform(back(), None)
    await attached.perform(back(), None)
    await replay_all(attached, measure_package="com.example")
    run = await latest(attached)  # there as soon as the stream has ended
    assert measured["started"] == ["com.example"] and measured["stopped"] == 1
    first, second = (step.performance for step in run.steps)
    assert (first.frames, first.late_frames, first.slowest_frame_ms, first.max_rss_kb) == (2, 1, 40, 3000)
    assert first.max_cpu_percent == pytest.approx(50)
    assert (second.frames, second.late_frames, second.max_rss_kb) == (1, 0, 2000)
    assert (run.performance.total.frames, run.performance.total.slowest_frame_ms) == (4, 400)
    assert run.performance.package_name == "com.example" and not run.performance.problem
    assert attached._worker._urgent == 0  # the page's frames go on


async def test_an_ordinary_replay_measures_nothing(attached, measured):  # noqa: F811
    await attached.perform(back(), None)
    await replay_all(attached)
    run = await latest(attached)
    assert not measured["started"] and not run.HasField("performance") and not run.steps[0].HasField("performance")


async def test_a_measurement_that_cannot_start_runs_no_step(attached, measured, monkeypatch):  # noqa: F811
    await attached.perform(back(), None)

    def refuse(self, package, **options):
        raise TapError("a capture is already running")

    monkeypatch.setattr(Device, "start_performance_capture", refuse)
    with pytest.raises(ConnectError, match="already running"):
        await replay_all(attached, measure_package="com.example")
    assert not (await attached.list_runs(pb.ListRunsRequest(), None)).runs
    assert not attached._session().operation and attached._worker._urgent == 0
    await replay_all(attached)  # and the next one runs


async def test_a_lost_measurement_keeps_what_the_steps_did(attached, measured):  # noqa: F811
    await attached.perform(back(), None)
    measured["capture"] = TapError("the server restarted")
    await replay_all(attached, measure_package="com.example")
    run = await latest(attached)
    assert run.status == pb.RUN_STATUS_PASSED
    assert "the server restarted" in run.performance.problem and not run.performance.HasField("total")


async def test_says_what_is_missing_from_the_numbers(attached, measured):  # noqa: F811
    await attached.perform(back(), None)
    await attached.perform(back(), None)
    event = PerformanceEvent(PerformanceEventKind.READ_FAILED, PerformanceSource.FRAMES, 0, 7, "timed out")
    measured.update(capture=dataclasses.replace(CAPTURE, events=(event,)), dropped=5, lose=1)
    await replay_all(attached, measure_package="com.example")
    run = await latest(attached)
    assert run.performance.problem == "incomplete: read failed: timed out (and 1 more)"
    assert [step.HasField("performance") for step in run.steps] == [False, True]


async def test_an_app_that_never_ran_is_named(attached, measured):  # noqa: F811
    await attached.perform(back(), None)
    measured["capture"] = dataclasses.replace(CAPTURE, frames=(), process=())
    await replay_all(attached, measure_package="com.nope")
    assert (await latest(attached)).performance.problem == "incomplete: no process of com.nope was seen"


async def test_a_stopped_replay_is_measured_up_to_its_accepted_step(attached, measured, monkeypatch):  # noqa: F811
    await attached.perform(back(), None)
    await attached.perform(back(), None)
    entered, finish = asyncio.Event(), threading.Event()
    loop = asyncio.get_running_loop()

    def run_step(device, *args):
        loop.call_soon_threadsafe(entered.set)
        assert finish.wait(10)
        device.press_back()

    monkeypatch.setattr("tap_studio.service.steps.run", run_step)
    stream = attached.replay(pb.ReplayRequest(measure_package="com.example"), None)
    await anext(stream)
    pending = asyncio.ensure_future(anext(stream))
    await asyncio.wait_for(entered.wait(), 5)
    pending.cancel()
    with pytest.raises(asyncio.CancelledError):
        await pending
    assert not measured["stopped"] and attached._session().operation
    finish.set()
    for _ in range(100):
        await asyncio.sleep(0.01)
        if not attached._session().operation:
            break
    run = await latest(attached)
    assert run.status == pb.RUN_STATUS_STOPPED and measured["stopped"] == 1
    assert run.performance.total.frames == 4 and run.steps[0].HasField("performance")


def test_a_frame_is_late_by_its_deadline_else_by_the_refresh_period():
    period = 16 * MS
    assert late(frame(0, 20), period) and not late(frame(0, 15), period)
    assert not late(frame(0, 20, frame_deadline_ns=32 * MS), period)
    assert late(frame(1, 15, frame_deadline_ns=12 * MS), period)
    assert not late(frame(0, 15, frame_deadline_ns=2**63 - 1), period)  # Android's "none"


def test_the_headless_replay_writes_the_numbers(tmp_path, daemon, factory, measured, capsys):  # noqa: F811
    results = tmp_path / "out.json"
    code = headless.replay(write(tmp_path, BACK, HOME), "emulator-5554", results=str(results), measure="com.example", client_factory=factory)
    assert code == headless.PASSED
    document = json.loads(results.read_text())
    assert document["performance"]["total"]["frames"] == 4 and document["steps"][0]["performance"]["late_frames"] == 1
    out = capsys.readouterr().out
    assert "Performance of com.example:" in out and "s1 2 frames, 1 late, slowest 40.0 ms, CPU up to 50% of a core" in out


def test_the_headless_replay_measures_up_to_a_failure(tmp_path, daemon, factory, measured):  # noqa: F811
    code = headless.replay(write(tmp_path, BACK, FAILING, HOME), "emulator-5554", measure="com.example", client_factory=factory)
    assert code == headless.FAILED and measured["stopped"] == 1


def test_the_headless_replay_runs_nothing_when_it_cannot_measure(tmp_path, daemon, factory, monkeypatch, capsys):  # noqa: F811
    def refuse(self, package, **options):
        raise TapError("no such package")

    monkeypatch.setattr(Device, "start_performance_capture", refuse)
    code = headless.replay(write(tmp_path, BACK), "emulator-5554", measure="com.example", client_factory=factory)
    assert code == headless.UNAVAILABLE and "no such package" in capsys.readouterr().err
    assert not [c for c in daemon.devices.commands if c.WhichOneof("op") == "press_key"]
    assert daemon.devices.detaches
