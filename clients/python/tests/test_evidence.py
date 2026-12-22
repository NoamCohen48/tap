"""Evidence of a failed step on a device: what it shows, when it was read and what it costs."""
# pyright: reportAttributeAccessIssue=false, reportIncompatibleMethodOverride=false, reportMissingImports=false
import time

import pytest
from conftest import launch
from tap_e2e import CommandError, EvidenceMissingReason, EvidenceStatus, WaitTimeoutError, desc, res, text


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
