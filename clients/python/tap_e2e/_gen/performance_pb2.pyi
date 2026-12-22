# ruff: noqa
from google.protobuf.internal import containers as _containers
from google.protobuf.internal import enum_type_wrapper as _enum_type_wrapper
from google.protobuf import descriptor as _descriptor
from google.protobuf import message as _message
from collections.abc import Iterable as _Iterable, Mapping as _Mapping
from typing import ClassVar as _ClassVar, Optional as _Optional, Union as _Union

DESCRIPTOR: _descriptor.FileDescriptor

class PerformanceEventKind(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    PERFORMANCE_EVENT_KIND_UNSPECIFIED: _ClassVar[PerformanceEventKind]
    PERFORMANCE_EVENT_PROCESS_STARTED: _ClassVar[PerformanceEventKind]
    PERFORMANCE_EVENT_PROCESS_GONE: _ClassVar[PerformanceEventKind]
    PERFORMANCE_EVENT_FRAMES_MAYBE_MISSED: _ClassVar[PerformanceEventKind]
    PERFORMANCE_EVENT_READ_FAILED: _ClassVar[PerformanceEventKind]
    PERFORMANCE_EVENT_LIMIT_REACHED: _ClassVar[PerformanceEventKind]

class PerformanceSource(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    PERFORMANCE_SOURCE_UNSPECIFIED: _ClassVar[PerformanceSource]
    PERFORMANCE_SOURCE_FRAMES: _ClassVar[PerformanceSource]
    PERFORMANCE_SOURCE_MEMORY: _ClassVar[PerformanceSource]
    PERFORMANCE_SOURCE_PROCESS: _ClassVar[PerformanceSource]

class LaunchReportKind(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    LAUNCH_REPORT_KIND_UNSPECIFIED: _ClassVar[LaunchReportKind]
    LAUNCH_REPORT_KIND_DISPLAYED: _ClassVar[LaunchReportKind]
    LAUNCH_REPORT_KIND_FULLY_DRAWN: _ClassVar[LaunchReportKind]
PERFORMANCE_EVENT_KIND_UNSPECIFIED: PerformanceEventKind
PERFORMANCE_EVENT_PROCESS_STARTED: PerformanceEventKind
PERFORMANCE_EVENT_PROCESS_GONE: PerformanceEventKind
PERFORMANCE_EVENT_FRAMES_MAYBE_MISSED: PerformanceEventKind
PERFORMANCE_EVENT_READ_FAILED: PerformanceEventKind
PERFORMANCE_EVENT_LIMIT_REACHED: PerformanceEventKind
PERFORMANCE_SOURCE_UNSPECIFIED: PerformanceSource
PERFORMANCE_SOURCE_FRAMES: PerformanceSource
PERFORMANCE_SOURCE_MEMORY: PerformanceSource
PERFORMANCE_SOURCE_PROCESS: PerformanceSource
LAUNCH_REPORT_KIND_UNSPECIFIED: LaunchReportKind
LAUNCH_REPORT_KIND_DISPLAYED: LaunchReportKind
LAUNCH_REPORT_KIND_FULLY_DRAWN: LaunchReportKind

class StartPerformanceCaptureRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "package_name", "frames", "frame_interval_ms", "memory_interval_ms", "process_interval_ms", "max_seconds")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    FRAMES_FIELD_NUMBER: _ClassVar[int]
    FRAME_INTERVAL_MS_FIELD_NUMBER: _ClassVar[int]
    MEMORY_INTERVAL_MS_FIELD_NUMBER: _ClassVar[int]
    PROCESS_INTERVAL_MS_FIELD_NUMBER: _ClassVar[int]
    MAX_SECONDS_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    package_name: str
    frames: bool
    frame_interval_ms: int
    memory_interval_ms: int
    process_interval_ms: int
    max_seconds: int
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., package_name: _Optional[str] = ..., frames: _Optional[bool] = ..., frame_interval_ms: _Optional[int] = ..., memory_interval_ms: _Optional[int] = ..., process_interval_ms: _Optional[int] = ..., max_seconds: _Optional[int] = ...) -> None: ...

class StartPerformanceCaptureResponse(_message.Message):
    __slots__ = ("clock_id", "started_monotonic_ns")
    CLOCK_ID_FIELD_NUMBER: _ClassVar[int]
    STARTED_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    clock_id: str
    started_monotonic_ns: int
    def __init__(self, clock_id: _Optional[str] = ..., started_monotonic_ns: _Optional[int] = ...) -> None: ...

class StopPerformanceCaptureRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ...) -> None: ...

