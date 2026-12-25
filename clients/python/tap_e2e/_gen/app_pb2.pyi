# ruff: noqa
from . import evidence_pb2 as _evidence_pb2
from . import performance_pb2 as _performance_pb2
from google.protobuf.internal import containers as _containers
from google.protobuf import descriptor as _descriptor
from google.protobuf import message as _message
from collections.abc import Iterable as _Iterable, Mapping as _Mapping
from typing import ClassVar as _ClassVar, Optional as _Optional, Union as _Union

DESCRIPTOR: _descriptor.FileDescriptor

class AppTarget(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "package_name")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    package_name: str
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., package_name: _Optional[str] = ...) -> None: ...

class ProcessIdentity(_message.Message):
    __slots__ = ("pid", "start_token")
    PID_FIELD_NUMBER: _ClassVar[int]
    START_TOKEN_FIELD_NUMBER: _ClassVar[int]
    pid: int
    start_token: str
    def __init__(self, pid: _Optional[int] = ..., start_token: _Optional[str] = ...) -> None: ...

class InstallHeader(_message.Message):
    __slots__ = ("app", "timeout_ms", "size_bytes")
    APP_FIELD_NUMBER: _ClassVar[int]
    TIMEOUT_MS_FIELD_NUMBER: _ClassVar[int]
    SIZE_BYTES_FIELD_NUMBER: _ClassVar[int]
    app: AppTarget
    timeout_ms: int
    size_bytes: int
    def __init__(self, app: _Optional[_Union[AppTarget, _Mapping]] = ..., timeout_ms: _Optional[int] = ..., size_bytes: _Optional[int] = ...) -> None: ...

class InstallRequest(_message.Message):
    __slots__ = ("header", "chunk")
    HEADER_FIELD_NUMBER: _ClassVar[int]
    CHUNK_FIELD_NUMBER: _ClassVar[int]
    header: InstallHeader
    chunk: bytes
    def __init__(self, header: _Optional[_Union[InstallHeader, _Mapping]] = ..., chunk: _Optional[bytes] = ...) -> None: ...

class InstallResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class UninstallRequest(_message.Message):
    __slots__ = ("app",)
    APP_FIELD_NUMBER: _ClassVar[int]
    app: AppTarget
    def __init__(self, app: _Optional[_Union[AppTarget, _Mapping]] = ...) -> None: ...

class UninstallResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class IsInstalledRequest(_message.Message):
    __slots__ = ("app",)
    APP_FIELD_NUMBER: _ClassVar[int]
    app: AppTarget
    def __init__(self, app: _Optional[_Union[AppTarget, _Mapping]] = ...) -> None: ...

class IsInstalledResponse(_message.Message):
    __slots__ = ("installed",)
    INSTALLED_FIELD_NUMBER: _ClassVar[int]
    installed: bool
    def __init__(self, installed: _Optional[bool] = ...) -> None: ...

class GetVersionRequest(_message.Message):
    __slots__ = ("app",)
    APP_FIELD_NUMBER: _ClassVar[int]
    app: AppTarget
    def __init__(self, app: _Optional[_Union[AppTarget, _Mapping]] = ...) -> None: ...

class GetVersionResponse(_message.Message):
    __slots__ = ("version",)
    VERSION_FIELD_NUMBER: _ClassVar[int]
    version: _evidence_pb2.AppVersion
    def __init__(self, version: _Optional[_Union[_evidence_pb2.AppVersion, _Mapping]] = ...) -> None: ...

class ForceStopRequest(_message.Message):
    __slots__ = ("app", "timeout_ms")
    APP_FIELD_NUMBER: _ClassVar[int]
    TIMEOUT_MS_FIELD_NUMBER: _ClassVar[int]
    app: AppTarget
    timeout_ms: int
    def __init__(self, app: _Optional[_Union[AppTarget, _Mapping]] = ..., timeout_ms: _Optional[int] = ...) -> None: ...

class ForceStopResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class ClearDataRequest(_message.Message):
    __slots__ = ("app", "timeout_ms")
    APP_FIELD_NUMBER: _ClassVar[int]
    TIMEOUT_MS_FIELD_NUMBER: _ClassVar[int]
    app: AppTarget
    timeout_ms: int
    def __init__(self, app: _Optional[_Union[AppTarget, _Mapping]] = ..., timeout_ms: _Optional[int] = ...) -> None: ...

class ClearDataResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class GrantPermissionRequest(_message.Message):
    __slots__ = ("app", "permission")
    APP_FIELD_NUMBER: _ClassVar[int]
    PERMISSION_FIELD_NUMBER: _ClassVar[int]
    app: AppTarget
    permission: str
    def __init__(self, app: _Optional[_Union[AppTarget, _Mapping]] = ..., permission: _Optional[str] = ...) -> None: ...

class GrantPermissionResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class RevokePermissionRequest(_message.Message):
    __slots__ = ("app", "permission")
    APP_FIELD_NUMBER: _ClassVar[int]
    PERMISSION_FIELD_NUMBER: _ClassVar[int]
    app: AppTarget
    permission: str
    def __init__(self, app: _Optional[_Union[AppTarget, _Mapping]] = ..., permission: _Optional[str] = ...) -> None: ...

class RevokePermissionResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class IsPermissionGrantedRequest(_message.Message):
    __slots__ = ("app", "permission")
    APP_FIELD_NUMBER: _ClassVar[int]
    PERMISSION_FIELD_NUMBER: _ClassVar[int]
    app: AppTarget
    permission: str
    def __init__(self, app: _Optional[_Union[AppTarget, _Mapping]] = ..., permission: _Optional[str] = ...) -> None: ...

class IsPermissionGrantedResponse(_message.Message):
    __slots__ = ("granted",)
    GRANTED_FIELD_NUMBER: _ClassVar[int]
    granted: bool
    def __init__(self, granted: _Optional[bool] = ...) -> None: ...

class SetLocalesRequest(_message.Message):
    __slots__ = ("app", "locales")
    APP_FIELD_NUMBER: _ClassVar[int]
    LOCALES_FIELD_NUMBER: _ClassVar[int]
    app: AppTarget
    locales: _containers.RepeatedScalarFieldContainer[str]
    def __init__(self, app: _Optional[_Union[AppTarget, _Mapping]] = ..., locales: _Optional[_Iterable[str]] = ...) -> None: ...

class SetLocalesResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class GetLocalesRequest(_message.Message):
    __slots__ = ("app",)
    APP_FIELD_NUMBER: _ClassVar[int]
    app: AppTarget
    def __init__(self, app: _Optional[_Union[AppTarget, _Mapping]] = ...) -> None: ...

class GetLocalesResponse(_message.Message):
    __slots__ = ("locales",)
    LOCALES_FIELD_NUMBER: _ClassVar[int]
    locales: _containers.RepeatedScalarFieldContainer[str]
    def __init__(self, locales: _Optional[_Iterable[str]] = ...) -> None: ...

class IntentExtra(_message.Message):
    __slots__ = ("key", "string_value", "bool_value", "int_value", "long_value", "float_value", "uri_value")
    KEY_FIELD_NUMBER: _ClassVar[int]
    STRING_VALUE_FIELD_NUMBER: _ClassVar[int]
    BOOL_VALUE_FIELD_NUMBER: _ClassVar[int]
    INT_VALUE_FIELD_NUMBER: _ClassVar[int]
    LONG_VALUE_FIELD_NUMBER: _ClassVar[int]
    FLOAT_VALUE_FIELD_NUMBER: _ClassVar[int]
    URI_VALUE_FIELD_NUMBER: _ClassVar[int]
    key: str
    string_value: str
    bool_value: bool
    int_value: int
    long_value: int
    float_value: float
    uri_value: str
    def __init__(self, key: _Optional[str] = ..., string_value: _Optional[str] = ..., bool_value: _Optional[bool] = ..., int_value: _Optional[int] = ..., long_value: _Optional[int] = ..., float_value: _Optional[float] = ..., uri_value: _Optional[str] = ...) -> None: ...

