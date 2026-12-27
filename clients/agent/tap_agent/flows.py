"""The way to a goal, kept once a check found it reached, so the next run needs no model.

A flow is the steps that worked (``steps`` lines, their snapshot refs turned into selectors) and
what the screen looked like before each one and at the end. A replay runs a step only in the same
app and window, on a screen that says what it said then, with every switch in the same position;
anything else hands the device over to the model. It is never proof that the goal is reached: ``goal`` compares the screens.

A goal keeps a few flows, told apart by the screen they start on: another device, language or
version of the app starts on another screen and gets a flow of its own."""

from __future__ import annotations

import dataclasses
import hashlib
import json
import os
import pathlib
import shlex
from collections.abc import Sequence

from tap_e2e import NodeFlag, ScreenNode, ScreenSnapshot, WindowKind

from . import render
from .steps import MAX_STEPS, Ran, parse
from .targets import UsageError, parse_target

FORMAT = "tap-flow/5"
ALIKE = 0.6
"""How many of the controls must be there for a screen to be the same one, whatever it says now."""

KEPT = 5
"""How many flows a goal keeps, the newest ones."""
# What may have been done on a page for it to count as only looked at.
_LOOKING = frozenset({"scroll", "fling", "scroll-until", "wait", "settle"})
ANY_WORDS = _LOOKING | {"app"}
"""Steps a replay runs whatever the screen says now: they press nothing on it."""

_BARS = (WindowKind.STATUS_BAR, WindowKind.NAVIGATION_BAR, WindowKind.INPUT_METHOD)


@dataclasses.dataclass(frozen=True)
class Face:
    """What a screen looked like: the window in front, its controls, the switches' positions and
    everything it said."""

    window: tuple[str, ...]
    """The app and whether it is a popup; from a server that does not say, every app that shows."""
    controls: tuple[str, ...]
    switches: tuple[str, ...]
    text: tuple[str, ...]
    """In the order of the screen, each with the id of the node that says it: which of two names is the
    sender's and which the recipient's shows in nothing else."""

    @staticmethod
    def of(screen: ScreenSnapshot) -> Face:
        controls, switches, text = [], [], []
        front = screen.front
        packages = sorted({node.window_package for node in screen.nodes if node.window_kind not in _BARS})
        window = (*packages,) if front is None else (front.package_name, "popup" if front.popup else "page")
        context = render.contexts(screen)
        for node in screen.nodes:
            if node.window_kind in _BARS:
                continue
            says = () if node.password else (node.text or "", node.content_description or "")
            if node.interactive:
                name = "|".join((node.class_name or "", node.resource_name or "", *says, context.get(node.ref, "")))
                controls.append(name)
                if NodeFlag.CHECKABLE in node.flags:
                    switches.append(f"{name}|{'on' if NodeFlag.CHECKED in node.flags else 'off'}")
            who = node.resource_name or ""
            text.extend(f"{who}|{value}" for value in says if value)
            if not node.password:
                text.extend(f"{who}|{kind}: {value}" for kind, value in (("hint", node.hint), ("error", node.error)) if value)
            if NodeFlag.SELECTED in node.flags:
                text.append(f"selected: {who}|{'|'.join(says)}")
        return Face(window, tuple(controls), tuple(switches), tuple(text))

    def elsewhere(self, then: Face) -> str | None:
        """Why this is not the screen ``then`` was; None when it is, though it may say something else."""
        if self.window != then.window:
            return "the window in front is not the one the saved steps were made on"
        mine, theirs = set(self.controls), set(then.controls)
        if len(mine & theirs) < ALIKE * max(1, min(len(mine), len(theirs))):
            return "this screen is not the one the saved steps were made on"
        if set(self.switches) != set(then.switches):
            return "a switch is not in the position it was in when the steps were saved"
        return None

    def differs(self, then: Face) -> str | None:
        """Why an input made for ``then`` should not be sent here; None when it may. The words count:
        a dialog with the same buttons can ask about another amount or another file."""
        if (problem := self.elsewhere(then)) is not None:
            return problem
        if self.text != then.text:
            return "this screen does not say what it said when the steps were saved"
        return None