class StopPerformanceCaptureResponse(_message.Message):
    __slots__ = ("capture",)
    CAPTURE_FIELD_NUMBER: _ClassVar[int]
    capture: PerformanceCapture
    def __init__(self, capture: _Optional[_Union[PerformanceCapture, _Mapping]] = ...) -> None: ...

class PerformanceCapture(_message.Message):
    __slots__ = ("clock_id", "attached_device_id", "package_name", "started_monotonic_ns", "finished_monotonic_ns", "frames", "windows", "frame_counters", "memory", "process", "events", "device_clock", "display_refresh")
    CLOCK_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    STARTED_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    FINISHED_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    FRAMES_FIELD_NUMBER: _ClassVar[int]
    WINDOWS_FIELD_NUMBER: _ClassVar[int]
    FRAME_COUNTERS_FIELD_NUMBER: _ClassVar[int]
    MEMORY_FIELD_NUMBER: _ClassVar[int]
    PROCESS_FIELD_NUMBER: _ClassVar[int]
    EVENTS_FIELD_NUMBER: _ClassVar[int]
    DEVICE_CLOCK_FIELD_NUMBER: _ClassVar[int]
    DISPLAY_REFRESH_FIELD_NUMBER: _ClassVar[int]
    clock_id: str
    attached_device_id: str
    package_name: str
    started_monotonic_ns: int
    finished_monotonic_ns: int
    frames: _containers.RepeatedCompositeFieldContainer[FrameTiming]
    windows: _containers.RepeatedScalarFieldContainer[str]
    frame_counters: _containers.RepeatedCompositeFieldContainer[FrameCounters]
    memory: _containers.RepeatedCompositeFieldContainer[MemorySample]
    process: _containers.RepeatedCompositeFieldContainer[ProcessSample]
    events: _containers.RepeatedCompositeFieldContainer[PerformanceEvent]
    device_clock: DeviceClockMapping
    display_refresh: _containers.RepeatedCompositeFieldContainer[DisplayRefresh]
    def __init__(self, clock_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., package_name: _Optional[str] = ..., started_monotonic_ns: _Optional[int] = ..., finished_monotonic_ns: _Optional[int] = ..., frames: _Optional[_Iterable[_Union[FrameTiming, _Mapping]]] = ..., windows: _Optional[_Iterable[str]] = ..., frame_counters: _Optional[_Iterable[_Union[FrameCounters, _Mapping]]] = ..., memory: _Optional[_Iterable[_Union[MemorySample, _Mapping]]] = ..., process: _Optional[_Iterable[_Union[ProcessSample, _Mapping]]] = ..., events: _Optional[_Iterable[_Union[PerformanceEvent, _Mapping]]] = ..., device_clock: _Optional[_Union[DeviceClockMapping, _Mapping]] = ..., display_refresh: _Optional[_Iterable[_Union[DisplayRefresh, _Mapping]]] = ...) -> None: ...

class DisplayRefresh(_message.Message):
    __slots__ = ("host_monotonic_ns", "refresh_period_ns")
    HOST_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    REFRESH_PERIOD_NS_FIELD_NUMBER: _ClassVar[int]
    host_monotonic_ns: int
    refresh_period_ns: int
    def __init__(self, host_monotonic_ns: _Optional[int] = ..., refresh_period_ns: _Optional[int] = ...) -> None: ...

