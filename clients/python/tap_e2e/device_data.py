"""The phone's own data that apps read: ``Device.data`` and ``AsyncDevice.data``."""

from __future__ import annotations

import builtins
from collections.abc import Iterable
from datetime import date, datetime
from typing import TYPE_CHECKING

from . import _device_data_proto as wire
from ._gen import device_data_pb2 as pb
from .client import mapped_errors
from .models import (
    CalendarEvent,
    Contact,
    ContactEmail,
    ContactPhone,
    PhoneCall,
    PhoneCallType,
    TextMessage,
    TextMessageFolder,
)

if TYPE_CHECKING:
    from ._async_device import AsyncDevice
    from .device import Device

# Well under a second as a rule; a long contact on a slow device can take many seconds.
_TIMEOUT = 90


class _Records:
    def __init__(self, device: Device):
        self._device = device

    def _call(self, rpc: str, **fields):
        device = self._device
        request = getattr(pb, f"{rpc}Request")(
            client_connection_id=device.owner_connection.id, attached_device_id=device.attached_device_id, **fields)
        device._ensure_usable(rpc)
        with mapped_errors(device.serial):
            return getattr(device.client._data_stub, rpc)(request, timeout=_TIMEOUT)


class Contacts(_Records):
    """``device.data.contacts``: the contacts of the device. Android 8 (API 26)."""

    def create(
        self, name: str = "", *, phones: str | ContactPhone | Iterable[str | ContactPhone] = (),
        emails: str | ContactEmail | Iterable[str | ContactEmail] = (), organization: str = "", job_title: str = "",
        postal_address: str = "", note: str = "", starred: bool = False,
    ) -> Contact:
        """Create a contact with at least a name, a phone or an email, and return it as Android kept it.

        A phone given as a string is a mobile one, an email a home one. The contact is on the device
        only, in no account, and Android is told not to merge it with one the device has."""
        message, _ = wire.contact_message(
            name=name, phones=phones, emails=emails, organization=organization, job_title=job_title,
            postal_address=postal_address, note=note, starred=starred)
        return wire.contact(self._call("CreateContact", contact=message).contact)

    def list(self) -> builtins.list[Contact]:
        """The device's contacts."""
        return [wire.contact(item) for item in self._call("ListContacts").contacts]

    def update(
        self, contact: Contact, *, name: str | None = None, phones: str | ContactPhone | Iterable[str | ContactPhone] | None = None,
        emails: str | ContactEmail | Iterable[str | ContactEmail] | None = None, organization: str | None = None,
        job_title: str | None = None, postal_address: str | None = None, note: str | None = None, starred: bool | None = None,
    ) -> Contact:
        """Change a contact that this attachment created, and return it as Android kept it.

        What is not given stays as it is on the device now; an empty value clears it. ``phones`` and
        ``emails`` replace all of them."""
        message, fields = wire.contact_message(
            name=name, phones=phones, emails=emails, organization=organization, job_title=job_title,
            postal_address=postal_address, note=note, starred=starred)
        message.id = wire.id_of(contact, Contact)
        return wire.contact(self._call("UpdateContact", contact=message, fields=fields).contact)

    def delete(self, contact: Contact) -> None:
        """Delete a contact, which this attachment must have created, before detach does."""
        self._call("DeleteDeviceData", kind=wire.kind_of(contact, Contact), id=contact.id)


