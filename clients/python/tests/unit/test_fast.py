"""``fast`` on every call that it makes quicker, and off unless it is asked for."""

import inspect

import pytest  # pyright: ignore[reportMissingImports]  # Installed in the test venv.

from tap_e2e import AsyncElement, CommandError, Device, Direction, Element, Elements, Key, PermissionChoice, StandardAction, TapClient, res, text
from tap_e2e import _gen as pb
from tap_e2e.device import _fast_device_commands

from .conftest import TOKEN

OTHER = res("other")
ELEMENT_CALLS = {
    "exists": (), "count": (), "is_reachable": (), "snapshot": (), "text": (), "is_enabled": (), "is_checked": (), "tap": (), "triple_tap": (),
    "long_tap": (), "double_tap": (), "tap_outside_panel": (), "ime_action": (), "perform_action": (StandardAction.EXPAND,),
    "perform_custom_action": ("Archive",), "set_progress": (1.0,), "drag_to": (OTHER,), "pinch_open": (), "pinch_close": (),
    "fling": (Direction.DOWN,), "set_text": ("new",), "type_text": ("new",), "clear_text": (), "swipe": (Direction.UP,), "scroll": (Direction.DOWN,),
    "scroll_until": (OTHER,),
}
WAITS = {
    "visible": (), "one": (), "reachable": (), "gone": (), "until": (text("new"),), "enabled": (), "disabled": (), "checked": (), "unchecked": (),
    "focused": (), "text_equals": ("new",), "text_contains": ("new",), "count": (1,),
}
DEVICE_CALLS = {
    "press_back": (), "press_home": (), "press_key": (Key.ENTER,), "long_press_key": (Key.ENTER,), "type_text": ("new",), "hide_keyboard": (),
    "await_permission_prompt": (), "choose_permission": (PermissionChoice.ALLOW,),
}


@pytest.fixture
def device(fake):
    with TapClient.create(fake.address, TOKEN) as client, client.connect("fast") as connection:
        yield connection.attach_device("emulator-5554")


@pytest.fixture
def sent(fake):
    """The commands sent. A target is absent until the first scroll."""
    commands = []

    def respond(command):
        commands.append(command)
        scrolled = any(one.HasField("scroll") for one in commands)
        if command.HasField("exists"):
            return pb.CommandResult(bool=scrolled or command.exists.selector == res("list")._proto)
        if command.HasField("snapshots"):
            return pb.CommandResult(snapshots=pb.ElementSnapshotList(elements=[pb.ElementSnapshot(text=str(len(commands)))]))
        return None

    fake.devices.responder = respond
    return commands


def _is_fast(commands, call, *args, **options):
    for fast in (False, True):
        commands.clear()
        call(*args, **options, **({"fast": True} if fast else {}))
        assert commands and all(command.fast is fast for command in commands), (call, fast, commands)


@pytest.mark.parametrize("name", ELEMENT_CALLS)
def test_an_element_call(device, sent, name):
    _is_fast(sent, getattr(device.screen.element(res("list")), name), *ELEMENT_CALLS[name])


@pytest.mark.parametrize("name", DEVICE_CALLS)
def test_a_device_call(device, sent, name):
    _is_fast(sent, getattr(device, name), *DEVICE_CALLS[name])


@pytest.mark.parametrize("name", WAITS)
def test_a_wait(device, sent, name):
    for start in (device.screen.wait, device.app("com.example").wait):
        _is_fast(sent, lambda start=start, **fast: getattr(start(OTHER, **fast), name)(*WAITS[name]))
    _is_fast(sent, lambda **fast: getattr(device.screen.element(OTHER).wait(**fast).stable_for(0.1), name)(*WAITS[name]))


def test_collections_and_scans(device, sent):
    rows = device.screen.elements(OTHER)
    _is_fast(sent, rows.snapshots)
    _is_fast(sent, rows.texts)
    _is_fast(sent, device.screen.element(res("list")).scan, OTHER, lambda row: row.text, max_scrolls=1, max_items=9, timeout=5)
    assert [command.WhichOneof("op") for command in sent] == ["snapshot", "snapshots", "scroll", "snapshot", "snapshots"]


def test_every_call_that_looks_an_element_up_has_it():
    derived = {"descendant", "child", "first", "at"}
    for kind, known in ((Element, {*ELEMENT_CALLS, "wait", "scan"}), (Elements, {"snapshots", "texts"}), (AsyncElement, {"tap", "exists", "text"})):
        calls = {name for name, _ in inspect.getmembers(kind, inspect.isfunction) if not name.startswith("_")} - derived
        assert calls == known
    for kind, names in ((Element, {*ELEMENT_CALLS, "wait", "scan"}), (Device, DEVICE_CALLS), (AsyncElement, {"tap", "exists", "text"})):
        for name in names:
            assert inspect.signature(getattr(kind, name)).parameters["fast"].default is False, name


def test_a_block_makes_what_is_sent_in_it_fast(device, sent):
    element = device.screen.element(OTHER)
    with _fast_device_commands():
        element.tap()
    element.tap()
    assert [command.fast for command in sent] == [True, False]


def test_a_fast_input_still_needs_one_match(fake, device):
    fake.devices.responder = lambda command: pb.CommandResult(error=pb.Error(code=pb.ERR_AMBIGUOUS))
    with pytest.raises(CommandError, match="AMBIGUOUS"):
        device.screen.element(OTHER).tap(fast=True)
