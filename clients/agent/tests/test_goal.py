"""``tap-agent goal`` against a scripted Codex App Server: the loop, the check and the saved steps."""
# pyright: reportMissingImports=false

from __future__ import annotations

import dataclasses
import json
import pathlib
import stat
import sys
import threading
import time

import pytest  # type: ignore[import-not-found]

from tap_agent import AgentError, cli, goal
from tap_agent.deadline import Deadline
from tap_agent.flows import Face, Flows, durable
from tap_agent.render import ScreenSnapshot
from tap_agent.step_capture import sending
from tap_agent.steps import execute, parse
from tap_e2e import Device, ServerError
from tap_e2e import proto as pb

from .test_agent import _node, _screen

# Plays PLAN: per turn a list of tool calls, then the final message. What it was sent goes to LOG.
CODEX = '''#!{python}
import json, os, sys
plan = json.load(open(os.environ["PLAN"]))
log = open(os.environ["LOG"], "a")
def send(message):
    print(json.dumps(message), flush=True)
def receive():
    line = sys.stdin.readline()
    if not line:
        sys.exit()
    message = json.loads(line)
    log.write(line); log.flush()
    return message
threads = turns = 0
def play(message):
    global turns
    thread = message["params"]["threadId"]
    send({{"id": message["id"], "result": {{"turn": {{"id": "x"}}}}}})
    turn = plan[turns]; turns += 1; number = 900 + turns
    for name, arguments in [("do", {{"steps": steps}}) for steps in turn.get("do", [])] + turn.get("call", []):
        send({{"id": number, "method": "item/tool/call", "params": {{"threadId": thread, "tool": name, "arguments": arguments}}}})
        while serve(receive()) != number:  # a tool may have another thread asked first
            pass
    text = turn["say"] if isinstance(turn["say"], str) else json.dumps(turn["say"])
    send({{"method": "thread/tokenUsage/updated", "params": {{"threadId": thread, "tokenUsage": {{"last": {{"inputTokens": 100, "outputTokens": 5}}}}}}}})
    send({{"method": "item/completed", "params": {{"threadId": thread, "item": {{"type": "agentMessage", "text": text}}}}}})
    send({{"method": "turn/completed", "params": {{"threadId": thread, "turn": {{"id": "x", "status": "completed"}}}}}})
account = None
def serve(message):
    global threads, account
    method = message.get("method")
    if method == "initialize":
        send({{"id": message["id"], "result": {{"userAgent": "tap-agent/" + os.environ.get("FAKE_CODEX_VERSION", "0.179.0") + " (Linux)"}}}})
    elif method == "account/read":
        account = message["id"]  # answered late, as Codex does: after it was asked for a conversation
    elif method == "thread/start":
        threads += 1
        send({{"id": message["id"], "result": {{"thread": {{"id": f"t{{threads}}"}}}}}})
        if account is not None:
            send({{"id": account, "result": {{"account": {{"type": os.environ.get("ACCOUNT", "chatgpt")}}}}}})
            account = None
    elif method == "turn/start":
        play(message)
    else:
        return message.get("id")
while True:
    serve(receive())
'''
NO = {"say": {"done": False, "answer": "", "reason": "still on the first page"}}
YES = {"say": {"done": True, "answer": "Browser is the default.", "reason": ""}}


@pytest.fixture
def codex(tmp_path, monkeypatch):
    """Puts the scripted ``codex`` on PATH; call it with the plan, get what it received."""
    folder = tmp_path / "bin"
    folder.mkdir()
    program = folder / "codex"
    program.write_text(CODEX.format(python=sys.executable))
    program.chmod(0o755)
    log = tmp_path / "codex.log"
    monkeypatch.setenv("PATH", str(folder))
    monkeypatch.setenv("PLAN", str(tmp_path / "plan.json"))
    monkeypatch.setenv("LOG", str(log))

    def play(*turns):
        (tmp_path / "plan.json").write_text(json.dumps(turns))
        log.write_text("")
        return lambda: [json.loads(line) for line in log.read_text().splitlines()]

    return play


