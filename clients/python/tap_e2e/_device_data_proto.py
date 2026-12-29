"""Device data records to and from their protobuf messages."""

from __future__ import annotations

from collections.abc import Iterable
from datetime import date, datetime, timedelta, timezone, tzinfo
from enum import Enum
from typing import TypeVar
from zoneinfo import ZoneInfo

from ._gen import device_data_pb2 as pb
from .models import (
    CalendarEvent,
    Contact,
    ContactEmail,
    ContactPhone,
    ContactPointType,
    PhoneCall,
    PhoneCallType,
    TextMessage,
    TextMessageFolder,
)

_E = TypeVar("_E", bound=Enum)
_EPOCH = datetime(1970, 1, 1, tzinfo=timezone.utc)
_KINDS = {
    Contact: pb.DEVICE_DATA_KIND_CONTACT,
    CalendarEvent: pb.DEVICE_DATA_KIND_CALENDAR_EVENT,
    PhoneCall: pb.DEVICE_DATA_KIND_CALL,
    TextMessage: pb.DEVICE_DATA_KIND_TEXT_MESSAGE,
}


def id_of(record: object, kind: type) -> int:
    """The id of a record, which must be of the ``kind`` it is used as."""
    if not isinstance(record, kind):
        raise TypeError(f"not a {kind.__name__}: {type(record).__name__}")
    return record.id  # type: ignore[attr-defined]


def kind_of(record: object, kind: type) -> pb.DeviceDataKind:
    """The kind of a record on the wire, to delete it."""
    id_of(record, kind)
    return _KINDS[kind]


def _given(**values) -> tuple[dict, list[str]]:
    """The values that are not None, and their names: what an update changes."""
    given = {name: value for name, value in values.items() if value is not None}
    return given, list(given)


def _known(kind: type[_E], wire, value: int, prefix: str, otherwise: _E) -> _E:
    name = wire.Name(value).removeprefix(prefix) if value in wire.values() else ""
    return kind[name] if name in kind.__members__ else otherwise


def _ms(moment: datetime) -> int:
    """Unix time in ms; a ``datetime`` without a zone is in this computer's."""
    return (moment.astimezone(timezone.utc) - _EPOCH) // timedelta(milliseconds=1)


def _moment(ms: int, zone: tzinfo = timezone.utc) -> datetime:
    return (_EPOCH + timedelta(milliseconds=ms)).astimezone(zone)


def _time(moment: datetime | None) -> int | None:
    if moment is None:
        return None
    if not isinstance(moment, datetime):
        raise TypeError("time must be a datetime")
    return _ms(moment)


def _several(value) -> list:
    return [value] if isinstance(value, (str, ContactPhone, ContactEmail)) else list(value)


def contact_message(
    *, name: str | None, phones: str | ContactPhone | Iterable[str | ContactPhone] | None,
    emails: str | ContactEmail | Iterable[str | ContactEmail] | None, organization: str | None, job_title: str | None,
    postal_address: str | None, note: str | None, starred: bool | None,
) -> tuple[pb.Contact, list[str]]:
    """The contact with what is given, and the names of those fields."""
    numbers = None if phones is None else [ContactPhone(p) if isinstance(p, str) else p for p in _several(phones)]
    addresses = None if emails is None else [ContactEmail(e) if isinstance(e, str) else e for e in _several(emails)]
    values, fields = _given(
        name=name, organization=organization, job_title=job_title, postal_address=postal_address, note=note, starred=starred,
        phones=None if numbers is None else [pb.ContactPhone(number=p.number, type=f"CONTACT_POINT_TYPE_{p.type.name}") for p in numbers],
        emails=None if addresses is None else [pb.ContactEmail(address=e.address, type=f"CONTACT_POINT_TYPE_{e.type.name}") for e in addresses],
    )
    return pb.Contact(**values), fields


def contact(message: pb.Contact) -> Contact:
    """A contact of the device."""
    def kind(value: int) -> ContactPointType:
        return _known(ContactPointType, pb.ContactPointType, value, "CONTACT_POINT_TYPE_", ContactPointType.OTHER)

    return Contact(
        id=message.id, contact_id=message.contact_id, name=message.name,
        phones=tuple(ContactPhone(p.number, kind(p.type)) for p in message.phones),
        emails=tuple(ContactEmail(e.address, kind(e.type)) for e in message.emails),
        organization=message.organization, job_title=message.job_title, postal_address=message.postal_address,
        note=message.note, starred=message.starred, added_by_tap=message.added_by_tap,
    )


