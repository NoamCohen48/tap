"""What an element looks like, and which part of a selector ruled it out."""

from __future__ import annotations

import enum
from dataclasses import dataclass

from ._input import StandardAction


class RangeType(enum.Enum):
    """How a range node counts its value."""

    INT = "INT"
    FLOAT = "FLOAT"
    PERCENT = "PERCENT"
    UNKNOWN = "UNKNOWN"


@dataclass(frozen=True)
class Range:
    """A range node's (SeekBar, Slider, RatingBar, ProgressBar) value and bounds, in its own
    units (``Element.set_progress``)."""

    type: RangeType
    min: float
    max: float
    current: float


@dataclass(frozen=True)
class Bounds:
    """A node's bounds in screen pixels."""

    left: int
    top: int
    right: int
    bottom: int

    @property
    def width(self) -> int:
        return self.right - self.left

    @property
    def height(self) -> int:
        return self.bottom - self.top

    @property
    def center(self) -> tuple[int, int]:
        return (self.left + self.right) // 2, (self.top + self.bottom) // 2


def _quote(value: str) -> str:
    return '"' + value.replace("\\", "\\\\").replace('"', '\\"') + '"'


@dataclass(frozen=True)
class NarrowingPart:
    """One part of a selector that matched nothing (``SelectorNarrowing.parts``): an operand of
    its top-level and, such as ``text("Pay")``, ``clickable()`` or the ``app("com.shop")`` scope
    ``App.element`` adds."""

    part: str
    """The part in builder syntax."""
    alone: int
    """Nodes this part matches by itself (capped at 1000)."""
    without: int
    """Nodes every other part matches (capped at 1000). Above zero, this part is what rules those
    nodes out."""
    near_misses: tuple[str, ...]
    """Up to 3 values those nodes have for this part's property (text, description, hint, class,
    package or resource name); empty for flags and relations."""


@dataclass(frozen=True)
class SelectorNarrowing:
    """Why a selector found no node (``CommandError.narrowing``, ``WaitTimeoutError.narrowing``),
    read once on the device right after the failure."""

    selector: str
    """The selector in builder syntax."""
    matches: int
    """Nodes the selector matches with its ``first()`` / ``at(n)`` ignored (capped at 1000)."""
    needed: int
    """Matches the pick needs: ``n + 1`` for ``at(n)``, otherwise 1."""
    parts: tuple[NarrowingPart, ...]
    """With no match and several parts: each part, in order. Otherwise empty."""

    def explain(self) -> str:
        """The narrowing as indented lines, as error messages show it."""
        if self.matches > 0:
            nodes = "1 node matches" if self.matches == 1 else f"{self.matches} nodes match"
            return f"only {nodes} {self.selector}; its pick needs {self.needed}"
        lines = [f"no node matches {self.selector}"]
        if self.parts:
            lines[0] += "; each part:"
        for part in self.parts:
            seen = ", ".join(_quote(value) for value in part.near_misses)
            line = f"  {part.part}: {part.alone} alone, {part.without} without it"
            lines.append(line + (f" (seen: {seen})" if seen else ""))
        return "\n".join(lines)


@dataclass(frozen=True)
class ConditionPart:
    """One part of a state wait's condition at its timeout (``WaitTimeoutError.condition_parts``):
    an operand of the condition's top-level ``&`` / ``|``, or the whole condition."""

    part: str
    """The part in builder syntax, such as ``text("Pay")`` or ``enabled()``."""
    holds: bool
    """Whether it held on the node after the deadline."""
    observed: str | None
    """What the node had for a property or flag part, such as ``"Paying…"`` or ``False``; None
    for relations and combinations."""


@dataclass(frozen=True)
class ElementSnapshot:
    """The state of one node at one instant (``Element.snapshot()``). Text properties are None
    when the node has none. ``text`` is the raw accessibility text: on API 26+ an empty field
    reports its hint there and ``showing_hint`` is True."""

    class_name: str | None
    package_name: str | None
    resource_name: str | None
    text: str | None
    content_description: str | None
    hint: str | None
    bounds: Bounds
    checkable: bool
    checked: bool
    clickable: bool
    enabled: bool
    focusable: bool
    focused: bool
    long_clickable: bool
    scrollable: bool
    selected: bool
    child_count: int
    showing_hint: bool
    actions: tuple[StandardAction, ...] = ()
    """The standard actions the node offers (``Element.perform_action``)."""
    custom_actions: tuple[str, ...] = ()
    """The labels of the custom actions the node offers (``Element.perform_custom_action``)."""
    range: Range | None = None
    """The node's range, when it is a range node (``Element.set_progress``)."""
    editable: bool = False
    """Editable text (``isEditable``), whatever its class."""
    web: bool = False
    """Part of a web page. ``checked`` then says nothing, and a cover inside the page is not seen
    (``docs/guide/web-views.md``)."""
