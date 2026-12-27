"""Saved routines: steps that worked once, run again in one call (``do --save``, ``replay``).

A routine is a JSON file in the project (``tap-routines/NAME.json``): the lines of a ``do`` that ran
from a cold launch to a final ``wait``, with what each input was aimed at. A replay sends an input
only to that: in the same kind of window, on a target that still says the same, with its switch in
the same position. Anything else stops it before the input, with the screen for the agent to go on
from. Nothing is guessed, repaired, repeated or run from the middle."""

from __future__ import annotations

import contextlib
import dataclasses
import datetime
import json
import os
import pathlib
import re
import stat
import time
import unicodedata
from collections.abc import Callable, Mapping, Sequence
from dataclasses import dataclass, field
from typing import Any

from tap_e2e import ElementSnapshot, ErrorCode, FrontWindow, NodeFlag, ScreenNode, ScreenSnapshot
from tap_e2e.device import _responsive_device_commands

from .core import EXIT_FAILED, EXIT_NO_DAEMON, EXIT_USAGE, Agent, AgentError, AppDiedStep
from .steps import FIND_TIMEOUT, IN_PLACE, INPUTS, PERMISSION_BUTTON, Report, Step, _code, execute, parse
from .targets import UsageError, _split, parse_key, parse_target

FORMAT = "tap-routine/1"
DIRECTORY = "tap-routines"
LISTED = 10
"""How many routines ``attach`` names."""
ABOUT_CHARS = 200
WORDS_CHARS = 200
"""Of longer words on the screen only the start is kept and compared."""

_NAME = re.compile(r"[a-z0-9][a-z0-9-]{0,63}")
_VALUE_NAME = re.compile(r"[a-z][a-z0-9_]{0,63}")
_PLACEHOLDER = re.compile(r"\{([a-z][a-z0-9_]{0,63})\}")
_TIME = re.compile(r"[\W_]?|\d{1,2}(\s*:\s*\d{2}){0,2}")
_PACKAGE = re.compile(r"\w+(\.\w+)+")

_SLOTS = ("target", "destination")
_SELECTORS = (*_SLOTS, "until")
_TEXTS = ("text", "argument", "extra", "value")
_AIMED = frozenset({"tap", "fill", "clear", "type", "submit", "action", "drag"})
"""Inputs to one thing on the screen, whose words say which. A list's or a slider's words are its content."""
_SENDS = INPUTS | {"scroll-until"}
_KEYS = frozenset(map(parse_key, ("back", "home", "recents", "power", "wakeup", "sleep", "volume-up", "volume-down", "volume-mute")))
"""Keys that do the same whatever has the focus."""
_FILE_BYTES = 256 * 1024

_FACTS = {"text": str, "desc": str, "hint": str, "label": str, "checked": bool, "row_checked": bool, "selected": bool, "grouped": bool}
_WORDS = ("text", "desc", "hint", "label")


@dataclass(frozen=True)
class Facts:
    """What an input was sent to."""

    package: str
    popup: bool
    title: str
    says: str = ""
    """The other texts of a dialog or menu: two dialogs can have one title and the same buttons."""
    targets: dict[str, dict[str, Any]] = field(default_factory=dict)

    @property
    def window(self) -> str:
        return ("a dialog or menu" if self.popup else "the screen") + (f" {_quoted(self.title)}" if self.title else "") + f" of {self.package}"

    def mapped(self, change: Callable[[str], str]) -> Facts:
        """These facts with every text changed."""
        targets = {
            slot: {key: change(value) if isinstance(value, str) else value for key, value in facts.items()}
            for slot, facts in self.targets.items()
        }
        return dataclasses.replace(self, title=change(self.title), says=change(self.says), targets=targets)

    @property
    def texts(self) -> list[str]:
        return [self.title, self.says, *(value for facts in self.targets.values() for value in facts.values() if isinstance(value, str))]


@dataclass(frozen=True)
class Routine:
    name: str
    about: str
    saved: dict[str, Any]
    values: dict[str, str]
    secrets: tuple[str, ...]
    lines: tuple[str, ...]
    facts: tuple[Facts | None, ...] = ()

    @property
    def package(self) -> str:
        return parse(self.lines)[0].args.package

    @property
    def clears(self) -> list[str]:
        """The packages whose data it clears."""
        return [step.args.package for step in parse(self.lines) if _is_app(step, "clear")]

    def summary(self) -> str:
        """One line for a list."""
        names = [*self.values, *(f"{name} (secret)" for name in self.secrets)]
        parts = [self.about, f"clears the data of {', '.join(self.clears)}" if self.clears else "", f"values: {', '.join(names)}" if names else ""]
        return f"{self.name}  {self.package}  " + " · ".join(part for part in parts if part)


def _quoted(text: str) -> str:
    return json.dumps(text, ensure_ascii=False)


def _usage(message: str) -> AgentError:
    return AgentError(message, EXIT_USAGE)


# --- targets and values ---------------------------------------------------------------------------


def _terms(spec: str) -> dict[str, Any]:
    """A written selector in the JSON form of the target grammar, which it can be added to."""
    if spec.lstrip().startswith("{"):
        return json.loads(spec)
    terms = [{key.strip(): value} for key, _, value in (part.partition("=") for part in _split(spec.strip()))]
    return terms[0] if len(terms) == 1 else {"all": terms}


