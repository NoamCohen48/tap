# ruff: noqa
from google.protobuf.internal import containers as _containers
from google.protobuf.internal import enum_type_wrapper as _enum_type_wrapper
from google.protobuf import descriptor as _descriptor
from google.protobuf import message as _message
from collections.abc import Iterable as _Iterable, Mapping as _Mapping
from typing import ClassVar as _ClassVar, Optional as _Optional, Union as _Union

DESCRIPTOR: _descriptor.FileDescriptor

class DeviceDataKind(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    DEVICE_DATA_KIND_UNSPECIFIED: _ClassVar[DeviceDataKind]
    DEVICE_DATA_KIND_CONTACT: _ClassVar[DeviceDataKind]
    DEVICE_DATA_KIND_CALENDAR_EVENT: _ClassVar[DeviceDataKind]
    DEVICE_DATA_KIND_CALL: _ClassVar[DeviceDataKind]
    DEVICE_DATA_KIND_TEXT_MESSAGE: _ClassVar[DeviceDataKind]

class ContactPointType(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    CONTACT_POINT_TYPE_UNSPECIFIED: _ClassVar[ContactPointType]
    CONTACT_POINT_TYPE_MOBILE: _ClassVar[ContactPointType]
    CONTACT_POINT_TYPE_HOME: _ClassVar[ContactPointType]
    CONTACT_POINT_TYPE_WORK: _ClassVar[ContactPointType]
    CONTACT_POINT_TYPE_OTHER: _ClassVar[ContactPointType]

class PhoneCallType(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    PHONE_CALL_TYPE_UNSPECIFIED: _ClassVar[PhoneCallType]
    PHONE_CALL_TYPE_INCOMING: _ClassVar[PhoneCallType]
    PHONE_CALL_TYPE_OUTGOING: _ClassVar[PhoneCallType]
    PHONE_CALL_TYPE_MISSED: _ClassVar[PhoneCallType]
    PHONE_CALL_TYPE_REJECTED: _ClassVar[PhoneCallType]
    PHONE_CALL_TYPE_BLOCKED: _ClassVar[PhoneCallType]
    PHONE_CALL_TYPE_VOICEMAIL: _ClassVar[PhoneCallType]

class TextMessageFolder(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    TEXT_MESSAGE_FOLDER_UNSPECIFIED: _ClassVar[TextMessageFolder]
    TEXT_MESSAGE_FOLDER_INBOX: _ClassVar[TextMessageFolder]
    TEXT_MESSAGE_FOLDER_SENT: _ClassVar[TextMessageFolder]
    TEXT_MESSAGE_FOLDER_DRAFT: _ClassVar[TextMessageFolder]
    TEXT_MESSAGE_FOLDER_OUTBOX: _ClassVar[TextMessageFolder]
    TEXT_MESSAGE_FOLDER_FAILED: _ClassVar[TextMessageFolder]
    TEXT_MESSAGE_FOLDER_QUEUED: _ClassVar[TextMessageFolder]
DEVICE_DATA_KIND_UNSPECIFIED: DeviceDataKind
DEVICE_DATA_KIND_CONTACT: DeviceDataKind
DEVICE_DATA_KIND_CALENDAR_EVENT: DeviceDataKind
DEVICE_DATA_KIND_CALL: DeviceDataKind
DEVICE_DATA_KIND_TEXT_MESSAGE: DeviceDataKind
CONTACT_POINT_TYPE_UNSPECIFIED: ContactPointType
CONTACT_POINT_TYPE_MOBILE: ContactPointType
CONTACT_POINT_TYPE_HOME: ContactPointType
CONTACT_POINT_TYPE_WORK: ContactPointType
CONTACT_POINT_TYPE_OTHER: ContactPointType
PHONE_CALL_TYPE_UNSPECIFIED: PhoneCallType
PHONE_CALL_TYPE_INCOMING: PhoneCallType
PHONE_CALL_TYPE_OUTGOING: PhoneCallType
PHONE_CALL_TYPE_MISSED: PhoneCallType
PHONE_CALL_TYPE_REJECTED: PhoneCallType
PHONE_CALL_TYPE_BLOCKED: PhoneCallType
PHONE_CALL_TYPE_VOICEMAIL: PhoneCallType
TEXT_MESSAGE_FOLDER_UNSPECIFIED: TextMessageFolder
TEXT_MESSAGE_FOLDER_INBOX: TextMessageFolder
TEXT_MESSAGE_FOLDER_SENT: TextMessageFolder
TEXT_MESSAGE_FOLDER_DRAFT: TextMessageFolder
TEXT_MESSAGE_FOLDER_OUTBOX: TextMessageFolder
TEXT_MESSAGE_FOLDER_FAILED: TextMessageFolder
TEXT_MESSAGE_FOLDER_QUEUED: TextMessageFolder

class ContactPhone(_message.Message):
    __slots__ = ("number", "type")
    NUMBER_FIELD_NUMBER: _ClassVar[int]
    TYPE_FIELD_NUMBER: _ClassVar[int]
    number: str
    type: ContactPointType
    def __init__(self, number: _Optional[str] = ..., type: _Optional[_Union[ContactPointType, str]] = ...) -> None: ...

class ContactEmail(_message.Message):
    __slots__ = ("address", "type")
    ADDRESS_FIELD_NUMBER: _ClassVar[int]
    TYPE_FIELD_NUMBER: _ClassVar[int]
    address: str
    type: ContactPointType
    def __init__(self, address: _Optional[str] = ..., type: _Optional[_Union[ContactPointType, str]] = ...) -> None: ...

class Contact(_message.Message):
    __slots__ = ("id", "contact_id", "name", "phones", "emails", "organization", "job_title", "postal_address", "note", "starred", "added_by_tap")
    ID_FIELD_NUMBER: _ClassVar[int]
    CONTACT_ID_FIELD_NUMBER: _ClassVar[int]
    NAME_FIELD_NUMBER: _ClassVar[int]
    PHONES_FIELD_NUMBER: _ClassVar[int]
    EMAILS_FIELD_NUMBER: _ClassVar[int]
    ORGANIZATION_FIELD_NUMBER: _ClassVar[int]
    JOB_TITLE_FIELD_NUMBER: _ClassVar[int]
    POSTAL_ADDRESS_FIELD_NUMBER: _ClassVar[int]
    NOTE_FIELD_NUMBER: _ClassVar[int]
    STARRED_FIELD_NUMBER: _ClassVar[int]
    ADDED_BY_TAP_FIELD_NUMBER: _ClassVar[int]
    id: int
    contact_id: int
    name: str
    phones: _containers.RepeatedCompositeFieldContainer[ContactPhone]
    emails: _containers.RepeatedCompositeFieldContainer[ContactEmail]
    organization: str
    job_title: str
    postal_address: str
    note: str
    starred: bool
    added_by_tap: bool
    def __init__(self, id: _Optional[int] = ..., contact_id: _Optional[int] = ..., name: _Optional[str] = ..., phones: _Optional[_Iterable[_Union[ContactPhone, _Mapping]]] = ..., emails: _Optional[_Iterable[_Union[ContactEmail, _Mapping]]] = ..., organization: _Optional[str] = ..., job_title: _Optional[str] = ..., postal_address: _Optional[str] = ..., note: _Optional[str] = ..., starred: _Optional[bool] = ..., added_by_tap: _Optional[bool] = ...) -> None: ...

class CreateContactRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "contact")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    CONTACT_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    contact: Contact
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., contact: _Optional[_Union[Contact, _Mapping]] = ...) -> None: ...

class CreateContactResponse(_message.Message):
    __slots__ = ("contact",)
    CONTACT_FIELD_NUMBER: _ClassVar[int]
    contact: Contact
    def __init__(self, contact: _Optional[_Union[Contact, _Mapping]] = ...) -> None: ...

class UpdateContactRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "contact", "fields")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    CONTACT_FIELD_NUMBER: _ClassVar[int]
    FIELDS_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    contact: Contact
    fields: _containers.RepeatedScalarFieldContainer[str]
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., contact: _Optional[_Union[Contact, _Mapping]] = ..., fields: _Optional[_Iterable[str]] = ...) -> None: ...