class FrameTiming(_message.Message):
    __slots__ = ("pid", "window", "flags", "intended_vsync_ns", "vsync_ns", "oldest_input_event_ns", "newest_input_event_ns", "handle_input_start_ns", "animation_start_ns", "perform_traversals_start_ns", "draw_start_ns", "sync_queued_ns", "sync_start_ns", "issue_draw_commands_start_ns", "swap_buffers_ns", "frame_completed_ns", "frame_deadline_ns", "gpu_completed_ns", "swap_buffers_completed_ns", "display_present_time_ns", "dequeue_buffer_duration_ns", "queue_buffer_duration_ns", "command_submission_completed_ns", "host_monotonic_ns", "vsync_id", "input_event_id", "frame_start_ns", "frame_interval_ns")
    PID_FIELD_NUMBER: _ClassVar[int]
    WINDOW_FIELD_NUMBER: _ClassVar[int]
    FLAGS_FIELD_NUMBER: _ClassVar[int]
    INTENDED_VSYNC_NS_FIELD_NUMBER: _ClassVar[int]
    VSYNC_NS_FIELD_NUMBER: _ClassVar[int]
    OLDEST_INPUT_EVENT_NS_FIELD_NUMBER: _ClassVar[int]
    NEWEST_INPUT_EVENT_NS_FIELD_NUMBER: _ClassVar[int]
    HANDLE_INPUT_START_NS_FIELD_NUMBER: _ClassVar[int]
    ANIMATION_START_NS_FIELD_NUMBER: _ClassVar[int]
    PERFORM_TRAVERSALS_START_NS_FIELD_NUMBER: _ClassVar[int]
    DRAW_START_NS_FIELD_NUMBER: _ClassVar[int]
    SYNC_QUEUED_NS_FIELD_NUMBER: _ClassVar[int]
    SYNC_START_NS_FIELD_NUMBER: _ClassVar[int]
    ISSUE_DRAW_COMMANDS_START_NS_FIELD_NUMBER: _ClassVar[int]
    SWAP_BUFFERS_NS_FIELD_NUMBER: _ClassVar[int]
    FRAME_COMPLETED_NS_FIELD_NUMBER: _ClassVar[int]
    FRAME_DEADLINE_NS_FIELD_NUMBER: _ClassVar[int]
    GPU_COMPLETED_NS_FIELD_NUMBER: _ClassVar[int]
    SWAP_BUFFERS_COMPLETED_NS_FIELD_NUMBER: _ClassVar[int]
    DISPLAY_PRESENT_TIME_NS_FIELD_NUMBER: _ClassVar[int]
    DEQUEUE_BUFFER_DURATION_NS_FIELD_NUMBER: _ClassVar[int]
    QUEUE_BUFFER_DURATION_NS_FIELD_NUMBER: _ClassVar[int]
    COMMAND_SUBMISSION_COMPLETED_NS_FIELD_NUMBER: _ClassVar[int]
    HOST_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    VSYNC_ID_FIELD_NUMBER: _ClassVar[int]
    INPUT_EVENT_ID_FIELD_NUMBER: _ClassVar[int]
    FRAME_START_NS_FIELD_NUMBER: _ClassVar[int]
    FRAME_INTERVAL_NS_FIELD_NUMBER: _ClassVar[int]
    pid: int
    window: int
    flags: int
    intended_vsync_ns: int
    vsync_ns: int
    oldest_input_event_ns: int
    newest_input_event_ns: int
    handle_input_start_ns: int
    animation_start_ns: int
    perform_traversals_start_ns: int
    draw_start_ns: int
    sync_queued_ns: int
    sync_start_ns: int
    issue_draw_commands_start_ns: int
    swap_buffers_ns: int
    frame_completed_ns: int
    frame_deadline_ns: int
    gpu_completed_ns: int
    swap_buffers_completed_ns: int
    display_present_time_ns: int
    dequeue_buffer_duration_ns: int
    queue_buffer_duration_ns: int
    command_submission_completed_ns: int
    host_monotonic_ns: int
    vsync_id: int
    input_event_id: int
    frame_start_ns: int
    frame_interval_ns: int
    def __init__(self, pid: _Optional[int] = ..., window: _Optional[int] = ..., flags: _Optional[int] = ..., intended_vsync_ns: _Optional[int] = ..., vsync_ns: _Optional[int] = ..., oldest_input_event_ns: _Optional[int] = ..., newest_input_event_ns: _Optional[int] = ..., handle_input_start_ns: _Optional[int] = ..., animation_start_ns: _Optional[int] = ..., perform_traversals_start_ns: _Optional[int] = ..., draw_start_ns: _Optional[int] = ..., sync_queued_ns: _Optional[int] = ..., sync_start_ns: _Optional[int] = ..., issue_draw_commands_start_ns: _Optional[int] = ..., swap_buffers_ns: _Optional[int] = ..., frame_completed_ns: _Optional[int] = ..., frame_deadline_ns: _Optional[int] = ..., gpu_completed_ns: _Optional[int] = ..., swap_buffers_completed_ns: _Optional[int] = ..., display_present_time_ns: _Optional[int] = ..., dequeue_buffer_duration_ns: _Optional[int] = ..., queue_buffer_duration_ns: _Optional[int] = ..., command_submission_completed_ns: _Optional[int] = ..., host_monotonic_ns: _Optional[int] = ..., vsync_id: _Optional[int] = ..., input_event_id: _Optional[int] = ..., frame_start_ns: _Optional[int] = ..., frame_interval_ns: _Optional[int] = ...) -> None: ...

