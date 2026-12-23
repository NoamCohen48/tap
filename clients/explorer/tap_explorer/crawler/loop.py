"""The crawler's choices: what to try next, and how to get to a screen that is not finished.

It tries each control once per screen, not per state of it, and of rows built alike only as many as
bring something new. It knows nothing of the device: `Phone` is the emulator, or an app in memory.
"""

from __future__ import annotations

import time
from collections import Counter, deque
from collections.abc import Callable
from dataclasses import dataclass, field
from typing import Protocol

from tap_e2e import Selector, TapError
from tap_e2e.proto import app_map_pb2 as app_map

from .controls import Control, Field, Unopened, View
from .rules import Rules

BACK = "Back"
CHOICES = ("choices", "")
SCROLLS_PER_VISIT = 6
SCROLLS_PER_SCREEN = 18
OLD_NEWS = 2
"""Rows built alike are left after this many that brought nothing new, and so are the choices of a
dialog."""
FILLS = 3
"""How often a field that is empty again is filled."""
PAGES = 10
"""How often "next" is pressed on one screen while it turns pages that have the same controls."""
NUMBERS_TRIED = 6
"""So many numbers of a calendar or a clock are pressed in all: each may open another dialog that
has them again."""
MENU = 2
"""A control that led to one and the same screen from this many others is the app's menu."""
COVERED = 3
"""After this many refusals a control that something else covers is left alone."""
LOST = 12
"""After this many inputs that only looked for something to do, the app is started again."""
FRESH_STARTS = 3
"""After this many such starts in a row the crawl ends."""


class NotSent(Exception):
    """The device refused the input before it was made; the message says why."""


class Covered(NotSent):
    """Something is over it, as an open drawer is over the buttons of its screen."""


class NotKnown(Exception):
    """Nobody knows whether the app got the input, so it is never sent again."""


@dataclass(frozen=True)
class Seen:
    """What shows now. ``screen_id`` is empty when it is not the app: then ``other_app`` is in front."""

    screen_id: str
    view: View = View()
    other_app: str = ""


@dataclass(frozen=True)
class Permission:
    """A permission the app asked for, in the words of Android's dialog, and the answer."""

    question: str
    allowed: bool


class Phone(Protocol):
    """The app under crawl. Every input either happens, or raises `NotSent` or `NotKnown`."""

    def look(self) -> Seen:
        """Waits until the screen is still, and reads it."""
        ...

    def start(self) -> None:
        """Ends the app and starts it at its first screen."""

    def back(self) -> None: ...

    def tap(self, target: Selector) -> None: ...

    def long_press(self, target: Selector) -> None: ...

    def fill(self, target: Selector, value: str, sensitive: bool) -> None: ...

    def scroll(self, target: Selector) -> bool:
        """One step down; False when that was the end."""
        ...

    def answer_permission(self, allow: bool) -> Permission | None:
        """Answers a permission dialog; None when none shows."""
        ...

    def crash(self) -> str | None:
        """The app's crash since the last call, if any."""


