# ruff: noqa
from . import command_pb2 as _command_pb2
from . import capabilities_pb2 as _capabilities_pb2
from . import device_event_pb2 as _device_event_pb2
from . import performance_pb2 as _performance_pb2
from . import selector_pb2 as _selector_pb2
from google.protobuf.internal import containers as _containers
from google.protobuf.internal import enum_type_wrapper as _enum_type_wrapper
from google.protobuf import descriptor as _descriptor
from google.protobuf import message as _message
from collections.abc import Iterable as _Iterable, Mapping as _Mapping
from typing import ClassVar as _ClassVar, Optional as _Optional, Union as _Union

DESCRIPTOR: _descriptor.FileDescriptor

class DeviceState(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    DEVICE_STATE_UNSPECIFIED: _ClassVar[DeviceState]
    DEVICE_FREE: _ClassVar[DeviceState]
    DEVICE_LEASED: _ClassVar[DeviceState]
    DEVICE_QUARANTINED: _ClassVar[DeviceState]
    DEVICE_OFFLINE: _ClassVar[DeviceState]
    DEVICE_UNAUTHORIZED: _ClassVar[DeviceState]

class DriverStartPolicy(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    DRIVER_START_POLICY_UNSPECIFIED: _ClassVar[DriverStartPolicy]
    DRIVER_START_AUTO: _ClassVar[DriverStartPolicy]
    DRIVER_START_COLD: _ClassVar[DriverStartPolicy]

class ImageFormat(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    IMAGE_FORMAT_UNSPECIFIED: _ClassVar[ImageFormat]
    IMAGE_FORMAT_PNG: _ClassVar[ImageFormat]
    IMAGE_FORMAT_JPEG: _ClassVar[ImageFormat]

class AudioSource(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    AUDIO_SOURCE_UNSPECIFIED: _ClassVar[AudioSource]
    AUDIO_SOURCE_AUTO: _ClassVar[AudioSource]
    AUDIO_SOURCE_OUTPUT: _ClassVar[AudioSource]
    AUDIO_SOURCE_PLAYBACK: _ClassVar[AudioSource]
    AUDIO_SOURCE_MIC: _ClassVar[AudioSource]

class SelectorKind(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    SELECTOR_KIND_UNSPECIFIED: _ClassVar[SelectorKind]
    SELECTOR_KIND_PLAIN: _ClassVar[SelectorKind]
    SELECTOR_KIND_COMBINED: _ClassVar[SelectorKind]
    SELECTOR_KIND_ANCESTOR: _ClassVar[SelectorKind]
    SELECTOR_KIND_BY_INDEX: _ClassVar[SelectorKind]

class NodeChange(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    NODE_CHANGE_UNSPECIFIED: _ClassVar[NodeChange]
    NODE_ADDED: _ClassVar[NodeChange]
    NODE_UNCHANGED: _ClassVar[NodeChange]
    NODE_REMOVED: _ClassVar[NodeChange]

class WindowKind(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    WINDOW_KIND_UNSPECIFIED: _ClassVar[WindowKind]
    WINDOW_KIND_APPLICATION: _ClassVar[WindowKind]
    WINDOW_KIND_INPUT_METHOD: _ClassVar[WindowKind]
    WINDOW_KIND_SYSTEM: _ClassVar[WindowKind]
    WINDOW_KIND_ACCESSIBILITY_OVERLAY: _ClassVar[WindowKind]
    WINDOW_KIND_SPLIT_SCREEN_DIVIDER: _ClassVar[WindowKind]
    WINDOW_KIND_MAGNIFICATION_OVERLAY: _ClassVar[WindowKind]
    WINDOW_KIND_STATUS_BAR: _ClassVar[WindowKind]
    WINDOW_KIND_NAVIGATION_BAR: _ClassVar[WindowKind]

class WifiSecurity(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    WIFI_SECURITY_UNSPECIFIED: _ClassVar[WifiSecurity]
    WIFI_SECURITY_OPEN: _ClassVar[WifiSecurity]
    WIFI_SECURITY_OWE: _ClassVar[WifiSecurity]
    WIFI_SECURITY_WEP: _ClassVar[WifiSecurity]
    WIFI_SECURITY_WPA2_PERSONAL: _ClassVar[WifiSecurity]
    WIFI_SECURITY_WPA3_PERSONAL: _ClassVar[WifiSecurity]
    WIFI_SECURITY_ENTERPRISE: _ClassVar[WifiSecurity]
    WIFI_SECURITY_OTHER: _ClassVar[WifiSecurity]

class MicrophonePreset(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    MICROPHONE_PRESET_UNSPECIFIED: _ClassVar[MicrophonePreset]
    MICROPHONE_PRESET_MIC: _ClassVar[MicrophonePreset]
    MICROPHONE_PRESET_CAMCORDER: _ClassVar[MicrophonePreset]
    MICROPHONE_PRESET_VOICE_RECOGNITION: _ClassVar[MicrophonePreset]
    MICROPHONE_PRESET_VOICE_COMMUNICATION: _ClassVar[MicrophonePreset]

class MicrophoneState(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    MICROPHONE_STATE_UNSPECIFIED: _ClassVar[MicrophoneState]
    MICROPHONE_STATE_IDLE: _ClassVar[MicrophoneState]
    MICROPHONE_STATE_PLAYING: _ClassVar[MicrophoneState]
    MICROPHONE_STATE_FINISHED: _ClassVar[MicrophoneState]
    MICROPHONE_STATE_STOPPED: _ClassVar[MicrophoneState]
    MICROPHONE_STATE_FAILED: _ClassVar[MicrophoneState]

class EmulatorPosterSlot(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    EMULATOR_POSTER_SLOT_UNSPECIFIED: _ClassVar[EmulatorPosterSlot]
    EMULATOR_POSTER_SLOT_WALL: _ClassVar[EmulatorPosterSlot]
    EMULATOR_POSTER_SLOT_TABLE: _ClassVar[EmulatorPosterSlot]

class EmulatorActionKind(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    EMULATOR_ACTION_KIND_UNSPECIFIED: _ClassVar[EmulatorActionKind]
    EMULATOR_ACTION_KIND_FOLD: _ClassVar[EmulatorActionKind]
    EMULATOR_ACTION_KIND_UNFOLD: _ClassVar[EmulatorActionKind]
    EMULATOR_ACTION_KIND_SENSOR_GET: _ClassVar[EmulatorActionKind]
    EMULATOR_ACTION_KIND_SENSOR_SET: _ClassVar[EmulatorActionKind]
    EMULATOR_ACTION_KIND_BATTERY_GET: _ClassVar[EmulatorActionKind]
    EMULATOR_ACTION_KIND_BATTERY_CAPACITY: _ClassVar[EmulatorActionKind]
    EMULATOR_ACTION_KIND_BATTERY_AC: _ClassVar[EmulatorActionKind]
    EMULATOR_ACTION_KIND_FINGER_TOUCH: _ClassVar[EmulatorActionKind]
    EMULATOR_ACTION_KIND_FINGER_REMOVE: _ClassVar[EmulatorActionKind]
    EMULATOR_ACTION_KIND_CALL_INCOMING: _ClassVar[EmulatorActionKind]
    EMULATOR_ACTION_KIND_CALL_ACCEPT: _ClassVar[EmulatorActionKind]
    EMULATOR_ACTION_KIND_CALL_CANCEL: _ClassVar[EmulatorActionKind]
    EMULATOR_ACTION_KIND_CALL_LIST: _ClassVar[EmulatorActionKind]
    EMULATOR_ACTION_KIND_SMS_INCOMING: _ClassVar[EmulatorActionKind]
    EMULATOR_ACTION_KIND_POSTURE: _ClassVar[EmulatorActionKind]
    EMULATOR_ACTION_KIND_SENSOR_LIST: _ClassVar[EmulatorActionKind]
    EMULATOR_ACTION_KIND_CALL_HOLD: _ClassVar[EmulatorActionKind]
    EMULATOR_ACTION_KIND_CALL_BUSY: _ClassVar[EmulatorActionKind]
DEVICE_STATE_UNSPECIFIED: DeviceState
DEVICE_FREE: DeviceState
DEVICE_LEASED: DeviceState
DEVICE_QUARANTINED: DeviceState
DEVICE_OFFLINE: DeviceState
DEVICE_UNAUTHORIZED: DeviceState
DRIVER_START_POLICY_UNSPECIFIED: DriverStartPolicy
DRIVER_START_AUTO: DriverStartPolicy
DRIVER_START_COLD: DriverStartPolicy
IMAGE_FORMAT_UNSPECIFIED: ImageFormat
IMAGE_FORMAT_PNG: ImageFormat
IMAGE_FORMAT_JPEG: ImageFormat
AUDIO_SOURCE_UNSPECIFIED: AudioSource
AUDIO_SOURCE_AUTO: AudioSource
AUDIO_SOURCE_OUTPUT: AudioSource
AUDIO_SOURCE_PLAYBACK: AudioSource
AUDIO_SOURCE_MIC: AudioSource
SELECTOR_KIND_UNSPECIFIED: SelectorKind
SELECTOR_KIND_PLAIN: SelectorKind
SELECTOR_KIND_COMBINED: SelectorKind
SELECTOR_KIND_ANCESTOR: SelectorKind
SELECTOR_KIND_BY_INDEX: SelectorKind
NODE_CHANGE_UNSPECIFIED: NodeChange
NODE_ADDED: NodeChange
NODE_UNCHANGED: NodeChange
NODE_REMOVED: NodeChange
WINDOW_KIND_UNSPECIFIED: WindowKind
WINDOW_KIND_APPLICATION: WindowKind
WINDOW_KIND_INPUT_METHOD: WindowKind
WINDOW_KIND_SYSTEM: WindowKind
WINDOW_KIND_ACCESSIBILITY_OVERLAY: WindowKind
WINDOW_KIND_SPLIT_SCREEN_DIVIDER: WindowKind
WINDOW_KIND_MAGNIFICATION_OVERLAY: WindowKind
WINDOW_KIND_STATUS_BAR: WindowKind
WINDOW_KIND_NAVIGATION_BAR: WindowKind
WIFI_SECURITY_UNSPECIFIED: WifiSecurity
WIFI_SECURITY_OPEN: WifiSecurity
WIFI_SECURITY_OWE: WifiSecurity
WIFI_SECURITY_WEP: WifiSecurity
WIFI_SECURITY_WPA2_PERSONAL: WifiSecurity
WIFI_SECURITY_WPA3_PERSONAL: WifiSecurity
WIFI_SECURITY_ENTERPRISE: WifiSecurity
WIFI_SECURITY_OTHER: WifiSecurity
MICROPHONE_PRESET_UNSPECIFIED: MicrophonePreset
MICROPHONE_PRESET_MIC: MicrophonePreset
MICROPHONE_PRESET_CAMCORDER: MicrophonePreset
MICROPHONE_PRESET_VOICE_RECOGNITION: MicrophonePreset
MICROPHONE_PRESET_VOICE_COMMUNICATION: MicrophonePreset
MICROPHONE_STATE_UNSPECIFIED: MicrophoneState
MICROPHONE_STATE_IDLE: MicrophoneState
MICROPHONE_STATE_PLAYING: MicrophoneState
MICROPHONE_STATE_FINISHED: MicrophoneState
MICROPHONE_STATE_STOPPED: MicrophoneState
MICROPHONE_STATE_FAILED: MicrophoneState
EMULATOR_POSTER_SLOT_UNSPECIFIED: EmulatorPosterSlot
EMULATOR_POSTER_SLOT_WALL: EmulatorPosterSlot
EMULATOR_POSTER_SLOT_TABLE: EmulatorPosterSlot
EMULATOR_ACTION_KIND_UNSPECIFIED: EmulatorActionKind
EMULATOR_ACTION_KIND_FOLD: EmulatorActionKind
EMULATOR_ACTION_KIND_UNFOLD: EmulatorActionKind
EMULATOR_ACTION_KIND_SENSOR_GET: EmulatorActionKind
EMULATOR_ACTION_KIND_SENSOR_SET: EmulatorActionKind
EMULATOR_ACTION_KIND_BATTERY_GET: EmulatorActionKind
EMULATOR_ACTION_KIND_BATTERY_CAPACITY: EmulatorActionKind
EMULATOR_ACTION_KIND_BATTERY_AC: EmulatorActionKind
EMULATOR_ACTION_KIND_FINGER_TOUCH: EmulatorActionKind
EMULATOR_ACTION_KIND_FINGER_REMOVE: EmulatorActionKind
EMULATOR_ACTION_KIND_CALL_INCOMING: EmulatorActionKind
EMULATOR_ACTION_KIND_CALL_ACCEPT: EmulatorActionKind
EMULATOR_ACTION_KIND_CALL_CANCEL: EmulatorActionKind
EMULATOR_ACTION_KIND_CALL_LIST: EmulatorActionKind
EMULATOR_ACTION_KIND_SMS_INCOMING: EmulatorActionKind
EMULATOR_ACTION_KIND_POSTURE: EmulatorActionKind
EMULATOR_ACTION_KIND_SENSOR_LIST: EmulatorActionKind
EMULATOR_ACTION_KIND_CALL_HOLD: EmulatorActionKind
EMULATOR_ACTION_KIND_CALL_BUSY: EmulatorActionKind

class DeviceEntry(_message.Message):
    __slots__ = ("serial", "state", "client_connection_id", "quarantine_reason", "properties", "retry_on_attach", "under_inspection")
    SERIAL_FIELD_NUMBER: _ClassVar[int]
    STATE_FIELD_NUMBER: _ClassVar[int]
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    QUARANTINE_REASON_FIELD_NUMBER: _ClassVar[int]
    PROPERTIES_FIELD_NUMBER: _ClassVar[int]
    RETRY_ON_ATTACH_FIELD_NUMBER: _ClassVar[int]
    UNDER_INSPECTION_FIELD_NUMBER: _ClassVar[int]
    serial: str
    state: DeviceState
    client_connection_id: str
    quarantine_reason: str
    properties: DeviceProperties
    retry_on_attach: bool
    under_inspection: bool
    def __init__(self, serial: _Optional[str] = ..., state: _Optional[_Union[DeviceState, str]] = ..., client_connection_id: _Optional[str] = ..., quarantine_reason: _Optional[str] = ..., properties: _Optional[_Union[DeviceProperties, _Mapping]] = ..., retry_on_attach: _Optional[bool] = ..., under_inspection: _Optional[bool] = ...) -> None: ...

class DeviceProperties(_message.Message):
    __slots__ = ("api_level", "manufacturer", "model", "emulator")
    API_LEVEL_FIELD_NUMBER: _ClassVar[int]
    MANUFACTURER_FIELD_NUMBER: _ClassVar[int]
    MODEL_FIELD_NUMBER: _ClassVar[int]
    EMULATOR_FIELD_NUMBER: _ClassVar[int]
    api_level: int
    manufacturer: str
    model: str
    emulator: bool
    def __init__(self, api_level: _Optional[int] = ..., manufacturer: _Optional[str] = ..., model: _Optional[str] = ..., emulator: _Optional[bool] = ...) -> None: ...

class ListDevicesRequest(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class UnquarantineRequest(_message.Message):
    __slots__ = ("serial",)
    SERIAL_FIELD_NUMBER: _ClassVar[int]
    serial: str
    def __init__(self, serial: _Optional[str] = ...) -> None: ...

class UnquarantineResponse(_message.Message):
    __slots__ = ("was_quarantined", "quarantine_reason", "cleaned", "remaining")
    WAS_QUARANTINED_FIELD_NUMBER: _ClassVar[int]
    QUARANTINE_REASON_FIELD_NUMBER: _ClassVar[int]
    CLEANED_FIELD_NUMBER: _ClassVar[int]
    REMAINING_FIELD_NUMBER: _ClassVar[int]
    was_quarantined: bool
    quarantine_reason: str
    cleaned: _containers.RepeatedScalarFieldContainer[str]
    remaining: _containers.RepeatedScalarFieldContainer[str]
    def __init__(self, was_quarantined: _Optional[bool] = ..., quarantine_reason: _Optional[str] = ..., cleaned: _Optional[_Iterable[str]] = ..., remaining: _Optional[_Iterable[str]] = ...) -> None: ...

class ListDevicesResponse(_message.Message):
    __slots__ = ("devices",)
    DEVICES_FIELD_NUMBER: _ClassVar[int]
    devices: _containers.RepeatedCompositeFieldContainer[DeviceEntry]
    def __init__(self, devices: _Optional[_Iterable[_Union[DeviceEntry, _Mapping]]] = ...) -> None: ...

class AttachRequest(_message.Message):
    __slots__ = ("client_connection_id", "serial", "skip_driver_install", "default_timeout_ms", "lease_timeout_ms", "inspect_quarantined", "capture_logs", "driver_start", "evidence", "learn", "alternative_serials")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    SERIAL_FIELD_NUMBER: _ClassVar[int]
    SKIP_DRIVER_INSTALL_FIELD_NUMBER: _ClassVar[int]
    DEFAULT_TIMEOUT_MS_FIELD_NUMBER: _ClassVar[int]
    LEASE_TIMEOUT_MS_FIELD_NUMBER: _ClassVar[int]
    INSPECT_QUARANTINED_FIELD_NUMBER: _ClassVar[int]
    CAPTURE_LOGS_FIELD_NUMBER: _ClassVar[int]
    DRIVER_START_FIELD_NUMBER: _ClassVar[int]
    EVIDENCE_FIELD_NUMBER: _ClassVar[int]
    LEARN_FIELD_NUMBER: _ClassVar[int]
    ALTERNATIVE_SERIALS_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    serial: str
    skip_driver_install: bool
    default_timeout_ms: int
    lease_timeout_ms: int
    inspect_quarantined: bool
    capture_logs: bool
    driver_start: DriverStartPolicy
    evidence: _command_pb2.EvidencePolicy
    learn: bool
    alternative_serials: _containers.RepeatedScalarFieldContainer[str]
    def __init__(self, client_connection_id: _Optional[str] = ..., serial: _Optional[str] = ..., skip_driver_install: _Optional[bool] = ..., default_timeout_ms: _Optional[int] = ..., lease_timeout_ms: _Optional[int] = ..., inspect_quarantined: _Optional[bool] = ..., capture_logs: _Optional[bool] = ..., driver_start: _Optional[_Union[DriverStartPolicy, str]] = ..., evidence: _Optional[_Union[_command_pb2.EvidencePolicy, _Mapping]] = ..., learn: _Optional[bool] = ..., alternative_serials: _Optional[_Iterable[str]] = ...) -> None: ...

class AttachResponse(_message.Message):
    __slots__ = ("attached_device_id", "serial", "generation", "device_info", "quarantine_reason", "driver_reused", "learned_packages")
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    SERIAL_FIELD_NUMBER: _ClassVar[int]
    GENERATION_FIELD_NUMBER: _ClassVar[int]
    DEVICE_INFO_FIELD_NUMBER: _ClassVar[int]
    QUARANTINE_REASON_FIELD_NUMBER: _ClassVar[int]
    DRIVER_REUSED_FIELD_NUMBER: _ClassVar[int]
    LEARNED_PACKAGES_FIELD_NUMBER: _ClassVar[int]
    attached_device_id: str
    serial: str
    generation: int
    device_info: _command_pb2.DeviceInfo
    quarantine_reason: str
    driver_reused: bool
    learned_packages: _containers.RepeatedScalarFieldContainer[str]
    def __init__(self, attached_device_id: _Optional[str] = ..., serial: _Optional[str] = ..., generation: _Optional[int] = ..., device_info: _Optional[_Union[_command_pb2.DeviceInfo, _Mapping]] = ..., quarantine_reason: _Optional[str] = ..., driver_reused: _Optional[bool] = ..., learned_packages: _Optional[_Iterable[str]] = ...) -> None: ...

class DetachRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ...) -> None: ...

class DetachResponse(_message.Message):
    __slots__ = ("clean", "detail")
    CLEAN_FIELD_NUMBER: _ClassVar[int]
    DETAIL_FIELD_NUMBER: _ClassVar[int]
    clean: bool
    detail: str
    def __init__(self, clean: _Optional[bool] = ..., detail: _Optional[str] = ...) -> None: ...

class ExecuteRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "command", "evidence")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    COMMAND_FIELD_NUMBER: _ClassVar[int]
    EVIDENCE_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    command: _command_pb2.Command
    evidence: _command_pb2.EvidencePolicy
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., command: _Optional[_Union[_command_pb2.Command, _Mapping]] = ..., evidence: _Optional[_Union[_command_pb2.EvidencePolicy, _Mapping]] = ...) -> None: ...

class ExecuteResponse(_message.Message):
    __slots__ = ("result",)
    RESULT_FIELD_NUMBER: _ClassVar[int]
    result: _command_pb2.CommandResult
    def __init__(self, result: _Optional[_Union[_command_pb2.CommandResult, _Mapping]] = ...) -> None: ...

class ScreenshotRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "timeout_ms", "element", "include_snapshot", "format")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    TIMEOUT_MS_FIELD_NUMBER: _ClassVar[int]
    ELEMENT_FIELD_NUMBER: _ClassVar[int]
    INCLUDE_SNAPSHOT_FIELD_NUMBER: _ClassVar[int]
    FORMAT_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    timeout_ms: int
    element: _selector_pb2.Selector
    include_snapshot: bool
    format: ImageFormat
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., timeout_ms: _Optional[int] = ..., element: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ..., include_snapshot: _Optional[bool] = ..., format: _Optional[_Union[ImageFormat, str]] = ...) -> None: ...

class ScreenshotResponse(_message.Message):
    __slots__ = ("image", "sha256", "width", "height", "geometry", "snapshot", "format")
    IMAGE_FIELD_NUMBER: _ClassVar[int]
    SHA256_FIELD_NUMBER: _ClassVar[int]
    WIDTH_FIELD_NUMBER: _ClassVar[int]
    HEIGHT_FIELD_NUMBER: _ClassVar[int]
    GEOMETRY_FIELD_NUMBER: _ClassVar[int]
    SNAPSHOT_FIELD_NUMBER: _ClassVar[int]
    FORMAT_FIELD_NUMBER: _ClassVar[int]
    image: bytes
    sha256: str
    width: int
    height: int
    geometry: ScreenshotGeometry
    snapshot: ScreenSnapshotResponse
    format: ImageFormat
    def __init__(self, image: _Optional[bytes] = ..., sha256: _Optional[str] = ..., width: _Optional[int] = ..., height: _Optional[int] = ..., geometry: _Optional[_Union[ScreenshotGeometry, _Mapping]] = ..., snapshot: _Optional[_Union[ScreenSnapshotResponse, _Mapping]] = ..., format: _Optional[_Union[ImageFormat, str]] = ...) -> None: ...

class ScreenshotGeometry(_message.Message):
    __slots__ = ("display_width", "display_height", "rotation", "region", "target_bounds")
    DISPLAY_WIDTH_FIELD_NUMBER: _ClassVar[int]
    DISPLAY_HEIGHT_FIELD_NUMBER: _ClassVar[int]
    ROTATION_FIELD_NUMBER: _ClassVar[int]
    REGION_FIELD_NUMBER: _ClassVar[int]
    TARGET_BOUNDS_FIELD_NUMBER: _ClassVar[int]
    display_width: int
    display_height: int
    rotation: int
    region: _command_pb2.Bounds
    target_bounds: _command_pb2.Bounds
    def __init__(self, display_width: _Optional[int] = ..., display_height: _Optional[int] = ..., rotation: _Optional[int] = ..., region: _Optional[_Union[_command_pb2.Bounds, _Mapping]] = ..., target_bounds: _Optional[_Union[_command_pb2.Bounds, _Mapping]] = ...) -> None: ...

class AudioLevel(_message.Message):
    __slots__ = ("peak_dbfs", "rms_dbfs")
    PEAK_DBFS_FIELD_NUMBER: _ClassVar[int]
    RMS_DBFS_FIELD_NUMBER: _ClassVar[int]
    peak_dbfs: float
    rms_dbfs: float
    def __init__(self, peak_dbfs: _Optional[float] = ..., rms_dbfs: _Optional[float] = ...) -> None: ...

class StartRecordingRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "video", "audio_source", "max_duration_ms", "max_size", "name")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    VIDEO_FIELD_NUMBER: _ClassVar[int]
    AUDIO_SOURCE_FIELD_NUMBER: _ClassVar[int]
    MAX_DURATION_MS_FIELD_NUMBER: _ClassVar[int]
    MAX_SIZE_FIELD_NUMBER: _ClassVar[int]
    NAME_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    video: bool
    audio_source: AudioSource
    max_duration_ms: int
    max_size: int
    name: str
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., video: _Optional[bool] = ..., audio_source: _Optional[_Union[AudioSource, str]] = ..., max_duration_ms: _Optional[int] = ..., max_size: _Optional[int] = ..., name: _Optional[str] = ...) -> None: ...

class StartRecordingResponse(_message.Message):
    __slots__ = ("audio_source",)
    AUDIO_SOURCE_FIELD_NUMBER: _ClassVar[int]
    audio_source: AudioSource
    def __init__(self, audio_source: _Optional[_Union[AudioSource, str]] = ...) -> None: ...

class RecordingAnchor(_message.Message):
    __slots__ = ("host_monotonic_ns", "video_time_us")
    HOST_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    VIDEO_TIME_US_FIELD_NUMBER: _ClassVar[int]
    host_monotonic_ns: int
    video_time_us: int
    def __init__(self, host_monotonic_ns: _Optional[int] = ..., video_time_us: _Optional[int] = ...) -> None: ...

class RecordingTimeline(_message.Message):
    __slots__ = ("clock_id", "attached_device_id", "started_monotonic_ns", "finished_monotonic_ns", "video_anchors", "video_interruptions", "audio_interruptions")
    CLOCK_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    STARTED_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    FINISHED_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    VIDEO_ANCHORS_FIELD_NUMBER: _ClassVar[int]
    VIDEO_INTERRUPTIONS_FIELD_NUMBER: _ClassVar[int]
    AUDIO_INTERRUPTIONS_FIELD_NUMBER: _ClassVar[int]
    clock_id: str
    attached_device_id: str
    started_monotonic_ns: int
    finished_monotonic_ns: int
    video_anchors: _containers.RepeatedCompositeFieldContainer[RecordingAnchor]
    video_interruptions: int
    audio_interruptions: int
    def __init__(self, clock_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., started_monotonic_ns: _Optional[int] = ..., finished_monotonic_ns: _Optional[int] = ..., video_anchors: _Optional[_Iterable[_Union[RecordingAnchor, _Mapping]]] = ..., video_interruptions: _Optional[int] = ..., audio_interruptions: _Optional[int] = ...) -> None: ...

class RecordingResult(_message.Message):
    __slots__ = ("format", "sha256", "timeline", "audio_level")
    FORMAT_FIELD_NUMBER: _ClassVar[int]
    SHA256_FIELD_NUMBER: _ClassVar[int]
    TIMELINE_FIELD_NUMBER: _ClassVar[int]
    AUDIO_LEVEL_FIELD_NUMBER: _ClassVar[int]
    format: str
    sha256: str
    timeline: RecordingTimeline
    audio_level: AudioLevel
    def __init__(self, format: _Optional[str] = ..., sha256: _Optional[str] = ..., timeline: _Optional[_Union[RecordingTimeline, _Mapping]] = ..., audio_level: _Optional[_Union[AudioLevel, _Mapping]] = ...) -> None: ...

class StopRecordingRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "name")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    NAME_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    name: str
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., name: _Optional[str] = ...) -> None: ...

class StopRecordingResponse(_message.Message):
    __slots__ = ("chunk", "result")
    CHUNK_FIELD_NUMBER: _ClassVar[int]
    RESULT_FIELD_NUMBER: _ClassVar[int]
    chunk: bytes
    result: RecordingResult
    def __init__(self, chunk: _Optional[bytes] = ..., result: _Optional[_Union[RecordingResult, _Mapping]] = ...) -> None: ...

class PcmFormat(_message.Message):
    __slots__ = ("sample_rate", "channels")
    SAMPLE_RATE_FIELD_NUMBER: _ClassVar[int]
    CHANNELS_FIELD_NUMBER: _ClassVar[int]
    sample_rate: int
    channels: int
    def __init__(self, sample_rate: _Optional[int] = ..., channels: _Optional[int] = ...) -> None: ...

class ListenAudioRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "source", "pcm", "max_duration_ms")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    SOURCE_FIELD_NUMBER: _ClassVar[int]
    PCM_FIELD_NUMBER: _ClassVar[int]
    MAX_DURATION_MS_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    source: AudioSource
    pcm: PcmFormat
    max_duration_ms: int
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., source: _Optional[_Union[AudioSource, str]] = ..., pcm: _Optional[_Union[PcmFormat, _Mapping]] = ..., max_duration_ms: _Optional[int] = ...) -> None: ...

class AudioStreamHeader(_message.Message):
    __slots__ = ("stream_id", "clock_id", "source", "opus_head", "sample_rate", "channels", "started_monotonic_ns")
    STREAM_ID_FIELD_NUMBER: _ClassVar[int]
    CLOCK_ID_FIELD_NUMBER: _ClassVar[int]
    SOURCE_FIELD_NUMBER: _ClassVar[int]
    OPUS_HEAD_FIELD_NUMBER: _ClassVar[int]
    SAMPLE_RATE_FIELD_NUMBER: _ClassVar[int]
    CHANNELS_FIELD_NUMBER: _ClassVar[int]
    STARTED_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    stream_id: str
    clock_id: str
    source: AudioSource
    opus_head: bytes
    sample_rate: int
    channels: int
    started_monotonic_ns: int
    def __init__(self, stream_id: _Optional[str] = ..., clock_id: _Optional[str] = ..., source: _Optional[_Union[AudioSource, str]] = ..., opus_head: _Optional[bytes] = ..., sample_rate: _Optional[int] = ..., channels: _Optional[int] = ..., started_monotonic_ns: _Optional[int] = ...) -> None: ...

class AudioStreamPacket(_message.Message):
    __slots__ = ("seq", "pts_us", "data", "duration_us", "received_monotonic_ns", "received_epoch_ms", "dropped_before")
    SEQ_FIELD_NUMBER: _ClassVar[int]
    PTS_US_FIELD_NUMBER: _ClassVar[int]
    DATA_FIELD_NUMBER: _ClassVar[int]
    DURATION_US_FIELD_NUMBER: _ClassVar[int]
    RECEIVED_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    RECEIVED_EPOCH_MS_FIELD_NUMBER: _ClassVar[int]
    DROPPED_BEFORE_FIELD_NUMBER: _ClassVar[int]
    seq: int
    pts_us: int
    data: bytes
    duration_us: int
    received_monotonic_ns: int
    received_epoch_ms: int
    dropped_before: int
    def __init__(self, seq: _Optional[int] = ..., pts_us: _Optional[int] = ..., data: _Optional[bytes] = ..., duration_us: _Optional[int] = ..., received_monotonic_ns: _Optional[int] = ..., received_epoch_ms: _Optional[int] = ..., dropped_before: _Optional[int] = ...) -> None: ...

class ListenAudioResponse(_message.Message):
    __slots__ = ("header", "packet")
    HEADER_FIELD_NUMBER: _ClassVar[int]
    PACKET_FIELD_NUMBER: _ClassVar[int]
    header: AudioStreamHeader
    packet: AudioStreamPacket
    def __init__(self, header: _Optional[_Union[AudioStreamHeader, _Mapping]] = ..., packet: _Optional[_Union[AudioStreamPacket, _Mapping]] = ...) -> None: ...

class DriverLogRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ...) -> None: ...

class DriverLogResponse(_message.Message):
    __slots__ = ("lines",)
    LINES_FIELD_NUMBER: _ClassVar[int]
    lines: _containers.RepeatedScalarFieldContainer[str]
    def __init__(self, lines: _Optional[_Iterable[str]] = ...) -> None: ...

class ListAppDeathsRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "after_sequence", "package_name", "sequence_only", "settle_ms", "wait_ms")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    AFTER_SEQUENCE_FIELD_NUMBER: _ClassVar[int]
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    SEQUENCE_ONLY_FIELD_NUMBER: _ClassVar[int]
    SETTLE_MS_FIELD_NUMBER: _ClassVar[int]
    WAIT_MS_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    after_sequence: int
    package_name: str
    sequence_only: bool
    settle_ms: int
    wait_ms: int
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., after_sequence: _Optional[int] = ..., package_name: _Optional[str] = ..., sequence_only: _Optional[bool] = ..., settle_ms: _Optional[int] = ..., wait_ms: _Optional[int] = ...) -> None: ...

class AcknowledgeAppDeathsRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "sequences")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    SEQUENCES_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    sequences: _containers.RepeatedScalarFieldContainer[int]
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., sequences: _Optional[_Iterable[int]] = ...) -> None: ...

class AcknowledgeAppDeathsResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class ListAppDeathsResponse(_message.Message):
    __slots__ = ("deaths", "last_sequence")
    DEATHS_FIELD_NUMBER: _ClassVar[int]
    LAST_SEQUENCE_FIELD_NUMBER: _ClassVar[int]
    deaths: _containers.RepeatedCompositeFieldContainer[_command_pb2.AppDeath]
    last_sequence: int
    def __init__(self, deaths: _Optional[_Iterable[_Union[_command_pb2.AppDeath, _Mapping]]] = ..., last_sequence: _Optional[int] = ...) -> None: ...

class DeviceLogsRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ...) -> None: ...

class DeviceLogsResponse(_message.Message):
    __slots__ = ("logcat", "logcat_truncated", "crashes", "activities", "windows")
    LOGCAT_FIELD_NUMBER: _ClassVar[int]
    LOGCAT_TRUNCATED_FIELD_NUMBER: _ClassVar[int]
    CRASHES_FIELD_NUMBER: _ClassVar[int]
    ACTIVITIES_FIELD_NUMBER: _ClassVar[int]
    WINDOWS_FIELD_NUMBER: _ClassVar[int]
    logcat: str
    logcat_truncated: bool
    crashes: str
    activities: str
    windows: str
    def __init__(self, logcat: _Optional[str] = ..., logcat_truncated: _Optional[bool] = ..., crashes: _Optional[str] = ..., activities: _Optional[str] = ..., windows: _Optional[str] = ...) -> None: ...

class ScreenSnapshotRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "timeout_ms", "selector_candidates", "responsive_ui", "peek")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    TIMEOUT_MS_FIELD_NUMBER: _ClassVar[int]
    SELECTOR_CANDIDATES_FIELD_NUMBER: _ClassVar[int]
    RESPONSIVE_UI_FIELD_NUMBER: _ClassVar[int]
    PEEK_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    timeout_ms: int
    selector_candidates: bool
    responsive_ui: bool
    peek: bool
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., timeout_ms: _Optional[int] = ..., selector_candidates: _Optional[bool] = ..., responsive_ui: _Optional[bool] = ..., peek: _Optional[bool] = ...) -> None: ...

class SelectorCandidate(_message.Message):
    __slots__ = ("selector", "kind")
    SELECTOR_FIELD_NUMBER: _ClassVar[int]
    KIND_FIELD_NUMBER: _ClassVar[int]
    selector: _selector_pb2.Selector
    kind: SelectorKind
    def __init__(self, selector: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ..., kind: _Optional[_Union[SelectorKind, str]] = ...) -> None: ...

class ScreenNode(_message.Message):
    __slots__ = ("ref", "depth", "window_package", "class_name", "resource_name", "text", "content_description", "hint", "bounds", "flags", "password", "interactive", "selector", "by_index", "change", "candidates", "showing_hint", "content_invalid", "error", "window_index", "window_kind", "actions", "custom_actions", "full_bounds", "web")
    REF_FIELD_NUMBER: _ClassVar[int]
    DEPTH_FIELD_NUMBER: _ClassVar[int]
    WINDOW_PACKAGE_FIELD_NUMBER: _ClassVar[int]
    CLASS_NAME_FIELD_NUMBER: _ClassVar[int]
    RESOURCE_NAME_FIELD_NUMBER: _ClassVar[int]
    TEXT_FIELD_NUMBER: _ClassVar[int]
    CONTENT_DESCRIPTION_FIELD_NUMBER: _ClassVar[int]
    HINT_FIELD_NUMBER: _ClassVar[int]
    BOUNDS_FIELD_NUMBER: _ClassVar[int]
    FLAGS_FIELD_NUMBER: _ClassVar[int]
    PASSWORD_FIELD_NUMBER: _ClassVar[int]
    INTERACTIVE_FIELD_NUMBER: _ClassVar[int]
    SELECTOR_FIELD_NUMBER: _ClassVar[int]
    BY_INDEX_FIELD_NUMBER: _ClassVar[int]
    CHANGE_FIELD_NUMBER: _ClassVar[int]
    CANDIDATES_FIELD_NUMBER: _ClassVar[int]
    SHOWING_HINT_FIELD_NUMBER: _ClassVar[int]
    CONTENT_INVALID_FIELD_NUMBER: _ClassVar[int]
    ERROR_FIELD_NUMBER: _ClassVar[int]
    WINDOW_INDEX_FIELD_NUMBER: _ClassVar[int]
    WINDOW_KIND_FIELD_NUMBER: _ClassVar[int]
    ACTIONS_FIELD_NUMBER: _ClassVar[int]
    CUSTOM_ACTIONS_FIELD_NUMBER: _ClassVar[int]
    FULL_BOUNDS_FIELD_NUMBER: _ClassVar[int]
    WEB_FIELD_NUMBER: _ClassVar[int]
    ref: str
    depth: int
    window_package: str
    class_name: str
    resource_name: str
    text: str
    content_description: str
    hint: str
    bounds: _command_pb2.Bounds
    flags: _containers.RepeatedScalarFieldContainer[_selector_pb2.NodeFlag]
    password: bool
    interactive: bool
    selector: _selector_pb2.Selector
    by_index: bool
    change: NodeChange
    candidates: _containers.RepeatedCompositeFieldContainer[SelectorCandidate]
    showing_hint: bool
    content_invalid: bool
    error: str
    window_index: int
    window_kind: WindowKind
    actions: _containers.RepeatedScalarFieldContainer[_command_pb2.StandardAction]
    custom_actions: _containers.RepeatedScalarFieldContainer[str]
    full_bounds: _command_pb2.Bounds
    web: bool
    def __init__(self, ref: _Optional[str] = ..., depth: _Optional[int] = ..., window_package: _Optional[str] = ..., class_name: _Optional[str] = ..., resource_name: _Optional[str] = ..., text: _Optional[str] = ..., content_description: _Optional[str] = ..., hint: _Optional[str] = ..., bounds: _Optional[_Union[_command_pb2.Bounds, _Mapping]] = ..., flags: _Optional[_Iterable[_Union[_selector_pb2.NodeFlag, str]]] = ..., password: _Optional[bool] = ..., interactive: _Optional[bool] = ..., selector: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ..., by_index: _Optional[bool] = ..., change: _Optional[_Union[NodeChange, str]] = ..., candidates: _Optional[_Iterable[_Union[SelectorCandidate, _Mapping]]] = ..., showing_hint: _Optional[bool] = ..., content_invalid: _Optional[bool] = ..., error: _Optional[str] = ..., window_index: _Optional[int] = ..., window_kind: _Optional[_Union[WindowKind, str]] = ..., actions: _Optional[_Iterable[_Union[_command_pb2.StandardAction, str]]] = ..., custom_actions: _Optional[_Iterable[str]] = ..., full_bounds: _Optional[_Union[_command_pb2.Bounds, _Mapping]] = ..., web: _Optional[bool] = ...) -> None: ...