class CalendarEvents(_Records):
    """``device.data.calendar_events``: the events of all calendars of the device. Android 8 (API 26)."""

    def create(
        self, title: str, start: date | datetime, end: date | datetime | None = None, *, calendar: str = "Tap",
        location: str = "", description: str = "", time_zone: str | None = None, recurrence_rule: str = "",
        reminder_minutes: int | Iterable[int] = (),
    ) -> CalendarEvent:
        """Create an event in a calendar that Tap makes, named ``calendar``, and return it as Android kept it.

        A ``date`` for ``start`` makes it an all-day event; ``end`` is then the day after the last one.
        Without ``end`` it lasts one hour, or one day. A ``datetime`` without a zone is in this
        computer's. ``time_zone`` is the event's own, an IANA name: by default the ``ZoneInfo`` of
        ``start``, else the device's. ``recurrence_rule`` is as in RFC 5545, such as
        ``FREQ=WEEKLY;COUNT=3``. A reminder shows a real notification when it is due."""
        message, _ = wire.event_message(
            title=title, start=start, end=wire.default_end(start) if end is None else end, location=location, description=description,
            time_zone=time_zone, recurrence_rule=recurrence_rule, reminder_minutes=reminder_minutes)
        message.calendar = calendar
        return wire.calendar_event(self._call("CreateCalendarEvent", event=message).event)

    def list(self) -> builtins.list[CalendarEvent]:
        """The events of all calendars on the device."""
        return [wire.calendar_event(item) for item in self._call("ListCalendarEvents").events]

    def update(
        self, event: CalendarEvent, *, title: str | None = None, start: date | datetime | None = None, end: date | datetime | None = None,
        location: str | None = None, description: str | None = None, time_zone: str | None = None,
        recurrence_rule: str | None = None, reminder_minutes: int | Iterable[int] | None = None,
    ) -> CalendarEvent:
        """Change an event that this attachment created, and return it as Android kept it.

        What is not given stays as it is on the device now; an empty value clears it. It stays in its
        calendar. A new ``start`` without ``end`` moves the event and keeps its length. A ``date`` for the
        ``start`` of an event with times makes it an all-day one, and a ``datetime`` the other way; it
        then lasts one day, or one hour, without ``end``. ``time_zone`` is as for ``create``."""
        message, fields = wire.event_message(
            title=title, start=start, end=end, location=location, description=description,
            time_zone=time_zone, recurrence_rule=recurrence_rule, reminder_minutes=reminder_minutes)
        message.id = wire.id_of(event, CalendarEvent)
        return wire.calendar_event(self._call("UpdateCalendarEvent", event=message, fields=fields).event)

    def delete(self, event: CalendarEvent) -> None:
        """Delete an event, which this attachment must have created, before detach does."""
        self._call("DeleteDeviceData", kind=wire.kind_of(event, CalendarEvent), id=event.id)


class PhoneCalls(_Records):
    """``device.data.calls``: the call log. Nothing rings or dials. Android 12 (API 31)."""

    def create(
        self, number: str, type: PhoneCallType = PhoneCallType.INCOMING, *, time: datetime | None = None,  # noqa: A002
        duration_seconds: int = 0, name: str = "",
    ) -> PhoneCall:
        """Create a call in the call log and return it as Android kept it.

        ``time`` is the device's own by default. ``name`` is saved with the call."""
        message, _ = wire.call_message(number=number, type=type, time=time, duration_seconds=duration_seconds, name=name)
        return wire.phone_call(self._call("CreateCall", call=message).call)

    def list(self) -> builtins.list[PhoneCall]:
        """The call log."""
        return [wire.phone_call(item) for item in self._call("ListCalls").calls]

    def update(
        self, call: PhoneCall, *, number: str | None = None, type: PhoneCallType | None = None,  # noqa: A002
        time: datetime | None = None, duration_seconds: int | None = None, name: str | None = None,
    ) -> PhoneCall:
        """Change a call that this attachment created, and return it as Android kept it.

        What is not given stays as it is on the device now; an empty ``name`` clears it."""
        message, fields = wire.call_message(number=number, type=type, time=time, duration_seconds=duration_seconds, name=name)
        message.id = wire.id_of(call, PhoneCall)
        return wire.phone_call(self._call("UpdateCall", call=message, fields=fields).call)

    def delete(self, call: PhoneCall) -> None:
        """Delete a call, which this attachment must have created, before detach does."""
        self._call("DeleteDeviceData", kind=wire.kind_of(call, PhoneCall), id=call.id)


class TextMessages(_Records):
    """``device.data.messages``: the text messages (SMS) of all conversations and folders. Android 10 (API 29).

    They are in the message store only: nothing is sent, no notification is shown, and an app that
    waits for a message to arrive is not told. For that, use ``EmulatorAction.SMS_INCOMING`` on an
    emulator.
    """

    def create(
        self, address: str, body: str, folder: TextMessageFolder = TextMessageFolder.INBOX, *,
        time: datetime | None = None, read: bool = False,
    ) -> TextMessage:
        """Create a message from ``address``, or to it for ``SENT``, and return it as Android kept it.

        ``time`` is the device's own by default."""
        message, _ = wire.text_message_message(address=address, body=body, folder=folder, time=time, read=read)
        return wire.text_message(self._call("CreateTextMessage", message=message).message)

    def list(self) -> builtins.list[TextMessage]:
        """The text messages of all conversations and folders."""
        return [wire.text_message(item) for item in self._call("ListTextMessages").messages]

    def update(
        self, message: TextMessage, *, body: str | None = None, time: datetime | None = None, read: bool | None = None,
    ) -> TextMessage:
        """Change a message that this attachment created, and return it as Android kept it.

        What is not given stays as it is on the device now. A message stays in its conversation and folder."""
        changes, fields = wire.text_message_message(body=body, time=time, read=read)
        changes.id = wire.id_of(message, TextMessage)
        return wire.text_message(self._call("UpdateTextMessage", message=changes, fields=fields).message)

    def delete(self, message: TextMessage) -> None:
        """Delete a message, which this attachment must have created, before detach does."""
        self._call("DeleteDeviceData", kind=wire.kind_of(message, TextMessage), id=message.id)


