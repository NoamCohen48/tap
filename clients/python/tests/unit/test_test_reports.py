"""What the pytest plugin tells the server: the running test, its result, and the lines that call."""
# pyright: reportMissingImports=false

from __future__ import annotations

import pytest

from tap_e2e import TapClient
from tap_e2e import _gen as pb
from tap_e2e._gen import test_pb2
from tap_e2e._source import MAX_FRAMES, SourceRoot

from .conftest import TOKEN

pytest_plugins = ["pytester"]


@pytest.fixture
def project(fake, pytester, monkeypatch):
    for name, value in {
        "PYTEST_DISABLE_PLUGIN_AUTOLOAD": "1", "TAP_SERVER": fake.address, "TAP_TOKEN": TOKEN,
        "TAP_SERIALS": "emulator-5554", "TAP_CAPTURE": "off", "TAP_APP_DEATHS": "off",
    }.items():
        monkeypatch.setenv(name, value)
    fake.devices.responder = lambda command: pb.CommandResult()
    pytester.makepyfile(pages="def go_back(device):\n    device.press_back()\n")
    return pytester


def test_every_test_is_reported_with_its_result_and_where_it_failed(fake, project):
    project.makepyfile("""
import pytest
from pages import go_back

def test_ok(tap_device):
    go_back(tap_device)

def test_bad(tap_device):
    assert 1 == 2, "wrong total"

def test_skipped(tap_device):
    pytest.skip("not today")

def test_without_a_device(): pass
""")
    project.runpytest_subprocess("-p", "tap_e2e.pytest_plugin", "-q").assert_outcomes(passed=2, failed=1, skipped=1)
    file = "test_every_test_is_reported_with_its_result_and_where_it_failed.py"
    assert [request.test.id for request in fake.tests.began] == [f"{file}::test_{n}" for n in ("ok", "bad", "skipped")]
    first = fake.tests.began[0]
    assert first.test.display_name == "test_ok" and first.test.project == str(project.path) and first.test.run_id
    assert len(first.attached_device_ids) == 1
    assert [request.outcome for request in fake.tests.ended] == [
        test_pb2.TEST_OUTCOME_PASSED, test_pb2.TEST_OUTCOME_FAILED, test_pb2.TEST_OUTCOME_SKIPPED,
    ]
    ok, bad, skipped = fake.tests.ended
    assert not ok.HasField("failure") and not skipped.HasField("failure")
    assert bad.failure.type == "AssertionError" and "wrong total" in bad.failure.message
    assert [(at.file, at.line, at.function) for at in bad.failure.source] == [(file, 8, "test_bad")]
    # The helper that pressed the button first, then the test that used it; no SDK and no pytest frames.
    stack = next(stack for method, stack in fake.auth.sources if method == "Execute")
    assert [(at.file, at.line, at.function) for at in stack.frames] == [("pages.py", 2, "go_back"), (file, 5, "test_ok")]


def test_a_server_that_cannot_take_reports_changes_nothing(fake, project):
    fake.tests.broken = True
    project.makepyfile("def test_ok(tap_device): tap_device.press_back()")
    project.runpytest_subprocess("-p", "tap_e2e.pytest_plugin", "-q").assert_outcomes(passed=1)
    assert fake.tests.ended == []


def test_other_clients_send_no_lines(fake):
    with TapClient.create(fake.address, TOKEN) as client:
        client.info()
    assert fake.auth.sources == []


def test_a_stack_is_cut_to_what_the_server_takes_and_names_only_project_files(tmp_path):
    module = tmp_path / "deep.py"
    module.write_text("def deep(n, root):\n    return deep(n - 1, root) if n else root.stack()\n")
    installed = tmp_path / "venv" / "lib" / "site-packages" / "lib.py"
    names: dict = {}
    exec(compile(module.read_text(), str(module), "exec"), names)
    frames = names["deep"](20, SourceRoot(tmp_path))
    assert len(frames) == MAX_FRAMES and {frame.file for frame in frames} == {"deep.py"}
    exec(compile("def installed(root): return root.stack()", str(installed), "exec"), names)
    assert names["installed"](SourceRoot(tmp_path)) == []


FILE = b"<!doctype html><p>the run</p>"

TESTS = '''
import pytest

def test_ok(tap_device):
    tap_device.press_back()

def test_bad(tap_device):
    tap_device.press_back()
    assert 1 == 2, "wrong total"

def test_no_device():
    assert False

@pytest.fixture
def broken_cleanup():
    yield
    raise RuntimeError("cleanup")

def test_cleanup(broken_cleanup, tap_device):
    pass
'''


def run_files(project):
    return {path.name: path.read_bytes() for path in project.path.rglob("test_*.html")}


