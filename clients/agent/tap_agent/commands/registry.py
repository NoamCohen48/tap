"""One definition per command: the ``tap-agent`` verb and the MCP tool are both built from it.

A command is a typed function::

    @command("fill", help="Replace a field's text (no key events)")
    def fill(agent: Agent, device: Device, target: Target, text: Annotated[str, Arg("The new text.")], *,
             timeout: Budget = None, settle: Settle = None):
        '''Replace a field's text (accessibility set-text; no key events).'''
        return agent.fill(target, text, device, timeout=timeout, settle=acts(settle))

``build_cli`` and ``build_mcp`` read its signature, so an argument is added in one place:

- ``agent`` is the session's :class:`~tap_agent.core.Agent`, and ``device`` the serial. A function
  without them is a command that needs none.
- An argument before the ``*`` is a positional of the CLI, one after it an option. Its type decides
  how the CLI parses it and what the MCP schema says; ``Arg`` has the text and what a type cannot say.
- ``settle: Settle`` makes it an input: both surfaces then also take the event options and
  ``expect_death``.
- The docstring is the MCP tool's description, ``help`` the one line of ``tap-agent --help``.

The types are read as the objects they are, so a command module has no ``from __future__ import
annotations``.

What the two surfaces must do differently (streams, stdin, base64) is a second function with
``@fill.cli`` or ``@fill.mcp`` next to the first.
"""

import inspect
import types
from collections.abc import Callable, Mapping, Sequence
from dataclasses import dataclass
from functools import cached_property
from typing import Annotated, Any, Literal, Union, get_args, get_origin

from ..targets import UsageError

Surface = Literal["cli", "mcp"]
SECONDS = {"seconds": 1, "minutes": 60}


class Misuse(UsageError):
    """Arguments that do not go together. The message names them as ``Arg.help`` does: ``{other}``."""


@dataclass(frozen=True)
class Shortcut:
    """CLI flags that stand for one value of an argument: ``--gone`` for ``--state gone``."""

    flags: tuple[str, ...]
    value: str
    help: str


@dataclass(frozen=True)
class Arg:
    """What an argument's name, type and default do not say."""

    help: str = ""
    """One text for both surfaces, a sentence. ``{other}`` is another argument as the reader writes it
    (``--other`` or ``other``). The CLI adds the range and the default, which the MCP schema has."""
    cli_help: str = ""
    """The CLI's own text, only where the arguments differ."""
    flags: tuple[str, ...] | None = None
    """The CLI option instead of ``--name``; ``()`` for shortcuts only."""
    metavar: str | None = None
    mcp_name: str | None = None
    only: Surface | None = None
    unit: Literal["seconds", "minutes"] | None = None
    """A duration in seconds: the CLI takes ``500ms`` or ``2m``, MCP a number called ``name_seconds``
    (or ``name_minutes``)."""
    parse: Callable[[str], Any] | None = None
    """Reads the CLI's text as the command line is read, so it must not touch anything."""
    load: Callable[[Any], Any] | None = None
    """Makes the value of what the CLI was given as the command runs: opens a file, or joins the
    repeated ``NAME=TEXT`` of an object."""
    parse_mcp: Callable[[str], Any] | None = None
    """Reads MCP's text, for a value that JSON cannot hold."""
    ge: float | None = None
    le: float | None = None
    gt: float | None = None
    min_length: int | None = None
    max_length: int | None = None
    one_of: str | None = None
    """Options with the same name here exclude each other on the command line."""
    shortcuts: tuple[Shortcut, ...] = ()
    open_choices: bool = False
    """The CLI takes any text, such as a comma list of the choices."""
    mcp_choices: tuple[str, ...] | None = None
    """The choices MCP offers, when another tool has the rest."""
    blank: bool = False
    """An empty text is a value, not a left-out argument."""
    narrows: bool = False
    """Leaving it out does more, as with a filter of what is deleted. MCP refuses ``null`` and an empty text, which
    elsewhere mean "left out": a caller whose value is missing would do the most without meaning it."""
    mcp_default: Any = None
    """What the MCP schema shows as the default of an argument whose ``None`` means "as usual"."""
    rest: bool = False
    """The CLI takes every word from here on, options too."""
    observes: bool = False
    """The settle option of an input; see ``Settle`` in ``common``."""