@dataclasses.dataclass(frozen=True)
class Flow:
    goal: str
    app: str | None
    steps: tuple[str, ...]
    before: tuple[Face, ...]
    end: Face
    answer: str
    settled: bool = True
    """The end screen of a replay is enough to repeat the answer. False when the answer was read
    from a picture, a detour was left out and these steps have not passed a check yet, or a step showed no effect."""

    def starts_on(self, screen: ScreenSnapshot) -> bool:
        return Face.of(screen).elsewhere(self.before[0]) is None


def _quote(value: str) -> str:
    return value.replace("\\", "\\\\").replace(",", "\\,")


def durable(node: ScreenNode, screen: ScreenSnapshot) -> str | None:
    """A written selector that matches only ``node`` on ``screen``: its id, or what it, its hint or
    a row's first label says. None when nothing about it is its own."""
    package = _quote(node.window_package)

    def alone(matches) -> bool:
        return sum(1 for other in screen.nodes if other.window_package == node.window_package and matches(other)) == 1

    name, says, described = node.resource_name, node.text, node.content_description
    if node.password or NodeFlag.EDITABLE in node.flags:
        says = None  # it changes with every fill
    if name and alone(lambda n: n.resource_name == name):
        return f"id={_quote(name)},pkg={package}"
    if says and alone(lambda n: n.text == says):
        return f"text={_quote(says)},pkg={package}"
    if node.hint and alone(lambda n: n.hint == node.hint):
        return f"hint={_quote(node.hint)},pkg={package}"
    if described and alone(lambda n: n.content_description == described):
        return f"desc={_quote(described)},pkg={package}"
    if name and says and alone(lambda n: n.resource_name == name and n.text == says):
        return f"id={_quote(name)},text={_quote(says)},pkg={package}"
    if NodeFlag.SCROLLABLE in node.flags:
        return None
    # A row without words of its own: its label, which a tap lands on inside the row.
    start = next((i for i, other in enumerate(screen.nodes) if other is node), len(screen.nodes))
    for inner in screen.nodes[start + 1:]:
        if inner.depth <= node.depth:
            break
        if inner.interactive:
            continue
        label, picture = inner.text, inner.content_description
        if label and not inner.password and alone(lambda n, label=label: n.text == label):
            return f"text={_quote(label)},pkg={package}"
        if picture and alone(lambda n, picture=picture: n.content_description == picture):
            return f"desc={_quote(picture)},pkg={package}"
    return None


def _line(ran: Ran) -> str | None:
    """The step without refs; None when one of them has no selector of its own."""
    step = ran.step
    if not step.refs:
        return step.line
    if ran.before is None:
        return None
    nodes = {node.ref: node for node in ran.before.nodes}
    words = shlex.split(step.line)
    for name in ("target", "destination"):
        value = getattr(step.args, name, None)
        ref = parse_target(value).ref if isinstance(value, str) else None
        if ref is None:
            continue
        found = durable(nodes[ref], ran.before) if ref in nodes else None
        if found is None or words.count(value) != 1:
            return None
        words[words.index(value)] = found
    return shlex.join(words)


def _secret(ran: Ran) -> bool:
    """It typed something marked secret, or anything at all where a password is asked for."""
    if ran.step.args.verb not in ("fill", "type"):
        return False
    return ran.step.args.sensitive or ran.before is None or any(node.password for node in ran.before.nodes)


def _direct(ran: Sequence[Ran]) -> list[Ran]:
    """The steps without the detours: a page that was opened, only looked at, and left with Back to
    the very screen it was opened from. A second tap on it may have been the point of going there,
    so such a page stays. A detour inside another is taken out first."""
    kept: list[Ran] = []
    for step in ran:
        kept.append(step)
        while True:
            again = _detour(kept)
            if again is None:
                break
            del kept[again:-1]
    return kept


