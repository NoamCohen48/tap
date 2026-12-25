"""Wait error mapping, timeouts and detach state (PY-5, PY-6) over a fake server."""
# pyright: reportMissingImports=false

from __future__ import annotations

import datetime
import time

import grpc
import pytest  # type: ignore[import-not-found]

from tap_e2e import (
    AppVersion,
    ImageFormat,
    DeviceQuarantinedError,
    AppNotInstalledError,
    CommandError,
    DisplayRotation,
    ErrorCode,
    ForegroundActivity,
    Notification,
    FailureReason,
    LocationAccuracy,
    Orientation,
    PermissionChoice,
    PermissionPrompt,
    Range,
    RangeType,
    ServerError,
    StandardAction,
    TapError,
    TapClient,
    Toast,
    WaitReason,
    WaitTimeoutError,
    WifiError,
)
from tap_e2e import _gen as pb
from tap_e2e import DOWN, STARTS_WITH, Key, Long, enabled, res, text

from .conftest import TOKEN


@pytest.fixture
def device(fake):
    server = TapClient.create(fake.address, TOKEN)
    connection = server.connect("test")
    device = connection.attach_device("emulator-5554")
    yield device
    fake.devices.responder = None
    fake.devices.detach_error = None
    connection.close()
    server.close()


def _fail_with(fake, code: int, **details) -> None:
    def respond(command: pb.Command) -> pb.CommandResult | None:
        if command.HasField("device_info"):
            return None
        return pb.CommandResult(error=pb.Error(code=code, **details), duration_ms=5)

    fake.devices.responder = respond


WAITS = {
    "await_visible": lambda d: d.app("com.test").await_visible(),
    "await_screen_stable": lambda d: d.app("com.test").await_screen_stable(),
    "wait_visible": lambda d: d.screen.wait(text("x")).visible(),
    "wait_one": lambda d: d.app("com.test").wait(text("x")).one(),
    "wait_gone": lambda d: d.screen.wait(text("x")).gone(),
    "wait_state": lambda d: d.screen.wait(text("x")).enabled(),
    "wait_reachable": lambda d: d.screen.wait(text("x")).reachable(),
}


@pytest.mark.parametrize("wait", WAITS.values(), ids=WAITS.keys())
def test_only_wait_timeout_becomes_wait_timeout_error(fake, device, wait):
    _fail_with(fake, pb.ERR_WAIT_TIMEOUT)
    with pytest.raises(WaitTimeoutError):
        wait(device)
    for code in (pb.ERR_DRIVER_UNHEALTHY, pb.ERR_TRANSPORT_LOST, pb.ERR_INDETERMINATE):
        _fail_with(fake, code)
        with pytest.raises(CommandError) as info:
            wait(device)
        assert info.value.code.name == pb.ErrorCode.Name(code).removeprefix("ERR_")


def test_device_wait_timeouts_carry_the_reason_and_match_count(fake, device):
    from tap_e2e import WaitReason

    sent: list[pb.Command] = []
    detail = {"detail": "AMBIGUOUS", "match_count": 3}

    def respond(command: pb.Command) -> pb.CommandResult | None:
        if command.HasField("device_info"):
            return None
        sent.append(command)
        return pb.CommandResult(error=pb.Error(code=pb.ERR_WAIT_TIMEOUT, **detail))

    fake.devices.responder = respond
    with pytest.raises(WaitTimeoutError) as info:
        device.screen.wait(text("Row")).one()
    assert info.value.reason is WaitReason.AMBIGUOUS
    assert info.value.match_count == 3
    assert "AMBIGUOUS (3 matches)" in str(info.value)
    assert sent[-1].wait_visible.exactly_one

    detail = {"detail": "SOMETHING_NEW"}
    with pytest.raises(WaitTimeoutError) as info:
        device.screen.wait(text("Row")).visible()
    assert info.value.reason is None and info.value.match_count is None
    assert not sent[-1].wait_visible.exactly_one


def test_zero_timeout_is_not_replaced_by_the_default(fake, device):
    device._execute(0, device_info=pb.DeviceInfoQuery())
    device.dump_hierarchy(timeout=0)
    device._execute(None, device_info=pb.DeviceInfoQuery())
    assert [c.timeout_ms for c in fake.devices.commands] == [0, 0, 10_000]


def test_failed_detach_keeps_the_device_attached(fake, device):
    fake.devices.detach_error = grpc.StatusCode.UNAVAILABLE
    with pytest.raises(ServerError):
        device.detach()
    device.info()  # still usable: the flag was not set
    fake.devices.detach_error = None
    assert device.detach() is None
    assert device.detach() is None, "idempotent after success"
    assert fake.devices.detaches == ["attached-emulator-5554"] * 2
    with pytest.raises(TapError, match="detached"):
        device.info()


def test_wifi_sdk_uses_the_daemon_attachment_and_preserves_errors(fake, device):
    assert device.list_wifi_networks(saved=True) == "Lab Wi-Fi (saved)"
    assert device.scan_wifi(wait=True, timeout=1.5) == "Lab Wi-Fi (fresh)"
    assert device.scan_wifi() is None
    device.connect_wifi("Lab Wi-Fi", security="wpa2", password="testing-only", timeout=3)
    listing, scan, background, connection = fake.devices.wifi_requests
    assert listing.saved and scan.wait_timeout_ms == 1500
    assert not background.HasField("wait_timeout_ms")
    assert connection.verification_timeout_ms == 3000
    assert connection.password == "testing-only"
    for request in fake.devices.wifi_requests:
        assert request.attached_device_id == device.attached_device_id
        assert request.client_connection_id == device.owner_connection.id

    fake.devices.wifi_failure = (grpc.StatusCode.FAILED_PRECONDITION, pb.FAILURE_REASON_DEVICE_SETTING, "Wi-Fi is unavailable")
    with pytest.raises(WifiError, match="Wi-Fi is unavailable"):
        device.list_wifi_networks()
    with pytest.raises(ValueError, match="between 0.001 and 120"):
        device.scan_wifi(wait=True, timeout=float("inf"))
    fake.devices.wifi_failure = (grpc.StatusCode.INVALID_ARGUMENT, pb.FAILURE_REASON_INVALID_ARGUMENT, "password is required")
    with pytest.raises(ValueError, match="password is required"):
        device.connect_wifi("Lab Wi-Fi", security="wpa2")

    device.detach()
    for action in (device.list_wifi_networks, device.scan_wifi, lambda: device.connect_wifi("Lab Wi-Fi")):
        with pytest.raises(TapError, match="detached") as error:
            action()
        assert not isinstance(error.value, WifiError)


def test_an_app_says_its_version(fake, device):
    assert device.app("com.test").version() == AppVersion("4.2", 420)
    fake.apps.version = None
    assert device.app("com.test").version() is None


def test_every_call_on_a_device_names_the_owning_connection(fake, device):
    device.info()
    device.screenshot()
    device.driver_log()
    device.app("com.test").is_installed()
    device.app("com.test").force_stop()
    device.detach()
    assert [rpc for rpc, _ in fake.devices.owners] == [
        "execute",
        "screenshot",
        "driver_log",
        "detach",
    ]
    assert [rpc for rpc, _ in fake.apps.owners] == ["is_installed", "force_stop"]
    owner = device.owner_connection.id
    assert all(cid == owner for _, cid in fake.devices.owners + fake.apps.owners)
    assert fake.apps.force_stops[0].timeout_ms == 10_000


def test_attach_sends_no_lease_timeout_unless_waiting(fake, device):
    connection = device.owner_connection
    connection.attach_device("other", wait_for_device=5).detach()
    first, second = fake.devices.attach_requests
    assert not first.HasField("lease_timeout_ms")
    assert second.lease_timeout_ms == 5000
    assert first.client_connection_id == connection.id and first.HasField("default_timeout_ms")


def test_permission_denied_names_the_foreign_connection(fake, device):
    fake.devices.deny = True
    try:
        with pytest.raises(ServerError, match="another client connection") as info:
            device.info()
        assert info.value.code == "PERMISSION_DENIED"
    finally:
        fake.devices.deny = False


