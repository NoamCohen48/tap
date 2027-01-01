"""``--fast``: what is sent waits for nothing, and the screen is not read unless somebody asks."""
# pyright: reportMissingImports=false

from __future__ import annotations

import pytest  # type: ignore[import-not-found]

from tap_agent import AgentError, cli, steps
from tap_agent.commands import build_mcp
from tap_e2e import proto as pb

from .test_agent import _node, _screen
from .test_steps import _inputs, pages  # noqa: F401 - a fixture


def _reads(fake):
    return len(fake.devices.peek_requests) + len(fake.devices.snapshot_requests)


@pytest.fixture
def run(fake, agent, monkeypatch, capsys):
    agent.attach("emulator-5554")
    _screen(fake, _node("e1", "OK"))
    monkeypatch.setattr(cli, "Agent", lambda session: agent)

    def call(*words):
        fake.devices.commands.clear()
        before = _reads(fake)
        assert cli.main(list(words)) == 0
        sent = [c for c in fake.devices.commands if c.WhichOneof("op") not in ("read_toast_history", "device_info")]
        return capsys.readouterr().out, sent, _reads(fake) - before

    return call


@pytest.mark.parametrize("words", [
    ["tap", "text=OK"], ["fill", "text=OK", "new"], ["type", "text=OK", "new"], ["scroll", "text=OK", "down"], ["fling", "text=OK", "down"], ["key", "back"],
])
def test_a_fast_input_returns_without_a_look_at_the_screen(run, words):
    said, sent, reads = run(*words, "--fast")
    assert sent and all(command.fast for command in sent) and reads == 0
    assert len(said.splitlines()) == 1
    said, sent, reads = run(*words, "--fast", "--settle")
    assert all(command.fast for command in sent) and reads
    said, sent, reads = run(*words, "--no-settle")
    assert sent and not any(command.fast for command in sent)


@pytest.mark.parametrize("words", [["wait", "text=OK"], ["exists", "text=OK"], ["count", "text=OK"], ["inspect", "text=OK"], ["elements", "text=OK"]])
def test_a_fast_wait_or_read(run, words):
    assert all(command.fast for command in run(*words, "--fast")[1])
    assert not any(command.fast for command in run(*words)[1])


def test_every_input_has_it_as_a_tool():
    for tool in build_mcp.tools(lambda session: None, every=True):  # type: ignore[arg-type, return-value]
        fields = tool.parameters["properties"]
        if "expect_death" in fields or tool.name in ("wait", "scroll_until", "exists", "count", "inspect", "elements", "do"):
            assert fields["fast"]["type"] == "boolean" and fields["fast"]["default"] is False, tool.name


def test_fast_steps_look_only_after_the_last_one(fake, agent, pages):  # noqa: F811
    before = len(fake.devices.peek_requests)
    output = steps.run(agent, ["tap text=Apps", 'tap "text=Default apps"'], fast=True)
    assert output.splitlines()[:2] == ["1. tapped text=Apps", "2. tapped text=Default apps"] and "Browser" in output
    assert all(command.fast for command in fake.devices.commands if command.HasField("tap")) and _inputs(fake) == ["tap", "tap"]
    fast = len(fake.devices.peek_requests) - before
    steps.run(agent, ["tap text=Apps", "tap text=Apps"])
    assert 0 < fast < len(fake.devices.peek_requests) - before - fast


def test_only_the_last_fast_step_waits_for_a_crash_to_be_logged(fake, agent, pages, run):  # noqa: F811
    def waited(act):
        del fake.devices.death_requests[:]
        act()
        return [request.settle_ms for request in fake.devices.death_requests]

    assert waited(lambda: steps.run(agent, ["tap text=Apps", "tap text=Apps"], fast=True)) == [0, 300]
    assert waited(lambda: steps.run(agent, ["tap text=Apps", "tap text=Apps"])) == [300, 300]
    assert waited(lambda: run("tap", "text=Apps", "--fast")) == [0]
    fake.devices.responder = lambda command: pb.CommandResult(error=pb.Error(code=pb.ERR_NOT_FOUND)) if command.HasField("tap") else None
    with pytest.raises(AgentError):
        steps.run(agent, ["tap text=Gone", "tap text=Apps"], fast=True)
    assert fake.devices.death_requests[-1].settle_ms == 300  # it may have failed because of one


def test_waits_between_fast_steps_are_ordinary(fake, agent, pages):  # noqa: F811
    steps.run(agent, ["tap text=Apps", "wait text=Browser", "tap text=Default"], fast=True)
    assert [(c.WhichOneof("op"), c.fast) for c in fake.devices.commands if c.WhichOneof("op") in ("tap", "wait_visible")] == [
        ("tap", True), ("wait_visible", False), ("tap", True)]


@pytest.mark.parametrize("code, state", [(pb.ERR_NOT_FOUND, "wait_visible"), (pb.ERR_STALE_BEFORE_INPUT, "wait_visible"), (pb.ERR_NOT_INTERACTABLE, "wait_reachable")])
def test_a_page_that_is_not_ready_is_waited_for_once(fake, agent, pages, code, state):  # noqa: F811
    advance, refusals = fake.devices.responder, [1]

    def respond(command):
        if command.HasField("tap") and command.tap.selector.node.match.value == "Late" and refusals[0]:
            refusals[0] -= 1
            return pb.CommandResult(error=pb.Error(code=code))
        return advance(command)

    fake.devices.responder = respond
    assert "2. tapped text=Late" in steps.run(agent, ["tap text=Apps", "tap text=Late"], fast=True)
    assert [c.WhichOneof("op") for c in fake.devices.commands if c.WhichOneof("op") in ("tap", state)] == ["tap", "tap", state, "tap"]


def test_a_tap_that_may_have_been_sent_is_not_sent_again(fake, agent, pages):  # noqa: F811
    advance = fake.devices.responder
    fake.devices.responder = lambda c: (
        pb.CommandResult(error=pb.Error(code=pb.ERR_INDETERMINATE), mutation_started=True) if c.HasField("tap") and c.tap.selector.node.match.value == "Late" else advance(c))
    with pytest.raises(AgentError, match="may or may not have reached"):
        steps.run(agent, ["tap text=Apps", "tap text=Late"], fast=True)
    assert _inputs(fake) == ["tap", "tap"]


def test_a_routine_is_not_saved_from_fast_steps(agent, capsys, monkeypatch):
    monkeypatch.setattr(cli, "Agent", lambda session: agent)
    assert cli.main(["do", "--fast", "--save", "way", "key back"]) == 2
    assert "--save needs the screens between the steps, which --fast leaves out" in capsys.readouterr().err
