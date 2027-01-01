"""Lazy elements and waits. An Element is a selector bound to a device; every method resolves it
again on the device, so nothing goes stale between calls."""

from __future__ import annotations

import math
import time
from collections.abc import Callable
from typing import TYPE_CHECKING

from . import _gen as pb
from . import _proto
from .errors import CommandError, ServerError, WaitTimeoutError, _after_change
from .models import CallOutcome, Direction, ElementSnapshot, FailureReason, OutsideTouch, StandardAction
from .scanning import K, ScanResult, ScrollEdge, ScrollResult
from .selectors import Selector

if TYPE_CHECKING:
    from .device import Device

# Module-level shorthands for the directions: ``element.scroll(DOWN)``.
DOWN = Direction.DOWN
UP = Direction.UP
LEFT = Direction.LEFT
RIGHT = Direction.RIGHT
DEFAULT_GESTURE_PERCENT = 80


def _tap_command(selector: pb.Selector, count: int, interval: float) -> dict[str, pb.Tap | pb.MultiTap]:
    if isinstance(count, bool) or not isinstance(count, int) or not 1 <= count <= 100:
        raise ValueError("count must be an integer in 1..100")
    if isinstance(interval, bool) or not math.isfinite(interval) or not 0.04 <= interval <= 1:
        raise ValueError("interval must be in 0.04..1 seconds")
    gap_ms = round(interval * 1000)
    if count * 50 + (count - 1) * gap_ms > 30_000:
        raise ValueError("The tap sequence must not exceed 30 seconds")
    if count == 1:
        return {"tap": pb.Tap(selector=selector)}
    return {"multi_tap": pb.MultiTap(selector=selector, count=count, interval_ms=gap_ms)}


