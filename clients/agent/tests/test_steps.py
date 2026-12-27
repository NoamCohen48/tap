"""Several steps in one call: what runs, what stops it, and what is reported."""
# pyright: reportMissingImports=false

from __future__ import annotations

import pytest  # type: ignore[import-not-found]

from tap_agent import AgentError, cli, steps
from tap_agent.core import EXIT_NO_DAEMON
from tap_agent.step_capture import may_have_run
from tap_agent.steps import execute, parse
from tap_e2e import proto as pb

from .test_agent import _node, _screen


def _inputs(fake, *ops):
    return [c.WhichOneof("op") for c in fake.devices.commands if c.WhichOneof("op") in (ops or ("tap", "set_text", "press_key"))]


@pytest.fixture
def pages(fake, agent):
    """A device that goes to the next page on every tap."""
    agent.attach("emulator-5554")
    shown = [
        (_node("e1", "Apps"),),
        (_node("e2", "Default apps"),),
        (_node("e3", "Browser"),),
    ]
    _screen(fake, *shown[0])

    def respond(command):
        if command.WhichOneof("op") == "tap":
            shown.append(shown.pop(0))
            _screen(fake, *shown[0])
        return None

    fake.devices.responder = respond
    return shown


@pytest.mark.parametrize("line", ["action -h", "tap --help", "--help", "app --help"])
def test_a_step_that_asks_for_help_prints_nothing(line, capsys):
    with pytest.raises(steps.UsageError):
        steps.parse([line])
    assert capsys.readouterr() == ("", "")


def test_steps_run_in_order_and_end_with_the_screen(fake, agent, pages):
    output = steps.run(agent, ["tap text=Apps", 'tap "text=Default apps"'])
    assert output.splitlines()[:2] == ["1. tapped text=Apps", "2. tapped text=Default apps"]
    assert "Browser" in output and "+ " not in output
    assert _inputs(fake) == ["tap", "tap"]


def test_each_step_is_recorded_as_its_own(agent, pages):
    steps.run(agent, ["tap text=Apps", 'tap "text=Default apps"'])
    assert agent.history(last="1m").count("tap") >= 2


def test_a_step_that_cannot_be_read_stops_all_of_them_before_any_runs(fake, agent, pages):
    for bad in ("tap", "snapshot", "tapp text=OK", 'tap "text=OK', "tap nokey=1", "tap text=OK --device other", "tap --help", "",
                "wait text=Save,index=0 --state one", "wait text=Save,index=2147483647"):
        with pytest.raises(AgentError, match="step 2") as failure:
            steps.run(agent, ["tap text=Apps", bad])
        assert failure.value.exit_code == 2
    assert _inputs(fake) == []


def test_a_target_without_quotes_is_one_target():
    read = steps.parse(["tap text=Dark theme", "wait text=Save as --timeout 5s", 'fill hint="First name" Ada', "tap @e3"])
    assert [step.args.target for step in read] == ["text=Dark theme", "text=Save as", "hint=First name", "@e3"]
    assert read[1].args.timeout == 5 and read[2].args.text == "Ada"
    read = steps.parse(["fill hint=First name Ada", "fill @e3 Ada Lovelace", 'fill text=Search settings "dark theme"', "fill id=q a b"])
    assert [(step.args.target, step.args.text) for step in read] == [
        ("hint=First name", "Ada"), ("@e3", "Ada Lovelace"), ("text=Search settings", "dark theme"), ("id=q", "a b"),
    ]


def test_the_screen_tells_an_unquoted_field_from_its_text(fake, agent):
    agent.attach("emulator-5554")
    _screen(fake, _node("e1", "Phone"), _node("e2", "Address"), _node("e3", "Address line 1"))
    steps.run(agent, ["fill text=Phone 555 0100 --sensitive", "fill text~=Address line 1 Main St", "type Dark theme"])
    sent = [c for c in fake.devices.commands if c.WhichOneof("op") in ("set_text", "type_text")]
    assert [getattr(c, c.WhichOneof("op")).text for c in sent] == ["555 0100", "Main St", "Dark theme"]
    assert steps.parse(["fill text=Phone 555 0100 --sensitive"])[0].args.sensitive


def test_a_tap_that_changes_nothing_stops_the_rest(fake, agent):
    agent.attach("emulator-5554")
    _screen(fake, _node("e1", "Apps"), _node("e2", "More"))
    with pytest.raises(AgentError) as failure:
        steps.run(agent, ["tap text=Apps", "tap text=More"])
    text = str(failure.value)
    assert "stopped: it changed nothing on the screen; not run:\n   2. tap text=More" in text
    assert text.rstrip().endswith('accepts=tap') and _inputs(fake) == ["tap"]