def _worded(terms: dict[str, Any]) -> bool:
    """Whether the selector itself says what its node says."""
    return any(re.split("[~:]", key)[0] in ("text", "desc", "hint") for key in terms) or any(
        _worded(one) for one in terms.get("all", ())
    )


def _filled_terms(terms: Any, values: Mapping[str, str], regex: bool = False) -> Any:
    if isinstance(terms, str):
        if regex and _PLACEHOLDER.search(terms):
            raise UsageError("a value cannot be part of a regular expression")
        return _filled(terms, values)
    if isinstance(terms, list):
        return [_filled_terms(one, values) for one in terms]
    if isinstance(terms, dict):
        regex = regex or str(terms.get("mode", "")).strip().lower() == "regex"
        return {key: _filled_terms(value, values, regex or "regex" in key.lower().split(":")) for key, value in terms.items()}
    return terms


def _filled(text: str, values: Mapping[str, str]) -> str:
    return _PLACEHOLDER.sub(lambda found: values.get(found[1], found[0]), text)


def _json(terms: dict[str, Any]) -> str:
    return json.dumps(terms, ensure_ascii=False)


def _placeholders(step: Step) -> set[str]:
    return set(_PLACEHOLDER.findall(step.line))


def _filled_step(step: Step, values: Mapping[str, str], secrets: Sequence[str]) -> Step:
    """The step with its values in place. They go into the words that were read already, so a value
    can add no option and no selector term."""
    names = _placeholders(step)
    args = type(step.args)(**vars(step.args))
    shown = {name: value for name, value in values.items() if name not in secrets}
    written: dict[str, str] = {}
    for key, value in vars(step.args).items():
        found = _PLACEHOLDER.findall(" ".join(value) if isinstance(value, list) and all(isinstance(one, str) for one in value) else value if isinstance(value, str) else "")
        if not found:
            continue
        if key in _SELECTORS:
            made = _json(_filled_terms(_terms(value), values))
            parse_target(made)
            written[made] = _filled(value, shown)
            setattr(args, key, made)
        elif key in _TEXTS:
            setattr(args, key, [_filled(one, values) for one in value] if isinstance(value, list) else _filled(value, values))
        else:
            raise UsageError(f"a value stands for typed text or for words in a selector, not for {key}")
        names -= set(found)
    if names:
        raise UsageError(f"{{{min(names)}}} is not in typed text or in a selector")
    return Step(_filled(step.line, shown), args, written=written)


def _secret_from_environment(name: str) -> str | None:
    return os.environ.get(f"TAP_SECRET_{name.upper()}") or None


# --- the rules for saved steps --------------------------------------------------------------------


def _read_steps(lines: Sequence[str]) -> list[Step]:
    """The steps, when they are ones that can be saved."""
    for number, line in enumerate(lines, 1):
        if not _is_one_line(line):
            raise UsageError(f"step {number} has a line break or a control character")
    steps = parse(lines)
    for number, step in enumerate(steps, 1):
        problem = _unsavable(step)
        if problem:
            raise UsageError(f"step {number} ({step.said}): {problem}")
    launch = 1 if _is_app(steps[0], "clear") else 0
    if len(steps) <= launch or not _is_app(steps[launch], "cold-launch") or steps[launch].args.package != steps[0].args.package:
        raise UsageError("a saved routine starts with `app cold-launch PACKAGE`, or with `app clear PACKAGE` and then that")
    if steps[-1].args.verb != "wait":
        raise UsageError("a saved routine ends with a `wait` for what shows that it worked, e.g. 'wait text=Saved'")
    return steps


def _is_one_line(text: str) -> bool:
    return not any(unicodedata.category(one) in ("Cc", "Cs", "Zl", "Zp") for one in text)


def _is_app(step: Step, action: str) -> bool:
    return step.args.verb == "app" and step.args.action == action


def _unsavable(step: Step) -> str | None:
    args, verb = step.args, step.args.verb
    if step.unquoted:
        return "quote the target and the text, so that it is clear where one ends"
    if step.refs:
        return "a ref names a node of this session only; write a selector, such as text=Save or id=save"
    for slot in _SLOTS:
        spec = getattr(args, slot, None)
        if spec is not None and parse_target(spec).selector.to_proto().WhichOneof("pick") is not None:  # type: ignore[union-attr]
            return "a position (index, first) can hold something else next time; describe the node by what it says"
    if verb == "app":
        if args.action in ("install", "uninstall"):
            return f"app {args.action} is not part of a routine"
        if not _PACKAGE.fullmatch(args.package):
            return "name the app's package"
    if verb == "type" and args.target is None:
        return "name the field: `type id=search TEXT`"
    if verb == "key" and args.name is not None and parse_key(args.name) not in _KEYS:
        return "this key goes to whatever has the focus; use `submit id=search`, `type` or `tap`, which name what they are for"
    if getattr(args, "sensitive", False) and (_PLACEHOLDER.sub("", args.text) or not args.text):
        return "the text of a --sensitive step would be written to the file; give it as a value: '{password}' with --value password=…"
    return None


