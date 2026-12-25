# ruff: noqa
from . import event_log_pb2 as _event_log_pb2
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