def test_a_jpeg_screenshot_is_asked_for_and_says_what_the_driver_encoded(fake, device):
    assert device.screenshot().format is ImageFormat.PNG
    shot = device.screenshot(format=ImageFormat.JPEG)
    assert (shot.format, shot.width, shot.height, shot.extension) == (ImageFormat.JPEG, 1080, 2400, "jpg")
    assert [request.format for request in fake.devices.screenshot_requests] == [pb.IMAGE_FORMAT_PNG, pb.IMAGE_FORMAT_JPEG]
    # A driver that knows no image format encodes a PNG whatever is asked.
    png = fake.devices.png
    fake.devices.screenshot_responder = lambda request, context: pb.ScreenshotResponse(image=png)
    assert device.screenshot(format=ImageFormat.JPEG).format is ImageFormat.PNG


def test_screenshot_is_checked_client_side_and_saves(fake, device, tmp_path):
    target = tmp_path / "shots" / "a.png"
    shot = device.screenshot()
    assert shot.bytes == fake.devices.png
    assert shot.media_type == "image/png"
    assert shot.save(target).read_bytes() == fake.devices.png
    fake.devices.corrupt_png = True
    with pytest.raises(TapError, match="checksum"):
        device.screenshot()


def test_capture_keeps_the_parts_it_got_and_records_why_the_others_are_missing(fake, device, tmp_path):
    from tap_e2e import Capture

    def respond(command: pb.Command) -> pb.CommandResult | None:
        if command.HasField("device_info"):
            return pb.CommandResult(device_info=pb.DeviceInfo(api_level=34))
        if command.HasField("dump_hierarchy"):
            return pb.CommandResult(error=pb.Error(code=pb.ERR_DRIVER_UNHEALTHY))
        return None

    fake.devices.responder = respond
    capture = device.capture()
    assert capture.screenshot is not None and capture.screenshot.bytes == fake.devices.png
    assert capture.info is not None and capture.info.api_level == 34
    assert capture.driver_log is not None and capture.driver_log.lines == ["line"]
    assert capture.hierarchy is None
    # Nothing crashed: no crashes part.
    assert list(capture.artifacts) == [
        Capture.SCREENSHOT, Capture.DEVICE_INFO, Capture.DRIVER_LOG, Capture.LOGCAT, Capture.ACTIVITIES, Capture.WINDOWS
    ]
    assert list(capture.failures) == [Capture.HIERARCHY]
    failure = capture.failures[Capture.HIERARCHY]
    assert isinstance(failure, CommandError) and failure.code is ErrorCode.DRIVER_UNHEALTHY
    saved = capture.save_to(tmp_path / "out", "main-emulator-5554")
    assert [p.name for p in saved] == [
        "main-emulator-5554.screenshot.png",
        "main-emulator-5554.device-info.json",
        "main-emulator-5554.driver-log.txt",
        "main-emulator-5554.logcat.txt",
        "main-emulator-5554.activities.txt",
        "main-emulator-5554.windows.txt",
    ]
    assert saved[0].read_bytes() == fake.devices.png
    assert saved[3].read_text() == "I ActivityManager: Start proc\n"


def test_device_logs_include_crashes_only_when_something_crashed(fake, device):
    from tap_e2e import Capture

    fake.devices.device_logs = pb.DeviceLogsResponse(
        logcat="L", logcat_truncated=True, crashes="E AndroidRuntime: FATAL EXCEPTION: main", activities="A", windows="W"
    )
    logs = device.device_logs()
    assert logs.logcat_truncated and logs.crashes.startswith("E AndroidRuntime")
    assert list(logs.artifacts) == [Capture.LOGCAT, Capture.CRASHES, Capture.ACTIVITIES, Capture.WINDOWS]
    assert ("device_logs", device.owner_connection.id) in fake.devices.owners


def test_install_streams_a_header_then_1_mib_chunks(fake, device, tmp_path):
    from tap_e2e.app import INSTALL_CHUNK_BYTES

    data = bytes(i % 251 for i in range(INSTALL_CHUNK_BYTES * 2 + 123))
    apk = tmp_path / "app.apk"
    apk.write_bytes(data)
    device.app("com.test").install(apk, timeout=9)
    header, *chunks = fake.apps.install_parts
    assert header.WhichOneof("part") == "header"
    assert header.header.size_bytes == len(data)
    assert header.header.timeout_ms == 9000
    assert header.header.app.package_name == "com.test"
    assert header.header.app.client_connection_id == device.owner_connection.id
    assert [len(c.chunk) for c in chunks] == [INSTALL_CHUNK_BYTES, INSTALL_CHUNK_BYTES, 123]
    assert b"".join(c.chunk for c in chunks) == data


def test_install_of_a_missing_file_fails_before_any_rpc(fake, device, tmp_path):
    with pytest.raises(OSError):
        device.app("com.test").install(tmp_path / "missing.apk")
    assert fake.apps.install_parts == []


def test_scroll_until_scrolls_until_the_target_exists_in_the_container(fake, device):
    ops: list[pb.Command] = []

    def respond(command: pb.Command) -> pb.CommandResult | None:
        if command.HasField("scroll"):
            ops.append(command)
            return pb.CommandResult(done=pb.Done())
        if command.HasField("exists"):
            ops.append(command)
            scrolls = sum(1 for op in ops if op.HasField("scroll"))
            return pb.CommandResult(bool=scrolls == 3)
        return None

    fake.devices.responder = respond
    lst = device.screen.element(res("list"))
    in_list = res("list").descendant(text("row 40"))
    assert lst.scroll_until(text("row 40")).selector == in_list
    assert [op.WhichOneof("op") for op in ops] == ["exists", "scroll"] * 3 + ["exists"]
    assert all(op.exists.selector == in_list._proto for op in ops if op.HasField("exists"))
    assert all(op.scroll.direction == pb.DIR_DOWN for op in ops if op.HasField("scroll"))
    # A picked container cannot be carried into a relation: the bare target is used.
    assert lst.first().scroll_until(text("row 40")).selector == text("row 40")


def test_type_text_taps_waits_for_focus_then_types_into_the_focus(fake, device):
    ops: list[pb.Command] = []

    def respond(command: pb.Command) -> pb.CommandResult | None:
        op = command.WhichOneof("op")
        if op not in ("tap", "wait_state", "type_text"):
            return None
        ops.append(command)
        return pb.CommandResult(done=pb.Done())

    fake.devices.responder = respond
    device.screen.element(res("email")).type_text("abc")
    assert [c.WhichOneof("op") for c in ops] == ["tap", "wait_state", "type_text"]
    assert ops[1].wait_state.selector == res("email")._proto
    assert ops[1].wait_state.condition == pb.Node(flag=pb.Flag(property=pb.FLAG_FOCUSED, value=True))
    assert ops[-1].type_text.text == "abc"

    ops.clear()
    device.screen.element(res("email")).type_text("d", await_focus=False)
    assert [c.WhichOneof("op") for c in ops] == ["tap", "type_text"]


def test_sensitive_text_is_sent_with_its_flag(fake, device):
    device.screen.element(res("password")).set_text("hunter2", sensitive=True)
    device.type_text("s3cret", sensitive=True)
    device.screen.element(res("name")).set_text("Ada")
    set_secret, type_secret, plain = fake.devices.commands[-3:]
    assert set_secret.set_text.text == "hunter2" and set_secret.set_text.sensitive
    assert type_secret.type_text.text == "s3cret" and type_secret.type_text.sensitive
    assert not plain.set_text.sensitive


def _flag(prop, value=True):
    return pb.Node(flag=pb.Flag(property=prop, value=value))


def _text(value, mode=pb.MATCH_EXACT):
    return pb.Node(match=pb.Match(property=pb.PROPERTY_TEXT, value=value, mode=mode))


STATE_WAITS = {
    "enabled": (lambda w: w.enabled(), _flag(pb.FLAG_ENABLED)),
    "disabled": (lambda w: w.disabled(), _flag(pb.FLAG_ENABLED, False)),
    "checked": (lambda w: w.checked(), _flag(pb.FLAG_CHECKED)),
    "unchecked": (lambda w: w.unchecked(), _flag(pb.FLAG_CHECKED, False)),
    "focused": (lambda w: w.focused(), _flag(pb.FLAG_FOCUSED)),
    "text_equals": (lambda w: w.text_equals("Paid"), _text("Paid")),
    "text_contains": (lambda w: w.text_contains("Pa"), _text("Pa", pb.MATCH_CONTAINS)),
    "until": (lambda w: w.until(enabled() & text("Pay", STARTS_WITH)), pb.Node(all_of=pb.AllOf(nodes=[_flag(pb.FLAG_ENABLED), _text("Pay", pb.MATCH_STARTS_WITH)]))),
}


