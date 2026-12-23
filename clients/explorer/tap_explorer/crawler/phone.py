"""The crawler's hands on a real emulator: public calls of the Tap server, nothing else."""

from __future__ import annotations

import time
from collections.abc import Callable
from typing import TypeVar

from tap_e2e import (
    AppDeath,
    CommandError,
    Device,
    Direction,
    ErrorCode,
    InputOutcome,
    NodeFlag,
    PermissionChoice,
    ScreenSnapshot,
    Selector,
    TapError,
    WaitTimeoutError,
    WindowKind,
)
from tap_e2e.client import mapped_errors
from tap_e2e.proto import app_map_pb2 as app_map
from tap_e2e.proto import app_map_pb2_grpc, history_pb2

from .controls import view
from .loop import Covered, NotKnown, NotSent, Permission, Seen
from .rules import Rules

T = TypeVar("T")

STILL_FOR = 0.4
STILL_WITHIN = 4.0
CHANGE_WITHIN = 2.0
"""A tap shows late in what Android tells about the screen: over a second on a slow emulator."""
PROMPT_WITHIN = 0.5
NO_INPUT = frozenset(
    {
        ErrorCode.NOT_FOUND,
        ErrorCode.AMBIGUOUS,
        ErrorCode.NOT_INTERACTABLE,
        ErrorCode.STALE_BEFORE_INPUT,
        ErrorCode.ACTION_REJECTED,
        ErrorCode.UNSUPPORTED,
        ErrorCode.INVALID_SELECTOR,
    }
)
DENY = (PermissionChoice.DENY, PermissionChoice.DENY_AND_DONT_ASK_AGAIN)
ALLOW = (
    PermissionChoice.ALLOW_FOREGROUND_ONLY,
    PermissionChoice.ALLOW,
    PermissionChoice.ALLOW_ALL,
    PermissionChoice.ALLOW_ONE_TIME,
)


