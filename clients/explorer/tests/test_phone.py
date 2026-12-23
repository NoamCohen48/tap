"""What the crawler's hands do by themselves, before it chooses anything."""

from __future__ import annotations

from types import SimpleNamespace

from tap_e2e import Bounds, NodeChange, NodeFlag, ScreenNode, WindowKind, text
from tap_explorer.crawler.phone import _tip


def node(label: str, name: str, window: int, *flags: NodeFlag) -> ScreenNode:
    return ScreenNode(
        ref=name,
        depth=1,
        window_package="android",
        class_name="android.widget.TextView",
        resource_name=f"android:id/{name}",
        text=label,
        content_description=None,
        hint=None,
        bounds=Bounds(0, 0, 100, 100),
        flags=frozenset(flags),
        password=False,
        interactive=bool(flags),
        selector=text(label),
        by_index=False,
        change=NodeChange.UNCHANGED,
        showing_hint=False,
        window_index=window,
        window_kind=WindowKind.APPLICATION,
    )


def test_androids_tip_over_a_full_screen_app_is_closed_with_its_own_button() -> None:
    button = node("OK", "ok", 1, NodeFlag.CLICKABLE)
    title = node("Viewing full screen", "immersive_cling_title", 0)
    got_it = node("Got it", "ok", 0, NodeFlag.CLICKABLE)

    assert _tip(SimpleNamespace(nodes=(button, title, got_it))) == text("Got it")
    assert _tip(SimpleNamespace(nodes=(button,))) is None
