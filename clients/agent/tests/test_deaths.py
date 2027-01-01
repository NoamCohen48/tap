"""App deaths in tap-agent: every step reports new watched deaths once, --expect-death, the
deaths tool and step histories, over the in-process fake daemon."""
# pyright: reportAttributeAccessIssue=false, reportMissingImports=false

from __future__ import annotations

import json
import stat
import threading

import pytest  # type: ignore[import-not-found]
from mcp import Client
from tap_e2e import TapClient
from tap_e2e import _gen as pb

from tap_agent import Agent, AgentError, cli
from tap_agent.core import EXIT_APP_DIED, AppDiedStep
from tap_agent.mcp_server import create_server

from .conftest import TOKEN

PKG = "com.example.shop"
TRACE = (
    "FATAL EXCEPTION: main\nProcess: com.example.shop, PID: 23554\njava.lang.IllegalStateException: Out of stock\n"
    + "".join(f"\tat com.example.shop.Cart.f{i}(Cart.kt:{i})\n" for i in range(8))
)


def death(sequence: int, package: str = PKG, watched: bool = True, kind=pb.AppDeath.KIND_CRASH) -> pb.AppDeath:
    return pb.AppDeath(
        sequence=sequence,
        kind=kind,
        package_name=package,
        process_name=package,
        pid=23554,
        at_epoch_ms=1_790_000_014_107,
        exception_class="" if kind == pb.AppDeath.KIND_ANR else "java.lang.IllegalStateException",
        message="Input dispatching timed out" if kind == pb.AppDeath.KIND_ANR else "Out of stock",
        stack_trace="" if kind == pb.AppDeath.KIND_ANR else TRACE,
        watched=watched,
    )


def crashes(fake, record: pb.AppDeath):
    """The next command fails as AUT_CRASHED carrying ``record``, which the server then holds."""

    def respond(command: pb.Command) -> pb.CommandResult | None:
        if command.HasField("device_info"):
            return None
        # The server marks the death it puts in an error handled.
        carried = pb.AppDeath()
        carried.CopyFrom(record)
        carried.handled = True
        fake.devices.deaths.append(carried)
        return pb.CommandResult(error=pb.Error(code=pb.ERR_AUT_CRASHED, detail="WAIT_TIMEOUT", message=f"{PKG} crashed", app_death=carried))

    fake.devices.responder = respond


def test_a_step_reports_each_new_watched_death_once_with_frames_and_a_trace_file(fake, agent):
    agent.attach("emulator-5554")
    fake.devices.deaths += [death(1), death(2, package="com.google.android.gms", watched=False)]
    with pytest.raises(AppDiedStep) as died:
        agent.reporting_deaths(lambda: agent.tap("text=Pay"))
    assert died.value.exit_code == EXIT_APP_DIED
    out = str(died.value)
    lines = out.splitlines()
    assert lines[0] == "tapped text=Pay"
    assert lines[1] == f"! {PKG} crashed (pid 23554): java.lang.IllegalStateException: Out of stock"
    assert lines[2:7] == [f"    at com.example.shop.Cart.f{i}(Cart.kt:{i})" for i in range(5)]
    assert lines[7].startswith("  … 3 more frames; full trace: ")
    trace = agent.out_dir / "deaths" / "emulator-5554-attached-0001-com.example.shop.txt"
    assert str(trace) in lines[7] and "Cart.f7" in trace.read_text()
    assert stat.S_IMODE(trace.stat().st_mode) == 0o600
    assert lines[8] == f"  its screen is gone; `app launch {PKG}` to continue"
    assert "gms" not in out, "an unwatched app's death is not reported"
    assert fake.devices.acknowledged == [1], "the session took it: it explains no later failure"
    # Reported once: the next step says nothing more.
    assert agent.reporting_deaths(lambda: agent.tap("text=Pay")) == "tapped text=Pay"
    # Another agent process (the CLI) shares what was reported.
    other = Agent("agent", client=agent.client, out_dir=agent.out_dir)
    assert other.reporting_deaths(lambda: other.tap("text=Pay")) == "tapped text=Pay"


