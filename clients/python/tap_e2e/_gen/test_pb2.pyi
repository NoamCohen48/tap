# ruff: noqa
from . import event_log_pb2 as _event_log_pb2
from . import evidence_pb2 as _evidence_pb2
from . import history_pb2 as _history_pb2
from google.protobuf.internal import containers as _containers
from google.protobuf.internal import enum_type_wrapper as _enum_type_wrapper
from google.protobuf import descriptor as _descriptor
from google.protobuf import message as _message
from collections.abc import Iterable as _Iterable, Mapping as _Mapping
from typing import ClassVar as _ClassVar, Optional as _Optional, Union as _Union

DESCRIPTOR: _descriptor.FileDescriptor

class TestOutcome(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    TEST_OUTCOME_UNSPECIFIED: _ClassVar[TestOutcome]
    TEST_OUTCOME_PASSED: _ClassVar[TestOutcome]
    TEST_OUTCOME_FAILED: _ClassVar[TestOutcome]
    TEST_OUTCOME_SKIPPED: _ClassVar[TestOutcome]
    TEST_OUTCOME_INCOMPLETE: _ClassVar[TestOutcome]
TEST_OUTCOME_UNSPECIFIED: TestOutcome
TEST_OUTCOME_PASSED: TestOutcome
TEST_OUTCOME_FAILED: TestOutcome
TEST_OUTCOME_SKIPPED: TestOutcome
TEST_OUTCOME_INCOMPLETE: TestOutcome

class BeginTestRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_ids", "test")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_IDS_FIELD_NUMBER: _ClassVar[int]
    TEST_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_ids: _containers.RepeatedScalarFieldContainer[str]
    test: TestIdentity
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_ids: _Optional[_Iterable[str]] = ..., test: _Optional[_Union[TestIdentity, _Mapping]] = ...) -> None: ...

class TestIdentity(_message.Message):
    __slots__ = ("id", "display_name", "project", "run_id")
    ID_FIELD_NUMBER: _ClassVar[int]
    DISPLAY_NAME_FIELD_NUMBER: _ClassVar[int]
    PROJECT_FIELD_NUMBER: _ClassVar[int]
    RUN_ID_FIELD_NUMBER: _ClassVar[int]
    id: str
    display_name: str
    project: str
    run_id: str
    def __init__(self, id: _Optional[str] = ..., display_name: _Optional[str] = ..., project: _Optional[str] = ..., run_id: _Optional[str] = ...) -> None: ...

class BeginTestResponse(_message.Message):
    __slots__ = ("test_attempt_id",)
    TEST_ATTEMPT_ID_FIELD_NUMBER: _ClassVar[int]
    test_attempt_id: str
    def __init__(self, test_attempt_id: _Optional[str] = ...) -> None: ...

class EndTestRequest(_message.Message):
    __slots__ = ("client_connection_id", "test_attempt_id", "outcome", "failure")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    TEST_ATTEMPT_ID_FIELD_NUMBER: _ClassVar[int]
    OUTCOME_FIELD_NUMBER: _ClassVar[int]
    FAILURE_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    test_attempt_id: str
    outcome: TestOutcome
    failure: TestFailure
    def __init__(self, client_connection_id: _Optional[str] = ..., test_attempt_id: _Optional[str] = ..., outcome: _Optional[_Union[TestOutcome, str]] = ..., failure: _Optional[_Union[TestFailure, _Mapping]] = ...) -> None: ...

class TestFailure(_message.Message):
    __slots__ = ("type", "message", "source")
    TYPE_FIELD_NUMBER: _ClassVar[int]
    MESSAGE_FIELD_NUMBER: _ClassVar[int]
    SOURCE_FIELD_NUMBER: _ClassVar[int]
    type: str
    message: str
    source: _containers.RepeatedCompositeFieldContainer[_event_log_pb2.SourceLocation]
    def __init__(self, type: _Optional[str] = ..., message: _Optional[str] = ..., source: _Optional[_Iterable[_Union[_event_log_pb2.SourceLocation, _Mapping]]] = ...) -> None: ...

class EndTestResponse(_message.Message):
    __slots__ = ("ended",)
    ENDED_FIELD_NUMBER: _ClassVar[int]
    ended: bool
    def __init__(self, ended: _Optional[bool] = ...) -> None: ...

class SaveTestRequest(_message.Message):
    __slots__ = ("test_attempt_id", "outcome", "failure", "failure_text", "sources")
    TEST_ATTEMPT_ID_FIELD_NUMBER: _ClassVar[int]
    OUTCOME_FIELD_NUMBER: _ClassVar[int]
    FAILURE_FIELD_NUMBER: _ClassVar[int]
    FAILURE_TEXT_FIELD_NUMBER: _ClassVar[int]
    SOURCES_FIELD_NUMBER: _ClassVar[int]
    test_attempt_id: str
    outcome: TestOutcome
    failure: TestFailure
    failure_text: str
    sources: _containers.RepeatedCompositeFieldContainer[SourceExcerpt]
    def __init__(self, test_attempt_id: _Optional[str] = ..., outcome: _Optional[_Union[TestOutcome, str]] = ..., failure: _Optional[_Union[TestFailure, _Mapping]] = ..., failure_text: _Optional[str] = ..., sources: _Optional[_Iterable[_Union[SourceExcerpt, _Mapping]]] = ...) -> None: ...

class SourceExcerpt(_message.Message):
    __slots__ = ("file", "first_line", "text")
    FILE_FIELD_NUMBER: _ClassVar[int]
    FIRST_LINE_FIELD_NUMBER: _ClassVar[int]
    TEXT_FIELD_NUMBER: _ClassVar[int]
    file: str
    first_line: int
    text: str
    def __init__(self, file: _Optional[str] = ..., first_line: _Optional[int] = ..., text: _Optional[str] = ...) -> None: ...

