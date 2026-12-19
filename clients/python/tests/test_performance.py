# pyright: reportAttributeAccessIssue=false, reportIncompatibleMethodOverride=false, reportMissingImports=false
import time

from conftest import launch
from tap_e2e import PerformanceEventKind, res


def test_captures_the_frames_of_an_animation(tap_device):
    app = launch(tap_device, ".MotionActivity")
    with app.capture_performance(memory_interval=1, process_interval=0.2) as run:
        app.element(res("motion_button")).tap()
        app.await_animation_end(stable_for=0.5, timeout=10)
    capture = run.capture
    assert capture is not None

    # The box moves for 2 s: Android draws a frame per vsync, read every 0.5 s without a gap.
    drawn = [f for f in capture.frames if f.flags == 0]
    assert len(drawn) >= 30, f"{len(drawn)} frames"
    kinds = [e.kind for e in capture.events]
    assert PerformanceEventKind.FRAMES_MAYBE_MISSED not in kinds, capture.events
    assert PerformanceEventKind.READ_FAILED not in kinds, capture.events
    assert all(f.frame_completed_ns >= f.intended_vsync_ns for f in drawn)
    assert len({(f.pid, f.window, f.intended_vsync_ns) for f in capture.frames}) == len(capture.frames)

    # The driver's clock reading maps every frame into the capture, on the server clock.
    clock = capture.device_clock
    assert clock is not None and clock.uncertainty_ns < 50_000_000, clock
    for frame in capture.frames:
        assert frame.host_monotonic_ns is not None
        assert capture.started_monotonic_ns <= frame.host_monotonic_ns <= capture.finished_monotonic_ns
    summary = capture.frame_summary()
    assert summary is not None and 0 < summary.p50_ms <= summary.max_ms

    assert len(capture.memory) >= 2 and all(m.total_pss_kb and m.java_heap_kb for m in capture.memory)
    assert len(capture.process) >= 5 and all(p.threads > 0 and p.rss_kb > 0 for p in capture.process)
    assert {p.ticks_per_second for p in capture.process} == {100}
    assert capture.cpu_usage(), "no CPU usage between consecutive samples"


def test_follows_the_app_across_a_restart(tap_device):
    app = launch(tap_device, ".MotionActivity")
    first = app.process()
    tap_device.start_performance_capture(app.package_name, frames=False, process_interval=0.1)
    try:
        time.sleep(0.5)
        app.force_stop()
        time.sleep(0.5)
        second = app.cold_launch(".MotionActivity")
        time.sleep(0.5)
    finally:
        capture = tap_device.stop_performance_capture()

    events = [(e.kind, e.pid) for e in capture.events]
    assert (PerformanceEventKind.PROCESS_STARTED, first.pid) in events, events
    assert (PerformanceEventKind.PROCESS_GONE, first.pid) in events, events
    assert (PerformanceEventKind.PROCESS_STARTED, second.pid) in events, events
    assert {first.pid, second.pid} <= {p.pid for p in capture.process}


def test_launches_report_android_timing(tap_device):
    app = launch(tap_device, ".MotionActivity")
    timing = app.cold_launch(".MotionActivity").launch_timing
    assert timing is not None and timing.status == "ok", timing
    assert timing.total_time_ms is not None and timing.total_time_ms > 0, timing
    assert timing.started_monotonic_ns < timing.finished_monotonic_ns
    if tap_device.info().api_level >= 29:
        assert timing.launch_state == "COLD", timing
    else:
        assert timing.this_time_ms is not None, timing
    tap_device.press_home()
    assert app.foreground().status == "ok"
