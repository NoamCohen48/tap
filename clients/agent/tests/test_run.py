"""Python scripts run in a real child process against the shared fake daemon."""

from __future__ import annotations

import json
import os
import subprocess
import sys

import pytest
from mcp import Client
from tap_e2e import _gen as pb

from tap_agent import cli
from tap_agent.mcp_server import create_server
from tap_agent.script import run_python

from .conftest import TOKEN
from .test_deaths import PKG, death


def test_run_creates_temporary_session_and_tags_calls_from_threads(fake, agent):
    fake.devices.listed = [pb.DeviceEntry(serial="first", state=pb.DEVICE_FREE)]
    code = """\
import threading
print(device.serial, app.__self__ is device)
thread = threading.Thread(target=device.press_back)
thread.start()
thread.join()
"""
    result = run_python(agent, code=code, capture_output=True)
    assert result.exit_code == 0
    assert result.stdout == "first True\n"
    assert "1 logged calls, 0 failed" in result.summary
    assert len(fake.connections.disconnects) == 1
    assert not agent.client.connections()
    page = json.loads(agent.history(as_json=True))
    (step,) = page["steps"]
    assert step["action"] == "run"
    assert step["parameters"] == {"script": "-c"}
    assert step["serial"] == "first"
    assert step["id"] == fake.devices.steps[-1]


def test_run_borrows_existing_device_and_detaches_only_its_own(fake, agent):
    agent.attach("first")
    assert run_python(agent, code="device.press_back()", capture_output=True).exit_code == 0
    assert not fake.devices.detaches

    failed = run_python(agent, code="raise SystemExit(23)", device="second", capture_output=True)
    assert failed.exit_code == 23
    assert fake.devices.detaches == ["attached-second"]
    assert not fake.connections.disconnects

    assert run_python(agent, code="pass", device="second", keep=True, capture_output=True).exit_code == 0
    assert {d.serial for d in agent.client.resume("agent").attached_devices()} == {"first", "second"}
    needs_primary = run_python(agent, code="raise AssertionError('must not run')", settle=True, capture_output=True)
    assert needs_primary.exit_code == 2
    assert "--settle needs --device" in needs_primary.summary


def test_cli_without_primary_runs_against_all_attached_devices(fake, agent):
    agent.attach("first")
    agent.attach("second")
    env = dict(os.environ, TAP_SERVER=fake.address, TAP_TOKEN=TOKEN, TAP_AGENT_DIR=str(agent.out_dir))
    code = """\
assert device is None and app is None
for item in devices:
    print(item.serial)
    item.press_back()
"""
    result = subprocess.run([sys.executable, "-m", "tap_agent", "run", "-c", code],
                            env=env, capture_output=True, text=True, timeout=10, check=True)
    assert result.stdout.splitlines() == ["first", "second"]
    assert "2 logged calls, 0 failed" in result.stderr
    (step,) = json.loads(agent.history(as_json=True))["steps"]
    assert not step.get("serial")
    assert fake.devices.steps[-2:] == [step["id"], step["id"]]
    assert not fake.devices.detaches and not fake.connections.disconnects


def test_run_variables_lists_live_bindings_without_daemon(monkeypatch, capsys, agent):
    monkeypatch.setenv("TAP_SERVER", "127.0.0.1:1")
    assert cli.main(["run", "variables"]) == 0
    names = [line.split()[0] for line in capsys.readouterr().out.splitlines()]
    assert {"device", "devices", "app", "connection", "client", "text"} <= set(names)
    result = run_python(agent, code=f"assert set({names!r}) <= globals().keys()", device="first", capture_output=True)
    assert result.exit_code == 0, result.stderr


def test_run_keep_places_new_attachment_in_requested_session(fake, agent):
    result = run_python(agent, code="assert connection.name == 'agent'", device="first", keep=True, capture_output=True)
    assert result.exit_code == 0
    assert agent.client.resume("agent").attached_devices()[0].serial == "first"