def _secret_names(steps: Sequence[Step]) -> list[str]:
    """The values used in ``--sensitive`` steps, which nothing else may use."""
    secrets: list[str] = []
    for step in steps:
        if getattr(step.args, "sensitive", False):
            secrets += [name for name in _PLACEHOLDER.findall(step.args.text) if name not in secrets]
    for number, step in enumerate(steps, 1):
        inside = set(_PLACEHOLDER.findall(step.args.text)) if getattr(step.args, "sensitive", False) else set()
        shown = _PLACEHOLDER.findall(step.line)
        for name in secrets:
            if shown.count(name) > (_PLACEHOLDER.findall(step.args.text).count(name) if name in inside else 0):
                raise UsageError(f"step {number}: {{{name}}} is a secret, so it can only be the text of a --sensitive step")
    return secrets


# --- what a step is aimed at ----------------------------------------------------------------------


def _elements(agent: Agent, device: str | None, spec: str) -> list[ElementSnapshot]:
    def read() -> list[ElementSnapshot]:
        element, _ = agent._element(agent._device(device), spec)
        with _responsive_device_commands():  # what is still moving is not where the screen has it, and is read again
            return element.device.screen.elements(element.selector).snapshots()

    return agent._run(read)


def _words(text: str | None) -> str:
    """``text``, unless it is a time or a small count: that is data, and says nothing about what it is
    on (a time picker's fields have the current time as their hint)."""
    return "" if text is None or _TIME.fullmatch(text.strip()) else text


def _is_choice(nodes: Sequence[ScreenNode], index: int) -> bool:
    """One of several of which a tap takes this one and never gives it back, so its position is no
    reason to stop: a radio button, or an entry of a drop-down list. A list of several choices has
    entries of the same class, but also a button to confirm them."""
    name = nodes[index].class_name or ""
    if not name.endswith("CheckedTextView"):
        return name.endswith("RadioButton")
    window = [node for node in nodes if node.window_index == nodes[index].window_index and NodeFlag.CLICKABLE in node.flags]
    return all((node.class_name or "").endswith("CheckedTextView") for node in window) and sum(NodeFlag.CHECKED in node.flags for node in window) == 1


def _node_of(found: ElementSnapshot, screen: ScreenSnapshot) -> int | None:
    """Where the element is in the screen's outline."""
    for index, node in enumerate(screen.nodes):
        if (node.bounds, node.class_name, node.resource_name) == (found.bounds, found.class_name, found.resource_name) and (
            (node.text or "", node.content_description or "") == (found.text or "", found.content_description or "") or node.password
        ):
            return index
    return None


def _inside(nodes: Sequence[ScreenNode], index: int) -> list[ScreenNode]:
    end = index + 1
    while end < len(nodes) and nodes[end].depth > nodes[index].depth and nodes[end].window_index == nodes[index].window_index:
        end += 1
    return list(nodes[index + 1:end])


def _parent(nodes: Sequence[ScreenNode], index: int) -> int | None:
    here = nodes[index]
    return next((at for at in range(index - 1, -1, -1) if nodes[at].depth < here.depth and nodes[at].window_index == here.window_index), None)


def _row(nodes: Sequence[ScreenNode], index: int) -> int | None:
    """The node that takes a tap on this one: itself, or the row it is in."""
    row: int | None = index
    while row is not None and NodeFlag.CLICKABLE not in nodes[row].flags:
        row = _parent(nodes, row)
    return None if row is None or NodeFlag.SCROLLABLE in nodes[row].flags else row


def _in_group(nodes: Sequence[ScreenNode], index: int) -> bool | None:
    """Whether another one beside it is selected instead, as with tabs: then a tap selects this one and
    never undoes that. False when several are selected, which are switches; None when that is not known."""
    parent = _parent(nodes, index)
    selected = [] if parent is None else [
        at for at in range(parent + 1, len(nodes))
        if NodeFlag.SELECTED in nodes[at].flags and nodes[at].depth == nodes[index].depth and _parent(nodes, at) == parent
    ]
    return False if len(selected) > 1 else True if selected and selected != [index] else None