@pytest.mark.parametrize("call,condition", STATE_WAITS.values(), ids=STATE_WAITS.keys())
def test_a_state_wait_is_one_device_command_on_the_picked_selector(fake, device, call, condition):
    sent: list[pb.Command] = []
    fake.devices.responder = lambda command: sent.append(command) if command.HasField("wait_state") else None
    picked = text("Row").at(2)
    element = call(device.screen.wait(picked, timeout=5))
    assert element.selector == picked
    (command,) = sent
    assert command.wait_state == pb.WaitState(selector=picked._proto, condition=condition)


def test_reachable_is_a_device_check_and_wait_on_the_picked_selector(fake, device):
    from tap_e2e import WaitReason

    sent: list[pb.Command] = []

    def respond(command: pb.Command) -> pb.CommandResult | None:
        if command.WhichOneof("op") not in ("reachable", "wait_reachable", "wait_stable"):
            return None
        sent.append(command)
        return pb.CommandResult(bool=False) if command.HasField("reachable") else None

    fake.devices.responder = respond
    title = text("Cart").first()
    assert device.screen.element(title).is_reachable() is False
    assert device.screen.wait(title).reachable().selector == title
    device.screen.wait(title).stable_for(0.3).reachable()
    assert sent[0].reachable.selector == title._proto
    assert sent[1].wait_reachable.selector == title._proto
    assert sent[2].wait_stable.stable_for_ms == 300 and sent[2].wait_stable.reachable.selector == title._proto

    cover = "The touch point is covered by a window of com.shop"
    _fail_with(fake, pb.ERR_WAIT_TIMEOUT, detail="OBSCURED", message=cover)
    with pytest.raises(WaitTimeoutError) as info:
        device.screen.wait(title).reachable()
    assert info.value.reason is WaitReason.OBSCURED and info.value.last_observation == cover
    assert cover in str(info.value)


def test_a_condition_with_a_pick_is_rejected_before_sending(fake, device):
    with pytest.raises(ValueError, match="put the pick on the selector"):
        device.screen.wait(res("pay")).until(enabled().first())
    assert not any(c.HasField("wait_state") for c in fake.devices.commands)


def test_a_state_wait_timeout_says_which_condition_part_failed(fake, device):
    last = pb.ElementSnapshot(text="Paying…", enabled=True)
    fake.devices.responder = lambda command: (
        pb.CommandResult(
            error=pb.Error(code=pb.ERR_WAIT_TIMEOUT, detail="STATE_NOT_REACHED", last_state=last, condition_holds=[True, False])
        )
        if command.HasField("wait_state")
        else None
    )
    with pytest.raises(WaitTimeoutError) as info:
        device.screen.wait(res("pay"), timeout=5).until(enabled() & text("Pay"))
    parts = info.value.condition_parts
    assert [(p.part, p.holds) for p in parts] == [("enabled()", True), ('text("Pay")', False)]
    assert parts[1].observed == '"Paying…"'
    assert str(info.value).endswith('\n  enabled(): yes\n  text("Pay"): no ("Paying…")')


def test_a_state_wait_timeout_carries_the_last_state(fake, device):
    from tap_e2e import WaitReason

    last = pb.ElementSnapshot(text="Placing order…", enabled=False)
    fake.devices.responder = lambda command: (
        pb.CommandResult(error=pb.Error(code=pb.ERR_WAIT_TIMEOUT, detail="STATE_NOT_REACHED", last_state=last))
        if command.HasField("wait_state")
        else None
    )
    with pytest.raises(WaitTimeoutError) as info:
        device.screen.wait(res("pay"), timeout=5).enabled()
    assert info.value.reason is WaitReason.STATE_NOT_REACHED
    assert info.value.last_state.text == "Placing order…" and not info.value.last_state.enabled
    assert "text='Placing order…' enabled=False" in str(info.value)

    fake.devices.responder = lambda command: (
        pb.CommandResult(error=pb.Error(code=pb.ERR_WAIT_TIMEOUT, detail="NO_MATCH"))
        if command.HasField("wait_state")
        else None
    )
    with pytest.raises(WaitTimeoutError) as info:
        device.screen.wait(res("pay"), timeout=5).enabled()
    assert info.value.reason is WaitReason.NO_MATCH and info.value.last_state is None


def test_an_ambiguous_state_wait_is_a_command_error(fake, device):
    fake.devices.responder = lambda command: (
        pb.CommandResult(error=pb.Error(code=pb.ERR_AMBIGUOUS)) if command.HasField("wait_state") else None
    )
    with pytest.raises(CommandError) as info:
        device.screen.wait(text("Row"), timeout=5).checked()
    assert info.value.code is ErrorCode.AMBIGUOUS


def test_open_notifications_and_quick_settings_send_the_system_panel_command(fake, device):
    panels: list[int] = []

    def respond(command: pb.Command) -> pb.CommandResult | None:
        if not command.HasField("open_system_panel"):
            return None
        panels.append(command.open_system_panel.panel)
        return pb.CommandResult(done=pb.Done())

    fake.devices.responder = respond
    device.open_notifications()
    device.open_quick_settings()
    assert panels == [pb.SYSTEM_PANEL_NOTIFICATIONS, pb.SYSTEM_PANEL_QUICK_SETTINGS]


def test_rotation_methods_send_one_typed_mutation_each(fake, device):
    commands: list[pb.Command] = []

    def respond(command: pb.Command) -> pb.CommandResult | None:
        if command.WhichOneof("op") not in (
            "set_orientation",
            "set_display_rotation",
            "unfreeze_rotation",
        ):
            return None
        commands.append(command)
        return pb.CommandResult(done=pb.Done())

    fake.devices.responder = respond
    device.set_orientation(Orientation.LANDSCAPE)
    device.set_display_rotation(DisplayRotation.UPSIDE_DOWN)
    device.unfreeze_rotation()

    assert [command.WhichOneof("op") for command in commands] == [
        "set_orientation",
        "set_display_rotation",
        "unfreeze_rotation",
    ]
    assert commands[0].set_orientation.orientation == pb.ORIENTATION_LANDSCAPE
    assert commands[1].set_display_rotation.rotation == pb.DISPLAY_ROTATION_UPSIDE_DOWN


def test_screen_permission_and_gesture_methods_send_their_typed_commands(fake, device):
    sent = ("press_key", "dismiss_keyguard", "wait_permission_prompt", "choose_permission", "double_tap", "drag", "pinch", "fling")
    commands: list[pb.Command] = []

    def respond(command: pb.Command) -> pb.CommandResult | None:
        op = command.WhichOneof("op")
        if op not in sent:
            return None
        commands.append(command)
        if op == "wait_permission_prompt":
            return pb.CommandResult(
                permission_prompt=pb.PermissionPrompt(
                    package_name="com.android.permissioncontroller",
                    choices=[pb.PERMISSION_ALLOW_FOREGROUND_ONLY, pb.PERMISSION_DENY],
                )
            )
        return pb.CommandResult(done=pb.Done())

    fake.devices.responder = respond
    device.wake()
    device.sleep()
    device.dismiss_keyguard()
    assert device.await_permission_prompt() == PermissionPrompt(
        "com.android.permissioncontroller", (PermissionChoice.ALLOW_FOREGROUND_ONLY, PermissionChoice.DENY)
    )
    device.choose_permission(PermissionChoice.DENY_AND_DONT_ASK_AGAIN)
    card = device.screen.element(res("card"))
    card.double_tap()
    card.drag_to(res("bin"))
    card.pinch_open()
    card.pinch_close(percent=40)
    card.fling(DOWN)

    assert [c.WhichOneof("op") for c in commands] == [
        "press_key", "press_key", "dismiss_keyguard", "wait_permission_prompt", "choose_permission",
        "double_tap", "drag", "pinch", "pinch", "fling",
    ]
    assert [c.press_key.key_code for c in commands[:2]] == [224, 223]
    assert commands[4].choose_permission.choice == pb.PERMISSION_DENY_AND_DONT_ASK_AGAIN
    assert commands[6].drag.selector == res("card")._proto
    assert commands[6].drag.target == res("bin")._proto
    assert [(c.pinch.direction, c.pinch.percent) for c in commands[7:9]] == [(pb.PINCH_OPEN, 80), (pb.PINCH_CLOSE, 40)]
    assert commands[9].fling.direction == pb.DIR_DOWN