class FrameCounters(_message.Message):
    __slots__ = ("pid", "host_monotonic_ns", "total_frames", "janky_frames", "fields")
    class FieldsEntry(_message.Message):
        __slots__ = ("key", "value")
        KEY_FIELD_NUMBER: _ClassVar[int]
        VALUE_FIELD_NUMBER: _ClassVar[int]
        key: str
        value: str
        def __init__(self, key: _Optional[str] = ..., value: _Optional[str] = ...) -> None: ...
    PID_FIELD_NUMBER: _ClassVar[int]
    HOST_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    TOTAL_FRAMES_FIELD_NUMBER: _ClassVar[int]
    JANKY_FRAMES_FIELD_NUMBER: _ClassVar[int]
    FIELDS_FIELD_NUMBER: _ClassVar[int]
    pid: int
    host_monotonic_ns: int
    total_frames: int
    janky_frames: int
    fields: _containers.ScalarMap[str, str]
    def __init__(self, pid: _Optional[int] = ..., host_monotonic_ns: _Optional[int] = ..., total_frames: _Optional[int] = ..., janky_frames: _Optional[int] = ..., fields: _Optional[_Mapping[str, str]] = ...) -> None: ...

class MemorySample(_message.Message):
    __slots__ = ("host_monotonic_ns", "pid", "java_heap_kb", "native_heap_kb", "code_kb", "stack_kb", "graphics_kb", "private_other_kb", "system_kb", "total_pss_kb", "total_swap_pss_kb", "total_rss_kb", "views", "view_roots", "app_contexts", "activities", "fields")
    class FieldsEntry(_message.Message):
        __slots__ = ("key", "value")
        KEY_FIELD_NUMBER: _ClassVar[int]
        VALUE_FIELD_NUMBER: _ClassVar[int]
        key: str
        value: int
        def __init__(self, key: _Optional[str] = ..., value: _Optional[int] = ...) -> None: ...
    HOST_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    PID_FIELD_NUMBER: _ClassVar[int]
    JAVA_HEAP_KB_FIELD_NUMBER: _ClassVar[int]
    NATIVE_HEAP_KB_FIELD_NUMBER: _ClassVar[int]
    CODE_KB_FIELD_NUMBER: _ClassVar[int]
    STACK_KB_FIELD_NUMBER: _ClassVar[int]
    GRAPHICS_KB_FIELD_NUMBER: _ClassVar[int]
    PRIVATE_OTHER_KB_FIELD_NUMBER: _ClassVar[int]
    SYSTEM_KB_FIELD_NUMBER: _ClassVar[int]
    TOTAL_PSS_KB_FIELD_NUMBER: _ClassVar[int]
    TOTAL_SWAP_PSS_KB_FIELD_NUMBER: _ClassVar[int]
    TOTAL_RSS_KB_FIELD_NUMBER: _ClassVar[int]
    VIEWS_FIELD_NUMBER: _ClassVar[int]
    VIEW_ROOTS_FIELD_NUMBER: _ClassVar[int]
    APP_CONTEXTS_FIELD_NUMBER: _ClassVar[int]
    ACTIVITIES_FIELD_NUMBER: _ClassVar[int]
    FIELDS_FIELD_NUMBER: _ClassVar[int]
    host_monotonic_ns: int
    pid: int
    java_heap_kb: int
    native_heap_kb: int
    code_kb: int
    stack_kb: int
    graphics_kb: int
    private_other_kb: int
    system_kb: int
    total_pss_kb: int
    total_swap_pss_kb: int
    total_rss_kb: int
    views: int
    view_roots: int
    app_contexts: int
    activities: int
    fields: _containers.ScalarMap[str, int]
    def __init__(self, host_monotonic_ns: _Optional[int] = ..., pid: _Optional[int] = ..., java_heap_kb: _Optional[int] = ..., native_heap_kb: _Optional[int] = ..., code_kb: _Optional[int] = ..., stack_kb: _Optional[int] = ..., graphics_kb: _Optional[int] = ..., private_other_kb: _Optional[int] = ..., system_kb: _Optional[int] = ..., total_pss_kb: _Optional[int] = ..., total_swap_pss_kb: _Optional[int] = ..., total_rss_kb: _Optional[int] = ..., views: _Optional[int] = ..., view_roots: _Optional[int] = ..., app_contexts: _Optional[int] = ..., activities: _Optional[int] = ..., fields: _Optional[_Mapping[str, int]] = ...) -> None: ...

