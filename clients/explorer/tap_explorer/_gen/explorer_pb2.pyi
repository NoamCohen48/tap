# ruff: noqa
from tap_e2e.proto import app_map_pb2 as _app_map_pb2
from google.protobuf.internal import containers as _containers
from google.protobuf import descriptor as _descriptor
from google.protobuf import message as _message
from collections.abc import Iterable as _Iterable, Mapping as _Mapping
from typing import ClassVar as _ClassVar, Optional as _Optional, Union as _Union

DESCRIPTOR: _descriptor.FileDescriptor

class ListSessionsRequest(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class ListSessionsResponse(_message.Message):
    __slots__ = ("sessions", "open_connection_id", "open_package_name", "open_map_name")
    SESSIONS_FIELD_NUMBER: _ClassVar[int]
    OPEN_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    OPEN_PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    OPEN_MAP_NAME_FIELD_NUMBER: _ClassVar[int]
    sessions: _containers.RepeatedCompositeFieldContainer[Session]
    open_connection_id: str
    open_package_name: str
    open_map_name: str
    def __init__(self, sessions: _Optional[_Iterable[_Union[Session, _Mapping]]] = ..., open_connection_id: _Optional[str] = ..., open_package_name: _Optional[str] = ..., open_map_name: _Optional[str] = ...) -> None: ...

class Session(_message.Message):
    __slots__ = ("connection_id", "last_call_at_ms", "serials", "packages")
    CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    LAST_CALL_AT_MS_FIELD_NUMBER: _ClassVar[int]
    SERIALS_FIELD_NUMBER: _ClassVar[int]
    PACKAGES_FIELD_NUMBER: _ClassVar[int]
    connection_id: str
    last_call_at_ms: int
    serials: _containers.RepeatedScalarFieldContainer[str]
    packages: _containers.RepeatedScalarFieldContainer[str]
    def __init__(self, connection_id: _Optional[str] = ..., last_call_at_ms: _Optional[int] = ..., serials: _Optional[_Iterable[str]] = ..., packages: _Optional[_Iterable[str]] = ...) -> None: ...