def _look_at(verb: str, terms: dict[str, Any], found: ElementSnapshot, nodes: Sequence[ScreenNode], index: int) -> tuple[dict[str, Any], list[dict[str, Any]]]:
    """What the target is and in which position, and that again as selector terms: with them the
    driver looks once more as it sends the input."""
    node = nodes[index]
    facts: dict[str, Any] = {}
    pins: list[dict[str, Any]] = [{"pkg": found.package_name}] if found.package_name else []
    if verb in _AIMED and not _worded(terms):
        if found.editable or node.password:
            key, says = "hint", _words(found.hint)  # its text changes with every fill
        elif found.text or found.content_description:
            key, says = ("text", found.text) if found.text else ("desc", found.content_description or "")
        else:
            key, says = "label", next((n.text for n in _inside(nodes, index) if n.text and not n.interactive and not n.password), "")
        facts[key] = says = says[:WORDS_CHARS]
        if says:
            match = {("text" if key == "label" else key) + (":starts_with" if len(says) >= WORDS_CHARS else ""): says}
            pins.append({"descendant": match} if key == "label" else match)
    row = _row(nodes, index)
    if found.checkable:
        if not _is_choice(nodes, index):
            facts["checked"] = found.checked
            pins.append({"checked": found.checked})
    elif row is not None:
        end = row + len(_inside(nodes, row)) + 1
        end = row + 1 if NodeFlag.CHECKABLE in nodes[row].flags else end  # what it shows inside is its own position
        switches = [at for at in range(row, end) if NodeFlag.CHECKABLE in nodes[at].flags and not _is_choice(nodes, at)]
        if len(switches) == 1:
            on = facts["row_checked"] = NodeFlag.CHECKED in nodes[switches[0]].flags
            switch = {"checkable": True, "checked": on}
            if switches[0] != row:
                switch = {"descendant": switch}
            pins.append(switch if row == index else {"ancestor": {"clickable": True, **switch}})
    if verb == "tap":  # only a button that stands alone turns itself off again
        here = index if row is None else row
        selected = NodeFlag.SELECTED in nodes[here].flags
        grouped = _in_group(nodes, here)
        if grouped is not None:
            facts["grouped"] = grouped
        if not grouped:
            facts |= {"selected": True} if selected else {}
            pins += [{"selected": selected}] if (NodeFlag.SELECTED in node.flags) == selected else []
    return facts, pins


class _Guard:
    """Looks at the screen before each input: what a step is aimed at, and with ``saved`` whether that
    is what it was aimed at then. A screen may still be on its way, so it looks for a while."""

    def __init__(self, agent: Agent, steps: Sequence[Step], device: str | None, saved: Sequence[Facts | None] | None = None):
        self.agent, self.steps, self.device, self.saved = agent, steps, device, saved
        self.facts: list[Facts | None] = [None] * len(steps)
        self.aims: dict[int, dict[str, str]] = {}
        """What each step was written with, for a second check after the first one's facts went in."""
        self.unclear: str | None = None
        """Why a step that ran could not be described."""

    @property
    def expected(self) -> set[int]:
        """The steps whose window and target are both known from the save: ``check`` waits for them. A
        target that the step before had too is not one: it may still be the old page's."""
        return {index for index, step in enumerate(self.steps)
                if self.saved is not None and self.saved[index] is not None and _guarded(step) and _aims(step)
                and _aims(step) != _aims(self.steps[index - 1])}

    def check(self, index: int, step: Step, screen: ScreenSnapshot) -> str | ScreenSnapshot | None:
        if not _guarded(step):
            return None
        saved = self.saved[index] if self.saved is not None else None
        for slot, spec in self.aims.setdefault(index, _aims(step)).items():
            setattr(step.args, slot, spec)
        until = time.monotonic() + FIND_TIMEOUT
        while True:
            try:
                facts, pins, problem = self._look(step, screen)
            except AgentError as error:
                if _code(error) is not ErrorCode.STALE_BEFORE_INPUT:
                    raise
                facts, pins, problem = None, {}, "the screen is still changing"  # under the read
            if saved is not None and facts is not None:
                problem = _other_window(facts, saved) or problem or _other_target(step, facts, saved)
            moving = screen.front is not None and screen.front.moving  # for good, it is no reason to stop
            if problem is None and not moving or time.monotonic() >= until:
                break
            time.sleep(0.1)
            screen = self.agent._screen_now(self.device)
        self.facts[index] = facts
        if saved is None:
            if problem is not None:
                self.unclear = self.unclear or f"what step {index + 1} was aimed at could not be read: {problem}"
            if self._shows_secret(step, screen):
                return "this is a password field: fill it in a --sensitive step, with the text as a value, so that it is not written to the file"
            return screen
        if problem is None:
            for slot, terms in pins.items():
                spec = getattr(step.args, slot)
                made = _json({"all": [_terms(spec), *terms]})
                step.written[made] = step.written.get(spec, spec)
                setattr(step.args, slot, made)
            return screen
        return problem

    def _shows_secret(self, step: Step, screen: ScreenSnapshot) -> bool:
        if step.args.verb not in ("fill", "type") or step.args.sensitive:
            return False
        found = _elements(self.agent, self.device, step.args.target)
        index = _node_of(found[0], screen) if len(found) == 1 else None
        return index is not None and screen.nodes[index].password

    def _look(self, step: Step, screen: ScreenSnapshot) -> tuple[Facts | None, dict[str, list[dict[str, Any]]], str | None]:
        """What the step would be sent to now, that as selector terms, or why that is not clear."""
        front = screen.front
        if front is None:
            return None, {}, "no app is in front"
        targets, pins = {}, {}
        problem = None
        step.notes.discard(IN_PLACE)
        if step.args.verb == "permission" and not any(PERMISSION_BUTTON.search(node.resource_name or "") for node in screen.nodes):
            problem = "no permission dialog is showing"
        for slot, spec in _aims(step).items():
            shown = step.written.get(spec, spec)
            found = _elements(self.agent, self.device, spec)
            index = _node_of(found[0], screen) if len(found) == 1 else None
            if index is None:
                problem = f"no {shown} here" if not found else (
                    f"{len(found)} nodes match {shown}" if len(found) > 1 else f"{shown} is still moving or changing")
                break
            targets[slot], pins[slot] = _look_at(step.args.verb, _terms(spec), found[0], screen.nodes, index)
            flags = screen.nodes[index].flags
            if step.args.verb == "tap" and (NodeFlag.SELECTED in flags or NodeFlag.CHECKED in flags and _is_choice(screen.nodes, index)):
                step.notes.add(IN_PLACE)
        return Facts(front.package_name, front.popup, _words(front.title), _says(front), targets), pins, problem