def test_an_anr_says_the_app_may_still_be_stuck(fake, agent):
    agent.attach("emulator-5554")
    fake.devices.deaths.append(death(1, kind=pb.AppDeath.KIND_ANR))
    with pytest.raises(AppDiedStep) as died:
        agent.reporting_deaths(lambda: agent.tap("text=Pay"))
    out = str(died.value)
    assert f"! {PKG} stopped responding (pid 23554): Input dispatching timed out" in out
    assert f"`app stop {PKG}`, then launch it again" in out and "full trace" not in out


def test_a_failed_step_keeps_its_error_and_adds_the_death(fake, agent):
    agent.attach("emulator-5554")
    crashes(fake, death(1))
    with pytest.raises(AgentError) as failure:
        agent.reporting_deaths(lambda: agent.tap("text=Pay"))
    message = str(failure.value)
    assert "AUT_CRASHED" in message and "the app died" in message
    # The error names the death; the block after it adds the frames, the trace file and the hint, not the summary again.
    assert message.count(f"{PKG} crashed") == 1 and "Cart.kt:0" in message and "full trace: " in message
    assert "`app launch com.example.shop` to continue" in message


def test_expect_death_turns_the_carried_crash_into_a_success(fake, agent):
    agent.attach("emulator-5554")
    crashes(fake, death(1))
    out = agent.reporting_deaths(lambda: agent.tap("text=Crash"), expect=True)
    assert out.splitlines()[0] == f"✓ {PKG} crashed (pid 23554): java.lang.IllegalStateException: Out of stock (expected)"
    assert "its screen is gone" not in out


def test_expect_death_waits_for_a_late_death_and_fails_without_one(fake, agent):
    agent.attach("emulator-5554")
    later = threading.Timer(0.3, lambda: fake.devices.deaths.append(death(1)))
    later.start()
    out = agent.reporting_deaths(lambda: agent.tap("text=Crash"), expect=True, expect_timeout=5)
    later.join()
    assert out.startswith("tapped text=Crash\n✓ ")
    with pytest.raises(AgentError, match="expected a watched app to crash or stop responding within"):
        agent.reporting_deaths(lambda: agent.tap("text=Crash"), expect=True, expect_timeout=0.3)
    # Another failure is still a failure.
    fake.devices.responder = lambda command: None if command.HasField("device_info") else pb.CommandResult(error=pb.Error(code=pb.ERR_NOT_FOUND))
    with pytest.raises(AgentError, match="NOT_FOUND"):
        agent.reporting_deaths(lambda: agent.tap("text=Crash"), expect=True, expect_timeout=0.3)


def test_deaths_lists_looks_up_one_trace_and_speaks_json(fake, agent):
    agent.attach("emulator-5554")
    assert agent.deaths() == "no watched app died on emulator-5554 since it was attached"
    fake.devices.deaths += [death(1), death(2, package="com.google.android.gms", watched=False)]
    assert agent.deaths() == f"#1 {PKG} crashed (pid 23554): java.lang.IllegalStateException: Out of stock"
    assert "#2 com.google.android.gms crashed" in agent.deaths(all_apps=True) and "(not watched)" in agent.deaths(all_apps=True)
    assert agent.deaths(trace=1).endswith(TRACE)
    with pytest.raises(AgentError, match="no death #9"):
        agent.deaths(trace=9)
    (entry,) = json.loads(agent.deaths(as_json=True))
    assert entry["sequence"] == 1 and entry["kind"] == "crash" and len(entry["top_frames"]) == 5
    assert fake.devices.death_requests[-1].package_name == "" and agent.deaths(package=PKG)
    assert fake.devices.death_requests[-1].package_name == PKG


