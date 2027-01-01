"""Input: taps, text, gestures, keys and what the display does. All take the options of ``Settle``."""

from typing import Annotated, Literal

from ..after_input import paced
from ..core import KEYBOARD_ACTIONS, PANELS, PINCHES, ROTATIONS, SCREEN_ACTIONS, Agent
from .common import (
    TARGET,
    TARGET_ON_CLI,
    Budget,
    Changes,
    Device,
    Direction,
    Fast,
    Percent,
    Sensitive,
    Settle,
    Target,
    acts,
    budget,
)
from .registry import Arg, command

ReadJson = Annotated[bool, Arg("With a read (no action): structured JSON instead of text.", flags=("--json",))]
Towards = Annotated[Direction, Arg("The content to reveal (down: what is below; the finger moves up).")]


@command("tap", everyday=True, help="Tap a node")
def tap(
    agent: Agent, device: Device, target: Target, *,
    long: Annotated[bool, Arg("Long-press instead.", one_of="kind")] = False,
    double: Annotated[bool, Arg("Double-tap instead.", one_of="kind")] = False,
    outside_panel: Annotated[bool, Arg("Tap outside the dialog, menu, drawer or sheet the target is in, instead of on the target.", one_of="kind")] = False,
    allow_reach_below: Annotated[bool, Arg("With {outside_panel}: touch even the screen under a panel that lets touches through.")] = False,
    count: Annotated[int, Arg("Number of taps; cannot combine with {long}, {double} or {duration}.", ge=1, le=100)] = 1,
    interval: Annotated[float, Arg("Release-to-press gap when {count} is more than one.", unit="seconds", ge=0.04, le=1)] = 0.1,
    duration: Annotated[float | None, Arg("Hold the finger down this long; implies {long}.", unit="seconds", ge=0.001, le=30)] = None,
    timeout: Annotated[float | None, budget("Command budget, including the whole gesture.")] = None, settle: Settle = None,
):
    """Tap the one node matching target, or outside the panel it is in."""
    return agent.tap(target, device, long=long, settle=acts(settle), double=double, outside_panel=outside_panel,
                     allow_reach_below=allow_reach_below, count=count, interval=interval, duration=duration, timeout=timeout)


@command("fill", everyday=True, help="Replace a field's text (no key events)")
def fill(agent: Agent, device: Device, target: Target, text: Annotated[str, Arg("The new text.")], *,
         timeout: Budget = None, sensitive: Sensitive = False, settle: Settle = None):
    """Replace a field's text (accessibility set-text; no key events)."""
    return agent.fill(target, text, device, settle=acts(settle), sensitive=sensitive, timeout=timeout)


@command("type", everyday=True, help="Type into the focused field, or into TARGET after tapping it and waiting for its focus")
def type_text(
    agent: Agent, device: Device,
    target: Annotated[str | None, Arg("Optional ref or selector; SDK taps it and waits for focus first.", cli_help=f"Optional, first as for fill: {TARGET_ON_CLI}")],
    text: Annotated[str, Arg("Characters to type.", cli_help="The characters to type (alone: into the focused field)")], *,
    await_focus: Annotated[bool, Arg("Only with a target: wait for focus before typing.", cli_help="With a target: skip its SDK focus wait")] = True,
    timeout: Annotated[float | None, budget("Per tap/type budget, not an overall deadline.")] = None,
    focus_timeout: Annotated[float | None, budget("Separate target focus wait; 10 seconds by default.")] = None,
    sensitive: Sensitive = False, settle: Settle = None,
):
    """Type into current focus, or tap a target and await its focus through the SDK helper."""
    return agent.type(text, device, settle=acts(settle), sensitive=sensitive, target=target, await_focus=await_focus,
                      timeout=timeout, focus_timeout=focus_timeout)


@command("clear")
def clear(agent: Agent, device: Device, target: Target, *, timeout: Budget = None, settle: Settle = None):
    """Clear a field's text."""
    return agent.clear(target, device, settle=acts(settle), timeout=timeout)


@command("submit", everyday=True, help="Run a focused field's keyboard action (Search, Go, Send, Done, ...); API 30+")
def submit(agent: Agent, device: Device, target: Target, *, timeout: Budget = None, settle: Settle = None):
    """Run a text field's keyboard action (Search, Go, Send, Done, ... as the app set it up),
    exactly as the keyboard's action key does; the key tool's enter is not the same. The field must
    have input focus (tap it first). Android 11 (API 30)+."""
    return agent.submit(target, device, settle=acts(settle), timeout=timeout)