def _says(front: FrontWindow) -> str:
    return "\n".join(filter(None, map(_words, (front.text or "").splitlines())))


def _dialog_differs(step: Step, now: ScreenSnapshot, checked: ScreenSnapshot) -> str | None:
    """Why an input for the dialog that was checked is not for what it has become. A page is not
    compared: its texts are data, and what the step is aimed at is part of its selector."""
    if not _guarded(step) or now.front is None or checked.front is None or not checked.front.popup:
        return None
    says, said = ((_words(front.title), _says(front)) for front in (now.front, checked.front))
    return None if says == said else f"the dialog says {_quoted(' '.join(filter(None, says)))}; it said {_quoted(' '.join(filter(None, said)))}"


def _guarded(step: Step) -> bool:
    return step.args.verb in _SENDS and step.args.verb != "app"


def _aims(step: Step) -> dict[str, str]:
    """The nodes a step needs before it starts; what ``scroll-until`` looks for is not there yet."""
    slots = ("target",) if step.args.verb == "scroll-until" else _SLOTS
    return {slot: spec for slot in slots if (spec := getattr(step.args, slot, None)) is not None}


def absent(agent: Agent, step: Step, device: str | None) -> str | None:
    """Which target of an input is not on the screen, for a caller that waits for it."""
    if _guarded(step):
        for spec in _aims(step).values():
            if not _elements(agent, device, spec):
                return f"no {spec} here"
    return None


def _other_window(now: Facts, then: Facts) -> str | None:
    """A dialog says all it said, amounts included. A page's title may have another number, and any
    title when it had none as it was saved, or one that is data (``_settled_titles``)."""
    advice = ""
    if (now.package, now.popup) == (then.package, then.popup):
        if now.popup:
            if now.title == then.title and now.says != then.says:
                return f"{now.window} says {_quoted(now.says)}; it said {_quoted(then.says)} when this was saved"
            if now.title == then.title:
                return None
        elif not then.title or _plain(now.title) == _plain(then.title):
            return None
        else:
            advice = " (only if it is the same page and its title is data, save the same steps again: it will not count)"
    return f"{now.window} is in front; it was {then.window} when this was saved{advice}"


def _plain(title: str) -> str:
    return re.sub(r"\d+", "#", title)


def _settled_titles(name: str, lines: Sequence[str], saved: Mapping[str, Any], facts: Sequence[Facts | None]) -> tuple[list[Facts | None], list[str]]:
    """``facts`` without the page titles that another run of the same steps had otherwise, and those
    titles: they are data. In another version or language of the app every title may differ, and says
    nothing about that."""
    try:
        before = load(name)
    except UsageError:
        return list(facts), []
    if before.lines != tuple(lines) or any(before.saved[key] != saved[key] for key in ("app", "language")):
        return list(facts), []
    settled, dropped = [], []
    for now, then in zip(facts, before.facts, strict=True):
        if now is not None and then is not None and not now.popup and not then.popup and _plain(now.title) != _plain(then.title):
            dropped += [now.title] if now.title and now.title not in dropped else []
            now = dataclasses.replace(now, title="")
        settled.append(now)
    return settled, dropped


def _other_target(step: Step, now: Facts, then: Facts) -> str | None:
    for slot, spec in _aims(step).items():
        shown = step.written.get(spec, spec)
        mine, theirs = now.targets[slot], then.targets.get(slot, {})
        for key in ("checked", "row_checked", "selected"):
            if key == "selected" and {mine.get("grouped"), theirs.get("grouped")} in ({True}, {True, None}):
                continue  # one of several: a tap never undoes it
            if mine.get(key) != theirs.get(key):
                said = {True: "on", False: "off", None: "off" if key == "selected" else "without a switch"}
                return f"{shown} is {said[mine.get(key)]}; it was {said[theirs.get(key)]} when this was saved"
        says, said_then = ({key: facts[key] for key in _WORDS if key in facts} for facts in (mine, theirs))
        if says != said_then:
            here, there = (_quoted(next(iter(words.values()), "")) for words in (says, said_then))
            return f"{shown} says {here}; it said {there} when this was saved"
    return None


# --- files ----------------------------------------------------------------------------------------


def folder() -> pathlib.Path:
    """``tap-routines`` at the root of the Git checkout, or in the working directory outside one."""
    here = pathlib.Path.cwd()
    return next((place for place in (here, *here.parents) if (place / ".git").exists()), here) / DIRECTORY


def _path(name: str) -> pathlib.Path:
    if not _NAME.fullmatch(name):
        raise UsageError(f"{name!r} is not a routine's name: use a-z, 0-9 and -")
    return folder() / f"{name}.json"


def _hidden(text: str, values: Mapping[str, str]) -> str:
    """``text`` with each value it shows as its placeholder."""
    for name, value in sorted(values.items(), key=lambda one: -len(one[1])):
        text = re.sub(rf"(?<!\w){re.escape(value)}(?!\w)", lambda _, name=name: f"{{{name}}}", text)
    return text


