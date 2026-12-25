# ruff: noqa
from . import client_connection_pb2 as _client_connection_pb2
from . import device_log_pb2 as _device_log_pb2
from . import event_log_pb2 as _event_log_pb2
from . import performance_pb2 as _performance_pb2
from . import test_pb2 as _test_pb2
from google.protobuf.internal import containers as _containers
from google.protobuf import descriptor as _descriptor
from google.protobuf import message as _message
from collections.abc import Iterable as _Iterable, Mapping as _Mapping
from typing import ClassVar as _ClassVar, Optional as _Optional, Union as _Union

DESCRIPTOR: _descriptor.FileDescriptor

class WatchRequest(_message.Message):
    __slots__ = ("after_seq",)
    AFTER_SEQ_FIELD_NUMBER: _ClassVar[int]
    after_seq: int
    def __init__(self, after_seq: _Optional[int] = ...) -> None: ...

class WatchResponse(_message.Message):
    __slots__ = ("connections", "activities", "dropped")
    CONNECTIONS_FIELD_NUMBER: _ClassVar[int]
    ACTIVITIES_FIELD_NUMBER: _ClassVar[int]
    DROPPED_FIELD_NUMBER: _ClassVar[int]
    connections: _containers.RepeatedCompositeFieldContainer[_client_connection_pb2.ConnectionEntry]
    activities: _containers.RepeatedCompositeFieldContainer[Activity]
    dropped: int
    def __init__(self, connections: _Optional[_Iterable[_Union[_client_connection_pb2.ConnectionEntry, _Mapping]]] = ..., activities: _Optional[_Iterable[_Union[Activity, _Mapping]]] = ..., dropped: _Optional[int] = ...) -> None: ...

class Activity(_message.Message):
    __slots__ = ("seq", "at_epoch_ms", "client_connection_id", "connection_opened", "connection_closed", "device_attached", "device_detached", "event", "call_started", "test_started", "test_finished")
    SEQ_FIELD_NUMBER: _ClassVar[int]
    AT_EPOCH_MS_FIELD_NUMBER: _ClassVar[int]
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    CONNECTION_OPENED_FIELD_NUMBER: _ClassVar[int]
    CONNECTION_CLOSED_FIELD_NUMBER: _ClassVar[int]
    DEVICE_ATTACHED_FIELD_NUMBER: _ClassVar[int]
    DEVICE_DETACHED_FIELD_NUMBER: _ClassVar[int]
    EVENT_FIELD_NUMBER: _ClassVar[int]
    CALL_STARTED_FIELD_NUMBER: _ClassVar[int]
    TEST_STARTED_FIELD_NUMBER: _ClassVar[int]
    TEST_FINISHED_FIELD_NUMBER: _ClassVar[int]
    seq: int
    at_epoch_ms: int
    client_connection_id: str
    connection_opened: ConnectionOpened
    connection_closed: ConnectionClosed
    device_attached: DeviceAttached
    device_detached: DeviceDetached
    event: _event_log_pb2.LoggedEvent
    call_started: CallStarted
    test_started: TestStarted
    test_finished: TestFinished
    def __init__(self, seq: _Optional[int] = ..., at_epoch_ms: _Optional[int] = ..., client_connection_id: _Optional[str] = ..., connection_opened: _Optional[_Union[ConnectionOpened, _Mapping]] = ..., connection_closed: _Optional[_Union[ConnectionClosed, _Mapping]] = ..., device_attached: _Optional[_Union[DeviceAttached, _Mapping]] = ..., device_detached: _Optional[_Union[DeviceDetached, _Mapping]] = ..., event: _Optional[_Union[_event_log_pb2.LoggedEvent, _Mapping]] = ..., call_started: _Optional[_Union[CallStarted, _Mapping]] = ..., test_started: _Optional[_Union[TestStarted, _Mapping]] = ..., test_finished: _Optional[_Union[TestFinished, _Mapping]] = ...) -> None: ...

class TestStarted(_message.Message):
    __slots__ = ("test_attempt_id", "test", "attached_device_ids", "serials")
    TEST_ATTEMPT_ID_FIELD_NUMBER: _ClassVar[int]
    TEST_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_IDS_FIELD_NUMBER: _ClassVar[int]
    SERIALS_FIELD_NUMBER: _ClassVar[int]
    test_attempt_id: str
    test: _test_pb2.TestIdentity
    attached_device_ids: _containers.RepeatedScalarFieldContainer[str]
    serials: _containers.RepeatedScalarFieldContainer[str]
    def __init__(self, test_attempt_id: _Optional[str] = ..., test: _Optional[_Union[_test_pb2.TestIdentity, _Mapping]] = ..., attached_device_ids: _Optional[_Iterable[str]] = ..., serials: _Optional[_Iterable[str]] = ...) -> None: ...

