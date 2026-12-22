# pyright: reportAttributeAccessIssue=false, reportIncompatibleMethodOverride=false, reportMissingImports=false
import hashlib
import subprocess
import time

import pytest
from conftest import launch
from tap_e2e import LaunchReportKind, PerformanceEventKind, TapError, res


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
    # The display's refresh period, read when the capture started and when it stopped.
    assert len(capture.display_refresh) == 2, capture.display_refresh
    assert all(20 <= r.refresh_rate_hz <= 240 for r in capture.display_refresh), capture.display_refresh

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


def test_fully_drawn_is_reported_after_the_first_frame(tap_device):
    app = launch(tap_device, ".MotionActivity")
    timing = app.cold_launch(".FullyDrawnActivity").launch_timing
    assert timing is not None and timing.total_time_ms is not None, timing
    # The activity calls reportFullyDrawn() 400 ms after onCreate, so after its first frame.
    drawn = app.await_fully_drawn(timing, timeout=10)
    assert drawn is not None and drawn.activity.endswith(".FullyDrawnActivity"), drawn
    assert drawn.duration_ms >= 400 and drawn.duration_ms > timing.total_time_ms, (drawn, timing)
    reports = app.launch_reports(since_monotonic_ns=timing.started_monotonic_ns)
    assert [r.kind for r in reports] == [LaunchReportKind.DISPLAYED, LaunchReportKind.FULLY_DRAWN], reports
    displayed = reports[0]
    assert displayed.duration_ms == timing.total_time_ms, (displayed, timing)
    assert displayed.host_monotonic_ns is not None and drawn.host_monotonic_ns is not None
    assert timing.started_monotonic_ns <= displayed.host_monotonic_ns < drawn.host_monotonic_ns
    # A launch of an activity that never reports it: Displayed only, after waiting.
    plain = app.cold_launch(".MotionActivity").launch_timing
    assert plain is not None
    assert app.await_fully_drawn(plain, timeout=1) is None


def _adb_shell(serial: str, command: str) -> str:
    return subprocess.run(["adb", "-s", serial, "shell", command], capture_output=True, text=True, check=True).stdout.strip()


def test_dumps_the_heap_of_a_debuggable_app(tap_device, tmp_path):
    if tap_device.info().api_level < 29:
        pytest.skip("heap dumps need Android 10")
    app = launch(tap_device, ".MotionActivity")
    pid = app.process().pid
    dump = app.dump_heap(tmp_path / "fixture.hprof", collect_garbage=True)
    data = dump.path.read_bytes()
    assert data.startswith(b"JAVA PROFILE 1.0.3\0"), data[:32]
    assert dump.size_bytes == len(data) > 1_000_000, dump
    assert hashlib.sha256(data).hexdigest() == dump.sha256 and dump.format == "android-hprof"
    assert dump.pid == pid and dump.started_monotonic_ns < dump.finished_monotonic_ns
    assert _adb_shell(tap_device.serial, "ls /data/local/tmp/ | grep '^tap-.*hprof$' || true") == ""
    assert app.process().pid == pid, "the app survives its dump"


def test_a_heap_dump_of_a_non_debuggable_app_is_refused(tap_device, tmp_path):
    if tap_device.info().api_level < 29:
        pytest.skip("heap dumps need Android 10")
    if _adb_shell(tap_device.serial, "getprop ro.debuggable") == "1":
        pytest.skip("a debuggable build dumps every app")
    with pytest.raises(TapError, match="not debuggable"):
        tap_device.dump_heap("com.android.systemui", tmp_path / "systemui.hprof")
    assert not (tmp_path / "systemui.hprof").exists()
    assert _adb_shell(tap_device.serial, "ls /data/local/tmp/ | grep '^tap-.*hprof$' || true") == ""


def _device_traces(serial: str) -> str:
    """Tap's trace files left in perfetto's directory; empty once a trace is collected."""
    return subprocess.run(
        ["adb", "-s", serial, "shell", "ls /data/misc/perfetto-traces/ | grep '^tap-' || true"],
        capture_output=True, text=True, check=True,
    ).stdout.strip()


def test_records_a_system_trace_of_an_animation(tap_device, tmp_path):
    if tap_device.info().api_level < 29:
        pytest.skip("system traces need Android 10")
    app = launch(tap_device, ".MotionActivity")
    target = tmp_path / "motion.perfetto-trace"
    with tap_device.system_trace(target, app_packages=[app.package_name], max_seconds=30) as run:
        with pytest.raises(TapError):
            tap_device.start_system_trace()  # one trace per attachment
        app.element(res("motion_button")).tap()
        app.await_animation_end(stable_for=0.5, timeout=10)
    trace = run.trace
    assert trace is not None and trace.path == target and not trace.ended_before_stop, trace
    data = target.read_bytes()
    assert trace.size_bytes == len(data) > 100_000, trace
    assert hashlib.sha256(data).hexdigest() == trace.sha256
    # Process names and the app's view-system trace sections are in the trace as strings.
    assert app.package_name.encode() in data
    assert b"Choreographer#doFrame" in data
    assert trace.started_monotonic_ns < trace.finished_monotonic_ns
    assert trace.device_clock is not None and trace.device_clock.uncertainty_ns < 50_000_000
    assert _device_traces(tap_device.serial) == ""


