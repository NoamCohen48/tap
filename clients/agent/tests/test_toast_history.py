"""Retained toast history is ordered evidence, not a wait or a current-screen query."""
# pyright: reportMissingImports=false
import json

import anyio
import pytest
from mcp import Client
from tap_e2e import _gen as pb

from tap_agent import cli
from tap_agent.core import AgentError
from tap_agent.mcp_server import create_server
from tap_agent.targets import UsageError


def page():
    return pb.ToastHistory(stream_id="stream-one", next_sequence=9, oldest_sequence=8, gap=True, events=[
        pb.ToastEvent(sequence=8, at_epoch_ms=1000, toast=pb.Toast(text="Saved order", package_name="com.shop")),
        pb.ToastEvent(sequence=9, at_epoch_ms=2000, toast=pb.Toast(text="Done", package_name="com.other"), text_truncated=True),
    ])


def test_history_read_filters_without_losing_the_high_water_mark(fake, agent):
    agent.attach("emulator-5554")
    fake.devices.responder = lambda command: pb.CommandResult(toast_history=page())
    output = agent.toast("saved", package="com.shop", after="stream-one:2")
    assert "history gap" in output
    assert "#8 1000 toast 'Saved order' from 'com.shop'" in output
    assert "Done" not in output
    assert output.splitlines()[-1] == "next: --after stream-one:9"
    command = fake.devices.commands[-1]
    assert command.WhichOneof("op") == "read_toast_history"
    assert command.read_toast_history.after_sequence == 2
    data = json.loads(agent.toast(as_json=True))
    assert [e["sequence"] for e in data["events"]] == [8, 9]
    assert data["events"][1]["text_truncated"]
    assert data["next"] == "stream-one:9"
    assert "[text truncated]" in agent.toast()


@pytest.mark.parametrize(
    ("text", "mode", "ignore_case", "found"),
    [
        ("SAVED", None, False, True),
        ("saved", "contains", False, False),
        ("saved", "contains", True, True),
        ("Saved", "exact", False, False),
        ("Saved order", "exact", False, True),
        ("saved ORDER", "exact", True, True),
        ("Saved", "starts_with", False, True),
        ("order", "ends-with", False, True),
        ("Saved", "ends_with", False, False),
        (r"Saved \w+", "regex", False, True),
        ("Saved", "regex", False, False),  # the whole toast must match
        (r"saved \w+", "regex", False, False),
        (r"saved \w+", "regex", True, True),
    ],
)
def test_history_text_matches_under_the_mode(fake, agent, text, mode, ignore_case, found):
    agent.attach("emulator-5554")
    fake.devices.responder = lambda command: pb.CommandResult(toast_history=page())
    assert ("Saved order" in agent.toast(text, mode=mode, ignore_case=ignore_case)) is found


def test_an_unusable_pattern_or_mode_is_a_usage_error(fake, agent):
    agent.attach("emulator-5554")
    with pytest.raises(AgentError, match="invalid regex"):
        agent.toast("(", mode="regex")
    with pytest.raises(UsageError, match="unknown match mode"):
        agent.toast("x", mode="fuzzy")


def test_history_empty_reset_and_validation(fake, agent):
    agent.attach("emulator-5554")
    fake.devices.responder = lambda _: pb.CommandResult(toast_history=pb.ToastHistory(stream_id="new", reset=True, gap=True))
    assert "stream reset" in agent.toast()
    assert "No retained toasts" in agent.toast()
    for kwargs in ({"after": "s:-1"}, {"after": "nine"}, {"after": "s:"}, {"after": f"s:{2**63}"}, {"after": "x" * 129 + ":1"},
                   {"after": "s:١"}, {"mode": "exact"}, {"timeout": 2}):
        with pytest.raises(AgentError):
            agent.toast(**kwargs)
    with pytest.raises(AgentError):
        agent.toast(after="s:1", wait=True)


def test_cli_and_mcp_take_the_same_match_options(fake, agent):
    agent.attach("emulator-5554")
    fake.devices.responder = lambda command: (
        pb.CommandResult(toast_history=page())
        if command.HasField("read_toast_history")
        else pb.CommandResult(notification=pb.DeviceNotification(package_name="com.shop", title="Order 12"))
    )
    args = cli.parser().parse_args(["toast", r"saved \w+", "--mode", "regex", "--ignore-case"])
    assert "Saved order" in cli.run(args, agent)
    args = cli.parser().parse_args(["notification", "--wait", "--title", r"order \d+", "--mode", "regex", "--ignore-case"])
    assert "Order 12" in cli.run(args, agent)
    by_cli = fake.devices.commands[-1].await_notification.match
    assert (by_cli.title, by_cli.mode, by_cli.ignore_case) == (r"order \d+", pb.MATCH_REGEX, True)

    async def by_mcp():
        async with Client(create_server(lambda _: agent, every_tool=True)) as client:
            toasts = await client.call_tool("toast", {"text": r"saved \w+", "mode": "regex", "ignore_case": True})
            await client.call_tool("notification", {"wait": True, "title": r"order \d+", "mode": "regex", "ignore_case": True})
            return toasts

    result = anyio.run(by_mcp)
    assert not result.is_error and "Saved order" in result.content[0].text
    assert fake.devices.commands[-1].await_notification.match == by_cli


def test_cli_forwards_history_fields(fake, agent):
    agent.attach("emulator-5554")
    fake.devices.responder = lambda _: pb.CommandResult(toast_history=page())
    args = cli.parser().parse_args(["toast", "--after", "old:4", "--json"])
    assert json.loads(cli.run(args, agent))["next_sequence"] == 9
    assert fake.devices.commands[-1].read_toast_history == pb.ReadToastHistory(after_sequence=4, stream_id="old")