class ScreenSnapshotResponse(_message.Message):
    __slots__ = ("snapshot_id", "nodes", "removed", "rotation", "display_width", "display_height", "density_dpi", "front")
    SNAPSHOT_ID_FIELD_NUMBER: _ClassVar[int]
    NODES_FIELD_NUMBER: _ClassVar[int]
    REMOVED_FIELD_NUMBER: _ClassVar[int]
    ROTATION_FIELD_NUMBER: _ClassVar[int]
    DISPLAY_WIDTH_FIELD_NUMBER: _ClassVar[int]
    DISPLAY_HEIGHT_FIELD_NUMBER: _ClassVar[int]
    DENSITY_DPI_FIELD_NUMBER: _ClassVar[int]
    FRONT_FIELD_NUMBER: _ClassVar[int]
    snapshot_id: int
    nodes: _containers.RepeatedCompositeFieldContainer[ScreenNode]
    removed: _containers.RepeatedCompositeFieldContainer[ScreenNode]
    rotation: int
    display_width: int
    display_height: int
    density_dpi: int
    front: FrontWindow
    def __init__(self, snapshot_id: _Optional[int] = ..., nodes: _Optional[_Iterable[_Union[ScreenNode, _Mapping]]] = ..., removed: _Optional[_Iterable[_Union[ScreenNode, _Mapping]]] = ..., rotation: _Optional[int] = ..., display_width: _Optional[int] = ..., display_height: _Optional[int] = ..., density_dpi: _Optional[int] = ..., front: _Optional[_Union[FrontWindow, _Mapping]] = ...) -> None: ...

