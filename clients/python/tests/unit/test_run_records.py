"""The structured run format and real pytest lifecycle, without a device."""
# pyright: reportMissingImports=false

import hashlib
import io
import json
import weakref
from concurrent.futures import ThreadPoolExecutor
from types import SimpleNamespace
from typing import cast
from zipfile import ZIP_STORED, ZipFile

import pytest

from tap_e2e._run_records import RunRecords
from tap_e2e._visual_report import VisualReport
from tap_e2e.visual import VisualFrame, VisualStep
from tap_e2e.device import Device
from tap_e2e.models import Capture, DeviceLogs
from tap_e2e.pytest_plugin import TestDevices as DeviceState, _capture_run_artifacts, pytest_runtest_protocol

pytest_plugins = ["pytester"]


def read(path):
    return json.loads(path.read_text())


def test_non_python_items_do_not_require_fixture_names():
    # Custom pytest.Item collectors need not implement pytest.Function.fixturenames.
    item = cast(pytest.Item, SimpleNamespace(stash=pytest.Stash()))
    hook = pytest_runtest_protocol(item, None)
    next(hook)
    with pytest.raises(StopIteration):
        next(hook)


def test_records_are_incremental_and_repeated_attempts_do_not_overwrite(tmp_path):
    run = RunRecords(tmp_path)
    first = run.start_test("tests/test_a.py::test_a[param/../x]")
    second = run.start_test("tests/test_a.py::test_a[param/../x]")
    assert first != second
    for key in (first, second):
        run.artifact(key, "screenshot", b"png", "png", "image/png", role="../left", serial="host:5555", generation=7)
        run.finish_test(key, "failed")
    # The files are usable before finalization (and survive a process that never finalizes).
    assert read(run.directory / "run.json")["status"] == "running"
    manifest = read(run.directory / "manifest.json")
    assert len({a["path"] for a in manifest["artifacts"]}) == 2
    for artifact in manifest["artifacts"]:
        path = run.directory / artifact["path"]
        assert path.is_relative_to(run.directory)
        assert path.read_bytes() == b"png"
        assert artifact["sha256"] == hashlib.sha256(b"png").hexdigest()
        assert artifact["size_bytes"] == 3
    run.finish("failed")
    events = [json.loads(line) for line in (run.directory / "events.jsonl").read_text().splitlines()]
    assert [event["seq"] for event in events] == list(range(1, len(events) + 1))
    assert events[-1]["type"] == "run_finished"
    assert read(run.directory / "run.json")["finished_at_epoch_ms"] is not None
    assert not list(run.directory.glob("*.tmp"))


def test_parallel_tests_have_complete_jsonl_records_and_distinct_paths(tmp_path):
    run = RunRecords(tmp_path)

    def record(index):
        key = run.start_test(f"test_{index}")
        run.artifact(key, "logcat", b"log", "txt", "text/plain")
        run.finish_test(key, "passed")

    with ThreadPoolExecutor(max_workers=4) as pool:
        list(pool.map(record, range(20)))
    run.finish("passed")
    assert len(read(run.directory / "manifest.json")["artifacts"]) == 20
    events = [json.loads(line) for line in (run.directory / "events.jsonl").read_text().splitlines()]
    assert len({event["seq"] for event in events}) == len(events)
    assert len({event["run_id"] for event in events}) == 1
    other = RunRecords(tmp_path)
    assert other.run_id != run.run_id


def test_interrupted_tests_and_reporting_errors_are_not_published_as_complete(tmp_path):
    run = RunRecords(tmp_path)
    run.start_test("never_finished")
    run.mark_incomplete()
    run.finish("interrupted")
    metadata = read(run.directory / "run.json")
    assert metadata["recording_status"] == "incomplete"
    assert metadata["tests"][0]["status"] == "incomplete"
    assert metadata["status"] == "interrupted"


def test_capture_keeps_good_parts_and_records_missing_parts_without_error_text(tmp_path):
    run = RunRecords(tmp_path)
    key = run.start_test("test_failure")
    captured = Capture("s1", None, None, None, None, {"screenshot": RuntimeError("secret-value")},
                       logs=DeviceLogs("logcat", False, "", "activities", "windows"))
    device = SimpleNamespace(serial="s1", generation=4, capture=lambda: captured)
    item = SimpleNamespace(config=SimpleNamespace(stash=pytest.Stash()))
    state = DeviceState({"device": cast(Device, device)}, ["s1"], failure=AssertionError("original failure"))
    _capture_run_artifacts(cast(pytest.Item, item), state, run, key)
    manifest = read(run.directory / "manifest.json")
    assert {a["part"] for a in manifest["artifacts"]} == {"failure", "logcat", "activities", "windows"}
    assert manifest["errors"][0]["part"] == "screenshot"
    assert manifest["errors"][0]["generation"] == 4
    assert "secret-value" not in (run.directory / "events.jsonl").read_text()


