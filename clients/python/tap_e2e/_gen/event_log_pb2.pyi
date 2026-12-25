# ruff: noqa
from . import app_pb2 as _app_pb2
from . import command_pb2 as _command_pb2
from . import failure_pb2 as _failure_pb2
from google.protobuf.internal import containers as _containers
from google.protobuf import descriptor as _descriptor
from google.protobuf import message as _message
from collections.abc import Iterable as _Iterable, Mapping as _Mapping
from typing import ClassVar as _ClassVar, Optional as _Optional, Union as _Union

DESCRIPTOR: _descriptor.FileDescriptor

class LoggedEvent(_message.Message):
    __slots__ = ("seq", "at_epoch_ms", "duration_ms", "serial", "command", "app", "device", "error", "failure", "started_monotonic_ns", "finished_monotonic_ns", "clock_id", "step", "indeterminate", "attached_device_id", "evidence", "video_taps", "source", "test_attempt_id", "result", "target")
    SEQ_FIELD_NUMBER: _ClassVar[int]
    AT_EPOCH_MS_FIELD_NUMBER: _ClassVar[int]
    DURATION_MS_FIELD_NUMBER: _ClassVar[int]
    SERIAL_FIELD_NUMBER: _ClassVar[int]
    COMMAND_FIELD_NUMBER: _ClassVar[int]
    APP_FIELD_NUMBER: _ClassVar[int]
    DEVICE_FIELD_NUMBER: _ClassVar[int]
    ERROR_FIELD_NUMBER: _ClassVar[int]
    FAILURE_FIELD_NUMBER: _ClassVar[int]
    STARTED_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    FINISHED_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    CLOCK_ID_FIELD_NUMBER: _ClassVar[int]
    STEP_FIELD_NUMBER: _ClassVar[int]
    INDETERMINATE_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    EVIDENCE_FIELD_NUMBER: _ClassVar[int]
    VIDEO_TAPS_FIELD_NUMBER: _ClassVar[int]
    SOURCE_FIELD_NUMBER: _ClassVar[int]
    TEST_ATTEMPT_ID_FIELD_NUMBER: _ClassVar[int]
    RESULT_FIELD_NUMBER: _ClassVar[int]
    TARGET_FIELD_NUMBER: _ClassVar[int]
    seq: int
    at_epoch_ms: int
    duration_ms: int
    serial: str
    command: _command_pb2.Command
    app: AppCall
    device: DeviceCall
    error: _command_pb2.Error
    failure: _failure_pb2.Failure
    started_monotonic_ns: int
    finished_monotonic_ns: int
    clock_id: str
    step: str
    indeterminate: bool
    attached_device_id: str
    evidence: _command_pb2.CommandEvidence
    video_taps: _containers.RepeatedCompositeFieldContainer[VideoTap]
    source: _containers.RepeatedCompositeFieldContainer[SourceLocation]
    test_attempt_id: str
    result: str
    target: _command_pb2.InputTarget
    def __init__(self, seq: _Optional[int] = ..., at_epoch_ms: _Optional[int] = ..., duration_ms: _Optional[int] = ..., serial: _Optional[str] = ..., command: _Optional[_Union[_command_pb2.Command, _Mapping]] = ..., app: _Optional[_Union[AppCall, _Mapping]] = ..., device: _Optional[_Union[DeviceCall, _Mapping]] = ..., error: _Optional[_Union[_command_pb2.Error, _Mapping]] = ..., failure: _Optional[_Union[_failure_pb2.Failure, _Mapping]] = ..., started_monotonic_ns: _Optional[int] = ..., finished_monotonic_ns: _Optional[int] = ..., clock_id: _Optional[str] = ..., step: _Optional[str] = ..., indeterminate: _Optional[bool] = ..., attached_device_id: _Optional[str] = ..., evidence: _Optional[_Union[_command_pb2.CommandEvidence, _Mapping]] = ..., video_taps: _Optional[_Iterable[_Union[VideoTap, _Mapping]]] = ..., source: _Optional[_Iterable[_Union[SourceLocation, _Mapping]]] = ..., test_attempt_id: _Optional[str] = ..., result: _Optional[str] = ..., target: _Optional[_Union[_command_pb2.InputTarget, _Mapping]] = ...) -> None: ...

class SourceLocation(_message.Message):
    __slots__ = ("file", "line", "function")
    FILE_FIELD_NUMBER: _ClassVar[int]
    LINE_FIELD_NUMBER: _ClassVar[int]
    FUNCTION_FIELD_NUMBER: _ClassVar[int]
    file: str
    line: int
    function: str
    def __init__(self, file: _Optional[str] = ..., line: _Optional[int] = ..., function: _Optional[str] = ...) -> None: ...

class SourceStack(_message.Message):
    __slots__ = ("frames",)
    FRAMES_FIELD_NUMBER: _ClassVar[int]
    frames: _containers.RepeatedCompositeFieldContainer[SourceLocation]
    def __init__(self, frames: _Optional[_Iterable[_Union[SourceLocation, _Mapping]]] = ...) -> None: ...