class Emulator:
    """One app on one attached device whose screens are kept in history."""

    def __init__(
        self, device: Device, package: str, activity: str | None, rules: Rules
    ) -> None:
        self.device = device
        self.app = device.app(package)
        self.activity = activity
        self.rules = rules
        self.maps = app_map_pb2_grpc.AppMapServiceStub(device.client.channel)
        self.sessions = history_pb2.HistorySelection(
            connection_ids=[device.owner_connection.id]
        )
        self._deaths = device.death_sequence()
        self._shape: list[tuple[object, ...]] = []

    def look(self) -> Seen:
        snapshot = self._read()
        if any(node.window_kind is WindowKind.INPUT_METHOD for node in snapshot.nodes):
            # It covers what the crawler would tap.
            self.device.hide_keyboard()
            snapshot = self._read()
        tip = _tip(snapshot)
        if tip:
            try:
                _sent(self.device.screen.element(tip).tap)
            except (NotSent, NotKnown):
                pass
            snapshot = self._read()
        with mapped_errors():
            place = self.maps.LocateScreen(
                app_map.LocateScreenRequest(
                    client_connection_id=self.device.owner_connection.id,
                    attached_device_id=self.device.attached_device_id,
                    snapshot_id=snapshot.snapshot_id,
                    selection=self.sessions,
                    package_name=self.app.package_name,
                ),
                timeout=30,
            )
        if not place.screen_id:
            return Seen("", other_app=place.other_package)
        return Seen(
            place.screen_id,
            view(
                snapshot.nodes,
                self.app.package_name,
                snapshot.display_width,
                snapshot.display_height,
                self.rules,
            ),
        )

    def _read(self) -> ScreenSnapshot:
        """The screen after an input: it first has to change, unless it does not, then to stay."""
        before = self._shape
        end = time.monotonic() + CHANGE_WITHIN
        while True:
            self._still()
            snapshot = self.device.screen_snapshot()
            shape = _shape(snapshot)
            late = time.monotonic() > end
            if shape == self._shape and (shape != before or late):
                return snapshot
            if late and time.monotonic() > end + STILL_WITHIN:
                return snapshot
            self._shape = shape

    def _still(self) -> None:
        try:
            self.app.await_settled(STILL_FOR, STILL_WITHIN)
        except (WaitTimeoutError, CommandError):
            # A screen that never stops, or another app: what shows is read as it is.
            pass

    def start(self) -> None:
        self.app.cold_launch(self.activity)

    def back(self) -> None:
        _sent(self.device.press_back)

    def tap(self, target: Selector) -> None:
        _sent(self.app.element(target).tap)

    def long_press(self, target: Selector) -> None:
        _sent(self.app.element(target).long_tap)

    def fill(self, target: Selector, value: str, sensitive: bool) -> None:
        element = self.app.element(target)
        _sent(lambda: element.set_text(value, sensitive=sensitive))

    def scroll(self, target: Selector) -> bool:
        element = self.app.element(target)
        moved = _sent(lambda: element.scroll(Direction.DOWN))
        return moved.can_scroll_more is not False

    def answer_permission(self, allow: bool) -> Permission | None:
        try:
            prompt = self.device.await_permission_prompt(PROMPT_WITHIN)
        except (WaitTimeoutError, CommandError):
            return None
        # An app that asks for something the run may not give is refused, not left waiting.
        wanted = (*ALLOW, *DENY) if allow else DENY
        choice = next((choice for choice in wanted if choice in prompt.choices), None)
        if choice is None:
            return None
        question = _question(self.device.screen_snapshot(), prompt.package_name)
        self.device.choose_permission(choice)
        return Permission(question, choice in ALLOW)

    def crash(self) -> str | None:
        deaths: list[AppDeath] = self.device.app_deaths(
            self._deaths, self.app.package_name
        )
        if not deaths:
            return None
        self._deaths = deaths[-1].sequence
        what = f"{deaths[0].exception_class}: {deaths[0].message}".strip(": ")
        return what.splitlines()[0] if what else deaths[0].summary


def _tip(snapshot: ScreenSnapshot) -> Selector | None:
    """The "Got it" of what Android itself says once, over the first full-screen app of a device.
    Nothing of the app shows behind it."""
    for node in snapshot.nodes:
        if (node.resource_name or "").endswith(":id/immersive_cling_title"):
            return next(
                (
                    other.selector
                    for other in snapshot.nodes
                    if other.window_index == node.window_index
                    and NodeFlag.CLICKABLE in other.flags
                    and not other.by_index
                ),
                None,
            )
    return None


def _question(snapshot: ScreenSnapshot, package: str) -> str:
    """What a permission dialog asks, in the device's language."""
    return next(
        (
            " ".join(node.text.split())
            for node in snapshot.nodes
            if node.window_package == package
            and node.text
            and (node.resource_name or "").endswith(":id/permission_message")
        ),
        "a permission",
    )


def _shape(snapshot: ScreenSnapshot) -> list[tuple[object, ...]]:
    """What shows, without texts: a clock or a player changes those all the time."""
    return [
        (node.window_package, node.class_name, node.resource_name, node.depth, node.flags)
        for node in snapshot.nodes
        if node.window_kind is not WindowKind.STATUS_BAR
    ]


def _sent(command: Callable[[], T]) -> T:
    """Runs an input; an error says whether the app can have got it."""
    try:
        return command()
    except CommandError as error:
        if error.input_outcome is InputOutcome.NOT_SENT or error.code in NO_INPUT:
            refusal = Covered if error.detail == "OBSCURED" else NotSent
            raise refusal(_short(error)) from error
        raise NotKnown(_short(error)) from error


def _short(error: TapError) -> str:
    if isinstance(error, CommandError):
        detail = f"/{error.detail}" if error.detail else ""
        return f"{error.code.value}{detail}"
    return str(error).splitlines()[0]
