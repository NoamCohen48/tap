"""What a crawler can do on the screen it sees: the controls, fields and lists of the front window."""

from __future__ import annotations

import re
from collections import Counter
from collections.abc import Iterator, Sequence
from dataclasses import dataclass, replace

from tap_e2e import NodeFlag, ScreenNode, Selector, WindowKind
from tap_e2e.proto import app_map_pb2 as app_map

from .rules import Rules
from .words import (
    cancel_words,
    confirm_words,
    harm,
    language_names,
    next_words,
    own_language_names,
    sign_in_words,
)

MAX_NAME = 80
MIN_WINDOW_SHARE = 0.04
"""A smaller window is a tooltip or a toast; the server's maps leave it out too."""
FULL_WINDOW_SHARE = 0.9
NUMBERS = 7
"""With this many numbers among controls built alike, they are the days of a calendar, the hours of a
clock, sizes in percent or the like, and one stands for the others."""
SHORT_LIST = 6
"""A list on a whole screen with at most this many rows, all of them in sight, is a menu."""
LANGUAGES = 3
"""With this many languages among controls built alike, the others are languages too."""

_LISTS = ("RecyclerView", "ListView", "GridView")
_PAGES = ("ScrollView", "ViewPager")
_DIGITS = re.compile(r"\d+")
_NUMBER = re.compile(r"\d+\s*%?")


@dataclass(frozen=True)
class Unopened:
    """Why something was left alone."""

    reason: app_map.UnopenedReason
    detail: str = ""


@dataclass(frozen=True)
class Control:
    """Something to tap. ``key`` is the same control when the screen is seen again."""

    key: str
    name: str
    selector: Selector | None
    held: Unopened | None = None
    row_kind: str = ""
    """The same for every row of one list that is built alike, and for the numbers of a calendar;
    empty outside lists, and for the items of a menu, which each do something else."""
    number: bool = False
    """One of many numbers that are built alike."""
    turns_page: bool = False
    """It says "next": pages with the same controls may follow each other behind it."""
    choice: bool = False
    """It is on or off, as the options of a dialog are."""
    chosen: bool = False
    confirms: bool = False
    """It says "OK" or the like and nothing else."""
    held_down: bool = False
    """Pressed long. The tap on the same thing is a control of its own."""
    instead_of: str = ""
    """The key of a tap that has to do nothing before this long press is worth a try: the long
    press of an icon only shows its name, unless a tap on it does nothing."""


@dataclass(frozen=True)
class Field:
    """Something to type into."""

    key: str
    name: str
    selector: Selector | None
    empty: bool
    password: bool
    names: tuple[str, ...]


@dataclass(frozen=True)
class View:
    """The front window of the app."""

    controls: tuple[Control, ...] = ()
    fields: tuple[Field, ...] = ()
    scrollable: Selector | None = None
    """The largest part that scrolls down."""
    small: bool = False
    says: tuple[str, ...] = ()
    """The texts of the window, to tell the pages of one screen apart."""


def view(
    nodes: Sequence[ScreenNode],
    package: str,
    width: int,
    height: int,
    rules: Rules,
) -> View:
    """What there is to do on a screen, with what must be left alone and why."""
    window = _front(nodes, package, width * height)
    if not window:
        return View()
    return _Reader(window, width * height, rules).read()


def _share(node: ScreenNode, display: int) -> float:
    return node.bounds.width * node.bounds.height / display if display else 1.0


def _front(
    nodes: Sequence[ScreenNode], package: str, display: int
) -> list[ScreenNode]:
    """The smallest window of the app: a dialog or a menu is smaller than the screen it is over."""
    windows: dict[int, list[ScreenNode]] = {}
    for node in nodes:
        if (
            node.window_kind in (WindowKind.APPLICATION, WindowKind.UNKNOWN)
            and node.window_package == package
        ):
            windows.setdefault(node.window_index, []).append(node)
    shown = [w for w in windows.values() if _share(w[0], display) >= MIN_WINDOW_SHARE]
    return min(shown, key=lambda w: _share(w[0], display), default=[])


