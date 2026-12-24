# ruff: noqa
from . import command_pb2 as _command_pb2
from . import device_pb2 as _device_pb2
from google.protobuf.internal import containers as _containers
from google.protobuf.internal import enum_type_wrapper as _enum_type_wrapper
from google.protobuf import descriptor as _descriptor
from google.protobuf import message as _message
from collections.abc import Iterable as _Iterable, Mapping as _Mapping
from typing import ClassVar as _ClassVar, Optional as _Optional, Union as _Union

DESCRIPTOR: _descriptor.FileDescriptor

class EvidenceMoment(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    EVIDENCE_MOMENT_UNSPECIFIED: _ClassVar[EvidenceMoment]
    EVIDENCE_MOMENT_AFTER_FAILURE: _ClassVar[EvidenceMoment]
    EVIDENCE_MOMENT_ON_REQUEST: _ClassVar[EvidenceMoment]
    EVIDENCE_MOMENT_BEFORE_INPUT: _ClassVar[EvidenceMoment]
    EVIDENCE_MOMENT_AFTER_INPUT: _ClassVar[EvidenceMoment]
    EVIDENCE_MOMENT_CLOSING: _ClassVar[EvidenceMoment]
    EVIDENCE_MOMENT_AFTER_WAIT: _ClassVar[EvidenceMoment]

class EvidenceStatus(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    EVIDENCE_STATUS_UNSPECIFIED: _ClassVar[EvidenceStatus]
    EVIDENCE_STATUS_CAPTURED: _ClassVar[EvidenceStatus]
    EVIDENCE_STATUS_OFF: _ClassVar[EvidenceStatus]
    EVIDENCE_STATUS_MISSING: _ClassVar[EvidenceStatus]

class EvidenceMissingReason(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    EVIDENCE_MISSING_REASON_UNSPECIFIED: _ClassVar[EvidenceMissingReason]
    EVIDENCE_MISSING_REASON_SECURE_WINDOW: _ClassVar[EvidenceMissingReason]
    EVIDENCE_MISSING_REASON_TIMED_OUT: _ClassVar[EvidenceMissingReason]
    EVIDENCE_MISSING_REASON_DRIVER_BUSY: _ClassVar[EvidenceMissingReason]
    EVIDENCE_MISSING_REASON_DRIVER_LOST: _ClassVar[EvidenceMissingReason]
    EVIDENCE_MISSING_REASON_DETACHED: _ClassVar[EvidenceMissingReason]
    EVIDENCE_MISSING_REASON_CAPTURE_FAILED: _ClassVar[EvidenceMissingReason]
    EVIDENCE_MISSING_REASON_TOO_LARGE: _ClassVar[EvidenceMissingReason]
    EVIDENCE_MISSING_REASON_UNSUPPORTED: _ClassVar[EvidenceMissingReason]
    EVIDENCE_MISSING_REASON_OTHER_APP: _ClassVar[EvidenceMissingReason]
    EVIDENCE_MISSING_REASON_STORAGE_LIMIT: _ClassVar[EvidenceMissingReason]
    EVIDENCE_MISSING_REASON_EXPIRED: _ClassVar[EvidenceMissingReason]
EVIDENCE_MOMENT_UNSPECIFIED: EvidenceMoment
EVIDENCE_MOMENT_AFTER_FAILURE: EvidenceMoment
EVIDENCE_MOMENT_ON_REQUEST: EvidenceMoment
EVIDENCE_MOMENT_BEFORE_INPUT: EvidenceMoment
EVIDENCE_MOMENT_AFTER_INPUT: EvidenceMoment
EVIDENCE_MOMENT_CLOSING: EvidenceMoment
EVIDENCE_MOMENT_AFTER_WAIT: EvidenceMoment
EVIDENCE_STATUS_UNSPECIFIED: EvidenceStatus
EVIDENCE_STATUS_CAPTURED: EvidenceStatus
EVIDENCE_STATUS_OFF: EvidenceStatus
EVIDENCE_STATUS_MISSING: EvidenceStatus
EVIDENCE_MISSING_REASON_UNSPECIFIED: EvidenceMissingReason
EVIDENCE_MISSING_REASON_SECURE_WINDOW: EvidenceMissingReason
EVIDENCE_MISSING_REASON_TIMED_OUT: EvidenceMissingReason
EVIDENCE_MISSING_REASON_DRIVER_BUSY: EvidenceMissingReason
EVIDENCE_MISSING_REASON_DRIVER_LOST: EvidenceMissingReason
EVIDENCE_MISSING_REASON_DETACHED: EvidenceMissingReason
EVIDENCE_MISSING_REASON_CAPTURE_FAILED: EvidenceMissingReason
EVIDENCE_MISSING_REASON_TOO_LARGE: EvidenceMissingReason
EVIDENCE_MISSING_REASON_UNSUPPORTED: EvidenceMissingReason
EVIDENCE_MISSING_REASON_OTHER_APP: EvidenceMissingReason
EVIDENCE_MISSING_REASON_STORAGE_LIMIT: EvidenceMissingReason
EVIDENCE_MISSING_REASON_EXPIRED: EvidenceMissingReason

class EvidencePart(_message.Message):
    __slots__ = ("status", "reason", "detail", "captured_monotonic_ns", "captured_at_epoch_ms", "after_command_ms")
    STATUS_FIELD_NUMBER: _ClassVar[int]
    REASON_FIELD_NUMBER: _ClassVar[int]
    DETAIL_FIELD_NUMBER: _ClassVar[int]
    CAPTURED_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    CAPTURED_AT_EPOCH_MS_FIELD_NUMBER: _ClassVar[int]
    AFTER_COMMAND_MS_FIELD_NUMBER: _ClassVar[int]
    status: EvidenceStatus
    reason: EvidenceMissingReason
    detail: str
    captured_monotonic_ns: int
    captured_at_epoch_ms: int
    after_command_ms: int
    def __init__(self, status: _Optional[_Union[EvidenceStatus, str]] = ..., reason: _Optional[_Union[EvidenceMissingReason, str]] = ..., detail: _Optional[str] = ..., captured_monotonic_ns: _Optional[int] = ..., captured_at_epoch_ms: _Optional[int] = ..., after_command_ms: _Optional[int] = ...) -> None: ...

class ScreenEvidence(_message.Message):
    __slots__ = ("evidence_id", "client_connection_id", "attached_device_id", "serial", "session_generation", "request_id", "step", "moment", "clock_id", "screen", "image", "image_width", "image_height", "commands_between", "call_seq", "target", "image_sha256", "package_name", "settled", "app_version", "learned_packages", "learning_only")
    EVIDENCE_ID_FIELD_NUMBER: _ClassVar[int]
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    SERIAL_FIELD_NUMBER: _ClassVar[int]
    SESSION_GENERATION_FIELD_NUMBER: _ClassVar[int]
    REQUEST_ID_FIELD_NUMBER: _ClassVar[int]
    STEP_FIELD_NUMBER: _ClassVar[int]
    MOMENT_FIELD_NUMBER: _ClassVar[int]
    CLOCK_ID_FIELD_NUMBER: _ClassVar[int]
    SCREEN_FIELD_NUMBER: _ClassVar[int]
    IMAGE_FIELD_NUMBER: _ClassVar[int]
    IMAGE_WIDTH_FIELD_NUMBER: _ClassVar[int]
    IMAGE_HEIGHT_FIELD_NUMBER: _ClassVar[int]
    COMMANDS_BETWEEN_FIELD_NUMBER: _ClassVar[int]
    CALL_SEQ_FIELD_NUMBER: _ClassVar[int]
    TARGET_FIELD_NUMBER: _ClassVar[int]
    IMAGE_SHA256_FIELD_NUMBER: _ClassVar[int]
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    SETTLED_FIELD_NUMBER: _ClassVar[int]
    APP_VERSION_FIELD_NUMBER: _ClassVar[int]
    LEARNED_PACKAGES_FIELD_NUMBER: _ClassVar[int]
    LEARNING_ONLY_FIELD_NUMBER: _ClassVar[int]
    evidence_id: str
    client_connection_id: str
    attached_device_id: str
    serial: str
    session_generation: int
    request_id: int
    step: str
    moment: EvidenceMoment
    clock_id: str
    screen: EvidencePart
    image: EvidencePart
    image_width: int
    image_height: int
    commands_between: int
    call_seq: int
    target: _command_pb2.InputTarget
    image_sha256: str
    package_name: str
    settled: bool
    app_version: AppVersion
    learned_packages: _containers.RepeatedScalarFieldContainer[str]
    learning_only: bool
    def __init__(self, evidence_id: _Optional[str] = ..., client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., serial: _Optional[str] = ..., session_generation: _Optional[int] = ..., request_id: _Optional[int] = ..., step: _Optional[str] = ..., moment: _Optional[_Union[EvidenceMoment, str]] = ..., clock_id: _Optional[str] = ..., screen: _Optional[_Union[EvidencePart, _Mapping]] = ..., image: _Optional[_Union[EvidencePart, _Mapping]] = ..., image_width: _Optional[int] = ..., image_height: _Optional[int] = ..., commands_between: _Optional[int] = ..., call_seq: _Optional[int] = ..., target: _Optional[_Union[_command_pb2.InputTarget, _Mapping]] = ..., image_sha256: _Optional[str] = ..., package_name: _Optional[str] = ..., settled: _Optional[bool] = ..., app_version: _Optional[_Union[AppVersion, _Mapping]] = ..., learned_packages: _Optional[_Iterable[str]] = ..., learning_only: _Optional[bool] = ...) -> None: ...

class AppVersion(_message.Message):
    __slots__ = ("name", "code")
    NAME_FIELD_NUMBER: _ClassVar[int]
    CODE_FIELD_NUMBER: _ClassVar[int]
    name: str
    code: int
    def __init__(self, name: _Optional[str] = ..., code: _Optional[int] = ...) -> None: ...

class EvidenceScreen(_message.Message):
    __slots__ = ("nodes", "rotation", "display_width", "display_height", "density_dpi", "font_scale", "night_mode", "locales", "toasts")
    NODES_FIELD_NUMBER: _ClassVar[int]
    ROTATION_FIELD_NUMBER: _ClassVar[int]
    DISPLAY_WIDTH_FIELD_NUMBER: _ClassVar[int]
    DISPLAY_HEIGHT_FIELD_NUMBER: _ClassVar[int]
    DENSITY_DPI_FIELD_NUMBER: _ClassVar[int]
    FONT_SCALE_FIELD_NUMBER: _ClassVar[int]
    NIGHT_MODE_FIELD_NUMBER: _ClassVar[int]
    LOCALES_FIELD_NUMBER: _ClassVar[int]
    TOASTS_FIELD_NUMBER: _ClassVar[int]
    nodes: _containers.RepeatedCompositeFieldContainer[_device_pb2.ScreenNode]
    rotation: int
    display_width: int
    display_height: int
    density_dpi: int
    font_scale: float
    night_mode: bool
    locales: str
    toasts: _containers.RepeatedCompositeFieldContainer[_command_pb2.ToastEvent]
    def __init__(self, nodes: _Optional[_Iterable[_Union[_device_pb2.ScreenNode, _Mapping]]] = ..., rotation: _Optional[int] = ..., display_width: _Optional[int] = ..., display_height: _Optional[int] = ..., density_dpi: _Optional[int] = ..., font_scale: _Optional[float] = ..., night_mode: _Optional[bool] = ..., locales: _Optional[str] = ..., toasts: _Optional[_Iterable[_Union[_command_pb2.ToastEvent, _Mapping]]] = ...) -> None: ...

class SetEvidencePolicyRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "policy")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    POLICY_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    policy: _command_pb2.EvidencePolicy
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., policy: _Optional[_Union[_command_pb2.EvidencePolicy, _Mapping]] = ...) -> None: ...

class SetEvidencePolicyResponse(_message.Message):
    __slots__ = ("policy",)
    POLICY_FIELD_NUMBER: _ClassVar[int]
    policy: _command_pb2.EvidencePolicy
    def __init__(self, policy: _Optional[_Union[_command_pb2.EvidencePolicy, _Mapping]] = ...) -> None: ...

class CaptureEvidenceRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "image")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    IMAGE_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    image: bool
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., image: _Optional[bool] = ...) -> None: ...

class CaptureEvidenceResponse(_message.Message):
    __slots__ = ("evidence_id",)
    EVIDENCE_ID_FIELD_NUMBER: _ClassVar[int]
    evidence_id: str
    def __init__(self, evidence_id: _Optional[str] = ...) -> None: ...

class GetEvidenceRequest(_message.Message):
    __slots__ = ("evidence_id",)
    EVIDENCE_ID_FIELD_NUMBER: _ClassVar[int]
    evidence_id: str
    def __init__(self, evidence_id: _Optional[str] = ...) -> None: ...

class GetEvidenceResponse(_message.Message):
    __slots__ = ("evidence", "screen", "jpeg")
    EVIDENCE_FIELD_NUMBER: _ClassVar[int]
    SCREEN_FIELD_NUMBER: _ClassVar[int]
    JPEG_FIELD_NUMBER: _ClassVar[int]
    evidence: ScreenEvidence
    screen: EvidenceScreen
    jpeg: bytes
    def __init__(self, evidence: _Optional[_Union[ScreenEvidence, _Mapping]] = ..., screen: _Optional[_Union[EvidenceScreen, _Mapping]] = ..., jpeg: _Optional[bytes] = ...) -> None: ...
