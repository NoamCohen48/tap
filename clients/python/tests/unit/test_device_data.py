"""``Device.data`` and ``AsyncDevice.data`` against an in-process server."""

import asyncio
import inspect
from datetime import date, datetime, timedelta, timezone
from zoneinfo import ZoneInfo

import pytest

import tap_e2e
from tap_e2e import (
    AsyncTapClient,
    CalendarEvent,
    Contact,
    ContactEmail,
    ContactPhone,
    ContactPointType,
    FailureReason,
    PhoneCallType,
    ServerError,
    TextMessageFolder,
)
from tap_e2e import _gen as pb

from .conftest import TOKEN

NINE = datetime(2026, 5, 4, 9, 0, tzinfo=ZoneInfo("Europe/Paris"))


def test_a_contact_keeps_its_details_and_is_deleted_by_its_id(fake, device):
    added = device.data.contacts.create(
        "Ann", phones=["+15550100", ContactPhone("+15550101", ContactPointType.WORK)], emails="ann@example.com",
        organization="Example", starred=True,
    )
    assert added == Contact(
        id=1, contact_id=0, name="Ann", phones=(ContactPhone("+15550100"), ContactPhone("+15550101", ContactPointType.WORK)),
        emails=(ContactEmail("ann@example.com", ContactPointType.HOME),), organization="Example", starred=True, added_by_tap=True,
    )
    device.data.contacts.delete(added)
    create, delete = fake.data.requests
    assert create.client_connection_id == device.owner_connection.id
    assert create.attached_device_id == delete.attached_device_id == device.attached_device_id
    assert (delete.kind, delete.id) == (pb.DEVICE_DATA_KIND_CONTACT, 1)
    with pytest.raises(TypeError, match="str"):
        device.data.contacts.delete("Ann")


def test_an_event_takes_its_zone_from_its_start_and_lasts_an_hour(fake, device):
    event = device.data.calendar_events.create("Stand-up", NINE, reminder_minutes=10, recurrence_rule="FREQ=DAILY;COUNT=2")
    assert (event.start, event.end, event.time_zone) == (NINE, NINE + timedelta(hours=1), "Europe/Paris")
    assert event.start.utcoffset() == timedelta(hours=2)
    assert (event.calendar, event.reminder_minutes, event.all_day) == ("Tap", (10,), False)
    naive = datetime(2026, 5, 4, 9, 0)
    device.data.calendar_events.create("Local", naive, naive + timedelta(minutes=5))
    sent = fake.data.requests[-1].event
    assert sent.start_ms == int(naive.timestamp() * 1000)
    assert sent.time_zone == ""  # the device's


def test_a_date_makes_an_all_day_event(fake, device):
    event = device.data.calendar_events.create("Trip", date(2026, 5, 4), date(2026, 5, 7), calendar="Travel")
    assert (event.start, event.end, event.all_day, event.calendar) == (date(2026, 5, 4), date(2026, 5, 7), True, "Travel")
    assert fake.data.requests[0].event.start_ms == 1_777_852_800_000  # midnight in UTC
    assert device.data.calendar_events.create("Day", date(2026, 5, 4)).end == date(2026, 5, 5)
    with pytest.raises(TypeError, match="both"):
        device.data.calendar_events.create("Mixed", date(2026, 5, 4), NINE)


def test_calls_and_messages(fake, device):
    call = device.data.calls.create("+15550100", PhoneCallType.MISSED, time=NINE, name="Ann")
    assert (call.type, call.time, call.name) == (PhoneCallType.MISSED, NINE, "Ann")
    message = device.data.messages.create("BANK", "Code 1234")
    assert (message.folder, message.body, message.read) == (TextMessageFolder.INBOX, "Code 1234", False)
    assert fake.data.requests[-1].message.time_ms == 0  # the device's own time
    with pytest.raises(ValueError):
        device.data.calls.create("1", PhoneCallType.UNKNOWN)
    with pytest.raises(ValueError):
        device.data.messages.create("1", "x", TextMessageFolder.UNKNOWN)