@pytest.fixture
def pages(fake, agent):
    agent.attach("emulator-5554")
    screens = {"home": (_node("e1", "Apps"), _node("e9", "Other")), "Apps": (_node("e2", "Default apps"),), "Default apps": (_node("e3", "Browser"),)}

    def respond(command):
        if command.WhichOneof("op") == "tap":
            _screen(fake, *screens.get(command.tap.selector.node.match.value, screens["home"]))
        if command.WhichOneof("op") == "snapshots":
            wanted = command.snapshots.selector.node.match.value
            return pb.CommandResult(snapshots=pb.ElementSnapshotList(
                elements=[pb.ElementSnapshot(text=node.text) for node in fake.devices.snapshot.nodes if node.text == wanted]))
        return None

    fake.devices.responder = respond
    _screen(fake, *screens["home"])
    return lambda name="home": _screen(fake, *screens[name])


def _taps(fake):
    return sum(c.HasField("tap") for c in fake.devices.commands)


def test_a_goal_runs_the_models_steps_checks_them_and_keeps_the_way(fake, agent, codex, pages):
    received = codex({"do": [["tap text=Apps", "tap text=Default apps"]], "say": "Browser"}, YES)
    outcome = goal.run(agent, "Which browser?")
    assert (outcome.done, outcome.answer, outcome.replayed, outcome.calls) == (True, "Browser is the default.", False, 1)
    assert outcome.steps == ["tap text=Apps", "tap text=Default apps"] and outcome.usage["replies"] == 2
    turns = [m["params"] for m in received() if m.get("method") == "turn/start"]
    assert "Goal: Which browser?" in turns[0]["input"][0]["text"] and '"Apps"' in turns[0]["input"][0]["text"]
    check = turns[1]["input"][0]["text"]
    assert turns[1]["threadId"] != turns[0]["threadId"] and '"Browser"' in check and "Claimed result: Browser" in check

    pages()  # back at the start: the same goal needs no model
    received = codex()
    again = goal.run(agent, "Which browser?")
    assert again.done and again.replayed and again.answer == outcome.answer and again.usage == {}
    assert received() == [] and _taps(fake) == 4
    saved = next(agent.out_dir.joinpath("flows").iterdir())
    assert stat.S_IMODE(saved.stat().st_mode) == 0o600


def test_goals_that_differ_only_in_case_or_spaces_are_kept_apart(tmp_path):
    flows = Flows(tmp_path)
    assert len({flows._path(goal_, None).name for goal_ in ("Log in as Bob", "Log in as bob", "Log in as  Bob")}) == 3


def _asked(received):
    """What each turn said to the model."""
    return [m["params"]["input"][0]["text"] for m in received() if m.get("method") == "turn/start"]


def _results(received):
    return [m["result"] for m in received() if "result" in m]


def test_saved_steps_are_not_run_on_another_screen(fake, agent, codex, pages):
    codex({"do": [["tap text=Apps"]], "say": "ok"}, YES)
    goal.run(agent, "Open apps")
    _screen(fake, _node("e5", "Something"), _node("e6", "Else"))
    codex({"say": "BLOCKED: not this app"})
    outcome = goal.run(agent, "Open apps")
    assert not outcome.done and outcome.reason == "not this app" and _taps(fake) == 1


def test_saved_steps_stop_at_a_screen_that_is_new_and_the_model_hears_what_ran(fake, agent, codex, pages):
    codex({"do": [["tap text=Apps", "tap text=Default apps"]], "say": "ok"}, YES)
    goal.run(agent, "Open apps")
    pages()
    fake.devices.responder = lambda c: _screen(fake, _node("e7", "Update now")) if c.HasField("tap") else None
    received = codex({"say": "BLOCKED: an update"})
    outcome = goal.run(agent, "Open apps")
    assert outcome.steps == ["tap text=Apps"] and _taps(fake) == 3
    said = _asked(received)[0]
    assert "this screen is not the one" in said and "never repeat it" in said and "1. tapped" in said


def test_the_model_hears_which_steps_ran_when_the_check_rejects_a_replay(fake, agent, codex, pages):
    codex({"do": [["tap text=Apps"]], "say": "ok"}, YES)
    goal.run(agent, "Add a contact")
    pages()
    fake.devices.responder = lambda c: _screen(fake, _node("e8", "Not saved")) if c.HasField("tap") else None
    received = codex(NO, {"say": "BLOCKED: full"})
    goal.run(agent, "Add a contact")
    said = _asked(received)[1]
    assert "never repeat it" in said and "1. tapped" in said and "still on the first page" in said


