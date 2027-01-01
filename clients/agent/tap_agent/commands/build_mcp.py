"""The MCP tools, built from the commands."""

import base64
import inspect
from collections.abc import Callable, Iterator, Mapping
from typing import Annotated, Any, Literal

import anyio  # pyright: ignore[reportMissingImports]
from mcp.server.mcpserver.tools import Tool  # pyright: ignore[reportMissingImports]
from mcp_types import (  # pyright: ignore[reportMissingImports]
    CallToolResult,
    ContentBlock,
    ImageContent,
    TextContent,
    ToolAnnotations,
)
from pydantic import BeforeValidator, Field, StrictInt

from ..after_input import paced
from ..core import EXIT_APP_DIED, EXIT_NO_DAEMON, EXIT_USAGE, Agent, AgentError
from ..targets import UsageError
from . import COMMANDS
from .common import SESSION, step_options
from .more_tools import more_tools
from .registry import READS, SECONDS, Arg, Command, Entry, Image, Param, Result

STEP = Entry("mcp", step_options)


def tools(agent_for: Callable[[str], Agent], *, allow_run: bool = False, every: bool = False) -> list[Tool]:
    """The everyday tools and the two that reach the others, or ``every`` tool. One that must be allowed is
    listed when it is."""
    built, listed = [], set()
    for command in COMMANDS.values():
        if "mcp" in command.entries and (allow_run or not command.opt_in):
            effect = command.effect
            hints = None if effect is None else ToolAnnotations(
                read_only_hint=effect.read_only, destructive_hint=effect.destructive, idempotent_hint=effect.idempotent)
            built.append(_strict(Tool.from_function(_tool(command, agent_for), name=command.tool, description=command.about, annotations=hints)))
            if command.everyday or command.opt_in:
                listed.add(command.tool)
    if every:
        return built
    return [tool for tool in built if tool.name in listed] + [_strict(tool) for tool in more_tools({tool.name: tool for tool in built}, listed)]


def _strict(tool: Tool) -> Tool:
    """The tool, refusing arguments it does not have. The library drops them: a misspelled ``device`` would
    clean every device's captures, and a misspelled ``sensitive`` would leave a password in the history."""

    class Arguments(tool.fn_metadata.arg_model, extra="forbid"):  # type: ignore[name-defined, misc]
        pass

    tool.fn_metadata.arg_model = Arguments
    tool.parameters = {**_plain(tool.parameters), "additionalProperties": False}
    return tool


def _plain(schema: Any) -> Any:
    """The schema without the titles that only repeat the names, which older versions of the library add."""
    if isinstance(schema, list):
        return [_plain(one) for one in schema]
    if not isinstance(schema, dict):
        return schema
    return {key: {name: _plain(one) for name, one in value.items()} if key == "properties" else _plain(value)
            for key, value in schema.items() if key != "title"}


def _tool(command: Command, agent_for: Callable[[str], Agent]) -> Callable[..., Any]:
    entry = command.entries["mcp"]
    params = [*entry.params, *(STEP.params if entry.observes else ())]
    fields = [_field(param, entry) for param in entry.params]
    if entry.observes:
        fields += [_field(param, STEP) for param in STEP.params]
    if command.session:
        fields.append(_text_field("session", SESSION))
    if entry.device is not None:
        fields.append(_text_field("device", entry.device))

    async def tool(**given: Any) -> CallToolResult:
        try:
            values = {param.name: _value(param, given[param.mcp_name]) for param in params}
            step = {param.name: values.pop(param.name) for param in STEP.params} if entry.observes else {}
            agent = agent_for(given.get("session", ""))
            device = given.get("device")
            if not device and not (entry.device is not None and entry.device.blank):
                device = None
            return await anyio.to_thread.run_sync(lambda: _run(command, entry, agent, device, values, step))
        except AgentError as error:
            return _error(error)
        except UsageError as error:
            return _error(AgentError(str(error), EXIT_USAGE))

    tool.__name__ = command.tool
    tool.__signature__ = inspect.Signature(fields, return_annotation=CallToolResult)  # type: ignore[attr-defined]
    return tool


def _run(command: Command, entry: Entry, agent: Agent, device: str | None, values: Mapping[str, Any], step: Mapping[str, Any]) -> CallToolResult:
    """The call, then the device events it caused and the app deaths not reported yet."""
    result = Result()

    def act() -> str:
        nonlocal result
        with paced(step.get("fast", False)):
            result = _result(entry.call(agent, device, values), values)
        return result.text

    def observed() -> str:
        if not step:
            return act()
        return agent.observing_events(act, device=device, events=step["events"], expect=step["expect_events"], timeout=step["event_timeout"])

    if not command.reports_deaths(values):
        observed()
        return _content(result, result.parts)
    if command.effect is READS or command.picture:
        text = agent.noting_deaths(observed)
    else:
        text = agent.reporting_deaths(observed, expect=step.get("expect_death", False), fast=step.get("fast", False))
    return _content(result, _with_text(result.parts, text))


