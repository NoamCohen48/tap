"""The commands that add contacts, calendar events, calls and text messages to the device."""
# pyright: reportMissingImports=false
import json
from datetime import date

import pytest
import tap_e2e
from tap_e2e import Contacts
from tap_e2e import _gen as pb

from tap_agent import AgentError, cli
from tap_agent.core import EXIT_USAGE


def _run(agent, *words):
    return cli.run(cli.parser().parse_args(list(words)), agent)


def test_created_records_print_as_json_with_their_id(fake, agent):
    agent.attach("emulator-5554")
    contact = json.loads(_run(agent, "create-contact", "Ann", "--phone", "+15550100", "--phone", "work:+15550101", "--email", "ann@example.com"))
    assert [phone["type"] for phone in contact["phones"]] == ["MOBILE", "WORK"]
    assert (contact["id"], contact["emails"][0]["address"], contact["added_by_tap"]) == (1, "ann@example.com", True)
    event = json.loads(_run(agent, "create-calendar-event", "Trip", "2026-05-04", "2026-05-07", "--reminder", "10"))
    assert (event["start"], event["end"], event["all_day"], event["reminder_minutes"]) == ("2026-05-04", "2026-05-07", True, [10])
    timed = json.loads(_run(agent, "create-calendar-event", "Call", "2026-05-04T09:30Z"))
    assert timed["end"].startswith("2026-05-04T10:30")
    call = json.loads(_run(agent, "create-call", "+15550100", "missed", "--time", "2026-05-04T09:30+02:00", "--duration", "1m"))
    assert (call["type"], call["duration_seconds"], call["time"][:16]) == ("MISSED", 60, "2026-05-04T07:30")
    message = json.loads(_run(agent, "create-message", "BANK", "Code 1234", "--folder", "sent"))
    assert (message["folder"], message["body"]) == ("SENT", "Code 1234")


def test_list_update_and_delete(fake, agent, monkeypatch):
    agent.attach("emulator-5554")
    assert json.loads(agent.list_device_data("contacts"))[0]["name"] == "Bob"
    assert len(json.loads(agent.list_device_data("calls"))) == 2
    with pytest.raises(AgentError, match="created no 1"):
        agent.delete_device_data("contacts", 1)
    own = agent._device(None).data.contacts.create("Ann")
    monkeypatch.setattr(Contacts, "list", lambda self: [own])
    _run(agent, "update-contact", "1", "--name", "Bob", "--phone", "", "--note", "", "--no-starred")
    sent = fake.data.requests[-1]
    assert (sorted(sent.fields), sent.contact) == (["name", "note", "phones", "starred"], pb.Contact(id=1, name="Bob"))
    with pytest.raises(ValueError, match="at least one"):
        _run(agent, "update-contact", "1")
    assert agent.delete_device_data("contacts", own.id) == "deleted 1 from the device's contacts"
    assert fake.data.requests[-1].kind == pb.DEVICE_DATA_KIND_CONTACT


def test_the_other_kinds_update_what_is_given(fake, agent, monkeypatch):
    agent.attach("emulator-5554")
    data = agent._device(None).data
    records = {"CalendarEvents": data.calendar_events.create("Call", date(2026, 5, 4)), "PhoneCalls": data.calls.create("1"), "TextMessages": data.messages.create("1", "x")}
    for group, record in records.items():
        monkeypatch.setattr(getattr(tap_e2e, group), "list", lambda self, record=record: [record])
    for words, fields in [
        (("update-calendar-event", "1", "--start", "2026-05-05", "--no-reminders"), ["all_day", "reminder_minutes", "start_ms"]),
        (("update-calendar-event", "1", "--reminder", "5", "--location", ""), ["location", "reminder_minutes"]),
        (("update-call", "2", "--type", "missed", "--duration", "1m"), ["duration_s", "type"]),
        (("update-message", "3", "--read"), ["read"]),
    ]:
        _run(agent, *words)
        assert sorted(fake.data.requests[-1].fields) == fields, words


@pytest.mark.parametrize("step", [
    lambda a: a.create_contact(),
    lambda a: a.create_contact("Ann", phones=["fax:1"]),
    lambda a: a.create_calendar_event("x", "tomorrow"),
    lambda a: a.create_calendar_event("x", "2026-05-04", "2026-05-04T10:00"),
    lambda a: a.create_message("1", "x", time="09:30"),
])
def test_bad_arguments_are_refused_before_the_device(fake, agent, step):
    agent.attach("emulator-5554")
    with pytest.raises(ValueError) as error:
        step(agent)
    assert getattr(error.value, "exit_code", EXIT_USAGE) == EXIT_USAGE
    assert not fake.data.requests