def _analysed(call):
    """Runs an analysis, skipping when the server was started without the tool it needs."""
    try:
        return call()
    except TapError as error:
        if "Cannot run Trace Processor" in str(error):
            pytest.skip("the server has no Trace Processor (tap start --trace-processor or TAP_TRACE_PROCESSOR)")
        if "Cannot run simpleperf" in str(error):
            pytest.skip("the server has no simpleperf (tap start --simpleperf or TAP_SIMPLEPERF)")
        raise


def test_a_trace_reports_a_cold_startup_and_its_frames(tap_device, tmp_path):
    if tap_device.info().api_level < 29:
        pytest.skip("system traces need Android 10")
    app = launch(tap_device)
    app.force_stop()
    with tap_device.system_trace(tmp_path / "launch.perfetto-trace", app_packages=[app.package_name]) as run:
        app.cold_launch()
        time.sleep(1)
    analysis = tap_device.owner_connection.analysis
    result = _analysed(lambda: analysis.trace(run.trace.path, startups=True, frames_of=[app.package_name]))
    startups = [s for s in result.startups if s.package_name == app.package_name]
    assert [s.startup_type for s in startups] == ["cold"], result.startups
    assert 0 < startups[0].duration_ns < 60_000_000_000
    frames = result.frames[app.package_name]
    if tap_device.info().api_level >= 31:  # the frame timeline is Android 12+
        assert frames and all(f.duration_ns > 0 and app.package_name in f.layer_name for f in frames), frames


def test_a_heap_dump_shows_the_activity_the_fixture_leaks(tap_device, tmp_path):
    if tap_device.info().api_level < 29:
        pytest.skip("heap dumps need Android 10")
    app = launch(tap_device, ".LeakingActivity")
    time.sleep(1)  # it finishes itself after its first frame; its static list still holds it
    dump = app.dump_heap(tmp_path / "leaking.hprof")
    analysis = tap_device.owner_connection.analysis

    leaks = analysis.leaks(dump.path)
    (leak,) = [leak for leak in leaks.application_leaks if "LeakingActivity" in leak.short_description]
    assert "LeakingActivity.leaked" in leak.traces[0], leak.traces[0]
    assert leak.retained_heap_bytes and leak.retained_heap_bytes > 0
    assert leaks.metadata["Build.VERSION.SDK_INT"] == str(tap_device.info().api_level)

    classes = _analysed(lambda: analysis.trace(dump.path, heap_classes=True)).heap_classes
    leaking = [c for c in classes if c.class_name == "io.github.noamcohen48.tap.fixture.LeakingActivity"]
    assert [(c.heap, c.instances) for c in leaking] == [("app", 1)], leaking
    assert classes[0].shallow_bytes >= classes[-1].shallow_bytes

    # The fixture is not minified; a mapping that calls its class com.shop.Checkout shows the
    # server applying one to the leak, its field and the heap classes.
    mapping = tmp_path / "mapping.txt"
    mapping.write_text("com.shop.Checkout -> io.github.noamcohen48.tap.fixture.LeakingActivity:\n    java.util.List held -> leaked\n")
    (mapped,) = analysis.leaks(dump.path, mapping=mapping, compute_retained_size=False).application_leaks
    assert "Checkout.held" in mapped.traces[0] and "LeakingActivity" not in mapped.traces[0], mapped.traces[0]
    classes = _analysed(lambda: analysis.trace(dump.path, heap_classes=True, mapping=mapping)).heap_classes
    assert "com.shop.Checkout" in {c.class_name for c in classes}


def test_a_caller_config_ends_by_its_duration(tap_device, tmp_path):
    if tap_device.info().api_level < 29:
        pytest.skip("system traces need Android 10")
    config = (
        'buffers { size_kb: 4096 fill_policy: RING_BUFFER }\n'
        'data_sources { config { name: "linux.process_stats" target_buffer: 0 } }\n'
        "# duration_ms: 99 in a comment does not count\n"
        "duration_ms: 1500\n"
    )
    assert tap_device.start_system_trace(config_text=config) == config
    time.sleep(4)
    trace = tap_device.stop_system_trace(tmp_path / "short.perfetto-trace")
    assert trace.ended_before_stop and trace.size_bytes > 0, trace
    assert _device_traces(tap_device.serial) == ""
    with pytest.raises(TapError):
        tap_device.stop_system_trace(tmp_path / "again.perfetto-trace")