def _written_step(line: str, facts: Facts | None) -> dict[str, Any]:
    if facts is None:
        return {"do": line}
    window = {"dialog": facts.title, "says": facts.says} if facts.popup else {"screen": facts.title}
    return {"do": line, **window, "package": facts.package, **{slot: one for slot, one in facts.targets.items() if one}}


def _write(path: pathlib.Path, routine: Routine) -> None:
    steps = [_written_step(line, facts) for line, facts in zip(routine.lines, routine.facts, strict=True)]
    data = {"format": FORMAT, "about": routine.about, "saved": routine.saved, "values": routine.values, "secrets": list(routine.secrets)}
    lines = [f"  {_quoted(key)}: {json.dumps(value, ensure_ascii=False)}," for key, value in data.items()]
    lines += ['  "steps": [', ",\n".join(f"    {json.dumps(step, ensure_ascii=False)}" for step in steps), "  ]"]
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_suffix(f".{os.getpid()}.partial")
    try:
        temporary.write_text("{\n" + "\n".join(lines) + "\n}\n", encoding="utf-8")
        os.replace(temporary, path)
    finally:
        temporary.unlink(missing_ok=True)


def _checked(value: Any, kind: type, what: str) -> Any:
    if type(value) is not kind:
        raise UsageError(f"{what} is missing or not what this version writes")
    return value


def _read_facts(step: Step, data: dict[str, Any]) -> Facts | None:
    if not _guarded(step):
        if set(data) != {"do"}:
            raise UsageError(f"unknown field {min(set(data) - {'do'})!r}")
        return None
    kinds = [kind for kind in ("screen", "dialog") if kind in data]
    if len(kinds) != 1:
        raise UsageError("it needs the title of its screen or of its dialog")
    aims, popup = _aims(step), kinds == ["dialog"]
    unknown = set(data) - {"do", "package", *kinds, *aims, *(["says"] if popup else [])}
    if unknown:
        raise UsageError(f"unknown field {min(unknown)!r}")
    targets = {}
    for slot, spec in aims.items():
        facts = _checked(data.get(slot, {}), dict, slot)
        for key, value in facts.items():
            if key not in _FACTS:
                raise UsageError(f"unknown field {key!r}")
            _checked(value, _FACTS[key], key)
        says = [key for key in _WORDS if key in facts]
        if len(says) != (1 if step.args.verb in _AIMED and not _worded(_terms(spec)) else 0):
            raise UsageError(f"{slot} needs what it said (text, desc, hint or label) exactly when its selector does not say it")
        targets[slot] = facts
    return Facts(_checked(data.get("package"), str, "package"), popup, _checked(data[kinds[0]], str, kinds[0]),
                 _checked(data.get("says"), str, "says") if popup else "", targets)


def _unique(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
    if len(dict(pairs)) != len(pairs):
        raise UsageError("a field is there twice")
    return dict(pairs)


def load(name: str) -> Routine:
    """Reads a routine as it was meant, or refuses it: every field is known and every fact is there."""
    path = _path(name)
    try:
        status = path.stat()
        if not stat.S_ISREG(status.st_mode) or status.st_size > _FILE_BYTES:
            raise UsageError(f"{path} is not a routine: not a file, or too long")
        data = json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=_unique)
    except FileNotFoundError:
        names = ", ".join(found.stem for found in _files()) or "none"
        raise UsageError(f"no routine {name!r} in {folder()} (there: {names})") from None
    except UsageError:
        raise
    except (OSError, ValueError, RecursionError) as error:
        raise UsageError(f"{path} cannot be read: {error}") from error
    try:
        if not isinstance(data, dict) or data.get("format") != FORMAT:
            raise UsageError(f"its format is not {FORMAT}")
        unknown = set(data) - {"format", "about", "saved", "values", "secrets", "steps"}
        if unknown:
            raise UsageError(f"unknown field {min(unknown)!r}")
        about = _checked_about(_checked(data.get("about"), str, "about"))
        saved = _checked(data.get("saved"), dict, "saved")
        if {key: type(value) for key, value in saved.items()} != {"at": str, "app": str, "api": int, "language": str}:
            raise UsageError("saved is missing or not what this version writes")
        if not all(_is_one_line(text) for text in (saved["app"], saved["language"], *(str(entry.get("package", "")) for entry in data.get("steps", ()) if isinstance(entry, dict)))):
            raise UsageError("a line break or a control character is in what is not a text of the app")
        values = _checked(data.get("values"), dict, "values")
        secrets = _checked(data.get("secrets"), list, "secrets")
        entries = _checked(data.get("steps"), list, "steps")
        lines = [_checked(_checked(entry, dict, "a step").get("do"), str, "a step's line") for entry in entries]
        steps = _read_steps(lines)
        _check_names(steps, values, secrets)
        if secrets != _secret_names(steps):
            raise UsageError("secrets are not the values its --sensitive steps use")
        facts = []
        for number, (step, entry) in enumerate(zip(steps, entries, strict=True), 1):
            try:
                facts.append(_read_facts(step, entry))
            except UsageError as error:
                raise UsageError(f"step {number}: {error}") from None
        return Routine(name, about, saved, values, tuple(secrets), tuple(lines), tuple(facts))
    except UsageError as error:
        raise UsageError(f"{path} cannot be replayed: {error}. Save it again with do --save {name}") from None