def test_lists_keep_what_this_client_has_no_name_for(device):
    assert device.data.contacts.list()[0].phones == (ContactPhone("1", ContactPointType.OTHER),)
    voicemail, other = device.data.calls.list()
    assert (voicemail.type, other.type) == (PhoneCallType.VOICEMAIL, PhoneCallType.UNKNOWN)
    assert voicemail.time == datetime(1970, 1, 1, 0, 0, 1, 500_000, tzinfo=timezone.utc)
    assert device.data.messages.list()[0].folder is TextMessageFolder.UNKNOWN
    event, = device.data.calendar_events.list()
    assert isinstance(event, CalendarEvent)
    assert (event.time_zone, event.start.tzinfo) == ("Mars/Base", timezone.utc)


def test_a_refusal_has_its_reason(fake, device):
    fake.data.failure = pb.FAILURE_REASON_DEVICE_DATA
    with pytest.raises(ServerError) as error:
        device.data.contacts.create("Ann")
    assert error.value.reason is FailureReason.DEVICE_DATA


def test_the_async_methods_are_the_same(fake):
    async def run():
        async with AsyncTapClient(fake.address, TOKEN) as client, client.connect("test") as connection:
            async with connection.attach_device("emulator-5554") as device:
                contact = await device.data.contacts.create("Ann", phones="+15550100")
                assert (await device.data.contacts.update(contact, name="Bob")).name == "Bob"
                await device.data.contacts.delete(contact)
                assert contact.phones == (ContactPhone("+15550100"),)
                assert (await device.data.calendar_events.create("Day", date(2026, 5, 4))).all_day
                assert (await device.data.calls.create("1")).type is PhoneCallType.INCOMING
                assert (await device.data.messages.create("1", "x", TextMessageFolder.SENT)).folder is TextMessageFolder.SENT
                data = device.data
                found = [await data.contacts.list(), await data.calendar_events.list(), await data.calls.list(), await data.messages.list()]
                assert [len(records) for records in found] == [1, 1, 2, 1]

    asyncio.run(run())
    for kind in ("Contacts", "CalendarEvents", "PhoneCalls", "TextMessages"):
        methods = {name: value for name, value in vars(getattr(tap_e2e, kind)).items() if not name.startswith("_")}
        assert list(methods) == ["create", "list", "update", "delete"]
        for name, method in methods.items():
            assert inspect.signature(getattr(getattr(tap_e2e, f"Async{kind}"), name)) == inspect.signature(method), (kind, name)


def test_an_update_names_what_is_given_also_when_it_is_empty(fake, device):
    data = device.data
    ann = data.contacts.create("Ann")
    data.contacts.update(ann, name="Bob", phones="1", emails=(), starred=False)
    sent = fake.data.requests[-1]
    assert (sorted(sent.fields), sent.contact.id) == (["emails", "name", "phones", "starred"], ann.id)
    assert sent.contact == pb.Contact(id=ann.id, name="Bob", phones=[pb.ContactPhone(number="1", type=pb.CONTACT_POINT_TYPE_MOBILE)])

    event = data.calendar_events.create("Call", NINE)
    for changes, fields in [
        ({"title": "x"}, ["title"]),
        ({"start": NINE}, ["all_day", "start_ms", "time_zone"]),
        ({"end": NINE.astimezone(timezone.utc)}, ["all_day", "end_ms"]),
        ({"start": date(2026, 5, 4), "reminder_minutes": 5}, ["all_day", "reminder_minutes", "start_ms"]),
        ({"reminder_minutes": 0}, ["reminder_minutes"]),
    ]:
        data.calendar_events.update(event, **changes)
        assert sorted(fake.data.requests[-1].fields) == fields
    with pytest.raises(TypeError, match="both"):
        data.calendar_events.update(event, start=NINE, end=date(2026, 5, 4))

    call = data.calls.create("1")
    data.calls.update(call, type=PhoneCallType.MISSED, duration_seconds=0)
    assert (sorted(fake.data.requests[-1].fields), fake.data.requests[-1].call.type) == (["duration_s", "type"], pb.PHONE_CALL_TYPE_MISSED)
    message = data.messages.create("BANK", "Hi")
    data.messages.update(message, read=True)
    assert (list(fake.data.requests[-1].fields), fake.data.requests[-1].message.read) == (["read"], True)
    with pytest.raises(TypeError, match="TextMessage"):
        data.messages.update(call, read=True)