def test_accessibility_actions_progress_and_accuracy_send_their_typed_commands(fake, device):
    commands: list[pb.Command] = []

    def respond(command: pb.Command) -> pb.CommandResult | None:
        commands.append(command)
        if command.HasField("snapshot"):
            return pb.CommandResult(
                snapshot=pb.ElementSnapshot(
                    actions=[pb.A11Y_COLLAPSE, 999],
                    custom_actions=["Archive", "Mark unread"],
                    range=pb.Range(type=pb.RANGE_FLOAT, min=0, max=1, current=0.25),
                )
            )
        if command.HasField("wait_permission_prompt"):
            return pb.CommandResult(
                permission_prompt=pb.PermissionPrompt(package_name="p", choices=[pb.PERMISSION_DENY], accuracies=[pb.LOCATION_PRECISE])
            )
        return pb.CommandResult(done=pb.Done())

    fake.devices.responder = respond
    card = device.screen.element(res("card"))
    snapshot = card.snapshot()
    assert snapshot.actions == (StandardAction.COLLAPSE,)
    assert snapshot.custom_actions == ("Archive", "Mark unread")
    assert snapshot.range == Range(RangeType.FLOAT, 0.0, 1.0, 0.25)
    card.perform_action(StandardAction.EXPAND)
    card.perform_custom_action("Archive")
    card.set_progress(0.5)
    with pytest.raises(ValueError):
        card.set_progress(float("nan"))
    assert device.await_permission_prompt().accuracies == (LocationAccuracy.PRECISE,)
    device.choose_permission(PermissionChoice.ALLOW_FOREGROUND_ONLY, LocationAccuracy.APPROXIMATE)

    standard, custom = [c.perform_accessibility_action for c in commands if c.HasField("perform_accessibility_action")]
    assert standard.standard == pb.A11Y_EXPAND and standard.selector == res("card")._proto
    assert custom.custom == "Archive"
    [progress] = [c.set_progress for c in commands if c.HasField("set_progress")]
    assert progress.value == 0.5
    assert commands[-1].choose_permission.accuracy == pb.LOCATION_APPROXIMATE


def test_await_permission_prompt_timeout_carries_no_permission_prompt(fake, device):
    fake.devices.responder = lambda command: (
        pb.CommandResult(error=pb.Error(code=pb.ERR_WAIT_TIMEOUT, detail="NO_PERMISSION_PROMPT"))
        if command.HasField("wait_permission_prompt")
        else None
    )
    with pytest.raises(WaitTimeoutError) as timeout:
        device.await_permission_prompt(timeout=0.5)
    assert timeout.value.reason is WaitReason.NO_PERMISSION_PROMPT


def test_keyboard_clipboard_and_toast_methods_send_their_typed_commands(fake, device):
    commands: list[pb.Command] = []

    def respond(command: pb.Command) -> pb.CommandResult | None:
        op = command.WhichOneof("op")
        commands.append(command)
        if op == "get_clipboard":
            return pb.CommandResult(text="copied")
        if op == "await_toast":
            return pb.CommandResult(toast=pb.Toast(text="Saved", package_name="com.test"))
        if op == "device_info":
            return pb.CommandResult(device_info=pb.DeviceInfo(api_level=34, keyboard_shown=True))
        if op in ("hide_keyboard", "perform_ime_action", "set_clipboard"):
            return pb.CommandResult(done=pb.Done())
        return None

    fake.devices.responder = respond
    assert device.keyboard_shown()
    device.hide_keyboard()
    device.screen.element(res("search")).ime_action()
    device.set_clipboard("hello")
    assert device.clipboard() == "copied"
    assert device.await_toast() == Toast("Saved", "com.test")
    device.app("com.test").await_toast("Sav", STARTS_WITH)
    device.await_toast(package_name="com.android.systemui")
    device.app("com.test").await_toast("SAVED", ignore_case=True)

    toasts = [c.await_toast for c in commands if c.HasField("await_toast")]
    assert not toasts[0].HasField("text") and toasts[0].mode == pb.MATCH_UNSPECIFIED
    assert not toasts[0].HasField("package_name")
    assert (toasts[1].text, toasts[1].mode, toasts[1].package_name) == ("Sav", pb.MATCH_STARTS_WITH, "com.test")
    assert toasts[2].package_name == "com.android.systemui"
    assert [t.ignore_case for t in toasts] == [False, False, False, True]
    [ime] = [c for c in commands if c.HasField("perform_ime_action")]
    assert ime.perform_ime_action.selector == res("search")._proto
    [clip] = [c for c in commands if c.HasField("set_clipboard")]
    assert clip.set_clipboard.text == "hello"
    assert any(c.HasField("hide_keyboard") for c in commands)


def test_await_toast_timeout_carries_no_toast(fake, device):
    fake.devices.responder = lambda command: (
        pb.CommandResult(error=pb.Error(code=pb.ERR_WAIT_TIMEOUT, detail="NO_TOAST"))
        if command.HasField("await_toast")
        else None
    )
    with pytest.raises(WaitTimeoutError) as timeout:
        device.await_toast("Saved", timeout=0.5)
    assert timeout.value.reason is WaitReason.NO_TOAST


def test_notifications_are_matched_listed_opened_and_dismissed(fake, device):
    commands: list[pb.Command] = []
    message = pb.DeviceNotification(
        package_name="com.test", title="New message", actions=["Reply"], clearable=True, posted_at_ms=1_790_000_000_000
    )

    def respond(command: pb.Command) -> pb.CommandResult | None:
        op = command.WhichOneof("op")
        commands.append(command)
        if op == "await_notification":
            return pb.CommandResult(notification=message)
        if op == "list_notifications":
            return pb.CommandResult(notifications=pb.NotificationList(notifications=[message]))
        if op in ("open_notification", "dismiss_notification"):
            return pb.CommandResult(done=pb.Done())
        return None

    fake.devices.responder = respond
    expected = Notification(
        "com.test", "New message", None, ("Reply",), True, datetime.datetime(2026, 9, 21, 14, 13, 20, tzinfo=datetime.timezone.utc)
    )
    assert device.app("com.test").await_notification("New", mode=STARTS_WITH, ignore_case=True) == expected
    assert device.notifications() == [expected]
    device.open_notification(title="New message", action="Reply")
    device.dismiss_notification(text="Sync", package_name="android")

    awaited = next(c for c in commands if c.HasField("await_notification")).await_notification.match
    assert (awaited.title, awaited.mode, awaited.package_name) == ("New", pb.MATCH_STARTS_WITH, "com.test")
    assert awaited.ignore_case
    assert not awaited.HasField("text")
    opened = next(c for c in commands if c.HasField("open_notification")).open_notification
    assert opened.action == "Reply" and not opened.match.HasField("package_name") and opened.match.mode == pb.MATCH_EXACT
    assert not opened.match.ignore_case
    dismissed = next(c for c in commands if c.HasField("dismiss_notification")).dismiss_notification.match
    assert (dismissed.text, dismissed.package_name) == ("Sync", "android")


def test_await_notification_timeout_carries_no_notification(fake, device):
    fake.devices.responder = lambda command: (
        pb.CommandResult(error=pb.Error(code=pb.ERR_WAIT_TIMEOUT, detail="NO_NOTIFICATION"))
        if command.HasField("await_notification")
        else None
    )
    with pytest.raises(WaitTimeoutError) as timeout:
        device.await_notification(title="New message", timeout=0.5)
    assert timeout.value.reason is WaitReason.NO_NOTIFICATION
    assert "title 'New message'" in str(timeout.value)


def test_launch_extras_and_revoke_permission_reach_the_app_service(fake, device):
    app = device.app("com.test")
    app.launch(extras={"q": "shoes", "id": Long(42)})
    app.cold_launch(".Main", extras={"flag": True})
    app.revoke_permission("android.permission.CAMERA")
    assert app.is_permission_granted("android.permission.CAMERA")
    assert not app.is_permission_granted("android.permission.RECORD_AUDIO")
    with pytest.raises(TypeError):
        app.launch(extras={"bad": None})
    [launch] = fake.apps.launches
    assert [(e.key, e.WhichOneof("value")) for e in launch.extras] == [("q", "string_value"), ("id", "long_value")]
    [cold] = fake.apps.cold_launches
    assert cold.activity == ".Main" and cold.extras[0].bool_value is True
    [revoke] = fake.apps.revokes
    assert revoke.permission == "android.permission.CAMERA" and revoke.app.package_name == "com.test"