@command("action", help="List a node's accessibility actions, or perform one as a screen reader does (no touch)")
def action(
    agent: Agent, device: Device, target: Target,
    name: Annotated[str | None, Arg(
        "A standard action (expand, collapse, dismiss, scroll-forward, scroll-backward, page-down, show-on-screen, context-click, "
        "select, copy, paste, ...) or, with {custom}, the custom action's label. Omit to list what the node offers.")] = None, *,
    custom: Annotated[bool, Arg("{name} is a custom action's label (e.g. 'Archive').")] = False,
    as_json: ReadJson = False, timeout: Budget = None, settle: Settle = None,
):
    """Perform an accessibility action on a node as a screen reader does (no touch), or list
    the actions it offers and its range. Use it for what a node offers instead of a gesture:
    expand/collapse a section, a list item's custom "Archive"/"Delete". An action the node does
    not offer fails before anything happens."""
    return agent.action(target, name, device, custom=custom, settle=acts(settle, name is not None), timeout=timeout, as_json=as_json)


@command("progress", help="Set a slider (SeekBar, Slider, RatingBar) to a value in its own units")
def progress(agent: Agent, device: Device, target: Target,
             value: Annotated[float, Arg("The value in the node's own units (see the `action` command's range).")], *,
             timeout: Budget = None, settle: Settle = None):
    """Set a slider (SeekBar, Slider, RatingBar) to an exact value through accessibility
    ACTION_SET_PROGRESS. A value outside the node's range fails before anything happens."""
    return agent.progress(target, value, device, settle=acts(settle), timeout=timeout)


@command("keyboard", help="Whether a soft keyboard shows, or hide it")
def keyboard(
    agent: Agent, device: Device,
    action: Annotated[Literal[KEYBOARD_ACTIONS] | None,  # pyright: ignore[reportInvalidTypeForm]
                      Arg("Omit to report whether a soft keyboard shows; hide: hide it (Back, only when one shows).")] = None, *,
    as_json: ReadJson = False, settle: Settle = None,
):
    """The soft keyboard: is it showing, or hide it."""
    return agent.keyboard(action, device, settle=acts(settle, action is not None), as_json=as_json)


@command("scroll", everyday=True, help="Scroll a node towards a content edge (down reveals content below); says whether there is more")
def scroll(agent: Agent, device: Device, target: Target, direction: Towards, *,
           percent: Percent = 80, timeout: Budget = None, settle: Settle = None):
    """One scroll gesture on a scrollable node; `down` reveals content below. The result says
    `more to scroll`, `at the end` or `end unknown` (the app did not report enough to tell)."""
    return agent.scroll(target, direction, device, settle=acts(settle), percent=percent, timeout=timeout)


@command("scroll-until", everyday=True, help="Bounded SDK scroll until a descendant target exists, then print what changed")
def scroll_until(
    agent: Agent, device: Device, target: Annotated[str, Arg(f"The scroll container. {TARGET}", cli_help=f"The scroll container: {TARGET_ON_CLI}")],
    destination: Annotated[str, Arg("The descendant to find: a ref (@e7) or selector terms, as for {target}.")], *,
    direction: Towards = "down", max_scrolls: Annotated[int, Arg("Also bounded by {timeout}.", ge=1, le=1000)] = 20,
    percent: Percent = 80, timeout: Annotated[float | None, budget("Budget of the whole loop.")] = None, fast: Fast = False, settle: Changes = None,
):
    """Bounded SDK container/descendant scroll-until, then what changed on screen. No movement/end-of-list
    guarantee; count and deadline bound the loop. Never replay a mutation after transport loss."""
    with paced(fast):
        return agent.scroll_until(target, destination, direction, device, acts(settle), max_scrolls=max_scrolls, percent=percent, timeout=timeout)


@command("swipe", everyday=True, help="Swipe across a node, the finger moving towards --finger")
def swipe(agent: Agent, device: Device, target: Target, *,
          finger: Annotated[Direction, Arg("Where the finger moves; up reveals what is below (scroll down).")],
          percent: Percent = 80, timeout: Budget = None, settle: Settle = None):
    """One swipe across a node, the finger moving towards `finger`. scroll and fling take the
    content direction instead (scroll down = finger up)."""
    return agent.swipe(target, finger, device, settle=acts(settle), percent=percent, timeout=timeout)