@dataclass
class Screen:
    """What is known of one screen of the map."""

    id: str
    controls: dict[str, Control] = field(default_factory=dict)
    tried: set[str] = field(default_factory=set)
    unopened: dict[str, tuple[str, Unopened]] = field(default_factory=dict)
    ways: dict[str, str] = field(default_factory=dict)
    """Where a control, or Back, led last time."""
    led: dict[str, set[str]] = field(default_factory=dict)
    """Everywhere it ever led: the button of a drawer may open what counts as another screen today."""
    shown_by: dict[str, str] = field(default_factory=dict)
    """The control that brought another one into sight on this screen, as the button of a drawer does."""
    page_of: dict[str, str] = field(default_factory=dict)
    """What brought the page a control is on. Settings and the pages behind its rows may be one
    screen of the map."""
    covered: dict[str, int] = field(default_factory=dict)
    old_news: dict[tuple[str, str], int] = field(default_factory=dict)
    rows_led: dict[tuple[str, str], set[str]] = field(default_factory=dict)
    """Where the rows of a kind led: screens, and other apps."""
    fills: dict[str, int] = field(default_factory=dict)
    pages: dict[str, int] = field(default_factory=dict)
    """How many pages of this screen a control turned."""
    scrolls: int = 0
    searched: bool = False
    """Scrolled to its end, or as far as the crawler goes."""
    changes: bool = False
    """Further down it is another screen of the map."""
    misses: int = 0
    lost: set[str] = field(default_factory=set)
    """Controls that were given up because they did not show again."""
    dead: set[str] = field(default_factory=set)
    """Controls whose tap did nothing."""
    confirm: str = ""
    """The "OK" of a dialog that closed it: with another choice it may do something else."""
    confirmed: set[str] = field(default_factory=set)
    """The choices that were on when it was pressed."""

    def left(self) -> list[Control]:
        """The controls still to be tried."""
        return [
            control
            for control in self.controls.values()
            if control.key not in self.tried
            and control.held is None
            and not self.pointless(control)
            and self.old_news.get(self.rows_of(control), 0) < OLD_NEWS
        ]

    def pointless(self, control: Control) -> bool:
        """The long press of an icon that a tap is for."""
        return bool(control.instead_of) and control.instead_of not in self.dead

    def choices(self) -> list[Control]:
        """What the dialog was not confirmed with yet."""
        if not self.confirm or self.old_news.get(CHOICES, 0) >= OLD_NEWS:
            return []
        return [
            control
            for control in self.controls.values()
            if control.choice
            and control.held is None
            and control.key not in self.confirmed
        ]

    def rows_of(self, control: Control) -> tuple[str, str]:
        """Rows are alike when they are built alike and on one page: the switches of a settings page
        say nothing of the rows of the page before it."""
        return control.row_kind, self.page_of.get(control.key, "")

    def spent(self, view: View) -> bool:
        """A list of choices in a dialog, of which more of the same say nothing new."""
        rows = [control for control in view.controls if control.row_kind]
        return (
            view.small
            and bool(rows)
            and all(
                row.held or self.old_news.get(self.rows_of(row), 0) >= OLD_NEWS
                for row in rows
            )
        )

    def skipped(self) -> list[list[Control]]:
        """The rows that were left because others like them brought nothing new, by kind."""
        left = {control.key for control in self.left()}
        rows: dict[tuple[str, str], list[Control]] = {}
        for control in self.controls.values():
            if not (
                control.key in self.tried
                or control.key in left
                or control.held
                or self.pointless(control)
            ):
                rows.setdefault(self.rows_of(control), []).append(control)
        return list(rows.values())

    def left_alone(self) -> list[tuple[str, Unopened]]:
        """The controls that were not opened and why, those that look the same only once."""
        return list(dict.fromkeys(self.unopened.values()))

    @property
    def finished(self) -> bool:
        return self.searched and not self.left()


@dataclass
class Result:
    """What came of a crawl."""

    screens: list[Screen]
    actions: int
    seconds: float
    ended: str
    crashes: list[str]
    failed: bool = False
    """Tap or the device stopped it, not the crawl itself."""
    permissions: list[Permission] = field(default_factory=list)
    """What the app asked for, each question and answer once."""