def _detour(kept: Sequence[Ran]) -> int | None:
    """Where the detour starts that ended just before the last step."""
    if len(kept) < 3 or kept[-1].before is None:
        return None
    back = kept[-2].step.args
    if back.verb != "key" or back.name != "back":
        return None
    index = len(kept) - 3
    while index > 0 and kept[index].step.args.verb in _LOOKING:
        index -= 1
    opened = kept[index]
    if opened.step.args.verb != "tap" or opened.before is None or Face.of(opened.before) != Face.of(kept[-1].before):
        return None
    return index


def flow(goal: str, app: str | None, ran: Sequence[Ran], end: ScreenSnapshot, answer: str, *, pictured: bool = False) -> Flow | None:
    """What a finished goal leaves for the next run; None when its steps cannot be repeated: one
    typed a secret, or acted on a node that only its place in the screen tells apart. ``pictured``:
    the model looked at a screenshot, which says more than the screens kept here."""
    if any(_secret(r) for r in ran):
        return None
    every, ran = len(ran), _direct(ran)
    if not ran or len(ran) > MAX_STEPS or any(r.before is None for r in ran):
        return None
    lines = [_line(r) for r in ran]
    if None in lines:
        return None
    return Flow(goal, app, tuple(lines), tuple(Face.of(r.before) for r in ran if r.before), Face.of(end), answer,  # type: ignore[arg-type]
                settled=not pictured and len(ran) == every and not any(r.idle for r in ran))


class Flows:
    """The saved flows of one agent directory: private files, one per goal and app."""

    def __init__(self, directory: pathlib.Path):
        self.directory = directory

    def _path(self, goal: str, app: str | None) -> pathlib.Path:
        # The goal exactly as written: case and spaces can be part of what is to be typed.
        key = json.dumps([goal, app or ""])
        return self.directory / f"{hashlib.sha256(key.encode()).hexdigest()[:32]}.json"

    def load(self, goal: str, app: str | None) -> list[Flow]:
        """The goal's flows, the newest first; a file this version cannot read counts as none."""
        def face(value: dict) -> Face:
            return Face(**{key: tuple(items) for key, items in value.items()})

        try:
            data = json.loads(self._path(goal, app).read_text(encoding="utf-8"))
            if (data["format"], data["goal"], data["app"]) != (FORMAT, goal, app):
                return []
            found = [
                Flow(goal, app, tuple(one["steps"]), tuple(map(face, one["before"])), face(one["end"]), one["answer"], one["settled"] is True)
                for one in data["flows"]
            ]
            for one in found:
                if len(one.before) != len(parse(one.steps)):
                    return []
            return found
        except (OSError, ValueError, KeyError, TypeError, AttributeError, UsageError):
            return []

    def save(self, saved: Flow, *, instead_of: Flow | None = None) -> None:
        """Puts ``saved`` first, in place of ``instead_of`` and of a flow that starts on the same screen."""
        others = [
            one for one in self.load(saved.goal, saved.app)
            if one != instead_of and one.before[0].elsewhere(saved.before[0]) is not None
        ]
        self._write(saved.goal, saved.app, [saved, *others][:KEPT])

    def forget(self, gone: Flow) -> None:
        self._write(gone.goal, gone.app, [one for one in self.load(gone.goal, gone.app) if one != gone])

    def _write(self, goal: str, app: str | None, flows: Sequence[Flow]) -> None:
        path = self._path(goal, app)
        if not flows:
            path.unlink(missing_ok=True)
            return
        self.directory.mkdir(parents=True, exist_ok=True, mode=0o700)
        temporary = path.with_suffix(f".{os.getpid()}.partial")
        kept = [{key: value for key, value in dataclasses.asdict(one).items() if key not in ("goal", "app")} for one in flows]
        with open(os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), "w", encoding="utf-8") as out:
            json.dump({"format": FORMAT, "goal": goal, "app": app, "flows": kept}, out, ensure_ascii=False)
        os.replace(temporary, path)