def test_deaths_wait_blocks_until_a_watched_death_the_end_of_the_session_or_its_timeout(fake, agent, monkeypatch):
    agent.attach("emulator-5554")
    later = threading.Timer(0.3, lambda: fake.devices.deaths.extend([death(1, package="com.google.android.gms", watched=False), death(2)]))
    later.start()
    with pytest.raises(AppDiedStep) as died:
        agent.wait_for_death(timeout=5)
    later.join()
    assert died.value.exit_code == EXIT_APP_DIED
    out = str(died.value)
    assert out.startswith(f"#2 {PKG} crashed") and "gms" not in out and "deaths --trace 2" in out
    assert any(r.wait_ms > 0 for r in fake.devices.death_requests), "the server waits"
    assert 2 not in fake.devices.acknowledged, "only a notice: the next step still reports it"
    with pytest.raises(AppDiedStep, match=f"! {PKG} crashed"):
        agent.reporting_deaths(lambda: agent.tap("text=Pay"))

    assert agent.wait_for_death(timeout=0.3) == "no watched app died on emulator-5554 within 300ms"

    # The session ends while it waits: the device is gone, and so is the session.
    def end() -> None:
        monkeypatch.setattr(agent, "_attached", lambda serial: False)
        fake.devices.deny = True

    ending = threading.Timer(0.3, end)
    ending.start()
    assert agent.wait_for_death(timeout=5) == "session 'agent' ended; no watched app died on emulator-5554"
    ending.join()
    fake.devices.deny = False


def test_an_exported_step_keeps_the_deaths_it_reported_without_app_output(fake, agent):
    agent.attach("emulator-5554")
    crashes(fake, death(1))
    agent.reporting_deaths(lambda: agent.tap("text=Crash"), expect=True)
    fake.devices.responder = None
    (step,) = json.loads(agent.history(as_json=True))["steps"]
    assert step["app_deaths"] == [{
        "serial": "emulator-5554", "sequence": 1, "kind": "crash", "package_name": PKG, "process_name": PKG,
        "exception_class": "java.lang.IllegalStateException", "expected": True,
    }]
    assert "Out of stock" not in json.dumps(step), "a step history keeps no app output"


def test_the_cli_reports_deaths_and_expects_them(fake, monkeypatch, capsys, tmp_path):
    monkeypatch.setenv("TAP_SERVER", fake.address)
    monkeypatch.setenv("TAP_TOKEN", TOKEN)
    monkeypatch.setenv("TAP_AGENT_DIR", str(tmp_path / "cli"))
    assert cli.main(["attach", "emulator-5554", "-s", "cli"]) == 0
    fake.devices.deaths.append(death(1))
    capsys.readouterr()
    assert cli.main(["tap", "text=Pay", "-s", "cli"]) == EXIT_APP_DIED
    assert f"! {PKG} crashed" in capsys.readouterr().out, "the step's output, deaths included, stays on stdout"
    crashes(fake, death(2))
    assert cli.main(["tap", "text=Crash", "--expect-death", "-s", "cli"]) == 0
    assert f"✓ {PKG} crashed" in capsys.readouterr().out
    fake.devices.responder = None
    assert cli.main(["deaths", "-s", "cli"]) == 0
    assert capsys.readouterr().out.count("#") == 2
    assert cli.main(["deaths", "--wait", "--timeout", "200ms", "-s", "cli"]) == 0
    assert "within 200ms" in capsys.readouterr().out
    assert cli.main(["deaths", "--wait", "--json", "-s", "cli"]) == 2
    assert cli.main(["deaths", "--timeout", "1s", "-s", "cli"]) == 2