class Crawl:
    """One walk through an app."""

    def __init__(
        self,
        phone: Phone,
        rules: Rules,
        max_actions: int,
        max_seconds: float,
        say: Callable[[str], None] = lambda text: None,
        now: Callable[[], float] = time.monotonic,
        today: str = "",
    ) -> None:
        self.phone = phone
        self.rules = rules
        self.max_actions = max_actions
        self.max_seconds = max_seconds
        self.say = say
        self.now = now
        self.today = today
        """The day of the month: of a calendar, the day that has what the crawler made."""
        self.screens: dict[str, Screen] = {}
        self.actions = 0
        self.crashes: list[str] = []
        self.permissions: list[Permission] = []
        self.first = ""
        """The screen a fresh start shows."""
        self._seen: Seen | None = None
        """What showed after the last input, when nothing was sent since."""
        self._said: tuple[str, ...] = ()
        """The texts before the last input."""
        self._at = ""
        self._scrolled = 0
        self._bottom = False
        self._searching = 0
        self._starts = 0
        self._outside = 0
        self._gone: set[tuple[str, str]] = set()
        """The ways that were looked for on their screen and not found, since the last start."""
        self._again: set[tuple[str, str]] = set()
        """The controls pressed since then because they once led to a screen that is not finished."""
        self._above = ""
        """The screen that was scrolled, when that was the last input."""
        self._by = ""
        """The control that was the last input, with its screen; empty after any other input."""
        self._numbers: Counter[str] = Counter()
        """How many numbers of each kind were pressed."""
        self._filled: Counter[str] = Counter()
        self._led: dict[tuple[str, str], dict[str, set[str]]] = {}
        """Where the control of this key and name led, and from which screens."""
        self._shown: set[str] = set()
        self._covered: set[str] = set()
        """Controls that something was over, while the same controls show."""
        self._fresh: set[str] = set()
        """Controls the last change brought into sight; they lie on top of the others."""
        self._through: tuple[Screen, str] | None = None
        """What was pressed before a permission dialog: it leads to the screen after the dialog."""

    def run(self) -> Result:
        """Walks until nothing is left to try, or a limit. An interrupt also ends it with a result."""
        began = self.now()
        ended = ""
        failed = False
        try:
            self._start()
            while not ended:
                if self.actions >= self.max_actions:
                    ended = f"after {self.max_actions} inputs, the limit"
                elif self.now() - began >= self.max_seconds:
                    ended = f"after {self.max_seconds / 60:g} minutes, the limit"
                else:
                    ended = self._step()
        except KeyboardInterrupt:
            ended = "it was interrupted"
        except TapError as error:
            ended = f"Tap could not go on: {error}"
            failed = True
        self._report_the_rest()
        return Result(
            list(self.screens.values()),
            self.actions,
            self.now() - began,
            ended,
            self.crashes,
            failed,
            list(dict.fromkeys(self.permissions)),
        )

    def _step(self) -> str:
        """One input; returns why the crawl ends, or nothing."""
        seen = self._look()
        crash = self.phone.crash()
        if crash:
            self._crashed(crash, "")
            return self._start_again()
        if not seen.screen_id:
            self._come_back(seen)
            return ""
        screen = self._arrive(seen)
        if self._fill(screen, seen.view):
            return ""
        self._pass_over_menu(screen, seen.view)
        shown = {control.key for control in seen.view.controls}
        if shown != self._shown:
            self._fresh = shown - self._shown
            self._shown = shown
            self._covered.clear()
        now = _pressable(seen.view)
        here = [
            now[c.key]
            for c in screen.left()
            if c.key in now and c.key not in self._covered
        ]
        if here:
            # Today is pressed before another month shows. What came into sight last may be gone after
            # the next tap. A long press comes after the taps: it may start a selection, in which a
            # tap does something else.
            here.sort(
                key=lambda c: (
                    c.held_down,
                    not (c.number and c.name == self.today),
                    c.key not in self._fresh,
                )
            )
            self._try(screen, here[0])
            return ""
        choice = next((now[c.key] for c in screen.choices() if c.key in now), None)
        if choice and screen.confirm in now:
            self._confirm_with(screen, choice)
            return ""
        if self._searching > LOST:
            return self._start_again()
        hidden = [c.key for c in screen.left() if c.key not in shown]
        if any(self._show(screen, key, seen.view) for key in hidden):
            return ""
        if screen.spent(seen.view):
            screen.searched = True
        if self._scroll(screen, seen.view):
            return ""
        if not screen.searched:
            screen.searched = True
        elif screen.left() and self._bottom:
            screen.misses += 1
        if screen.misses >= 2:
            for lost in screen.left():
                self._leave_alone(
                    screen, lost, app_map.UNOPENED_REASON_FAILED, "it did not show again"
                )
                screen.lost.add(lost.key)
        return self._go_on(screen, seen.view)

    def _look(self) -> Seen:
        if self._seen is None:
            self._seen = self.phone.look()
        return self._seen

    def _arrive(self, seen: Seen) -> Screen:
        self._outside = 0
        screen = self.screens.get(seen.screen_id)
        if screen is None:
            screen = self.screens[seen.screen_id] = Screen(seen.screen_id)
            self.say(f"screen {len(self.screens)}, {self.actions} inputs")
        if not self.first:
            self.first = screen.id
        if self._through:
            before, way = self._through
            self._through = None
            if before is not screen:
                before.ways[way] = screen.id
                before.led.setdefault(way, set()).add(screen.id)
        if self._above not in {"", screen.id}:
            above = self.screens[self._above]
            above.searched = above.changes = True
        if self._at != screen.id:
            self._at = screen.id
            self._scrolled = 0
            self._bottom = False
        self._note_page(screen, seen.view)
        for key in screen.lost & _pressable(seen.view).keys():
            screen.lost.discard(key)
            screen.tried.discard(key)
            screen.unopened.pop(key, None)
        for control in seen.view.controls:
            screen.controls.setdefault(control.key, control)
            if self._numbers[control.row_kind] >= NUMBERS_TRIED:
                screen.old_news[screen.rows_of(control)] = OLD_NEWS
            if control.held:
                screen.unopened.setdefault(control.key, (control.name, control.held))
        return screen

    def _note_page(self, screen: Screen, view: View) -> None:
        """Puts the controls that show for the first time on a page: a new one, when a tap brought
        most of what shows, else that of the rows around them."""
        shown = [control.key for control in view.controls]
        new = [key for key in shown if key not in screen.controls]
        around = Counter(
            screen.page_of[control.key]
            for control in view.controls
            if control.row_kind and control.key in screen.page_of
        )
        page = around.most_common(1)[0][0] if around else ""
        if self._by and len(new) * 2 > len(shown):
            page = self._by
        for key in new:
            screen.page_of[key] = page

    def _pass_over_menu(self, screen: Screen, view: View) -> None:
        """Counts what is on every screen, as the items of a drawer, as tried where it is seen
        again. Not in a dialog, where each "OK" does something else."""
        if view.small:
            return
        for control in view.controls:
            led = self._led.get((control.key, control.name), {})
            if control.key in screen.tried or control.held or len(led) != 1:
                continue
            [(to, places)] = led.items()
            if len(places) >= MENU:
                screen.tried.add(control.key)
                if to != screen.id:
                    screen.ways[control.key] = to

    def _fill(self, screen: Screen, view: View) -> bool:
        """Types into the next empty field, when there is still something to press."""
        if screen.finished:
            return False
        often = FILLS + len(screen.confirmed)
        for item in view.fields:
            if not item.empty or screen.fills.get(item.key, 0) >= often:
                continue
            value = self.rules.value(*item.names)
            if item.selector is None or (value is None and item.password):
                reason = (
                    app_map.UNOPENED_REASON_NO_SELECTOR
                    if item.selector is None
                    else app_map.UNOPENED_REASON_NEEDS_INPUT
                )
                screen.unopened.setdefault(item.key, (item.name, Unopened(reason)))
                continue
            screen.fills[item.key] = screen.fills.get(item.key, 0) + 1
            self._filled[item.key] += 1
            try:
                self._input(
                    self.phone.fill,
                    item.selector,
                    plausible(item, self._filled[item.key])
                    if value is None
                    else value,
                    value is not None,
                )
            except NotSent as refused:
                screen.fills[item.key] = often
                screen.unopened[item.key] = (
                    item.name,
                    Unopened(app_map.UNOPENED_REASON_FAILED, str(refused)),
                )
            except NotKnown:
                self._start()
            return True
        return False

    def _try(self, screen: Screen, control: Control) -> None:
        """Taps a control for the first time, and learns where it leads."""
        screen.tried.add(control.key)
        self._searching = self._starts = 0
        screen.misses = 0
        if control.number:
            self._numbers[control.row_kind] += 1
        known = set(self.screens)
        controls = set(screen.controls)
        before = self._look().view
        try:
            to = self._tap(screen, control, first=True)
        except Covered as refused:
            screen.tried.discard(control.key)
            under = {control.key}
            if self._fresh & self._shown:
                under |= self._shown - self._fresh
            self._covered |= under
            for other in [c for c in screen.left() if c.key in under]:
                screen.covered[other.key] = screen.covered.get(other.key, 0) + 1
                if screen.covered[other.key] >= COVERED:
                    failed = app_map.UNOPENED_REASON_FAILED
                    self._leave_alone(screen, other, failed, str(refused))
            return
        if to == screen.id and self._turned(control):
            screen.pages[control.key] = screen.pages.get(control.key, 0) + 1
            if screen.pages[control.key] < PAGES:
                screen.tried.discard(control.key)
            return
        if to == screen.id and _same(before, self._look().view):
            screen.dead.add(control.key)
        if control.confirms and before.small and to and to != screen.id:
            screen.confirm = control.key
            screen.confirmed |= {c.key for c in before.controls if c.chosen}
        if to == screen.id:
            shown = [c.key for c in self._look().view.controls]
            new = set(shown) - controls
            after = self._look().view
            news = len(new) * 2 > len(shown) or _unfolded(control, before, after)
            if not news and _at_the_edge(control, before) and _same(before, after):
                # What it unfolded may be further down.
                return
        else:
            news = to is not None and to not in known
        if control.row_kind:
            rows = screen.rows_of(control)
            led = screen.rows_led.setdefault(rows, set())
            place = to or self._look().other_app
            if place not in {"", screen.id, *led} and not before.small:
                # Rows that lead to different places are a menu, also when the places are known.
                led.add(place)
                news = True
            count = screen.old_news.get(rows, 0)
            screen.old_news[rows] = 0 if news else count + 1

    def _confirm_with(self, screen: Screen, choice: Control) -> None:
        """Chooses something else in a dialog, and presses the "OK" that closed it again."""
        self._searching = self._starts = 0
        screen.misses = 0
        screen.confirmed.add(choice.key)
        news = False
        if self._tap(screen, choice) == screen.id:
            confirm = _pressable(self._look().view).get(screen.confirm)
            to = self._tap(screen, confirm) if confirm else None
            if to and to != screen.id:
                known = self.screens[to].controls if to in self.screens else {}
                shown = self._look().view.controls
                news = any(c.key not in known for c in shown)
        screen.old_news[CHOICES] = 0 if news else screen.old_news.get(CHOICES, 0) + 1

    def _tap(self, screen: Screen, control: Control, first: bool = False) -> str | None:
        """Where the tap led; None when it is not a screen of the app, or not known. Only the
        first tap says whether the control opens; a later one is a way that did not work again."""
        assert control.selector is not None
        problem = ""
        try:
            press = self.phone.long_press if control.held_down else self.phone.tap
            self._input(press, control.selector)
        except Covered as refused:
            if first:
                raise
            problem = str(refused)
        except NotSent as refused:
            problem = str(refused)
        except NotKnown:
            problem = "it is not known whether the app got the tap"
            self._start()
        if not problem:
            to = self._learn(screen, control.key)
            crash = self.phone.crash()
            if not crash:
                return to
            problem = f"the app crashed: {crash}"
            self._crashed(crash, control.name)
            self._start()
        screen.ways.pop(control.key, None)
        if first:
            failed = app_map.UNOPENED_REASON_FAILED
            self._leave_alone(screen, control, failed, problem)
        return None

    def _learn(self, screen: Screen, way: str) -> str | None:
        """Notes where an input led."""
        to = self._look().screen_id
        self._through = None if to else (screen, way)
        if way != BACK:
            self._by = f"{screen.id} {way}"
        if to and to != screen.id:
            screen.ways[way] = to
            screen.led.setdefault(way, set()).add(to)
            if way in screen.controls:
                name = (way, screen.controls[way].name)
                self._led.setdefault(name, {}).setdefault(to, set()).add(screen.id)
        elif not (to and way in screen.controls and self._turned(screen.controls[way])):
            screen.ways.pop(way, None)
        if to == screen.id and way != BACK:
            for control in self._look().view.controls:
                if control.key not in self._shown:
                    screen.shown_by.setdefault(control.key, way)
        return to or None

    def _turned(self, control: Control) -> bool:
        """The tap showed the same controls with other words: the next page of an introduction,
        and not yet where the control leads in the end."""
        return control.turns_page and self._look().view.says != self._said

    def _scroll(self, screen: Screen, view: View) -> bool:
        """Scrolls on for more controls."""
        if screen.finished:
            return False
        if screen.changes or screen.scrolls >= SCROLLS_PER_SCREEN:
            self._bottom = True
        if not self._down(view):
            return False
        screen.scrolls += 1
        return True

    def _down(self, view: View) -> bool:
        """One step down, unless this visit saw the end."""
        if (
            view.scrollable is None
            or self._bottom
            or self._scrolled >= SCROLLS_PER_VISIT
        ):
            self._bottom = True
            return False
        self._scrolled += 1
        try:
            self._bottom = not self._input(self.phone.scroll, view.scrollable)
            self._above = self._at
        except NotSent:
            self._bottom = True
        except NotKnown:
            self._start()
        return True

    def _go_on(self, screen: Screen, view: View) -> str:
        """One input towards the nearest screen that is not finished."""
        shown = _pressable(view)
        unfinished = {s.id for s in self.screens.values() if not s.finished}
        if not unfinished:
            return "nothing is left to try"
        self._searching += 1
        if screen.id in unfinished:
            # Only a new visit begins at its top again.
            return self._start_again()
        while (way := self._any_way(screen, unfinished)) not in {*shown, BACK, None}:
            if self._show(screen, way, view) or self._down(view):
                return ""
            # Not here now, as after a change of the app's language. Without this, two screens
            # would lead to each other again and again.
            self._gone.add((screen.id, way))
        if way in shown:
            self._tap(screen, shown[way])
            return ""
        if way == BACK or (way is None and BACK not in screen.tried):
            screen.tried.add(BACK)
            self._back(screen)
            return ""
        return self._start_again()

    def _show(self, screen: Screen, key: str, view: View) -> bool:
        """Presses again what brought a control into sight. That may itself be behind another one."""
        shown = _pressable(view)
        chain = [key]
        while (opener := screen.shown_by.get(chain[-1])) not in {*chain, None}:
            if opener in shown:
                self._searching += 1
                to = self._tap(screen, shown[opener])
                now = set()
                if to == screen.id:
                    now = {control.key for control in self._look().view.controls}
                if chain[-1] not in now:
                    # The app moved on, and it leads elsewhere now.
                    for other, by in list(screen.shown_by.items()):
                        if by == opener and other not in now:
                            del screen.shown_by[other]
                return True
            chain.append(opener)
        return False

    def _any_way(self, start: Screen, targets: set[str]) -> str | None:
        """What to press to get to one of the targets: by the ways that worked last time, else by one
        that ever did. The latter once per start, because nothing says that it will."""
        way = self._way(start, targets, self._ways)
        if way is None:
            way = self._way(start, targets, self._ways_ever)
            if way is not None:
                self._again.add((start.id, way))
        return way

    def _way(
        self,
        start: Screen,
        targets: set[str],
        ways: Callable[[Screen], list[tuple[str, str]]],
    ) -> str | None:
        """The first thing to press on the shortest way to one of the targets."""
        queue = deque((to, way) for way, to in ways(start))
        been = {start.id}
        while queue:
            at, first = queue.popleft()
            if at in targets:
                return first
            if at in been or at not in self.screens:
                continue
            been.add(at)
            queue.extend((to, first) for _, to in ways(self.screens[at]))
        return None

    def _ways(self, screen: Screen) -> list[tuple[str, str]]:
        return [w for w in screen.ways.items() if (screen.id, w[0]) not in self._gone]

    def _ways_ever(self, screen: Screen) -> list[tuple[str, str]]:
        return [
            (way, to)
            for way, places in screen.led.items()
            if (screen.id, way) not in self._gone | self._again
            for to in sorted(places)
        ]

    def _back(self, screen: Screen) -> None:
        try:
            self._input(self.phone.back)
        except NotSent:
            return
        except NotKnown:
            self._start()
            return
        if self._learn(screen, BACK) is None:
            # Back left the app; pressing it once more would not bring it to the front.
            self._start()

    def _start_again(self) -> str:
        self._starts += 1
        self._searching = 0
        if self._starts > FRESH_STARTS:
            return "the screens that are left cannot be reached again"
        self._start()
        return ""

    def _start(self) -> None:
        self._at = ""
        self._through = None
        self._outside = 0
        self._gone.clear()
        self._again.clear()
        self._covered.clear()
        self._input(self.phone.start)

    def _come_back(self, seen: Seen) -> None:
        """Another app, a system screen or a permission dialog is in front."""
        permission = self.phone.answer_permission(self.rules.allow_permissions)
        if permission:
            self.permissions.append(permission)
            self.actions += 1
            self._seen = None
            return
        self._through = None
        self._outside += 1
        if self._outside > 2:
            self._start()
            return
        try:
            self._input(self.phone.back)
        except NotSent:
            pass
        except NotKnown:
            self._start()

    def _crashed(self, crash: str, control: str) -> None:
        self.crashes.append(f"{control}: {crash}" if control else crash)
        self.say(f"the app crashed: {crash}")

    def _input(self, make, *values):
        self.actions += 1
        self._said = self._seen.view.says if self._seen else ()
        self._by = self._above = ""
        self._seen = None
        return make(*values)

    def _leave_alone(
        self,
        screen: Screen,
        control: Control,
        reason: app_map.UnopenedReason,
        detail: str,
    ) -> None:
        screen.tried.add(control.key)
        screen.unopened[control.key] = (control.name, Unopened(reason, detail))

    def _report_the_rest(self) -> None:
        for screen in self.screens.values():
            for control in screen.left():
                screen.unopened[control.key] = (
                    control.name,
                    Unopened(app_map.UNOPENED_REASON_NOT_REACHED),
                )
            for first, *more in screen.skipped():
                screen.unopened[first.key] = (
                    first.name,
                    Unopened(
                        app_map.UNOPENED_REASON_ALIKE,
                        f"{len(more)} more" if more else "",
                    ),
                )