def test_an_answer_is_not_repeated_when_an_earlier_screen_says_something_else(fake, agent, codex, pages):
    """A scroll presses nothing, so other words do not stop it; the answer may have been among them."""
    tapped = fake.devices.responder

    def respond(command):
        return pages() if command.WhichOneof("op") == "scroll" else tapped(command)

    fake.devices.responder = respond

    def start(says):
        _screen(fake, _node("e1", "Apps"), _node("e9", "Other"), _node("e10", says))

    start("11 apps")
    steps = ["scroll text=Other down", "tap text=Apps"]
    codex({"do": [steps], "say": "ok"}, YES)
    assert goal.run(agent, "How many apps?").steps == steps
    start("12 apps")
    received = codex({"call": [["earlier", {}]], "say": {"done": True, "answer": "12 apps", "reason": ""}})
    outcome = goal.run(agent, "How many apps?")
    assert outcome.replayed and outcome.answer == "12 apps" and outcome.usage["replies"] == 1
    assert "12 apps" in _results(received)[0]["contentItems"][0]["text"]
    start("12 apps")
    codex()
    again = goal.run(agent, "How many apps?")
    assert again.answer == "12 apps" and again.usage == {}


def _in_front(fake, package="com.example", popup=False):
    fake.devices.snapshot.front.CopyFrom(pb.FrontWindow(package_name=package, popup=popup))


@pytest.mark.parametrize("package, popup", [("com.bank", False), ("com.example", True)])
def test_saved_steps_are_not_sent_to_another_app_or_window_with_the_same_controls(fake, agent, codex, pages, package, popup):
    _in_front(fake)
    codex({"do": [["tap text=Apps"]], "say": "ok"}, YES)
    assert goal.run(agent, "Open apps").done
    pages()
    _in_front(fake, package, popup)
    codex({"say": "BLOCKED: elsewhere"})
    outcome = goal.run(agent, "Open apps")
    assert outcome.reason == "elsewhere" and outcome.steps == [] and _taps(fake) == 1


@pytest.mark.parametrize("popup", [True, False])
def test_a_saved_step_is_not_sent_when_the_screen_asks_about_something_else(fake, agent, codex, monkeypatch, popup):
    agent.attach("emulator-5554")
    monkeypatch.setattr(goal, "FIND_TIMEOUT", 0.2)

    def asks(amount):
        words = _node("e5", f"Send {amount}?")
        words.interactive = False
        _screen(fake, _node("e1", "Send"), _node("e2", "Cancel"), words)
        _in_front(fake, popup=popup)

    asks("5 euros")
    codex({"do": [["tap text=Send"]], "say": "ok"}, YES)
    assert goal.run(agent, "Send it").done
    asks("500 euros")
    received = codex({"say": "BLOCKED: another amount"})
    outcome = goal.run(agent, "Send it")
    assert outcome.reason == "another amount" and outcome.steps == [] and _taps(fake) == 1
    assert "does not say what it said" in _asked(received)[0]


def test_steps_saved_in_an_older_format_are_not_used(fake, agent, codex, pages):
    codex({"do": [["tap text=Apps"]], "say": "ok"}, YES)
    goal.run(agent, "Open apps")
    kept = next(agent.out_dir.joinpath("flows").iterdir())
    kept.write_text(kept.read_text().replace("tap-flow/5", "tap-flow/4"))
    assert Flows(agent.out_dir / "flows").load("Open apps", None) == []


@pytest.mark.parametrize("settle", ["", " --no-settle"])
def test_a_checked_step_is_not_sent_when_the_last_look_fails(fake, agent, pages, monkeypatch, settle):
    monkeypatch.setattr("tap_agent.steps.FIND_TIMEOUT", 0.2)
    real, broken = Device.screen_snapshot, True

    def read(self, *args, **kwargs):
        if broken and kwargs.get("peek"):
            raise ServerError("UNAVAILABLE", "no answer")
        return real(self, *args, **kwargs)

    monkeypatch.setattr(Device, "screen_snapshot", read)
    steps = [f"tap text=Apps{settle}"]
    report = execute(agent, parse(steps), check=lambda index, step, screen: screen)
    assert report.failure is not None and "could not be read again" in report.text and _taps(fake) == 0
    broken = False
    assert execute(agent, parse(steps), check=lambda index, step, screen: screen).failure is None and _taps(fake) == 1


@pytest.mark.parametrize("settle", ["", " --no-settle"])
def test_a_checked_step_is_not_sent_to_a_window_that_came_after_the_check(fake, agent, pages, monkeypatch, settle):
    monkeypatch.setattr("tap_agent.steps.FIND_TIMEOUT", 0.0)
    _in_front(fake)

    def check(index, step, screen):
        _in_front(fake, "com.bank")
        return screen

    report = execute(agent, parse([f"tap text=Apps{settle}"]), check=check)
    assert "the window in front changed after the check" in report.text and _taps(fake) == 0