class ProcessSample(_message.Message):
    __slots__ = ("host_monotonic_ns", "pid", "user_ticks", "system_ticks", "ticks_per_second", "threads", "rss_kb", "rss_anon_kb", "rss_file_kb", "rss_shmem_kb", "swap_kb")
    HOST_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    PID_FIELD_NUMBER: _ClassVar[int]
    USER_TICKS_FIELD_NUMBER: _ClassVar[int]
    SYSTEM_TICKS_FIELD_NUMBER: _ClassVar[int]
    TICKS_PER_SECOND_FIELD_NUMBER: _ClassVar[int]
    THREADS_FIELD_NUMBER: _ClassVar[int]
    RSS_KB_FIELD_NUMBER: _ClassVar[int]
    RSS_ANON_KB_FIELD_NUMBER: _ClassVar[int]
    RSS_FILE_KB_FIELD_NUMBER: _ClassVar[int]
    RSS_SHMEM_KB_FIELD_NUMBER: _ClassVar[int]
    SWAP_KB_FIELD_NUMBER: _ClassVar[int]
    host_monotonic_ns: int
    pid: int
    user_ticks: int
    system_ticks: int
    ticks_per_second: int
    threads: int
    rss_kb: int
    rss_anon_kb: int
    rss_file_kb: int
    rss_shmem_kb: int
    swap_kb: int
    def __init__(self, host_monotonic_ns: _Optional[int] = ..., pid: _Optional[int] = ..., user_ticks: _Optional[int] = ..., system_ticks: _Optional[int] = ..., ticks_per_second: _Optional[int] = ..., threads: _Optional[int] = ..., rss_kb: _Optional[int] = ..., rss_anon_kb: _Optional[int] = ..., rss_file_kb: _Optional[int] = ..., rss_shmem_kb: _Optional[int] = ..., swap_kb: _Optional[int] = ...) -> None: ...

class PerformanceEvent(_message.Message):
    __slots__ = ("kind", "source", "host_monotonic_ns", "pid", "detail")
    KIND_FIELD_NUMBER: _ClassVar[int]
    SOURCE_FIELD_NUMBER: _ClassVar[int]
    HOST_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    PID_FIELD_NUMBER: _ClassVar[int]
    DETAIL_FIELD_NUMBER: _ClassVar[int]
    kind: PerformanceEventKind
    source: PerformanceSource
    host_monotonic_ns: int
    pid: int
    detail: str
    def __init__(self, kind: _Optional[_Union[PerformanceEventKind, str]] = ..., source: _Optional[_Union[PerformanceSource, str]] = ..., host_monotonic_ns: _Optional[int] = ..., pid: _Optional[int] = ..., detail: _Optional[str] = ...) -> None: ...

class DeviceClockMapping(_message.Message):
    __slots__ = ("device_minus_host_ns", "uncertainty_ns", "drift_ns")
    DEVICE_MINUS_HOST_NS_FIELD_NUMBER: _ClassVar[int]
    UNCERTAINTY_NS_FIELD_NUMBER: _ClassVar[int]
    DRIFT_NS_FIELD_NUMBER: _ClassVar[int]
    device_minus_host_ns: int
    uncertainty_ns: int
    drift_ns: int
    def __init__(self, device_minus_host_ns: _Optional[int] = ..., uncertainty_ns: _Optional[int] = ..., drift_ns: _Optional[int] = ...) -> None: ...