def _same(before: View, after: View) -> bool:
    """Nothing came of an input."""
    return before.says == after.says and before.controls == after.controls


def _unfolded(control: Control, before: View, after: View) -> bool:
    """A row that showed others under itself, as a heading of a settings page does. What is above it
    keeps its name; its key may change, when what unfolded looks like it."""
    keys = [c.key for c in before.controls]
    if control.key not in keys:
        return False
    down_to_it = slice(keys.index(control.key) + 1)
    above = [c.name for c in before.controls[down_to_it]]
    return above == [c.name for c in after.controls[down_to_it]] and any(
        c.key not in keys for c in after.controls
    )


def _at_the_edge(control: Control, view: View) -> bool:
    """The last of its kind that shows on a page that goes on."""
    rows = [c.key for c in view.controls if c.row_kind == control.row_kind]
    return view.scrollable is not None and rows[-1:] == [control.key]


def _pressable(view: View) -> dict[str, Control]:
    """What may be pressed as it shows now. The button that said "Save" on an earlier visit may say
    "Delete" on this one."""
    return {control.key: control for control in view.controls if control.held is None}


_VALUES = (
    (("email", "e-mail", "mail"), "tap@example.com"),
    (("phone", "mobile", "tel"), "5550100"),
    (("url", "website", "link", "http"), "https://example.com"),
    (("date", "birthday"), "2026-01-15"),
    (("time",), "10:30"),
    (
        ("amount", "price", "number", "count", "quantity", "age", "zip", "code", "year"),
        "12",
    ),
)


def plausible(item: Field, time: int = 1) -> str:
    """A value an app may accept in a field, by its names. An app may refuse a name it has already."""
    names = " ".join(item.names).casefold()
    return next(
        (value for words, value in _VALUES if any(word in names for word in words)),
        "Tap test" if time == 1 else f"Tap test {time}",
    )
