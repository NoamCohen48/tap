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
import time
from collections.abc import Callable, Container, Sequence
from dataclasses import dataclass, field

from tap_e2e import CommandError, ErrorCode, ScreenSnapshot

from . import events as device_events
from . import render
from .after_input import BETWEEN, Between, Shown, paced
from .core import EXIT_FAILED, EXIT_NO_DAEMON, EXIT_USAGE, Agent, AgentError, AppDiedStep, NotSent, command_timeout
from .deadline import Deadline, OutOfTime
from .records import RecordStore
from .step_capture import CURRENT, Capture, may_have_run
from .targets import UsageError, parse_target

MAX_STEPS = 20
STEP_HELP = (
    "Steps in order, each one line: `tap TARGET`, `fill TARGET TEXT`, `type TEXT`, `key back|enter|home`, "
    "`scroll TARGET up|down`, `scroll-until LIST TARGET --direction down`, `submit TARGET`, `wait TARGET`, `wait TARGET --state gone`, "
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
_SENDS = INPUTS | {"scroll-until"}
VERBS = _SENDS | {"wait", "settle"}
"""What a step can be: input and the waits between; reading, files and settings stay calls of their own."""

# A lone tap that changed nothing has probably missed, and what was planned after it is off. These
# may rightly change nothing: the text is there already, the keyboard is down already.
_MAY_CHANGE_NOTHING = frozenset({"fill", "clear", "type", "keyboard", "progress", "rotate", "app"})
IN_PLACE = "in place"
"""The target is chosen already, such as the tab an app came back to: a tap may rightly change nothing."""
_TARGET_ONLY = frozenset({"tap", "clear", "submit", "wait"})
# Verbs that send one input and refuse it before sending when nothing matches: safe to try again.
_ONE_INPUT = frozenset({"tap", "fill", "clear", "submit", "action", "progress", "scroll", "swipe", "fling", "pinch"})
_WORDED = re.compile(r"(text|desc|hint)~?=")
# Settings pages such as "Default apps" belong to the same package: only the dialog has these.
PERMISSION_BUTTON = re.compile(r":id/permission_(allow|deny)")


class _LineParser(argparse.ArgumentParser):
    def error(self, message: str):  # type: ignore[override]
        raise UsageError(message)

    def print_help(self, file=None):  # stdout is the caller's: a goal's JSON, or MCP's messages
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
    written: dict[str, str] = field(default_factory=dict, compare=False)
    """What to call a target that was made longer than it was written, in what is reported."""
    notes: set[str] = field(default_factory=set, compare=False)
    """What a ``check`` found out about it: ``IN_PLACE``."""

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

    def told(self, output: str) -> str:
        for made, written in sorted(self.written.items(), key=lambda one: -len(one[0])):  # one can hold another
            output = output.replace(made, written)
        return output.strip().replace("\n", "\n   ")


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


class _Checked(Exception):
    """A step's arguments are good: the method was about to turn to the device."""


class _Check(Agent):
    """Runs an agent method as far as its own checks of its arguments, which all come before it asks
    for the client or a device."""

    @property
    def client(self):
        raise _Checked

    def _run(self, step):
        raise _Checked

    def observing_events(self, step, *, device=None, events=(), expect=(), timeout=None):
        command_timeout(timeout)
        device_events.kinds(events)
        for spec in expect:
            device_events.Expectation.parse(spec)
        return step()


def _check(args: argparse.Namespace) -> None:
    """Raises what running the step would raise about its arguments, without touching a device."""
    from .commands.build_cli import observed

    # Inside a step already, a method is not recorded as one of its own.
    token = CURRENT.set(Capture(RecordStore(""), "", 0, True, ""))
    try:
        observed(args, _Check("check"))
    except _Checked:
        pass
    except AgentError as error:
        raise UsageError(str(error)) from None
    finally:
        CURRENT.reset(token)


def parse(lines: Sequence[str]) -> list[Step]:
    """Every line checked before the first one runs: a mistake in the last must not leave the app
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
            _check(args)
        except ValueError as error:  # UsageError, or a quote that is not closed
            if "--sen" in line:  # argparse takes the option shortened too; its message can quote the text
                raise UsageError(f"step {number} (sensitive): its arguments cannot be read; quote the text: `fill id=password 'the text' --sensitive`") from None
            raise UsageError(f"step {number} ({line}): {error}") from None
        steps.append(step)
    return steps


def _code(error: BaseException | None) -> ErrorCode | str | None:
    """The driver's error code behind an agent's error."""
    while error is not None:
        if isinstance(error, CommandError):
            return error.code
        error = error.__cause__
    return None


# What a page that is still on its way answers; the driver sends nothing then.
_NOT_READY = frozenset({ErrorCode.NOT_FOUND, ErrorCode.NOT_INTERACTABLE, ErrorCode.STALE_BEFORE_INPUT})


def _not_sent(error: BaseException | None) -> NotSent | None:
    """The reason in an agent's error why the input was not sent, when that is what it says."""
    while error is not None and not isinstance(error, NotSent):
        error = error.__cause__
    return error


def _run_step(agent: Agent, step: Step, *, waits: bool, then: Callable[[], None] | None = None, fast: bool = False, last: bool = True) -> str:
    """``waits``: give a target that is not there yet some time to come up, and with ``fast``, which did
    not look at the screen since the step before, one that is there but not ready. Only inputs are sent
    ``fast``: a wait is what lets a page come to rest, and a fast tap on one that slides misses. ``then`` runs after the
    step and before it is asked whether an app died: a crash takes a moment to be logged, and that
    moment is best spent on something useful."""
    from .commands.build_cli import observed

    def once() -> str:
        def act() -> str:
            with paced(fast and step.args.verb in _SENDS, reported=last):
                said = observed(step.args, agent)
            if then is not None:
                then()
            return said

        return agent.reporting_deaths(act, expect=getattr(step.args, "expect_death", False), fast=fast and not last)

    target = getattr(step.args, "target", None)
    waits = waits and target is not None and step.args.verb in INPUTS
    if waits and step.args.verb not in _ONE_INPUT:
        agent.wait(target, step.args.device, timeout=FIND_TIMEOUT)
        waits = False
    try:
        return once()
    except AgentError as error:
        code = _code(error)
        if not waits or isinstance(error, AppDiedStep) or code not in (_NOT_READY if fast else {ErrorCode.NOT_FOUND}):
            raise
        try:
            agent.wait(target, step.args.device, "reachable" if code is ErrorCode.NOT_INTERACTABLE else "visible", FIND_TIMEOUT)
        except AgentError:
            raise error from None
        return once()


def _asks(following: Step, screen: ScreenSnapshot | None) -> str | None:
    """A permission dialog that came up in the middle, unless the next step is for one."""
    if screen is None or following.args.verb == "permission" or following.refs:
        return None
    return "a permission dialog is showing" if any(PERMISSION_BUTTON.search(node.resource_name or "") for node in screen.nodes) else None


def _idle(step: Step, shown: Shown | None) -> bool:
    """An input that should have changed the screen and did not."""
    return (shown is not None and shown.effect == "none" and step.args.verb in INPUTS - _MAY_CHANGE_NOTHING
            and IN_PLACE not in step.notes)


def _judge(
    check: Callable[[int, Step, ScreenSnapshot], str | ScreenSnapshot | None], index: int, step: Step, screen: ScreenSnapshot,
) -> ScreenSnapshot | AgentError | str:
    """The screen the step may run on, why it may not, or why that could not be read."""
    try:
        return check(index, step, screen) or screen
    except AgentError as error:
        return error


def _moved(step: Step, places: dict[str, tuple], screen: ScreenSnapshot) -> str | None:
    """A ref found by its place in the screen, when that place now holds something else."""
    now = render.positional(screen)
    known = {node.ref for node in screen.nodes}
    for ref in step.refs:
        if ref not in known or (ref in places and now.get(ref) != places[ref]):
            return f"@{ref} is not what it was when these steps were written"
    return None


@dataclass(frozen=True)
class Ran:
    """A step that ran: what a later replay needs of it (``flows``)."""

    step: Step
    before: ScreenSnapshot | None
    """The screen it was run on, when that was read."""
    idle: bool = False
    """The screen showed no effect of it. It may have had one all the same, such as music that plays."""


@dataclass
class Report:
    steps: str = ""
    """One line per step that ran, and why it stopped with what did not run."""
    ending: str = ""
    """The screen it ended on, or why that is not known."""
    started: int = 0
    ran: int = 0
    """How many steps ran through: the one that failed was started, and its input may have been sent."""
    passed: list[Ran] = field(default_factory=list)
    """Those ``ran`` steps."""
    failure: AgentError | None = None
    """Why it stopped before the end; None when every step ran."""
    screen: ScreenSnapshot | None = None
    """The screen it ended on; None when that could not be read."""

    @property
    def text(self) -> str:
        return f"{self.steps}\n{self.ending}" if self.ending else self.steps

    def result(self, text: str | None = None) -> str:
        """``text`` (default: the report's own), raised as an error when not every step ran."""
        text = self.text if text is None else text
        if self.failure is None:
            return text
        if isinstance(self.failure, AppDiedStep):
            raise AppDiedStep(text) from self.failure
        raise AgentError(text, EXIT_NO_DAEMON if self.failure.exit_code == EXIT_NO_DAEMON else EXIT_FAILED) from self.failure


def execute(
    agent: Agent, steps: Sequence[Step], device: str | None = None, *, screen: ScreenSnapshot | None = None,
    check: Callable[[int, Step, ScreenSnapshot], str | ScreenSnapshot | None] | None = None, expected: Container[int] = (),
    deadline: Deadline | None = None, past_idle: bool = False,
    differs: Callable[[Step, ScreenSnapshot, ScreenSnapshot], str | None] | None = None, fast: bool = False,
) -> Report:
    """Runs ``steps`` in order and says how far it came; ``run`` is the same for a caller that wants
    an error for a stop. ``screen`` is the device's current one when the caller has just read it.
    ``check(index, step, screen)`` may name a reason not to run a step on the screen it would run on,
    and may change what the step is sent with. It does the waiting for a target too: an input is never
    sent, nor tried again, on a screen it has not seen. When it read a newer screen it returns that.
    ``expected`` are the steps whose check knows the screen they need: the step before one of them
    does not wait for its own result to hold still. At the ``deadline`` no further step starts, and a
    step's own ``--timeout`` is cut to the time left. ``past_idle`` goes on after an input that changed
    nothing: for a ``check`` that compares the whole next screen, when the step may have shown nothing
    then too. ``differs(step, now, checked)`` compares the last look before an input with the screen the
    check let the step run on, and may name a reason to check it again instead of sending it. ``fast`` sends every input without
    waiting for the screen to be quiet, and looks at the screen only after the last one."""
    for step in steps:
        step.args.device = device
    steps = list(steps)
    if screen is None and (check is not None or steps[0].unquoted or any(step.refs for step in steps[1:])):
        screen = agent._screen_now(device)
    places = render.positional(screen) if screen is not None else {}
    ahead: ScreenSnapshot | AgentError | str | None = None
    result = Report()
    lines: list[str] = []
    stopped = ""
    unsent = False
    done = 0
    shown: Shown | None = None
    for index, step in enumerate(steps):
        if deadline is not None and not deadline.left:
            result.failure, stopped, unsent = OutOfTime(), "the time is over", True
            break
        if screen is None and (check is not None or step.unquoted or (index and step.refs)):
            try:
                screen = agent._screen_now(device)
            except AgentError as error:  # said like any other stop, so that what ran is not lost
                result.failure, stopped, unsent = error, f"the screen could not be read ({error})", True
                break
        if step.unquoted:
            step = steps[index] = _fitted(step, screen)
            step.args.device = device
        if index and step.refs and screen is not None:
            stopped = _moved(step, places, screen) or ""
        judged, ahead = ahead, None
        if not stopped and judged is None and check is not None and screen is not None:
            judged = _judge(check, index, step, screen)
        if isinstance(judged, AgentError):
            result.failure, stopped, unsent = judged, f"the screen could not be read ({judged})", True
            break
        if isinstance(judged, str):
            stopped = judged
        if stopped:
            result.failure, unsent = AgentError(stopped), True
            break
        between = Between()
        if deadline is not None and getattr(step.args, "timeout", None) is not None:
            step.args.timeout = min(step.args.timeout, max(0.1, deadline.left))

        def look_ahead() -> None:
            nonlocal ahead
            following, shown = steps[index + 1], between.shown
            if check is not None and shown is not None and not (
                following.unquoted or following.refs or _idle(step, shown) or _asks(following, shown.snapshot)
            ):
                ahead = _judge(check, index + 1, following, shown.snapshot)

        def send(screen: ScreenSnapshot | None) -> str:
            """The step. When the screen changed between the check and the input, nothing was sent,
            and the step is checked again: a page may still have been on its way."""
            nonlocal between
            until = time.monotonic() + (FIND_TIMEOUT if deadline is None else min(FIND_TIMEOUT, deadline.left))
            while True:
                again = None if differs is None or screen is None else functools.partial(differs, step, checked=screen)
                between = Between(screen, again, index + 1 in expected, shown)
                token = BETWEEN.set(between)
                try:
                    return _run_step(agent, step, waits=index > 0 and check is None, then=look_ahead if between.expected else None,
                                     fast=fast, last=index + 1 == len(steps))
                except AgentError as error:
                    if check is None or isinstance(error, AppDiedStep) or _not_sent(error) is None or time.monotonic() >= until:
                        raise
                finally:
                    BETWEEN.reset(token)
                try:
                    found = _judge(check, index, step, agent._screen_now(device))
                except AgentError as error:
                    found = error
                if isinstance(found, AgentError):
                    raise NotSent(f"the screen could not be read ({found})", found.exit_code) from found
                if isinstance(found, str):
                    raise NotSent(found)
                screen = found

        before, screen, done = screen, None, index + 1
        try:
            output = send(judged if isinstance(judged, ScreenSnapshot) else None)
        except AgentError as error:
            result.failure = error
            reason = None if isinstance(error, AppDiedStep) else _not_sent(error)
            if reason is not None:
                stopped, unsent, done = str(reason), True, index
                break
            lines.append(f"{done}. ! {step.said}\n   " + step.told(str(error)))
            if isinstance(error, AppDiedStep):
                stopped = "a watched app died"
            elif may_have_run(error):
                stopped = f"step {done} may or may not have reached the device. Look at the screen; do not repeat it"
            else:
                stopped = "it failed"
            break
        shown = between.shown
        screen = shown.snapshot if shown is not None else None
        lines.append(f"{done}. " + step.told(output))
        result.ran = done
        idle = _idle(step, shown)
        result.passed.append(Ran(step, between.judged or before, idle))
        if done < len(steps):
            stopped = "it changed nothing on the screen" if idle and not past_idle else _asks(steps[done], screen) or ""
            if stopped:
                result.failure = AgentError(stopped)
                break
    if result.failure is not None:
        left = [f"{number}. {step.said}" for number, step in enumerate(steps[done:], done + 1)]
        place = f"stopped before step {done + 1}, which was not sent" if unsent else "stopped"
        lines.append(f"{place}: {stopped}" + ("; not run:\n   " + "\n   ".join(left) if left else ""))
    if result.failure is None or result.failure.exit_code != EXIT_NO_DAEMON:
        try:
            if screen is None or not screen.snapshot_id:  # a peek has no refs
                screen = agent._screen_now(device)
            result.ending = "\n" + agent._screen_text(device, screen)
            result.screen = screen
        except AgentError as error:
            result.ending = f"! the screen could not be read ({error}); use snapshot, do not repeat the steps"
    result.steps, result.started = "\n".join(lines), done
    return result


def run(agent: Agent, lines: Sequence[str], device: str | None = None, *, fast: bool = False) -> str:
    """Runs ``lines`` in order and returns one line per step, then the screen they led to. Stops at
    the first step that fails, finds a watched app dead, changes nothing, or meets something it was
    not written for, and raises with the same report: which steps ran, why it stopped, the screen."""
    try:
        steps = parse(lines)
    except UsageError as error:
        raise AgentError(str(error), EXIT_USAGE) from error
    return execute(agent, steps, device, fast=fast).result()
