"""Several steps in one call (``tap-agent do``, MCP ``do``), stopping at the first surprise.

Each step is an ordinary ``tap-agent`` command line, run and recorded as if it had been called on
its own. What a caller saves is the round trip between steps, so the guard is what matters: the
later steps were written before their screens were seen, and must not run on a screen that is not
the one they were written for."""

from __future__ import annotations

import argparse
import functools
import re
import shlex
from collections.abc import Sequence
from dataclasses import dataclass, field

from tap_e2e import CommandError, ErrorCode, ScreenSnapshot

from . import render
from .after_input import SHOWN, Shown
from .core import EXIT_FAILED, EXIT_NO_DAEMON, EXIT_USAGE, Agent, AgentError, AppDiedStep
from .targets import UsageError, parse_target

MAX_STEPS = 20
STEP_HELP = (
    "Steps in order, each one line: `tap TARGET`, `fill TARGET TEXT`, `type TEXT`, `key back|enter|home`, "
    "`scroll TARGET up|down`, `scroll-until LIST TARGET`, `submit TARGET`, `wait TARGET`, `wait TARGET --state gone`, "
    "`app cold-launch PACKAGE`, `permission allow`, also swipe, fling, drag, clear, panel, keyboard hide. "
    'Quote what has spaces: `tap "text=Network & internet"`, `fill id=name "Ada Lovelace"`.'
)
"""The line syntax, for a model that is given a tool that takes them."""
FIND_TIMEOUT = 3.0
"""How long a later step's target may take to come up after the step before it."""

INPUTS = frozenset({
    "tap", "fill", "clear", "type", "submit", "action", "progress", "scroll", "swipe", "fling", "pinch", "drag",
    "key", "panel", "keyboard", "permission", "rotate", "app",
})
VERBS = INPUTS | {"wait", "settle", "scroll-until"}
"""What a step can be: input and the waits between; reading, files and settings stay calls of their own."""

# A lone tap that changed nothing has probably missed, and what was planned after it is off. These
# may rightly change nothing: the text is there already, the keyboard is down already.
_MAY_CHANGE_NOTHING = frozenset({"fill", "clear", "type", "keyboard", "progress", "rotate", "app"})
_TARGET_ONLY = frozenset({"tap", "clear", "submit", "wait"})
# Verbs that send one input and refuse it before sending when nothing matches: safe to try again.
_ONE_INPUT = frozenset({"tap", "fill", "clear", "submit", "action", "progress", "scroll", "swipe", "fling", "pinch"})
_WORDED = re.compile(r"(text|desc|hint)~?=")
# Settings pages such as "Default apps" belong to the same package: only the dialog has these.
_PERMISSION_BUTTON = re.compile(r":id/permission_(allow|deny)")


class _LineParser(argparse.ArgumentParser):
    def error(self, message: str):  # type: ignore[override]
        raise UsageError(message)

    def exit(self, status: int = 0, message: str | None = None):  # type: ignore[override]
        raise UsageError("--help is not a step")


@functools.cache
def _parser() -> argparse.ArgumentParser:
    from .cli import parser

    return parser(_LineParser)


@dataclass(frozen=True)
class Step:
    line: str
    args: argparse.Namespace
    unquoted: tuple[str, ...] = ()
    """The words of a ``fill`` whose target and text nobody told apart; see ``_fitted``."""

    @property
    def refs(self) -> list[str]:
        """The snapshot refs it names (``tap @e3``, ``drag @e3 @e9``)."""
        found = []
        for name in ("target", "destination"):
            value = getattr(self.args, name, None)
            if isinstance(value, str):
                ref = parse_target(value).ref
                if ref:
                    found.append(ref)
        return found

    @property
    def said(self) -> str:
        """The line, without a text marked secret."""
        return f"{self.args.verb} … (sensitive)" if getattr(self.args, "sensitive", False) else self.line


