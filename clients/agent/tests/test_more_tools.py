"""What an MCP client is told at the start, and how it reaches the rest."""
# pyright: reportMissingImports=false

from __future__ import annotations

import json

import pytest
from mcp import Client

from tap_agent.commands import COMMANDS
from tap_agent.mcp_server import create_server

EVERYDAY = {
    "devices", "attach", "release", "snapshot", "screenshot", "do", "replay", "tap", "fill", "type", "submit", "key", "scroll", "scroll_until",
    "swipe", "wait", "app", "permission", "toast", "history", "evidence", "condition", "map",
}


def _text(result) -> str:
    return result.content[0].text


@pytest.mark.anyio
async def test_a_client_is_told_of_the_everyday_tools_and_reaches_all(agent):
    async with Client(create_server(lambda _: agent), mode="legacy") as client:
        tools = {tool.name: tool for tool in (await client.list_tools()).tools}
        assert set(tools) == EVERYDAY | {"more_tools", "use_tool"}
        assert sum(len(json.dumps(tool.input_schema)) + len(tool.description) for tool in tools.values()) < 50_000
        assert '"title"' not in json.dumps([tool.input_schema for tool in tools.values()])
        assert tools["more_tools"].annotations.read_only_hint and tools["use_tool"].annotations.destructive_hint
        listed = {line.split(": ")[0] for line in _text(await client.call_tool("more_tools", {})).splitlines()}
        every = {command.tool for command in COMMANDS.values() if "mcp" in command.entries and not command.opt_in}
        assert listed == every - EVERYDAY


@pytest.mark.anyio
async def test_a_tool_that_is_not_listed_is_described_and_run(fake, agent):
    agent.attach("emulator-5554")
    async with Client(create_server(lambda _: agent), mode="legacy") as client:
        told = _text(await client.call_tool("more_tools", {"names": ["clipboard", "push"]}))
        assert told.startswith("clipboard: ") and "\n\npush: " in told and '"local_path"' in told and '"title"' not in told
        result = await client.call_tool("use_tool", {"name": "clipboard", "arguments": {"text": "hi"}})
        assert not result.is_error and _text(result).splitlines()[0] == "clipboard set (2 characters)"
        assert not (await client.call_tool("use_tool", {"name": "sessions"})).is_error


@pytest.mark.anyio
async def test_wrong_arguments_are_refused_with_the_right_ones_and_without_the_values(fake, agent):
    agent.attach("emulator-5554")
    async with Client(create_server(lambda _: agent), mode="legacy") as client:
        sent = len(fake.devices.commands)
        result = await client.call_tool("use_tool", {"name": "clipboard", "arguments": {"txt": "s3cret"}})
        assert result.is_error and "txt: Extra inputs are not permitted" in _text(result) and '"text"' in _text(result)
        assert "s3cret" not in _text(result)
        result = await client.call_tool("use_tool", {"name": "clipbord"})
        assert result.is_error and _text(result) == "there is no tool 'clipbord'; did you mean clipboard?"
        assert (await client.call_tool("more_tools", {"names": ["nope"]})).is_error
        assert (await client.call_tool("use_tool", {"tool": "clipboard"})).is_error
        assert len(fake.devices.commands) == sent


@pytest.mark.anyio
async def test_python_is_run_only_when_it_was_allowed(agent):
    async with Client(create_server(lambda _: agent), mode="legacy") as client:
        result = await client.call_tool("use_tool", {"name": "run_python", "arguments": {"code": "1"}})
        assert result.is_error and "there is no tool 'run_python'" in _text(result)
    async with Client(create_server(lambda _: agent, allow_run=True), mode="legacy") as client:
        assert "run_python" in {tool.name for tool in (await client.list_tools()).tools}