@dataclass(frozen=True)
class Param:
    """One argument of a command, read from the function's signature."""

    name: str
    type: Any
    """Of the argument, or of one entry of a list; without ``None``."""
    kind: str
    """bool, int, float, str, bytes, dict, choice, or int|str."""
    arg: Arg
    many: bool
    optional: bool
    required: bool
    default: Any
    positional: bool
    choices: tuple[str, ...] = ()

    @classmethod
    def of(cls, given: inspect.Parameter) -> "Param":
        annotation, arg = given.annotation, Arg()
        if get_origin(annotation) is Annotated:
            annotation, *extra = get_args(annotation)
            arg = next((one for one in reversed(extra) if isinstance(one, Arg)), arg)
        annotation, optional = _without_none(annotation)
        many = get_origin(annotation) is list
        if many:
            (annotation,) = get_args(annotation)
        choices = get_args(annotation) if get_origin(annotation) is Literal else ()
        required = given.default is inspect.Parameter.empty and not optional
        default = None if given.default is inspect.Parameter.empty else given.default
        return cls(given.name, annotation, "choice" if choices else _kind(annotation), arg, many, optional, required, default,
                   given.kind is not inspect.Parameter.KEYWORD_ONLY, choices)

    @property
    def mcp_name(self) -> str:
        if self.arg.mcp_name:
            return self.arg.mcp_name
        return f"{self.name}_{self.arg.unit}" if self.arg.unit else self.name

    @property
    def option(self) -> str:
        """The argument as somebody on the command line writes it."""
        if self.positional:
            return self.arg.metavar or self.name.upper()
        if self.arg.flags is None:
            return ("--no-" if self.default is True else "--") + self.name.replace("_", "-")
        return self.arg.flags[-1] if self.arg.flags else self.arg.shortcuts[-1].flags[-1]


def _without_none(annotation: Any) -> tuple[Any, bool]:
    if get_origin(annotation) not in (Union, types.UnionType):
        return annotation, False
    members = [one for one in get_args(annotation) if one is not types.NoneType]
    rest = members[0]
    for one in members[1:]:
        rest = rest | one
    return rest, len(members) < len(get_args(annotation))


def _kind(annotation: Any) -> str:
    if annotation == int | str:
        return "int|str"
    kind = (get_origin(annotation) or annotation).__name__
    if kind not in ("bool", "int", "float", "str", "bytes", "dict"):
        raise TypeError(f"a command cannot take {annotation}")
    return kind


@dataclass(frozen=True)
class Entry:
    """What one surface calls, and with what. The signature is read when it is first needed: a CLI
    call needs one of a hundred."""

    surface: Surface
    function: Callable[..., Any]

    @cached_property
    def _given(self) -> Mapping[str, inspect.Parameter]:
        return inspect.signature(self.function).parameters

    @property
    def agent(self) -> bool:
        return "agent" in self._given

    @cached_property
    def device(self) -> Arg | None:
        return Param.of(self._given["device"]).arg if "device" in self._given else None

    @cached_property
    def params(self) -> tuple[Param, ...]:
        """Without ``agent``, ``device`` and what only the other surface has."""
        params = [Param.of(given) for name, given in self._given.items() if name not in ("agent", "device")]
        return tuple(param for param in params if param.arg.only in (None, self.surface))

    @property
    def observes(self) -> bool:
        return any(param.arg.observes for param in self.params)

    def told(self, text: str) -> str:
        """``text`` with the arguments it names written as on this surface."""
        for param in self.params:
            text = text.replace("{%s}" % param.name, param.option if self.surface == "cli" else param.mcp_name)
        return text

    def call(self, agent: Any, device: str | None, values: Mapping[str, Any]) -> Any:
        """Runs the command. ``values`` are the arguments by their names in the function."""
        shared = {"agent": agent} if self.agent else {}
        if self.device is not None:
            shared["device"] = device
        try:
            return self.function(**shared, **values)
        except Misuse as error:
            raise UsageError(self.told(str(error))) from None


