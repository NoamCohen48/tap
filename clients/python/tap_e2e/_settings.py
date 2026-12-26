"""``Device.temporary_settings``."""
# pyright: reportAttributeAccessIssue=false

from __future__ import annotations

import logging
from collections.abc import Callable, Iterator
from contextlib import contextmanager
from typing import TYPE_CHECKING

from .errors import SettingsRestorationError

if TYPE_CHECKING:
    from .device import Device

_log = logging.getLogger("tap_e2e.device")


@contextmanager
def temporary(
    device: Device, dark_mode: bool | None, font_scale: float | None, animations: bool | None
) -> Iterator[None]:
    """Sets what is not None for the block and restores it afterwards, whatever happened."""
    if dark_mode is None and font_scale is None and animations is None:
        raise ValueError("set at least one of dark_mode, font_scale or animations")
    if dark_mode is not None and not isinstance(dark_mode, bool):
        raise TypeError("dark_mode must be a bool")
    if animations is not None and not isinstance(animations, bool):
        raise TypeError("animations must be a bool")
    if font_scale is not None and not 0.5 <= font_scale <= 2.0:
        raise ValueError("font_scale must be 0.5 to 2.0")

    before = device.info()
    changes: list[tuple[str, Callable[[], None], Callable[[], None]]] = []
    if animations is not None:
        changes.append((
            "animations",
            lambda: device.set_animations(animations),
            lambda: device.set_animations(before.animations_enabled),
        ))
    if dark_mode is not None:
        changes.append((
            "dark_mode",
            lambda: device.set_dark_mode(dark_mode),
            lambda: device.set_dark_mode(before.dark_mode),
        ))
    if font_scale is not None:
        changes.append((
            "font_scale",
            lambda: device.set_font_scale(font_scale),
            lambda: device.set_font_scale(before.font_scale),
        ))

    attempted: list[tuple[str, Callable[[], None]]] = []
    primary: BaseException | None = None
    try:
        for name, apply, restore in changes:
            # A setter can mutate the device before failing its read-back or transport.
            attempted.append((name, restore))
            apply()
        yield
    except BaseException as error:
        primary = error
        raise
    finally:
        failures: list[tuple[str, BaseException]] = []
        for name, restore in reversed(attempted):
            try:
                restore()
            except BaseException as error:
                failures.append((name, error))
        if failures:
            restoration = SettingsRestorationError(failures)
            if primary is None:
                raise restoration from failures[0][1]
            # Retain failures from inner scopes when the same exception crosses nesting.
            previous = getattr(primary, "settings_restoration_error", None)
            if isinstance(previous, SettingsRestorationError):
                restoration = SettingsRestorationError((*previous.failures, *failures))
            primary.settings_restoration_error = restoration
            if hasattr(primary, "add_note"):
                primary.add_note(str(SettingsRestorationError(failures)))
            else:
                _log.error("%s", restoration)
