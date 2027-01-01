"""The arguments several commands take, each described once."""

import json
from typing import Annotated, Any, Literal

from ..after_input import UNREPORTED
from ..core import command_timeout
from ..events import KIND_NAMES
from ..render import ALL, INTERACTIVE
from ..targets import MODES, SELECTOR_KEYS, UsageError, parse_duration
from .registry import Arg, Shortcut


def command_duration(text: str) -> float:
    """A duration that one call to the driver can take."""
    seconds = parse_duration(text)
    command_timeout(seconds)
    return seconds


def whole_seconds(text: str) -> int:
    """A duration in whole seconds (``20s``, ``1m``), for the limits the server takes in seconds."""
    seconds = parse_duration(text)
    if not float(seconds).is_integer():
        raise UsageError(f"{text!r} is not a whole number of seconds")
    return int(seconds)


def json_object(text: str) -> dict[str, Any]:
    try:
        value = json.loads(text)
    except ValueError:
        value = None
    if not isinstance(value, dict):
        raise UsageError("must be a JSON object")
    return value


def acts(settle: bool | None, does: bool = True) -> bool:
    """Whether to print what the call changed on the screen: as asked, or when it is an input."""
    return does and not UNREPORTED.get() if settle is None else settle


def budget(help: str, **more: Any) -> Arg:
    """A time limit within one call to the driver."""
    return Arg(help, unit="seconds", ge=0.001, le=120, parse=command_duration, **more)


Direction = Literal["up", "down", "left", "right"]
EventKind = Literal[KIND_NAMES]  # pyright: ignore[reportInvalidTypeForm]
MatchMode = Literal[tuple(MODES)]  # pyright: ignore[reportInvalidTypeForm]
View = Literal["default", "interactive", "all"]

SESSION = Arg("Session name; omit for the default one.", flags=("-s", "--session"),
              cli_help="Session name (default: $TAP_AGENT_SESSION, else one of this project's own)")
DEVICE = Arg("Serial; needed only when the session has several devices.", flags=("-d", "--device"))
Device = Annotated[str | None, DEVICE]

TARGET = (
    "A ref from snapshot (`@e7`) or selector terms joined by commas, all of which must match: `id=login`, "
    f"`text=Log in`, `class=Button` (keys: {SELECTOR_KEYS}). "
    'Or a JSON selector string: {"any":[{"text":"Save"},{"text":"Submit"}],"enabled":true}.'
)
TARGET_ON_CLI = "a ref (@e3), comma-joined selector terms, or a JSON selector (all/any, relations, flags, text modes)"
Target = Annotated[str, Arg(TARGET, cli_help=TARGET_ON_CLI[0].upper() + TARGET_ON_CLI[1:])]

Budget = Annotated[float | None, budget("Command budget.")]
ReadBudget = Annotated[float | None, budget("Read budget.")]
Percent = Annotated[int, Arg("Distance across the node, in percent.", ge=1, le=100)]
AsJson = Annotated[bool, Arg("Structured JSON instead of text.", flags=("--json",))]
Sensitive = Annotated[bool, Arg("A secret (password, token): the session's history never holds the text.")]
Package = Annotated[str, Arg("The app's package name.")]

SETTLE = Arg("Return what the action changed on screen, as soon as it can be read (the default for an input; false to return at once).",
             cli_help="Print what the input changed on screen, as soon as it can be read (the default for an input; --no-settle returns at once)",
             mcp_default=True, observes=True)
Settle = Annotated[bool | None, SETTLE]
"""Makes a command an input: it takes the options below too."""
Changes = Annotated[bool | None, Arg("On success, also return what changed on screen since it was last returned.",
                              cli_help="On success, also print what changed on screen since it was last printed (the default; --no-settle leaves it out)",
                                     mcp_default=True)]

FAST = Arg("Do not wait for the screen to be quiet, nor look at it afterwards: several times quicker, for a screen that is ready. "
           "An input can land on the page before when that is about to change, and misses what still slides: `wait` first.")
Fast = Annotated[bool, FAST]
FastRead = Annotated[bool, Arg("Read the screen as it is now, without waiting for it to be quiet.")]
FastWait = Annotated[bool, Arg("End at the first look that satisfies it, not once the screen stopped moving too, and do not print the screen.")]

EXPECT_DEATH = Arg("The step must make a watched app crash or stop responding (within 10 s after it); a command failing because of it is no failure.")
EVENTS = Arg("Also return device events observed during the step, of these kinds (`events:` lines after its output); not proof of causality or complete capture.",
             cli_help=f"Also print events observed during the step, of these kinds (comma list; {', '.join(KIND_NAMES)}); not proof of causality or complete capture",
             metavar="KINDS", open_choices=True)
EXPECT_EVENTS = Arg("Events that must be observed during the step's collection window: KIND or KIND:TEXT (TEXT a part of it, any case), e.g. `toast:saved`; "
                    "the step fails when one is not observed. Unrelated events may match.",
                    cli_help="Require this event to be observed (TEXT: part of it, any case), e.g. toast:saved; unrelated events may match; repeat for several",
                    flags=("--expect",), metavar="KIND[:TEXT]")
EVENT_TIMEOUT = budget("How long {expect_events} waits after the step, 10 s by default.")


def step_options(*, expect_death: Annotated[bool, EXPECT_DEATH] = False, events: Annotated[list[EventKind], EVENTS] = (),  # type: ignore[assignment]
                 expect_events: Annotated[list[str], EXPECT_EVENTS] = (), event_timeout: Annotated[float | None, EVENT_TIMEOUT] = None,
                 fast: Fast = False) -> None:  # type: ignore[assignment]
    """The options every input has, in the order both surfaces list them."""


def view(help: str, **more: Any) -> Arg:
    """How much of a screen's outline to print."""
    return Arg(help, flags=(), one_of="view", shortcuts=(
        Shortcut(("-i", "--interactive"), INTERACTIVE, "Interactive controls with descendant context and labeled groups"),
        Shortcut(("--all",), ALL, "Every node, layout containers too"),
    ), **more)
