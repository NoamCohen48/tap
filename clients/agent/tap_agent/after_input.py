"""What an input did to the screen: watched from before it until the result can be read.

Waiting for a screen to go quiet costs about a second on every action, and a screen with a clock
or a video never does. This looks at the screen instead (reads that do not wait for UiAutomator's
idle state, and that leave the refs and the diff baseline alone) and stops as soon as the controls
differ from before the input and have held still. It is evidence for an agent, never the action's
outcome: ``settle`` and ``wait`` are the waits for a stated condition."""

from __future__ import annotations

import contextlib
import time
from collections.abc import Callable, Iterator
from contextvars import ContextVar
from dataclasses import dataclass, field

from tap_e2e import NodeFlag, ScreenNode, ScreenSnapshot, WindowKind
from tap_e2e.device import _fast_device_commands

POLL = 0.06
"""Between two looks; a look itself takes about 50 ms."""
CONTROLS_STILL = 0.15
"""Changed controls count once they have not moved for this long: a transition has ended."""
TEXT_STILL = 0.25
SPINNER_STILL = 0.6
"""The same with a progress bar that was not there before. It may be a page still loading or a
meter that belongs to it (storage used); the hierarchy does not say which, so ``Effect.spinner``
does the telling and the watch does not wait for it to go."""
TEXT_ONLY = 0.8
"""How long the controls may take to follow when only text changed. Such text does not end the watch
sooner: a clock ticks whether or not a page opens."""
UNCHANGED = 2.5
"""How long an input may take to show anything before the screen counts as unchanged. An app that
saves a setting before it moves the switch was seen to take up to 1.9 s, and who is told too soon
that nothing happened taps again and undoes it."""
CHANGING = 1.6
LOADING = 3.0
"""A page with no controls yet is worth waiting for."""

_BARS = (WindowKind.STATUS_BAR, WindowKind.NAVIGATION_BAR)
_STATE = frozenset({NodeFlag.ENABLED, NodeFlag.CHECKED, NodeFlag.SELECTED})


@dataclass(frozen=True)
class Look:
    """One look at the screen, reduced to what decides whether an input has shown its effect."""

    controls: tuple
    text: tuple
    """What can be read besides the controls, the focus, and whether a keyboard is up."""
    spinners: int = 0
    still: bool = field(default=False, compare=False)
    """Two looks in a row found the controls in the same places."""
    moving: bool = field(default=False, compare=False)
    """The window in front is sliding in or out (``FrontWindow.moving``)."""

    @property
    def places(self) -> list[tuple]:
        """Which controls there are and where, whatever they say (a ticking button stays put)."""
        return [(*control[:3], control[-1]) for control in self.controls]

    @staticmethod
    def of(snapshot: ScreenSnapshot) -> Look:
        controls, text, spinners = [], [], 0
        for node in snapshot.nodes:
            if node.window_kind in _BARS:
                continue
            if node.window_kind is WindowKind.INPUT_METHOD:
                if not text or text[-1] != "keyboard":
                    text.append("keyboard")
                continue
            name = (node.window_kind, node.window_package, node.resource_name)
            says = (node.text, node.content_description, node.hint, node.error)
            if node.interactive:
                controls.append((*name, *says, node.flags & _STATE, node.bounds))
            elif any(says):
                text.append((*name, *says))
            if NodeFlag.FOCUSED in node.flags:
                text.append(("focused", *name, node.bounds))
            spinners += _spinner(node)
        return Look(tuple(controls), tuple(text), spinners, moving=snapshot.front is not None and snapshot.front.moving)


def _spinner(node: ScreenNode) -> bool:
    return bool(node.class_name) and node.class_name.endswith("ProgressBar") and not node.interactive


@dataclass(frozen=True)
class Effect:
    kind: str
    """``changed``, ``text`` (only text or focus), ``none``, or, when the watch ran out of time,
    ``changing`` or ``loading``."""
    seconds: float
    spinner: bool = False
    """A progress bar that was not there before the input is showing."""


@dataclass(frozen=True)
class Shown:
    """The screen a step left, for a caller that runs several steps and reports once (``steps``)."""

    snapshot: ScreenSnapshot
    effect: str = ""
    """``Effect.kind``; empty for a step that waited for the screen to settle."""
    look: Look | None = None
    """``snapshot`` as a look, when the watch before it makes it one to start the next input from."""
    at: float = field(default_factory=time.monotonic)


@dataclass
class Between:
    """What a caller that runs several steps (``steps``) tells the one it runs, and gets from it."""

    judged: ScreenSnapshot | None = None
    """The screen the step was just checked against: the first of the two looks before its input."""
    differs: Callable[[ScreenSnapshot], str | None] | None = None
    """Why the step must not be sent on this later look at the screen, when the check would no longer
    let it: the same window can say something else by now."""
    expected: bool = False
    """The next step is checked against the screen it needs, and waits for it. This step's result
    then need not hold still first."""
    left: Shown | None = None
    """What the step before left. An input that follows ``AT_ONCE``, with no check in between, starts
    from it and does not look again."""
    shown: Shown | None = None
    """Left here by the step instead of being printed."""


UNREPORTED: ContextVar[bool] = ContextVar("tap_agent_unreported", default=False)
"""An input here does not look at the screen, unless it is asked to (``--fast``)."""


@contextlib.contextmanager
def paced(fast: bool, *, reported: bool = False) -> Iterator[None]:
    """With ``fast``, what is sent within waits for nothing, and an input returns without a look at the
    screen unless it is ``reported``."""
    if not fast:
        yield
        return
    token = UNREPORTED.set(not reported)
    try:
        with _fast_device_commands():
            yield
    finally:
        UNREPORTED.reset(token)


BETWEEN: ContextVar[Between | None] = ContextVar("tap_agent_between", default=None)
AT_ONCE = 0.2
"""How old the screen that the step before left may be."""


def watch(
    before: Look, look: Callable[[], Look | None], *, controls_still: float = CONTROLS_STILL,
    clock: Callable[[], float] = time.monotonic, sleep: Callable[[float], None] = time.sleep,
) -> Effect:
    """Looks until the input's effect can be read. ``look`` returns None for a read that failed
    (the hierarchy went away under it), which counts as a screen that is changing."""
    started = clock()
    last: Look | None = None
    controls_since = text_since = started
    longest, begun = CHANGING, False
    while True:
        seen = look()
        now = clock()
        elapsed = now - started
        if seen is None:
            last = None
            if elapsed >= longest:
                return Effect("changing", elapsed)
            sleep(POLL)
            continue
        if last is None or seen.controls != last.controls or seen.moving:
            controls_since = now
        if last is None or seen.text != last.text:
            text_since = now
        last = seen
        moved = seen.controls != before.controls
        if moved and not begun:
            begun, longest = True, max(longest, elapsed + CHANGING)  # a late effect gets its time to end too
        spinner = seen.spinners > before.spinners
        loading = not seen.controls and bool(before.controls)
        if loading:
            longest = LOADING  # and what it loads gets the rest of it to hold still
            if elapsed >= LOADING:
                return Effect("loading", elapsed, spinner)
        elif moved:
            if now - controls_since >= (SPINNER_STILL if spinner else controls_still):
                return Effect("changed", elapsed, spinner)
            if elapsed >= longest:
                return Effect("changing", elapsed, spinner)
        elif seen.text == before.text:
            if elapsed >= UNCHANGED:
                return Effect("none", elapsed, spinner)
        elif elapsed >= TEXT_ONLY and (now - text_since >= TEXT_STILL or elapsed >= longest):
            return Effect("text", elapsed, spinner)
        sleep(POLL)