class Element:
    """A selector bound to a device.

    Nothing is resolved until a method is called; every call sends the selector to the device
    again, so an Element can be kept for the whole test. Actions require exactly one match
    and raise ``CommandError`` (``AMBIGUOUS``/``NOT_FOUND``) before any input otherwise.

    ``fast=True``, on any of them, leaves out what Tap otherwise waits for: the screen to be quiet
    before the command, the page to stop moving after a wait, the animations an input starts, and
    the content to stop after a fling (so its edge is unknown). Taps and scrolls are also made
    quicker. The checks before an input stay: one match, and nothing over the touch point. The app
    gets no time to react to the input before: on a screen that is about to change the input can
    land on the old one, and it misses what still slides. Before the first input there, wait for
    something of the new screen without ``fast``, which also lets it come to rest.
    """

    def __init__(self, device: Device, selector: Selector):
        self.device: Device = device
        """The device this element is looked up on."""
        self.selector: Selector = selector
        """The selector resolved again by every action."""

    def _run(self, timeout: float | None, fast: bool, **op) -> pb.CommandResult:
        return self.device._execute_or_raise(timeout, self.selector, fast=fast, **op)

    @property
    def _target(self) -> pb.Selector:
        return self.selector._proto

    # --- queries ----------------------------------------------------------------------------------

    def exists(self, timeout: float | None = None, *, fast: bool = False) -> bool:
        """True when at least one node matches right now (any number of matches is fine)."""
        return self._run(timeout, fast, exists=pb.Exists(selector=self._target)).bool

    def count(self, timeout: float | None = None, *, fast: bool = False) -> int:
        """Matches in the selector's scope right now, ignoring its match limit."""
        return self._run(timeout, fast, count=pb.Count(selector=self._target)).count

    def is_reachable(self, timeout: float | None = None, *, fast: bool = False) -> bool:
        """Whether a tap would land on the one matching node right now: it is on screen and
        nothing covers its centre (a dialog, a sheet, a drawer, the keyboard, another control
        drawn over it). The check ``tap()`` makes before input (``OBSCURED``), without the tap.
        False when the node is covered or absent; several matches are ``AMBIGUOUS``. Enabled or
        not makes no difference. ``wait().reachable()`` waits for it."""
        return self._run(timeout, fast, reachable=pb.Reachable(selector=self._target)).bool

    def snapshot(self, timeout: float | None = None, *, fast: bool = False) -> ElementSnapshot:
        """State of the one matching node at this instant (AMBIGUOUS/NOT_FOUND otherwise)."""
        return _proto.element_snapshot(
            self._run(timeout, fast, snapshot=pb.Snapshot(selector=self._target)).snapshot
        )

    def text(self, timeout: float | None = None, *, fast: bool = False) -> str | None:
        """Raw accessibility text of the one matching node, or None when it has none. On API 26+
        an empty field reports its hint here; ``snapshot().showing_hint`` says so."""
        return self.snapshot(timeout, fast=fast).text

    def is_enabled(self, timeout: float | None = None, *, fast: bool = False) -> bool:
        """``snapshot().enabled`` of the one matching node."""
        return self.snapshot(timeout, fast=fast).enabled

    def is_checked(self, timeout: float | None = None, *, fast: bool = False) -> bool:
        """``snapshot().checked`` of the one matching node."""
        return self.snapshot(timeout, fast=fast).checked

    # --- actions (exactly one match required) -----------------------------------------------------

    def tap(self, timeout: float | None = None, *, count: int = 1, interval: float = 0.1, fast: bool = False) -> None:
        """Tap ``count`` times (1..100) at the initially resolved visible centre.

        ``interval`` is the release-to-press gap in seconds (0.04..1, default 0.1).
        Each press lasts 50 ms. The whole sequence must fit in 30 seconds and the remaining
        timeout, or no input is sent. Resolves once, never retries. Does not promise that an
        app recognizes a multi-click gesture.
        """
        self._run(timeout, fast, **_tap_command(self._target, count, interval))

    def triple_tap(self, timeout: float | None = None, *, interval: float = 0.1, fast: bool = False) -> None:
        """Three taps with ``interval`` seconds between releases and presses; see :meth:`tap`."""
        self.tap(timeout, count=3, interval=interval, fast=fast)

    def long_tap(self, timeout: float | None = None, *, duration: float | None = None, fast: bool = False) -> None:
        """Long press on one matching node.

        Without ``duration``, uses Android's default long-press timing. Otherwise holds a
        physical finger for ``duration`` seconds (0.001..30); a short duration may not trigger
        the app's long-click handler. Must fit in the remaining timeout before any input.
        Tap never retries the input.
        """
        if duration is None:
            self._run(timeout, fast, long_tap=pb.LongTap(selector=self._target))
        else:
            if isinstance(duration, bool) or not math.isfinite(duration) or not 0.001 <= duration <= 30:
                raise ValueError("duration must be in 0.001..30 seconds")
            self._run(timeout, fast, hold=pb.TimedPress(selector=self._target, duration_ms=round(duration * 1000)))

    def double_tap(self, timeout: float | None = None, *, fast: bool = False) -> None:
        """Two taps at the centre of the one matching node's visible bounds, inside Android's
        double-tap window."""
        self._run(timeout, fast, double_tap=pb.DoubleTap(selector=self._target))

    def tap_outside_panel(self, timeout: float | None = None, *, allow_reach_below: bool = False, fast: bool = False) -> OutsideTouch:
        """Tap outside the panel this element is in: a dialog, popup, menu, drawer or bottom
        sheet, Views or Compose. Select any node inside the panel, such as its title; it need not
        be tappable itself. This is how a test checks "a touch outside closes it".

        The panel is the nearest node from this one up that offers Android's dismiss action or
        has a pane title (drawers and bottom sheets), and the touch goes beside it, where no
        control of the app's own would take it; otherwise it is the element's window (dialogs,
        popups, menus), and the touch goes just past its edge. Sides are tried below, above,
        right, left, skipping the system bars and gesture area, the keyboard and windows above.

        Fails before any input with ``NOT_INTERACTABLE`` and detail ``NO_OUTSIDE_POINT`` when no
        side has room (a full-screen window that is not a panel, such as a plain screen), or
        ``TOUCH_REACHES_BELOW`` when the only free points are on the screen under a panel that
        lets touches through (an autocomplete dropdown, a non-focusable popup): pass
        ``allow_reach_below=True`` to send the touch there anyway. Whether the panel closes is the
        app's choice: assert it, for example with ``app.wait(selector).gone()``. Wait until the
        panel has finished opening first: the point is placed from its bounds at that moment.
        Default display only.

        Returns where it touched and which panel it chose (:class:`OutsideTouch`).
        """
        result = self._run(timeout, fast, tap_outside_panel=pb.TapOutsidePanel(selector=self._target, allow_reach_below=allow_reach_below))
        touch = result.outside_touch
        return OutsideTouch(x=touch.x, y=touch.y, panel=touch.panel)

    def ime_action(self, timeout: float | None = None, *, fast: bool = False) -> None:
        """Run the one matching text field's keyboard action (Search, Go, Send, Done, … as the
        app configured it) exactly as the keyboard's action key does, through accessibility
        ``ACTION_IME_ENTER``. API 30+: older devices raise ``CommandError`` (``UNSUPPORTED`` /
        ``REQUIRES_API_30``) before any input, since pressing Enter is not equivalent. The field
        must have input focus (tap it first): Android offers the action only then, and a node
        that does not offer it raises ``ACTION_REJECTED`` before any input."""
        self._run(timeout, fast, perform_ime_action=pb.PerformImeAction(selector=self._target))

    def perform_action(self, action: StandardAction, timeout: float | None = None, *, fast: bool = False) -> None:
        """Perform a standard accessibility ``action`` on the one matching node, as a screen
        reader does: no touch, so a covered node is no obstacle. The node must offer it
        (``snapshot().actions``); otherwise ``CommandError`` (``ACTION_REJECTED`` /
        ``ACTION_NOT_OFFERED``) before any input. A node that refuses an offered action is
        ``ACTION_REJECTED``. Only Android's answer is reported: assert what the app did."""
        request = pb.PerformAccessibilityAction(selector=self._target, standard=_proto.standard_action(action))
        self._run(timeout, fast, perform_accessibility_action=request)

    def perform_custom_action(self, label: str, timeout: float | None = None, *, fast: bool = False) -> None:
        """Perform the custom accessibility action labelled ``label`` (exactly) on the one matching
        node: the "Archive" or "Delete" a list item offers screen reader users instead of a swipe
        (``snapshot().custom_actions``). Not offered, or offered twice under that label:
        ``ACTION_REJECTED`` / ``ACTION_NOT_OFFERED`` before any input."""
        request = pb.PerformAccessibilityAction(selector=self._target, custom=label)
        self._run(timeout, fast, perform_accessibility_action=request)

    def set_progress(self, value: float, timeout: float | None = None, *, fast: bool = False) -> None:
        """Set the one matching range node (SeekBar, Slider, RatingBar) to ``value`` in its own
        units (``snapshot().range``) through accessibility ``ACTION_SET_PROGRESS``: exact, where
        a drag would land on whatever pixel maps to. A node without the action, or a value
        outside its min..max, is ``ACTION_REJECTED`` (``ACTION_NOT_OFFERED`` / ``OUT_OF_RANGE``)
        before any input; the view is not left to clamp it."""
        if value != value or value in (float("inf"), float("-inf")):
            raise ValueError(f"value must be finite, not {value}")
        self._run(timeout, fast, set_progress=pb.SetProgress(selector=self._target, value=value))

    def drag_to(self, destination: Selector, timeout: float | None = None, *, fast: bool = False) -> None:
        """Press the one matching node until it is a long press, move the finger to the centre of
        the one node matching ``destination`` (resolved on the same screen, before any input),
        hold there briefly and lift. Both must be on the same display. Nothing is
        reported about what the app did with the drop."""
        self._run(timeout, fast, drag=pb.Drag(selector=self._target, target=destination._proto))

    def pinch_open(self, percent: int = DEFAULT_GESTURE_PERCENT, timeout: float | None = None, *, fast: bool = False) -> None:
        """Two fingers moving apart from the one matching node's centre, across ``percent`` of its size."""
        self._pinch(pb.PINCH_OPEN, percent, timeout, fast)

    def pinch_close(self, percent: int = DEFAULT_GESTURE_PERCENT, timeout: float | None = None, *, fast: bool = False) -> None:
        """Two fingers moving together towards the one matching node's centre, across ``percent`` of its size."""
        self._pinch(pb.PINCH_CLOSE, percent, timeout, fast)

    def _pinch(self, direction: pb.PinchDirection, percent: int, timeout: float | None, fast: bool) -> None:
        self._run(timeout, fast, pinch=pb.Pinch(selector=self._target, direction=direction, percent=percent))

    def fling(self, direction: Direction, timeout: float | None = None, *, fast: bool = False) -> ScrollResult:
        """One fast swipe across the one matching node towards ``direction``'s content edge (as for
        ``scroll``: ``DOWN`` flings towards content below).

        Returns once the node stops reporting scroll movement, at most 5 s later, with what it
        reported; content that moves for longer has an unknown edge. A node that reports nothing
        may still be moving, so wait for what you need next."""
        return ScrollResult._from_proto(
            self._run(timeout, fast, fling=pb.Fling(selector=self._target, direction=_proto.direction(direction)))
        )

    def set_text(
        self, value: str, timeout: float | None = None, *, sensitive: bool = False, fast: bool = False
    ) -> None:
        """Accessibility text replacement (``ACTION_SET_TEXT``) on the one matching node.

        Fails with ``ACTION_REJECTED`` only when the node refuses the action. The field is not
        read back: assert the effect with a selector that survives the edit, e.g.
        ``app.wait(res("email")).text_equals("new")``.

        With ``sensitive=True`` (a password, a token) the server logs the call without
        ``value``, so the connection's event log, ``tap-watcher`` and exports never hold it.
        """
        self._run(
            timeout,
            fast,
            set_text=pb.SetText(selector=self._target, text=value, sensitive=sensitive),
        )

    def type_text(
        self,
        value: str,
        timeout: float | None = None,
        *,
        await_focus: bool = True,
        focus_timeout: float | None = None,
        sensitive: bool = False,
        fast: bool = False,
    ) -> None:
        """Tap the one matching node, wait until it reports focus, then type ``value``.

        Three steps (``tap``, ``wait().focused()`` when ``await_focus``, ``Device.type_text``),
        so a failure says which one failed. Once the tap was sent, ``outcome`` is never ``NOT_STARTED``. ``timeout`` bounds the tap and the typing, each;
        ``focus_timeout`` the wait between them (default: the device's wait timeout). Pass ``await_focus=False`` when focus goes elsewhere
        (a child or a separate input view) and wait for what that app needs yourself. The field
        is not read back: assert the effect yourself. ``sensitive`` as for ``set_text``.
        """
        if focus_timeout is not None and not await_focus:
            raise ValueError("focus_timeout needs await_focus")
        self.tap(timeout, fast=fast)
        with _after_change():
            if await_focus:
                self.wait(focus_timeout, fast=fast).focused()
            self.device.type_text(value, timeout, sensitive=sensitive, fast=fast)

    def clear_text(self, timeout: float | None = None, *, fast: bool = False) -> None:
        """``set_text("")``: ``ACTION_SET_TEXT`` on the one matching node, not read back."""
        self._run(timeout, fast, clear_text=pb.ClearText(selector=self._target))

    def swipe(
        self,
        direction: Direction,
        distance_percent: int = DEFAULT_GESTURE_PERCENT,
        timeout: float | None = None,
        *,
        fast: bool = False,
    ) -> None:
        """One swipe gesture across the node in the direction the finger moves (``UP``/``DOWN``/``LEFT``/``RIGHT``)."""
        self._run(
            timeout,
            fast,
            swipe=pb.Swipe(
                selector=self._target,
                direction=_proto.direction(direction),
                distance_percent=distance_percent,
            ),
        )

    def scroll(
        self,
        direction: Direction,
        distance_percent: int = DEFAULT_GESTURE_PERCENT,
        timeout: float | None = None,
        *,
        fast: bool = False,
    ) -> ScrollResult:
        """Scroll towards the content edge (DOWN reveals content below).

        Returns the movement and edge the element itself reported (``can_scroll_more`` for
        whether there is more in that direction); unknown does not mean unchanged or at end. Older drivers return unknown evidence.
        """
        return ScrollResult._from_proto(self._run(
            timeout,
            fast,
            scroll=pb.Scroll(
                selector=self._target,
                direction=_proto.direction(direction),
                distance_percent=distance_percent,
            ),
        ))

    def scan(
        self,
        items: Selector,
        key: Callable[[ElementSnapshot], K],
        *,
        max_scrolls: int,
        max_items: int,
        timeout: float,
        direction: Direction = DOWN,
        distance_percent: int = 60,
        no_progress_limit: int = 2,
        fast: bool = False,
    ) -> ScanResult[K]:
        """Collect bounded descendant observations from the current scroll position.

        Explicit stable, non-null hashable keys merge overlap; duplicate keys in one read
        fail. Distinct rows sharing keys across reads may be merged incorrectly. Stops at an
        observed edge, a budget or repeated unchanged viewports, never claiming completeness.
        Does not rewind or implicitly wait for loading. Read limits remain 1000 nodes / 1 MiB.
        Failures keep their original type/code and carry ``scan_partial`` observations.
        """
        from .scanning import _scan
        return _scan(self, items, key, direction=direction, max_scrolls=max_scrolls,
                    max_items=max_items, timeout=timeout, distance_percent=distance_percent,
                    no_progress_limit=no_progress_limit, fast=fast)

    def scroll_until(
        self,
        target: Selector,
        direction: Direction = DOWN,
        max_scrolls: int = 20,
        distance_percent: int = DEFAULT_GESTURE_PERCENT,
        timeout: float | None = None,
        *,
        fast: bool = False,
    ) -> Element:
        """Client-side loop: checks whether ``target`` exists inside this container
        (``descendant``) and, while it does not, ``scroll``s once, up to ``max_scrolls`` scrolls
        within ``timeout`` seconds (default: the device's wait timeout). Returns the target as a
        lazy element scoped to this container, so a later action cannot hit a duplicate
        elsewhere on screen. A container with ``first()``/``at()`` cannot be carried into a
        relation, so it is refused with ``ValueError`` before anything is sent: select it by
        what it is or contains.

        Raises ``WaitTimeoutError`` at the time or scroll limit if the target is still absent.
        An observed edge is diagnostic because the app may load another page. The time limit
        bounds queries and admission of further gestures. An in-flight gesture can take longer
        to report its outcome, and a failing gesture still raises its own error."""
        if max_scrolls < 0:
            raise ValueError("max_scrolls must not be negative")
        container = self.selector
        if container._has_pick:
            raise ValueError(
                f"scroll_until: the container {container.render()} is picked by position (first()/at()), and "
                "the target could then be found outside it; select the container by what it is or contains"
            )
        found = Element(self.device, container.descendant(target))
        budget = self.device.timeouts.wait if timeout is None else timeout
        started = time.monotonic()
        scrolls = 0
        last_scroll = None
        while True:
            remaining = budget - (time.monotonic() - started)
            if remaining < 0.001:
                reason = "time limit reached"
                break
            try:
                with _after_change(scrolls > 0):
                    exists = self.device._execute_or_raise(
                        min(remaining, self.device.timeouts.action, 120.0),
                        found.selector,
                        rpc_timeout=remaining,
                        fast=fast,
                        exists=pb.Exists(selector=found._target),
                    ).bool
            except ServerError as error:
                if error.code != "DEADLINE_EXCEEDED" or error.reason is not FailureReason.UNSPECIFIED:
                    raise
                reason = "time limit reached"
                break
            if time.monotonic() - started >= budget:
                reason = "time limit reached"
                break
            if exists:
                return found
            if scrolls == max_scrolls:
                reason = "scroll limit reached"
                break
            remaining = budget - (time.monotonic() - started)
            if remaining < 0.001:
                reason = "time limit reached"
                break
            with _after_change(scrolls > 0):
                last_scroll = self.scroll(direction, distance_percent, timeout=min(remaining, self.device.timeouts.action, 120.0), fast=fast)
            scrolls += 1
        waited_ms = int((time.monotonic() - started) * 1000)
        observation = f"{reason} after {scrolls} scrolls"
        if last_scroll is not None and last_scroll.edge is ScrollEdge.REACHED:
            observation += "; last scroll observed the edge"
        raise WaitTimeoutError(
            f"{target.render()} to scroll into view in {container.render()}",
            self.device.serial,
            waited_ms,
            polls=scrolls,
            last=observation,
            outcome=CallOutcome.FAILED_AFTER_START if scrolls else CallOutcome.NOT_STARTED,
            **self.device._timeout_evidence(),
        )

    # --- derived ----------------------------------------------------------------------------------

    def wait(self, timeout: float | None = None, *, fast: bool = False) -> ElementWait:
        """An ``ElementWait`` on this selector (default timeout ``timeouts.wait``)."""
        return ElementWait(
            self.device,
            self.selector,
            self.device.timeouts.wait if timeout is None else timeout,
            fast=fast,
        )

    def descendant(self, other: Selector) -> Element:
        """The node matching ``other`` somewhere below this one."""
        return Element(self.device, self.selector.descendant(other))

    def child(self, other: Selector) -> Element:
        """The direct child of this node matching ``other``."""
        return Element(self.device, self.selector.child(other))

    def first(self) -> Element:
        """Accept the first match in accessibility order instead of requiring exactly one."""
        return Element(self.device, self.selector.first())

    def at(self, index: int) -> Element:
        """Accept the ``index``-th match (0-based) in accessibility order."""
        return Element(self.device, self.selector.at(index))

    def __repr__(self) -> str:
        return f"Element({self.selector.render()} on {self.device.serial})"