def _checked_about(about: str) -> str:
    if len(about) > ABOUT_CHARS or not about.isprintable():
        raise UsageError(f"about is one line of at most {ABOUT_CHARS} characters")
    return about


def _check_names(steps: Sequence[Step], values: Mapping[str, Any], secrets: Sequence[Any]) -> None:
    """The values given are the ones the steps use."""
    used = set().union(*map(_placeholders, steps))
    for name in (*values, *secrets):
        if not isinstance(name, str) or not _VALUE_NAME.fullmatch(name):
            raise UsageError(f"{name!r} is not a value's name: use a-z, 0-9 and _")
    for name, value in values.items():
        if not isinstance(value, str) or not value:
            raise UsageError(f"the value {name} is empty or not text")
    given = {*values, *secrets}
    if used - given:
        raise UsageError(f"{{{min(used - given)}}} has no value: give it with --value {min(used - given)}=…")
    if given - used:
        raise UsageError(f"no step uses {{{min(given - used)}}}")


def _files() -> list[pathlib.Path]:
    return sorted(path for path in folder().glob("*.json") if _NAME.fullmatch(path.stem))


def _summaries(paths: Sequence[pathlib.Path]) -> list[str]:
    lines = []
    for path in paths:
        try:
            lines.append(load(path.stem).summary())
        except UsageError as error:
            lines.append(f"{path.stem}  ! {error}")
    return lines


def listing() -> str:
    """Every saved routine, one line each."""
    return "\n".join(_summaries(_files())) or f"no saved routines in {folder()}; `do --save NAME STEP …` makes one"


def known() -> str:
    """What ``attach`` adds: the routines there are, or nothing."""
    try:
        files = _files()
    except OSError:  # the working directory is gone; the device is attached all the same
        files = []
    if not files:
        return ""
    more = f"\n  and {len(files) - LISTED} more: `replay` lists them" if len(files) > LISTED else ""
    return "\nsaved routines, each run with `replay NAME`:\n  " + "\n  ".join(_summaries(files[:LISTED])) + more


# --- saving and replaying -------------------------------------------------------------------------


def parse_values(given: Sequence[str]) -> dict[str, str]:
    """``NAME=TEXT`` options."""
    values: dict[str, str] = {}
    for one in given:
        name, equals, value = one.partition("=")
        if not equals or not _VALUE_NAME.fullmatch(name):
            raise UsageError("a value is NAME=TEXT, with a name of a-z, 0-9 and _")
        if name in values:
            raise UsageError(f"the value {name} is given twice")
        values[name] = value
    return values


def _version(agent: Agent, device: str | None, package: str) -> str:
    version = agent._run(lambda: agent._device(device).app(package).version())
    return package if version is None else f"{package} {version.name} ({version.code})"


def _language(agent: Agent, device: str | None) -> tuple[int, str]:
    info = agent._run(lambda: agent._device(device).info())
    return info.api_level, info.system_locales[0] if info.system_locales else ""


def _masked(text: str, secrets: Sequence[str]) -> str:
    """What is said, without the secrets: a field that is no password field shows what was typed."""
    for secret in sorted(secrets, key=len, reverse=True):
        text = text.replace(secret, "•••") if len(secret) >= 4 else re.sub(rf"(?<!\w){re.escape(secret)}(?!\w)", "•••", text)
    return text


def _shows(text: str, secret: str) -> bool:
    """Whether ``text`` has the secret, or was cut off in the middle of it."""
    cut = text.removesuffix("…")
    return secret in text or (cut != text or len(text) >= WORDS_CHARS) and any(cut.endswith(secret[:length]) for length in range(min(6, len(secret)), len(secret)))


def _with_secrets(values: Mapping[str, str], secrets: Sequence[str]) -> dict[str, str]:
    every = dict(values)
    for name in secrets:
        value = every.get(name) or _secret_from_environment(name)
        if not value:
            raise UsageError(f"the secret {name} is missing: give it with --value {name}=… or as TAP_SECRET_{name.upper()} in the environment")
        every[name] = value
    return every