class VideoTap(_message.Message):
    __slots__ = ("x_fraction", "y_fraction", "display_width", "display_height", "monotonic_ns")
    X_FRACTION_FIELD_NUMBER: _ClassVar[int]
    Y_FRACTION_FIELD_NUMBER: _ClassVar[int]
    DISPLAY_WIDTH_FIELD_NUMBER: _ClassVar[int]
    DISPLAY_HEIGHT_FIELD_NUMBER: _ClassVar[int]
    MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    x_fraction: float
    y_fraction: float
    display_width: int
    display_height: int
    monotonic_ns: int
    def __init__(self, x_fraction: _Optional[float] = ..., y_fraction: _Optional[float] = ..., display_width: _Optional[int] = ..., display_height: _Optional[int] = ..., monotonic_ns: _Optional[int] = ...) -> None: ...

class AppCall(_message.Message):
    __slots__ = ("operation", "package_name", "activity", "permission", "timeout_ms", "uri", "any_app", "extras", "locales")
    OPERATION_FIELD_NUMBER: _ClassVar[int]
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    ACTIVITY_FIELD_NUMBER: _ClassVar[int]
    PERMISSION_FIELD_NUMBER: _ClassVar[int]
    TIMEOUT_MS_FIELD_NUMBER: _ClassVar[int]
    URI_FIELD_NUMBER: _ClassVar[int]
    ANY_APP_FIELD_NUMBER: _ClassVar[int]
    EXTRAS_FIELD_NUMBER: _ClassVar[int]
    LOCALES_FIELD_NUMBER: _ClassVar[int]
    operation: str
    package_name: str
    activity: str
    permission: str
    timeout_ms: int
    uri: str
    any_app: bool
    extras: _containers.RepeatedCompositeFieldContainer[_app_pb2.IntentExtra]
    locales: _containers.RepeatedScalarFieldContainer[str]
    def __init__(self, operation: _Optional[str] = ..., package_name: _Optional[str] = ..., activity: _Optional[str] = ..., permission: _Optional[str] = ..., timeout_ms: _Optional[int] = ..., uri: _Optional[str] = ..., any_app: _Optional[bool] = ..., extras: _Optional[_Iterable[_Union[_app_pb2.IntentExtra, _Mapping]]] = ..., locales: _Optional[_Iterable[str]] = ...) -> None: ...

class DeviceCall(_message.Message):
    __slots__ = ("operation", "enabled", "font_scale", "density_dpi", "airplane_mode", "wifi", "mobile_data", "locales", "latitude", "longitude", "device_path", "size_bytes", "high_contrast_text", "color_inversion", "bold_text", "accuracy_m", "altitude_m", "microphone_preset")
    OPERATION_FIELD_NUMBER: _ClassVar[int]
    ENABLED_FIELD_NUMBER: _ClassVar[int]
    FONT_SCALE_FIELD_NUMBER: _ClassVar[int]
    DENSITY_DPI_FIELD_NUMBER: _ClassVar[int]
    AIRPLANE_MODE_FIELD_NUMBER: _ClassVar[int]
    WIFI_FIELD_NUMBER: _ClassVar[int]
    MOBILE_DATA_FIELD_NUMBER: _ClassVar[int]
    LOCALES_FIELD_NUMBER: _ClassVar[int]
    LATITUDE_FIELD_NUMBER: _ClassVar[int]
    LONGITUDE_FIELD_NUMBER: _ClassVar[int]
    DEVICE_PATH_FIELD_NUMBER: _ClassVar[int]
    SIZE_BYTES_FIELD_NUMBER: _ClassVar[int]
    HIGH_CONTRAST_TEXT_FIELD_NUMBER: _ClassVar[int]
    COLOR_INVERSION_FIELD_NUMBER: _ClassVar[int]
    BOLD_TEXT_FIELD_NUMBER: _ClassVar[int]
    ACCURACY_M_FIELD_NUMBER: _ClassVar[int]
    ALTITUDE_M_FIELD_NUMBER: _ClassVar[int]
    MICROPHONE_PRESET_FIELD_NUMBER: _ClassVar[int]
    operation: str
    enabled: bool
    font_scale: float
    density_dpi: int
    airplane_mode: bool
    wifi: bool
    mobile_data: bool
    locales: _containers.RepeatedScalarFieldContainer[str]
    latitude: float
    longitude: float
    device_path: str
    size_bytes: int
    high_contrast_text: bool
    color_inversion: bool
    bold_text: bool
    accuracy_m: float
    altitude_m: float
    microphone_preset: str
    def __init__(self, operation: _Optional[str] = ..., enabled: _Optional[bool] = ..., font_scale: _Optional[float] = ..., density_dpi: _Optional[int] = ..., airplane_mode: _Optional[bool] = ..., wifi: _Optional[bool] = ..., mobile_data: _Optional[bool] = ..., locales: _Optional[_Iterable[str]] = ..., latitude: _Optional[float] = ..., longitude: _Optional[float] = ..., device_path: _Optional[str] = ..., size_bytes: _Optional[int] = ..., high_contrast_text: _Optional[bool] = ..., color_inversion: _Optional[bool] = ..., bold_text: _Optional[bool] = ..., accuracy_m: _Optional[float] = ..., altitude_m: _Optional[float] = ..., microphone_preset: _Optional[str] = ...) -> None: ...