def test_no_file_is_made_unless_it_is_asked_for(fake, project):
    project.makepyfile(TESTS)
    project.runpytest_subprocess("-p", "tap_e2e.pytest_plugin", "-q")
    assert fake.tests.saved == [] and run_files(project) == {} and fake.evidence.policies == []


def test_a_failed_test_is_saved_as_one_file(fake, project, monkeypatch):
    monkeypatch.setenv("TAP_RUN_FILE", "failed")
    path = project.makepyfile(TESTS)
    project.runpytest_subprocess("-p", "tap_e2e.pytest_plugin", "-q")
    # The test without a device has nothing to show; a cleanup that fails makes its test a failed one,
    # also when it is the last of the run and the connection closes with it.
    assert run_files(project) == {"test_bad.html": FILE, "test_cleanup.html": FILE}
    bad, cleanup = fake.tests.saved
    assert (bad.test_attempt_id, bad.outcome) == ("attempt-2", test_pb2.TEST_OUTCOME_FAILED)
    assert bad.failure.type == "AssertionError" and "wrong total" in bad.failure_text
    assert bad.sources[0].file == path.name and bad.sources[0].text.startswith("def test_bad(tap_device):")
    assert "RuntimeError: cleanup" in cleanup.failure_text
    # The screens around the steps are kept for the time of each test, then no longer.
    assert [p.policy.before_input for p in fake.evidence.policies] == [True, False] * 3


def test_every_test_can_be_saved(fake, project, monkeypatch):
    monkeypatch.setenv("TAP_RUN_FILE", "all")
    monkeypatch.setenv("TAP_REPORT", "off")
    project.makepyfile("def test_ok(tap_device): tap_device.press_back()")
    project.runpytest_subprocess("-p", "tap_e2e.pytest_plugin", "-q").assert_outcomes(passed=1)
    assert run_files(project) == {"test_ok.html": FILE}
    assert fake.tests.saved[0].outcome == test_pb2.TEST_OUTCOME_PASSED


@pytest.mark.parametrize("which", ["failed", "all"])
def test_a_strict_xfail_that_passes_is_saved_as_a_failed_test(fake, project, monkeypatch, which):
    monkeypatch.setenv("TAP_RUN_FILE", which)
    project.makepyfile("""
import pytest

@pytest.mark.xfail(strict=True, reason="bug 12")
def test_fixed(tap_device):
    tap_device.press_back()
""")
    project.runpytest_subprocess("-p", "tap_e2e.pytest_plugin", "-q").assert_outcomes(failed=1)
    assert run_files(project) == {"test_fixed.html": FILE}
    saved, = fake.tests.saved
    assert saved.outcome == test_pb2.TEST_OUTCOME_FAILED and "bug 12" in saved.failure_text
    assert not saved.HasField("failure")
    assert fake.tests.ended[0].outcome == test_pb2.TEST_OUTCOME_FAILED


def test_a_server_the_run_started_is_stopped_after_the_last_file(fake, project, monkeypatch):
    monkeypatch.setenv("TAP_RUN_FILE", "all")
    monkeypatch.setenv("TAP_MANAGE_DAEMON", "true")
    monkeypatch.delenv("TAP_SERVER")
    project.makeconftest(f"""
import os, pathlib
from types import SimpleNamespace
from tap_e2e import pytest_plugin

def start():
    os.environ["TAP_SERVER"] = {fake.address!r}
    return SimpleNamespace(started=True)

def stop():
    files = sorted(path.name for path in pathlib.Path().rglob("test_*.html"))
    pathlib.Path("stopped.txt").write_text(" ".join(files))

pytest_plugin.start_daemon, pytest_plugin.stop_daemon = start, stop
""")
    project.makepyfile("def test_one(tap_device): pass\ndef test_two(tap_device): pass")
    project.runpytest_subprocess("-p", "tap_e2e.pytest_plugin", "-q").assert_outcomes(passed=2)
    assert (project.path / "stopped.txt").read_text() == "test_one.html test_two.html"


def test_a_file_that_cannot_be_made_fails_no_test(fake, project, monkeypatch):
    monkeypatch.setenv("TAP_RUN_FILE", "all")
    fake.tests.unsavable = True
    project.makepyfile("def test_ok(tap_device): tap_device.press_back()")
    project.runpytest_subprocess("-p", "tap_e2e.pytest_plugin", "-q").assert_outcomes(passed=1)
    assert run_files(project) == {}


def test_an_unknown_run_file_setting_is_refused(project, monkeypatch):
    monkeypatch.setenv("TAP_RUN_FILE", "sometimes")
    project.makepyfile("def test_ok(tap_device): pass")
    result = project.runpytest_subprocess("-p", "tap_e2e.pytest_plugin", "-q")
    assert result.ret != 0 and "tap_run_file must be" in result.stdout.str() + result.stderr.str()