class FrontWindow(_message.Message):
    __slots__ = ("package_name", "popup", "title", "text", "moving")
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    POPUP_FIELD_NUMBER: _ClassVar[int]
    TITLE_FIELD_NUMBER: _ClassVar[int]
    TEXT_FIELD_NUMBER: _ClassVar[int]
    MOVING_FIELD_NUMBER: _ClassVar[int]
    package_name: str
    popup: bool
    title: str
    text: str
    moving: bool
    def __init__(self, package_name: _Optional[str] = ..., popup: _Optional[bool] = ..., title: _Optional[str] = ..., text: _Optional[str] = ..., moving: _Optional[bool] = ...) -> None: ...

class ResolveRefRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "ref")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    REF_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    ref: str
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., ref: _Optional[str] = ...) -> None: ...

class ResolveRefResponse(_message.Message):
    __slots__ = ("selector", "by_index", "snapshot_id")
    SELECTOR_FIELD_NUMBER: _ClassVar[int]
    BY_INDEX_FIELD_NUMBER: _ClassVar[int]
    SNAPSHOT_ID_FIELD_NUMBER: _ClassVar[int]
    selector: _selector_pb2.Selector
    by_index: bool
    snapshot_id: int
    def __init__(self, selector: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ..., by_index: _Optional[bool] = ..., snapshot_id: _Optional[int] = ...) -> None: ...

class SetAnimationsRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "enabled")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    ENABLED_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    enabled: bool
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., enabled: _Optional[bool] = ...) -> None: ...

class SetAnimationsResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class SetDarkModeRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "enabled")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    ENABLED_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    enabled: bool
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., enabled: _Optional[bool] = ...) -> None: ...

class SetDarkModeResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class SetFontScaleRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "scale")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    SCALE_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    scale: float
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., scale: _Optional[float] = ...) -> None: ...

class SetFontScaleResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class SetDensityRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "dpi")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    DPI_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    dpi: int
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., dpi: _Optional[int] = ...) -> None: ...

class SetDensityResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class SetNetworkRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "airplane_mode", "wifi", "mobile_data")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    AIRPLANE_MODE_FIELD_NUMBER: _ClassVar[int]
    WIFI_FIELD_NUMBER: _ClassVar[int]
    MOBILE_DATA_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    airplane_mode: bool
    wifi: bool
    mobile_data: bool
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., airplane_mode: _Optional[bool] = ..., wifi: _Optional[bool] = ..., mobile_data: _Optional[bool] = ...) -> None: ...

class SetNetworkResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class WifiAccessPoint(_message.Message):
    __slots__ = ("ssid", "bssid", "frequency_mhz", "signal_dbm", "age_ms", "security", "capabilities")
    SSID_FIELD_NUMBER: _ClassVar[int]
    BSSID_FIELD_NUMBER: _ClassVar[int]
    FREQUENCY_MHZ_FIELD_NUMBER: _ClassVar[int]
    SIGNAL_DBM_FIELD_NUMBER: _ClassVar[int]
    AGE_MS_FIELD_NUMBER: _ClassVar[int]
    SECURITY_FIELD_NUMBER: _ClassVar[int]
    CAPABILITIES_FIELD_NUMBER: _ClassVar[int]
    ssid: str
    bssid: str
    frequency_mhz: int
    signal_dbm: int
    age_ms: int
    security: _containers.RepeatedScalarFieldContainer[WifiSecurity]
    capabilities: str
    def __init__(self, ssid: _Optional[str] = ..., bssid: _Optional[str] = ..., frequency_mhz: _Optional[int] = ..., signal_dbm: _Optional[int] = ..., age_ms: _Optional[int] = ..., security: _Optional[_Iterable[_Union[WifiSecurity, str]]] = ..., capabilities: _Optional[str] = ...) -> None: ...

class SavedWifiNetwork(_message.Message):
    __slots__ = ("network_id", "ssid", "security")
    NETWORK_ID_FIELD_NUMBER: _ClassVar[int]
    SSID_FIELD_NUMBER: _ClassVar[int]
    SECURITY_FIELD_NUMBER: _ClassVar[int]
    network_id: int
    ssid: str
    security: _containers.RepeatedScalarFieldContainer[WifiSecurity]
    def __init__(self, network_id: _Optional[int] = ..., ssid: _Optional[str] = ..., security: _Optional[_Iterable[_Union[WifiSecurity, str]]] = ...) -> None: ...

class ListWifiAccessPointsRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ...) -> None: ...

class ListWifiAccessPointsResponse(_message.Message):
    __slots__ = ("access_points",)
    ACCESS_POINTS_FIELD_NUMBER: _ClassVar[int]
    access_points: _containers.RepeatedCompositeFieldContainer[WifiAccessPoint]
    def __init__(self, access_points: _Optional[_Iterable[_Union[WifiAccessPoint, _Mapping]]] = ...) -> None: ...

class ListSavedWifiNetworksRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ...) -> None: ...

class ListSavedWifiNetworksResponse(_message.Message):
    __slots__ = ("networks",)
    NETWORKS_FIELD_NUMBER: _ClassVar[int]
    networks: _containers.RepeatedCompositeFieldContainer[SavedWifiNetwork]
    def __init__(self, networks: _Optional[_Iterable[_Union[SavedWifiNetwork, _Mapping]]] = ...) -> None: ...

class ScanWifiRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "wait_timeout_ms")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    WAIT_TIMEOUT_MS_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    wait_timeout_ms: int
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., wait_timeout_ms: _Optional[int] = ...) -> None: ...

class ScanWifiResponse(_message.Message):
    __slots__ = ("access_points",)
    ACCESS_POINTS_FIELD_NUMBER: _ClassVar[int]
    access_points: _containers.RepeatedCompositeFieldContainer[WifiAccessPoint]
    def __init__(self, access_points: _Optional[_Iterable[_Union[WifiAccessPoint, _Mapping]]] = ...) -> None: ...

class ConnectWifiRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "ssid", "security", "password", "verification_timeout_ms")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    SSID_FIELD_NUMBER: _ClassVar[int]
    SECURITY_FIELD_NUMBER: _ClassVar[int]
    PASSWORD_FIELD_NUMBER: _ClassVar[int]
    VERIFICATION_TIMEOUT_MS_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    ssid: str
    security: WifiSecurity
    password: str
    verification_timeout_ms: int
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., ssid: _Optional[str] = ..., security: _Optional[_Union[WifiSecurity, str]] = ..., password: _Optional[str] = ..., verification_timeout_ms: _Optional[int] = ...) -> None: ...

class ConnectWifiResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class SetSystemLocalesRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "locales")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    LOCALES_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    locales: _containers.RepeatedScalarFieldContainer[str]
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., locales: _Optional[_Iterable[str]] = ...) -> None: ...

class SetSystemLocalesResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class SetLocationRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "latitude", "longitude", "accuracy_m", "altitude_m")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    LATITUDE_FIELD_NUMBER: _ClassVar[int]
    LONGITUDE_FIELD_NUMBER: _ClassVar[int]
    ACCURACY_M_FIELD_NUMBER: _ClassVar[int]
    ALTITUDE_M_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    latitude: float
    longitude: float
    accuracy_m: float
    altitude_m: float
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., latitude: _Optional[float] = ..., longitude: _Optional[float] = ..., accuracy_m: _Optional[float] = ..., altitude_m: _Optional[float] = ...) -> None: ...

class SetLocationResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class PushFileHeader(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "device_path", "size_bytes")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    DEVICE_PATH_FIELD_NUMBER: _ClassVar[int]
    SIZE_BYTES_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    device_path: str
    size_bytes: int
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., device_path: _Optional[str] = ..., size_bytes: _Optional[int] = ...) -> None: ...

class PushFileRequest(_message.Message):
    __slots__ = ("header", "chunk")
    HEADER_FIELD_NUMBER: _ClassVar[int]
    CHUNK_FIELD_NUMBER: _ClassVar[int]
    header: PushFileHeader
    chunk: bytes
    def __init__(self, header: _Optional[_Union[PushFileHeader, _Mapping]] = ..., chunk: _Optional[bytes] = ...) -> None: ...

class PushFileResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class PullFileRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "device_path")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    DEVICE_PATH_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    device_path: str
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., device_path: _Optional[str] = ...) -> None: ...

class PullFileResponse(_message.Message):
    __slots__ = ("size_bytes", "chunk")
    SIZE_BYTES_FIELD_NUMBER: _ClassVar[int]
    CHUNK_FIELD_NUMBER: _ClassVar[int]
    size_bytes: int
    chunk: bytes
    def __init__(self, size_bytes: _Optional[int] = ..., chunk: _Optional[bytes] = ...) -> None: ...

class AddMediaHeader(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "file_name", "size_bytes")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    FILE_NAME_FIELD_NUMBER: _ClassVar[int]
    SIZE_BYTES_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    file_name: str
    size_bytes: int
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., file_name: _Optional[str] = ..., size_bytes: _Optional[int] = ...) -> None: ...

class InjectMicrophoneHeader(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "preset")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    PRESET_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    preset: MicrophonePreset
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., preset: _Optional[_Union[MicrophonePreset, str]] = ...) -> None: ...

class InjectMicrophoneRequest(_message.Message):
    __slots__ = ("header", "pcm")
    HEADER_FIELD_NUMBER: _ClassVar[int]
    PCM_FIELD_NUMBER: _ClassVar[int]
    header: InjectMicrophoneHeader
    pcm: bytes
    def __init__(self, header: _Optional[_Union[InjectMicrophoneHeader, _Mapping]] = ..., pcm: _Optional[bytes] = ...) -> None: ...

class InjectMicrophoneResponse(_message.Message):
    __slots__ = ("started", "played", "finished")
    STARTED_FIELD_NUMBER: _ClassVar[int]
    PLAYED_FIELD_NUMBER: _ClassVar[int]
    FINISHED_FIELD_NUMBER: _ClassVar[int]
    started: MicrophoneStarted
    played: MicrophonePlayed
    finished: MicrophonePlayed
    def __init__(self, started: _Optional[_Union[MicrophoneStarted, _Mapping]] = ..., played: _Optional[_Union[MicrophonePlayed, _Mapping]] = ..., finished: _Optional[_Union[MicrophonePlayed, _Mapping]] = ...) -> None: ...

class MicrophoneStarted(_message.Message):
    __slots__ = ("clock_id", "started_monotonic_ns")
    CLOCK_ID_FIELD_NUMBER: _ClassVar[int]
    STARTED_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    clock_id: str
    started_monotonic_ns: int
    def __init__(self, clock_id: _Optional[str] = ..., started_monotonic_ns: _Optional[int] = ...) -> None: ...

class MicrophonePlayed(_message.Message):
    __slots__ = ("frames", "monotonic_ns")
    FRAMES_FIELD_NUMBER: _ClassVar[int]
    MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    frames: int
    monotonic_ns: int
    def __init__(self, frames: _Optional[int] = ..., monotonic_ns: _Optional[int] = ...) -> None: ...

class PlayMicrophoneRequest(_message.Message):
    __slots__ = ("header", "pcm")
    HEADER_FIELD_NUMBER: _ClassVar[int]
    PCM_FIELD_NUMBER: _ClassVar[int]
    header: InjectMicrophoneHeader
    pcm: bytes
    def __init__(self, header: _Optional[_Union[InjectMicrophoneHeader, _Mapping]] = ..., pcm: _Optional[bytes] = ...) -> None: ...

class PlayMicrophoneResponse(_message.Message):
    __slots__ = ("status",)
    STATUS_FIELD_NUMBER: _ClassVar[int]
    status: MicrophoneStatus
    def __init__(self, status: _Optional[_Union[MicrophoneStatus, _Mapping]] = ...) -> None: ...

class MicrophoneStatus(_message.Message):
    __slots__ = ("state", "preset", "frames_played", "frames_total", "clock_id", "started_monotonic_ns", "ended_monotonic_ns", "error")
    STATE_FIELD_NUMBER: _ClassVar[int]
    PRESET_FIELD_NUMBER: _ClassVar[int]
    FRAMES_PLAYED_FIELD_NUMBER: _ClassVar[int]
    FRAMES_TOTAL_FIELD_NUMBER: _ClassVar[int]
    CLOCK_ID_FIELD_NUMBER: _ClassVar[int]
    STARTED_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    ENDED_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    ERROR_FIELD_NUMBER: _ClassVar[int]
    state: MicrophoneState
    preset: MicrophonePreset
    frames_played: int
    frames_total: int
    clock_id: str
    started_monotonic_ns: int
    ended_monotonic_ns: int
    error: str
    def __init__(self, state: _Optional[_Union[MicrophoneState, str]] = ..., preset: _Optional[_Union[MicrophonePreset, str]] = ..., frames_played: _Optional[int] = ..., frames_total: _Optional[int] = ..., clock_id: _Optional[str] = ..., started_monotonic_ns: _Optional[int] = ..., ended_monotonic_ns: _Optional[int] = ..., error: _Optional[str] = ...) -> None: ...

class StopMicrophoneRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ...) -> None: ...

class StopMicrophoneResponse(_message.Message):
    __slots__ = ("status",)
    STATUS_FIELD_NUMBER: _ClassVar[int]
    status: MicrophoneStatus
    def __init__(self, status: _Optional[_Union[MicrophoneStatus, _Mapping]] = ...) -> None: ...

class GetMicrophoneStatusRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ...) -> None: ...

class GetMicrophoneStatusResponse(_message.Message):
    __slots__ = ("status",)
    STATUS_FIELD_NUMBER: _ClassVar[int]
    status: MicrophoneStatus
    def __init__(self, status: _Optional[_Union[MicrophoneStatus, _Mapping]] = ...) -> None: ...

class AddMediaRequest(_message.Message):
    __slots__ = ("header", "chunk")
    HEADER_FIELD_NUMBER: _ClassVar[int]
    CHUNK_FIELD_NUMBER: _ClassVar[int]
    header: AddMediaHeader
    chunk: bytes
    def __init__(self, header: _Optional[_Union[AddMediaHeader, _Mapping]] = ..., chunk: _Optional[bytes] = ...) -> None: ...

class AddMediaResponse(_message.Message):
    __slots__ = ("device_path",)
    DEVICE_PATH_FIELD_NUMBER: _ClassVar[int]
    device_path: str
    def __init__(self, device_path: _Optional[str] = ...) -> None: ...

class SetStayAwakeRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "enabled")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    ENABLED_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    enabled: bool
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., enabled: _Optional[bool] = ...) -> None: ...

class SetStayAwakeResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class SetShowImeWithHardKeyboardRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "enabled")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    ENABLED_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    enabled: bool
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., enabled: _Optional[bool] = ...) -> None: ...

class SetShowImeWithHardKeyboardResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class SetAccessibilityDisplayRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "high_contrast_text", "color_inversion", "bold_text")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    HIGH_CONTRAST_TEXT_FIELD_NUMBER: _ClassVar[int]
    COLOR_INVERSION_FIELD_NUMBER: _ClassVar[int]
    BOLD_TEXT_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    high_contrast_text: bool
    color_inversion: bool
    bold_text: bool
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., high_contrast_text: _Optional[bool] = ..., color_inversion: _Optional[bool] = ..., bold_text: _Optional[bool] = ...) -> None: ...

class SetAccessibilityDisplayResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class GetForegroundActivityRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ...) -> None: ...

class GetForegroundActivityResponse(_message.Message):
    __slots__ = ("package_name", "activity")
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    ACTIVITY_FIELD_NUMBER: _ClassVar[int]
    package_name: str
    activity: str
    def __init__(self, package_name: _Optional[str] = ..., activity: _Optional[str] = ...) -> None: ...

class ShellRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "script", "arguments", "timeout_ms")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    SCRIPT_FIELD_NUMBER: _ClassVar[int]
    ARGUMENTS_FIELD_NUMBER: _ClassVar[int]
    TIMEOUT_MS_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    script: str
    arguments: ShellArguments
    timeout_ms: int
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., script: _Optional[str] = ..., arguments: _Optional[_Union[ShellArguments, _Mapping]] = ..., timeout_ms: _Optional[int] = ...) -> None: ...

