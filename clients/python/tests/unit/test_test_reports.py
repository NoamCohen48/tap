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