def test_device_conditions_name_the_device_and_keep_the_failure_reason(fake, device):
    device.set_animations(False)
    device.set_font_scale(1.3)
    device.set_density(320)
    device.set_density(None)
    with pytest.raises(ServerError) as old:
        device.set_dark_mode(True)
    assert old.value.code == "FAILED_PRECONDITION" and old.value.reason is FailureReason.UNSUPPORTED_API
    with pytest.raises(ServerError) as stuck:
        device.set_density(999)
    assert stuck.value.reason is FailureReason.DEVICE_SETTING
    device.set_network(airplane_mode=True, mobile_data=False)
    with pytest.raises(ValueError):
        device.set_network()
    device.set_system_locales(["fr-FR", "en"])
    with pytest.raises(ValueError):
        device.set_system_locales([])
    with pytest.raises(TypeError):
        device.set_system_locales("fr-FR")
    device.set_location(48.8584, 2.2945, accuracy_m=3.5)
    for bad in ({"latitude": 91, "longitude": 0}, {"latitude": 0, "longitude": float("nan")}):
        with pytest.raises(ValueError):
            device.set_location(**bad)
    with pytest.raises(ValueError):
        device.set_location(0, 0, accuracy_m=0)
    device.set_stay_awake(True)
    device.set_accessibility_display(color_inversion=True, bold_text=False)
    with pytest.raises(ValueError):
        device.set_accessibility_display()
    device.set_show_ime_with_hard_keyboard(True)
    animations, font, density, reset, dark, _, network, locales, location, awake, a11y, soft = fake.devices.conditions
    assert soft.enabled is True
    assert awake.enabled is True
    assert a11y.color_inversion is True and a11y.bold_text is False and not a11y.HasField("high_contrast_text")
    assert list(locales.locales) == ["fr-FR", "en"]
    assert location.latitude == 48.8584 and location.accuracy_m == pytest.approx(3.5) and not location.HasField("altitude_m")
    assert animations.enabled is False and font.scale == pytest.approx(1.3)
    assert density.dpi == 320 and not reset.HasField("dpi") and dark.enabled is True
    assert network.airplane_mode is True and network.mobile_data is False and not network.HasField("wifi")
    for request in fake.devices.conditions:
        assert request.attached_device_id == device.attached_device_id
        assert request.client_connection_id == device.owner_connection.id


def test_foreground_activity_is_none_when_nothing_is_resumed(fake, device):
    assert device.foreground_activity() is None
    fake.devices.foreground = ("com.example", "com.example.MainActivity")
    assert device.foreground_activity() == ForegroundActivity("com.example", "com.example.MainActivity")


def test_files_stream_in_chunks_both_ways_and_keep_the_failure_reason(fake, device, tmp_path):
    big = bytes(range(256)) * 4097  # over one chunk, so the upload is split
    local = tmp_path / "big.bin"
    local.write_bytes(big)
    device.push_file("/data/local/tmp/a.txt", b"hello")
    device.push_file("/data/local/tmp/big.bin", local)
    device.push_file("/data/local/tmp/str.bin", str(local))
    assert device.pull_file("/data/local/tmp/a.txt") == b"hello"
    target = tmp_path / "pulled.bin"
    assert device.pull_file("/data/local/tmp/big.bin", target) is None
    assert target.read_bytes() == big
    assert [p.name for p in tmp_path.iterdir() if p.suffix == ".part"] == []
    with pytest.raises(ServerError) as taken:
        device.push_file("/data/local/tmp/a.txt", b"x")
    assert taken.value.reason is FailureReason.DEVICE_FILE
    assert device.add_media(b"\x01\x02", "cat.png") == "/sdcard/Pictures/Tap/cat.png"
    assert device.add_media(local) == "/sdcard/Pictures/Tap/big.bin"
    with pytest.raises(TypeError):
        device.add_media(b"\x01")
    with pytest.raises(TypeError):
        device.push_file("/data/local/tmp/n", 42)
    with pytest.raises(FileNotFoundError):
        device.push_file("/data/local/tmp/n", tmp_path / "missing")
    assert fake.devices.file_chunks[1:3] == [1 << 20, len(big) - (1 << 20)]
    sizes = [h.size_bytes for h in fake.devices.file_headers if isinstance(h, pb.PushFileHeader)]
    assert sizes == [5, len(big), len(big), 1]
    for header in fake.devices.file_headers:
        assert header.attached_device_id == device.attached_device_id
        assert header.client_connection_id == device.owner_connection.id


def test_app_locales_round_trip_through_the_app_service(fake, device):
    app = device.app("com.test")
    app.set_locales(["fr-FR", "en"])
    assert app.locales() == ["fr-FR", "en"]
    app.set_locales([])
    assert app.locales() == []
    with pytest.raises(TypeError):
        app.set_locales("fr-FR")


def test_foreground_background_and_open_link_reach_the_app_service(fake, device):
    keys: list[int] = []

    def respond(command: pb.Command) -> pb.CommandResult | None:
        if not command.HasField("press_key"):
            return None
        keys.append(command.press_key.key_code)
        return pb.CommandResult(done=pb.Done())

    fake.devices.responder = respond
    app = device.app("com.test")
    app.background()
    app.foreground(timeout=7)
    assert app.open_link("test://orders/42") == "com.test/.Link"
    assert app.open_link("https://example.com/x", any_app=True) is None
    assert keys == [3]
    assert [request.timeout_ms for request in fake.apps.foregrounds] == [7_000]
    assert [(r.uri, r.any_app, r.app.package_name) for r in fake.apps.links] == [
        ("test://orders/42", False, "com.test"),
        ("https://example.com/x", True, "com.test"),
    ]


def test_scroll_until_gives_up_after_max_scrolls(fake, device):
    ops: list[str] = []

    def respond(command: pb.Command) -> pb.CommandResult | None:
        op = command.WhichOneof("op")
        if op in ("exists", "scroll"):
            ops.append(op)
            return pb.CommandResult(bool=False) if op == "exists" else pb.CommandResult(done=pb.Done())
        return None

    fake.devices.responder = respond
    with pytest.raises(WaitTimeoutError) as info:
        device.screen.element(res("list")).scroll_until(text("row 40"), max_scrolls=2)
    assert info.value.polls == 2
    assert ops == ["exists", "scroll", "exists", "scroll", "exists"]


def test_scroll_until_propagates_a_failing_step(fake, device):
    _fail_with(fake, pb.ERR_NOT_FOUND)
    with pytest.raises(CommandError) as info:
        device.screen.element(res("list")).scroll_until(text("row 40"))
    assert info.value.code is ErrorCode.NOT_FOUND

def test_an_app_binds_its_package_into_the_selector_and_the_screen_binds_none(fake, device):
    fake.devices.responder = lambda command: pb.CommandResult(done=pb.Done()) if command.HasField("tap") else None
    device.app("com.test").element(text("OK")).tap()
    device.screen.element(text("OK")).tap()
    bound, plain = [c.tap.selector for c in fake.devices.commands if c.HasField("tap")]
    assert bound == text("OK")._in_package("com.test")._proto
    assert plain == text("OK")._proto


def _answer(op: str, error: pb.Error):
    return lambda command: pb.CommandResult(error=error) if command.HasField(op) else None


def test_not_found_carries_the_narrowing_of_each_part(fake, device):
    narrowing = pb.SelectorNarrowing(
        matches=0,
        parts=[
            pb.NarrowingPart(alone=0, without=2, near_misses=["Pay now", "Pay later"]),
            pb.NarrowingPart(alone=14, without=0),
            pb.NarrowingPart(alone=40, without=0),
        ],
    )
    fake.devices.responder = _answer("tap", pb.Error(code=pb.ERR_NOT_FOUND, narrowing=narrowing))
    with pytest.raises(CommandError) as info:
        device.app("com.shop").element(text("Pay").clickable()).tap()
    explained = info.value.narrowing
    assert explained.selector == 'text("Pay") & clickable() & app("com.shop")'
    assert [p.part for p in explained.parts] == ['text("Pay")', "clickable()", 'app("com.shop")']
    assert explained.parts[0].without == 2 and explained.parts[0].near_misses == ("Pay now", "Pay later")
    assert str(info.value).endswith(
        "\nno node matches text(\"Pay\") & clickable() & app(\"com.shop\"); each part:\n"
        '  text("Pay"): 0 alone, 2 without it (seen: "Pay now", "Pay later")\n'
        "  clickable(): 14 alone, 0 without it\n"
        '  app("com.shop"): 40 alone, 0 without it'
    )