def _joined(words: list[str]) -> list[str]:
    """Spaces nobody quoted, as they are meant: ``tap text=Dark theme``, ``fill hint=First name Ada``
    ``type Dark theme`` and ``fill @e3 Ada Lovelace``. A wrong guess names a target that is not
    there, so nothing is sent."""
    verb, given, options = _split(words)
    if verb in _TARGET_ONLY and len(given) > 1 and "=" in given[0]:
        given = [" ".join(given)]
    elif verb == "type" and len(given) > 1 and "=" not in given[0] and not given[0].startswith("@"):
        given = [" ".join(given)]
    elif verb == "fill" and len(given) > 2:
        spaced = "=" in given[0] and not given[0].startswith("id=")
        given = [" ".join(given[:-1]), given[-1]] if spaced else [given[0], " ".join(given[1:])]
    return [verb, *given, *options]


def _split(words: list[str]) -> tuple[str, list[str], list[str]]:
    end = next((i for i, word in enumerate(words) if word.startswith("--")), len(words))
    return words[0], words[1:end], words[end:]


def _fitted(step: Step, screen: ScreenSnapshot | None) -> Step:
    """``fill hint=Phone 555 0100`` names a field "Phone" or a field "Phone 555": the longest name
    that ``screen`` has says which."""
    if screen is None:
        return step
    for cut in range(len(step.unquoted) - 1, 0, -1):
        target, text = " ".join(step.unquoted[:cut]), " ".join(step.unquoted[cut:])
        key, _, name = target.partition("=")
        for node in screen.nodes:
            says = {"text": node.text, "desc": node.content_description, "hint": node.hint}.get(key.rstrip("~"))
            if says is not None and (name in says if key.endswith("~") else name == says):
                words = ["fill", target, text, *_split(shlex.split(step.line))[2]]
                return Step(shlex.join(words), _parser().parse_args(words))
    return step


def parse(lines: Sequence[str]) -> list[Step]:
    """Every line checked before the first one runs: a typo in the last must not leave the app
    halfway through."""
    if not lines:
        raise UsageError("no steps; give each as one argument: do 'tap text=Apps' 'wait text=Default'")
    if len(lines) > MAX_STEPS:
        raise UsageError(f"at most {MAX_STEPS} steps in one call")
    steps = []
    for number, line in enumerate(lines, 1):
        try:
            words = shlex.split(line)
            if words[:1] == ["tap-agent"]:
                words = words[1:]
            if not words or words[0] not in VERBS:
                raise UsageError(f"a step starts with one of {', '.join(sorted(VERBS))}")
            args = _parser().parse_args(_joined(words))
            if args.session is not None or args.device is not None:
                raise UsageError("--session and --device go with `do` itself, not with a step")
            verb, given, _ = _split(words)
            unquoted = verb == "fill" and len(given) > 2 and _WORDED.match(given[0]) is not None
            step = Step(line, args, tuple(given) if unquoted else ())
            step.refs  # noqa: B018 - a target that cannot be read fails here
        except ValueError as error:  # UsageError, or a quote that is not closed
            shown = "sensitive" if "--sensitive" in line else line
            raise UsageError(f"step {number} ({shown}): {error}") from None
        steps.append(step)
    return steps


def _not_found(error: BaseException | None) -> bool:
    while error is not None:
        if isinstance(error, CommandError):
            return error.code is ErrorCode.NOT_FOUND
        error = error.__cause__
    return False


def _run_step(agent: Agent, step: Step, *, first: bool) -> str:
    from .cli import _observed

    def once() -> str:
        return agent.reporting_deaths(lambda: _observed(step.args, agent), expect=getattr(step.args, "expect_death", False))

    target = getattr(step.args, "target", None)
    waits = not first and target is not None and step.args.verb in INPUTS
    if waits and step.args.verb not in _ONE_INPUT:
        agent.wait(target, step.args.device, timeout=FIND_TIMEOUT)
        waits = False
    try:
        return once()
    except AgentError as error:
        if not waits or isinstance(error, AppDiedStep) or not _not_found(error):
            raise
        try:
            agent.wait(target, step.args.device, timeout=FIND_TIMEOUT)
        except AgentError:
            raise error from None
        return once()


def _asks(following: Step, screen: ScreenSnapshot | None) -> str | None:
    """A permission dialog that came up in the middle, unless the next step is for one."""
    if screen is None or following.args.verb == "permission" or following.refs:
        return None
    return "a permission dialog is showing" if any(_PERMISSION_BUTTON.search(node.resource_name or "") for node in screen.nodes) else None