class _Reader:
    def __init__(self, nodes: list[ScreenNode], display: int, rules: Rules) -> None:
        self.nodes = nodes
        self.rules = rules
        self.small = _share(nodes[0], display) < FULL_WINDOW_SHARE
        self.parents: list[int] = []
        path: list[int] = []
        for at, node in enumerate(nodes):
            while path and nodes[path[-1]].depth >= node.depth:
                path.pop()
            self.parents.append(path[-1] if path else -1)
            path.append(at)
        self.taps = [self._takes_taps(at) for at in self._all()]
        self.web = [self._inside(at, lambda n: _is(n, "WebView")) for at in self._all()]
        self.warning = self._warning()
        named = Counter(
            self._built(at)
            for at in self._all()
            if self.taps[at] and self._names_language(at)
        )
        numbers = Counter(
            self._built(at)
            for at in self._all()
            if self.taps[at] and self._is_number(at)
        )
        self.numbers = {kind for kind, count in numbers.items() if count >= NUMBERS}
        self.languages = {kind for kind, count in named.items() if count >= LANGUAGES}

    def _all(self) -> range:
        return range(len(self.nodes))

    def _up(self, at: int) -> Iterator[int]:
        """The nodes this one is in, from the nearest."""
        while (at := self.parents[at]) >= 0:
            yield at

    def _inside(self, at: int, what) -> bool:
        return any(what(self.nodes[up]) for up in self._up(at))

    def _takes_taps(self, at: int) -> bool:
        """A ListView or GridView says of a row that takes its taps itself that it takes none. Such a
        row can have the focus, unlike the others."""
        node, above = self.nodes[at], self.nodes[self.parents[at]]
        return NodeFlag.CLICKABLE in node.flags or (
            NodeFlag.FOCUSABLE in node.flags
            and self.parents[at] >= 0
            and _is(above, "ListView", "GridView")
        )

    def _built(self, at: int) -> str:
        """The same for controls that are built alike."""
        return f"{_id(self.nodes[at])}|{self.nodes[at].class_name}"

    def _names_language(self, at: int) -> bool:
        return any(
            own_language_names.find(text) or language_names.find(text)
            for text in self._texts(at)
        )

    def _is_number(self, at: int) -> bool:
        return any(_NUMBER.fullmatch(text.strip()) for text in self._texts(at))

    def _within(self, at: int) -> Iterator[int]:
        """The nodes in this one that no other control in it owns."""
        skip: int | None = None
        for index in range(at + 1, len(self.nodes)):
            node = self.nodes[index]
            if node.depth <= self.nodes[at].depth:
                return
            if skip is not None and node.depth > skip:
                continue
            skip = node.depth if self.taps[index] else None
            if skip is None:
                yield index

    def _texts(self, at: int) -> list[str]:
        own = [self.nodes[at], *(self.nodes[index] for index in self._within(at))]
        return [
            text
            for node in own
            if not _takes_text(node)
            for text in (node.text, node.content_description)
            if text and text.strip()
        ]

    def _warning(self) -> str | None:
        """The harmful word in what the window says, apart from its controls and lists."""
        for at in self._all():
            node = self.nodes[at]
            if self.taps[at] or any(
                self.taps[up] or _is_list(self.nodes[up]) for up in self._up(at)
            ):
                continue
            if _takes_text(node) or not node.text:
                continue
            found = harm(node.text)
            if found:
                return found[1]
        return None

    def read(self) -> View:
        fields = [
            self._field(at)
            for at in self._all()
            if _takes_text(self.nodes[at])
            and NodeFlag.ENABLED in self.nodes[at].flags
            and not self.web[at]
        ]
        # The root takes taps in some apps; it is no control.
        usable = [
            at
            for at in self._all()[1:]
            if NodeFlag.ENABLED in self.nodes[at].flags
            and not _takes_text(self.nodes[at])
        ]
        taps = [at for at in usable if self.taps[at]]
        controls = dict(
            zip(taps, _distinct([self._control(at, fields) for at in taps]))
        )
        presses = [
            self._long_press(at, controls.get(at) or self._control(at, fields))
            for at in usable
            if NodeFlag.LONG_CLICKABLE in self.nodes[at].flags
        ]
        return View(
            controls=(
                *controls.values(),
                *_distinct([press for press in presses if press is not None]),
            ),
            fields=tuple(fields),
            scrollable=self._scrollable(),
            small=self.small,
            says=tuple(
                node.text
                for node in self.nodes
                if node.text and not _takes_text(node)
            ),
        )

    def _scrollable(self) -> Selector | None:
        window = self.nodes[0].bounds
        found = [
            node
            for at, node in enumerate(self.nodes)
            if NodeFlag.SCROLLABLE in node.flags
            and node.selector is not None
            and not node.by_index
            and not self.web[at]
            and "Horizontal" not in (node.class_name or "")
            and not _is(node, "ViewPager")
            and node.bounds.height * 4 >= window.height
        ]
        largest = max(
            found, key=lambda n: n.bounds.width * n.bounds.height, default=None
        )
        return largest.selector if largest else None

    def _field(self, at: int) -> Field:
        node = self.nodes[at]
        hint = (
            node.hint or (node.text if node.showing_hint else None) or self._label(at)
        )
        names = tuple(
            name
            for name in (_id(node), hint, node.content_description)
            if name and name.strip()
        )
        return Field(
            key=_id(node) or f"field {hint or ''}",
            name=(hint or _id(node) or "a field without a name")[:MAX_NAME],
            selector=None if node.by_index else node.selector,
            empty=node.showing_hint or not node.text,
            password=node.password,
            names=names,
        )

    def _label(self, at: int) -> str | None:
        """The text just before a field, which often names it; else the text inside it (Compose)."""
        inside = next((t for i in self._within(at) if (t := self.nodes[i].text)), None)
        before = self.nodes[at - 1].text if at else None
        return inside or before

    def _control(self, at: int, fields: list[Field]) -> Control:
        node = self.nodes[at]
        texts = self._texts(at)
        name = " ".join((texts[0] if texts else _id(node)).split())[:MAX_NAME]
        row = self._row(at)
        same = _DIGITS.sub("#", name) if not row else name
        number = self._built(at) in self.numbers and self._is_number(at)
        alike = number or (row and not self._in_menu(at))
        control = Control(
            key=f"{row}|{self._built(at)}|{'' if _id(node) and not row else same}",
            name=name or "an icon without a name",
            selector=self._selector(at),
            row_kind=f"{row}|{self._built(at)}" if alike else "",
            number=number,
            # The next month of a calendar is no page that leads somewhere.
            turns_page=not row
            and not self.numbers
            and next_words.find(*texts, _id(node)) is not None,
            choice=self._has(at, NodeFlag.CHECKABLE),
            chosen=self._has(at, NodeFlag.CHECKED),
            confirms=any(confirm_words.is_all_of(text) for text in texts),
        )
        return replace(control, held=self._held(at, control, texts, bool(row), fields))

    def _long_press(self, at: int, tap: Control) -> Control | None:
        """The long press of something that takes one; None when even a tap is held."""
        if tap.held:
            return None
        node = self.nodes[at]
        says = any(
            self.nodes[i].text and not _takes_text(self.nodes[i])
            for i in (at, *self._within(at))
        )
        row = self._row(at)
        return Control(
            key=f"long press {tap.key}",
            name=f"{tap.name} (long press)",
            selector=tap.selector,
            row_kind=f"long press {row}|{self._built(at)}" if row else "",
            held_down=True,
            instead_of="" if says or not self.taps[at] else tap.key,
        )

    def _has(self, at: int, flag: NodeFlag) -> bool:
        return any(flag in self.nodes[i].flags for i in (at, *self._within(at)))

    def _selector(self, at: int) -> Selector | None:
        """What matches only this control; else only a text in it, as in a row of a list."""
        for node in (self.nodes[at], *(self.nodes[index] for index in self._within(at))):
            if (
                node.selector is not None
                and not node.by_index
                and not _takes_text(node)
            ):
                return node.selector
        return None

    def _row(self, at: int) -> str:
        """Which list the node is a row of, and how deep in the row it is."""
        for steps, up in enumerate(self._up(at)):
            above = self.nodes[up]
            if _is_list(above):
                row = next(
                    i for i in (at, *self._up(at)) if self.parents[i] == up
                )
                # One child that fills the list is a page of a pager, not a row.
                page = self.nodes[row].bounds
                if (page.width * page.height) >= 0.9 * (
                    above.bounds.width * above.bounds.height
                ):
                    continue
                return f"{_id(above)}/{_id(self.nodes[row])}/{steps}"
        return ""

    def _in_menu(self, at: int) -> bool:
        """An item of a short menu; a long list scrolls, and a choice has a mark."""
        lists = [up for up in self._up(at) if _is_list(self.nodes[up])]
        if any(NodeFlag.SCROLLABLE in self.nodes[up].flags for up in lists):
            return False
        if not self.small and self.parents.count(lists[0]) > SHORT_LIST:
            return False
        return not self._has(at, NodeFlag.CHECKABLE)

    def _held(
        self,
        at: int,
        control: Control,
        texts: list[str],
        in_row: bool,
        fields: list[Field],
    ) -> Unopened | None:
        node = self.nodes[at]
        names = (*texts, _id(node))
        held = app_map.UNOPENED_REASON_HELD
        forbidden = self.rules.forbids(*names)
        if forbidden:
            return Unopened(held, f"the rules say never: {forbidden}")
        if control.selector is None:
            return Unopened(app_map.UNOPENED_REASON_NO_SELECTOR)
        if self.rules.allows(*names):
            return None
        if self.web[at]:
            return Unopened(held, "it is on a web page")
        gives_up = any(cancel_words.is_all_of(text) for text in texts)
        found = None if gives_up else harm(*names)
        if found:
            return Unopened(held, f"it {found[0]}: “{found[1]}”")
        if self._built(at) in self.languages and not gives_up:
            return Unopened(held, "it is one of a list of languages")
        # In a dialog about deleting, "OK" deletes; on a whole screen only what says "go on" does.
        if (
            self.warning
            and not gives_up
            and (self.small or any(confirm_words.is_all_of(text) for text in texts))
        ):
            return Unopened(held, f"the screen says “{self.warning}”")
        if not texts and (self.small or in_row):
            return Unopened(held, "an icon without a name in a dialog or a list")
        missing = next(
            (f for f in fields if f.password and self.rules.value(*f.names) is None),
            None,
        )
        if missing and sign_in_words.find(*names):
            return Unopened(
                app_map.UNOPENED_REASON_NEEDS_INPUT, f"no value for “{missing.name}”"
            )
        return None


def _distinct(controls: list[Control]) -> Iterator[Control]:
    """Controls with one key are told apart by their names."""
    keys = Counter(control.key for control in controls)
    for control in controls:
        yield (
            control
            if keys[control.key] == 1
            else replace(control, key=f"{control.key}|{control.name}")
        )


def _is(node: ScreenNode, *kinds: str) -> bool:
    return (node.class_name or "").endswith(kinds)


def _is_list(node: ScreenNode) -> bool:
    """A list with rows. Compose has no class for one; what scrolls there without being a list says so."""
    return _is(node, *_LISTS) or (
        NodeFlag.SCROLLABLE in node.flags and not _is(node, *_PAGES)
    )


def _takes_text(node: ScreenNode) -> bool:
    """A box that takes taps but no focus is a button: it opens a list or a calendar to choose from."""
    return NodeFlag.EDITABLE in node.flags and not (
        NodeFlag.CLICKABLE in node.flags and NodeFlag.FOCUSABLE not in node.flags
    )


def _id(node: ScreenNode) -> str:
    """The resource's own name, without the package a build variant changes."""
    return (node.resource_name or "").split(":id/")[-1]
