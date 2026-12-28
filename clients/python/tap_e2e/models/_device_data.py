"""The records of ``Device.data``: contacts, calendar events, calls and text messages."""

from __future__ import annotations

import enum
from dataclasses import dataclass
from datetime import date, datetime


class ContactPointType(enum.Enum):
    """What a contact's phone number or email address is for."""

    MOBILE = "MOBILE"
    HOME = "HOME"
    WORK = "WORK"
    OTHER = "OTHER"
    """Also every type Tap has no name for."""


class PhoneCallType(enum.Enum):
    """How a call in the call log went."""

    INCOMING = "INCOMING"
    OUTGOING = "OUTGOING"
    MISSED = "MISSED"
    REJECTED = "REJECTED"
    BLOCKED = "BLOCKED"
    VOICEMAIL = "VOICEMAIL"
    """Only listed; Tap does not create one."""
    UNKNOWN = "UNKNOWN"
    """A type this client has no name for."""


class TextMessageFolder(enum.Enum):
    """Where a text message is. Tap creates in ``INBOX`` and ``SENT``; the others are only listed."""

    INBOX = "INBOX"
    SENT = "SENT"
    DRAFT = "DRAFT"
    OUTBOX = "OUTBOX"
    FAILED = "FAILED"
    QUEUED = "QUEUED"
    UNKNOWN = "UNKNOWN"
    """A folder this client has no name for."""


@dataclass(frozen=True)
class ContactPhone:
    """One phone number of a contact."""

    number: str
    type: ContactPointType = ContactPointType.MOBILE


@dataclass(frozen=True)
class ContactEmail:
    """One email address of a contact."""

    address: str
    type: ContactPointType = ContactPointType.HOME


@dataclass(frozen=True)
class Contact:
    """A contact of the device. One person merged from several accounts is listed once for each,
    with the same ``contact_id``."""

    id: int
    """The raw contact."""
    contact_id: int
    """The contact that apps show, as in ``content://com.android.contacts/contacts/ID``."""
    name: str
    phones: tuple[ContactPhone, ...] = ()
    emails: tuple[ContactEmail, ...] = ()
    organization: str = ""
    job_title: str = ""
    postal_address: str = ""
    note: str = ""
    starred: bool = False
    added_by_tap: bool = False
    """Whether this attachment created it."""


@dataclass(frozen=True)
class CalendarEvent:
    """A calendar event. A recurring one is listed once, with the times of its first occurrence."""

    id: int
    calendar: str
    """The name of its calendar."""
    title: str
    start: date | datetime
    """A ``date`` for an all-day event, else a ``datetime`` in ``time_zone``."""
    end: date | datetime
    """Exclusive: the day after the last one for an all-day event."""
    all_day: bool = False
    time_zone: str = ""
    """An IANA name; ``UTC`` for an all-day event."""
    location: str = ""
    description: str = ""
    recurrence_rule: str = ""
    """As in RFC 5545, such as ``FREQ=WEEKLY;COUNT=3``; empty when it happens once."""
    reminder_minutes: tuple[int, ...] = ()
    """Minutes before the start."""
    added_by_tap: bool = False
    """Whether this attachment created it."""


@dataclass(frozen=True)
class PhoneCall:
    """A call in the call log."""

    id: int
    number: str
    type: PhoneCallType
    time: datetime
    """In UTC."""
    duration_seconds: int = 0
    name: str = ""
    """The name saved with the call, which a dialer may show instead of the contact's."""
    added_by_tap: bool = False
    """Whether this attachment created it."""


@dataclass(frozen=True)
class TextMessage:
    """A text message (SMS) on the device."""

    id: int
    thread_id: int
    """The conversation it is in."""
    address: str
    """The other side: a number, or a sender name such as ``BANK``."""
    body: str
    folder: TextMessageFolder
    time: datetime
    """In UTC."""
    read: bool = False
    added_by_tap: bool = False
    """Whether this attachment created it."""