@command("fling", help="Fling a node towards a content edge, as for scroll, until the content stops (at most 5s)")
def fling(agent: Agent, device: Device, target: Target, direction: Towards, *, timeout: Budget = None, settle: Settle = None):
    """One fast swipe on a scrollable node towards a content edge; the result says whether
    there is more, as for scroll, once the node stops reporting movement (at most 5 s)."""
    return agent.fling(target, direction, device, settle=acts(settle), timeout=timeout)


@command("drag", help="Long-press a node, move it onto another node and drop it")
def drag(agent: Agent, device: Device, target: Target,
         destination: Annotated[str, Arg("Where to drop it: a ref (@e7) or selector terms, as for {target}.")], *,
         timeout: Budget = None, settle: Settle = None):
    """Long-press the node matching target, move it onto the node matching destination and drop it."""
    return agent.drag(target, destination, device, settle=acts(settle), timeout=timeout)


@command("pinch", help="Pinch a node open (fingers apart, zoom in) or closed")
def pinch(agent: Agent, device: Device, target: Target,
          how: Annotated[Literal[PINCHES], Arg("open: fingers apart (zoom in); close: together.")], *,  # pyright: ignore[reportInvalidTypeForm]
          percent: Percent = 80, timeout: Budget = None, settle: Settle = None):
    """Two-finger pinch on a node (a map, an image)."""
    return agent.pinch(target, how, percent, device, settle=acts(settle), timeout=timeout)


@command("key", everyday=True, help="Press a key: any Android key name (back, home, enter, volume-up, media-play-pause, ...) or code:N",
         deaths=lambda given: not given["list_keys"])  # a table, not a step: it works without `tap start`
def key(
    agent: Agent, device: Device,
    name: Annotated[str | None, Arg(
        "Any Android key name (back, home, enter, volume-up, media-play-pause, ...; {list_keys} has them all; 0 .. 9 are the digit keys) "
        "or code:N for an Android key code.", mcp_name="key")] = None, *,
    list_keys: Annotated[bool, Arg("Return every key name with its code instead of pressing one (no device needed).", flags=("--list",))] = False,
    long: Annotated[bool, Arg("Hold each press for the device's long-press timeout (Android's long press).")] = False,
    duration: Annotated[float | None, Arg("Hold each press this long, repeating as a held key does; implies {long}.", unit="seconds", ge=0.001, le=30)] = None,
    count: Annotated[int, Arg("Number of presses.", ge=1, le=100)] = 1,
    interval: Annotated[float | None, Arg("Release-to-press gap when {count} is more than one, 100 ms by default.", unit="seconds", ge=0.04, le=1)] = None, settle: Settle = None,
):
    """Press a key, or with list_keys return every key name. What a key does is up to the device
    and the app in front."""
    return agent.key(name, device, settle=acts(settle, not list_keys), list_keys=list_keys, long=long, duration=duration,
                     count=count, interval=interval)


@command("panel", help="Open the notification shade or quick settings (key back closes it)")
def panel(agent: Agent, device: Device,
          name: Annotated[Literal[PANELS], Arg("The notification shade, or the quick settings panel.", mcp_name="panel")], *,  # pyright: ignore[reportInvalidTypeForm]
          settle: Settle = None):
    """Open a system panel, as a swipe down from the status bar would. Its nodes belong to
    com.android.systemui (target them with pkg=com.android.systemui); key back closes it."""
    return agent.panel(name, device, settle=acts(settle))


@command("rotate", help="Rotate the display and keep it there (auto: back to the sensor)")
def rotate(agent: Agent, device: Device,
           how: Annotated[Literal[ROTATIONS], Arg("A geometry, an exact rotation from the natural one, or auto (back to the sensor).")], *,  # pyright: ignore[reportInvalidTypeForm]
           settle: Settle = None):
    """Rotate the display and keep it there. Returns where the display is afterwards: the app
    may pin its own orientation. The device's rotation settings are restored on release."""
    return agent.rotate(how, device, settle=acts(settle))


@command("screen", help="Screen state, or turn it on/off, or wake it and dismiss a keyguard without a PIN")
def screen(
    agent: Agent, device: Device,
    action: Annotated[Literal[SCREEN_ACTIONS] | None,  # pyright: ignore[reportInvalidTypeForm]
                      Arg("Omit to report; on/off: wake or sleep; unlock: wake and dismiss a keyguard without a PIN.")] = None, *,
    as_json: ReadJson = False, settle: Settle = None,
):
    """Screen power and lock screen. A keyguard with a PIN, pattern or password is never unlocked."""
    return agent.screen(action, device, settle=acts(settle, action is not None), as_json=as_json)