def test_a_saved_step_waits_for_its_target_and_is_not_sent_without_it(fake, agent, codex, pages, monkeypatch):
    codex({"do": [["tap text=Apps", "tap text=Default apps"]], "say": "ok"}, YES)
    goal.run(agent, "Which browser?")
    monkeypatch.setattr(goal, "FIND_TIMEOUT", 0.5)
    monkeypatch.setattr(goal.Face, "differs", lambda now, then: None)  # alike, but not the same

    _screen(fake, _node("e9", "Other"))
    threading.Timer(0.2, pages).start()
    codex(YES)
    before = _taps(fake)
    assert goal.run(agent, "Which browser?").replayed and _taps(fake) == before + 2

    _screen(fake, _node("e9", "Other"))
    codex({"say": "BLOCKED: no Apps"})
    outcome = goal.run(agent, "Which browser?")
    assert not outcome.done and outcome.steps == [] and _taps(fake) == before + 2


def test_an_answer_read_from_a_picture_is_always_checked_again(fake, agent, codex, pages):
    received = codex({"do": [["tap text=Apps"]], "call": [["screenshot", {}]], "say": "a red dot"}, {"call": [["earlier", {}]], **YES})
    assert goal.run(agent, "Which colour?").done
    assert any(item["type"] == "inputImage" for item in _results(received)[-1]["contentItems"])
    pages()
    codex(YES)
    assert goal.run(agent, "Which colour?").usage["replies"] == 1


def test_a_step_that_showed_nothing_is_repeated_and_the_answer_checked(fake, agent, codex, pages):
    """Music that plays or a favourite may show nowhere: a replay without that tap would look the same."""
    pages_responder = fake.devices.responder
    fake.devices.responder = lambda command: None if command.WhichOneof("op") == "tap" and command.tap.selector.node.match.value == "Default apps" else pages_responder(command)
    codex({"do": [["tap text=Apps"], ["tap text=Default apps"]], "say": "playing"}, YES)
    steps = goal.run(agent, "Play it").steps
    assert steps == ["tap text=Apps", "tap text=Default apps"]
    for _ in range(2):
        pages()
        codex(YES)
        outcome = goal.run(agent, "Play it")
        assert outcome.replayed and outcome.steps == steps and outcome.usage["replies"] == 1


def test_a_saved_step_finds_an_icon_button_by_what_its_picture_is_called(fake, agent):
    agent.attach("emulator-5554")
    button, icon = _node("e1", ""), _node("e2", "")
    icon.content_description, icon.interactive, icon.depth = "Search library", False, button.depth + 1
    _screen(fake, button, icon)
    screen = agent._screen_now(None)
    assert durable(screen.nodes[0], screen) == "desc=Search library,pkg=com.example"


def test_a_detour_is_left_out_and_the_shorter_way_is_checked_once(fake, agent, codex, pages):
    pages_responder = fake.devices.responder

    def respond(command):
        if command.WhichOneof("op") == "press_key":
            pages()
            return None
        return pages_responder(command)

    fake.devices.responder = respond
    codex({"do": [["tap text=Apps", "key back", "tap text=Apps", "tap text=Default apps"]], "say": "ok"}, YES)
    assert len(goal.run(agent, "Browser").steps) == 4
    for replies in (1, 0):
        pages()
        codex(*[YES] * replies)
        outcome = goal.run(agent, "Browser")
        assert outcome.steps == ["tap text=Apps", "tap text=Default apps"] and outcome.usage.get("replies", 0) == replies


def test_what_was_done_on_a_page_that_was_left_again_is_kept(fake, agent, codex, pages):
    """The first screen looks the same after it, but the tap on the second page was half of the goal."""
    def respond(command):
        if command.WhichOneof("op") == "press_key":
            pages()
            fake.devices.responder = respond
        elif command.HasField("tap"):
            _screen(fake, _node("e3", "Wi-Fi"), _node("e4", "More"), _node("e5", f"{_taps(fake)} networks"))

    fake.devices.responder = respond
    steps = ["tap text=Apps", "tap text=Wi-Fi", "key back", "tap text=Other"]
    codex({"do": [steps[:2], steps[2:]], "say": "ok"}, YES)
    assert goal.run(agent, "Wi-Fi on, then open Other").steps == steps
    kept, = Flows(agent.out_dir / "flows").load("Wi-Fi on, then open Other", None)
    assert list(kept.steps) == steps and kept.settled


