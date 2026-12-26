"""Input: taps, text, gestures, keys, system panels, the display and the permission dialog."""

from __future__ import annotations

import math
import time
from collections.abc import Callable

from tap_e2e import (  # pyright: ignore[reportMissingImports]
    Direction,
    DisplayRotation,
    LocationAccuracy,
    Orientation,
    OutsideTouch,
    PermissionChoice,
    ScrollResult,
    StandardAction,
)

from ..output import json_text
from ..step_capture import sending
from ..targets import UsageError, format_duration, parse_key
from .common import DEFAULT_WAIT, EXIT_USAGE, AgentError, _integer, command_timeout
from .screen import Screen

PANELS = ("notifications", "quick-settings")
"""The system panels `panel` opens."""
ROTATIONS = ("portrait", "landscape", "natural", "left", "upside-down", "right", "auto")
"""What `rotate` takes: a geometry, an exact rotation, or `auto` (back to the sensor)."""
SCREEN_ACTIONS = ("on", "off", "unlock")
"""What `screen` does: report, wake, sleep, or wake and dismiss a keyguard without a PIN."""
PERMISSION_CHOICES = tuple(choice.name.lower().replace("_", "-") for choice in PermissionChoice)
"""The permission-dialog buttons `permission` can press."""
PINCHES = ("open", "close")
# What a scroll or fling says about the content left, by ScrollResult.can_scroll_more.
SCROLL_ENDS = {True: "more to scroll", False: "at the end", None: "end unknown"}
STANDARD_ACTIONS = tuple(action.name.lower().replace("_", "-") for action in StandardAction)
ACCURACIES = tuple(accuracy.name.lower() for accuracy in LocationAccuracy)
KEYBOARD_ACTIONS = ("hide",)
"""What `keyboard` does: report whether a soft keyboard shows, or hide it."""
KEYBOARD_GONE_SECONDS = 2.0
"""How long `keyboard hide` waits for the keyboard's window to go (it animates out for ~0.3 s)."""


