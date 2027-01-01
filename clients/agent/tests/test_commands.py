"""One declaration per command (tap_agent/commands): what both surfaces make of it."""

import subprocess
import sys
from typing import Annotated, Literal

import pytest
from mcp.client import Client
from mcp.server.mcpserver import MCPServer

from tap_agent import cli
from tap_agent.commands import COMMANDS, build_cli, build_mcp
from tap_agent.commands.common import Device, Settle, acts, budget
from tap_agent.commands.registry import Arg, Misuse, Shortcut, command

from .test_agent import EXPECTED_TOOLS

CLI_ONLY = {"wifi", "goal", "mcp", "skill"}
UNDER_ANOTHER_VERB = {"unquarantine", "history_keep", "capture_clean"}


def test_every_verb_is_a_tool_but_for_the_ones_named_here():
    verbs = set(build_cli.verbs(cli.parser()))
    assert {verb.replace("-", "_") for verb in verbs - CLI_ONLY - {"run"}} == EXPECTED_TOOLS - UNDER_ANOTHER_VERB
    assert CLI_ONLY | {"run"} <= verbs
    assert {command.tool for command in COMMANDS.values() if command.opt_in} == {"run_python"}
    assert {command.tool for command in COMMANDS.values() if command.under} == UNDER_ANOTHER_VERB


def test_the_command_line_does_not_load_the_mcp_library():
    code = "import sys; from tap_agent import cli; cli.parser(); print([m for m in ('mcp', 'pydantic', 'anyio') if m in sys.modules])"
    assert subprocess.run([sys.executable, "-c", code], capture_output=True, text=True, check=True).stdout == "[]\n"


class _Agent:
    session = "agent"

    def observing_events(self, step, **kwargs):
        self.observed = kwargs
        return step()

    def reporting_deaths(self, step, *, expect=False, fast=False):
        self.reported = expect
        return step()


@pytest.fixture
def poke(monkeypatch):
    """A made-up command, only for the test, and the calls it got."""
    monkeypatch.setattr("tap_agent.commands.registry.COMMANDS", made := {})
    monkeypatch.setattr(build_cli, "COMMANDS", made)
    monkeypatch.setattr(build_mcp, "COMMANDS", made)
    calls = []

    @command("poke-it", help="Poke it")
    def poke_it(  # noqa: PLR0913
        agent, device: Device, target: str, how: Annotated[Literal["soft", "hard"] | None, Arg("How.")] = None, *,
        names: Annotated[list[str], Arg("Names.", flags=("--name",))] = [],  # noqa: B006
        within: Annotated[float, budget("A limit, unlike {names}.")] = 10.0,
        idle: Annotated[float | None, Arg("Idle.", unit="minutes")] = None,
        note: str | None = None, exact: Annotated[str | None, Arg(blank=True)] = None,
        level: Annotated[Literal["some", "all"], Arg(flags=(), shortcuts=(Shortcut(("--all",), "all", "All"),))] = "some",
        quick: bool = True, settle: Settle = None,
    ):
        """Pokes it, at length."""
        if note == "bad":
            raise Misuse("{names} and {note} do not go together")
        calls.append((device, target, how, names, within, idle, note, exact, level, quick, acts(settle)))
        return "poked"

    return calls


def test_the_command_line_reads_what_the_function_takes(poke):
    parse = cli_parser().parse_args
    agent = _Agent()
    assert build_cli.observed(parse(["poke-it", "x"]), agent) == "poked"
    assert poke.pop() == (None, "x", None, [], 10.0, None, None, None, "some", True, True)
    args = parse(["poke-it", "-d", "one", "x", "hard", "--name", "a", "--name", "b", "--within", "500ms", "--idle", "2m", "--note", "", "--all",
                  "--no-quick", "--no-settle", "--expect", "toast:hi"])
    assert build_cli.observed(args, agent) == "poked"
    assert poke.pop() == ("one", "x", "hard", ["a", "b"], 0.5, 120.0, "", None, "all", False, False)
    assert agent.observed["expect"] == ["toast:hi"] and agent.observed["device"] == "one"
    for wrong in (["poke-it"], ["poke-it", "x", "gently"], ["poke-it", "x", "--within", "3m"], ["poke-it", "x", "--quick"]):
        with pytest.raises(SystemExit):
            parse(wrong)
    with pytest.raises(ValueError, match="--name and --note do not go together"):
        build_cli.run(parse(["poke-it", "x", "--note", "bad"]), agent)
    help = build_cli.verbs(cli_parser())["poke-it"].format_help()
    assert "A limit, unlike --name (1ms..2m, default 10s)" in " ".join(help.split())


@pytest.mark.anyio
async def test_the_tool_takes_the_same_as_json(poke):
    agent = _Agent()
    server = MCPServer("test", tools=build_mcp.tools(lambda session: agent, every=True))
    async with Client(server, mode="legacy") as client:
        (tool,) = (await client.list_tools()).tools
        fields = tool.input_schema["properties"]
        assert (tool.name, tool.description, tool.input_schema["required"]) == ("poke_it", "Pokes it, at length.", ["target"])
        assert list(fields) == ["target", "how", "names", "within_seconds", "idle_minutes", "note", "exact", "level", "quick", "settle",
                                "expect_death", "events", "expect_events", "event_timeout_seconds", "fast", "session", "device"]
        assert fields["within_seconds"]["description"] == "A limit, unlike names."
        assert fields["within_seconds"]["maximum"] == 120 and fields["settle"]["default"] is True

        await client.call_tool("poke_it", {"target": "x"})
        assert poke.pop() == (None, "x", None, [], 10.0, None, None, None, "some", True, True)
        # What a model sends for an argument it leaves out.
        await client.call_tool("poke_it", {"target": "x", "how": "", "names": None, "note": "", "exact": "", "device": "", "session": None})
        assert poke.pop() == (None, "x", None, [], 10.0, None, None, "", "some", True, True)
        result = await client.call_tool("poke_it", {"target": "x", "idle_minutes": 2, "settle": False, "expect_death": True, "events": ["toast"]})
        assert not result.is_error and poke.pop()[5] == 120
        assert agent.reported and agent.observed["events"] == ["toast"]
        result = await client.call_tool("poke_it", {"target": "x", "note": "bad"})
        assert result.is_error and result.content[0].text == "names and note do not go together\n(invalid arguments)"
        for wrong in ({}, {"target": "x", "how": "gently"}, {"target": "x", "within_seconds": 121}, {"target": "x", "events": ["nothing"]}):
            assert (await client.call_tool("poke_it", wrong)).is_error
        assert poke == []
        misspelled = await client.call_tool("poke_it", {"target": "x", "setle": False})
        assert misspelled.is_error and "setle" in misspelled.content[0].text and poke == []


def cli_parser():
    return build_cli.parser(description="test")


@pytest.mark.parametrize("written", ["warn", "WARN", "W", "warning"])
def test_history_takes_a_priority_as_logcat_users_write_it(written):
    assert cli.parser().parse_args(["history", "--priority", written]).priority == "warn"


def test_history_refuses_an_unknown_priority_before_it_asks_the_server(capsys):
    with pytest.raises(SystemExit) as stopped:
        cli.main(["history", "--priority", "loud"])
    assert stopped.value.code == 2
    assert "unknown log priority 'loud'" in capsys.readouterr().err