class DeviceData:
    """Contacts, calendar events, calls and text messages for the apps under test to read::

        ann = device.data.contacts.create("Ann Lee", phones="+15550100")
        app.element(res("pick_contact")).tap()
        device.data.contacts.update(ann, name="Ann Cohen")

    Each kind has ``create``, ``list``, ``update`` and ``delete``. ``list`` has the last 1000 records,
    the last created first, whoever made them. ``update`` and ``delete`` take only what this
    attachment created: what the device had is never changed. Detach deletes everything created
    here, and the next attach does when the client or server crashed. The data is that of the
    Android user on screen.
    """

    def __init__(self, device: Device):
        self.contacts: Contacts = Contacts(device)
        """The contacts."""
        self.calendar_events: CalendarEvents = CalendarEvents(device)
        """The calendar events."""
        self.calls: PhoneCalls = PhoneCalls(device)
        """The call log."""
        self.messages: TextMessages = TextMessages(device)
        """The text messages (SMS)."""


class _AsyncRecords:
    def __init__(self, device: AsyncDevice):
        self._device = device

    async def _call(self, rpc: str, **fields):
        device = self._device
        request = getattr(pb, f"{rpc}Request")(**device._identity(), **fields)
        return await device._call(rpc, getattr(device.client._data_stub, rpc), request, _TIMEOUT)


class AsyncContacts(_AsyncRecords):
    """``Contacts`` for asyncio: the same methods, awaited."""

    async def create(
        self, name: str = "", *, phones: str | ContactPhone | Iterable[str | ContactPhone] = (),
        emails: str | ContactEmail | Iterable[str | ContactEmail] = (), organization: str = "", job_title: str = "",
        postal_address: str = "", note: str = "", starred: bool = False,
    ) -> Contact:
        """Create a contact with at least a name, a phone or an email, and return it as Android kept it. See ``Contacts``."""
        message, _ = wire.contact_message(
            name=name, phones=phones, emails=emails, organization=organization, job_title=job_title,
            postal_address=postal_address, note=note, starred=starred)
        return wire.contact((await self._call("CreateContact", contact=message)).contact)

    async def list(self) -> builtins.list[Contact]:
        """The device's contacts."""
        return [wire.contact(item) for item in (await self._call("ListContacts")).contacts]

    async def update(
        self, contact: Contact, *, name: str | None = None, phones: str | ContactPhone | Iterable[str | ContactPhone] | None = None,
        emails: str | ContactEmail | Iterable[str | ContactEmail] | None = None, organization: str | None = None,
        job_title: str | None = None, postal_address: str | None = None, note: str | None = None, starred: bool | None = None,
    ) -> Contact:
        """Change a contact that this attachment created, and return it as Android kept it. See ``Contacts``."""
        message, fields = wire.contact_message(
            name=name, phones=phones, emails=emails, organization=organization, job_title=job_title,
            postal_address=postal_address, note=note, starred=starred)
        message.id = wire.id_of(contact, Contact)
        return wire.contact((await self._call("UpdateContact", contact=message, fields=fields)).contact)

    async def delete(self, contact: Contact) -> None:
        """Delete a contact, which this attachment must have created, before detach does."""
        await self._call("DeleteDeviceData", kind=wire.kind_of(contact, Contact), id=contact.id)


class AsyncCalendarEvents(_AsyncRecords):
    """``CalendarEvents`` for asyncio: the same methods, awaited."""

    async def create(
        self, title: str, start: date | datetime, end: date | datetime | None = None, *, calendar: str = "Tap",
        location: str = "", description: str = "", time_zone: str | None = None, recurrence_rule: str = "",
        reminder_minutes: int | Iterable[int] = (),
    ) -> CalendarEvent:
        """Create an event in a calendar that Tap makes, named ``calendar``, and return it as Android kept it. See ``CalendarEvents``."""
        message, _ = wire.event_message(
            title=title, start=start, end=wire.default_end(start) if end is None else end, location=location, description=description,
            time_zone=time_zone, recurrence_rule=recurrence_rule, reminder_minutes=reminder_minutes)
        message.calendar = calendar
        return wire.calendar_event((await self._call("CreateCalendarEvent", event=message)).event)

    async def list(self) -> builtins.list[CalendarEvent]:
        """The events of all calendars on the device."""
        return [wire.calendar_event(item) for item in (await self._call("ListCalendarEvents")).events]

    async def update(
        self, event: CalendarEvent, *, title: str | None = None, start: date | datetime | None = None, end: date | datetime | None = None,
        location: str | None = None, description: str | None = None, time_zone: str | None = None,
        recurrence_rule: str | None = None, reminder_minutes: int | Iterable[int] | None = None,
    ) -> CalendarEvent:
        """Change an event that this attachment created, and return it as Android kept it. See ``CalendarEvents``."""
        message, fields = wire.event_message(
            title=title, start=start, end=end, location=location, description=description,
            time_zone=time_zone, recurrence_rule=recurrence_rule, reminder_minutes=reminder_minutes)
        message.id = wire.id_of(event, CalendarEvent)
        return wire.calendar_event((await self._call("UpdateCalendarEvent", event=message, fields=fields)).event)

    async def delete(self, event: CalendarEvent) -> None:
        """Delete an event, which this attachment must have created, before detach does."""
        await self._call("DeleteDeviceData", kind=wire.kind_of(event, CalendarEvent), id=event.id)


