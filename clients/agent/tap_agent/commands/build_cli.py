"""The ``tap-agent`` command line, built from the commands."""

import argparse
from collections.abc import Callable, Iterator
from typing import Any

from ..after_input import paced
from ..core import Agent, AgentError
from ..targets import UsageError, format_duration, parse_duration
from . import COMMANDS
from .common import SESSION, json_object, step_options
from .registry import Entry, Param, Result

STEP = Entry("cli", step_options)
Output = str | Result | Iterator[str] | None


def parser(kind: type[argparse.ArgumentParser] = argparse.ArgumentParser, description: str | None = None, only: str | None = None) -> argparse.ArgumentParser:
    """The whole command line. With ``only``, the other verbs have no arguments: enough to read a
    line that starts with that verb, and faster."""
    root = kind(prog="tap-agent", description=description, formatter_class=argparse.RawDescriptionHelpFormatter)
    verbs = root.add_subparsers(dest="verb", required=True, metavar="<verb>")
    for command in COMMANDS.values():
        if "cli" in command.entries:
            help = _escaped(command.help)
            verb = verbs.add_parser(command.name, help=help, description=help)
            if only in (None, command.name):
                _add(verb, command.entries["cli"])
    return root


def verbs(root: argparse.ArgumentParser) -> dict[str, argparse.ArgumentParser]:
    """The parser of each verb."""
    return next(action.choices for action in root._actions if isinstance(action, argparse._SubParsersAction))  # type: ignore[return-value]


def _add(verb: argparse.ArgumentParser, entry: Entry) -> None:
    if entry.agent:
        verb.add_argument(*SESSION.flags, help=_escaped(SESSION.cli_help))  # type: ignore[misc]
    if entry.device is not None:
        verb.add_argument(*entry.device.flags, help=_escaped(entry.device.help))  # type: ignore[misc]
    groups: dict[str, Any] = {}
    for param in entry.params:
        owner = verb
        if param.arg.one_of:
            owner = groups.get(param.arg.one_of) or groups.setdefault(param.arg.one_of, verb.add_mutually_exclusive_group())
        _argument(owner, param, entry)
    if entry.observes:
        for param in STEP.params:
            _argument(verb, param, STEP)


def _argument(owner: Any, param: Param, entry: Entry) -> None:
    arg = param.arg
    options: dict[str, Any] = {"help": _escaped(entry.told(arg.cli_help or arg.help)) + ("" if arg.cli_help else _limits(param))}
    parse = _parser(param)
    if parse is not None:
        options["type"] = _reading(parse)
    if param.kind == "choice" and not arg.open_choices:
        options["choices"] = param.choices
    if arg.metavar or arg.unit:
        options["metavar"] = arg.metavar or "DURATION"
    if arg.rest:
        owner.add_argument(param.name, nargs=argparse.REMAINDER, **options)
        return
    if param.positional:
        if param.many:
            options["nargs"] = "+" if param.required else "*"
        elif not param.required:
            options["nargs"] = "?"
        if param.kind == "bool":
            options["metavar"] = "{true,false}"
        owner.add_argument(param.name, default=_default(param), **options)
        return
    if param.kind == "bool" and not param.many:
        if param.optional:
            options["action"] = argparse.BooleanOptionalAction
        else:
            options["action"] = "store_false" if param.default else "store_true"
    elif param.many and param.kind in ("int", "float"):
        options["nargs"] = "+"  # one option for them all: --axes 0 9.8 0
    elif param.many or _pairs(param):
        options["action"] = "append"
    if arg.flags != ():
        owner.add_argument(*(arg.flags or (param.option,)), dest=param.name, required=param.required, default=_default(param), **options)
    for shortcut in arg.shortcuts:
        owner.add_argument(*shortcut.flags, dest=param.name, action="store_const", const=shortcut.value, default=_default(param), help=_escaped(shortcut.help))


def _pairs(param: Param) -> bool:
    """An object given as repeated NAME=TEXT."""
    return param.kind == "dict" and param.arg.load is not None


def _default(param: Param) -> Any:
    if param.many or _pairs(param):
        return list(param.default or ())
    return param.default


def _parser(param: Param) -> Callable[[str], Any] | None:
    if param.arg.parse is not None:
        return param.arg.parse
    if param.arg.load is not None or param.kind == "bool" and not param.positional:
        return None
    if param.arg.unit:
        return parse_duration
    return {"int": int, "float": float, "dict": json_object, "bool": _truth}.get(param.kind)


def _truth(text: str) -> bool:
    if text not in ("true", "false"):
        raise UsageError(f"{text!r} is not true or false")
    return text == "true"


def _reading(parse: Callable[[str], Any]) -> Callable[[str], Any]:
    if parse in (int, float):
        return parse  # argparse says itself what a number must be

    def read(text: str) -> Any:
        try:
            return parse(text)
        except (UsageError, AgentError) as error:
            raise argparse.ArgumentTypeError(str(error)) from None

    return read


def _limits(param: Param) -> str:
    """The range and the default, which an MCP client reads in the schema."""
    arg, said = param.arg, []
    show = format_duration if arg.unit else lambda number: f"{number:g}"
    if arg.ge is not None and arg.le is not None and arg.le < 2**31 - 1:
        said.append(f"{show(arg.ge)}..{show(arg.le)}")
    if param.default and not isinstance(param.default, (bool, list)) and arg.flags != ():
        said.append(f"default {show(param.default) if isinstance(param.default, (int, float)) else param.default}")
    return f" ({', '.join(said)})" if said else ""


def _escaped(text: str) -> str:
    """A sentence as argparse prints it: a line without its full stop."""
    return " ".join(text.split()).removesuffix(".").replace("%", "%%")


def _values(args: argparse.Namespace, entry: Entry) -> dict[str, Any]:
    values = {}
    for param in entry.params:
        value = getattr(args, param.name)
        if param.arg.load is not None and value is not None:
            value = param.arg.load(value)
        values[param.name] = value
    return values


def call(args: argparse.Namespace, agent: Agent | None) -> Output:
    """Runs the command that ``args`` name."""
    entry = COMMANDS[args.verb].entries["cli"]
    return entry.call(agent, getattr(args, "device", None), _values(args, entry))


def run(args: argparse.Namespace, agent: Agent) -> str:
    """The command's output as one text."""
    output = call(args, agent)
    if isinstance(output, Result):
        return output.text
    return output if isinstance(output, str) else "\n".join(output or ())


def observed(args: argparse.Namespace, agent: Agent) -> str:
    """The step, with the device events it causes when it was asked for them."""
    def step() -> str:
        with paced(fast_input(args)):
            return run(args, agent)

    return agent.observing_events(
        step, device=getattr(args, "device", None), events=getattr(args, "events", ()),
        expect=getattr(args, "expect_events", ()), timeout=getattr(args, "event_timeout", None),
    )


def fast_input(args: argparse.Namespace) -> bool:
    """Whether this is an input with the ``--fast`` of ``step_options``."""
    return COMMANDS[args.verb].entries["cli"].observes and args.fast


def reports_deaths(args: argparse.Namespace) -> bool:
    command = COMMANDS[args.verb]
    return command.reports_deaths(_values(args, command.entries["cli"]))