class LaunchRequest(_message.Message):
    __slots__ = ("app", "activity", "timeout_ms", "extras")
    APP_FIELD_NUMBER: _ClassVar[int]
    ACTIVITY_FIELD_NUMBER: _ClassVar[int]
    TIMEOUT_MS_FIELD_NUMBER: _ClassVar[int]
    EXTRAS_FIELD_NUMBER: _ClassVar[int]
    app: AppTarget
    activity: str
    timeout_ms: int
    extras: _containers.RepeatedCompositeFieldContainer[IntentExtra]
    def __init__(self, app: _Optional[_Union[AppTarget, _Mapping]] = ..., activity: _Optional[str] = ..., timeout_ms: _Optional[int] = ..., extras: _Optional[_Iterable[_Union[IntentExtra, _Mapping]]] = ...) -> None: ...

class LaunchResponse(_message.Message):
    __slots__ = ("timing",)
    TIMING_FIELD_NUMBER: _ClassVar[int]
    timing: _performance_pb2.LaunchTiming
    def __init__(self, timing: _Optional[_Union[_performance_pb2.LaunchTiming, _Mapping]] = ...) -> None: ...

class ColdLaunchRequest(_message.Message):
    __slots__ = ("app", "activity", "timeout_ms", "extras")
    APP_FIELD_NUMBER: _ClassVar[int]
    ACTIVITY_FIELD_NUMBER: _ClassVar[int]
    TIMEOUT_MS_FIELD_NUMBER: _ClassVar[int]
    EXTRAS_FIELD_NUMBER: _ClassVar[int]
    app: AppTarget
    activity: str
    timeout_ms: int
    extras: _containers.RepeatedCompositeFieldContainer[IntentExtra]
    def __init__(self, app: _Optional[_Union[AppTarget, _Mapping]] = ..., activity: _Optional[str] = ..., timeout_ms: _Optional[int] = ..., extras: _Optional[_Iterable[_Union[IntentExtra, _Mapping]]] = ...) -> None: ...

class ColdLaunchResponse(_message.Message):
    __slots__ = ("process", "timing")
    PROCESS_FIELD_NUMBER: _ClassVar[int]
    TIMING_FIELD_NUMBER: _ClassVar[int]
    process: ProcessIdentity
    timing: _performance_pb2.LaunchTiming
    def __init__(self, process: _Optional[_Union[ProcessIdentity, _Mapping]] = ..., timing: _Optional[_Union[_performance_pb2.LaunchTiming, _Mapping]] = ...) -> None: ...

class ForegroundRequest(_message.Message):
    __slots__ = ("app", "timeout_ms")
    APP_FIELD_NUMBER: _ClassVar[int]
    TIMEOUT_MS_FIELD_NUMBER: _ClassVar[int]
    app: AppTarget
    timeout_ms: int
    def __init__(self, app: _Optional[_Union[AppTarget, _Mapping]] = ..., timeout_ms: _Optional[int] = ...) -> None: ...

class ForegroundResponse(_message.Message):
    __slots__ = ("timing",)
    TIMING_FIELD_NUMBER: _ClassVar[int]
    timing: _performance_pb2.LaunchTiming
    def __init__(self, timing: _Optional[_Union[_performance_pb2.LaunchTiming, _Mapping]] = ...) -> None: ...

class OpenLinkRequest(_message.Message):
    __slots__ = ("app", "uri", "any_app", "timeout_ms")
    APP_FIELD_NUMBER: _ClassVar[int]
    URI_FIELD_NUMBER: _ClassVar[int]
    ANY_APP_FIELD_NUMBER: _ClassVar[int]
    TIMEOUT_MS_FIELD_NUMBER: _ClassVar[int]
    app: AppTarget
    uri: str
    any_app: bool
    timeout_ms: int
    def __init__(self, app: _Optional[_Union[AppTarget, _Mapping]] = ..., uri: _Optional[str] = ..., any_app: _Optional[bool] = ..., timeout_ms: _Optional[int] = ...) -> None: ...

