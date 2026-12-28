"""Contacts, calendar events, calls and text messages, as an app on the device reads them."""
# pyright: reportMissingImports=false

import dataclasses
from datetime import date, datetime, timedelta, timezone
from zoneinfo import ZoneInfo

import pytest
from tap_e2e import (
    Capability,
    ContactEmail,
    ContactPhone,
    ContactPointType,
    FailureReason,
    PhoneCallType,
    ServerError,
    TextMessageFolder,
    text,
    text_starts_with,
)

from conftest import launch

# What a shell, SQL and the output of `content` could each read as their own.
AWKWARD = "It's 9:30, \"_id=1\" \\ 50% $HOME — שלום 🎉\nRow: 1 _id=2, data1=x"
PERMISSIONS = ("READ_CONTACTS", "READ_CALENDAR", "READ_CALL_LOG", "READ_SMS")


def _app(device):
    app = launch(device)
    for permission in PERMISSIONS:
        app.grant_permission(f"android.permission.{permission}")
    app.cold_launch(".DeviceDataActivity")
    app.wait(text("End of device data")).visible()
    return app


def _records(device):
    """The ids of everything the device has, by kind."""
    data = device.data
    found = {"contacts": data.contacts.list(), "events": data.calendar_events.list()}
    if device.supports(Capability.CALL_LOG):
        found["calls"] = data.calls.list()
    if device.supports(Capability.TEXT_MESSAGES):
        found["messages"] = data.messages.list()
    assert not any(one.added_by_tap for records in found.values() for one in records)
    return {kind: {one.id for one in records} for kind, records in found.items()}


def test_an_app_sees_what_was_created_until_detach(tap_connection, tap_config):
    serial = sorted(tap_config.serials)[0]
    device = tap_connection.attach_device(serial)
    try:
        before = _records(device)
        data = device.data
        ann = data.contacts.create("Ann Tap", phones=[ContactPhone("+15550100", ContactPointType.WORK)], starred=True)
        assert ann.contact_id > 0
        start = datetime.now(timezone.utc).replace(microsecond=0) + timedelta(days=1)
        data.calendar_events.create("Stand-up", start, calendar="Work", recurrence_rule="FREQ=DAILY;COUNT=2", reminder_minutes=[10])
        shown = ["Contact: Ann Tap, +15550100, favorite", "Event: Stand-up in Work"]
        if "calls" in before:
            data.calls.create("+15550100", PhoneCallType.MISSED, name="Ann Tap")
            shown.append("Call: +15550100, type 3, 0 s")
        if "messages" in before:
            data.messages.create("BANK", "Code 1234")
            shown.append("Message: BANK: Code 1234")
        app = _app(device)
        for line in shown:
            assert app.element(text(line)).count() == (2 if line.startswith("Event") else 1), line
    finally:
        assert device.detach() is None

    device = tap_connection.attach_device(serial)
    try:
        assert _records(device) == before
        app = _app(device)
        for name in ("Contact: Ann Tap", "Event: Stand-up", "Message: BANK: Code 1234"):
            assert app.element(text_starts_with(name)).count() == 0
    finally:
        assert device.detach() is None


def test_records_read_back_as_they_were_given(tap_device):
    data = tap_device.data
    contact = data.contacts.create(
        AWKWARD, phones=["+1 555-0100", "*123#"], emails="ann+tap@example.com", organization="A:B", job_title="C\\D",
        postal_address="1 Main St\nSpringfield", note=AWKWARD,
    )
    assert (contact.name, contact.note) == (AWKWARD, AWKWARD)
    assert [phone.number for phone in contact.phones] == ["+1 555-0100", "*123#"]
    assert (contact.organization, contact.job_title, contact.postal_address) == ("A:B", "C\\D", "1 Main St\nSpringfield")
    assert contact in data.contacts.list()

    trip = data.calendar_events.create("Trip", date(2026, 5, 4), date(2026, 5, 7), description=AWKWARD)
    assert (trip.start, trip.end, trip.all_day, trip.description) == (date(2026, 5, 4), date(2026, 5, 7), True, AWKWARD)
    assert trip in data.calendar_events.list()

    moment = datetime(2026, 5, 4, 7, 30, tzinfo=timezone.utc)
    if tap_device.supports(Capability.CALL_LOG):
        call = data.calls.create("+15550100", PhoneCallType.OUTGOING, time=moment, duration_seconds=65, name=AWKWARD)
        assert (call.type, call.time, call.duration_seconds, call.name) == (PhoneCallType.OUTGOING, moment, 65, AWKWARD)
        assert call in data.calls.list()
    if tap_device.supports(Capability.TEXT_MESSAGES):
        message = data.messages.create("+15550100", AWKWARD, TextMessageFolder.SENT, time=moment)
        assert (message.body, message.folder, message.time, message.read) == (AWKWARD, TextMessageFolder.SENT, moment, True)
        assert message in data.messages.list()