@pytest.mark.parametrize("report", ["on", "off"])
def test_pytest_records_final_setup_call_teardown_and_skip_outcomes(pytester, monkeypatch, report):
    monkeypatch.setenv("PYTEST_DISABLE_PLUGIN_AUTOLOAD", "1")
    monkeypatch.delenv("TAP_REPORT", raising=False)
    monkeypatch.delenv("TAP_ARTIFACTS", raising=False)
    pytester.makeconftest('''
import pytest
@pytest.fixture
def tap_client():
    return object()
@pytest.fixture
def broken(tap_client):
    raise RuntimeError("setup secret")
@pytest.fixture
def cleanup(tap_client):
    yield
    raise RuntimeError("teardown secret")
''')
    pytester.makepyfile('''
import pytest
def test_pass(tap_client): pass
def test_fail(tap_client): assert False, "call secret"
def test_setup(broken): pass
def test_teardown(cleanup): pass
@pytest.mark.skip(reason="skip secret")
def test_skip(tap_client): pass
''')
    result = pytester.runpytest_subprocess("-p", "tap_e2e.pytest_plugin", "-q", "-o", f"tap_report={report}")
    result.assert_outcomes(passed=2, failed=1, errors=2, skipped=1)
    root = pytester.path / "tap-artifacts"
    if report == "off":
        assert not root.exists()
        return
    runs = list(root.glob("*/run.json"))
    assert len(runs) == 1
    metadata = read(runs[0])
    assert metadata["status"] == "failed"
    outcomes = {test["identity"].split("::")[-1]: test["status"] for test in metadata["tests"]}
    assert outcomes == {"test_pass": "passed", "test_fail": "failed", "test_setup": "failed", "test_teardown": "failed", "test_skip": "skipped"}
    failure = next(test for test in metadata["tests"] if test["identity"].endswith("::test_fail"))
    assert failure["error_type"] == "AssertionError"
    text = (runs[0].parent / "events.jsonl").read_text()
    assert "call secret" not in text and "setup secret" not in text and "skip secret" not in text


def test_retry_plugin_internal_protocol_loop_gets_separate_attempts(pytester, monkeypatch):
    monkeypatch.setenv("PYTEST_DISABLE_PLUGIN_AUTOLOAD", "1")
    monkeypatch.delenv("TAP_REPORT", raising=False)
    monkeypatch.delenv("TAP_ARTIFACTS", raising=False)
    pytester.makeconftest('''
from _pytest.runner import runtestprotocol
def pytest_runtest_protocol(item, nextitem):
    runtestprotocol(item, nextitem=nextitem)
    runtestprotocol(item, nextitem=nextitem)
    return True
''')
    pytester.makepyfile('''
import pytest
@pytest.fixture
def tap_client(): return object()
def test_repeated(tap_client): pass
''')
    result = pytester.runpytest_subprocess("-p", "tap_e2e.pytest_plugin", "-q")
    result.assert_outcomes(passed=2)
    run_file = next((pytester.path / "tap-artifacts").glob("*/run.json"))
    attempts = read(run_file)["tests"]
    assert [test["attempt"] for test in attempts] == [1, 2]
    assert [test["status"] for test in attempts] == ["passed", "passed"]


def test_reporting_io_error_does_not_fail_a_passing_test(pytester, monkeypatch):
    monkeypatch.setenv("PYTEST_DISABLE_PLUGIN_AUTOLOAD", "1")
    monkeypatch.delenv("TAP_REPORT", raising=False)
    monkeypatch.delenv("TAP_ARTIFACTS", raising=False)
    root = pytester.path / "not-a-directory"
    root.write_text("occupied")
    pytester.makepyfile('''
import pytest
@pytest.fixture
def tap_client(): return object()
def test_ok(tap_client): pass
''')
    result = pytester.runpytest_subprocess("-p", "tap_e2e.pytest_plugin", "-q", "-o", f"tap_artifacts={root}")
    result.assert_outcomes(passed=1)
    assert "Tap run records incomplete" in result.stderr.str()