class AsyncPhoneCalls(_AsyncRecords):
    """``PhoneCalls`` for asyncio: the same methods, awaited."""

    async def create(
        self, number: str, type: PhoneCallType = PhoneCallType.INCOMING, *, time: datetime | None = None,  # noqa: A002
        duration_seconds: int = 0, name: str = "",
    ) -> PhoneCall:
        """Create a call in the call log and return it as Android kept it. See ``PhoneCalls``."""
        message, _ = wire.call_message(number=number, type=type, time=time, duration_seconds=duration_seconds, name=name)
        return wire.phone_call((await self._call("CreateCall", call=message)).call)

    async def list(self) -> builtins.list[PhoneCall]:
        """The call log."""
        return [wire.phone_call(item) for item in (await self._call("ListCalls")).calls]

    async def update(
        self, call: PhoneCall, *, number: str | None = None, type: PhoneCallType | None = None,  # noqa: A002
        time: datetime | None = None, duration_seconds: int | None = None, name: str | None = None,
    ) -> PhoneCall:
        """Change a call that this attachment created, and return it as Android kept it. See ``PhoneCalls``."""
        message, fields = wire.call_message(number=number, type=type, time=time, duration_seconds=duration_seconds, name=name)
        message.id = wire.id_of(call, PhoneCall)
        return wire.phone_call((await self._call("UpdateCall", call=message, fields=fields)).call)

    async def delete(self, call: PhoneCall) -> None:
        """Delete a call, which this attachment must have created, before detach does."""
        await self._call("DeleteDeviceData", kind=wire.kind_of(call, PhoneCall), id=call.id)


class AsyncTextMessages(_AsyncRecords):
    """``TextMessages`` for asyncio: the same methods, awaited."""

    async def create(
        self, address: str, body: str, folder: TextMessageFolder = TextMessageFolder.INBOX, *,
        time: datetime | None = None, read: bool = False,
    ) -> TextMessage:
        """Create a message from ``address``, or to it for ``SENT``, and return it as Android kept it. See ``TextMessages``."""
        message, _ = wire.text_message_message(address=address, body=body, folder=folder, time=time, read=read)
        return wire.text_message((await self._call("CreateTextMessage", message=message)).message)

    async def list(self) -> builtins.list[TextMessage]:
        """The text messages of all conversations and folders."""
        return [wire.text_message(item) for item in (await self._call("ListTextMessages")).messages]

    async def update(
        self, message: TextMessage, *, body: str | None = None, time: datetime | None = None, read: bool | None = None,
    ) -> TextMessage:
        """Change a message that this attachment created, and return it as Android kept it. See ``TextMessages``."""
        changes, fields = wire.text_message_message(body=body, time=time, read=read)
        changes.id = wire.id_of(message, TextMessage)
        return wire.text_message((await self._call("UpdateTextMessage", message=changes, fields=fields)).message)

    async def delete(self, message: TextMessage) -> None:
        """Delete a message, which this attachment must have created, before detach does."""
        await self._call("DeleteDeviceData", kind=wire.kind_of(message, TextMessage), id=message.id)


class AsyncDeviceData:
    """``DeviceData`` for asyncio: the same groups, with methods to await."""

    def __init__(self, device: AsyncDevice):
        self.contacts: AsyncContacts = AsyncContacts(device)
        """The contacts."""
        self.calendar_events: AsyncCalendarEvents = AsyncCalendarEvents(device)
        """The calendar events."""
        self.calls: AsyncPhoneCalls = AsyncPhoneCalls(device)
        """The call log."""
        self.messages: AsyncTextMessages = AsyncTextMessages(device)
        """The text messages (SMS)."""
