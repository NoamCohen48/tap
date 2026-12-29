"""The contacts, calendar events, calls and text messages that apps on the device read."""

from typing import Annotated, Literal

from ..core import DEVICE_DATA_KINDS, Agent
from .common import Device, whole_seconds
from .registry import NOT_TWICE, READS, Arg, command

Kind = Annotated[Literal[tuple(DEVICE_DATA_KINDS)], Arg("Which of the device's data.")]  # pyright: ignore[reportInvalidTypeForm]
Time = Annotated[str | None, Arg("ISO 8601, such as 2026-05-04T09:30; without an offset it is in this computer's zone. Omit for now.")]
Text = Annotated[str | None, Arg("Empty clears it.", blank=True)]


@command("create-contact", help="Create a contact on the device until release", effect=NOT_TWICE)
def create_contact(
    agent: Agent, device: Device, name: Annotated[str, Arg("The name to show; a contact without one needs a phone or an email.", blank=True)] = "", *,
    phones: Annotated[list[str], Arg("Numbers, mobile unless given as home:NUMBER, work:NUMBER or other:NUMBER.",
                                     cli_help="A number, mobile unless given as home:NUMBER, work:NUMBER or other:NUMBER (repeatable)", flags=("--phone",), metavar="NUMBER")] = [],  # noqa: B006
    emails: Annotated[list[str], Arg("Addresses, home unless given as work:ADDRESS or other:ADDRESS.",
                                     cli_help="An address, home unless given as work:ADDRESS or other:ADDRESS (repeatable)", flags=("--email",), metavar="ADDRESS")] = [],  # noqa: B006
    organization: str = "", job_title: str = "", postal_address: str = "", note: str = "",
    starred: Annotated[bool, Arg("Add it to the favorites.")] = False,
):
    """Create a contact for apps on the device to find. It is on the device only, in no account, and
    release deletes it. Prints it as JSON, with its id."""
    return agent.create_contact(name, device, phones=phones, emails=emails, organization=organization, job_title=job_title,
                             postal_address=postal_address, note=note, starred=starred)


@command("create-calendar-event", help="Create a calendar event on the device until release", effect=NOT_TWICE)
def create_calendar_event(
    agent: Agent, device: Device, title: str,
    start: Annotated[str, Arg("ISO 8601: a date (2026-05-04) for an all-day event, or a time (2026-05-04T09:30), in this computer's zone without an offset.")],
    end: Annotated[str | None, Arg("As {start}, and not part of the event; omit for one hour, or one day.")] = None, *,
    calendar: Annotated[str, Arg("The calendar's name. Tap makes one of its own, also when the device has one of that name.")] = "Tap",
    location: str = "", description: str = "",
    time_zone: Annotated[str | None, Arg("The event's zone as an IANA name; omit for the device's.")] = None,
    recurrence_rule: Annotated[str, Arg("When it repeats, as in RFC 5545: FREQ=WEEKLY;COUNT=3.")] = "",
    reminder_minutes: Annotated[list[int], Arg("Minutes before the start to notify, for real.",
                                               cli_help="Minutes before the start to notify, for real (repeatable)", flags=("--reminder",), metavar="MINUTES")] = [],  # noqa: B006
):
    """Create a calendar event for apps on the device to find. Release deletes it with its calendar.
    Prints it as JSON, with its id."""
    return agent.create_calendar_event(title, start, end, device, calendar=calendar, location=location, description=description,
                                    time_zone=time_zone, recurrence_rule=recurrence_rule, reminder_minutes=reminder_minutes)


@command("create-call", help="Create a call in the device's call log until release", effect=NOT_TWICE)
def create_call(
    agent: Agent, device: Device, number: str,
    type: Literal["incoming", "outgoing", "missed", "rejected", "blocked"] = "incoming", *,  # noqa: A002
    time: Time = None,
    duration: Annotated[float | None, Arg("How long it lasted; omit for 0.", unit="seconds", ge=0, parse=whole_seconds)] = None,
    name: Annotated[str, Arg("The name saved with the call.")] = "",
):
    """Create a call in the call log (Android 12+). Nothing rings or dials, and release deletes it.
    Prints it as JSON, with its id."""
    return agent.create_call(number, type, device, time=time, duration=duration, name=name)


@command("create-message", help="Create a text message (SMS) on the device until release", effect=NOT_TWICE)
def create_message(
    agent: Agent, device: Device, address: Annotated[str, Arg("The other side: a number, or a sender name such as BANK.")], body: str, *,
    folder: Literal["inbox", "sent"] = "inbox", time: Time = None,
    read: Annotated[bool, Arg("Mark it as read.")] = False,
):
    """Create a text message (SMS) in the device's message store (Android 10+). Nothing is sent, no
    notification shows and no app is told that it arrived; on an emulator, emulator_action
    SMS_INCOMING does that. Release deletes it. Prints it as JSON, with its id."""
    return agent.create_message(address, body, device, folder=folder, time=time, read=read)