def test_visual_archive_releases_frames_and_refuses_late_callbacks():
    report = VisualReport()
    assert report.reserve() == 1
    assert report.reserve() == 2
    frame = VisualFrame(b"frame", 100, 200, (), None)
    reference = weakref.ref(frame)
    report.record(VisualStep(
        index=1, serial="fake", generation=1, operation="tap", description="tap",
        duration_ms=1, request_id=1, started_monotonic_ns=1, finished_monotonic_ns=2,
        error=None, error_detail=None, match_count=None, observed_text=None, frame=frame,
    ))
    del frame
    data = report.archive("test", "passed")
    assert data is not None
    with ZipFile(io.BytesIO(data)) as archive:
        assert archive.read("frames/1.jpg") == b"frame"
        timeline = json.loads(archive.read("timeline.json"))
        assert timeline["steps"][1]["result_received"] is False
    assert reference() is None
    assert report.reserve() is None
    late = VisualStep(
        index=2, serial="fake", generation=1, operation="tap", description="tap",
        duration_ms=1, request_id=2, started_monotonic_ns=3, finished_monotonic_ns=4,
        error=None, error_detail=None, match_count=None, observed_text=None,
        frame=VisualFrame(b"late", 100, 200, (), None),
    )
    assert late.frame is not None
    reference = weakref.ref(late.frame)
    report.record(late)
    del late
    assert reference() is None
    assert report.archive("test", "passed") is None


@pytest.mark.parametrize(("visual", "retry"), [("on", False), ("off", False), ("on", True)])
def test_pytest_visual_report_uses_the_original_tap_rpc(pytester, monkeypatch, visual, retry):
    monkeypatch.setenv("PYTEST_DISABLE_PLUGIN_AUTOLOAD", "1")
    monkeypatch.setenv("TAP_VISUAL_REPORT", visual)
    monkeypatch.setenv("TAP_REPORT", "on")
    monkeypatch.setenv("TAP_ARTIFACTS", str(pytester.path / "tap-artifacts"))
    if retry:
        pytester.makeconftest("""
from _pytest.runner import runtestprotocol

def pytest_runtest_protocol(item, nextitem):
    runtestprotocol(item, nextitem=nextitem)
    runtestprotocol(item, nextitem=nextitem)
    return True
""")
    pytester.makepyfile("""
import os
from types import SimpleNamespace
import pytest
from tap_e2e import Device, Timeouts, capture_visual_checkpoints, res
from tap_e2e import proto as pb

@pytest.fixture
def tap_device():
    calls = []
    def execute(request, timeout):
        calls.append(request.command.visual_checkpoint)
        evidence = pb.VisualCheckpoint(
            jpeg=b"frame", screen_width=100, screen_height=200, touch_x=40, touch_y=60,
            targets=[pb.Bounds(left=20, top=40, right=60, bottom=80)],
        )
        result = pb.CommandResult(done=pb.Done())
        if request.command.visual_checkpoint:
            result.visual_checkpoint.CopyFrom(evidence)
        return pb.ExecuteResponse(result=result)
    owner = SimpleNamespace(id="connection", ensure_usable=lambda _: None,
        client=SimpleNamespace(device_stub=SimpleNamespace(Execute=execute)))
    response = pb.AttachResponse(serial="fake", generation=1, attached_device_id="attachment")
    return Device(owner, response, Timeouts()), calls

def test_tap(tap_device):
    device, calls = tap_device
    target = device.screen.element(res("button"))
    target.tap()
    raw = []
    with capture_visual_checkpoints(raw.append):
        target.tap()
    assert calls == [os.environ["TAP_VISUAL_REPORT"] == "on", True]
    step, = raw
    assert step.frame.jpeg == b"frame"
    assert step.frame.touch == (40, 60)
""")
    pytester.runpytest_subprocess("-p", "tap_e2e.pytest_plugin", "-q").assert_outcomes(passed=2 if retry else 1)
    run = next((pytester.path / "tap-artifacts").iterdir())
    entries = read(run / "manifest.json")["artifacts"]
    if visual == "off":
        assert not entries
        return
    assert len(entries) == (2 if retry else 1)
    assert len({entry["path"] for entry in entries}) == len(entries)
    for entry in entries:
        content = (run / entry["path"]).read_bytes()
        assert hashlib.sha256(content).hexdigest() == entry["sha256"]
        assert entry["media_type"] == "application/zip"
        with ZipFile(io.BytesIO(content)) as archive:
            timeline = json.loads(archive.read("timeline.json"))
            assert timeline["schema"] == "tap-visual/1"
            step, = timeline["steps"]
            assert step["operation"] == "tap"
            frame = step["frame"]
            assert frame["phase"] == "before_action"
            assert frame["touch"] == {"x": 40, "y": 60}
            assert frame["targets"] == [{"left": 20, "top": 40, "right": 60, "bottom": 80}]
            assert archive.getinfo(frame["path"]).compress_type == ZIP_STORED
            assert archive.read(frame["path"]) == b"frame"
