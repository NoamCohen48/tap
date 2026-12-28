"""The contacts, calendar events, calls and text messages that apps on the device read."""

from __future__ import annotations

from collections.abc import Callable, Sequence
from datetime import date, datetime
from typing import Any

from tap_e2e import (  # pyright: ignore[reportMissingImports]
    ContactEmail,
    ContactPhone,
    ContactPointType,
    Device,
    PhoneCallType,
    TextMessageFolder,
)

from ..output import json_text, json_value
from ..step_capture import sending
from ..targets import UsageError
from .base import AgentBase

DEVICE_DATA_KINDS = {"contacts": "contacts", "events": "calendar_events", "calls": "calls", "messages": "messages"}
"""What the device-data commands call each kind, with its group in the SDK's `Device.data`."""


def _typed(value: str) -> tuple[str, ContactPointType | None]:
    """``work:+15550100`` is a work number; without a type the SDK's default holds."""
    kind, colon, rest = value.partition(":")
    if not colon:
        return value, None
    if kind.upper() not in ContactPointType.__members__:
        raise UsageError(f"{kind!r} is not mobile, home, work or other")
    return rest, ContactPointType[kind.upper()]


def _phone(value: str) -> ContactPhone:
    number, kind = _typed(value)
    return ContactPhone(number, kind) if kind else ContactPhone(number)


def _email(value: str) -> ContactEmail:
    address, kind = _typed(value)
    return ContactEmail(address, kind) if kind else ContactEmail(address)


def parse_moment(text: str) -> datetime:
    """An ISO 8601 date and time; without an offset it is in this computer's zone."""
    try:
        # Python 3.10 does not read the Z.
        return datetime.fromisoformat(text[:-1] + "+00:00" if text.endswith("Z") else text)
    except ValueError:
        raise UsageError(f"{text!r} is not a time such as 2026-05-04T09:30 or 2026-05-04T09:30+02:00") from None


def _day_or_moment(text: str) -> date | datetime:
    try:
        return date.fromisoformat(text)
    except ValueError:
        return parse_moment(text)


def _start_and_end(start: str | None, end: str | None) -> tuple[date | datetime | None, date | datetime | None]:
    first, last = (None if text is None else _day_or_moment(text) for text in (start, end))
    if first is not None and last is not None and isinstance(first, datetime) != isinstance(last, datetime):
        raise UsageError("start and end must both be a date, or both have a time")
    return first, last


