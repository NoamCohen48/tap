# ruff: noqa
from google.protobuf.internal import containers as _containers
from google.protobuf.internal import enum_type_wrapper as _enum_type_wrapper
from google.protobuf import descriptor as _descriptor
from google.protobuf import message as _message
from collections.abc import Iterable as _Iterable, Mapping as _Mapping
from typing import ClassVar as _ClassVar, Optional as _Optional, Union as _Union

DESCRIPTOR: _descriptor.FileDescriptor

class JavaHeap(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    JAVA_HEAP_UNSPECIFIED: _ClassVar[JavaHeap]
    JAVA_HEAP_APP: _ClassVar[JavaHeap]
    JAVA_HEAP_ZYGOTE: _ClassVar[JavaHeap]
    JAVA_HEAP_IMAGE: _ClassVar[JavaHeap]
    JAVA_HEAP_ALL: _ClassVar[JavaHeap]
JAVA_HEAP_UNSPECIFIED: JavaHeap
JAVA_HEAP_APP: JavaHeap
JAVA_HEAP_ZYGOTE: JavaHeap
JAVA_HEAP_IMAGE: JavaHeap
JAVA_HEAP_ALL: JavaHeap

class HeapClassesQuery(_message.Message):
    __slots__ = ("heap", "include_unreachable", "package_name")
    HEAP_FIELD_NUMBER: _ClassVar[int]
    INCLUDE_UNREACHABLE_FIELD_NUMBER: _ClassVar[int]
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    heap: JavaHeap
    include_unreachable: bool
    package_name: str
    def __init__(self, heap: _Optional[_Union[JavaHeap, str]] = ..., include_unreachable: _Optional[bool] = ..., package_name: _Optional[str] = ...) -> None: ...

class TraceAnalysisHeader(_message.Message):
    __slots__ = ("client_connection_id", "size_bytes", "startups", "frame_packages", "heap_classes", "sql", "timeout_ms", "mapping_size_bytes")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    SIZE_BYTES_FIELD_NUMBER: _ClassVar[int]
    STARTUPS_FIELD_NUMBER: _ClassVar[int]
    FRAME_PACKAGES_FIELD_NUMBER: _ClassVar[int]
    HEAP_CLASSES_FIELD_NUMBER: _ClassVar[int]
    SQL_FIELD_NUMBER: _ClassVar[int]
    TIMEOUT_MS_FIELD_NUMBER: _ClassVar[int]
    MAPPING_SIZE_BYTES_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    size_bytes: int
    startups: bool
    frame_packages: _containers.RepeatedScalarFieldContainer[str]
    heap_classes: HeapClassesQuery
    sql: _containers.RepeatedScalarFieldContainer[str]
    timeout_ms: int
    mapping_size_bytes: int
    def __init__(self, client_connection_id: _Optional[str] = ..., size_bytes: _Optional[int] = ..., startups: _Optional[bool] = ..., frame_packages: _Optional[_Iterable[str]] = ..., heap_classes: _Optional[_Union[HeapClassesQuery, _Mapping]] = ..., sql: _Optional[_Iterable[str]] = ..., timeout_ms: _Optional[int] = ..., mapping_size_bytes: _Optional[int] = ...) -> None: ...

class AnalyzeTraceRequest(_message.Message):
    __slots__ = ("header", "chunk", "mapping_chunk")
    HEADER_FIELD_NUMBER: _ClassVar[int]
    CHUNK_FIELD_NUMBER: _ClassVar[int]
    MAPPING_CHUNK_FIELD_NUMBER: _ClassVar[int]
    header: TraceAnalysisHeader
    chunk: bytes
    mapping_chunk: bytes
    def __init__(self, header: _Optional[_Union[TraceAnalysisHeader, _Mapping]] = ..., chunk: _Optional[bytes] = ..., mapping_chunk: _Optional[bytes] = ...) -> None: ...

class AppStartup(_message.Message):
    __slots__ = ("package_name", "startup_type", "ts_ns", "duration_ns", "time_to_initial_display_ns", "time_to_full_display_ns")
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    STARTUP_TYPE_FIELD_NUMBER: _ClassVar[int]
    TS_NS_FIELD_NUMBER: _ClassVar[int]
    DURATION_NS_FIELD_NUMBER: _ClassVar[int]
    TIME_TO_INITIAL_DISPLAY_NS_FIELD_NUMBER: _ClassVar[int]
    TIME_TO_FULL_DISPLAY_NS_FIELD_NUMBER: _ClassVar[int]
    package_name: str
    startup_type: str
    ts_ns: int
    duration_ns: int
    time_to_initial_display_ns: int
    time_to_full_display_ns: int
    def __init__(self, package_name: _Optional[str] = ..., startup_type: _Optional[str] = ..., ts_ns: _Optional[int] = ..., duration_ns: _Optional[int] = ..., time_to_initial_display_ns: _Optional[int] = ..., time_to_full_display_ns: _Optional[int] = ...) -> None: ...

class TraceFrame(_message.Message):
    __slots__ = ("ts_ns", "duration_ns", "expected_duration_ns", "layer_name", "jank_types", "present_type", "on_time_finish", "gpu_composition")
    TS_NS_FIELD_NUMBER: _ClassVar[int]
    DURATION_NS_FIELD_NUMBER: _ClassVar[int]
    EXPECTED_DURATION_NS_FIELD_NUMBER: _ClassVar[int]
    LAYER_NAME_FIELD_NUMBER: _ClassVar[int]
    JANK_TYPES_FIELD_NUMBER: _ClassVar[int]
    PRESENT_TYPE_FIELD_NUMBER: _ClassVar[int]
    ON_TIME_FINISH_FIELD_NUMBER: _ClassVar[int]
    GPU_COMPOSITION_FIELD_NUMBER: _ClassVar[int]
    ts_ns: int
    duration_ns: int
    expected_duration_ns: int
    layer_name: str
    jank_types: _containers.RepeatedScalarFieldContainer[str]
    present_type: str
    on_time_finish: bool
    gpu_composition: bool
    def __init__(self, ts_ns: _Optional[int] = ..., duration_ns: _Optional[int] = ..., expected_duration_ns: _Optional[int] = ..., layer_name: _Optional[str] = ..., jank_types: _Optional[_Iterable[str]] = ..., present_type: _Optional[str] = ..., on_time_finish: _Optional[bool] = ..., gpu_composition: _Optional[bool] = ...) -> None: ...

class PackageFrames(_message.Message):
    __slots__ = ("package_name", "frames")
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    FRAMES_FIELD_NUMBER: _ClassVar[int]
    package_name: str
    frames: _containers.RepeatedCompositeFieldContainer[TraceFrame]
    def __init__(self, package_name: _Optional[str] = ..., frames: _Optional[_Iterable[_Union[TraceFrame, _Mapping]]] = ...) -> None: ...

class HeapClass(_message.Message):
    __slots__ = ("class_name", "heap", "instances", "shallow_bytes", "native_bytes")
    CLASS_NAME_FIELD_NUMBER: _ClassVar[int]
    HEAP_FIELD_NUMBER: _ClassVar[int]
    INSTANCES_FIELD_NUMBER: _ClassVar[int]
    SHALLOW_BYTES_FIELD_NUMBER: _ClassVar[int]
    NATIVE_BYTES_FIELD_NUMBER: _ClassVar[int]
    class_name: str
    heap: str
    instances: int
    shallow_bytes: int
    native_bytes: int
    def __init__(self, class_name: _Optional[str] = ..., heap: _Optional[str] = ..., instances: _Optional[int] = ..., shallow_bytes: _Optional[int] = ..., native_bytes: _Optional[int] = ...) -> None: ...

class SqlValue(_message.Message):
    __slots__ = ("long_value", "double_value", "string_value", "bytes_value")
    LONG_VALUE_FIELD_NUMBER: _ClassVar[int]
    DOUBLE_VALUE_FIELD_NUMBER: _ClassVar[int]
    STRING_VALUE_FIELD_NUMBER: _ClassVar[int]
    BYTES_VALUE_FIELD_NUMBER: _ClassVar[int]
    long_value: int
    double_value: float
    string_value: str
    bytes_value: bytes
    def __init__(self, long_value: _Optional[int] = ..., double_value: _Optional[float] = ..., string_value: _Optional[str] = ..., bytes_value: _Optional[bytes] = ...) -> None: ...

class SqlRow(_message.Message):
    __slots__ = ("values",)
    VALUES_FIELD_NUMBER: _ClassVar[int]
    values: _containers.RepeatedCompositeFieldContainer[SqlValue]
    def __init__(self, values: _Optional[_Iterable[_Union[SqlValue, _Mapping]]] = ...) -> None: ...

class SqlResult(_message.Message):
    __slots__ = ("columns", "rows")
    COLUMNS_FIELD_NUMBER: _ClassVar[int]
    ROWS_FIELD_NUMBER: _ClassVar[int]
    columns: _containers.RepeatedScalarFieldContainer[str]
    rows: _containers.RepeatedCompositeFieldContainer[SqlRow]
    def __init__(self, columns: _Optional[_Iterable[str]] = ..., rows: _Optional[_Iterable[_Union[SqlRow, _Mapping]]] = ...) -> None: ...

class AnalyzeTraceResponse(_message.Message):
    __slots__ = ("startups", "frames", "heap_classes", "sql", "trace_processor_version")
    STARTUPS_FIELD_NUMBER: _ClassVar[int]
    FRAMES_FIELD_NUMBER: _ClassVar[int]
    HEAP_CLASSES_FIELD_NUMBER: _ClassVar[int]
    SQL_FIELD_NUMBER: _ClassVar[int]
    TRACE_PROCESSOR_VERSION_FIELD_NUMBER: _ClassVar[int]
    startups: _containers.RepeatedCompositeFieldContainer[AppStartup]
    frames: _containers.RepeatedCompositeFieldContainer[PackageFrames]
    heap_classes: _containers.RepeatedCompositeFieldContainer[HeapClass]
    sql: _containers.RepeatedCompositeFieldContainer[SqlResult]
    trace_processor_version: str
    def __init__(self, startups: _Optional[_Iterable[_Union[AppStartup, _Mapping]]] = ..., frames: _Optional[_Iterable[_Union[PackageFrames, _Mapping]]] = ..., heap_classes: _Optional[_Iterable[_Union[HeapClass, _Mapping]]] = ..., sql: _Optional[_Iterable[_Union[SqlResult, _Mapping]]] = ..., trace_processor_version: _Optional[str] = ...) -> None: ...

class FindLeaksHeader(_message.Message):
    __slots__ = ("client_connection_id", "size_bytes", "skip_retained_size", "timeout_ms", "mapping_size_bytes")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    SIZE_BYTES_FIELD_NUMBER: _ClassVar[int]
    SKIP_RETAINED_SIZE_FIELD_NUMBER: _ClassVar[int]
    TIMEOUT_MS_FIELD_NUMBER: _ClassVar[int]
    MAPPING_SIZE_BYTES_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    size_bytes: int
    skip_retained_size: bool
    timeout_ms: int
    mapping_size_bytes: int
    def __init__(self, client_connection_id: _Optional[str] = ..., size_bytes: _Optional[int] = ..., skip_retained_size: _Optional[bool] = ..., timeout_ms: _Optional[int] = ..., mapping_size_bytes: _Optional[int] = ...) -> None: ...

class FindLeaksRequest(_message.Message):
    __slots__ = ("header", "chunk", "mapping_chunk")
    HEADER_FIELD_NUMBER: _ClassVar[int]
    CHUNK_FIELD_NUMBER: _ClassVar[int]
    MAPPING_CHUNK_FIELD_NUMBER: _ClassVar[int]
    header: FindLeaksHeader
    chunk: bytes
    mapping_chunk: bytes
    def __init__(self, header: _Optional[_Union[FindLeaksHeader, _Mapping]] = ..., chunk: _Optional[bytes] = ..., mapping_chunk: _Optional[bytes] = ...) -> None: ...

class HeapLeak(_message.Message):
    __slots__ = ("signature", "short_description", "library_description", "retained_heap_bytes", "retained_object_count", "traces")
    SIGNATURE_FIELD_NUMBER: _ClassVar[int]
    SHORT_DESCRIPTION_FIELD_NUMBER: _ClassVar[int]
    LIBRARY_DESCRIPTION_FIELD_NUMBER: _ClassVar[int]
    RETAINED_HEAP_BYTES_FIELD_NUMBER: _ClassVar[int]
    RETAINED_OBJECT_COUNT_FIELD_NUMBER: _ClassVar[int]
    TRACES_FIELD_NUMBER: _ClassVar[int]
    signature: str
    short_description: str
    library_description: str
    retained_heap_bytes: int
    retained_object_count: int
    traces: _containers.RepeatedScalarFieldContainer[str]
    def __init__(self, signature: _Optional[str] = ..., short_description: _Optional[str] = ..., library_description: _Optional[str] = ..., retained_heap_bytes: _Optional[int] = ..., retained_object_count: _Optional[int] = ..., traces: _Optional[_Iterable[str]] = ...) -> None: ...

class FindLeaksResponse(_message.Message):
    __slots__ = ("application_leaks", "library_leaks", "unreachable_objects", "metadata", "analysis_duration_ms")
    class MetadataEntry(_message.Message):
        __slots__ = ("key", "value")
        KEY_FIELD_NUMBER: _ClassVar[int]
        VALUE_FIELD_NUMBER: _ClassVar[int]
        key: str
        value: str
        def __init__(self, key: _Optional[str] = ..., value: _Optional[str] = ...) -> None: ...
    APPLICATION_LEAKS_FIELD_NUMBER: _ClassVar[int]
    LIBRARY_LEAKS_FIELD_NUMBER: _ClassVar[int]
    UNREACHABLE_OBJECTS_FIELD_NUMBER: _ClassVar[int]
    METADATA_FIELD_NUMBER: _ClassVar[int]
    ANALYSIS_DURATION_MS_FIELD_NUMBER: _ClassVar[int]
    application_leaks: _containers.RepeatedCompositeFieldContainer[HeapLeak]
    library_leaks: _containers.RepeatedCompositeFieldContainer[HeapLeak]
    unreachable_objects: int
    metadata: _containers.ScalarMap[str, str]
    analysis_duration_ms: int
    def __init__(self, application_leaks: _Optional[_Iterable[_Union[HeapLeak, _Mapping]]] = ..., library_leaks: _Optional[_Iterable[_Union[HeapLeak, _Mapping]]] = ..., unreachable_objects: _Optional[int] = ..., metadata: _Optional[_Mapping[str, str]] = ..., analysis_duration_ms: _Optional[int] = ...) -> None: ...

class CpuProfileHeader(_message.Message):
    __slots__ = ("client_connection_id", "size_bytes", "mapping_size_bytes", "timeout_ms", "event", "main_thread_only", "stacks")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    SIZE_BYTES_FIELD_NUMBER: _ClassVar[int]
    MAPPING_SIZE_BYTES_FIELD_NUMBER: _ClassVar[int]
    TIMEOUT_MS_FIELD_NUMBER: _ClassVar[int]
    EVENT_FIELD_NUMBER: _ClassVar[int]
    MAIN_THREAD_ONLY_FIELD_NUMBER: _ClassVar[int]
    STACKS_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    size_bytes: int
    mapping_size_bytes: int
    timeout_ms: int
    event: str
    main_thread_only: bool
    stacks: bool
    def __init__(self, client_connection_id: _Optional[str] = ..., size_bytes: _Optional[int] = ..., mapping_size_bytes: _Optional[int] = ..., timeout_ms: _Optional[int] = ..., event: _Optional[str] = ..., main_thread_only: _Optional[bool] = ..., stacks: _Optional[bool] = ...) -> None: ...

class AnalyzeCpuProfileRequest(_message.Message):
    __slots__ = ("header", "chunk", "mapping_chunk")
    HEADER_FIELD_NUMBER: _ClassVar[int]
    CHUNK_FIELD_NUMBER: _ClassVar[int]
    MAPPING_CHUNK_FIELD_NUMBER: _ClassVar[int]
    header: CpuProfileHeader
    chunk: bytes
    mapping_chunk: bytes
    def __init__(self, header: _Optional[_Union[CpuProfileHeader, _Mapping]] = ..., chunk: _Optional[bytes] = ..., mapping_chunk: _Optional[bytes] = ...) -> None: ...

class CpuProfileFunction(_message.Message):
    __slots__ = ("name", "file", "self_samples", "total_samples", "self_event_count", "total_event_count")
    NAME_FIELD_NUMBER: _ClassVar[int]
    FILE_FIELD_NUMBER: _ClassVar[int]
    SELF_SAMPLES_FIELD_NUMBER: _ClassVar[int]
    TOTAL_SAMPLES_FIELD_NUMBER: _ClassVar[int]
    SELF_EVENT_COUNT_FIELD_NUMBER: _ClassVar[int]
    TOTAL_EVENT_COUNT_FIELD_NUMBER: _ClassVar[int]
    name: str
    file: str
    self_samples: int
    total_samples: int
    self_event_count: int
    total_event_count: int
    def __init__(self, name: _Optional[str] = ..., file: _Optional[str] = ..., self_samples: _Optional[int] = ..., total_samples: _Optional[int] = ..., self_event_count: _Optional[int] = ..., total_event_count: _Optional[int] = ...) -> None: ...

class CpuProfileThread(_message.Message):
    __slots__ = ("thread_id", "process_id", "name", "samples", "event_count")
    THREAD_ID_FIELD_NUMBER: _ClassVar[int]
    PROCESS_ID_FIELD_NUMBER: _ClassVar[int]
    NAME_FIELD_NUMBER: _ClassVar[int]
    SAMPLES_FIELD_NUMBER: _ClassVar[int]
    EVENT_COUNT_FIELD_NUMBER: _ClassVar[int]
    thread_id: int
    process_id: int
    name: str
    samples: int
    event_count: int
    def __init__(self, thread_id: _Optional[int] = ..., process_id: _Optional[int] = ..., name: _Optional[str] = ..., samples: _Optional[int] = ..., event_count: _Optional[int] = ...) -> None: ...

class CpuProfileStack(_message.Message):
    __slots__ = ("thread_id", "functions", "samples", "event_count")
    THREAD_ID_FIELD_NUMBER: _ClassVar[int]
    FUNCTIONS_FIELD_NUMBER: _ClassVar[int]
    SAMPLES_FIELD_NUMBER: _ClassVar[int]
    EVENT_COUNT_FIELD_NUMBER: _ClassVar[int]
    thread_id: int
    functions: _containers.RepeatedScalarFieldContainer[int]
    samples: int
    event_count: int
    def __init__(self, thread_id: _Optional[int] = ..., functions: _Optional[_Iterable[int]] = ..., samples: _Optional[int] = ..., event_count: _Optional[int] = ...) -> None: ...

class AnalyzeCpuProfileResponse(_message.Message):
    __slots__ = ("functions", "threads", "stacks", "event", "events", "samples", "event_count", "lost_samples", "package_name", "android_api", "simpleperf_version")
    FUNCTIONS_FIELD_NUMBER: _ClassVar[int]
    THREADS_FIELD_NUMBER: _ClassVar[int]
    STACKS_FIELD_NUMBER: _ClassVar[int]
    EVENT_FIELD_NUMBER: _ClassVar[int]
    EVENTS_FIELD_NUMBER: _ClassVar[int]
    SAMPLES_FIELD_NUMBER: _ClassVar[int]
    EVENT_COUNT_FIELD_NUMBER: _ClassVar[int]
    LOST_SAMPLES_FIELD_NUMBER: _ClassVar[int]
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    ANDROID_API_FIELD_NUMBER: _ClassVar[int]
    SIMPLEPERF_VERSION_FIELD_NUMBER: _ClassVar[int]
    functions: _containers.RepeatedCompositeFieldContainer[CpuProfileFunction]
    threads: _containers.RepeatedCompositeFieldContainer[CpuProfileThread]
    stacks: _containers.RepeatedCompositeFieldContainer[CpuProfileStack]
    event: str
    events: _containers.RepeatedScalarFieldContainer[str]
    samples: int
    event_count: int
    lost_samples: int
    package_name: str
    android_api: int
    simpleperf_version: str
    def __init__(self, functions: _Optional[_Iterable[_Union[CpuProfileFunction, _Mapping]]] = ..., threads: _Optional[_Iterable[_Union[CpuProfileThread, _Mapping]]] = ..., stacks: _Optional[_Iterable[_Union[CpuProfileStack, _Mapping]]] = ..., event: _Optional[str] = ..., events: _Optional[_Iterable[str]] = ..., samples: _Optional[int] = ..., event_count: _Optional[int] = ..., lost_samples: _Optional[int] = ..., package_name: _Optional[str] = ..., android_api: _Optional[int] = ..., simpleperf_version: _Optional[str] = ...) -> None: ...