def test_run_timeout_renews_a_short_hold_and_releases_the_temporary_attachment(fake, agent):
    existing = agent.client.connect("agent", hold=1)
    reads = fake.connections.event_reads
    result = run_python(
        agent, code="import time; print('started'); time.sleep(30)",
        device="first", timeout=1.25, capture_output=True,
    )
    assert result.stdout == "started\n"
    assert result.exit_code == 1
    assert "timed out" in result.summary and "may be INDETERMINATE" in result.summary
    assert fake.connections.event_reads - reads >= 4
    assert fake.devices.detaches == ["attached-first"]
    assert agent.client.resume("agent").id == existing.id
    assert not fake.connections.disconnects


def test_run_settles_and_reports_watched_death_before_releasing(fake, agent):
    def respond(command):
        if command.HasField("press_key"):
            fake.devices.deaths.append(death(1))
        if command.HasField("device_info"):
            return pb.CommandResult(device_info=pb.DeviceInfo(current_package=PKG))
        return None

    fake.devices.responder = respond
    result = run_python(agent, code="device.press_back()", device="first", settle=True, capture_output=True)
    assert result.exit_code == 4
    assert f"{PKG} crashed" in result.summary
    assert len(fake.devices.snapshot_requests) == 2
    assert any(command.HasField("wait_screen_stable") for command in fake.devices.commands)
    assert fake.connections.disconnects
    (step,) = json.loads(agent.history(as_json=True))["steps"]
    assert step["app_deaths"][0]["package_name"] == PKG


def test_cli_file_inline_and_stdin_preserve_arguments_and_output(fake, tmp_path):
    env = dict(os.environ, TAP_SERVER=fake.address, TAP_TOKEN=TOKEN)
    script = tmp_path / "flow.py"
    script.write_text("import sys, helper; print(sys.argv[1:], device.serial, helper.value)\n"
                      "print('diagnostic', file=sys.stderr); sys.exit(17)\n")
    (tmp_path / "helper.py").write_text("value = 42\n")
    base = [sys.executable, "-m", "tap_agent", "run", "--device", "first"]
    result = subprocess.run([*base, str(script), "--flag"], env=env, capture_output=True, text=True, timeout=10, check=False)
    assert result.returncode == 17
    assert result.stdout == "['--flag'] first 42\n"
    assert result.stderr.startswith("diagnostic\nrun ")
    assert "exited 17" in result.stderr

    result = subprocess.run(
        [*base, "-c", "import sys; print(sys.argv)", "--", "--flag"], env=env,
        capture_output=True, text=True, timeout=10, check=True,
    )
    assert result.stdout == "['-c', '--flag']\n"
    result = subprocess.run(
        [*base, "-", "argument"], env=env, input="import sys; print(sys.argv, device.serial)\n",
        capture_output=True, text=True, timeout=10, check=True,
    )
    assert result.stdout == "['-', 'argument'] first\n"


@pytest.mark.skipif(os.name != "posix", reason="the runner uses POSIX process groups")
def test_cli_timeout_closes_output_from_a_scripts_child_process(fake):
    env = dict(os.environ, TAP_SERVER=fake.address, TAP_TOKEN=TOKEN)
    code = """\
import subprocess, sys
child = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(15)"])
print("child started")
child.wait()
"""
    result = subprocess.run(
        [sys.executable, "-m", "tap_agent", "run", "--device", "first", "--for", "2s", "-c", code],
        env=env, capture_output=True, text=True, timeout=10, check=False,
    )
    assert result.returncode == 1
    assert result.stdout == "child started\n"
    assert "timed out" in result.stderr


@pytest.mark.anyio
async def test_mcp_run_is_opt_in_and_captures_both_output_streams(fake, agent):
    assert "run_python" not in {tool.name for tool in await create_server(every_tool=True).list_tools()}
    async with Client(create_server(lambda _: agent, every_tool=True, allow_run=True), mode="legacy") as client:
        result = await client.call_tool("run_python", {
            "code": "import sys; print(device.serial); print('err', file=sys.stderr); sys.exit(19)",
            "device": "first",
        })
        assert result.is_error
        assert result.structured_content["exit_code"] == 19
        assert result.structured_content["stdout"] == "first\n"
        assert result.structured_content["stderr"] == "err\n"