class ShellArguments(_message.Message):
    __slots__ = ("values",)
    VALUES_FIELD_NUMBER: _ClassVar[int]
    values: _containers.RepeatedScalarFieldContainer[str]
    def __init__(self, values: _Optional[_Iterable[str]] = ...) -> None: ...

class ShellResponse(_message.Message):
    __slots__ = ("exit_code", "stdout", "stderr")
    EXIT_CODE_FIELD_NUMBER: _ClassVar[int]
    STDOUT_FIELD_NUMBER: _ClassVar[int]
    STDERR_FIELD_NUMBER: _ClassVar[int]
    exit_code: int
    stdout: bytes
    stderr: bytes
    def __init__(self, exit_code: _Optional[int] = ..., stdout: _Optional[bytes] = ..., stderr: _Optional[bytes] = ...) -> None: ...

class ListAvdsRequest(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class ListAvdsResponse(_message.Message):
    __slots__ = ("names",)
    NAMES_FIELD_NUMBER: _ClassVar[int]
    names: _containers.RepeatedScalarFieldContainer[str]
    def __init__(self, names: _Optional[_Iterable[str]] = ...) -> None: ...

class StartEmulatorRequest(_message.Message):
    __slots__ = ("client_connection_id", "avd_name", "console_port", "launch_id", "headless", "no_snapshot")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    AVD_NAME_FIELD_NUMBER: _ClassVar[int]
    CONSOLE_PORT_FIELD_NUMBER: _ClassVar[int]
    LAUNCH_ID_FIELD_NUMBER: _ClassVar[int]
    HEADLESS_FIELD_NUMBER: _ClassVar[int]
    NO_SNAPSHOT_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    avd_name: str
    console_port: int
    launch_id: str
    headless: bool
    no_snapshot: bool
    def __init__(self, client_connection_id: _Optional[str] = ..., avd_name: _Optional[str] = ..., console_port: _Optional[int] = ..., launch_id: _Optional[str] = ..., headless: _Optional[bool] = ..., no_snapshot: _Optional[bool] = ...) -> None: ...

class StartEmulatorResponse(_message.Message):
    __slots__ = ("serial", "launch_id")
    SERIAL_FIELD_NUMBER: _ClassVar[int]
    LAUNCH_ID_FIELD_NUMBER: _ClassVar[int]
    serial: str
    launch_id: str
    def __init__(self, serial: _Optional[str] = ..., launch_id: _Optional[str] = ...) -> None: ...

class WaitEmulatorReadyRequest(_message.Message):
    __slots__ = ("client_connection_id", "launch_id", "timeout_ms")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    LAUNCH_ID_FIELD_NUMBER: _ClassVar[int]
    TIMEOUT_MS_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    launch_id: str
    timeout_ms: int
    def __init__(self, client_connection_id: _Optional[str] = ..., launch_id: _Optional[str] = ..., timeout_ms: _Optional[int] = ...) -> None: ...

class WaitEmulatorReadyResponse(_message.Message):
    __slots__ = ("serial",)
    SERIAL_FIELD_NUMBER: _ClassVar[int]
    serial: str
    def __init__(self, serial: _Optional[str] = ...) -> None: ...

class StopEmulatorRequest(_message.Message):
    __slots__ = ("client_connection_id", "launch_id")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    LAUNCH_ID_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    launch_id: str
    def __init__(self, client_connection_id: _Optional[str] = ..., launch_id: _Optional[str] = ...) -> None: ...

class StopEmulatorResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class EmulatorNetwork(_message.Message):
    __slots__ = ("upload_bps", "download_bps", "min_latency_ms", "max_latency_ms")
    UPLOAD_BPS_FIELD_NUMBER: _ClassVar[int]
    DOWNLOAD_BPS_FIELD_NUMBER: _ClassVar[int]
    MIN_LATENCY_MS_FIELD_NUMBER: _ClassVar[int]
    MAX_LATENCY_MS_FIELD_NUMBER: _ClassVar[int]
    upload_bps: int
    download_bps: int
    min_latency_ms: int
    max_latency_ms: int
    def __init__(self, upload_bps: _Optional[int] = ..., download_bps: _Optional[int] = ..., min_latency_ms: _Optional[int] = ..., max_latency_ms: _Optional[int] = ...) -> None: ...

class GetEmulatorNetworkRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ...) -> None: ...

class SetEmulatorNetworkSpeedRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "upload_bps", "download_bps")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    UPLOAD_BPS_FIELD_NUMBER: _ClassVar[int]
    DOWNLOAD_BPS_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    upload_bps: int
    download_bps: int
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., upload_bps: _Optional[int] = ..., download_bps: _Optional[int] = ...) -> None: ...

class SetEmulatorNetworkLatencyRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "min_ms", "max_ms")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    MIN_MS_FIELD_NUMBER: _ClassVar[int]
    MAX_MS_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    min_ms: int
    max_ms: int
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., min_ms: _Optional[int] = ..., max_ms: _Optional[int] = ...) -> None: ...

class SetEmulatorCameraImageRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "slot", "png", "default_baseline")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    SLOT_FIELD_NUMBER: _ClassVar[int]
    PNG_FIELD_NUMBER: _ClassVar[int]
    DEFAULT_BASELINE_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    slot: EmulatorPosterSlot
    png: bytes
    default_baseline: bool
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., slot: _Optional[_Union[EmulatorPosterSlot, str]] = ..., png: _Optional[bytes] = ..., default_baseline: _Optional[bool] = ...) -> None: ...

class ClearEmulatorCameraImageRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "slot")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    SLOT_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    slot: EmulatorPosterSlot
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., slot: _Optional[_Union[EmulatorPosterSlot, str]] = ...) -> None: ...

class EmulatorActionRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "kind", "sensor", "axes", "capacity_percent", "ac_connected", "fingerprint_id", "phone_number", "message", "posture_id")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    KIND_FIELD_NUMBER: _ClassVar[int]
    SENSOR_FIELD_NUMBER: _ClassVar[int]
    AXES_FIELD_NUMBER: _ClassVar[int]
    CAPACITY_PERCENT_FIELD_NUMBER: _ClassVar[int]
    AC_CONNECTED_FIELD_NUMBER: _ClassVar[int]
    FINGERPRINT_ID_FIELD_NUMBER: _ClassVar[int]
    PHONE_NUMBER_FIELD_NUMBER: _ClassVar[int]
    MESSAGE_FIELD_NUMBER: _ClassVar[int]
    POSTURE_ID_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    kind: EmulatorActionKind
    sensor: str
    axes: _containers.RepeatedScalarFieldContainer[float]
    capacity_percent: int
    ac_connected: bool
    fingerprint_id: int
    phone_number: str
    message: str
    posture_id: int
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., kind: _Optional[_Union[EmulatorActionKind, str]] = ..., sensor: _Optional[str] = ..., axes: _Optional[_Iterable[float]] = ..., capacity_percent: _Optional[int] = ..., ac_connected: _Optional[bool] = ..., fingerprint_id: _Optional[int] = ..., phone_number: _Optional[str] = ..., message: _Optional[str] = ..., posture_id: _Optional[int] = ...) -> None: ...

class EmulatorActionResponse(_message.Message):
    __slots__ = ("output",)
    OUTPUT_FIELD_NUMBER: _ClassVar[int]
    output: str
    def __init__(self, output: _Optional[str] = ...) -> None: ...

class GetEmulatorNetworkResponse(_message.Message):
    __slots__ = ("network",)
    NETWORK_FIELD_NUMBER: _ClassVar[int]
    network: EmulatorNetwork
    def __init__(self, network: _Optional[_Union[EmulatorNetwork, _Mapping]] = ...) -> None: ...

class SetEmulatorNetworkSpeedResponse(_message.Message):
    __slots__ = ("network",)
    NETWORK_FIELD_NUMBER: _ClassVar[int]
    network: EmulatorNetwork
    def __init__(self, network: _Optional[_Union[EmulatorNetwork, _Mapping]] = ...) -> None: ...

class SetEmulatorNetworkLatencyResponse(_message.Message):
    __slots__ = ("network",)
    NETWORK_FIELD_NUMBER: _ClassVar[int]
    network: EmulatorNetwork
    def __init__(self, network: _Optional[_Union[EmulatorNetwork, _Mapping]] = ...) -> None: ...

class SetEmulatorCameraImageResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class ClearEmulatorCameraImageResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...