def test_each_start_screen_keeps_its_own_way(fake, agent, codex, pages):
    home = [_node("e1", "Apps"), _node("e9", "Other")]
    other = [_node("e1", "Aplicaciones"), _node("e9", "Otros")]
    for screen, step in ((home, "tap text=Apps"), (other, "tap text=Aplicaciones")):
        _screen(fake, *screen)
        codex({"do": [[step]], "say": "ok"}, YES)
        assert goal.run(agent, "Open apps").steps == [step]
    assert len(Flows(agent.out_dir / "flows").load("Open apps", None)) == 2
    for screen, step in ((home, "tap text=Apps"), (other, "tap text=Aplicaciones")):
        _screen(fake, *screen)
        codex()
        outcome = goal.run(agent, "Open apps")
        assert outcome.replayed and outcome.steps == [step]


def test_a_switch_in_another_position_stops_the_saved_steps(fake, agent, codex):

    agent.attach("emulator-5554")

    def switch(on):
        node = _node("e4", "Dark theme")
        node.flags.append(pb.FLAG_CHECKABLE)
        if on:
            node.flags.append(pb.FLAG_CHECKED)
        _screen(fake, node)

    fake.devices.responder = lambda c: switch(True) if c.HasField("tap") else None
    switch(False)
    codex({"do": [["tap text=Dark theme"]], "say": "on"}, YES)
    assert goal.run(agent, "Dark theme on").done
    codex({"say": "it is on already"}, YES)  # it is still on: tapping again would turn it off
    assert goal.run(agent, "Dark theme on").done and _taps(fake) == 1
    switch(False)
    codex()
    assert goal.run(agent, "Dark theme on").replayed and _taps(fake) == 2


def test_another_result_is_checked_by_the_model(fake, agent, codex, pages):
    codex({"do": [["tap text=Apps"]], "say": "ok"}, YES)
    goal.run(agent, "Read the first entry")
    pages()
    fake.devices.responder = lambda c: _screen(fake, _node("e2", "Another entry")) if c.HasField("tap") else None
    codex({"say": {"done": True, "answer": "Another entry", "reason": ""}})
    outcome = goal.run(agent, "Read the first entry")
    assert outcome.replayed and outcome.answer == "Another entry" and outcome.usage["replies"] == 1


def test_a_failed_check_goes_back_to_the_model_and_is_never_reported_as_done(fake, agent, codex, pages):
    received = codex({"say": "done!"}, NO, {"say": "done now"}, NO, {"say": "really"}, NO)
    outcome = goal.run(agent, "Open apps")
    assert not outcome.done and outcome.reason == "still on the first page"
    assert sum("separate check" in json.dumps(m) for m in received()) == goal.CHECKS
    assert not agent.out_dir.joinpath("flows").exists()


def test_a_goal_cannot_install_or_clear_apps(fake, agent, codex, pages):
    received = codex({"do": [["app clear com.example"], ["app install com.example /tmp/x.apk"]], "say": "BLOCKED: no"})
    goal.run(agent, "Reset it")
    refused = _results(received)
    assert len(refused) == 2 and all(not r["success"] and "a goal may only" in r["contentItems"][0]["text"] for r in refused)


def test_steps_that_typed_a_secret_are_not_kept(fake, agent, codex, pages):
    codex({"do": [["fill text=Apps hunter2 --sensitive"]], "say": "ok"}, YES)
    assert goal.run(agent, "Log in").done
    assert not agent.out_dir.joinpath("flows").exists()


def test_text_typed_where_a_password_is_asked_for_is_not_kept(fake, agent, codex, pages):
    field = _node("e2", "")
    field.password = True
    _screen(fake, _node("e1", "Apps"), field)
    received = codex({"do": [["fill text=Apps hunter2"]], "say": "ok"}, YES)
    assert goal.run(agent, "Log in").done
    assert not agent.out_dir.joinpath("flows").exists()
    started = next(m["params"] for m in received() if m.get("method") == "thread/start")
    assert "--sensitive" in started["baseInstructions"]


def test_codex_gets_nothing_of_the_users_own_setup(agent, codex, pages):
    received = codex({"say": "ok"}, YES)
    goal.run(agent, "Open apps")
    threads = [m["params"] for m in received() if m.get("method") == "thread/start"]
    assert len(threads) == 2 and all(t["isolatedDynamicTools"] and t["ephemeral"] and t["environments"] == [] for t in threads)
    assert threads[1]["config"]["tool_output_token_limit"] * 4 > goal.EARLIER_CHARACTERS
    assert [t["name"] for t in threads[0]["dynamicTools"]] == ["do", "screen", "screenshot"]


