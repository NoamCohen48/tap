# ruff: noqa
from . import app_pb2 as _app_pb2
from google.protobuf.internal import containers as _containers
from google.protobuf.internal import enum_type_wrapper as _enum_type_wrapper
from google.protobuf import descriptor as _descriptor
from google.protobuf import message as _message
from collections.abc import Iterable as _Iterable, Mapping as _Mapping
from typing import ClassVar as _ClassVar, Optional as _Optional, Union as _Union

DESCRIPTOR: _descriptor.FileDescriptor

class AndroidJobState(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    ANDROID_JOB_STATE_UNSPECIFIED: _ClassVar[AndroidJobState]
    ANDROID_JOB_STATE_WAITING: _ClassVar[AndroidJobState]
    ANDROID_JOB_STATE_READY: _ClassVar[AndroidJobState]
    ANDROID_JOB_STATE_PENDING: _ClassVar[AndroidJobState]
    ANDROID_JOB_STATE_RUNNING: _ClassVar[AndroidJobState]

class AndroidAlarmType(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    ANDROID_ALARM_TYPE_UNSPECIFIED: _ClassVar[AndroidAlarmType]
    ANDROID_ALARM_TYPE_RTC_WAKEUP: _ClassVar[AndroidAlarmType]
    ANDROID_ALARM_TYPE_RTC: _ClassVar[AndroidAlarmType]
    ANDROID_ALARM_TYPE_ELAPSED_REALTIME_WAKEUP: _ClassVar[AndroidAlarmType]
    ANDROID_ALARM_TYPE_ELAPSED_REALTIME: _ClassVar[AndroidAlarmType]

class StandbyBucket(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    STANDBY_BUCKET_UNSPECIFIED: _ClassVar[StandbyBucket]
    STANDBY_BUCKET_ACTIVE: _ClassVar[StandbyBucket]
    STANDBY_BUCKET_WORKING_SET: _ClassVar[StandbyBucket]
    STANDBY_BUCKET_FREQUENT: _ClassVar[StandbyBucket]
    STANDBY_BUCKET_RARE: _ClassVar[StandbyBucket]
    STANDBY_BUCKET_RESTRICTED: _ClassVar[StandbyBucket]

class TrimMemoryLevel(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    TRIM_MEMORY_LEVEL_UNSPECIFIED: _ClassVar[TrimMemoryLevel]
    TRIM_MEMORY_LEVEL_HIDDEN: _ClassVar[TrimMemoryLevel]
    TRIM_MEMORY_LEVEL_RUNNING_MODERATE: _ClassVar[TrimMemoryLevel]
    TRIM_MEMORY_LEVEL_RUNNING_LOW: _ClassVar[TrimMemoryLevel]
    TRIM_MEMORY_LEVEL_RUNNING_CRITICAL: _ClassVar[TrimMemoryLevel]
    TRIM_MEMORY_LEVEL_BACKGROUND: _ClassVar[TrimMemoryLevel]
    TRIM_MEMORY_LEVEL_MODERATE: _ClassVar[TrimMemoryLevel]
    TRIM_MEMORY_LEVEL_COMPLETE: _ClassVar[TrimMemoryLevel]

class AndroidIntentFlag(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    ANDROID_INTENT_FLAG_UNSPECIFIED: _ClassVar[AndroidIntentFlag]
    ANDROID_INTENT_FLAG_NEW_TASK: _ClassVar[AndroidIntentFlag]
    ANDROID_INTENT_FLAG_CLEAR_TASK: _ClassVar[AndroidIntentFlag]
    ANDROID_INTENT_FLAG_CLEAR_TOP: _ClassVar[AndroidIntentFlag]
    ANDROID_INTENT_FLAG_SINGLE_TOP: _ClassVar[AndroidIntentFlag]
    ANDROID_INTENT_FLAG_NO_HISTORY: _ClassVar[AndroidIntentFlag]
    ANDROID_INTENT_FLAG_GRANT_READ_URI_PERMISSION: _ClassVar[AndroidIntentFlag]
    ANDROID_INTENT_FLAG_INCLUDE_STOPPED_PACKAGES: _ClassVar[AndroidIntentFlag]
ANDROID_JOB_STATE_UNSPECIFIED: AndroidJobState
ANDROID_JOB_STATE_WAITING: AndroidJobState
ANDROID_JOB_STATE_READY: AndroidJobState
ANDROID_JOB_STATE_PENDING: AndroidJobState
ANDROID_JOB_STATE_RUNNING: AndroidJobState
ANDROID_ALARM_TYPE_UNSPECIFIED: AndroidAlarmType
ANDROID_ALARM_TYPE_RTC_WAKEUP: AndroidAlarmType
ANDROID_ALARM_TYPE_RTC: AndroidAlarmType
ANDROID_ALARM_TYPE_ELAPSED_REALTIME_WAKEUP: AndroidAlarmType
ANDROID_ALARM_TYPE_ELAPSED_REALTIME: AndroidAlarmType
STANDBY_BUCKET_UNSPECIFIED: StandbyBucket
STANDBY_BUCKET_ACTIVE: StandbyBucket
STANDBY_BUCKET_WORKING_SET: StandbyBucket
STANDBY_BUCKET_FREQUENT: StandbyBucket
STANDBY_BUCKET_RARE: StandbyBucket
STANDBY_BUCKET_RESTRICTED: StandbyBucket
TRIM_MEMORY_LEVEL_UNSPECIFIED: TrimMemoryLevel
TRIM_MEMORY_LEVEL_HIDDEN: TrimMemoryLevel
TRIM_MEMORY_LEVEL_RUNNING_MODERATE: TrimMemoryLevel
TRIM_MEMORY_LEVEL_RUNNING_LOW: TrimMemoryLevel
TRIM_MEMORY_LEVEL_RUNNING_CRITICAL: TrimMemoryLevel
TRIM_MEMORY_LEVEL_BACKGROUND: TrimMemoryLevel
TRIM_MEMORY_LEVEL_MODERATE: TrimMemoryLevel
TRIM_MEMORY_LEVEL_COMPLETE: TrimMemoryLevel
ANDROID_INTENT_FLAG_UNSPECIFIED: AndroidIntentFlag
ANDROID_INTENT_FLAG_NEW_TASK: AndroidIntentFlag
ANDROID_INTENT_FLAG_CLEAR_TASK: AndroidIntentFlag
ANDROID_INTENT_FLAG_CLEAR_TOP: AndroidIntentFlag
ANDROID_INTENT_FLAG_SINGLE_TOP: AndroidIntentFlag
ANDROID_INTENT_FLAG_NO_HISTORY: AndroidIntentFlag
ANDROID_INTENT_FLAG_GRANT_READ_URI_PERMISSION: AndroidIntentFlag
ANDROID_INTENT_FLAG_INCLUDE_STOPPED_PACKAGES: AndroidIntentFlag

class ActivityStackRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ...) -> None: ...

class ActivityStackResponse(_message.Message):
    __slots__ = ("tasks",)
    TASKS_FIELD_NUMBER: _ClassVar[int]
    tasks: _containers.RepeatedCompositeFieldContainer[AndroidTask]
    def __init__(self, tasks: _Optional[_Iterable[_Union[AndroidTask, _Mapping]]] = ...) -> None: ...

class AndroidTask(_message.Message):
    __slots__ = ("task_id", "display_id", "activities")
    TASK_ID_FIELD_NUMBER: _ClassVar[int]
    DISPLAY_ID_FIELD_NUMBER: _ClassVar[int]
    ACTIVITIES_FIELD_NUMBER: _ClassVar[int]
    task_id: int
    display_id: int
    activities: _containers.RepeatedCompositeFieldContainer[AndroidActivity]
    def __init__(self, task_id: _Optional[int] = ..., display_id: _Optional[int] = ..., activities: _Optional[_Iterable[_Union[AndroidActivity, _Mapping]]] = ...) -> None: ...

class AndroidComponent(_message.Message):
    __slots__ = ("package_name", "class_name")
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    CLASS_NAME_FIELD_NUMBER: _ClassVar[int]
    package_name: str
    class_name: str
    def __init__(self, package_name: _Optional[str] = ..., class_name: _Optional[str] = ...) -> None: ...

class AndroidActivity(_message.Message):
    __slots__ = ("component", "user_id", "state")
    COMPONENT_FIELD_NUMBER: _ClassVar[int]
    USER_ID_FIELD_NUMBER: _ClassVar[int]
    STATE_FIELD_NUMBER: _ClassVar[int]
    component: AndroidComponent
    user_id: int
    state: str
    def __init__(self, component: _Optional[_Union[AndroidComponent, _Mapping]] = ..., user_id: _Optional[int] = ..., state: _Optional[str] = ...) -> None: ...

class FragmentStackRequest(_message.Message):
    __slots__ = ("app",)
    APP_FIELD_NUMBER: _ClassVar[int]
    app: _app_pb2.AppTarget
    def __init__(self, app: _Optional[_Union[_app_pb2.AppTarget, _Mapping]] = ...) -> None: ...

class FragmentStackResponse(_message.Message):
    __slots__ = ("activities",)
    ACTIVITIES_FIELD_NUMBER: _ClassVar[int]
    activities: _containers.RepeatedCompositeFieldContainer[AndroidActivityFragments]
    def __init__(self, activities: _Optional[_Iterable[_Union[AndroidActivityFragments, _Mapping]]] = ...) -> None: ...

class AndroidActivityFragments(_message.Message):
    __slots__ = ("component", "task_id", "user_id", "loaded", "fragment_manager")
    COMPONENT_FIELD_NUMBER: _ClassVar[int]
    TASK_ID_FIELD_NUMBER: _ClassVar[int]
    USER_ID_FIELD_NUMBER: _ClassVar[int]
    LOADED_FIELD_NUMBER: _ClassVar[int]
    FRAGMENT_MANAGER_FIELD_NUMBER: _ClassVar[int]
    component: AndroidComponent
    task_id: int
    user_id: int
    loaded: bool
    fragment_manager: AndroidFragmentManager
    def __init__(self, component: _Optional[_Union[AndroidComponent, _Mapping]] = ..., task_id: _Optional[int] = ..., user_id: _Optional[int] = ..., loaded: _Optional[bool] = ..., fragment_manager: _Optional[_Union[AndroidFragmentManager, _Mapping]] = ...) -> None: ...

class AndroidFragmentManager(_message.Message):
    __slots__ = ("fragments", "back_stack")
    FRAGMENTS_FIELD_NUMBER: _ClassVar[int]
    BACK_STACK_FIELD_NUMBER: _ClassVar[int]
    fragments: _containers.RepeatedCompositeFieldContainer[AndroidFragment]
    back_stack: _containers.RepeatedCompositeFieldContainer[AndroidFragmentBackStackEntry]
    def __init__(self, fragments: _Optional[_Iterable[_Union[AndroidFragment, _Mapping]]] = ..., back_stack: _Optional[_Iterable[_Union[AndroidFragmentBackStackEntry, _Mapping]]] = ...) -> None: ...

class AndroidFragment(_message.Message):
    __slots__ = ("id", "class_name", "tag", "added", "hidden", "detached", "resumed", "has_view", "children")
    ID_FIELD_NUMBER: _ClassVar[int]
    CLASS_NAME_FIELD_NUMBER: _ClassVar[int]
    TAG_FIELD_NUMBER: _ClassVar[int]
    ADDED_FIELD_NUMBER: _ClassVar[int]
    HIDDEN_FIELD_NUMBER: _ClassVar[int]
    DETACHED_FIELD_NUMBER: _ClassVar[int]
    RESUMED_FIELD_NUMBER: _ClassVar[int]
    HAS_VIEW_FIELD_NUMBER: _ClassVar[int]
    CHILDREN_FIELD_NUMBER: _ClassVar[int]
    id: str
    class_name: str
    tag: str
    added: bool
    hidden: bool
    detached: bool
    resumed: bool
    has_view: bool
    children: AndroidFragmentManager
    def __init__(self, id: _Optional[str] = ..., class_name: _Optional[str] = ..., tag: _Optional[str] = ..., added: _Optional[bool] = ..., hidden: _Optional[bool] = ..., detached: _Optional[bool] = ..., resumed: _Optional[bool] = ..., has_view: _Optional[bool] = ..., children: _Optional[_Union[AndroidFragmentManager, _Mapping]] = ...) -> None: ...

class AndroidFragmentBackStackEntry(_message.Message):
    __slots__ = ("name", "operations")
    NAME_FIELD_NUMBER: _ClassVar[int]
    OPERATIONS_FIELD_NUMBER: _ClassVar[int]
    name: str
    operations: _containers.RepeatedCompositeFieldContainer[AndroidFragmentOperation]
    def __init__(self, name: _Optional[str] = ..., operations: _Optional[_Iterable[_Union[AndroidFragmentOperation, _Mapping]]] = ...) -> None: ...

class AndroidFragmentOperation(_message.Message):
    __slots__ = ("action", "fragment_id", "class_name")
    ACTION_FIELD_NUMBER: _ClassVar[int]
    FRAGMENT_ID_FIELD_NUMBER: _ClassVar[int]
    CLASS_NAME_FIELD_NUMBER: _ClassVar[int]
    action: str
    fragment_id: str
    class_name: str
    def __init__(self, action: _Optional[str] = ..., fragment_id: _Optional[str] = ..., class_name: _Optional[str] = ...) -> None: ...

class ListServicesRequest(_message.Message):
    __slots__ = ("app",)
    APP_FIELD_NUMBER: _ClassVar[int]
    app: _app_pb2.AppTarget
    def __init__(self, app: _Optional[_Union[_app_pb2.AppTarget, _Mapping]] = ...) -> None: ...

class ListServicesResponse(_message.Message):
    __slots__ = ("services",)
    SERVICES_FIELD_NUMBER: _ClassVar[int]
    services: _containers.RepeatedCompositeFieldContainer[AndroidService]
    def __init__(self, services: _Optional[_Iterable[_Union[AndroidService, _Mapping]]] = ...) -> None: ...

class AndroidService(_message.Message):
    __slots__ = ("component", "user_id", "foreground")
    COMPONENT_FIELD_NUMBER: _ClassVar[int]
    USER_ID_FIELD_NUMBER: _ClassVar[int]
    FOREGROUND_FIELD_NUMBER: _ClassVar[int]
    component: AndroidComponent
    user_id: int
    foreground: bool
    def __init__(self, component: _Optional[_Union[AndroidComponent, _Mapping]] = ..., user_id: _Optional[int] = ..., foreground: _Optional[bool] = ...) -> None: ...

class ListJobsRequest(_message.Message):
    __slots__ = ("app",)
    APP_FIELD_NUMBER: _ClassVar[int]
    app: _app_pb2.AppTarget
    def __init__(self, app: _Optional[_Union[_app_pb2.AppTarget, _Mapping]] = ...) -> None: ...

class ListJobsResponse(_message.Message):
    __slots__ = ("jobs",)
    JOBS_FIELD_NUMBER: _ClassVar[int]
    jobs: _containers.RepeatedCompositeFieldContainer[AndroidJob]
    def __init__(self, jobs: _Optional[_Iterable[_Union[AndroidJob, _Mapping]]] = ...) -> None: ...

class AndroidJob(_message.Message):
    __slots__ = ("job_id", "namespace", "service", "source_user_id", "required_constraints", "satisfied_constraints", "state")
    JOB_ID_FIELD_NUMBER: _ClassVar[int]
    NAMESPACE_FIELD_NUMBER: _ClassVar[int]
    SERVICE_FIELD_NUMBER: _ClassVar[int]
    SOURCE_USER_ID_FIELD_NUMBER: _ClassVar[int]
    REQUIRED_CONSTRAINTS_FIELD_NUMBER: _ClassVar[int]
    SATISFIED_CONSTRAINTS_FIELD_NUMBER: _ClassVar[int]
    STATE_FIELD_NUMBER: _ClassVar[int]
    job_id: int
    namespace: str
    service: AndroidComponent
    source_user_id: int
    required_constraints: _containers.RepeatedScalarFieldContainer[str]
    satisfied_constraints: _containers.RepeatedScalarFieldContainer[str]
    state: AndroidJobState
    def __init__(self, job_id: _Optional[int] = ..., namespace: _Optional[str] = ..., service: _Optional[_Union[AndroidComponent, _Mapping]] = ..., source_user_id: _Optional[int] = ..., required_constraints: _Optional[_Iterable[str]] = ..., satisfied_constraints: _Optional[_Iterable[str]] = ..., state: _Optional[_Union[AndroidJobState, str]] = ...) -> None: ...

class ListAlarmsRequest(_message.Message):
    __slots__ = ("app",)
    APP_FIELD_NUMBER: _ClassVar[int]
    app: _app_pb2.AppTarget
    def __init__(self, app: _Optional[_Union[_app_pb2.AppTarget, _Mapping]] = ...) -> None: ...

class ListAlarmsResponse(_message.Message):
    __slots__ = ("alarms",)
    ALARMS_FIELD_NUMBER: _ClassVar[int]
    alarms: _containers.RepeatedCompositeFieldContainer[AndroidAlarm]
    def __init__(self, alarms: _Optional[_Iterable[_Union[AndroidAlarm, _Mapping]]] = ...) -> None: ...

class AndroidAlarm(_message.Message):
    __slots__ = ("type", "original_trigger_ms", "trigger_elapsed_ms", "repeat_interval_ms")
    TYPE_FIELD_NUMBER: _ClassVar[int]
    ORIGINAL_TRIGGER_MS_FIELD_NUMBER: _ClassVar[int]
    TRIGGER_ELAPSED_MS_FIELD_NUMBER: _ClassVar[int]
    REPEAT_INTERVAL_MS_FIELD_NUMBER: _ClassVar[int]
    type: AndroidAlarmType
    original_trigger_ms: int
    trigger_elapsed_ms: int
    repeat_interval_ms: int
    def __init__(self, type: _Optional[_Union[AndroidAlarmType, str]] = ..., original_trigger_ms: _Optional[int] = ..., trigger_elapsed_ms: _Optional[int] = ..., repeat_interval_ms: _Optional[int] = ...) -> None: ...

class ListExitReasonsRequest(_message.Message):
    __slots__ = ("app",)
    APP_FIELD_NUMBER: _ClassVar[int]
    app: _app_pb2.AppTarget
    def __init__(self, app: _Optional[_Union[_app_pb2.AppTarget, _Mapping]] = ...) -> None: ...

class ListExitReasonsResponse(_message.Message):
    __slots__ = ("exits",)
    EXITS_FIELD_NUMBER: _ClassVar[int]
    exits: _containers.RepeatedCompositeFieldContainer[AndroidExitReason]
    def __init__(self, exits: _Optional[_Iterable[_Union[AndroidExitReason, _Mapping]]] = ...) -> None: ...

class AndroidExitReason(_message.Message):
    __slots__ = ("timestamp", "pid", "process_name", "user_id", "reason_code", "reason", "subreason_code", "status")
    TIMESTAMP_FIELD_NUMBER: _ClassVar[int]
    PID_FIELD_NUMBER: _ClassVar[int]
    PROCESS_NAME_FIELD_NUMBER: _ClassVar[int]
    USER_ID_FIELD_NUMBER: _ClassVar[int]
    REASON_CODE_FIELD_NUMBER: _ClassVar[int]
    REASON_FIELD_NUMBER: _ClassVar[int]
    SUBREASON_CODE_FIELD_NUMBER: _ClassVar[int]
    STATUS_FIELD_NUMBER: _ClassVar[int]
    timestamp: str
    pid: int
    process_name: str
    user_id: int
    reason_code: int
    reason: str
    subreason_code: int
    status: int
    def __init__(self, timestamp: _Optional[str] = ..., pid: _Optional[int] = ..., process_name: _Optional[str] = ..., user_id: _Optional[int] = ..., reason_code: _Optional[int] = ..., reason: _Optional[str] = ..., subreason_code: _Optional[int] = ..., status: _Optional[int] = ...) -> None: ...

class ListWakeLocksRequest(_message.Message):
    __slots__ = ("app",)
    APP_FIELD_NUMBER: _ClassVar[int]
    app: _app_pb2.AppTarget
    def __init__(self, app: _Optional[_Union[_app_pb2.AppTarget, _Mapping]] = ...) -> None: ...

class ListWakeLocksResponse(_message.Message):
    __slots__ = ("wake_locks",)
    WAKE_LOCKS_FIELD_NUMBER: _ClassVar[int]
    wake_locks: _containers.RepeatedCompositeFieldContainer[AndroidWakeLock]
    def __init__(self, wake_locks: _Optional[_Iterable[_Union[AndroidWakeLock, _Mapping]]] = ...) -> None: ...

class AndroidWakeLock(_message.Message):
    __slots__ = ("level", "tag", "held_ms", "disabled", "on_behalf")
    LEVEL_FIELD_NUMBER: _ClassVar[int]
    TAG_FIELD_NUMBER: _ClassVar[int]
    HELD_MS_FIELD_NUMBER: _ClassVar[int]
    DISABLED_FIELD_NUMBER: _ClassVar[int]
    ON_BEHALF_FIELD_NUMBER: _ClassVar[int]
    level: str
    tag: str
    held_ms: int
    disabled: bool
    on_behalf: bool
    def __init__(self, level: _Optional[str] = ..., tag: _Optional[str] = ..., held_ms: _Optional[int] = ..., disabled: _Optional[bool] = ..., on_behalf: _Optional[bool] = ...) -> None: ...

class AudioUsageRequest(_message.Message):
    __slots__ = ("app",)
    APP_FIELD_NUMBER: _ClassVar[int]
    app: _app_pb2.AppTarget
    def __init__(self, app: _Optional[_Union[_app_pb2.AppTarget, _Mapping]] = ...) -> None: ...

class AudioUsageResponse(_message.Message):
    __slots__ = ("players", "recorders", "focus")
    PLAYERS_FIELD_NUMBER: _ClassVar[int]
    RECORDERS_FIELD_NUMBER: _ClassVar[int]
    FOCUS_FIELD_NUMBER: _ClassVar[int]
    players: _containers.RepeatedCompositeFieldContainer[AndroidAudioPlayer]
    recorders: _containers.RepeatedCompositeFieldContainer[AndroidAudioRecorder]
    focus: _containers.RepeatedCompositeFieldContainer[AndroidAudioFocus]
    def __init__(self, players: _Optional[_Iterable[_Union[AndroidAudioPlayer, _Mapping]]] = ..., recorders: _Optional[_Iterable[_Union[AndroidAudioRecorder, _Mapping]]] = ..., focus: _Optional[_Iterable[_Union[AndroidAudioFocus, _Mapping]]] = ...) -> None: ...

class AndroidAudioPlayer(_message.Message):
    __slots__ = ("pid", "type", "state", "usage")
    PID_FIELD_NUMBER: _ClassVar[int]
    TYPE_FIELD_NUMBER: _ClassVar[int]
    STATE_FIELD_NUMBER: _ClassVar[int]
    USAGE_FIELD_NUMBER: _ClassVar[int]
    pid: int
    type: str
    state: str
    usage: str
    def __init__(self, pid: _Optional[int] = ..., type: _Optional[str] = ..., state: _Optional[str] = ..., usage: _Optional[str] = ...) -> None: ...

class AndroidAudioRecorder(_message.Message):
    __slots__ = ("active", "source", "silenced")
    ACTIVE_FIELD_NUMBER: _ClassVar[int]
    SOURCE_FIELD_NUMBER: _ClassVar[int]
    SILENCED_FIELD_NUMBER: _ClassVar[int]
    active: bool
    source: str
    silenced: bool
    def __init__(self, active: _Optional[bool] = ..., source: _Optional[str] = ..., silenced: _Optional[bool] = ...) -> None: ...

class AndroidAudioFocus(_message.Message):
    __slots__ = ("gain", "loss")
    GAIN_FIELD_NUMBER: _ClassVar[int]
    LOSS_FIELD_NUMBER: _ClassVar[int]
    gain: str
    loss: str
    def __init__(self, gain: _Optional[str] = ..., loss: _Optional[str] = ...) -> None: ...

class ListLocationRequestsRequest(_message.Message):
    __slots__ = ("app",)
    APP_FIELD_NUMBER: _ClassVar[int]
    app: _app_pb2.AppTarget
    def __init__(self, app: _Optional[_Union[_app_pb2.AppTarget, _Mapping]] = ...) -> None: ...

class ListLocationRequestsResponse(_message.Message):
    __slots__ = ("requests",)
    REQUESTS_FIELD_NUMBER: _ClassVar[int]
    requests: _containers.RepeatedCompositeFieldContainer[AndroidLocationRequest]
    def __init__(self, requests: _Optional[_Iterable[_Union[AndroidLocationRequest, _Mapping]]] = ...) -> None: ...

class AndroidLocationRequest(_message.Message):
    __slots__ = ("provider", "interval_ms", "active", "on_behalf", "requester_package")
    PROVIDER_FIELD_NUMBER: _ClassVar[int]
    INTERVAL_MS_FIELD_NUMBER: _ClassVar[int]
    ACTIVE_FIELD_NUMBER: _ClassVar[int]
    ON_BEHALF_FIELD_NUMBER: _ClassVar[int]
    REQUESTER_PACKAGE_FIELD_NUMBER: _ClassVar[int]
    provider: str
    interval_ms: int
    active: bool
    on_behalf: bool
    requester_package: str
    def __init__(self, provider: _Optional[str] = ..., interval_ms: _Optional[int] = ..., active: _Optional[bool] = ..., on_behalf: _Optional[bool] = ..., requester_package: _Optional[str] = ...) -> None: ...

class ListSensorListenersRequest(_message.Message):
    __slots__ = ("app",)
    APP_FIELD_NUMBER: _ClassVar[int]
    app: _app_pb2.AppTarget
    def __init__(self, app: _Optional[_Union[_app_pb2.AppTarget, _Mapping]] = ...) -> None: ...

class ListSensorListenersResponse(_message.Message):
    __slots__ = ("listeners",)
    LISTENERS_FIELD_NUMBER: _ClassVar[int]
    listeners: _containers.RepeatedCompositeFieldContainer[AndroidSensorListener]
    def __init__(self, listeners: _Optional[_Iterable[_Union[AndroidSensorListener, _Mapping]]] = ...) -> None: ...

class AndroidSensorListener(_message.Message):
    __slots__ = ("sensor", "listener")
    SENSOR_FIELD_NUMBER: _ClassVar[int]
    LISTENER_FIELD_NUMBER: _ClassVar[int]
    sensor: str
    listener: str
    def __init__(self, sensor: _Optional[str] = ..., listener: _Optional[str] = ...) -> None: ...

class ListAppOpsRequest(_message.Message):
    __slots__ = ("app",)
    APP_FIELD_NUMBER: _ClassVar[int]
    app: _app_pb2.AppTarget
    def __init__(self, app: _Optional[_Union[_app_pb2.AppTarget, _Mapping]] = ...) -> None: ...

class ListAppOpsResponse(_message.Message):
    __slots__ = ("ops",)
    OPS_FIELD_NUMBER: _ClassVar[int]
    ops: _containers.RepeatedCompositeFieldContainer[AndroidAppOp]
    def __init__(self, ops: _Optional[_Iterable[_Union[AndroidAppOp, _Mapping]]] = ...) -> None: ...

class AndroidAppOp(_message.Message):
    __slots__ = ("name", "mode", "running", "last_access_ago_ms", "last_reject_ago_ms", "last_duration_ms")
    NAME_FIELD_NUMBER: _ClassVar[int]
    MODE_FIELD_NUMBER: _ClassVar[int]
    RUNNING_FIELD_NUMBER: _ClassVar[int]
    LAST_ACCESS_AGO_MS_FIELD_NUMBER: _ClassVar[int]
    LAST_REJECT_AGO_MS_FIELD_NUMBER: _ClassVar[int]
    LAST_DURATION_MS_FIELD_NUMBER: _ClassVar[int]
    name: str
    mode: str
    running: bool
    last_access_ago_ms: int
    last_reject_ago_ms: int
    last_duration_ms: int
    def __init__(self, name: _Optional[str] = ..., mode: _Optional[str] = ..., running: _Optional[bool] = ..., last_access_ago_ms: _Optional[int] = ..., last_reject_ago_ms: _Optional[int] = ..., last_duration_ms: _Optional[int] = ...) -> None: ...

class KillBackgroundAppRequest(_message.Message):
    __slots__ = ("app",)
    APP_FIELD_NUMBER: _ClassVar[int]
    app: _app_pb2.AppTarget
    def __init__(self, app: _Optional[_Union[_app_pb2.AppTarget, _Mapping]] = ...) -> None: ...

class KillBackgroundAppResponse(_message.Message):
    __slots__ = ("observed_before", "still_running")
    OBSERVED_BEFORE_FIELD_NUMBER: _ClassVar[int]
    STILL_RUNNING_FIELD_NUMBER: _ClassVar[int]
    observed_before: _containers.RepeatedCompositeFieldContainer[_app_pb2.ProcessIdentity]
    still_running: _containers.RepeatedCompositeFieldContainer[_app_pb2.ProcessIdentity]
    def __init__(self, observed_before: _Optional[_Iterable[_Union[_app_pb2.ProcessIdentity, _Mapping]]] = ..., still_running: _Optional[_Iterable[_Union[_app_pb2.ProcessIdentity, _Mapping]]] = ...) -> None: ...

class RunJobRequest(_message.Message):
    __slots__ = ("app", "job_id", "namespace", "force")
    APP_FIELD_NUMBER: _ClassVar[int]
    JOB_ID_FIELD_NUMBER: _ClassVar[int]
    NAMESPACE_FIELD_NUMBER: _ClassVar[int]
    FORCE_FIELD_NUMBER: _ClassVar[int]
    app: _app_pb2.AppTarget
    job_id: int
    namespace: str
    force: bool
    def __init__(self, app: _Optional[_Union[_app_pb2.AppTarget, _Mapping]] = ..., job_id: _Optional[int] = ..., namespace: _Optional[str] = ..., force: _Optional[bool] = ...) -> None: ...

class RunJobResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class SetDozeRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "enabled")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    ENABLED_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    enabled: bool
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., enabled: _Optional[bool] = ...) -> None: ...

class SetDozeResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class SetStandbyBucketRequest(_message.Message):
    __slots__ = ("app", "bucket")
    APP_FIELD_NUMBER: _ClassVar[int]
    BUCKET_FIELD_NUMBER: _ClassVar[int]
    app: _app_pb2.AppTarget
    bucket: StandbyBucket
    def __init__(self, app: _Optional[_Union[_app_pb2.AppTarget, _Mapping]] = ..., bucket: _Optional[_Union[StandbyBucket, str]] = ...) -> None: ...

class SetStandbyBucketResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class UnplugBatteryRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ...) -> None: ...

class UnplugBatteryResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class SetBatteryLevelRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "percent")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    PERCENT_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    percent: int
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., percent: _Optional[int] = ...) -> None: ...

class SetBatteryLevelResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class SendTrimMemoryRequest(_message.Message):
    __slots__ = ("app", "level", "process_suffix")
    APP_FIELD_NUMBER: _ClassVar[int]
    LEVEL_FIELD_NUMBER: _ClassVar[int]
    PROCESS_SUFFIX_FIELD_NUMBER: _ClassVar[int]
    app: _app_pb2.AppTarget
    level: TrimMemoryLevel
    process_suffix: str
    def __init__(self, app: _Optional[_Union[_app_pb2.AppTarget, _Mapping]] = ..., level: _Optional[_Union[TrimMemoryLevel, str]] = ..., process_suffix: _Optional[str] = ...) -> None: ...

class SendTrimMemoryResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class AndroidIntent(_message.Message):
    __slots__ = ("action", "data_uri", "mime_type", "categories", "package_name", "component", "extras", "flags")
    ACTION_FIELD_NUMBER: _ClassVar[int]
    DATA_URI_FIELD_NUMBER: _ClassVar[int]
    MIME_TYPE_FIELD_NUMBER: _ClassVar[int]
    CATEGORIES_FIELD_NUMBER: _ClassVar[int]
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    COMPONENT_FIELD_NUMBER: _ClassVar[int]
    EXTRAS_FIELD_NUMBER: _ClassVar[int]
    FLAGS_FIELD_NUMBER: _ClassVar[int]
    action: str
    data_uri: str
    mime_type: str
    categories: _containers.RepeatedScalarFieldContainer[str]
    package_name: str
    component: AndroidComponent
    extras: _containers.RepeatedCompositeFieldContainer[_app_pb2.IntentExtra]
    flags: _containers.RepeatedScalarFieldContainer[AndroidIntentFlag]
    def __init__(self, action: _Optional[str] = ..., data_uri: _Optional[str] = ..., mime_type: _Optional[str] = ..., categories: _Optional[_Iterable[str]] = ..., package_name: _Optional[str] = ..., component: _Optional[_Union[AndroidComponent, _Mapping]] = ..., extras: _Optional[_Iterable[_Union[_app_pb2.IntentExtra, _Mapping]]] = ..., flags: _Optional[_Iterable[_Union[AndroidIntentFlag, str]]] = ...) -> None: ...

class StartIntentActivityRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "intent")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    INTENT_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    intent: AndroidIntent
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., intent: _Optional[_Union[AndroidIntent, _Mapping]] = ...) -> None: ...

class StartIntentActivityResponse(_message.Message):
    __slots__ = ("activity", "wait_timed_out")
    ACTIVITY_FIELD_NUMBER: _ClassVar[int]
    WAIT_TIMED_OUT_FIELD_NUMBER: _ClassVar[int]
    activity: AndroidComponent
    wait_timed_out: bool
    def __init__(self, activity: _Optional[_Union[AndroidComponent, _Mapping]] = ..., wait_timed_out: _Optional[bool] = ...) -> None: ...

class SendBroadcastRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "intent")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    INTENT_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    intent: AndroidIntent
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., intent: _Optional[_Union[AndroidIntent, _Mapping]] = ...) -> None: ...

class SendBroadcastResponse(_message.Message):
    __slots__ = ("result_code",)
    RESULT_CODE_FIELD_NUMBER: _ClassVar[int]
    result_code: int
    def __init__(self, result_code: _Optional[int] = ...) -> None: ...

class StartIntentServiceRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "intent", "foreground")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    INTENT_FIELD_NUMBER: _ClassVar[int]
    FOREGROUND_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    intent: AndroidIntent
    foreground: bool
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., intent: _Optional[_Union[AndroidIntent, _Mapping]] = ..., foreground: _Optional[bool] = ...) -> None: ...

class StartIntentServiceResponse(_message.Message):
    __slots__ = ("component",)
    COMPONENT_FIELD_NUMBER: _ClassVar[int]
    component: AndroidComponent
    def __init__(self, component: _Optional[_Union[AndroidComponent, _Mapping]] = ...) -> None: ...

class StopIntentServiceRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "intent")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    INTENT_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    intent: AndroidIntent
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., intent: _Optional[_Union[AndroidIntent, _Mapping]] = ...) -> None: ...

class StopIntentServiceResponse(_message.Message):
    __slots__ = ("stopped",)
    STOPPED_FIELD_NUMBER: _ClassVar[int]
    stopped: bool
    def __init__(self, stopped: _Optional[bool] = ...) -> None: ...