@pytest.mark.anyio
async def test_mcp_steps_report_deaths_and_take_expect_death(fake, tmp_path):
    agents = []

    def agent_for(session: str) -> Agent:
        agents.append(Agent(session, client=TapClient.create(fake.address, TOKEN), out_dir=tmp_path / "mcp"))
        return agents[-1]

    try:
        async with Client(create_server(agent_for, default_session="agent", every_tool=True), mode="legacy") as client:
            assert not (await client.call_tool("attach", {"serial": "emulator-5554"})).is_error
            fake.devices.deaths.append(death(1))
            result = await client.call_tool("tap", {"target": "text=Pay"})
            assert result.is_error and f"! {PKG} crashed" in result.content[0].text
            assert "after an ANR, stop it before launching again" in result.content[0].text
            assert "do not replay the step" in result.content[0].text
            crashes(fake, death(2))
            result = await client.call_tool("tap", {"target": "text=Crash", "expect_death": True})
            assert not result.is_error and f"✓ {PKG} crashed" in result.content[0].text
            fake.devices.responder = None
            result = await client.call_tool("deaths", {"trace": 2})
            assert not result.is_error and "Cart.kt:7" in result.content[0].text
    finally:
        for agent in agents:
            agent.client.close()


def test_a_reattached_serial_gets_the_trace_of_its_own_crash(tmp_path):
    from tap_e2e._proto import app_death

    from tap_agent.deaths import trace_file

    first = app_death(death(1), "emulator-5554")
    second = app_death(pb.AppDeath(**{f.name: v for f, v in death(1).ListFields() if f.name != "stack_trace"}, stack_trace="at Other.fix"), "emulator-5554")
    old = trace_file(tmp_path, "emulator-5554", "3f2a9c1e-1", first)
    new = trace_file(tmp_path, "emulator-5554", "77aa0b3d-2", second)
    assert old != new and "at Other.fix" in new.read_text() and "Out of stock" in old.read_text()
    assert trace_file(tmp_path, "emulator-5554", "3f2a9c1e-1", first) == old


def test_a_death_is_reported_when_its_files_cannot_be_written(fake, agent, monkeypatch):
    from tap_agent import deaths as output

    def full(*args):
        raise OSError("No space left on device")

    monkeypatch.setattr(output, "save_private", full)
    monkeypatch.setattr(output.Cursors, "save", full)
    agent.attach("emulator-5554")
    fake.devices.deaths.append(death(1))
    with pytest.raises(AppDiedStep) as died:
        agent.reporting_deaths(lambda: agent.tap("text=Pay"))
    assert f"! {PKG} crashed" in str(died.value) and "the full trace could not be saved" in str(died.value)
    crashes(fake, death(2))
    assert "✓" in agent.reporting_deaths(lambda: agent.tap("text=Pay"), expect=True)


def test_a_check_that_fails_is_said_and_never_meets_an_expectation(fake, agent, monkeypatch):
    from tap_e2e import Device, TapError

    agent.attach("emulator-5554")

    def broken(self, after, fast=False):
        raise TapError("no answer")

    monkeypatch.setattr(Device, "take_unhandled_deaths", broken)
    out = agent.reporting_deaths(lambda: agent.tap("text=Pay"))
    assert out.startswith("tapped text=Pay\nWARNING: app deaths could not be checked") and "no answer" in out
    with pytest.raises(AgentError, match="the step ran, but whether a watched app died could not be checked"):
        agent.reporting_deaths(lambda: agent.tap("text=Pay"), expect=True, expect_timeout=0.1)


def test_an_earlier_death_does_not_meet_an_expectation(fake, agent):
    agent.attach("emulator-5554")
    fake.devices.deaths.append(death(1))
    with pytest.raises(AgentError, match="none did") as failure:
        agent.reporting_deaths(lambda: agent.tap("text=Crash"), expect=True, expect_timeout=0.3)
    assert f"! {PKG} crashed" in str(failure.value), "it is still reported"
    # Nor does the earlier one when it is what the step failed with.
    fake.devices.deaths.append(death(2))
    old = fake.devices.deaths[-1]
    fake.devices.responder = lambda command: None if command.HasField("device_info") else pb.CommandResult(
        error=pb.Error(code=pb.ERR_AUT_CRASHED, detail="NOT_FOUND", message="crashed", app_death=old))
    with pytest.raises(AgentError, match="AUT_CRASHED"):
        agent.reporting_deaths(lambda: agent.tap("text=Crash"), expect=True, expect_timeout=0.3)


