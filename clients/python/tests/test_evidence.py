"""Evidence of a failed step on a device: what it shows, when it was read and what it costs."""
# pyright: reportAttributeAccessIssue=false, reportIncompatibleMethodOverride=false, reportMissingImports=false
import time

import pytest
from conftest import launch
from tap_e2e import (
    CommandError, EvidenceMissingReason, EvidenceMoment, EvidencePolicy, EvidenceStatus, WaitTimeoutError, desc, res, text,
)


def _texts(evidence):
    return {node.text for node in evidence.screen.nodes}


def test_a_timeout_shows_the_screen_it_ended_on_not_the_next_one(tap_device, record_property):
    app = launch(tap_device)
    app.wait(res("view_button")).visible()
    with pytest.raises(WaitTimeoutError) as timeout:
        app.wait(text("Never shown"), timeout=1).visible()
    # Sent at once, and still too late to change what the evidence shows.
    started = time.monotonic()
    tap_device.press_home()
    next_command_ms = round((time.monotonic() - started) * 1000)
    evidence = tap_device.evidence(timeout.value)
    assert "Fault taps: 0" in _texts(evidence)
    assert evidence.commands_between == 0
    assert evidence.image is not None and evidence.image.bytes[:2] == b"\xff\xd8"
    assert max(evidence.image.width, evidence.image.height) <= 1280
    assert evidence.image_part.after_command_ms <= evidence.screen_part.after_command_ms <= 2_000
    record_property("evidence_picture_ms", evidence.image_part.after_command_ms)
    record_property("evidence_screen_ms", evidence.screen_part.after_command_ms)
    record_property("evidence_next_command_ms", next_command_ms)


def test_an_action_refused_before_input_has_evidence(tap_device):
    app = launch(tap_device)
    with pytest.raises(CommandError) as missing:
        app.element(res("no_such_button")).tap()
    evidence = tap_device.evidence(missing.value)
    assert evidence.request_id == missing.value.request_id
    assert evidence.screen_part.status is EvidenceStatus.CAPTURED


def test_a_secure_window_has_a_screen_and_no_picture(tap_device):
    app = launch(tap_device, ".SecureActivity")
    app.wait(text("Account 12")).visible()
    evidence = tap_device.evidence(tap_device.capture_evidence())
    assert evidence.image is None
    assert evidence.image_part.reason is EvidenceMissingReason.SECURE_WINDOW
    assert "Account 12" in _texts(evidence)


@pytest.mark.tap_allow_app_death
def test_a_hung_app_keeps_the_failure_and_says_what_is_missing(tap_device):
    app = launch(tap_device, ".DyingActivity")
    app.element(desc("hang_button")).tap()
    started = time.monotonic()
    evidence = tap_device.evidence(tap_device.capture_evidence())
    assert time.monotonic() - started < 6
    for part in (evidence.screen_part, evidence.image_part):
        assert part.status is EvidenceStatus.CAPTURED or part.reason in (
            EvidenceMissingReason.TIMED_OUT, EvidenceMissingReason.DRIVER_BUSY,
        )
    app.force_stop()


def test_every_input_is_kept_with_the_screen_it_was_made_on(tap_device, record_property):
    app = launch(tap_device)
    button = app.element(res("view_button"))
    app.wait(res("view_button")).visible()
    bounds = button.snapshot().bounds
    plain = _timed(button.tap)
    tap_device.set_evidence_policy(EvidencePolicy(before_input=True, packages=(app.package_name,)))
    recorded = _timed(button.tap)
    tap_device.press_home()
    app.wait(res("view_button")).gone()
    tap_device.set_evidence_policy(EvidencePolicy())  # home is on screen now: another app
    history = tap_device.client.history
    # The connection is the whole run's: its newest entries, back in order.
    page = list(history.read(connections=[tap_device.owner_connection], serials=[tap_device.serial], newest_first=True))[::-1]
    # The failures of the tests before are kept too, each under its own attachment.
    kept = [e.evidence for e in page if e.evidence is not None and e.evidence.attached_device_id == tap_device.attached_device_id]
    assert [e.moment for e in kept] == [EvidenceMoment.BEFORE_INPUT, EvidenceMoment.BEFORE_INPUT, EvidenceMoment.CLOSING]
    tapped, home, closing = kept
    calls = {entry.call.seq: entry.call for entry in page if entry.call is not None}
    assert "tap" in calls[tapped.call_seq].command and "press_key" in calls[home.call_seq].command
    assert tapped.target.bounds == (bounds,) and home.target is None
    x, y = tapped.target.touch
    assert bounds.left <= x < bounds.right and bounds.top <= y < bounds.bottom
    screen = tap_device.client.evidence(tapped)
    assert "Fault taps: 0" in _texts(screen) and max(screen.image.width, screen.image.height) <= 640
    assert screen.screen.font_scale > 0 and screen.screen.locales
    assert closing.package_name != app.package_name
    assert closing.screen_part.reason is EvidenceMissingReason.OTHER_APP
    record_property("tap_ms", plain)
    record_property("recorded_tap_ms", recorded)


def test_the_screen_after_an_input_settles_only_when_asked(tap_device):
    app = launch(tap_device)
    app.wait(res("view_button")).visible()
    tap_device.set_evidence_policy(EvidencePolicy(after_input=True, settle=2))
    app.element(res("view_button")).tap()
    tap_device.set_evidence_policy(EvidencePolicy())
    page = tap_device.client.history.read(
        connections=[tap_device.owner_connection], serials=[tap_device.serial], newest_first=True,
    )
    after = [e.evidence for e in page if e.evidence is not None and e.evidence.moment is EvidenceMoment.AFTER_INPUT]
    assert len(after) == 1 and after[0].settled is True and after[0].screen_part.after_command_ms >= 100


def test_a_wait_that_succeeded_keeps_the_screen_that_ended_it(tap_device):
    app = launch(tap_device)
    tap_device.set_evidence_policy(EvidencePolicy(after_wait=True))
    app.wait(text("Fault taps: 0")).visible()
    tap_device.set_evidence_policy(EvidencePolicy())
    page = tap_device.client.history.read(
        connections=[tap_device.owner_connection], serials=[tap_device.serial], newest_first=True,
    )
    (after,) = (e.evidence for e in page if e.evidence is not None and e.evidence.moment is EvidenceMoment.AFTER_WAIT)
    screen = tap_device.client.evidence(after)
    assert "Fault taps: 0" in _texts(screen) and screen.image is not None


def _timed(action) -> int:
    started = time.monotonic()
    action()
    return round((time.monotonic() - started) * 1000)