Id = Annotated[int, Arg("Its id, as create-* and list-device-data print it.")]


@command("update-contact", help="Change a contact that this session created", effect=NOT_TWICE)
def update_contact(
    agent: Agent, device: Device, id: Id, *, name: Annotated[str | None, Arg("The name to show.", blank=True)] = None,  # noqa: A002
    phones: Annotated[list[str], Arg("Instead of all its numbers, as for create-contact; one empty text removes them.", blank=True,
                                     cli_help="A number instead of all it has, as for create-contact; '' removes them (repeatable)", flags=("--phone",), metavar="NUMBER")] = [],  # noqa: B006
    emails: Annotated[list[str], Arg("Instead of all its addresses, as for create-contact; one empty text removes them.", blank=True,
                                     cli_help="An address instead of all it has, as for create-contact; '' removes them (repeatable)", flags=("--email",), metavar="ADDRESS")] = [],  # noqa: B006
    organization: Text = None, job_title: Text = None, postal_address: Text = None, note: Text = None,
    starred: Annotated[bool | None, Arg("Whether it is one of the favorites.")] = None,
):
    """Change a contact that this session created. What is not given stays; an empty text clears it.
    Prints it as JSON."""
    return agent.update_contact(id, device, name=name, phones=phones, emails=emails, organization=organization, job_title=job_title,
                                postal_address=postal_address, note=note, starred=starred)


@command("update-calendar-event", help="Change a calendar event that this session created", effect=NOT_TWICE)
def update_calendar_event(
    agent: Agent, device: Device, id: Id, *, title: str | None = None,  # noqa: A002
    start: Annotated[str | None, Arg("As for create-calendar-event. Without {end} the event keeps its length.")] = None,
    end: Annotated[str | None, Arg("As {start}, and not part of the event.")] = None,
    location: Text = None, description: Text = None,
    time_zone: Annotated[str | None, Arg("The event's zone as an IANA name.")] = None,
    recurrence_rule: Annotated[str | None, Arg("When it repeats, as in RFC 5545; empty for once.", blank=True)] = None,
    reminder_minutes: Annotated[list[int], Arg("Instead of all its reminders: minutes before the start.",
                                               cli_help="Minutes before the start, instead of all its reminders (repeatable)", flags=("--reminder",), metavar="MINUTES")] = [],  # noqa: B006
    no_reminders: Annotated[bool, Arg("Remove its reminders.")] = False,
):
    """Change a calendar event that this session created. What is not given stays; an empty text
    clears it. Prints it as JSON."""
    return agent.update_calendar_event(id, device, title=title, start=start, end=end, location=location, description=description, time_zone=time_zone,
                                       recurrence_rule=recurrence_rule, reminder_minutes=reminder_minutes, no_reminders=no_reminders)


@command("update-call", help="Change a call that this session created in the call log", effect=NOT_TWICE)
def update_call(
    agent: Agent, device: Device, id: Id, *, number: str | None = None,  # noqa: A002
    type: Literal["incoming", "outgoing", "missed", "rejected", "blocked"] | None = None,  # noqa: A002
    time: Annotated[str | None, Arg("ISO 8601, as for create-call.")] = None,
    duration: Annotated[float | None, Arg("How long it lasted.", unit="seconds", ge=0, parse=whole_seconds)] = None,
    name: Annotated[str | None, Arg("The name saved with the call; empty clears it.", blank=True)] = None,
):
    """Change a call that this session created in the call log. What is not given stays. Prints it
    as JSON."""
    return agent.update_call(id, device, number=number, type=type, time=time, duration=duration, name=name)


@command("update-message", help="Change a text message that this session created", effect=NOT_TWICE)
def update_message(
    agent: Agent, device: Device, id: Id, *, body: str | None = None,  # noqa: A002
    time: Annotated[str | None, Arg("ISO 8601, as for create-message.")] = None,
    read: Annotated[bool | None, Arg("Whether it is marked as read.")] = None,
):
    """Change a text message (SMS) that this session created. What is not given stays. Prints it as
    JSON."""
    return agent.update_message(id, device, body=body, time=time, read=read)


@command("list-device-data", help="Print the device's contacts, calendar events, calls or text messages as JSON", effect=READS)
def list_device_data(agent: Agent, device: Device, kind: Kind):
    """The device's contacts, calendar events, calls or text messages as JSON: the last 1000, the
    last created first. added_by_tap marks those this session created. It is personal data on a real
    phone, so read it only when the task needs it."""
    return agent.list_device_data(kind, device)


@command("delete-device-data", help="Delete a contact, event, call or message that this session created", effect=NOT_TWICE)
def delete_device_data(agent: Agent, device: Device, kind: Kind, id: Id):  # noqa: A002
    """Delete a contact, calendar event, call or text message that this session created, before
    release does. What the device had cannot be deleted."""
    return agent.delete_device_data(kind, id, device)
