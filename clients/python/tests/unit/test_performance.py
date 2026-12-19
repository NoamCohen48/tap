"""Performance capture and launch timing: requests, validation and result mapping without a device."""

from types import SimpleNamespace

import pytest
from tap_e2e import LaunchTiming, PerformanceCapture, PerformanceEventKind, PerformanceSource, TapClient
from tap_e2e import _gen as pb
from tap_e2e.device import Device, Timeouts

from .conftest import TOKEN


def frame(host: int, duration_ms: int, flags: int = 0) -> pb.FrameTiming:
    return pb.FrameTiming(
        pid=7, window=0, flags=flags, intended_vsync_ns=host + 5_000,
        frame_completed_ns=host + 5_000 + duration_ms * 1_000_000, host_monotonic_ns=host,
    )


def captured() -> pb.PerformanceCapture:
    return pb.PerformanceCapture(
        clock_id="clock", attached_device_id="device", package_name="com.shop",
        started_monotonic_ns=1_000, finished_monotonic_ns=5_000,
        windows=["main"],
        frames=[frame(1_000, 50, flags=1), frame(2_000, 8), frame(3_000, 30), frame(4_000, 9)],
        frame_counters=[pb.FrameCounters(pid=7, host_monotonic_ns=1_000, total_frames=10, janky_frames=1, fields={"90th percentile": "9ms"})],
        memory=[pb.MemorySample(host_monotonic_ns=2_000, pid=7, total_rss_kb=72_000, fields={"Unknown Rss": 12})],
        process=[
            pb.ProcessSample(host_monotonic_ns=1_000_000_000, pid=7, user_ticks=10, system_ticks=5, ticks_per_second=100, threads=9, rss_kb=1),
            pb.ProcessSample(host_monotonic_ns=1_300_000_000, pid=7, user_ticks=25, system_ticks=5, ticks_per_second=100, threads=9, rss_kb=1),
            pb.ProcessSample(host_monotonic_ns=1_400_000_000, pid=8, user_ticks=1, system_ticks=1, ticks_per_second=100, threads=2, rss_kb=1),
        ],
        events=[
            pb.PerformanceEvent(
                kind=pb.PERFORMANCE_EVENT_PROCESS_STARTED, source=pb.PERFORMANCE_SOURCE_PROCESS,
                host_monotonic_ns=1_400_000_000, pid=8, detail="com.shop pid 8",
            )
        ],
        device_clock=pb.DeviceClockMapping(device_minus_host_ns=5_000, uncertainty_ns=1_000),
    )


class Stub:
    def __init__(self):
        self.started = None
        self.stops = 0

    def StartPerformanceCapture(self, request, timeout):
        self.started = (request, timeout)
        return pb.StartPerformanceCaptureResponse(clock_id="clock", started_monotonic_ns=1_000)

    def StopPerformanceCapture(self, request, timeout):
        self.stops += 1
        return pb.StopPerformanceCaptureResponse(capture=captured())


def attached():
    stub = Stub()
    owner = SimpleNamespace(id="owner", client=SimpleNamespace(device_stub=stub, apps=None), ensure_usable=lambda _: None)
    device = Device(owner, pb.AttachResponse(attached_device_id="device", serial="emulator-5554"), Timeouts())
    return device, stub


def test_start_sends_the_options_in_milliseconds():
    device, stub = attached()
    device.start_performance_capture("com.shop", memory_interval=2, process_interval=0.1, max_seconds=30)
    request = stub.started[0]
    assert (request.client_connection_id, request.attached_device_id, request.package_name) == ("owner", "device", "com.shop")
    assert request.frames is True
    assert (request.frame_interval_ms, request.memory_interval_ms, request.process_interval_ms) == (500, 2_000, 100)
    assert request.max_seconds == 30


@pytest.mark.parametrize(
    "kwargs",
    [
        {"frames": False},
        {"frame_interval": 0.05},
        {"memory_interval": 0.1},
        {"process_interval": 120},
        {"max_seconds": 0},
    ],
)
def test_out_of_range_options_fail_before_the_call(kwargs):
    device, stub = attached()
    with pytest.raises(ValueError):
        device.start_performance_capture("com.shop", **kwargs)
    assert stub.started is None


def test_the_capture_maps_and_summarises():
    device, _ = attached()
    capture = device.stop_performance_capture()
    assert isinstance(capture, PerformanceCapture)
    assert capture.windows == ("main",)
    assert capture.frames[0].window == "main"
    assert capture.frames[0].oldest_input_event_ns is None
    assert capture.frames[1].duration_ms == 8
    summary = capture.frame_summary()
    assert summary is not None and summary.count == 3 and summary.max_ms == 30
    assert capture.frame_summary(include_flagged=True).count == 4
    assert [f.duration_ms for f in capture.frames_over(20)] == [30]
    assert len(capture.between(1_500, 3_500).frames) == 2
    # 15 ticks (150 ms of CPU) in 300 ms; the pid change starts a new series.
    [usage] = capture.cpu_usage()
    assert usage.percent == pytest.approx(50.0)
    assert capture.events[0].kind is PerformanceEventKind.PROCESS_STARTED
    assert capture.events[0].source is PerformanceSource.PROCESS
    assert capture.device_clock.uncertainty_ns == 1_000
    assert capture.device_clock.drift_ns is None
    assert capture.memory[0].total_rss_kb == 72_000
    assert capture.memory[0].java_heap_kb is None
    assert capture.memory[0].fields == {"Unknown Rss": 12}
    assert capture.frame_counters[0].fields["90th percentile"] == "9ms"


def test_capture_performance_stops_even_when_the_block_fails():
    device, stub = attached()
    app = device.app("com.shop")
    with app.capture_performance(process_interval=0.1) as run:
        assert run.capture is None
    assert run.capture is not None and stub.stops == 1
    with pytest.raises(RuntimeError, match="boom"):
        with app.capture_performance():
            raise RuntimeError("boom")
    assert stub.stops == 2


def test_launch_timing_maps_android_lines():
    timing = LaunchTiming._from_proto(
        pb.LaunchTiming(status="ok", launch_state="COLD", total_time_ms=812, wait_time_ms=820, clock_id="c", started_monotonic_ns=1, finished_monotonic_ns=2)
    )
    assert (timing.launch_state, timing.total_time_ms, timing.wait_time_ms, timing.this_time_ms) == ("COLD", 812, 820, None)


def test_app_launches_return_timing(fake):
    with TapClient.create(fake.address, TOKEN) as client:
        app = client.connect("script").attach_device("emulator-5554").app("com.shop")
        check_launches(app)


def check_launches(app):
    assert app.launch().total_time_ms == 812
    assert app.foreground().launch_state == "COLD"
    process = app.cold_launch()
    assert process.pid == 4242
    assert process.launch_timing is not None and process.launch_timing.wait_time_ms == 820