class SaveTestResponse(_message.Message):
    __slots__ = ("html",)
    HTML_FIELD_NUMBER: _ClassVar[int]
    html: bytes
    def __init__(self, html: _Optional[bytes] = ...) -> None: ...

class TestRecord(_message.Message):
    __slots__ = ("test_attempt_id", "test", "outcome", "started_at_epoch_ms", "duration_ms", "devices", "calls", "screens", "pictures", "failure", "failure_text", "sources", "log", "log_serials", "omitted", "tap_version", "saved_at_epoch_ms")
    class LogSerialsEntry(_message.Message):
        __slots__ = ("key", "value")
        KEY_FIELD_NUMBER: _ClassVar[int]
        VALUE_FIELD_NUMBER: _ClassVar[int]
        key: str
        value: str
        def __init__(self, key: _Optional[str] = ..., value: _Optional[str] = ...) -> None: ...
    TEST_ATTEMPT_ID_FIELD_NUMBER: _ClassVar[int]
    TEST_FIELD_NUMBER: _ClassVar[int]
    OUTCOME_FIELD_NUMBER: _ClassVar[int]
    STARTED_AT_EPOCH_MS_FIELD_NUMBER: _ClassVar[int]
    DURATION_MS_FIELD_NUMBER: _ClassVar[int]
    DEVICES_FIELD_NUMBER: _ClassVar[int]
    CALLS_FIELD_NUMBER: _ClassVar[int]
    SCREENS_FIELD_NUMBER: _ClassVar[int]
    PICTURES_FIELD_NUMBER: _ClassVar[int]
    FAILURE_FIELD_NUMBER: _ClassVar[int]
    FAILURE_TEXT_FIELD_NUMBER: _ClassVar[int]
    SOURCES_FIELD_NUMBER: _ClassVar[int]
    LOG_FIELD_NUMBER: _ClassVar[int]
    LOG_SERIALS_FIELD_NUMBER: _ClassVar[int]
    OMITTED_FIELD_NUMBER: _ClassVar[int]
    TAP_VERSION_FIELD_NUMBER: _ClassVar[int]
    SAVED_AT_EPOCH_MS_FIELD_NUMBER: _ClassVar[int]
    test_attempt_id: str
    test: TestIdentity
    outcome: TestOutcome
    started_at_epoch_ms: int
    duration_ms: int
    devices: _containers.RepeatedCompositeFieldContainer[TestDevice]
    calls: _containers.RepeatedCompositeFieldContainer[_event_log_pb2.LoggedEvent]
    screens: _containers.RepeatedCompositeFieldContainer[_evidence_pb2.GetEvidenceResponse]
    pictures: _containers.RepeatedCompositeFieldContainer[TestPicture]
    failure: TestFailure
    failure_text: str
    sources: _containers.RepeatedCompositeFieldContainer[SourceExcerpt]
    log: _containers.RepeatedCompositeFieldContainer[_history_pb2.HistoryEntry]
    log_serials: _containers.ScalarMap[str, str]
    omitted: _containers.RepeatedScalarFieldContainer[str]
    tap_version: str
    saved_at_epoch_ms: int
    def __init__(self, test_attempt_id: _Optional[str] = ..., test: _Optional[_Union[TestIdentity, _Mapping]] = ..., outcome: _Optional[_Union[TestOutcome, str]] = ..., started_at_epoch_ms: _Optional[int] = ..., duration_ms: _Optional[int] = ..., devices: _Optional[_Iterable[_Union[TestDevice, _Mapping]]] = ..., calls: _Optional[_Iterable[_Union[_event_log_pb2.LoggedEvent, _Mapping]]] = ..., screens: _Optional[_Iterable[_Union[_evidence_pb2.GetEvidenceResponse, _Mapping]]] = ..., pictures: _Optional[_Iterable[_Union[TestPicture, _Mapping]]] = ..., failure: _Optional[_Union[TestFailure, _Mapping]] = ..., failure_text: _Optional[str] = ..., sources: _Optional[_Iterable[_Union[SourceExcerpt, _Mapping]]] = ..., log: _Optional[_Iterable[_Union[_history_pb2.HistoryEntry, _Mapping]]] = ..., log_serials: _Optional[_Mapping[str, str]] = ..., omitted: _Optional[_Iterable[str]] = ..., tap_version: _Optional[str] = ..., saved_at_epoch_ms: _Optional[int] = ...) -> None: ...

class TestDevice(_message.Message):
    __slots__ = ("serial", "manufacturer", "model", "api_level")
    SERIAL_FIELD_NUMBER: _ClassVar[int]
    MANUFACTURER_FIELD_NUMBER: _ClassVar[int]
    MODEL_FIELD_NUMBER: _ClassVar[int]
    API_LEVEL_FIELD_NUMBER: _ClassVar[int]
    serial: str
    manufacturer: str
    model: str
    api_level: int
    def __init__(self, serial: _Optional[str] = ..., manufacturer: _Optional[str] = ..., model: _Optional[str] = ..., api_level: _Optional[int] = ...) -> None: ...

class TestPicture(_message.Message):
    __slots__ = ("sha256", "jpeg")
    SHA256_FIELD_NUMBER: _ClassVar[int]
    JPEG_FIELD_NUMBER: _ClassVar[int]
    sha256: str
    jpeg: bytes
    def __init__(self, sha256: _Optional[str] = ..., jpeg: _Optional[bytes] = ...) -> None: ...