def _result(output: str | Result | Iterator[str] | None, values: Mapping[str, Any]) -> Result:
    if isinstance(output, Result):
        return output
    if output is None or isinstance(output, str):
        return Result((output or "",))
    if values.get("duration") is None:
        raise UsageError("duration_seconds is needed: a tool returns once, when the time is over")
    return Result(("\n".join(output) or "(no events)",))


def _with_text(parts: tuple[str | Image, ...], text: str) -> tuple[str | Image, ...]:
    """``parts`` with the text of the whole step, which is their own and what was added to it."""
    images = tuple(part for part in parts if isinstance(part, Image))
    if not text:
        return images
    return (*images, text) if parts and isinstance(parts[0], Image) else (text, *images)


def _content(result: Result, parts: tuple[str | Image, ...]) -> CallToolResult:
    content: list[ContentBlock] = [
        TextContent(type="text", text=part) if isinstance(part, str)
        else ImageContent(type="image", data=base64.b64encode(part.data).decode("ascii"), mime_type=part.media_type)
        for part in parts
    ]
    return CallToolResult(content=content, structured_content=result.data, is_error=bool(result.exit_code))


def _error(error: AgentError) -> CallToolResult:
    text = str(error)
    if error.exit_code == EXIT_NO_DAEMON:
        text += "\nThe tap daemon must be running: ask the user to run `tap start`."
    elif error.exit_code == EXIT_USAGE:
        text += "\n(invalid arguments)"
    elif error.exit_code == EXIT_APP_DIED:
        text += "\n(the step ran, but a watched app died: after an ANR, stop it before launching again; do not replay the step)"
    evidence = error.evidence
    return CallToolResult(
        content=[TextContent(type="text", text=text)],
        structured_content={"command_evidence": evidence.to_dict()} if evidence is not None else None,
        is_error=True,
    )


def _field(param: Param, entry: Entry) -> inspect.Parameter:
    """The tool's parameter. A client may leave out an optional text or list, or send ``null`` or an
    empty one: a model does all of these."""
    arg = param.arg
    limits: dict[str, Any] = {"ge": arg.ge, "le": arg.le, "gt": arg.gt, "min_length": arg.min_length, "max_length": arg.max_length}
    limits = {name: limit for name, limit in limits.items() if limit is not None}
    default: Any = inspect.Parameter.empty if param.required else param.default
    kind: Any = _type(param)
    extra: list[Any] = []
    if param.many:
        kind = list[kind]
        if not param.required:
            default, extra = Field(default_factory=lambda: list(param.default or ())), [BeforeValidator(lambda value: value or [])]
    elif arg.mcp_default is not None:
        kind, default = bool, arg.mcp_default
    elif arg.narrows:
        return _narrowing_field(param.mcp_name, entry.told(arg.help))
    elif param.kind in ("str", "bytes") and param.optional and not arg.blank and arg.parse_mcp is None:
        default, extra = "", [BeforeValidator(lambda value: "" if value is None else value)]
    elif param.optional:
        kind = kind | None
        if param.kind == "choice":
            extra = [BeforeValidator(lambda value: value or None)]
    annotation = Annotated[(kind, *extra, Field(description=entry.told(arg.help) or None, **limits))]
    return inspect.Parameter(param.mcp_name, inspect.Parameter.KEYWORD_ONLY, default=default, annotation=annotation)


def _type(param: Param) -> Any:
    if param.kind == "int":
        return StrictInt
    if param.kind == "int|str":
        return str | StrictInt
    if param.kind == "bytes":
        return str
    if param.arg.mcp_choices:
        return Literal[param.arg.mcp_choices]
    return param.type


def _narrowing_field(name: str, help: str) -> inspect.Parameter:
    """A text that is given or left out, never ``null`` or empty (``Arg.narrows``)."""
    annotation = Annotated[str, Field(description=help, min_length=1, json_schema_extra=lambda schema: schema.pop("default", None))]
    return inspect.Parameter(name, inspect.Parameter.KEYWORD_ONLY, default=None, annotation=annotation)


def _text_field(name: str, arg: Arg) -> inspect.Parameter:
    if arg.narrows:
        return _narrowing_field(name, arg.help)
    if arg.blank:
        return inspect.Parameter(name, inspect.Parameter.KEYWORD_ONLY, default=None, annotation=Annotated[str | None, Field(description=arg.help)])
    annotation = Annotated[str, BeforeValidator(lambda value: "" if value is None else value), Field(description=arg.help)]
    return inspect.Parameter(name, inspect.Parameter.KEYWORD_ONLY, default="", annotation=annotation)


def _value(param: Param, given: Any) -> Any:
    """The argument as the command takes it."""
    arg = param.arg
    if given is None or given == "" and param.optional and not arg.blank:
        return None
    if arg.mcp_default is not None and given == arg.mcp_default:
        return None
    if arg.parse_mcp is not None:
        return arg.parse_mcp(given)
    return given * SECONDS[arg.unit] if arg.unit else given