@pytest.mark.parametrize(("name", "value", "says"), [("ACCOUNT", "apiKey", "codex login"), ("FAKE_CODEX_VERSION", "0.178.9", "0.179 or newer")])
def test_a_codex_that_cannot_be_used_is_refused_before_any_input(fake, agent, codex, pages, monkeypatch, name, value, says):
    monkeypatch.setenv(name, value)
    received = codex({"do": [["tap text=Apps"]], "say": "ok"}, YES)
    outcome = goal.run(agent, "Open apps")
    assert not outcome.done and says in outcome.reason and outcome.exit_code == 2
    assert _taps(fake) == 0 and _asked(received) == []


def test_a_goal_without_codex_ends_before_the_device_is_touched(fake, agent, pages, monkeypatch, tmp_path):
    monkeypatch.setenv("PATH", str(tmp_path))
    before = len(fake.devices.commands)
    with pytest.raises(AgentError, match="needs the Codex CLI") as refused:
        goal.run(agent, "Open apps", app="com.example")
    assert refused.value.exit_code == 2 and len(fake.devices.commands) == before


def test_a_goal_that_runs_out_of_time_ends_even_when_codex_is_a_script(agent, codex, pages, tmp_path):
    program = pathlib.Path(tmp_path / "bin" / "codex")
    program.write_text("#!/bin/sh\n/bin/sleep 20\n/bin/true\n")  # killing the shell alone leaves `sleep` with the pipe
    began = time.monotonic()
    outcome = goal.run(agent, "Open apps", timeout=1)
    assert not outcome.done and "ran out of time" in outcome.reason
    assert time.monotonic() - began < 10


def _last(*steps):
    return ["do", {"steps": list(steps), "last": True}]


def test_the_last_steps_are_checked_without_another_reply(fake, agent, codex, pages):
    received = codex({"call": [_last("tap text=Apps", "tap text=Default apps")], "say": "never asked for"}, YES)
    outcome = goal.run(agent, "Which browser?")
    assert (outcome.done, outcome.answer, outcome.calls, _taps(fake)) == (True, "Browser is the default.", 1, 2)
    assert len(_asked(received)) == 2 and outcome.usage["replies"] == 1  # the check's; the other turn was left
    assert [event for _, event in outcome.timeline] == ["first screen", "model ready", "steps", "2 of 2 steps ran", "check", "checked", "end"]
    pages()
    codex()
    assert goal.run(agent, "Which browser?").replayed


def test_last_steps_that_did_not_finish_it_go_on_in_the_same_turn(fake, agent, codex, pages):
    received = codex({"call": [_last("tap text=Apps"), _last("tap text=Default apps")], "say": "x"}, NO, YES)
    outcome = goal.run(agent, "Which browser?")
    assert outcome.done and outcome.steps == ["tap text=Apps", "tap text=Default apps"]
    told = next(r for r in _results(received) if "contentItems" in r)
    assert not told["success"] and "still on the first page" in told["contentItems"][0]["text"]
    asked = [m["params"]["threadId"] for m in received() if m.get("method") == "turn/start"]
    assert len(set(asked)) == 3  # every check is a conversation of its own


def test_last_steps_are_given_back_as_often_as_a_final_answer(agent, codex, pages):
    codex({"call": [_last("tap text=Apps"), _last("tap text=Default apps"), _last("tap text=Browser")], "say": "x"}, NO, NO, NO)
    outcome = goal.run(agent, "Which browser?")
    assert not outcome.done and outcome.reason == "still on the first page" and len(outcome.steps) == 3


def test_last_steps_that_stopped_early_are_not_checked(agent, codex, pages):
    received = codex({"call": [_last("tap text=Other", "tap text=Apps")], "say": "BLOCKED: gone"})
    outcome = goal.run(agent, "Which browser?")
    assert outcome.reason == "gone" and len(_asked(received)) == 1


def test_a_check_that_breaks_off_ends_the_goal_and_is_not_the_models_to_read(agent, codex, pages):
    codex({"call": [_last("tap text=Apps")], "say": "x"})  # no plan for the check: Codex crashes
    outcome = goal.run(agent, "Open apps")
    assert not outcome.done and "Codex stopped unexpectedly" in outcome.reason and outcome.steps == ["tap text=Apps"]