def test_records_native_and_java_heap_profiles_in_a_trace(tap_device, tmp_path):
    api = tap_device.info().api_level
    if api < 29:
        pytest.skip("heap profiles need Android 10")
    trace_processor = pytest.importorskip("perfetto.trace_processor", reason="needs the perfetto package")
    app = launch(tap_device, ".MotionActivity")
    java = [app.package_name] if api >= 30 else []
    with tap_device.system_trace(
        tmp_path / "heap.perfetto-trace", max_seconds=30,
        native_heap_packages=[app.package_name], java_heap_packages=java,
    ) as run:
        app.element(res("motion_button")).tap()
        app.await_animation_end(stable_for=0.5, timeout=10)
    tp = trace_processor.TraceProcessor(trace=str(run.trace.path))
    try:
        def count(sql: str) -> int:
            return next(iter(tp.query(sql))).n

        # heapprofd sampled the fixture's allocations (Android 10 needs persist.heapprofd.enable).
        assert count("select count(*) n from heap_profile_allocation") > 0, run.trace.perfetto_output
        if java:
            # The Java heap graph holds the fixture's own classes.
            assert count("select count(*) n from heap_graph_class where name like 'io.github.noamcohen48.tap.fixture.%'") > 0
    finally:
        tp.close()


def _device_profiles(serial: str) -> str:
    """Tap's profile files left on the device; empty once a profile is collected or dropped."""
    return _adb_shell(serial, "ls /data/local/tmp/ | grep -E '^tap-[0-9a-f]{32}[.](perf[.]data|trace)$' || true")


def test_samples_the_cpu_of_a_debuggable_app(tap_device, tmp_path):
    if tap_device.info().api_level < 29:
        pytest.skip("app profiles need Android 10")
    app = launch(tap_device, ".MotionActivity")
    with app.cpu_profile(tmp_path / "motion.perf.data", max_seconds=30) as run:
        app.element(res("motion_button")).tap()
        app.await_animation_end(stable_for=0.5, timeout=10)
    profile = run.profile
    data = profile.path.read_bytes()
    assert data.startswith(b"PERFILE2"), data[:16]
    assert profile.size_bytes == len(data) and hashlib.sha256(data).hexdigest() == profile.sha256
    assert profile.format == "simpleperf-perf-data" and not profile.ended_before_stop
    assert "Samples recorded" in profile.profiler_output, profile.profiler_output
    assert profile.started_monotonic_ns < profile.finished_monotonic_ns
    assert _device_profiles(tap_device.serial) == ""

    analysis = tap_device.owner_connection.analysis
    report = _analysed(lambda: analysis.cpu_profile(profile.path, stacks=True))
    assert (report.event, report.package_name) == ("cpu-clock", app.package_name)
    api = tap_device.info().api_level
    assert report.android_api == (api if api > 29 else None)  # Android 10's simpleperf does not record it
    assert report.samples > 0 and sum(t.samples for t in report.threads) == report.samples
    assert sum(f.self_event_count for f in report.functions) == sum(s.event_count for s in report.stacks) == report.event_count
    looper = [f for f in report.functions if f.name == "android.os.Looper.loop"]
    assert looper and looper[0].total_samples > 0, report.functions[:10]
    main = analysis.cpu_profile(profile.path, main_thread_only=True)
    assert [t.is_main for t in main.threads] == [True] and 0 < main.samples <= report.samples
    # Looper is not minified; a mapping that gives it another name shows simpleperf applying one.
    mapping = tmp_path / "mapping.txt"
    mapping.write_text("com.shop.Renamed -> android.os.Looper:\n    void run() -> loop\n")
    renamed = analysis.cpu_profile(profile.path, mapping=mapping)
    assert "com.shop.Renamed.run" in {f.name for f in renamed.functions}, renamed.functions[:10]
    with pytest.raises(TapError, match="could not read the profile"):
        analysis.cpu_profile(mapping)


def test_traces_the_methods_of_a_debuggable_app(tap_device, tmp_path):
    if tap_device.info().api_level < 29:
        pytest.skip("app profiles need Android 10")
    app = launch(tap_device, ".MotionActivity")
    pid = app.process().pid
    with app.method_trace(tmp_path / "motion.trace", sampling_interval_us=500) as run:
        app.element(res("motion_button")).tap()
        app.await_animation_end(stable_for=0.5, timeout=10)
    data = run.profile.path.read_bytes()
    assert data.startswith(b"*version\n"), data[:32]
    assert b"io/github/noamcohen48/tap/fixture" in data or b"io.github.noamcohen48.tap.fixture" in data
    assert run.profile.format == "art-method-trace"
    assert _device_profiles(tap_device.serial) == ""
    assert app.process().pid == pid, "the app survives its trace"


def test_an_app_android_will_not_profile_is_refused(tap_device, tmp_path):
    if tap_device.info().api_level < 29:
        pytest.skip("app profiles need Android 10")
    if _adb_shell(tap_device.serial, "getprop ro.debuggable") == "1":
        pytest.skip("a debuggable build profiles every app")
    with pytest.raises(TapError, match="debuggable/profileable"):
        tap_device.start_cpu_profile("com.android.phone")
    with pytest.raises(TapError, match="not profileable"):
        tap_device.start_method_trace("com.android.phone")
    assert _device_profiles(tap_device.serial) == ""