class UpdateContactResponse(_message.Message):
    __slots__ = ("contact",)
    CONTACT_FIELD_NUMBER: _ClassVar[int]
    contact: Contact
    def __init__(self, contact: _Optional[_Union[Contact, _Mapping]] = ...) -> None: ...

class ListContactsRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ...) -> None: ...

class ListContactsResponse(_message.Message):
    __slots__ = ("contacts",)
    CONTACTS_FIELD_NUMBER: _ClassVar[int]
    contacts: _containers.RepeatedCompositeFieldContainer[Contact]
    def __init__(self, contacts: _Optional[_Iterable[_Union[Contact, _Mapping]]] = ...) -> None: ...

class CalendarEvent(_message.Message):
    __slots__ = ("id", "calendar", "title", "start_ms", "end_ms", "all_day", "time_zone", "location", "description", "recurrence_rule", "reminder_minutes", "added_by_tap")
    ID_FIELD_NUMBER: _ClassVar[int]
    CALENDAR_FIELD_NUMBER: _ClassVar[int]
    TITLE_FIELD_NUMBER: _ClassVar[int]
    START_MS_FIELD_NUMBER: _ClassVar[int]
    END_MS_FIELD_NUMBER: _ClassVar[int]
    ALL_DAY_FIELD_NUMBER: _ClassVar[int]
    TIME_ZONE_FIELD_NUMBER: _ClassVar[int]
    LOCATION_FIELD_NUMBER: _ClassVar[int]
    DESCRIPTION_FIELD_NUMBER: _ClassVar[int]
    RECURRENCE_RULE_FIELD_NUMBER: _ClassVar[int]
    REMINDER_MINUTES_FIELD_NUMBER: _ClassVar[int]
    ADDED_BY_TAP_FIELD_NUMBER: _ClassVar[int]
    id: int
    calendar: str
    title: str
    start_ms: int
    end_ms: int
    all_day: bool
    time_zone: str
    location: str
    description: str
    recurrence_rule: str
    reminder_minutes: _containers.RepeatedScalarFieldContainer[int]
    added_by_tap: bool
    def __init__(self, id: _Optional[int] = ..., calendar: _Optional[str] = ..., title: _Optional[str] = ..., start_ms: _Optional[int] = ..., end_ms: _Optional[int] = ..., all_day: _Optional[bool] = ..., time_zone: _Optional[str] = ..., location: _Optional[str] = ..., description: _Optional[str] = ..., recurrence_rule: _Optional[str] = ..., reminder_minutes: _Optional[_Iterable[int]] = ..., added_by_tap: _Optional[bool] = ...) -> None: ...

class CreateCalendarEventRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "event")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    EVENT_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    event: CalendarEvent
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., event: _Optional[_Union[CalendarEvent, _Mapping]] = ...) -> None: ...

class CreateCalendarEventResponse(_message.Message):
    __slots__ = ("event",)
    EVENT_FIELD_NUMBER: _ClassVar[int]
    event: CalendarEvent
    def __init__(self, event: _Optional[_Union[CalendarEvent, _Mapping]] = ...) -> None: ...

class UpdateCalendarEventRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "event", "fields")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    EVENT_FIELD_NUMBER: _ClassVar[int]
    FIELDS_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    event: CalendarEvent
    fields: _containers.RepeatedScalarFieldContainer[str]
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., event: _Optional[_Union[CalendarEvent, _Mapping]] = ..., fields: _Optional[_Iterable[str]] = ...) -> None: ...

class UpdateCalendarEventResponse(_message.Message):
    __slots__ = ("event",)
    EVENT_FIELD_NUMBER: _ClassVar[int]
    event: CalendarEvent
    def __init__(self, event: _Optional[_Union[CalendarEvent, _Mapping]] = ...) -> None: ...

class ListCalendarEventsRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ...) -> None: ...

class ListCalendarEventsResponse(_message.Message):
    __slots__ = ("events",)
    EVENTS_FIELD_NUMBER: _ClassVar[int]
    events: _containers.RepeatedCompositeFieldContainer[CalendarEvent]
    def __init__(self, events: _Optional[_Iterable[_Union[CalendarEvent, _Mapping]]] = ...) -> None: ...

class PhoneCall(_message.Message):
    __slots__ = ("id", "number", "type", "time_ms", "duration_s", "name", "added_by_tap")
    ID_FIELD_NUMBER: _ClassVar[int]
    NUMBER_FIELD_NUMBER: _ClassVar[int]
    TYPE_FIELD_NUMBER: _ClassVar[int]
    TIME_MS_FIELD_NUMBER: _ClassVar[int]
    DURATION_S_FIELD_NUMBER: _ClassVar[int]
    NAME_FIELD_NUMBER: _ClassVar[int]
    ADDED_BY_TAP_FIELD_NUMBER: _ClassVar[int]
    id: int
    number: str
    type: PhoneCallType
    time_ms: int
    duration_s: int
    name: str
    added_by_tap: bool
    def __init__(self, id: _Optional[int] = ..., number: _Optional[str] = ..., type: _Optional[_Union[PhoneCallType, str]] = ..., time_ms: _Optional[int] = ..., duration_s: _Optional[int] = ..., name: _Optional[str] = ..., added_by_tap: _Optional[bool] = ...) -> None: ...

class CreateCallRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "call")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    CALL_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    call: PhoneCall
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., call: _Optional[_Union[PhoneCall, _Mapping]] = ...) -> None: ...

class CreateCallResponse(_message.Message):
    __slots__ = ("call",)
    CALL_FIELD_NUMBER: _ClassVar[int]
    call: PhoneCall
    def __init__(self, call: _Optional[_Union[PhoneCall, _Mapping]] = ...) -> None: ...

class UpdateCallRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "call", "fields")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    CALL_FIELD_NUMBER: _ClassVar[int]
    FIELDS_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    call: PhoneCall
    fields: _containers.RepeatedScalarFieldContainer[str]
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., call: _Optional[_Union[PhoneCall, _Mapping]] = ..., fields: _Optional[_Iterable[str]] = ...) -> None: ...

class UpdateCallResponse(_message.Message):
    __slots__ = ("call",)
    CALL_FIELD_NUMBER: _ClassVar[int]
    call: PhoneCall
    def __init__(self, call: _Optional[_Union[PhoneCall, _Mapping]] = ...) -> None: ...

class ListCallsRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ...) -> None: ...

class ListCallsResponse(_message.Message):
    __slots__ = ("calls",)
    CALLS_FIELD_NUMBER: _ClassVar[int]
    calls: _containers.RepeatedCompositeFieldContainer[PhoneCall]
    def __init__(self, calls: _Optional[_Iterable[_Union[PhoneCall, _Mapping]]] = ...) -> None: ...

class TextMessage(_message.Message):
    __slots__ = ("id", "thread_id", "address", "body", "folder", "time_ms", "read", "added_by_tap")
    ID_FIELD_NUMBER: _ClassVar[int]
    THREAD_ID_FIELD_NUMBER: _ClassVar[int]
    ADDRESS_FIELD_NUMBER: _ClassVar[int]
    BODY_FIELD_NUMBER: _ClassVar[int]
    FOLDER_FIELD_NUMBER: _ClassVar[int]
    TIME_MS_FIELD_NUMBER: _ClassVar[int]
    READ_FIELD_NUMBER: _ClassVar[int]
    ADDED_BY_TAP_FIELD_NUMBER: _ClassVar[int]
    id: int
    thread_id: int
    address: str
    body: str
    folder: TextMessageFolder
    time_ms: int
    read: bool
    added_by_tap: bool
    def __init__(self, id: _Optional[int] = ..., thread_id: _Optional[int] = ..., address: _Optional[str] = ..., body: _Optional[str] = ..., folder: _Optional[_Union[TextMessageFolder, str]] = ..., time_ms: _Optional[int] = ..., read: _Optional[bool] = ..., added_by_tap: _Optional[bool] = ...) -> None: ...

class CreateTextMessageRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "message")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    MESSAGE_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    message: TextMessage
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., message: _Optional[_Union[TextMessage, _Mapping]] = ...) -> None: ...

class CreateTextMessageResponse(_message.Message):
    __slots__ = ("message",)
    MESSAGE_FIELD_NUMBER: _ClassVar[int]
    message: TextMessage
    def __init__(self, message: _Optional[_Union[TextMessage, _Mapping]] = ...) -> None: ...

class UpdateTextMessageRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "message", "fields")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    MESSAGE_FIELD_NUMBER: _ClassVar[int]
    FIELDS_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    message: TextMessage
    fields: _containers.RepeatedScalarFieldContainer[str]
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., message: _Optional[_Union[TextMessage, _Mapping]] = ..., fields: _Optional[_Iterable[str]] = ...) -> None: ...

class UpdateTextMessageResponse(_message.Message):
    __slots__ = ("message",)
    MESSAGE_FIELD_NUMBER: _ClassVar[int]
    message: TextMessage
    def __init__(self, message: _Optional[_Union[TextMessage, _Mapping]] = ...) -> None: ...

class ListTextMessagesRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ...) -> None: ...

class ListTextMessagesResponse(_message.Message):
    __slots__ = ("messages",)
    MESSAGES_FIELD_NUMBER: _ClassVar[int]
    messages: _containers.RepeatedCompositeFieldContainer[TextMessage]
    def __init__(self, messages: _Optional[_Iterable[_Union[TextMessage, _Mapping]]] = ...) -> None: ...

class DeleteDeviceDataRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "kind", "id")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    KIND_FIELD_NUMBER: _ClassVar[int]
    ID_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    kind: DeviceDataKind
    id: int
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., kind: _Optional[_Union[DeviceDataKind, str]] = ..., id: _Optional[int] = ...) -> None: ...

class DeleteDeviceDataResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...