def test_codex_opens_while_the_app_starts(fake, agent, codex, pages, monkeypatch):
    received = codex({"do": [["tap text=Apps"]], "say": "ok"}, YES)
    real, sent = goal._Goal.start, []

    def slow(self):
        real(self)
        give_up = time.monotonic() + 5
        while len(sent) < 5 and time.monotonic() < give_up:
            sent[:] = [m["method"] for m in received()]
            time.sleep(0.02)

    monkeypatch.setattr(goal._Goal, "start", slow)
    assert goal.run(agent, "Open apps").done
    assert sent == ["initialize", "initialized", "account/read", "thread/start", "thread/start"]


def test_an_input_starts_from_the_screen_the_step_before_left(fake, agent, pages, monkeypatch):
    def looks():
        pages()
        before = len(fake.devices.peek_requests)
        assert execute(agent, parse(["tap text=Apps", "tap text=Default apps"])).failure is None
        return len(fake.devices.peek_requests) - before

    # However slow the machine is, the second input follows at once.
    monkeypatch.setattr("tap_agent.core.screen.AT_ONCE", 60.0)
    at_once = looks()
    monkeypatch.setattr("tap_agent.core.screen.AT_ONCE", 0.0)
    assert looks() - at_once == 2


def test_a_replay_stops_at_the_deadline_and_says_what_ran(fake, agent, codex, pages):
    codex({"do": [["tap text=Apps", "tap text=Default apps"]], "say": "ok"}, YES)
    goal.run(agent, "Open apps")
    pages()
    respond = fake.devices.responder

    def slow(command):
        if command.HasField("tap"):
            time.sleep(1.2)
        return respond(command)

    fake.devices.responder = slow
    codex()
    outcome = goal.run(agent, "Open apps", timeout=1)
    assert not outcome.done and "ran out of time" in outcome.reason and outcome.steps == ["tap text=Apps"] and _taps(fake) == 3


def test_a_wait_is_cut_to_the_time_left(fake, agent, codex, pages):
    seen = []

    def respond(command):
        if command.WhichOneof("op") == "wait":
            seen.append(command)
        return None

    fake.devices.responder = respond
    step = parse(["wait text=Apps --timeout 2m"])
    execute(agent, step, None, deadline=Deadline(5))
    assert step[0].args.timeout <= 5


def test_a_codex_that_dies_leaves_the_steps_that_ran(agent, codex, pages, monkeypatch, capsys):
    codex({"do": [["tap text=Apps"]]})  # has no answer to give: it crashes after the step
    outcome = goal.run(agent, "Open apps")
    assert not outcome.done and outcome.exit_code == 1 and outcome.steps == ["tap text=Apps"]
    assert "Codex stopped unexpectedly" in outcome.reason and "KeyError" in outcome.reason


def test_a_model_that_never_stops_calling_is_ended(fake, agent, codex, pages):
    received = codex({"call": [["screen", {}]] * (goal.MAX_CALLS + goal.REFUSALS + 5), "say": "x"})
    outcome = goal.run(agent, "Open apps")
    assert not outcome.done and "did not finish within" in outcome.reason
    results = _results(received)
    assert [r["success"] for r in results] == [True] * goal.MAX_CALLS + [False] * goal.REFUSALS


def test_steps_with_an_unknown_effect_are_not_kept(fake, agent, codex, pages, monkeypatch):
    real = goal.execute

    def uncertain(*args, **kwargs):
        report = real(*args, **kwargs)
        report.failure = AgentError("the device went away")
        with pytest.raises(ServerError) as lost, sending():
            raise ServerError("UNAVAILABLE", "lost")
        report.failure.__cause__ = lost.value
        return report

    monkeypatch.setattr(goal, "execute", uncertain)
    codex({"do": [["tap text=Apps"]], "say": "ok"}, YES)
    assert goal.run(agent, "Open apps").done
    assert not agent.out_dir.joinpath("flows").exists()


def test_the_command_line_reports_the_outcome(monkeypatch, capsys, agent, codex, pages):
    monkeypatch.setattr(cli, "Agent", lambda session: agent)
    monkeypatch.setattr(agent, "close", lambda: None)
    codex({"do": [["tap text=Apps"]], "say": "ok"}, YES)
    assert cli.main(["goal", "Open apps"]) == 0
    assert capsys.readouterr().out.startswith("done: Browser is the default.\n(1 step, 2 model replies")
    codex({"say": "BLOCKED: locked"})
    assert cli.main(["goal", "Something else", "--json"]) == 1
    assert '"done": false' in capsys.readouterr().out