def test_a_failed_pick_says_how_many_matched(fake, device):
    fake.devices.responder = _answer("tap", pb.Error(code=pb.ERR_NOT_FOUND, narrowing=pb.SelectorNarrowing(matches=2)))
    with pytest.raises(CommandError) as info:
        device.screen.element(text("Row").at(3)).tap()
    assert info.value.narrowing.needed == 4
    assert str(info.value).endswith('\nonly 2 nodes match text("Row").at(3); its pick needs 4')


def test_a_drag_narrowing_names_the_selector_that_missed(fake, device):
    fake.devices.responder = _answer(
        "drag", pb.Error(code=pb.ERR_NOT_FOUND, narrowing=pb.SelectorNarrowing(selector_index=1, matches=0))
    )
    with pytest.raises(CommandError) as info:
        device.screen.element(text("Card")).drag_to(res("bin"))
    assert info.value.narrowing.selector == 'res("bin")'


def test_a_no_match_wait_timeout_carries_the_narrowing(fake, device):
    narrowing = pb.SelectorNarrowing(matches=0, parts=[pb.NarrowingPart(alone=1, without=0), pb.NarrowingPart(alone=0, without=1)])
    error = pb.Error(code=pb.ERR_WAIT_TIMEOUT, detail="NO_MATCH", narrowing=narrowing)
    for op, wait in (("wait_visible", lambda w: w.visible()), ("wait_state", lambda w: w.checked())):
        fake.devices.responder = _answer(op, error)
        with pytest.raises(WaitTimeoutError) as info:
            wait(device.screen.wait(res("terms").enabled(), timeout=1))
        assert [p.part for p in info.value.narrowing.parts] == ['res("terms")', "enabled()"]
        assert "\n  enabled(): 0 alone, 1 without it" in str(info.value)


def test_a_narrowing_that_does_not_fit_the_selector_is_dropped(fake, device):
    wrong = pb.SelectorNarrowing(matches=0, parts=[pb.NarrowingPart(), pb.NarrowingPart(), pb.NarrowingPart()])
    fake.devices.responder = _answer("tap", pb.Error(code=pb.ERR_NOT_FOUND, narrowing=wrong))
    with pytest.raises(CommandError) as info:
        device.screen.element(text("Pay").clickable()).tap()
    assert info.value.narrowing is None and "\n" not in str(info.value)


def test_press_key_sends_long_held_and_counted_presses(fake, device):
    commands: list[pb.Command] = []

    def respond(command: pb.Command) -> pb.CommandResult | None:
        if command.WhichOneof("op") != "press_key":
            return None
        commands.append(command)
        return pb.CommandResult(done=pb.Done())

    fake.devices.responder = respond
    device.press_key(25)
    device.press_key(Key.VOLUME_DOWN, count=2, interval=0.3)
    device.long_press_key(25, duration=2)
    device.long_press_key(26)
    keys = [c.press_key for c in commands]
    assert keys[0].WhichOneof("hold") is None and not keys[0].HasField("count")
    assert (keys[1].key_code, keys[1].count, keys[1].interval_ms) == (25, 2, 300)
    assert keys[2].duration_ms == 2000 and commands[2].timeout_ms > 2000
    assert keys[3].long_press and keys[3].key_code == 26
    for bad in ({"count": 0}, {"count": 101}, {"interval": 0.01}):
        with pytest.raises(ValueError):
            device.press_key(25, **bad)
    # A long press counts at its worst case (1.5 s): twenty do not fit in 30 s, as the server says.
    for bad in ({"duration": 0}, {"duration": 31}, {"count": 100, "duration": 1}, {"count": 20}):
        with pytest.raises(ValueError):
            device.long_press_key(25, **bad)
    assert len(commands) == 4


def test_inject_microphone_converts_wav_streams_pcm_and_keeps_the_failure_reason(fake, device, tmp_path):
    import array
    import wave

    from tap_e2e import MicrophonePreset

    mono = tmp_path / "tone.wav"
    with wave.open(str(mono), "wb") as wav:
        wav.setnchannels(1)
        wav.setsampwidth(2)
        wav.setframerate(24_000)
        wav.writeframes(array.array("h", [1000, -1000] * 2_400).tobytes())  # 0.2 s
    frames = device.inject_microphone(mono, MicrophonePreset.CAMCORDER)
    assert frames == 9_600  # 0.2 s at 48 kHz
    preset, chunks = fake.devices.microphone[-1]
    assert preset == pb.MICROPHONE_PRESET_CAMCORDER
    assert all(len(c) == 3_840 for c in chunks)  # 20 ms each
    pcm = array.array("h", b"".join(chunks))
    assert pcm[0] == pcm[1] == 1000  # mono duplicated to both channels

    assert device.inject_microphone(b"\x00" * 8) == 2
    assert fake.devices.microphone[-1][0] == pb.MICROPHONE_PRESET_MIC
    assert device.inject_microphone(iter([b"\x00" * 4, b"\x00" * 400])) == 101
    with pytest.raises(ValueError):
        device.inject_microphone(b"\x00" * 6)
    with pytest.raises(ValueError):
        device.inject_microphone(iter([b"\x00" * 6]))
    fake.devices.microphone_refused = True
    with pytest.raises(ServerError) as refused:
        device.inject_microphone(b"\x00" * 4)
    assert refused.value.reason is FailureReason.MICROPHONE_INJECTION


def _wav_bytes(channels=2, rate=48_000, bits=16, frames=4, tag=1, data_size=None):
    """A minimal RIFF/WAVE: fmt (16 bytes, or 40 for the extensible ``tag`` 0xFFFE) and data."""
    import struct

    block = channels * bits // 8
    data = bytes(frames * block)
    if tag == 0xFFFE:
        fmt = struct.pack("<HHIIHHHHI", tag, channels, rate, rate * block, block, bits, 22, bits, 3)
        fmt += bytes.fromhex("01000000 0000 1000 8000 00aa00389b71")
    else:
        fmt = struct.pack("<HHIIHH", tag, channels, rate, rate * block, block, bits)
    size = len(data) if data_size is None else data_size
    body = b"WAVE" + b"fmt " + struct.pack("<I", len(fmt)) + fmt + b"data" + struct.pack("<I", size) + data
    return b"RIFF" + struct.pack("<I", len(body)) + body


def test_wav_conversion_refuses_bad_files_with_value_error_and_reads_piped_and_extensible_ones():
    from tap_e2e import wav_to_microphone_pcm

    assert len(wav_to_microphone_pcm(_wav_bytes())) == 16
    assert len(wav_to_microphone_pcm(_wav_bytes(data_size=0xFFFFFFFF))) == 16  # written to a pipe
    extensible = bytearray(_wav_bytes(tag=0xFFFE))
    assert len(wav_to_microphone_pcm(extensible)) == 16
    extensible[59] = 0  # Same leading format tag, different GUID.
    with pytest.raises(ValueError, match="extensible PCM subformat"):
        wav_to_microphone_pcm(extensible)
    for bad in (b"not a wav", _wav_bytes(bits=8), _wav_bytes(bits=24), _wav_bytes(frames=0), _wav_bytes(channels=3),
                _wav_bytes()[:30]):
        with pytest.raises(ValueError):
            wav_to_microphone_pcm(bad)
    # No length limit: 61 s converts in full.
    assert len(wav_to_microphone_pcm(_wav_bytes(rate=8_000, frames=8_000 * 61))) == 48_000 * 61 * 4