@dataclass(frozen=True)
class Effect:
    """What a call may change, for an MCP client that asks its user first."""

    read_only: bool = False
    destructive: bool | None = None
    idempotent: bool | None = None


READS = Effect(read_only=True)
"""Changes nothing, so as an MCP tool it only names new app deaths and leaves them unread
(``Agent.noting_deaths``) for the next step to report."""
WRITES_FILES = Effect(destructive=False, idempotent=False)
"""Changes nothing on the device but writes a new local file (never replacing one), so it is not
read-only for a client that asks before writes."""
REPLACES_FILE = Effect(destructive=True, idempotent=True)
"""Writes a local file, replacing one already at the path the caller named."""
NOT_TWICE = Effect(idempotent=False)
DESTROYS = Effect(destructive=True, idempotent=False)


@dataclass
class Command:
    name: str
    about: str
    """The MCP tool's description."""
    help: str
    """The CLI's one line."""
    entries: dict[Surface, Entry]
    effect: Effect | None = None
    deaths: bool | Callable[[Mapping[str, Any]], bool] = True
    session: bool = True
    tool: str = ""
    under: str | None = None
    """The verb that has this tool's work on the command line (``devices unquarantine``)."""
    opt_in: bool = False
    """An MCP tool only with ``tap-agent mcp --allow-run``."""
    picture: bool = False
    """The MCP tool returns an image, so it only names a new app death: an error would lose the image."""
    everyday: bool = False
    """An MCP client is told of it at the start; the others it finds with ``more_tools``. For what most tasks
    need: each one costs every task its description."""

    def cli(self, function: Callable[..., Any]) -> "Command":
        """What the CLI calls instead of the command's function."""
        self.entries["cli"] = Entry("cli", function)
        return self

    def mcp(self, function: Callable[..., Any]) -> "Command":
        """What the MCP tool calls instead of the command's function."""
        self.entries["mcp"] = Entry("mcp", function)
        return self

    def reports_deaths(self, values: Mapping[str, Any]) -> bool:
        """Whether the app deaths not reported yet follow this call's output."""
        return self.deaths(values) if callable(self.deaths) else self.deaths


COMMANDS: dict[str, Command] = {}
"""Every command by its CLI name, in the order of ``tap-agent --help``."""


def command(
    name: str, *, help: str | None = None, about: str | None = None, only: Surface | None = None, tool: str | None = None,
    under: str | None = None, effect: Effect | None = None, deaths: bool | Callable[[Mapping[str, Any]], bool] = True,
    session: bool = True, opt_in: bool = False, picture: bool = False, everyday: bool = False,
) -> Callable[[Callable[..., Any]], Command]:
    """Declares a command. ``only``: it has one surface; so has one ``under`` a verb that covers it on
    the command line. ``help`` and ``about`` replace what the docstring says. ``deaths``: it reports
    app deaths after its output; not for one that needs no session, ends it, or reports them itself.
    ``session=False``: it asks the server, so the MCP tool takes no session. ``everyday``: see ``Command``."""

    def register(function: Callable[..., Any]) -> Command:
        described = about or inspect.cleandoc(function.__doc__ or "")
        surfaces: Sequence[Surface] = ("mcp",) if under else (only,) if only else ("cli", "mcp")
        made = Command(
            name, described, help or " ".join(described.split()), {surface: Entry(surface, function) for surface in surfaces},
            effect, deaths, session, tool or name.replace("-", "_"), under, opt_in, picture, everyday,
        )
        if name in COMMANDS:
            raise ValueError(f"two commands are called {name}")
        COMMANDS[name] = made
        return made

    return register


@dataclass(frozen=True)
class Image:
    data: bytes
    media_type: str


@dataclass(frozen=True)
class Result:
    """What a command returns when text alone does not say it all."""

    parts: tuple[str | Image, ...] = ()
    """In the order an MCP client gets them; the CLI prints the texts."""
    data: dict[str, Any] | None = None
    """MCP's structured content."""
    exit_code: int = 0
    note: str = ""
    """The CLI prints it to stderr."""

    @property
    def text(self) -> str:
        return "\n".join(part for part in self.parts if isinstance(part, str))