def test_filling_what_is_there_already_goes_on(fake, agent):
    agent.attach("emulator-5554")
    _screen(fake, _node("e1", "Ada"))
    assert "2. pressed" in steps.run(agent, ["fill text=Ada Ada", "key back"])


def test_a_missing_target_is_waited_for_once_and_then_reported(fake, agent, pages):
    advance, missing = fake.devices.responder, [2]

    def respond(command):
        if command.WhichOneof("op") == "tap" and command.tap.selector.node.match.value == "Late" and missing[0]:
            missing[0] -= 1
            return pb.CommandResult(error=pb.Error(code=pb.ERR_NOT_FOUND, message="no node matches"))
        return advance(command)

    fake.devices.responder = respond
    with pytest.raises(AgentError, match="2. ! tap text=Late") as failure:
        steps.run(agent, ["tap text=Apps", "tap text=Late", "key back"])
    assert "3. key back" in str(failure.value) and "Default apps" in str(failure.value)
    missing[0] = 1
    assert "2. tapped text=Late" in steps.run(agent, ["tap text=Default", "tap text=Late"])


def test_the_first_target_is_not_waited_for(fake, agent):
    agent.attach("emulator-5554")
    _screen(fake, _node("e1", "Apps"))
    fake.devices.responder = lambda c: pb.CommandResult(error=pb.Error(code=pb.ERR_NOT_FOUND)) if c.HasField("tap") else None
    with pytest.raises(AgentError, match="1. ! tap text=Gone"):
        steps.run(agent, ["tap text=Gone"])
    assert not any(c.HasField("wait_visible") for c in fake.devices.commands)


def test_a_ref_by_place_does_not_carry_over_to_another_page(fake, agent, pages):
    first, second = _node("e7", ""), _node("e7", "")
    for node, label in ((first, "Network"), (second, "Internet")):
        node.by_index = True
        node.content_description = label
    pages[0] = (_node("e1", "Apps"), first)
    pages[1] = (_node("e2", "Default apps"), second)
    _screen(fake, *pages[0])
    with pytest.raises(AgentError, match="@e7 is not what it was"):
        steps.run(agent, ["tap text=Apps", "tap @e7"])
    assert _inputs(fake) == ["tap"]


def test_a_secret_is_not_repeated_in_the_report(fake, agent):
    agent.attach("emulator-5554")
    _screen(fake, _node("e1", "Apps"))
    with pytest.raises(AgentError) as failure:
        steps.run(agent, ["tap text=Apps", "fill id=password hunter2 --sensitive"])
    assert "hunter2" not in str(failure.value)


def test_the_command_line_runs_steps(fake, monkeypatch, capsys, agent, pages):
    monkeypatch.setattr(cli, "Agent", lambda session: agent)
    monkeypatch.setattr(agent, "close", lambda: None)
    assert cli.main(["do", "tap text=Apps", 'tap "text=Default apps"']) == 0
    assert "2. tapped text=Default apps" in capsys.readouterr().out


def test_a_check_can_stop_a_step_before_it_is_sent(fake, agent, pages):
    looked = []

    def check(index, _, screen):
        looked.append((index, screen.nodes[0].text))
        return "not this one" if index else None

    report = steps.execute(agent, steps.parse(["tap text=Apps", 'tap "text=Default apps"', "key back"]), check=check)
    assert looked == [(0, "Apps"), (1, "Default apps")] and _inputs(fake) == ["tap"] and report.ran == report.started == 1
    assert 'stopped before step 2, which was not sent: not this one; not run:\n   2. tap "text=Default apps"\n   3. key back' in report.text


def test_an_input_that_may_have_been_sent_is_named(fake, agent):
    agent.attach("emulator-5554")
    _screen(fake, _node("e1", "Pay"))
    fake.devices.responder = lambda c: pb.CommandResult(error=pb.Error(code=pb.ERR_INDETERMINATE)) if c.HasField("tap") else None
    with pytest.raises(AgentError, match="step 1 may or may not have reached the device. Look at the screen; do not repeat it"):
        steps.run(agent, ["tap text=Pay", "key back"])
    assert _inputs(fake) == ["tap"]