class TestFinished(_message.Message):
    __slots__ = ("test_attempt_id", "test", "outcome", "failure")
    TEST_ATTEMPT_ID_FIELD_NUMBER: _ClassVar[int]
    TEST_FIELD_NUMBER: _ClassVar[int]
    OUTCOME_FIELD_NUMBER: _ClassVar[int]
    FAILURE_FIELD_NUMBER: _ClassVar[int]
    test_attempt_id: str
    test: _test_pb2.TestIdentity
    outcome: _test_pb2.TestOutcome
    failure: _test_pb2.TestFailure
    def __init__(self, test_attempt_id: _Optional[str] = ..., test: _Optional[_Union[_test_pb2.TestIdentity, _Mapping]] = ..., outcome: _Optional[_Union[_test_pb2.TestOutcome, str]] = ..., failure: _Optional[_Union[_test_pb2.TestFailure, _Mapping]] = ...) -> None: ...

class CallStarted(_message.Message):
    __slots__ = ("call",)
    CALL_FIELD_NUMBER: _ClassVar[int]
    call: _event_log_pb2.LoggedEvent
    def __init__(self, call: _Optional[_Union[_event_log_pb2.LoggedEvent, _Mapping]] = ...) -> None: ...

class ConnectionOpened(_message.Message):
    __slots__ = ("name", "held")
    NAME_FIELD_NUMBER: _ClassVar[int]
    HELD_FIELD_NUMBER: _ClassVar[int]
    name: str
    held: bool
    def __init__(self, name: _Optional[str] = ..., held: _Optional[bool] = ...) -> None: ...

class ConnectionClosed(_message.Message):
    __slots__ = ("reason",)
    REASON_FIELD_NUMBER: _ClassVar[int]
    reason: str
    def __init__(self, reason: _Optional[str] = ...) -> None: ...

class DeviceAttached(_message.Message):
    __slots__ = ("attached_device_id", "serial", "generation")
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    SERIAL_FIELD_NUMBER: _ClassVar[int]
    GENERATION_FIELD_NUMBER: _ClassVar[int]
    attached_device_id: str
    serial: str
    generation: int
    def __init__(self, attached_device_id: _Optional[str] = ..., serial: _Optional[str] = ..., generation: _Optional[int] = ...) -> None: ...

class DeviceDetached(_message.Message):
    __slots__ = ("attached_device_id", "serial", "reason")
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    SERIAL_FIELD_NUMBER: _ClassVar[int]
    REASON_FIELD_NUMBER: _ClassVar[int]
    attached_device_id: str
    serial: str
    reason: str
    def __init__(self, attached_device_id: _Optional[str] = ..., serial: _Optional[str] = ..., reason: _Optional[str] = ...) -> None: ...

class WatchLogRequest(_message.Message):
    __slots__ = ("attached_device_id", "after_cursor")
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    AFTER_CURSOR_FIELD_NUMBER: _ClassVar[int]
    attached_device_id: str
    after_cursor: int
    def __init__(self, attached_device_id: _Optional[str] = ..., after_cursor: _Optional[int] = ...) -> None: ...

class WatchLogResponse(_message.Message):
    __slots__ = ("entries", "dropped", "clock_id")
    ENTRIES_FIELD_NUMBER: _ClassVar[int]
    DROPPED_FIELD_NUMBER: _ClassVar[int]
    CLOCK_ID_FIELD_NUMBER: _ClassVar[int]
    entries: _containers.RepeatedCompositeFieldContainer[_device_log_pb2.LogEntry]
    dropped: int
    clock_id: str
    def __init__(self, entries: _Optional[_Iterable[_Union[_device_log_pb2.LogEntry, _Mapping]]] = ..., dropped: _Optional[int] = ..., clock_id: _Optional[str] = ...) -> None: ...

class WatchPerformanceRequest(_message.Message):
    __slots__ = ("attached_device_id",)
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    attached_device_id: str
    def __init__(self, attached_device_id: _Optional[str] = ...) -> None: ...

class WatchPerformanceResponse(_message.Message):
    __slots__ = ("capture_number", "samples")
    CAPTURE_NUMBER_FIELD_NUMBER: _ClassVar[int]
    SAMPLES_FIELD_NUMBER: _ClassVar[int]
    capture_number: int
    samples: _performance_pb2.PerformanceCapture
    def __init__(self, capture_number: _Optional[int] = ..., samples: _Optional[_Union[_performance_pb2.PerformanceCapture, _Mapping]] = ...) -> None: ...

