"""Whether the inputs sent now skip UiAutomator's idle wait."""

from __future__ import annotations

from collections.abc import Iterator
from contextlib import contextmanager
from contextvars import ContextVar

_responsive_ui: ContextVar[bool] = ContextVar("tap_responsive_ui", default=False)
_RESPONSIVE_OPERATIONS = {
    "tap", "set_text", "scroll", "long_tap", "double_tap", "multi_tap", "hold", "tap_outside_panel", "drag",
    "swipe", "fling", "pinch", "type_text", "clear_text", "perform_accessibility_action", "perform_ime_action", "set_progress",
    "snapshots",
}


@contextmanager
def _responsive_device_commands() -> Iterator[None]:
    """Inputs sent within skip UiAutomator's idle wait. For a caller that has itself seen the
    controls stand still (Tap Agent)."""
    token = _responsive_ui.set(True)
    try:
        yield
    finally:
        _responsive_ui.reset(token)