def test_a_row_is_found_again_by_its_own_words(fake, agent):
    row, label, other = _node("e1", ""), _node("e2", "Internet"), _node("e3", "Internet")
    row.by_index, label.depth, label.interactive = True, 1, False
    agent.attach("emulator-5554")
    _screen(fake, row, label)
    screen = agent._screen_now(None)
    assert isinstance(screen, ScreenSnapshot)
    assert durable(screen.nodes[0], screen) == f"text=Internet,pkg={screen.nodes[0].window_package}"
    _screen(fake, row, label, other)
    screen = agent._screen_now(None)
    assert durable(screen.nodes[0], screen) is None
    assert parse(["tap text=Internet"])[0].refs == []


def test_a_saved_step_finds_a_field_by_its_hint(fake, agent):
    agent.attach("emulator-5554")
    phone, name = _node("e1", "Phone"), _node("e2", "Ada")
    for field, hint in ((phone, "Phone"), (name, "First name")):
        field.flags.append(pb.FLAG_EDITABLE)
        field.hint = hint
    _screen(fake, phone, name)
    screen = agent._screen_now(None)
    assert [durable(node, screen) for node in screen.nodes] == ["hint=Phone,pkg=com.example", "hint=First name,pkg=com.example"]


def _transfer(fake, sender, recipient, popup=True):
    """Labels that say who pays whom: only the order and the ids tell the two names apart."""
    def says(ref, text, name):
        node = _node(ref, text)
        node.interactive, node.resource_name = False, name
        return node

    _screen(fake, _node("e1", "Send"), _node("e2", "Cancel"), says("e5", sender, "from"), says("e6", recipient, "to"))
    _in_front(fake, popup=popup)
    fake.devices.snapshot.front.text = f"{sender}\n{recipient}"


def test_a_saved_step_is_not_sent_when_two_values_changed_places(fake, agent, codex, monkeypatch):
    agent.attach("emulator-5554")
    monkeypatch.setattr(goal, "FIND_TIMEOUT", 0.2)
    _transfer(fake, "Alice", "Bob")
    codex({"do": [["tap text=Send"]], "say": "ok"}, YES)
    assert goal.run(agent, "Pay").done
    _transfer(fake, "Bob", "Alice")
    codex({"say": "BLOCKED: the other way round"})
    outcome = goal.run(agent, "Pay")
    assert outcome.reason == "the other way round" and _taps(fake) == 1


def test_the_same_words_in_another_order_are_another_screen(fake, agent):
    agent.attach("emulator-5554")
    _transfer(fake, "Alice", "Bob")
    then = Face.of(agent._screen_now(None))
    assert then.differs(then) is None
    assert "does not say" in (dataclasses.replace(then, text=then.text[::-1]).differs(then) or "")


def test_the_id_of_what_says_a_text_counts_too(fake, agent):
    agent.attach("emulator-5554")
    _transfer(fake, "Alice", "Bob")
    then = Face.of(agent._screen_now(None))
    fake.devices.snapshot.nodes[2].resource_name, fake.devices.snapshot.nodes[3].resource_name = "to", "from"
    assert "does not say" in (Face.of(agent._screen_now(None)).differs(then) or "")


@pytest.mark.parametrize("settle", ["", " --no-settle"])
def test_a_saved_step_is_not_sent_when_the_dialog_changes_just_after_the_check(fake, agent, codex, monkeypatch, settle):
    agent.attach("emulator-5554")
    monkeypatch.setattr(goal, "FIND_TIMEOUT", 0.2)
    monkeypatch.setattr("tap_agent.steps.FIND_TIMEOUT", 0.2)
    _transfer(fake, "Alice", "Bob")
    codex({"do": [[f"tap text=Send{settle}"]], "say": "ok"}, YES)
    assert goal.run(agent, "Pay").done
    _transfer(fake, "Alice", "Bob")
    read = Device.screen_snapshot

    def late(self, *args, **kwargs):
        if kwargs.get("peek"):  # the last look before the input
            _transfer(fake, "Alice", "Charlie")
        return read(self, *args, **kwargs)

    monkeypatch.setattr(Device, "screen_snapshot", late)
    codex({"say": "BLOCKED: somebody else"})
    outcome = goal.run(agent, "Pay")
    assert outcome.reason == "somebody else" and _taps(fake) == 1
