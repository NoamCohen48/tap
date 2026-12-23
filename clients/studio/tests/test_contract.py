"""Import, replay and export read a command the same way: every field a recording may hold is sent
by a replay as it was recorded, and by the exported test as by the replay."""
from __future__ import annotations

import pytest
from google.protobuf import json_format

from tap_e2e import proto as tap
from tap_studio import steps
from tap_studio._gen import studio_pb2 as pb
from tap_studio.export import to_pytest
from tap_studio.recording import ACTION_OPS, APP_WAIT_OPS, DEVICE_WAIT_OPS, loads, dumps, validate

from .test_export import ACTIONS, APP_WAITS, DEVICE_WAITS, action, device_action, recording, run_exported
from .test_steps import sent

MATCH = {"package_name": "com.a", "title": "New", "text": "from Ada", "mode": "MATCH_CONTAINS", "ignore_case": True}

# With the documents of test_export, these set every field of every command a step can hold.
MORE = {
    "swipe": action("swipe", direction="DIR_LEFT", distance_percent=35),
    "custom_action": action("perform_accessibility_action", custom="Archive"),
    "key_long_press": device_action("press_key", key_code=26, long_press=True),
    "key_held": device_action("press_key", key_code=25, duration_ms=800, count=3, interval_ms=250),
    "key_counted": device_action("press_key", key_code=66, count=2),
    "permission_accuracy": device_action("choose_permission", choice="PERMISSION_ALLOW_ONE_TIME", accuracy="LOCATION_PRECISE"),
    "open_notification": device_action("open_notification", match=MATCH, action="Reply"),
    "dismiss_notification": device_action("dismiss_notification", match=MATCH),
    "stable_package": {"app_wait": {"command": {"wait_screen_stable": {"package_name": "com.a", "stable_for_ms": 250, "signal": "STABILITY_PIXELS"}}}},
    "toast": {"device_wait": {"command": {"await_toast": {"text": "Saved", "mode": "MATCH_EXACT", "package_name": "com.a", "ignore_case": True}}}},
    "notification": {"device_wait": {"command": {"await_notification": {"match": MATCH}}}},
}
DOCUMENTS = {**ACTIONS, **APP_WAITS, **DEVICE_WAITS, **{f"{name}-more": document for name, document in MORE.items()}}

NOT_REPLAYED = {
    ("set_text", "sensitive"),  # held as a named secret instead, and refused otherwise
}
"""Fields no recorded command carries, each refused by the validator."""


def command_of(step: pb.Step) -> tap.Command:
    return getattr(step, step.WhichOneof("kind")).command


@pytest.mark.parametrize("name", DOCUMENTS)
def test_a_replay_and_the_export_send_the_recorded_command(name, daemon, device):
    made = loads(dumps(recording(DOCUMENTS[name])))
    expected = tap.Command()
    expected.CopyFrom(command_of(made.steps[0]))
    expected.ClearField("timeout_ms")
    daemon.devices.commands.clear()
    steps.run(device, made.steps[0])
    assert sent(daemon)[-1] == expected
    daemon.devices.commands.clear()
    run_exported(to_pytest(made), device)
    assert sent(daemon)[-1] == expected


@pytest.mark.parametrize("op", (*ACTION_OPS, *APP_WAIT_OPS, *DEVICE_WAIT_OPS))
def test_every_field_of_a_command_is_covered(op):
    """A field added to the wire contract fails here until a recording can replay it."""
    messages = [getattr(command_of(json_format.ParseDict(d, pb.Step())), op) for d in DOCUMENTS.values()
                if command_of(json_format.ParseDict(d, pb.Step())).WhichOneof("op") == op]
    seen: set[str] = set()
    for message in messages:
        seen |= {field.name for field, _ in message.ListFields()}
    known = {field.name for field in messages[0].DESCRIPTOR.fields}
    assert known - seen == {field for refused, field in NOT_REPLAYED if refused == op}


def test_a_sensitive_value_is_never_held_replayed_or_exported():
    made = recording(action("set_text", text="DEMO"))
    made.steps[0].action.command.set_text.sensitive = True
    for refuse in (validate, to_pytest):
        with pytest.raises(ValueError, match="names a secret") as refused:
            refuse(made)
        assert "DEMO" not in str(refused.value)
