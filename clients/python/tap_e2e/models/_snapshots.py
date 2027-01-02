"""The screen as ref-addressed nodes."""

from __future__ import annotations

import enum
from dataclasses import dataclass
from typing import TYPE_CHECKING

from ._elements import Bounds
from ._input import StandardAction

if TYPE_CHECKING:
    from ..selectors import Selector


class NodeFlag(enum.Enum):
    """A boolean property of a node; ``ScreenNode.flags`` holds the ones that are true."""

    ENABLED = "ENABLED"
    CHECKED = "CHECKED"
    CHECKABLE = "CHECKABLE"
    CLICKABLE = "CLICKABLE"
    FOCUSED = "FOCUSED"
    FOCUSABLE = "FOCUSABLE"
    LONG_CLICKABLE = "LONG_CLICKABLE"
    SCROLLABLE = "SCROLLABLE"
    SELECTED = "SELECTED"
    EDITABLE = "EDITABLE"
    """Editable text (``isEditable``), whatever its class."""


class NodeChange(enum.Enum):
    """A ``ScreenNode`` against the previous snapshot of the same attached device. ``NONE``:
    there was no previous snapshot."""

    NONE = "NONE"
    ADDED = "ADDED"
    UNCHANGED = "UNCHANGED"
    REMOVED = "REMOVED"


class WindowKind(enum.Enum):
    """What a ``ScreenNode``'s window is, as the server decides it for every client.
    ``APPLICATION`` .. ``MAGNIFICATION_OVERLAY`` are Android's window types; ``STATUS_BAR`` and
    ``NAVIGATION_BAR`` are the system bars (a SystemUI window along one whole display edge, at most
    64 dp thick); the shade, volume panel and system dialogs are ``SYSTEM``. ``UNKNOWN``: the driver
    did not say, or a kind this client does not know."""

    APPLICATION = "APPLICATION"
    INPUT_METHOD = "INPUT_METHOD"
    SYSTEM = "SYSTEM"
    ACCESSIBILITY_OVERLAY = "ACCESSIBILITY_OVERLAY"
    SPLIT_SCREEN_DIVIDER = "SPLIT_SCREEN_DIVIDER"
    MAGNIFICATION_OVERLAY = "MAGNIFICATION_OVERLAY"
    STATUS_BAR = "STATUS_BAR"
    NAVIGATION_BAR = "NAVIGATION_BAR"
    UNKNOWN = "UNKNOWN"


class SelectorKind(enum.Enum):
    """How a ``SelectorCandidate`` singles out its node. ``PLAIN``: one property (resource id,
    text, description or hint); ``COMBINED``: two of the node's own properties; ``ANCESTOR``: a
    property plus an ancestor it sits under; ``BY_INDEX``: an index pick, right for this dump but
    fragile if the screen reorders. ``UNKNOWN``: a kind this client does not know."""

    PLAIN = "PLAIN"
    COMBINED = "COMBINED"
    ANCESTOR = "ANCESTOR"
    BY_INDEX = "BY_INDEX"
    UNKNOWN = "UNKNOWN"


@dataclass(frozen=True)
class ScreenNode:
    """One visible node of a ``ScreenSnapshot``, in dump (pre-order) order.

    ``ref`` (``e<N>``) stays the same across snapshots while the node is unchanged and is never
    reused for another node. ``selector`` is one the daemon found to match only this node in the
    dump (None when there is none); ``by_index`` marks one that ends in an index pick, which is
    right for this dump but fragile if the screen reorders. ``window_package`` is the package of
    the window the node is in. ``interactive``: the node accepts input of its own: editable,
    clickable, long-clickable, checkable or scrollable, or it offers a custom action or a standard
    one that acts on it (focus, selection, copy and show-on-screen alone do not count); decided
    from the node, never its class."""

    ref: str
    depth: int
    window_package: str
    class_name: str | None
    resource_name: str | None
    text: str | None
    content_description: str | None
    hint: str | None
    bounds: Bounds
    flags: frozenset[NodeFlag]
    password: bool
    interactive: bool
    selector: Selector | None
    by_index: bool
    change: NodeChange
    candidates: tuple[SelectorCandidate, ...] = ()
    """Only from ``screen_snapshot(selector_candidates=True)``: every selector that matched only
    this node, best first (the first is ``selector``)."""
    showing_hint: bool = False
    """The field shows its hint rather than a value (``text`` then holds the hint)."""
    content_invalid: bool = False
    """The app marked the node's content invalid, e.g. a field that failed validation."""
    error: str | None = None
    """The error the app set on the node (``TextView.setError``), if any."""
    window_index: int = 0
    """One-based window ordinal in this dump, not a persistent window ID; zero if unknown."""
    window_kind: WindowKind = WindowKind.UNKNOWN
    """What the node's window is: an app, the keyboard, the status or navigation bar, …"""
    actions: tuple[StandardAction, ...] = ()
    """The standard actions the node offers that Tap can perform (``Element.perform_action``)."""
    custom_actions: tuple[str, ...] = ()
    """The labels of the custom actions the node offers (``Element.perform_custom_action``)."""
    web: bool = False
    """Part of a web page, its root included; the ``WebView`` around the page is not. Whether such a node is
    checked is not known, nor what covers it inside the page (``docs/guide/web-views.md``)."""


@dataclass(frozen=True)
class SelectorCandidate:
    """One selector that matched only its ``ScreenNode`` in the dump, and how it does so."""

    selector: Selector
    kind: SelectorKind


@dataclass(frozen=True)
class FrontWindow:
    """The window that is over the others (``ScreenSnapshot.front``): the smallest window of any app,
    or a system window that covers it, such as the notification shade. It goes by size, not by focus:
    one app of a split screen and a picture-in-picture window count as a popup."""

    package_name: str
    popup: bool
    """It is smaller than nine tenths of the display: a dialog, a menu or a sheet."""
    title: str | None = None
    """The text that names it on the screen, at most 50 characters: a dialog's or page's heading, or
    a menu's first entries. None when none stands out, such as on a page with only tabs and a list."""
    text: str | None = None
    """Of a popup, its other texts that are not a control, a field or a list row, one per line, at most
    1000 characters, and the title in full when it was cut: two dialogs can have one title and the
    same buttons."""
    moving: bool = False
    """It lies partly outside the display, as a page does while it slides in or out: its nodes are
    not where they will be. Android can report one position for much of a slide, so a second look
    at the same place does not mean that it stands still."""


@dataclass(frozen=True)
class ScreenSnapshot:
    """The visible screen as ref-addressed nodes (``Device.screen_snapshot()``). ``removed``
    lists the previous snapshot's nodes that are gone; their refs no longer resolve.
    ``snapshot_id`` increases per attached device."""

    snapshot_id: int
    nodes: tuple[ScreenNode, ...]
    removed: tuple[ScreenNode, ...]
    rotation: int
    display_width: int = 0
    """The display's width in pixels when the snapshot was taken, as rotated; 0 when unknown."""
    display_height: int = 0
    """The display's height in pixels, as rotated; 0 when unknown."""
    density_dpi: int = 0
    """The display density in dpi (160 = 1 px per dp); 0 when unknown."""
    front: FrontWindow | None = None
    """The window in front; None when no app's or system's window is, or an older server did not say."""

    def node(self, ref: str) -> ScreenNode | None:
        """The node with ``ref`` (with or without the leading ``@``), or None."""
        ref = ref.removeprefix("@")
        return next((n for n in self.nodes if n.ref == ref), None)