class LaunchTiming(_message.Message):
    __slots__ = ("status", "launch_state", "total_time_ms", "wait_time_ms", "this_time_ms", "clock_id", "started_monotonic_ns", "finished_monotonic_ns")
    STATUS_FIELD_NUMBER: _ClassVar[int]
    LAUNCH_STATE_FIELD_NUMBER: _ClassVar[int]
    TOTAL_TIME_MS_FIELD_NUMBER: _ClassVar[int]
    WAIT_TIME_MS_FIELD_NUMBER: _ClassVar[int]
    THIS_TIME_MS_FIELD_NUMBER: _ClassVar[int]
    CLOCK_ID_FIELD_NUMBER: _ClassVar[int]
    STARTED_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    FINISHED_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    status: str
    launch_state: str
    total_time_ms: int
    wait_time_ms: int
    this_time_ms: int
    clock_id: str
    started_monotonic_ns: int
    finished_monotonic_ns: int
    def __init__(self, status: _Optional[str] = ..., launch_state: _Optional[str] = ..., total_time_ms: _Optional[int] = ..., wait_time_ms: _Optional[int] = ..., this_time_ms: _Optional[int] = ..., clock_id: _Optional[str] = ..., started_monotonic_ns: _Optional[int] = ..., finished_monotonic_ns: _Optional[int] = ...) -> None: ...

class LaunchReport(_message.Message):
    __slots__ = ("kind", "package_name", "activity", "duration_ms", "device_monotonic_ns", "host_monotonic_ns")
    KIND_FIELD_NUMBER: _ClassVar[int]
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    ACTIVITY_FIELD_NUMBER: _ClassVar[int]
    DURATION_MS_FIELD_NUMBER: _ClassVar[int]
    DEVICE_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    HOST_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    kind: LaunchReportKind
    package_name: str
    activity: str
    duration_ms: int
    device_monotonic_ns: int
    host_monotonic_ns: int
    def __init__(self, kind: _Optional[_Union[LaunchReportKind, str]] = ..., package_name: _Optional[str] = ..., activity: _Optional[str] = ..., duration_ms: _Optional[int] = ..., device_monotonic_ns: _Optional[int] = ..., host_monotonic_ns: _Optional[int] = ...) -> None: ...

class DumpHeapRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "package_name", "collect_garbage")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    COLLECT_GARBAGE_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    package_name: str
    collect_garbage: bool
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., package_name: _Optional[str] = ..., collect_garbage: _Optional[bool] = ...) -> None: ...

class DumpHeapResponse(_message.Message):
    __slots__ = ("chunk", "result")
    CHUNK_FIELD_NUMBER: _ClassVar[int]
    RESULT_FIELD_NUMBER: _ClassVar[int]
    chunk: bytes
    result: HeapDumpResult
    def __init__(self, chunk: _Optional[bytes] = ..., result: _Optional[_Union[HeapDumpResult, _Mapping]] = ...) -> None: ...

class HeapDumpResult(_message.Message):
    __slots__ = ("clock_id", "attached_device_id", "package_name", "pid", "started_monotonic_ns", "finished_monotonic_ns", "size_bytes", "sha256", "format")
    CLOCK_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    PID_FIELD_NUMBER: _ClassVar[int]
    STARTED_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    FINISHED_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    SIZE_BYTES_FIELD_NUMBER: _ClassVar[int]
    SHA256_FIELD_NUMBER: _ClassVar[int]
    FORMAT_FIELD_NUMBER: _ClassVar[int]
    clock_id: str
    attached_device_id: str
    package_name: str
    pid: int
    started_monotonic_ns: int
    finished_monotonic_ns: int
    size_bytes: int
    sha256: str
    format: str
    def __init__(self, clock_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., package_name: _Optional[str] = ..., pid: _Optional[int] = ..., started_monotonic_ns: _Optional[int] = ..., finished_monotonic_ns: _Optional[int] = ..., size_bytes: _Optional[int] = ..., sha256: _Optional[str] = ..., format: _Optional[str] = ...) -> None: ...

class StartSystemTraceRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "built_in", "config_text")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    BUILT_IN_FIELD_NUMBER: _ClassVar[int]
    CONFIG_TEXT_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    built_in: BuiltInTraceConfig
    config_text: str
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., built_in: _Optional[_Union[BuiltInTraceConfig, _Mapping]] = ..., config_text: _Optional[str] = ...) -> None: ...