def default_end(start: date | datetime) -> date | datetime:
    """An hour after ``start``, or the next day."""
    return start + (timedelta(hours=1) if isinstance(start, datetime) else timedelta(days=1))


def _event_ms(moment: date | datetime) -> int:
    """A day is its midnight in UTC."""
    return _ms(moment if isinstance(moment, datetime) else datetime(moment.year, moment.month, moment.day, tzinfo=timezone.utc))


def event_message(
    *, title: str | None, start: date | datetime | None, end: date | datetime | None, location: str | None, description: str | None,
    time_zone: str | None, recurrence_rule: str | None, reminder_minutes: int | Iterable[int] | None,
) -> tuple[pb.CalendarEvent, list[str]]:
    """The event with what is given, and the names of those fields. A ``date`` makes it an all-day one."""
    days = {not isinstance(moment, datetime) for moment in (start, end) if moment is not None}
    if len(days) == 2:
        raise TypeError("start and end must both be a date, or both a datetime")
    if time_zone is None and isinstance(start, datetime):
        time_zone = getattr(start.tzinfo, "key", None)
    values, fields = _given(
        title=title, location=location, description=description, time_zone=time_zone, recurrence_rule=recurrence_rule,
        start_ms=None if start is None else _event_ms(start), end_ms=None if end is None else _event_ms(end),
        all_day=days.pop() if days else None,
        reminder_minutes=[reminder_minutes] if isinstance(reminder_minutes, int) else None if reminder_minutes is None else list(reminder_minutes),
    )
    return pb.CalendarEvent(**values), fields


def _zone(name: str) -> tzinfo:
    try:
        return ZoneInfo(name)
    except (ValueError, OSError, LookupError):  # a name this computer has no data for
        return timezone.utc


def calendar_event(message: pb.CalendarEvent) -> CalendarEvent:
    """An event of the device."""
    if message.all_day:
        start: date = _moment(message.start_ms).date()
        end: date = _moment(message.end_ms).date()
    else:
        zone = _zone(message.time_zone)
        start, end = _moment(message.start_ms, zone), _moment(message.end_ms, zone)
    return CalendarEvent(
        id=message.id, calendar=message.calendar, title=message.title, start=start, end=end, all_day=message.all_day,
        time_zone=message.time_zone, location=message.location, description=message.description,
        recurrence_rule=message.recurrence_rule, reminder_minutes=tuple(message.reminder_minutes),
        added_by_tap=message.added_by_tap,
    )


def call_message(
    *, number: str | None, type: PhoneCallType | None, time: datetime | None, duration_seconds: int | None, name: str | None,  # noqa: A002
) -> tuple[pb.PhoneCall, list[str]]:
    """The call with what is given, and the names of those fields."""
    if type is PhoneCallType.UNKNOWN:
        raise ValueError("a call needs a known type")
    values, fields = _given(
        number=number, type=None if type is None else f"PHONE_CALL_TYPE_{type.name}", time_ms=_time(time), duration_s=duration_seconds, name=name)
    return pb.PhoneCall(**values), fields


def phone_call(message: pb.PhoneCall) -> PhoneCall:
    """A call in the call log."""
    return PhoneCall(
        id=message.id, number=message.number,
        type=_known(PhoneCallType, pb.PhoneCallType, message.type, "PHONE_CALL_TYPE_", PhoneCallType.UNKNOWN),
        time=_moment(message.time_ms), duration_seconds=message.duration_s, name=message.name, added_by_tap=message.added_by_tap,
    )


def text_message_message(
    *, address: str | None = None, body: str | None, folder: TextMessageFolder | None = None, time: datetime | None, read: bool | None,
) -> tuple[pb.TextMessage, list[str]]:
    """The text message with what is given, and the names of those fields."""
    if folder is TextMessageFolder.UNKNOWN:
        raise ValueError("a text message needs a known folder")
    values, fields = _given(
        address=address, body=body, folder=None if folder is None else f"TEXT_MESSAGE_FOLDER_{folder.name}", time_ms=_time(time), read=read)
    return pb.TextMessage(**values), fields


def text_message(message: pb.TextMessage) -> TextMessage:
    """A text message of the device."""
    folder = _known(TextMessageFolder, pb.TextMessageFolder, message.folder, "TEXT_MESSAGE_FOLDER_", TextMessageFolder.UNKNOWN)
    return TextMessage(
        id=message.id, thread_id=message.thread_id, address=message.address, body=message.body, folder=folder,
        time=_moment(message.time_ms), read=message.read, added_by_tap=message.added_by_tap,
    )