class Input(Screen):
    def _act(self, device_serial: str | None, target: str, verb: str, action: Callable, settle: bool) -> str:
        def step() -> str:
            device = self._device(device_serial)
            element, described = self._element(device, target)
            before = self._before_input(device, settle)
            with sending(), self._input(before):
                result = action(element)
            text = f"{verb} {described}"
            if isinstance(result, ScrollResult):
                text += f"; {SCROLL_ENDS[result.can_scroll_more]}"
            return f"{text}\n{self._after_input(device, before)}" if settle else text

        return self._run(step)

    def tap(
        self, target: str, device: str | None = None, long: bool = False, settle: bool = False, double: bool = False,
        *, count: int = 1, interval: float = 0.1, duration: float | None = None, timeout: float | None = None,
        outside_panel: bool = False, allow_reach_below: bool = False,
    ) -> str:
        """Tap once or ``count`` times, double-tap, hold for ``duration`` seconds, or tap outside
        the panel (dialog, menu, drawer, sheet) the target is in.
        ``interval`` is the release-to-press gap in seconds for counted taps.
        """
        if isinstance(count, bool) or not isinstance(count, int) or not 1 <= count <= 100:
            raise AgentError("count must be an integer in 1..100", EXIT_USAGE)
        if isinstance(interval, bool) or not math.isfinite(interval) or not 0.04 <= interval <= 1:
            raise AgentError("interval must be in 0.04..1 seconds", EXIT_USAGE)
        if count * 50 + (count - 1) * round(interval * 1000) > 30_000:
            raise AgentError("the tap sequence must not exceed 30 seconds", EXIT_USAGE)
        timeout = command_timeout(timeout)
        if duration is not None:
            if isinstance(duration, bool) or not math.isfinite(duration) or not 0.001 <= duration <= 30:
                raise AgentError("duration must be in 0.001..30 seconds", EXIT_USAGE)
            long = True
        if long and double:
            raise AgentError("tap is either long or double, not both", EXIT_USAGE)
        if allow_reach_below and not outside_panel:
            raise AgentError("allow_reach_below needs outside_panel", EXIT_USAGE)
        if outside_panel:
            if long or double or count != 1 or interval != 0.1:
                raise AgentError("outside_panel is a single tap: it cannot be combined with long, double, duration, count or interval", EXIT_USAGE)
            touched: list[OutsideTouch] = []
            text = self._act(device, target, "tapped outside the panel of", lambda e: touched.append(e.tap_outside_panel(timeout, allow_reach_below=allow_reach_below)), settle)
            where = f" at ({touched[0].x}, {touched[0].y}): {touched[0].panel}" if touched else ""
            first, _, rest = text.partition("\n")
            return f"{first}{where}" + (f"\n{rest}" if rest else "")
        if (long or double) and (count != 1 or interval != 0.1):
            raise AgentError("count/interval cannot be combined with long, duration or double", EXIT_USAGE)
        if long:
            return self._act(device, target, "long-tapped", lambda e: e.long_tap(timeout, duration=duration), settle)
        if double:
            return self._act(device, target, "double-tapped", lambda e: e.double_tap(timeout), settle)
        return self._act(device, target, "tapped" if count == 1 else f"tapped {count} times", lambda e: e.tap(timeout, count=count, interval=interval), settle)

    def fill(
        self, target: str, text: str, device: str | None = None, settle: bool = False, sensitive: bool = False, *, timeout: float | None = None
    ) -> str:
        """Replaces the node's text (accessibility SET_TEXT, no key events). ``sensitive``: the
        daemon logs the call without the text, so ``history`` never shows it."""
        timeout = command_timeout(timeout)
        return self._act(device, target, "filled", lambda e: e.set_text(text, timeout, sensitive=sensitive), settle)

    def clear(self, target: str, device: str | None = None, settle: bool = False, *, timeout: float | None = None) -> str:
        timeout = command_timeout(timeout)
        return self._act(device, target, "cleared", lambda e: e.clear_text(timeout), settle)

    def type(self, text: str, device: str | None = None, settle: bool = False, sensitive: bool = False, *, target: str | None = None, await_focus: bool = True, timeout: float | None = None, focus_timeout: float | None = None) -> str:
        """SDK tap/focus-wait/type: timeout is per input; focus_timeout bounds its separate wait."""
        timeout = command_timeout(timeout)
        focus_timeout = command_timeout(focus_timeout)
        if focus_timeout is not None and (target is None or not await_focus):
            raise AgentError("focus_timeout requires a target with await_focus", EXIT_USAGE)
        if not await_focus and target is None:
            raise AgentError("await_focus is only configurable with a target", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            before = self._before_input(d, settle)
            if target is None:
                with sending(), self._input(before):
                    d.type_text(text, timeout, sensitive=sensitive)
            else:
                element, _ = self._element(d, target)
                with sending(compound=True), self._input(before):  # tap, focus wait, then type
                    element.type_text(text, timeout, await_focus=await_focus, focus_timeout=focus_timeout, sensitive=sensitive)
            return f"typed {len(text)} characters\n{self._after_input(d, before)}" if settle else f"typed {len(text)} characters"

        return self._run(step)

    def submit(self, target: str, device: str | None = None, settle: bool = False, *, timeout: float | None = None) -> str:
        """Runs a focused text field's keyboard action (Search, Go, Send, Done, ...) as the
        keyboard's action key does. API 30+."""
        timeout = command_timeout(timeout)
        return self._act(device, target, "submitted", lambda e: e.ime_action(timeout), settle)

    def action(
        self, target: str, name: str | None = None, device: str | None = None, custom: bool = False, settle: bool = False, *,
        timeout: float | None = None, as_json: bool = False,
    ) -> str:
        """Without ``name``: lists the accessibility actions the node offers (and its range;
        ``as_json``: ``actions``, ``custom_actions`` and ``range``). With one: performs that
        standard action (expand, collapse, dismiss, scroll-forward, ...), or with ``custom`` the
        custom action labelled ``name``, as a screen reader does (no touch)."""
        timeout = command_timeout(timeout)
        if as_json and name is not None:
            raise AgentError("--json goes with the list (no action name)", EXIT_USAGE)
        if name is None:
            if custom:
                raise AgentError("action --custom needs the action's label", EXIT_USAGE)

            def listing() -> str:
                d = self._device(device)
                element, described = self._element(d, target)
                snapshot = element.snapshot(timeout)
                if as_json:
                    return json_text({
                        "actions": [a.name.lower().replace("_", "-") for a in snapshot.actions],
                        "custom_actions": list(snapshot.custom_actions),
                        "range": snapshot.range,
                    })
                offered = [a.name.lower().replace("_", "-") for a in snapshot.actions] + [repr(c) for c in snapshot.custom_actions]
                text = f"{described} offers: {', '.join(offered) if offered else 'no actions Tap can perform'}"
                if snapshot.range is not None:
                    r = snapshot.range
                    text += f"\nrange {r.min:g}..{r.max:g}, now {r.current:g} ({r.type.name.lower()})"
                return text

            return self._run(listing)
        if custom:
            return self._act(device, target, f"performed {name!r} on", lambda e: e.perform_custom_action(name, timeout), settle)
        key = name.strip().upper().replace("-", "_")
        if key not in StandardAction.__members__:
            raise AgentError(f"action takes {', '.join(STANDARD_ACTIONS)} (or --custom LABEL), not {name!r}", EXIT_USAGE)
        standard = StandardAction[key]
        return self._act(device, target, f"performed {name.strip().lower()} on", lambda e: e.perform_action(standard, timeout), settle)

    def progress(self, target: str, value: float, device: str | None = None, settle: bool = False, *, timeout: float | None = None) -> str:
        """Sets a slider (SeekBar, Slider, RatingBar) to ``value`` in its own units, exactly."""
        timeout = command_timeout(timeout)
        return self._act(device, target, f"set progress {value:g} on", lambda e: e.set_progress(value, timeout), settle)

    def scroll(self, target: str, direction: str, device: str | None = None, settle: bool = False, *, percent: int = 80, timeout: float | None = None) -> str:
        """One bounded SDK scroll towards ``direction``'s content (``down`` reveals what is below:
        the finger moves up), and whether there is more in that direction, as far as the node said."""
        resolved = _direction(direction)
        _integer(percent, "percent", 1, 100)
        timeout = command_timeout(timeout)
        return self._act(device, target, f"scrolled {_content(resolved)}", lambda e: e.scroll(resolved, percent, timeout), settle)

    def scroll_until(self, target: str, destination: str, direction: str = "down", device: str | None = None, settle: bool = False, *, max_scrolls: int = 20, percent: int = 80, timeout: float | None = None) -> str:
        """Use the bounded SDK container/descendant loop, never transport-level mutation replay.
        ``settle`` adds what changed on the screen since it was last printed."""
        resolved = _direction(direction)
        _integer(max_scrolls, "max_scrolls", 1, 1000)
        _integer(percent, "percent", 1, 100)
        timeout = command_timeout(timeout)
        def step() -> str:
            d = self._device(device)
            container, described = self._element(d, target)
            wanted, destination_description = self._element(d, destination, slot="destination")
            if container.selector._has_pick:
                raise UsageError("scroll-until needs a container that is not picked by first/index (a ref can be, when nothing else tells "
                                 "the node apart): select it by what it is or contains, or use scroll")
            with sending(compound=True):
                container.scroll_until(wanted.selector, resolved, max_scrolls, percent, timeout)
            return self._with_changes(d, f"found {destination_description} inside {described}", settle,
                                      "the target was found: use snapshot, do not repeat the scroll")
        return self._run(step)

    def swipe(self, target: str, finger: str, device: str | None = None, settle: bool = False, *, percent: int = 80, timeout: float | None = None) -> str:
        """One bounded SDK swipe, the finger moving towards ``finger`` (``up``: the content follows
        the finger up, revealing what is below)."""
        resolved = _direction(finger)
        _integer(percent, "percent", 1, 100)
        timeout = command_timeout(timeout)
        return self._act(device, target, f"swiped finger {resolved.name.lower()}", lambda e: e.swipe(resolved, percent, timeout), settle)

    def fling(self, target: str, direction: str, device: str | None = None, settle: bool = False, *, timeout: float | None = None) -> str:
        """One fast swipe towards ``direction``'s content edge, reported as for scroll once the node
        stops reporting movement (at most 5 s)."""
        resolved = _direction(direction)
        timeout = command_timeout(timeout)
        return self._act(device, target, f"flung {_content(resolved)}", lambda e: e.fling(resolved, timeout), settle)

    def drag(self, target: str, destination: str, device: str | None = None, settle: bool = False, *, timeout: float | None = None) -> str:
        """Long-press target, move to destination and drop once; never replay after uncertainty."""
        timeout = command_timeout(timeout)

        def step() -> str:
            d = self._device(device)
            source, described = self._element(d, target)
            onto, onto_described = self._element(d, destination, slot="destination")
            before = self._before_input(d, settle)
            with sending(), self._input(before):
                source.drag_to(onto.selector, timeout)
            text = f"dragged {described} onto {onto_described}"
            return f"{text}\n{self._after_input(d, before)}" if settle else text

        return self._run(step)

    def pinch(self, target: str, how: str, percent: int = 80, device: str | None = None, settle: bool = False, *, timeout: float | None = None) -> str:
        """Two fingers moving apart (``open``, zoom in) or together (``close``) across ``percent`` of the node."""
        how = how.strip().lower()
        if how not in PINCHES:
            raise AgentError(f"pinch must be open or close, not {how!r}", EXIT_USAGE)
        _integer(percent, "percent", 1, 100)
        timeout = command_timeout(timeout)
        if how == "open":
            return self._act(device, target, f"pinched open {percent}%", lambda e: e.pinch_open(percent, timeout), settle)
        return self._act(device, target, f"pinched closed {percent}%", lambda e: e.pinch_close(percent, timeout), settle)

    def key(self, name: str | None = None, device: str | None = None, settle: bool = False, *, list_keys: bool = False,
            long: bool = False, duration: float | None = None, count: int = 1, interval: float | None = None) -> str:
        """Presses a key: any Android key name (back, home, enter, volume-up, media-play-pause, ...)
        or ``code:N`` for an Android key code, with ``tap``'s names for the press: ``long`` holds
        each press for the device's long-press timeout (the repeat Android reports as a long
        press); ``duration`` seconds holds it that long, repeating as a held key does (implies
        ``long``). ``count`` presses it that often, ``interval`` seconds (default 0.1) from each
        release to the next press. ``list_keys`` prints every name with its code instead, without
        a device; whether a key does anything is up to the device and the app in front."""
        modes = long or duration is not None or count != 1 or interval is not None
        if list_keys:
            if name is not None or settle or modes:
                raise AgentError("key --list takes no key, press option or --settle", EXIT_USAGE)
            return key_listing()
        if name is None:
            raise AgentError("key needs a key name or code:N (`key --list` prints the names)", EXIT_USAGE)
        if isinstance(count, bool) or not isinstance(count, int) or not 1 <= count <= 100:
            raise AgentError("--count must be in 1..100", EXIT_USAGE)
        if interval is not None and count == 1:
            raise AgentError("--interval is the gap between presses: give --count N too", EXIT_USAGE)
        if duration is not None and not 0.001 <= duration <= 30:
            raise AgentError("--duration must be in 1ms..30s", EXIT_USAGE)
        if interval is not None and not 0.04 <= interval <= 1:
            raise AgentError("--interval must be in 40ms..1s", EXIT_USAGE)
        held = duration is not None or long
        # As the server counts it: a long press at its worst case, 1.5 s.
        press = duration if duration is not None else 1.5 if long else 0.0
        if press * count + (interval or 0.1) * (count - 1) > 30:
            raise AgentError("the key sequence must not exceed 30s (a long press counts 1.5s)", EXIT_USAGE)
        done = (f"{'long-pressed' if held else 'pressed'} {name}" + (f" for {format_duration(duration)}" if duration is not None else "")
                + (f" x{count}" if count != 1 else ""))

        try:
            code = parse_key(name)
        except UsageError as error:
            raise AgentError(str(error), EXIT_USAGE) from error

        def step() -> str:
            d = self._device(device)
            gap = 0.1 if interval is None else interval
            before = self._before_input(d, settle)
            with sending():
                if held:
                    d.long_press_key(code, duration=duration, count=count, interval=gap)
                else:
                    d.press_key(code, count=count, interval=gap)
            return f"{done}\n{self._after_input(d, before)}" if settle else done

        return self._run(step)

    def panel(self, name: str, device: str | None = None, settle: bool = False) -> str:
        """Opens the notification shade (``notifications``) or ``quick-settings``; ``key back``
        closes it. Its nodes belong to ``com.android.systemui``."""
        panel = name.strip().lower().replace("_", "-")
        if panel not in PANELS:
            raise AgentError(f"panel must be {' or '.join(PANELS)}, not {name!r}", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            before = self._before_input(d, settle)
            with sending():
                if panel == "quick-settings":
                    d.open_quick_settings()
                else:
                    d.open_notifications()
            return f"opened {panel}\n{self._after_input(d, before)}" if settle else f"opened {panel}"

        return self._run(step)

    def rotate(self, how: str, device: str | None = None, settle: bool = False) -> str:
        """Rotates the display (``portrait``/``landscape`` geometry or an exact ``natural``/``left``/
        ``upside-down``/``right``) and keeps it there, or hands it back to the sensor (``auto``).
        Reports where the display is afterwards: the app may pin its own orientation."""
        how = how.strip().lower().replace("_", "-")
        if how not in ROTATIONS:
            raise AgentError(f"rotate takes {', '.join(ROTATIONS)}, not {how!r}", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            with sending():
                if how == "auto":
                    d.unfreeze_rotation()
                elif how in ("portrait", "landscape"):
                    d.set_orientation(Orientation[how.upper()])
                else:
                    d.set_display_rotation(DisplayRotation[how.upper().replace("-", "_")])
            info = d.info()
            text = (
                f"rotated {how}: display {info.orientation.name.lower()}, "
                f"{info.display_rotation.name.lower().replace('_', '-')} ({info.display_width}x{info.display_height})"
            )
            return f"{text}\n{self._settled_after_input(d)}" if settle else text

        return self._run(step)

    def screen(self, action: str | None = None, device: str | None = None, settle: bool = False, *, as_json: bool = False) -> str:
        """Without ``action``: reports whether the screen is on and the keyguard showing
        (``as_json``: ``screen_on``, ``keyguard_locked``, ``keyguard_secure``). ``on``
        wakes it, ``off`` turns it off, ``unlock`` wakes it and dismisses a keyguard without a
        PIN, pattern or password (a secure one is refused, never unlocked); each then reports
        the state read back."""
        action = _device_action("screen", action, SCREEN_ACTIONS, settle, as_json)

        def step() -> str:
            d = self._device(device)
            if action in ("on", "unlock"):
                with sending():
                    d.wake()
            if action == "off":
                with sending():
                    d.sleep()
            if action == "unlock":
                with sending():
                    d.dismiss_keyguard()
            info = d.info()
            if as_json:
                return json_text({"screen_on": info.screen_on, "keyguard_locked": info.keyguard_locked, "keyguard_secure": info.keyguard_secure})
            keyguard = "not showing"
            if info.keyguard_locked:
                keyguard = "showing (secure: needs the PIN, pattern or password)" if info.keyguard_secure else "showing"
            text = f"screen {'on' if info.screen_on else 'off'}, keyguard {keyguard}"
            return f"{text}\n{self._settled_after_input(d)}" if settle else text

        return self._run(step)

    def keyboard(self, action: str | None = None, device: str | None = None, settle: bool = False, *, as_json: bool = False) -> str:
        """Without ``action``: reports whether a soft keyboard is on screen (``as_json``:
        ``{"shown": bool}``). ``hide`` hides it
        (one Back key, sent only when a keyboard shows) and reports the state read back once the
        keyboard's window has gone, waiting up to ``KEYBOARD_GONE_SECONDS``: right after the key
        it is still on screen while it animates out, and a second hide would send Back to the app."""
        action = _device_action("keyboard", action, KEYBOARD_ACTIONS, settle, as_json)

        def step() -> str:
            d = self._device(device)
            before = self._before_input(d, settle)
            if action == "hide":
                with sending():
                    d.hide_keyboard()
                deadline = time.monotonic() + KEYBOARD_GONE_SECONDS
                while d.keyboard_shown():
                    if time.monotonic() >= deadline:
                        text = (f"keyboard still shown {format_duration(KEYBOARD_GONE_SECONDS)} after Back; "
                                "read it again (keyboard) before hiding again, which would send Back to the app")
                        return f"{text}\n{self._after_input(d, before)}" if settle else text
                    time.sleep(0.1)
                text = "keyboard hidden"
            elif as_json:
                return json_text({"shown": d.keyboard_shown()})
            else:
                text = f"keyboard {'shown' if d.keyboard_shown() else 'hidden'}"
            return f"{text}\n{self._after_input(d, before)}" if settle else text

        return self._run(step)

    def permission(
        self,
        choice: str | None = None,
        device: str | None = None,
        timeout: float = DEFAULT_WAIT,
        settle: bool = False,
        accuracy: str | None = None,
        *, as_json: bool = False,
    ) -> str:
        """Without ``choice``: waits for a runtime-permission dialog and lists the buttons it
        offers (``as_json``: ``package_name``, ``choices`` and ``accuracies``). With one (``allow``, ``allow-foreground-only``, ``deny``, ...): presses it, after
        picking ``accuracy`` (precise or approximate) on a location dialog that offers it."""
        command_timeout(timeout)
        if as_json and choice is not None:
            raise AgentError("--json goes with the list, not a choice to press", EXIT_USAGE)
        chosen = None
        if choice is not None:
            name = choice.strip().upper().replace("-", "_")
            if name not in PermissionChoice.__members__:
                raise AgentError(f"permission takes {', '.join(PERMISSION_CHOICES)}, not {choice!r}", EXIT_USAGE)
            chosen = PermissionChoice[name]
        picked = None
        if accuracy is not None:
            if chosen is None:
                raise AgentError("permission --accuracy needs a choice to press", EXIT_USAGE)
            if accuracy.strip().upper() not in LocationAccuracy.__members__:
                raise AgentError(f"accuracy must be {' or '.join(ACCURACIES)}, not {accuracy!r}", EXIT_USAGE)
            picked = LocationAccuracy[accuracy.strip().upper()]

        def step() -> str:
            d = self._device(device)
            if chosen is None:
                prompt = d.await_permission_prompt(timeout)
                if as_json:
                    return json_text({
                        "package_name": prompt.package_name,
                        "choices": [c.name.lower().replace("_", "-") for c in prompt.choices],
                        "accuracies": [a.name.lower() for a in prompt.accuracies],
                    })
                offered = ", ".join(c.name.lower().replace("_", "-") for c in prompt.choices)
                text = f"permission dialog ({prompt.package_name}) offers: {offered}"
                if prompt.accuracies:
                    text += f"; accuracy: {', '.join(a.name.lower() for a in prompt.accuracies)}"
                return text
            before = self._before_input(d, settle)
            with sending():
                d.choose_permission(chosen, picked, timeout=timeout)
            text = f"pressed {choice}" + (f" ({picked.name.lower()})" if picked else "")
            return f"{text}\n{self._after_input(d, before)}" if settle else text

        return self._run(step)


def _device_action(command: str, action: str | None, actions: tuple[str, ...], settle: bool, as_json: bool = False) -> str | None:
    """The normalized action, None for a read; ``settle`` only goes with an action, ``as_json``
    only with a read."""
    if action is None or not action.strip():
        if settle:
            raise AgentError(f"--settle goes with a {command} action ({', '.join(actions)}), not a read", EXIT_USAGE)
        return None
    action = action.strip().lower()
    if action not in actions:
        raise AgentError(f"{command} takes {' or '.join(actions)}, or nothing to read, not {action!r}", EXIT_USAGE)
    if as_json:
        raise AgentError(f"--json goes with a read, not {command} {action}", EXIT_USAGE)
    return action


def key_listing() -> str:
    """Every key name with its code, by code; an alias says what it stands for."""
    from ..targets import CODES, KEY_ALIASES
    by_code: dict[int, str] = {}
    for key, code in CODES.items():
        by_code.setdefault(code, key)
    rows = [f"{key}  {code}" for key, code in sorted(CODES.items(), key=lambda kv: (kv[1], kv[0]))]
    rows += [f"{alias}  {code}  (= {by_code.get(code, code)})" for alias, code in KEY_ALIASES.items()]
    return "\n".join(rows)


def _direction(name: str) -> Direction:
    try:
        return Direction[name.strip().upper()]
    except KeyError:
        raise AgentError(f"direction must be up, down, left or right, not {name!r}", EXIT_USAGE) from None


_OPPOSITE = {Direction.UP: Direction.DOWN, Direction.DOWN: Direction.UP, Direction.LEFT: Direction.RIGHT, Direction.RIGHT: Direction.LEFT}


def _content(direction: Direction) -> str:
    """A content direction and the finger movement that produces it: ``down (finger up)``."""
    return f"{direction.name.lower()} (finger {_OPPOSITE[direction].name.lower()})"