def save(
    agent: Agent, name: str, lines: Sequence[str], *, about: str = "", values: Mapping[str, str] | None = None, device: str | None = None,
) -> str:
    """Runs ``lines`` as ``do`` does, for real, and keeps them as the routine ``name`` when every one
    ran. A routine of that name is replaced only then."""
    try:
        path = _path(name)
        _checked_about(about)
        steps = _read_steps(lines)
        secrets = _secret_names(steps)
        every = _with_secrets(values or {}, secrets)
        plain = {key: value for key, value in every.items() if key not in secrets}
        _check_names(steps, plain, secrets)
        for secret in secrets:
            if any(every[secret] in text for text in (about, *lines, *plain.values())):
                raise UsageError(f"the secret {secret} is also written out in a step, in a value or in about")
        filled = [_filled_step(step, every, secrets) for step in steps]
        there = next(place for place in path.parents if place.exists())
        if not there.is_dir() or not os.access(there, os.W_OK | os.X_OK) or path.is_dir():
            raise UsageError(f"{path} cannot be written")
    except UsageError as error:
        raise _usage(f"{error}. Nothing was sent, and nothing saved") from error
    package = steps[0].args.package
    api, language = _language(agent, device)
    saved = {"at": datetime.date.today().isoformat(), "app": _version(agent, device, package), "api": api, "language": language}
    guard = _Guard(agent, filled, device)
    report = execute(agent, filled, device, check=guard.check, differs=_dialog_differs)
    report.steps, report.ending = (_masked(text, [every[secret] for secret in secrets]) for text in (report.steps, report.ending))
    if report.failure is not None:
        return report.result(f"{report.steps}\nnot saved\n{report.ending}")
    facts = [None if one is None else one.mapped(lambda text: _hidden(text, plain)) for one in guard.facts]
    problem = guard.unclear or next(
        (f"the secret {secret} shows on a screen it passed" for secret in secrets
         for one in guard.facts if one is not None and any(_shows(text, every[secret]) for text in one.texts)), None,
    )
    settled, dropped = _settled_titles(name, lines, saved, facts)
    if problem is None:
        try:
            _write(path, Routine(name, about, saved, plain, tuple(secrets), tuple(lines), tuple(settled)))
        except OSError as error:
            problem = str(error)
    if problem is not None:
        raise AgentError(f"{report.steps}\nall steps ran, but they were not saved: {problem}\n{report.ending}")
    kept = [f"value{'s' if len(plain) > 1 else ''}: {', '.join(plain)}"] if plain else []
    kept += [f"secret{'s' if len(secrets) > 1 else ''}: {', '.join(secrets)}"] if secrets else []
    titles = f"\nnot the same as in the last save, so these page titles do not count: {', '.join(map(_quoted, dropped))}" if dropped else ""
    return f"{report.steps}\nsaved {name}: {path}" + (f" ({'; '.join(kept)})" if kept else "") + f"{titles}\n{report.ending}"


def replay(agent: Agent, name: str = "", *, values: Mapping[str, str] | None = None, device: str | None = None) -> str:
    """Runs the routine ``name`` and says how far it came and whether its last ``wait`` held; without
    a name, lists the routines. Each run acts on the app for real."""
    given = dict(values or {})
    try:
        if not name:
            if given:
                raise UsageError("name the routine the values are for")
            return listing()
        routine = load(name)
        unknown = set(given) - {*routine.values, *routine.secrets}
        if unknown:
            raise UsageError(f"{name} has no value {min(unknown)!r}; it has {', '.join([*routine.values, *routine.secrets]) or 'none'}")
        empty = [key for key, value in given.items() if not value]
        if empty:
            raise UsageError(f"the value {min(empty)} is empty")
        every = _with_secrets({**routine.values, **given}, routine.secrets)
        steps = [_filled_step(step, every, routine.secrets) for step in parse(routine.lines)]
    except UsageError as error:
        raise _usage(f"{error}. Nothing was sent") from error
    plain = {key: value for key, value in every.items() if key not in routine.secrets}
    facts = [None if one is None else one.mapped(lambda text: _filled(text, plain)) for one in routine.facts]
    guard = _Guard(agent, steps, device, facts)
    report = execute(agent, steps, device, check=guard.check, expected=guard.expected, differs=_dialog_differs)
    secrets = [every[secret] for secret in routine.secrets]
    report.steps, report.ending = (_masked(text, secrets) for text in (report.steps, report.ending))
    last = steps[-1].line
    if report.failure is None:
        return f"{report.steps}\nreplayed {name}: all {len(steps)} steps ran and its check held ({last})\n{report.ending}"
    return report.result(f"{report.steps}\n{_stop(agent, routine, report, len(steps), last, device)}\n{report.ending}")


def _stop(agent: Agent, routine: Routine, report: Report, count: int, check: str, device: str | None) -> str:
    """What a stop leaves to go on from."""
    assert report.failure is not None
    lines = []
    if report.started == count and not isinstance(report.failure, AppDiedStep) and report.failure.exit_code == EXIT_FAILED:
        lines.append(f"{routine.name}: all steps ran, but the check did not hold ({check})")
    gone = report.failure.exit_code == EXIT_NO_DAEMON
    if not gone:
        lines += _changes(agent, routine, device)
    ran = "No step has run" if not report.ran else "Step 1 has run" if report.ran == 1 else f"Steps 1 to {report.ran} have run"
    now = "the screen is unknown, as the daemon does not answer: look at it first" if gone else "go on from this screen"
    lines.append(f"{ran}; {now}, and do not replay {routine.name} from the start without a look at what they did")
    return "\n".join(lines)


def _changes(agent: Agent, routine: Routine, device: str | None) -> list[str]:
    """What is different about the app and the device: it may explain the stop, and never causes one."""
    with contextlib.suppress(AgentError):
        version = _version(agent, device, routine.package)
        _, language = _language(agent, device)
        pairs = ((version, routine.saved["app"]), (language, routine.saved["language"]))
        return [f"this is {now}; it was saved with {then}" for now, then in pairs if now != then]
    return []