def test_only_one_of_two_devices_deaths_with_the_same_sequence_is_expected(fake, agent, monkeypatch):
    from tap_e2e import Device
    from tap_e2e._proto import app_death

    agent.attach("emulator-5554")
    agent.attach("emulator-5556")
    monkeypatch.setattr(Device, "take_unhandled_deaths", lambda self, after, fast=False: [app_death(death(1), self.serial)])
    with pytest.raises(AppDiedStep) as died:
        agent.reporting_deaths(lambda: "stepped", expect=True)
    assert str(died.value).count("(expected)") == 1 and str(died.value).count(f"{PKG} crashed") == 2


def test_detach_and_release_report_the_last_deaths(fake, agent):
    agent.attach("emulator-5554")
    fake.devices.deaths.append(death(1))
    with pytest.raises(AppDiedStep) as died:
        agent.reporting_deaths(lambda: agent.detach())
    assert str(died.value).startswith("detached emulator-5554") and f"! {PKG} crashed" in str(died.value)
    agent.attach("emulator-5554")
    fake.devices.deaths.append(death(2))
    with pytest.raises(AppDiedStep) as died:
        agent.release()
    assert str(died.value).startswith("released session") and f"! {PKG} crashed" in str(died.value)
    assert agent._held() is None


def test_a_death_goes_to_the_step_that_reported_it_not_the_latest_one(fake, agent, monkeypatch):
    """The MCP server runs one agent's steps on several threads."""
    agent.attach("emulator-5554")
    reporting, other_done = threading.Event(), threading.Event()
    report = Agent._death_report

    def paused(self, *args, **kwargs):
        if threading.current_thread().name == "first":
            reporting.set()
            assert other_done.wait(10)
        return report(self, *args, **kwargs)

    monkeypatch.setattr(Agent, "_death_report", paused)
    failures = []

    def first():
        try:
            agent.reporting_deaths(lambda: agent.tap("text=Pay"))
        except AppDiedStep as died:
            failures.append(died)

    thread = threading.Thread(target=first, name="first")
    thread.start()
    assert reporting.wait(10)
    agent.reporting_deaths(lambda: agent.tap("text=Other"))
    fake.devices.deaths.append(death(1))
    other_done.set()
    thread.join()
    assert len(failures) == 1
    steps = json.loads(agent.history(as_json=True))["steps"]
    assert [bool(step.get("app_deaths")) for step in steps] == [True, False]


@pytest.mark.anyio
async def test_a_read_only_mcp_tool_names_a_death_and_leaves_it_to_the_next_step(fake, tmp_path):
    with TapClient.create(fake.address, TOKEN) as tap:
        agents: dict[str, Agent] = {}

        def agent_for(session: str) -> Agent:
            return agents.setdefault(session, Agent(session, client=tap, out_dir=tmp_path / session))

        async with Client(create_server(agent_for, default_session="agent", every_tool=True), mode="legacy") as client:
            assert not (await client.call_tool("attach", {"serial": "emulator-5554"})).is_error
            before = {path for path in tmp_path.rglob("*") if "deaths" in path.name}
            fake.devices.deaths.append(death(1))
            for _ in range(2):
                read = await client.call_tool("count", {"target": "text=Pay"})
                assert not read.is_error and f"{PKG} crashed" in read.content[0].text and "the next step reports it" in read.content[0].text
            assert fake.devices.acknowledged == []
            assert {path for path in tmp_path.rglob("*") if "deaths" in path.name} == before
            acted = await client.call_tool("tap", {"target": "text=Pay"})
            assert acted.is_error and "full trace" in acted.content[0].text and fake.devices.acknowledged == [1]
            assert PKG not in (await client.call_tool("count", {"target": "text=Pay"})).content[0].text