class BuiltInTraceConfig(_message.Message):
    __slots__ = ("app_packages", "atrace_categories", "buffer_size_kb", "max_seconds", "native_heap_packages", "native_heap_sampling_bytes", "java_heap_packages")
    APP_PACKAGES_FIELD_NUMBER: _ClassVar[int]
    ATRACE_CATEGORIES_FIELD_NUMBER: _ClassVar[int]
    BUFFER_SIZE_KB_FIELD_NUMBER: _ClassVar[int]
    MAX_SECONDS_FIELD_NUMBER: _ClassVar[int]
    NATIVE_HEAP_PACKAGES_FIELD_NUMBER: _ClassVar[int]
    NATIVE_HEAP_SAMPLING_BYTES_FIELD_NUMBER: _ClassVar[int]
    JAVA_HEAP_PACKAGES_FIELD_NUMBER: _ClassVar[int]
    app_packages: _containers.RepeatedScalarFieldContainer[str]
    atrace_categories: _containers.RepeatedScalarFieldContainer[str]
    buffer_size_kb: int
    max_seconds: int
    native_heap_packages: _containers.RepeatedScalarFieldContainer[str]
    native_heap_sampling_bytes: int
    java_heap_packages: _containers.RepeatedScalarFieldContainer[str]
    def __init__(self, app_packages: _Optional[_Iterable[str]] = ..., atrace_categories: _Optional[_Iterable[str]] = ..., buffer_size_kb: _Optional[int] = ..., max_seconds: _Optional[int] = ..., native_heap_packages: _Optional[_Iterable[str]] = ..., native_heap_sampling_bytes: _Optional[int] = ..., java_heap_packages: _Optional[_Iterable[str]] = ...) -> None: ...

class StartSystemTraceResponse(_message.Message):
    __slots__ = ("clock_id", "started_monotonic_ns", "config_text")
    CLOCK_ID_FIELD_NUMBER: _ClassVar[int]
    STARTED_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    CONFIG_TEXT_FIELD_NUMBER: _ClassVar[int]
    clock_id: str
    started_monotonic_ns: int
    config_text: str
    def __init__(self, clock_id: _Optional[str] = ..., started_monotonic_ns: _Optional[int] = ..., config_text: _Optional[str] = ...) -> None: ...

class StopSystemTraceRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ...) -> None: ...

class StopSystemTraceResponse(_message.Message):
    __slots__ = ("chunk", "result")
    CHUNK_FIELD_NUMBER: _ClassVar[int]
    RESULT_FIELD_NUMBER: _ClassVar[int]
    chunk: bytes
    result: SystemTraceResult
    def __init__(self, chunk: _Optional[bytes] = ..., result: _Optional[_Union[SystemTraceResult, _Mapping]] = ...) -> None: ...

class SystemTraceResult(_message.Message):
    __slots__ = ("clock_id", "attached_device_id", "started_monotonic_ns", "finished_monotonic_ns", "size_bytes", "sha256", "format", "perfetto_output", "ended_before_stop", "device_clock")
    CLOCK_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    STARTED_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    FINISHED_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    SIZE_BYTES_FIELD_NUMBER: _ClassVar[int]
    SHA256_FIELD_NUMBER: _ClassVar[int]
    FORMAT_FIELD_NUMBER: _ClassVar[int]
    PERFETTO_OUTPUT_FIELD_NUMBER: _ClassVar[int]
    ENDED_BEFORE_STOP_FIELD_NUMBER: _ClassVar[int]
    DEVICE_CLOCK_FIELD_NUMBER: _ClassVar[int]
    clock_id: str
    attached_device_id: str
    started_monotonic_ns: int
    finished_monotonic_ns: int
    size_bytes: int
    sha256: str
    format: str
    perfetto_output: str
    ended_before_stop: bool
    device_clock: DeviceClockMapping
    def __init__(self, clock_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., started_monotonic_ns: _Optional[int] = ..., finished_monotonic_ns: _Optional[int] = ..., size_bytes: _Optional[int] = ..., sha256: _Optional[str] = ..., format: _Optional[str] = ..., perfetto_output: _Optional[str] = ..., ended_before_stop: _Optional[bool] = ..., device_clock: _Optional[_Union[DeviceClockMapping, _Mapping]] = ...) -> None: ...

class StartAppProfileRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "package_name", "cpu_sampling", "method_trace")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    CPU_SAMPLING_FIELD_NUMBER: _ClassVar[int]
    METHOD_TRACE_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    package_name: str
    cpu_sampling: CpuSamplingConfig
    method_trace: MethodTraceConfig
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., package_name: _Optional[str] = ..., cpu_sampling: _Optional[_Union[CpuSamplingConfig, _Mapping]] = ..., method_trace: _Optional[_Union[MethodTraceConfig, _Mapping]] = ...) -> None: ...