def test_only_a_created_record_can_be_deleted(tap_device):
    data = tap_device.data
    one, other = data.contacts.create("One"), data.contacts.create("Other")
    data.contacts.delete(one)
    left = {contact.id for contact in data.contacts.list()}
    assert one.id not in left and other.id in left
    with pytest.raises(ServerError) as error:
        data.contacts.delete(one)
    assert error.value.reason is FailureReason.DEVICE_DATA
    with pytest.raises(ServerError) as error:
        data.contacts.update(one, name="Again")
    assert error.value.reason is FailureReason.DEVICE_DATA


def test_an_app_sees_an_update(tap_device):
    data = tap_device.data
    ann = data.contacts.create("Ann Tap", phones=["+15550100", "+15550101"], organization="Example", job_title="Tester", note="Kept", starred=True)
    start = datetime.now(timezone.utc).replace(microsecond=0) + timedelta(days=1)
    event = data.calendar_events.create("Stand-up", start, start + timedelta(minutes=15), location="Here", reminder_minutes=10)
    _app(tap_device)

    changed = data.contacts.update(ann, name=AWKWARD.splitlines()[0], phones=ContactPhone("+15550102", ContactPointType.WORK), job_title="", starred=False)
    assert changed == dataclasses.replace(
        ann, name=AWKWARD.splitlines()[0], phones=(ContactPhone("+15550102", ContactPointType.WORK),), job_title="", starred=False)
    assert changed in data.contacts.list()
    named = data.contacts.update(changed, name="Ann Cohen", emails="ann@example.com", postal_address="1 Main St")
    assert named == dataclasses.replace(changed, name="Ann Cohen", emails=(ContactEmail("ann@example.com"),), postal_address="1 Main St")

    later = start + timedelta(days=1)
    moved = data.calendar_events.update(event, title="Moved", start=later, reminder_minutes=[5, 30])
    assert (moved.start, moved.end, moved.location, moved.reminder_minutes) == (later, later + timedelta(minutes=15), "Here", (5, 30))
    twice = data.calendar_events.update(event, recurrence_rule="FREQ=DAILY;COUNT=2", reminder_minutes=())
    assert (twice.start, twice.end, twice.reminder_minutes) == (moved.start, moved.end, ())

    shown = ["Contact: Ann Cohen, +15550102"]
    if tap_device.supports(Capability.CALL_LOG):
        call = data.calls.create("+15550100", name="Ann", time=start)
        missed = data.calls.update(call, type=PhoneCallType.MISSED, duration_seconds=3, name="")
        assert missed == dataclasses.replace(call, type=PhoneCallType.MISSED, duration_seconds=3, name="")
        shown.append("Call: +15550100, type 3, 3 s")
    if tap_device.supports(Capability.TEXT_MESSAGES):
        message = data.messages.create("BANK", "Code 1234")
        read = data.messages.update(message, body=AWKWARD, read=True)
        assert read == dataclasses.replace(message, body=AWKWARD, read=True)
        assert data.messages.update(message, body="Code 5678") == dataclasses.replace(read, body="Code 5678")
        shown.append("Message: BANK: Code 5678")
    app = _app(tap_device)
    for line in shown:
        assert app.element(text(line)).count() == 1, line
    assert app.element(text("Event: Moved in Tap")).count() == 2
    assert app.element(text_starts_with("Event: Stand-up")).count() == 0

    day = data.calendar_events.update(event, start=date(2026, 5, 4), recurrence_rule="")
    assert (day.start, day.end, day.all_day, day.recurrence_rule) == (date(2026, 5, 4), date(2026, 5, 5), True, "")
    noon = datetime(2026, 5, 4, 12, tzinfo=ZoneInfo("Europe/Paris"))
    timed = data.calendar_events.update(event, start=noon)
    assert (timed.start, timed.end, timed.time_zone) == (noon, noon + timedelta(hours=1), "Europe/Paris")