class ElementWait:
    """Returned by ``Device.wait`` / ``Element.wait``. Waits poll on the device in one RPC."""

    def __init__(self, device: Device, selector: Selector, timeout: float, *, stable_ms: int = 0, fast: bool = False):
        self.device: Device = device
        """The device the wait runs on."""
        self.selector: Selector = selector
        """The selector being waited for."""
        self.timeout: float = timeout
        """How long each wait may take, in seconds."""
        self.fast: bool = fast
        """Whether a wait ends at the first look that satisfies it, not once the screen stopped moving too."""
        self._stable_ms = stable_ms

    def stable_for(self, seconds: float) -> ElementWait:
        """Require successful polls spanning this many seconds within the wait timeout."""
        if not 0.001 <= seconds <= min(self.timeout, 120):
            raise ValueError("stability duration must be at least 1 ms and fit within the wait timeout")
        stable_ms = math.ceil(seconds * 1000)
        if stable_ms > int(self.timeout * 1000):
            raise ValueError("stability duration exceeds the wait timeout at millisecond precision")
        return ElementWait(self.device, self.selector, self.timeout, stable_ms=stable_ms, fast=self.fast)

    def visible(self) -> Element:
        """Wait until at least one node matches; polled on the device in one RPC. A timeout's
        ``reason`` is ``NO_MATCH``."""
        self._device_wait(
            f"{self.selector.render()} to be visible",
            wait_visible=pb.WaitVisible(selector=self.selector._proto),
        )
        return Element(self.device, self.selector)

    def one(self) -> Element:
        """Wait until exactly one node matches — what a mutation such as ``tap()`` needs; polled
        on the device in one RPC. A timeout's ``reason`` is ``NO_MATCH`` or ``AMBIGUOUS`` with
        ``match_count`` from the last poll. Refused for a selector picked with ``first()`` or ``at(n)``,
        which already names one match: use ``visible()``."""
        if self.selector._has_pick:
            raise ValueError(f"{self.selector.render()} is picked by position; wait for it with visible(), not one()")
        self._device_wait(
            f"{self.selector.render()} to match exactly one node",
            wait_visible=pb.WaitVisible(selector=self.selector._proto, exactly_one=True),
        )
        return Element(self.device, self.selector)

    def reachable(self) -> Element:
        """Wait until a tap would land on the one matching node: exactly one match, with nothing
        covering its centre (``Element.is_reachable``); polled on the device in one RPC.
        ``visible()`` also passes for a node behind a sheet or a popup, so this is the wait that
        says which screen the user is on. Name a node of the screen's own, such as its title: a
        container's centre may be inside the very overlay it contains. A timeout's ``reason`` is
        ``OBSCURED`` (``last_observation`` names what covers it), ``NO_MATCH`` or ``AMBIGUOUS``."""
        self._device_wait(
            f"{self.selector.render()} to be reachable",
            wait_reachable=pb.WaitReachable(selector=self.selector._proto),
        )
        return Element(self.device, self.selector)

    def gone(self) -> None:
        """Wait until no node matches; polled on the device in one RPC. A timeout's ``reason`` is
        ``STILL_PRESENT`` with ``match_count``."""
        self._device_wait(
            f"{self.selector.render()} to be gone",
            wait_gone=pb.WaitGone(selector=self.selector._proto),
        )

    def until(self, condition: Selector) -> Element:
        """Wait until the one node the selector picks satisfies ``condition``, then return it.

        The selector says *which* node: exactly one match, or its ``first()`` / ``at(n)``. The
        condition says what that node must become, written with the selector builders
        (``enabled() & text("Pay")``, ``checked(False)``, ``text("Total", STARTS_WITH)``,
        ``has_child(text("Done"))``) and checked on that node alone, every poll, all parts at
        the same moment. Polled on the device in one RPC. With several matches and no pick the
        wait fails at once with ``AMBIGUOUS``. A timeout's ``reason`` is ``STATE_NOT_REACHED``
        (``last_state`` is the node at the end and ``condition_parts`` says which part failed) or
        ``NO_MATCH``. A condition with its own ``first()`` / ``at(n)`` raises ``ValueError``."""
        if condition._has_pick:
            raise ValueError(
                f"until: the condition {condition.render()} has a match choice (first()/at()); "
                "a condition is checked on the one node the selector picks, so put the pick on the selector"
            )
        return self._until(condition._proto.node)

    def enabled(self) -> Element:
        """``until(enabled())``: wait until the one matching node is enabled."""
        return self._until(pb.Node(flag=pb.Flag(property=pb.FLAG_ENABLED, value=True)))

    def disabled(self) -> Element:
        """``until(enabled(False))``."""
        return self._until(pb.Node(flag=pb.Flag(property=pb.FLAG_ENABLED, value=False)))

    def checked(self) -> Element:
        """``until(checked())``; a node that is not checkable never is."""
        return self._until(pb.Node(flag=pb.Flag(property=pb.FLAG_CHECKED, value=True)))

    def unchecked(self) -> Element:
        """``until(checked(False))``."""
        return self._until(pb.Node(flag=pb.Flag(property=pb.FLAG_CHECKED, value=False)))

    def focused(self) -> Element:
        """``until(focused())``: wait until the one matching node has input focus."""
        return self._until(pb.Node(flag=pb.Flag(property=pb.FLAG_FOCUSED, value=True)))

    def text_equals(self, expected: str) -> Element:
        """``until(text(expected))``: the raw accessibility text equals ``expected``."""
        return self._until(pb.Node(match=pb.Match(property=pb.PROPERTY_TEXT, value=expected, mode=pb.MATCH_EXACT)))

    def text_contains(self, part: str) -> Element:
        """``until(text(part, CONTAINS))``: the raw accessibility text contains ``part``
        (non-empty)."""
        return self._until(pb.Node(match=pb.Match(property=pb.PROPERTY_TEXT, value=part, mode=pb.MATCH_CONTAINS)))

    def count(self, expected: int) -> Element:
        """Wait until exactly ``expected`` nodes match."""
        if not 0 <= expected <= 1000:
            raise ValueError("expected count must be in 0..1000")
        description = f"{self.selector.render()} count == {expected}"
        element = Element(self.device, self.selector)
        self._device_wait(description, wait_count=pb.WaitCount(selector=self.selector._proto, expected=expected))
        return element

    def _device_wait(self, description: str, **op) -> None:
        (name,) = op
        selectors = _proto.command_selectors(op)
        condition = op["wait_state"].condition if name == "wait_state" else None
        if self._stable_ms:
            predicate = op[name]
            op = {"wait_stable": pb.WaitStable(stable_for_ms=self._stable_ms, **{name.removeprefix("wait_"): predicate})}
            name = "wait_stable"
            description += f" for {self._stable_ms} ms"
        result = self.device._execute(self.timeout, fast=self.fast, **op)
        if not result.HasField("error"):
            return
        if result.error.code == pb.ERR_WAIT_TIMEOUT:
            raise WaitTimeoutError._from_result(
                result, description, self.device.serial, condition=condition, selectors=selectors
            )
        raise CommandError._from_result(result, name, self.device.serial, self.selector.render(), selectors)

    def _until(self, condition: pb.Node) -> Element:
        self._device_wait(
            f"{self.selector.render()} to satisfy {_proto.describe_node(condition)}",
            wait_state=pb.WaitState(selector=self.selector._proto, condition=condition),
        )
        return Element(self.device, self.selector)