class WatchVideoRequest(_message.Message):
    __slots__ = ("serial",)
    SERIAL_FIELD_NUMBER: _ClassVar[int]
    serial: str
    def __init__(self, serial: _Optional[str] = ...) -> None: ...

class VideoHeader(_message.Message):
    __slots__ = ("stream_id", "clock_id", "width", "height", "configuration")
    STREAM_ID_FIELD_NUMBER: _ClassVar[int]
    CLOCK_ID_FIELD_NUMBER: _ClassVar[int]
    WIDTH_FIELD_NUMBER: _ClassVar[int]
    HEIGHT_FIELD_NUMBER: _ClassVar[int]
    CONFIGURATION_FIELD_NUMBER: _ClassVar[int]
    stream_id: str
    clock_id: str
    width: int
    height: int
    configuration: bytes
    def __init__(self, stream_id: _Optional[str] = ..., clock_id: _Optional[str] = ..., width: _Optional[int] = ..., height: _Optional[int] = ..., configuration: _Optional[bytes] = ...) -> None: ...

class VideoFrame(_message.Message):
    __slots__ = ("seq", "pts_us", "key_frame", "data", "received_monotonic_ns", "received_epoch_ms")
    SEQ_FIELD_NUMBER: _ClassVar[int]
    PTS_US_FIELD_NUMBER: _ClassVar[int]
    KEY_FRAME_FIELD_NUMBER: _ClassVar[int]
    DATA_FIELD_NUMBER: _ClassVar[int]
    RECEIVED_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    RECEIVED_EPOCH_MS_FIELD_NUMBER: _ClassVar[int]
    seq: int
    pts_us: int
    key_frame: bool
    data: bytes
    received_monotonic_ns: int
    received_epoch_ms: int
    def __init__(self, seq: _Optional[int] = ..., pts_us: _Optional[int] = ..., key_frame: _Optional[bool] = ..., data: _Optional[bytes] = ..., received_monotonic_ns: _Optional[int] = ..., received_epoch_ms: _Optional[int] = ...) -> None: ...

class WatchVideoResponse(_message.Message):
    __slots__ = ("header", "frame")
    HEADER_FIELD_NUMBER: _ClassVar[int]
    FRAME_FIELD_NUMBER: _ClassVar[int]
    header: VideoHeader
    frame: VideoFrame
    def __init__(self, header: _Optional[_Union[VideoHeader, _Mapping]] = ..., frame: _Optional[_Union[VideoFrame, _Mapping]] = ...) -> None: ...

class WatchHierarchyRequest(_message.Message):
    __slots__ = ("attached_device_id",)
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    attached_device_id: str
    def __init__(self, attached_device_id: _Optional[str] = ...) -> None: ...

class WatchHierarchyResponse(_message.Message):
    __slots__ = ("clock_id", "host_monotonic_ns", "dump_duration_ns", "width", "height", "rotation", "nodes")
    CLOCK_ID_FIELD_NUMBER: _ClassVar[int]
    HOST_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    DUMP_DURATION_NS_FIELD_NUMBER: _ClassVar[int]
    WIDTH_FIELD_NUMBER: _ClassVar[int]
    HEIGHT_FIELD_NUMBER: _ClassVar[int]
    ROTATION_FIELD_NUMBER: _ClassVar[int]
    NODES_FIELD_NUMBER: _ClassVar[int]
    clock_id: str
    host_monotonic_ns: int
    dump_duration_ns: int
    width: int
    height: int
    rotation: int
    nodes: _containers.RepeatedCompositeFieldContainer[HierarchyNode]
    def __init__(self, clock_id: _Optional[str] = ..., host_monotonic_ns: _Optional[int] = ..., dump_duration_ns: _Optional[int] = ..., width: _Optional[int] = ..., height: _Optional[int] = ..., rotation: _Optional[int] = ..., nodes: _Optional[_Iterable[_Union[HierarchyNode, _Mapping]]] = ...) -> None: ...

class HierarchyNode(_message.Message):
    __slots__ = ("parent", "bounds")
    PARENT_FIELD_NUMBER: _ClassVar[int]
    BOUNDS_FIELD_NUMBER: _ClassVar[int]
    parent: int
    bounds: _containers.RepeatedScalarFieldContainer[int]
    def __init__(self, parent: _Optional[int] = ..., bounds: _Optional[_Iterable[int]] = ...) -> None: ...
