"""The tools an MCP client is not told about at the start: one tool finds them, one runs them.

A client puts the schema of every listed tool into the model's context, whether it is used or not. All of
them take about 30,000 tokens, so only the everyday ones are listed (``@command(everyday=True)``)."""

import difflib
import json
import re
from collections.abc import Mapping
from typing import Annotated, Any

from mcp.server.mcpserver import Context  # pyright: ignore[reportMissingImports]
from mcp.server.mcpserver.exceptions import ToolError  # pyright: ignore[reportMissingImports]
from mcp.server.mcpserver.tools import Tool  # pyright: ignore[reportMissingImports]
from mcp_types import CallToolResult, TextContent, ToolAnnotations  # pyright: ignore[reportMissingImports]
from pydantic import Field, ValidationError


def more_tools(every: Mapping[str, Tool], listed: set[str]) -> list[Tool]:
    """``more_tools`` and ``use_tool`` for ``every`` tool, of which the client sees the ``listed`` ones."""

    async def more_tools(
        names: Annotated[list[str], Field(description="Tools to describe in full, with their arguments. Leave out for the list.")] = [],  # noqa: B006
    ) -> CallToolResult:
        if not names:
            return _said("\n".join(f"{name}: {_first(tool)}" for name, tool in every.items() if name not in listed))
        unknown = [name for name in names if name not in every]
        if unknown:
            return _unknown(unknown[0], every)
        return _said("\n\n".join(_described(every[name]) for name in names))

    async def use_tool(
        context: Context,
        name: Annotated[str, Field(description="As more_tools lists it.")],
        arguments: Annotated[dict[str, Any], Field(description="The tool's arguments, as more_tools(names=[name]) describes them.")] = {},  # noqa: B006
    ) -> CallToolResult:
        if name not in every:
            return _unknown(name, every)
        try:
            return await every[name].run(arguments, context)
        except ToolError as error:
            if not isinstance(error.__cause__, ValidationError):
                raise
            # Only what is wrong and where: pydantic's own text repeats the values, and one can be a secret.
            wrong = "; ".join(f"{'.'.join(map(str, one['loc']))}: {one['msg']}" for one in error.__cause__.errors())
            return _said(f"nothing was done, the arguments of {name} are wrong: {wrong}\n\n{_described(every[name])}", failed=True)

    rest = len(every.keys() - listed)
    return [
        Tool.from_function(
            more_tools, annotations=ToolAnnotations(read_only_hint=True),
            description=f"Lists the {rest} tools that are not among yours, or describes some of them: more gestures and controls, clipboard, "
                        "notifications, files, location, microphone and sound, recordings, performance traces, app data, Android services, "
                        "intents, emulators. Run them with use_tool.",
        ),
        Tool.from_function(
            use_tool, annotations=ToolAnnotations(destructive_hint=True, idempotent_hint=False),
            description="Runs a tool that more_tools lists, with the same result as if it were one of yours.",
        ),
    ]


def _first(tool: Tool) -> str:
    """The first sentence of what the tool says about itself."""
    text = " ".join((tool.description or "").split("\n\n")[0].split())
    return re.split(r"(?<!\.)\. ", text)[0].removesuffix(".")


def _described(tool: Tool) -> str:
    return f"{tool.name}: {tool.description}\narguments: {json.dumps(_plain(tool.parameters), ensure_ascii=False)}"


def _plain(schema: Any) -> Any:
    """The schema without the titles that only repeat the names."""
    if isinstance(schema, list):
        return [_plain(one) for one in schema]
    if not isinstance(schema, dict):
        return schema
    return {key: {name: _plain(one) for name, one in value.items()} if key == "properties" else _plain(value)
            for key, value in schema.items() if key != "title"}


def _unknown(name: str, every: Mapping[str, Tool]) -> CallToolResult:
    near = difflib.get_close_matches(name.replace("-", "_"), every, 3)
    return _said(f"there is no tool {name!r}; " + (f"did you mean {', '.join(near)}?" if near else "more_tools() lists them"), failed=True)


def _said(text: str, *, failed: bool = False) -> CallToolResult:
    return CallToolResult(content=[TextContent(type="text", text=text)], is_error=failed)