def test_a_screen_that_cannot_be_read_before_a_step_is_an_ordinary_stop(fake, agent, pages, monkeypatch):
    read = agent._screen_now
    failing = [None, AgentError("the hierarchy went away")]

    def screen_now(device):
        if failing and (error := failing.pop(0)) is not None:
            raise error
        return read(device)

    monkeypatch.setattr(agent, "_screen_now", screen_now)
    monkeypatch.setattr("tap_agent.steps._run_step", lambda *_, **__: "done")
    report = steps.execute(agent, steps.parse(["key back", "key back"]), check=lambda *_: None)
    assert report.ran == 1 and "stopped before step 2, which was not sent: the screen could not be read (the hierarchy went away)" in report.text


def test_waits_between_steps_read_no_screen_and_the_last_one_is_printed_once(fake, agent, pages):
    advance = fake.devices.responder
    fake.devices.responder = lambda c: pb.CommandResult(bool=True) if c.HasField("exists") else advance(c)
    output = steps.run(agent, ["wait text=Apps", "scroll-until id=list text=Apps", "wait text=Apps --settle"])
    assert output.splitlines()[:4] == ["1. text=Apps is visible", "2. found text=Apps inside id=list", "3. text=Apps is visible", ""]
    assert output.count('"Apps"') == 1
    assert len(fake.devices.snapshot_requests) == 1 and not fake.devices.peek_requests


@pytest.mark.parametrize("bad", ["wait text=Save --state text", "key nokey", "tap text=OK --count 0", "tap text=OK --events nothing", "app launch com.example --extra novalue"])
def test_an_argument_the_step_would_refuse_stops_all_of_them_before_any_runs(fake, agent, pages, bad):
    with pytest.raises(AgentError, match="step 2") as failure:
        steps.run(agent, ["tap text=Apps", bad])
    assert failure.value.exit_code == 2 and _inputs(fake) == []


def test_a_sensitive_line_that_cannot_be_read_does_not_show_its_text(agent, pages):
    for line in ("fill id=password hunter2 extra words --sensitive --nope", "fill id=password 'hunter2 --sensitive", "fill id=password hunter2 --sens --nope"):
        with pytest.raises(AgentError) as failure:
            steps.run(agent, [line])
        assert "hunter2" not in str(failure.value) and "sensitive" in str(failure.value)


def test_steps_stop_at_a_call_the_server_lost_after_sending_it(agent, pages, monkeypatch):
    from tap_e2e import Element, FailureReason, ServerError

    def lost(*_args, **_options):
        raise ServerError("UNAVAILABLE", "lost", FailureReason.DAEMON_PRECONDITION)

    monkeypatch.setattr(Element, "tap", lost)
    with pytest.raises(AgentError, match="step 1 may or may not have reached the device"):
        steps.run(agent, ["tap text=Apps", 'tap "text=Default apps"'])


def test_a_daemon_lost_during_an_input_leaves_its_outcome_unknown(fake, agent, pages, monkeypatch):
    from tap_e2e import Element, ServerError

    def lost(*_args, **_options):
        raise ServerError("UNAVAILABLE", "socket closed")

    monkeypatch.setattr(Element, "tap", lost)
    with pytest.raises(AgentError, match="may have been carried out") as failure:
        agent.tap("text=Apps")
    assert failure.value.exit_code == EXIT_NO_DAEMON
    with pytest.raises(AgentError, match="do not repeat it") as failure:
        steps.run(agent, ["tap text=Apps", 'tap "text=Default apps"'])
    assert failure.value.exit_code == EXIT_NO_DAEMON


def _refuse(fake, failing):
    def respond(command):
        if command.WhichOneof("op") == failing:
            return pb.CommandResult(error=pb.Error(code=pb.ERR_NOT_FOUND), evidence=pb.CommandEvidence(input_outcome=pb.INPUT_OUTCOME_NOT_SENT))
        return None

    fake.devices.responder = respond


def test_a_step_whose_first_input_arrived_is_not_to_be_repeated(fake, agent):
    agent.attach("emulator-5554")
    _refuse(fake, "wait_state")
    report = execute(agent, parse(["type text=Apps abc"]))
    assert _inputs(fake, "tap", "type_text") == ["tap"]
    assert "may or may not have reached the device" in report.text and may_have_run(report.failure)
    _refuse(fake, "tap")
    report = execute(agent, parse(["type text=Apps abc"]))
    assert "it failed" in report.text and not may_have_run(report.failure)


@pytest.mark.parametrize("failing", ["dismiss_keyguard", "device_info"])
def test_a_command_that_fails_after_its_first_input_says_that_it_may_have_run(fake, agent, failing):
    agent.attach("emulator-5554")
    _refuse(fake, failing)
    with pytest.raises(AgentError) as failed:
        agent.screen("unlock")
    assert may_have_run(failed.value) and "check before you repeat it" in str(failed.value)