def _whole_file_conversion(channels, rate, pcm):
    """The conversion as one pass over the whole file (the pre-streaming algorithm): the
    reference the streaming reader must match sample for sample."""
    import array

    samples = array.array("h", pcm)
    if channels == 1:
        stereo = array.array("h", bytes(len(samples) * 4))
        stereo[0::2] = samples
        stereo[1::2] = samples
        samples = stereo
    if rate == 48_000:
        return samples.tobytes()
    frames = len(samples) // 2
    out_frames = max(1, frames * 48_000 // rate)
    out = array.array("h", bytes(out_frames * 4))
    step = rate / 48_000
    last = frames - 1
    for i in range(out_frames):
        position = i * step
        j = min(int(position), last)
        k = min(j + 1, last)
        t = position - j
        for c in (0, 1):
            a = samples[2 * j + c]
            out[2 * i + c] = int(a + (samples[2 * k + c] - a) * t)
    return out.tobytes()


@pytest.mark.parametrize("channels,rate,frames", [
    (1, 44_100, 44_100 * 3 + 17), (2, 22_050, 9_001), (2, 96_000, 30_011), (1, 144_000, 8), (2, 48_000, 12_345),
    (1, 96_001, 1),
])
def test_streaming_wav_conversion_matches_converting_the_whole_file(channels, rate, frames):
    import array
    import random
    import struct

    from tap_e2e._microphone import WavReader

    rng = random.Random(rate + frames)
    pcm = array.array("h", (rng.randint(-32768, 32767) for _ in range(frames * channels))).tobytes()
    fmt = struct.pack("<HHIIHH", 1, channels, rate, rate * 2 * channels, 2 * channels, 16)
    body = b"WAVE" + b"fmt " + struct.pack("<I", 16) + fmt + b"data" + struct.pack("<I", len(pcm)) + pcm
    wav = b"RIFF" + struct.pack("<I", len(body)) + body
    streamed = b"".join(WavReader.open(wav).chunks())
    assert streamed == _whole_file_conversion(channels, rate, pcm)
    assert all(len(c) == 3_840 for c in list(WavReader.open(wav).chunks())[:-1])


def test_a_long_wav_is_read_in_bounded_blocks_and_data_before_fmt_still_works(tmp_path):
    import io
    import struct

    from tap_e2e._microphone import WavReader

    # A minute of 8 kHz mono: the reader never asks for more than one block at a time.
    frames = 8_000 * 60
    path = tmp_path / "long.wav"
    fmt = struct.pack("<HHIIHH", 1, 1, 8_000, 16_000, 2, 16)
    with open(path, "wb") as out:
        body_size = 4 + 8 + 16 + 8 + frames * 2
        out.write(b"RIFF" + struct.pack("<I", body_size) + b"WAVE" + b"fmt " + struct.pack("<I", 16) + fmt)
        out.write(b"data" + struct.pack("<I", frames * 2))
        for _ in range(60):
            out.write(bytes(16_000))

    reads = []

    class Counting(io.FileIO):
        def read(self, size=-1):
            data = super().read(size)
            reads.append(len(data))
            return data

    total = sum(len(c) for c in WavReader(Counting(str(path)), close=True).chunks())
    assert total == 48_000 * 60 * 4
    assert max(reads) <= 48_000 // 10 * 2  # one 100 ms block of input

    # A seekable file may put data before fmt; a pipe must not.
    pcm = bytes(8)
    late_fmt = b"WAVE" + b"data" + struct.pack("<I", 8) + pcm + b"fmt " + struct.pack("<I", 16) + struct.pack("<HHIIHH", 1, 2, 48_000, 192_000, 4, 16)
    late = b"RIFF" + struct.pack("<I", len(late_fmt)) + late_fmt
    assert b"".join(WavReader.open(late).chunks()) == pcm

    class Pipe(io.RawIOBase):
        def __init__(self, data):
            self._data = io.BytesIO(data)

        def readable(self):
            return True

        def readinto(self, buffer):
            return self._data.readinto(buffer)

    with pytest.raises(ValueError, match="no fmt chunk"):
        WavReader(io.BufferedReader(Pipe(late)))
    assert b"".join(WavReader(io.BufferedReader(Pipe(_wav_bytes(data_size=0xFFFFFFFF)))).chunks()) == bytes(16)


def test_inject_microphone_has_no_length_limit_and_no_deadline(fake, device):
    seconds = 61
    assert device.inject_microphone(bytes(48_000 * 4 * seconds)) == 48_000 * seconds
    chunks = fake.devices.microphone[-1][1]
    assert sum(len(c) for c in chunks) == 48_000 * 4 * seconds


def test_open_microphone_streams_live_writes_with_gaps_and_plays_them_out(fake, device):
    import time

    from tap_e2e import MicrophonePreset

    with device.microphone(MicrophonePreset.VOICE_RECOGNITION) as mic:
        mic.write(bytes(3_840))
        time.sleep(0.3)  # a pause: nothing to send, the device plays silence
        mic.write(bytes(40_000))  # split into wire-sized chunks
    assert mic.frames == (3_840 + 40_000) // 4
    preset, chunks = fake.devices.microphone[-1]
    assert preset == pb.MICROPHONE_PRESET_VOICE_RECOGNITION
    assert b"".join(chunks) == bytes(43_840) and max(len(c) for c in chunks) <= 32_768
    with pytest.raises(ValueError):
        with device.microphone() as mic:
            mic.write(bytes(6))
    with device.microphone() as idle:
        pass
    assert idle.frames == 0


def test_a_microphone_recording_runs_alongside_an_open_microphone(fake, device):
    with device.microphone() as mic:
        mic.write(bytes(400))
        assert device.start_recording(video=False, audio="mic") == "mic"
        mic.write(bytes(400))
        recording = device.stop_recording()
    assert mic.frames == 200
    assert recording.bytes == b"opus bytes" and recording.extension == "opus"
    assert recording.info.audio_level.peak_dbfs == -6
    assert (fake.devices.recordings[-1].audio_source, fake.devices.recordings[-1].max_duration_ms) == (pb.AUDIO_SOURCE_MIC, 0)


def test_open_microphone_aborts_on_an_exception_and_reports_a_failed_call(fake, device):
    import threading

    gate = fake.devices.microphone_gate = threading.Event()
    try:
        with pytest.raises(RuntimeError):
            with device.microphone() as mic:
                mic.write(bytes(400))
                assert fake.devices.microphone_received.wait(5)
                raise RuntimeError("producer failed")
        assert fake.devices.microphone_ended.wait(5)  # cancelled, never played out
    finally:
        gate.set()
    assert fake.devices.microphone_finished == []
    with device.microphone() as mic:
        mic.abort()  # on purpose: leaving the block is quiet
    assert mic.frames is None
    with pytest.raises(TapError, match="stopped"):
        mic.write(bytes(4))
    fake.devices.microphone_refused = True
    with pytest.raises(ServerError) as refused:
        device.microphone()  # refused right here, before anything is said
    assert refused.value.reason is FailureReason.MICROPHONE_INJECTION


def test_open_microphone_is_held_back_by_a_device_that_takes_nothing(fake, device):
    import threading

    gate = threading.Event()
    fake.devices.microphone_gate = gate
    written = []
    mic = device.microphone()

    def produce():
        for _ in range(5_000):  # 100 s of 20 ms chunks, 18 MiB
            mic.write(bytes(3_840))
            written.append(1)

    producer = threading.Thread(target=produce, daemon=True)
    producer.start()
    try:
        producer.join(2.0)
        held = len(written)
    finally:
        gate.set()
    # Half a second ahead of what the device played, so a stop is heard soon.
    assert held == 25, f"{held} chunks were taken while the device played nothing"
    producer.join(10)
    assert mic.close() == 5_000 * 960


def test_play_runs_in_the_background_in_calling_order_and_knows_when_it_was_heard(fake, device, tmp_path):
    import threading

    gate = fake.devices.microphone_gate = threading.Event()
    wav = tmp_path / "hello.wav"
    wav.write_bytes(_wav_bytes(frames=48_000))
    with device.microphone("voice-recognition") as mic:
        assert (mic.clock_id, mic.started_monotonic_ns) == ("clock-1", 1_000)
        hello = mic.play(wav)  # returns at once although nothing plays yet
        live = mic.play(iter([b"\x01" * 400, b"\x02" * 400]))
        assert not hello.wait(0.05) and not hello.done and not mic.wait_played(0.01)
        device.screen.element(text("Search")).exists()  # the test goes on meanwhile
        gate.set()
        mic.write(b"\x03" * 8)
        assert live.wait(5) and hello.done
        assert mic.wait_played(5)
        assert mic.frames_played == 48_000 + 200 + 2
        assert (hello.frames, live.frames) == (48_000, 200)
        # When each was heard, on the clock of the event log.
        assert hello.started_monotonic_ns == 1_000
        assert hello.finished_monotonic_ns == pytest.approx(1_000 + 10**9, abs=10)
        assert live.started_monotonic_ns == pytest.approx(hello.finished_monotonic_ns, abs=20)
    assert mic.frames == 48_202
    preset, chunks = fake.devices.microphone[-1]
    assert preset == pb.MICROPHONE_PRESET_VOICE_RECOGNITION
    assert b"".join(chunks)[48_000 * 4:] == b"\x01" * 400 + b"\x02" * 400 + b"\x03" * 8


def test_stopping_a_playback_drops_the_rest_of_it_only(fake, device):
    import itertools
    import threading

    gate = fake.devices.microphone_gate = threading.Event()
    closed = []

    def endless():
        try:
            yield from itertools.repeat(bytes(3_840))
        finally:
            closed.append(True)

    with device.microphone() as mic:
        song = mic.play(endless())
        after = mic.play(b"\x07" * 400)
        assert not song.wait(0.2)
        song.stop()
        gate.set()
        assert after.wait(5) and song.wait(5)
        assert song.frames <= 24_960  # what was already on its way: half a second
    assert mic.frames == song.frames + 100
    assert closed == [True]


def test_a_playback_that_cannot_be_read_fails_its_wait_and_the_block(fake, device, tmp_path):
    def broken():
        yield bytes(400)
        raise RuntimeError("synthesizer died")

    with pytest.raises(RuntimeError, match="synthesizer died"):
        with device.microphone() as mic:
            assert mic.play(b"\x01" * 4).wait(5)
            playback = mic.play(broken())
            with pytest.raises(RuntimeError, match="synthesizer died"):
                playback.wait(5)
            assert mic.play(bytes(4)).wait(5)  # the microphone itself still works
    with device.microphone() as mic:
        for bad in (b"\x00" * 6, b"", tmp_path / "missing.wav"):
            with pytest.raises((ValueError, OSError)):
                mic.play(bad)
    assert mic.frames == 0
    with pytest.raises(ValueError, match="closed"):
        mic.play(bytes(4))


def test_ctrl_c_while_audio_plays_out_stops_it(fake, device, monkeypatch):
    import threading

    gate = fake.devices.microphone_gate = threading.Event()
    mic = device.microphone()
    mic.write(bytes(4_000))
    # Cancelled while it waits for audio, the server may take the call for one that ended normally.
    assert fake.devices.microphone_received.wait(5)
    wait_for = mic._changed.wait_for

    def interrupted(*args):  # Ctrl-C reaches the main thread, never the one sending the audio
        if threading.current_thread() is threading.main_thread():
            raise KeyboardInterrupt
        return wait_for(*args)

    monkeypatch.setattr(mic._changed, "wait_for", interrupted)
    try:
        with pytest.raises(KeyboardInterrupt):
            mic.close()
        assert fake.devices.microphone_ended.wait(5)
    finally:
        gate.set()
    assert mic._call.cancelled() and fake.devices.microphone_finished == []


def test_the_server_can_own_a_playback(fake, device):
    from tap_e2e import MicrophonePreset, MicrophoneState

    assert device.microphone_status().state is MicrophoneState.IDLE
    status = device.start_microphone(bytes(48_000 * 4), "camcorder")
    assert status.playing and status.total == 1.0 and status.ended_monotonic_ns is None
    assert status.preset is MicrophonePreset.CAMCORDER
    assert sum(map(len, fake.devices.microphone[-1][1])) == 48_000 * 4
    assert device.microphone_status() == status
    stopped = device.stop_microphone()
    assert stopped.state is MicrophoneState.STOPPED and stopped.played == 0.001
    assert device.stop_microphone() == stopped
    with pytest.raises(ValueError):
        device.start_microphone(b"\x00" * 6)
    with pytest.raises(ValueError):
        device.start_microphone(bytes(4), "speaker")


def test_scroll_until_can_find_target_after_observed_edge(fake, device):
    matches = iter((False, False, True))

    def respond(command):
        if command.HasField("scroll"):
            return pb.CommandResult(scroll_observation=pb.ScrollObservation(
                edge=pb.ScrollObservation.EDGE_REACHED,
            ))
        return pb.CommandResult(bool=next(matches))

    fake.devices.responder = respond
    device.screen.element(res("list")).scroll_until(text("row 40"), timeout=1)
    commands = fake.devices.commands
    assert [command.WhichOneof("op") for command in commands] == ["exists", "scroll", "exists", "scroll", "exists"]
    assert all(0 < command.timeout_ms <= 1000 for command in commands)


def test_scroll_until_rejects_a_late_successful_query(fake, device):
    def respond(command):
        assert command.HasField("exists")
        time.sleep(0.08)
        return pb.CommandResult(bool=True)

    fake.devices.responder = respond
    with pytest.raises(WaitTimeoutError, match="time limit reached"):
        device.screen.element(res("list")).scroll_until(text("row 40"), timeout=0.02)


def test_count_wait_falls_back_only_when_legacy_daemon_rejects_the_operation(fake, device, monkeypatch):
    execute = device._execute

    def legacy(timeout=None, **op):
        if "wait_count" in op:
            raise ServerError("INVALID_ARGUMENT", "No command op is set", FailureReason.INVALID_ARGUMENT)
        return execute(timeout, **op)

    monkeypatch.setattr(device, "_execute", legacy)
    fake.devices.responder = lambda command: pb.CommandResult(count=2) if command.HasField("count") else None
    device.screen.wait(text("Row")).count(2)
    assert [command.WhichOneof("op") for command in fake.devices.commands] == ["count"]


def test_count_wait_preserves_other_invalid_argument_errors(fake, device, monkeypatch):
    def rejected(timeout=None, **op):
        raise ServerError("INVALID_ARGUMENT", "Selector rejected", FailureReason.INVALID_ARGUMENT)

    monkeypatch.setattr(device, "_execute", rejected)
    with pytest.raises(ServerError, match="Selector rejected"):
        device.screen.wait(text("Row")).count(2)
    assert not fake.devices.commands


def test_android_system_round_trips_a_typed_intent(fake, device):
    from tap_e2e.android_system import AndroidIntent, IntentExtra

    intent = AndroidIntent(data_uri="content://fixture/item", extras=[IntentExtra(key="message", string_value="-hello\nworld")])
    response = device.android.start_intent_activity(intent)
    assert response.activity.class_name == "test.app.Entry"
    request, = fake.android.intents
    assert request.attached_device_id == device.attached_device_id
    assert request.client_connection_id == device.owner_connection.id
    assert request.intent == intent


def test_app_usage_reads_name_the_app_and_unwrap_their_lists(fake, device):
    android = device.android
    lock, = android.list_wake_locks("test.app")
    assert lock.on_behalf and not lock.HasField("held_ms")
    assert android.audio_usage("test.app").recorders[0].source == "MIC"
    assert android.list_location_requests("test.app")[0].HasField("interval_ms")
    assert android.list_sensor_listeners("test.app")[0].sensor == "Light"
    assert android.list_app_ops("test.app")[0].name == "CAMERA"
    assert len(fake.android.app_requests) == 5
    for request in fake.android.app_requests:
        assert (request.app.package_name, request.app.attached_device_id) == ("test.app", device.attached_device_id)


@pytest.mark.parametrize("replaced", ["NOT_FOUND", "WAIT_TIMEOUT"])
def test_an_app_that_is_not_installed_is_its_own_error(fake, device, replaced):
    fake.devices.responder = lambda command: pb.CommandResult(error=pb.Error(
        code=pb.ERR_AUT_NOT_INSTALLED, detail=replaced, message="com.shop is not installed", package_name="com.shop",
    ))
    app = device.app("com.shop")
    for call in (lambda: app.element(text("Pay")).tap(), lambda: app.wait(text("Pay")).visible(), app.await_visible):
        with pytest.raises(AppNotInstalledError) as failure:
            call()
        assert failure.value.code is ErrorCode.AUT_NOT_INSTALLED
        assert (failure.value.detail, failure.value.package_name) == (replaced, "com.shop")


def test_leaving_the_block_reports_a_quarantined_detach(fake, device):
    fake.devices.detach_quarantine = "driver would not die"
    with pytest.raises(DeviceQuarantinedError, match="emulator-5554 quarantined on detach: driver would not die"):
        with device:
            pass


def test_a_quarantined_detach_never_replaces_the_failure_of_the_block(fake, device):
    fake.devices.detach_quarantine = "driver would not die"
    with pytest.raises(KeyError) as body:
        with device:
            raise KeyError("body")
    assert "driver would not die" in str(body.value.tap_cleanup_errors[0])


def test_fragment_stack_reads_the_package_and_marks_an_activity_without_fragments(device):
    top, old = device.android.fragment_stack("com.test")

    assert top.component.class_name == "com.test.Main"
    assert [(f.class_name, f.added) for f in top.fragment_manager.fragments] == [
        ("DetailsFragment", True), ("HomeFragment", False),
    ]
    assert [o.action for o in top.fragment_manager.back_stack[0].operations] == ["REMOVE", "ADD"]
    assert not old.loaded and not old.HasField("fragment_manager")