class DeviceRecords(AgentBase):
    def _create_record(self, device: str | None, create: Callable[[Device], Any]) -> str:
        def step() -> str:
            d = self._device(device)
            with sending():
                record = create(d)
            return json_text(json_value(record))

        return self._run(step)

    def create_contact(
        self, name: str = "", device: str | None = None, *, phones: Sequence[str] = (), emails: Sequence[str] = (),
        organization: str = "", job_title: str = "", postal_address: str = "", note: str = "", starred: bool = False,
    ) -> str:
        """Creates a contact and prints it as JSON."""
        if not (name or phones or emails):
            raise UsageError("a contact needs a name, a phone or an email")
        numbers, addresses = [_phone(phone) for phone in phones], [_email(email) for email in emails]
        return self._create_record(device, lambda d: d.data.contacts.create(
            name, phones=numbers, emails=addresses, organization=organization, job_title=job_title,
            postal_address=postal_address, note=note, starred=starred,
        ))

    def create_calendar_event(
        self, title: str, start: str, end: str | None = None, device: str | None = None, *, calendar: str = "Tap",
        location: str = "", description: str = "", time_zone: str | None = None, recurrence_rule: str = "",
        reminder_minutes: Sequence[int] = (),
    ) -> str:
        """Creates an event and prints it as JSON."""
        first, last = _start_and_end(start, end)
        assert first is not None
        return self._create_record(device, lambda d: d.data.calendar_events.create(
            title, first, last, calendar=calendar, location=location, description=description, time_zone=time_zone,
            recurrence_rule=recurrence_rule, reminder_minutes=reminder_minutes,
        ))

    def create_call(
        self, number: str, type: str = "incoming", device: str | None = None, *, time: str | None = None,  # noqa: A002
        duration: float | None = None, name: str = "",
    ) -> str:
        """Creates a call to the call log and prints it as JSON."""
        moment = None if time is None else parse_moment(time)
        return self._create_record(device, lambda d: d.data.calls.create(
            number, PhoneCallType[type.upper()], time=moment, duration_seconds=int(duration or 0), name=name,
        ))

    def create_message(
        self, address: str, body: str, device: str | None = None, *, folder: str = "inbox", time: str | None = None, read: bool = False,
    ) -> str:
        """Creates a text message and prints it as JSON."""
        moment = None if time is None else parse_moment(time)
        return self._create_record(device, lambda d: d.data.messages.create(address, body, TextMessageFolder[folder.upper()], time=moment, read=read))

    def _own(self, d: Device, kind: str, id: int) -> tuple[Any, Any]:  # noqa: A002
        """The SDK's group of ``kind``, and the record in it that this session created."""
        records = getattr(d.data, DEVICE_DATA_KINDS[kind])
        record = next((one for one in records.list() if one.id == id and one.added_by_tap), None)
        if record is None:
            raise UsageError(f"this session created no {id} in the device's {kind}")
        return records, record

    def _update_record(self, device: str | None, kind: str, id: int, changes: dict[str, Any]) -> str:  # noqa: A002
        given = {name: value for name, value in changes.items() if value is not None}
        if not given:
            raise UsageError("give at least one thing to change")

        def step() -> str:
            records, record = self._own(self._device(device), kind, id)
            with sending():
                record = records.update(record, **given)
            return json_text(json_value(record))

        return self._run(step)

    def update_contact(
        self, id: int, device: str | None = None, *, name: str | None = None, phones: Sequence[str] = (), emails: Sequence[str] = (),  # noqa: A002
        organization: str | None = None, job_title: str | None = None, postal_address: str | None = None, note: str | None = None,
        starred: bool | None = None,
    ) -> str:
        """Changes a contact and prints it as JSON. One empty phone or email removes all of them."""
        return self._update_record(device, "contacts", id, dict(
            name=name, phones=[_phone(phone) for phone in phones if phone] if phones else None,
            emails=[_email(email) for email in emails if email] if emails else None, organization=organization, job_title=job_title,
            postal_address=postal_address, note=note, starred=starred,
        ))

    def update_calendar_event(
        self, id: int, device: str | None = None, *, title: str | None = None, start: str | None = None, end: str | None = None,  # noqa: A002
        location: str | None = None, description: str | None = None, time_zone: str | None = None, recurrence_rule: str | None = None,
        reminder_minutes: Sequence[int] = (), no_reminders: bool = False,
    ) -> str:
        """Changes an event and prints it as JSON."""
        if no_reminders and reminder_minutes:
            raise UsageError("give reminders or none, not both")
        first, last = _start_and_end(start, end)
        return self._update_record(device, "events", id, dict(
            title=title, start=first, end=last, location=location, description=description, time_zone=time_zone,
            recurrence_rule=recurrence_rule, reminder_minutes=reminder_minutes or (() if no_reminders else None),
        ))

    def update_call(
        self, id: int, device: str | None = None, *, number: str | None = None, type: str | None = None, time: str | None = None,  # noqa: A002
        duration: float | None = None, name: str | None = None,
    ) -> str:
        """Changes a call in the call log and prints it as JSON."""
        return self._update_record(device, "calls", id, dict(
            number=number, type=None if type is None else PhoneCallType[type.upper()], time=None if time is None else parse_moment(time),
            duration_seconds=None if duration is None else int(duration), name=name,
        ))

    def update_message(
        self, id: int, device: str | None = None, *, body: str | None = None, time: str | None = None, read: bool | None = None,  # noqa: A002
    ) -> str:
        """Changes a text message and prints it as JSON."""
        return self._update_record(device, "messages", id, dict(body=body, time=None if time is None else parse_moment(time), read=read))

    def list_device_data(self, kind: str, device: str | None = None) -> str:
        """The records of one kind, whoever made them, as JSON."""
        return self._run(lambda: json_text(json_value(getattr(self._device(device).data, DEVICE_DATA_KINDS[kind]).list())))

    def delete_device_data(self, kind: str, id: int, device: str | None = None) -> str:  # noqa: A002
        """Deletes a record that this session created."""
        def step() -> str:
            records, record = self._own(self._device(device), kind, id)
            with sending():
                records.delete(record)
            return f"deleted {id} from the device's {kind}"

        return self._run(step)