def _moved(step: Step, places: dict[str, tuple], screen: ScreenSnapshot) -> str | None:
    """A ref found by its place in the screen, when that place now holds something else."""
    now = render.positional(screen)
    known = {node.ref for node in screen.nodes}
    for ref in step.refs:
        if ref not in known or (ref in places and now.get(ref) != places[ref]):
            return f"@{ref} is not what it was when these steps were written"
    return None


@dataclass
class Report:
    text: str = ""
    failure: AgentError | None = None
    """Why it stopped before the end; None when every step ran."""
    screen: ScreenSnapshot | None = None
    """The screen it ended on; None when that could not be read."""


def execute(
    agent: Agent, steps: Sequence[Step], device: str | None = None, *, screen: ScreenSnapshot | None = None,
) -> Report:
    """Runs ``steps`` in order and says how far it came; ``run`` is the same for a caller that wants
    an error for a stop. ``screen`` is the device's current one when the caller has just read it."""
    for step in steps:
        step.args.device = device
    steps = list(steps)
    if screen is None and (steps[0].unquoted or any(step.refs for step in steps[1:])):
        screen = agent._screen_now(device)
    places = render.positional(screen) if screen is not None else {}
    result = Report()
    lines: list[str] = []
    stopped = ""
    done = 0
    for index, step in enumerate(steps):
        if screen is None and (step.unquoted or (index and step.refs)):
            screen = agent._screen_now(device)
        if step.unquoted:
            step = steps[index] = _fitted(step, screen)
            step.args.device = device
        if index and step.refs and screen is not None:
            stopped = _moved(step, places, screen) or ""
        if stopped:
            result.failure = AgentError(stopped)
            break
        seen: list[Shown] = []
        token = SHOWN.set(seen)
        screen, done = None, index + 1
        try:
            output = _run_step(agent, step, first=index == 0)
        except AgentError as error:
            result.failure = error
            lines.append(f"{done}. ! {step.said}\n   " + str(error).strip().replace("\n", "\n   "))
            stopped = "a watched app died" if isinstance(error, AppDiedStep) else "it failed"
            break
        finally:
            SHOWN.reset(token)
        shown = seen[-1] if seen else None
        screen = shown.snapshot if shown is not None else None
        lines.append(f"{done}. " + output.strip().replace("\n", "\n   "))
        idle = shown is not None and shown.effect == "none" and step.args.verb in INPUTS - _MAY_CHANGE_NOTHING
        if done < len(steps):
            stopped = "it changed nothing on the screen" if idle else _asks(steps[done], screen) or ""
            if stopped:
                result.failure = AgentError(stopped)
                break
    if result.failure is not None:
        left = [f"{number}. {step.said}" for number, step in enumerate(steps[done:], done + 1)]
        lines.append(f"stopped: {stopped}" + ("; not run:\n   " + "\n   ".join(left) if left else ""))
    if result.failure is None or result.failure.exit_code != EXIT_NO_DAEMON:
        try:
            screen = screen or agent._screen_now(device)
            lines.append("\n" + agent._screen_text(device, screen))
            result.screen = screen
        except AgentError as error:
            lines.append(f"! the screen could not be read ({error}); use snapshot, do not repeat the steps")
    result.text = "\n".join(lines)
    return result


def run(agent: Agent, lines: Sequence[str], device: str | None = None) -> str:
    """Runs ``lines`` in order and returns one line per step, then the screen they led to. Stops at
    the first step that fails, finds a watched app dead, changes nothing, or meets something it was
    not written for, and raises with the same report: which steps ran, why it stopped, the screen."""
    try:
        steps = parse(lines)
    except UsageError as error:
        raise AgentError(str(error), EXIT_USAGE) from error
    report = execute(agent, steps, device)
    if report.failure is None:
        return report.text
    if isinstance(report.failure, AppDiedStep):
        raise AppDiedStep(report.text) from report.failure
    raise AgentError(report.text, EXIT_NO_DAEMON if report.failure.exit_code == EXIT_NO_DAEMON else EXIT_FAILED) from report.failure