class OpenLinkResponse(_message.Message):
    __slots__ = ("activity",)
    ACTIVITY_FIELD_NUMBER: _ClassVar[int]
    activity: str
    def __init__(self, activity: _Optional[str] = ...) -> None: ...

class ProcessRequest(_message.Message):
    __slots__ = ("app", "timeout_ms")
    APP_FIELD_NUMBER: _ClassVar[int]
    TIMEOUT_MS_FIELD_NUMBER: _ClassVar[int]
    app: AppTarget
    timeout_ms: int
    def __init__(self, app: _Optional[_Union[AppTarget, _Mapping]] = ..., timeout_ms: _Optional[int] = ...) -> None: ...

class ProcessResponse(_message.Message):
    __slots__ = ("process",)
    PROCESS_FIELD_NUMBER: _ClassVar[int]
    process: ProcessIdentity
    def __init__(self, process: _Optional[_Union[ProcessIdentity, _Mapping]] = ...) -> None: ...

class IsRunningRequest(_message.Message):
    __slots__ = ("app",)
    APP_FIELD_NUMBER: _ClassVar[int]
    app: AppTarget
    def __init__(self, app: _Optional[_Union[AppTarget, _Mapping]] = ...) -> None: ...

class IsRunningResponse(_message.Message):
    __slots__ = ("running",)
    RUNNING_FIELD_NUMBER: _ClassVar[int]
    running: bool
    def __init__(self, running: _Optional[bool] = ...) -> None: ...

class LaunchReportsRequest(_message.Message):
    __slots__ = ("app", "since_monotonic_ns", "await_fully_drawn_ms")
    APP_FIELD_NUMBER: _ClassVar[int]
    SINCE_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    AWAIT_FULLY_DRAWN_MS_FIELD_NUMBER: _ClassVar[int]
    app: AppTarget
    since_monotonic_ns: int
    await_fully_drawn_ms: int
    def __init__(self, app: _Optional[_Union[AppTarget, _Mapping]] = ..., since_monotonic_ns: _Optional[int] = ..., await_fully_drawn_ms: _Optional[int] = ...) -> None: ...

class LaunchReportsResponse(_message.Message):
    __slots__ = ("clock_id", "reports", "device_clock")
    CLOCK_ID_FIELD_NUMBER: _ClassVar[int]
    REPORTS_FIELD_NUMBER: _ClassVar[int]
    DEVICE_CLOCK_FIELD_NUMBER: _ClassVar[int]
    clock_id: str
    reports: _containers.RepeatedCompositeFieldContainer[_performance_pb2.LaunchReport]
    device_clock: _performance_pb2.DeviceClockMapping
    def __init__(self, clock_id: _Optional[str] = ..., reports: _Optional[_Iterable[_Union[_performance_pb2.LaunchReport, _Mapping]]] = ..., device_clock: _Optional[_Union[_performance_pb2.DeviceClockMapping, _Mapping]] = ...) -> None: ...

class AwaitIdleRequest(_message.Message):
    __slots__ = ("app", "timeout_ms", "stable_for_ms")
    APP_FIELD_NUMBER: _ClassVar[int]
    TIMEOUT_MS_FIELD_NUMBER: _ClassVar[int]
    STABLE_FOR_MS_FIELD_NUMBER: _ClassVar[int]
    app: AppTarget
    timeout_ms: int
    stable_for_ms: int
    def __init__(self, app: _Optional[_Union[AppTarget, _Mapping]] = ..., timeout_ms: _Optional[int] = ..., stable_for_ms: _Optional[int] = ...) -> None: ...

class AwaitIdleResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...