class CpuSamplingConfig(_message.Message):
    __slots__ = ("frequency_hz", "event", "call_graph", "max_seconds")
    class CallGraph(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
        __slots__ = ()
        CALL_GRAPH_UNSPECIFIED: _ClassVar[CpuSamplingConfig.CallGraph]
        CALL_GRAPH_DWARF: _ClassVar[CpuSamplingConfig.CallGraph]
        CALL_GRAPH_FRAME_POINTER: _ClassVar[CpuSamplingConfig.CallGraph]
        CALL_GRAPH_NONE: _ClassVar[CpuSamplingConfig.CallGraph]
    CALL_GRAPH_UNSPECIFIED: CpuSamplingConfig.CallGraph
    CALL_GRAPH_DWARF: CpuSamplingConfig.CallGraph
    CALL_GRAPH_FRAME_POINTER: CpuSamplingConfig.CallGraph
    CALL_GRAPH_NONE: CpuSamplingConfig.CallGraph
    FREQUENCY_HZ_FIELD_NUMBER: _ClassVar[int]
    EVENT_FIELD_NUMBER: _ClassVar[int]
    CALL_GRAPH_FIELD_NUMBER: _ClassVar[int]
    MAX_SECONDS_FIELD_NUMBER: _ClassVar[int]
    frequency_hz: int
    event: str
    call_graph: CpuSamplingConfig.CallGraph
    max_seconds: int
    def __init__(self, frequency_hz: _Optional[int] = ..., event: _Optional[str] = ..., call_graph: _Optional[_Union[CpuSamplingConfig.CallGraph, str]] = ..., max_seconds: _Optional[int] = ...) -> None: ...

class MethodTraceConfig(_message.Message):
    __slots__ = ("sampling_interval_us", "every_call")
    SAMPLING_INTERVAL_US_FIELD_NUMBER: _ClassVar[int]
    EVERY_CALL_FIELD_NUMBER: _ClassVar[int]
    sampling_interval_us: int
    every_call: bool
    def __init__(self, sampling_interval_us: _Optional[int] = ..., every_call: _Optional[bool] = ...) -> None: ...

class StartAppProfileResponse(_message.Message):
    __slots__ = ("clock_id", "started_monotonic_ns", "pid")
    CLOCK_ID_FIELD_NUMBER: _ClassVar[int]
    STARTED_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    PID_FIELD_NUMBER: _ClassVar[int]
    clock_id: str
    started_monotonic_ns: int
    pid: int
    def __init__(self, clock_id: _Optional[str] = ..., started_monotonic_ns: _Optional[int] = ..., pid: _Optional[int] = ...) -> None: ...

class StopAppProfileRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ...) -> None: ...

class StopAppProfileResponse(_message.Message):
    __slots__ = ("chunk", "result")
    CHUNK_FIELD_NUMBER: _ClassVar[int]
    RESULT_FIELD_NUMBER: _ClassVar[int]
    chunk: bytes
    result: AppProfileResult
    def __init__(self, chunk: _Optional[bytes] = ..., result: _Optional[_Union[AppProfileResult, _Mapping]] = ...) -> None: ...

class AppProfileResult(_message.Message):
    __slots__ = ("clock_id", "attached_device_id", "package_name", "started_monotonic_ns", "finished_monotonic_ns", "size_bytes", "sha256", "format", "profiler_output", "ended_before_stop")
    CLOCK_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    STARTED_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    FINISHED_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    SIZE_BYTES_FIELD_NUMBER: _ClassVar[int]
    SHA256_FIELD_NUMBER: _ClassVar[int]
    FORMAT_FIELD_NUMBER: _ClassVar[int]
    PROFILER_OUTPUT_FIELD_NUMBER: _ClassVar[int]
    ENDED_BEFORE_STOP_FIELD_NUMBER: _ClassVar[int]
    clock_id: str
    attached_device_id: str
    package_name: str
    started_monotonic_ns: int
    finished_monotonic_ns: int
    size_bytes: int
    sha256: str
    format: str
    profiler_output: str
    ended_before_stop: bool
    def __init__(self, clock_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., package_name: _Optional[str] = ..., started_monotonic_ns: _Optional[int] = ..., finished_monotonic_ns: _Optional[int] = ..., size_bytes: _Optional[int] = ..., sha256: _Optional[str] = ..., format: _Optional[str] = ..., profiler_output: _Optional[str] = ..., ended_before_stop: _Optional[bool] = ...) -> None: ...
