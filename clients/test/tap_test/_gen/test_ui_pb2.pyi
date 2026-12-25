# ruff: noqa
from tap_e2e.proto import event_log_pb2 as _event_log_pb2
from tap_e2e.proto import evidence_pb2 as _evidence_pb2
from tap_e2e.proto import test_pb2 as _test_pb2
from google.protobuf.internal import containers as _containers
from google.protobuf.internal import enum_type_wrapper as _enum_type_wrapper
from google.protobuf import descriptor as _descriptor
from google.protobuf import message as _message
from collections.abc import Iterable as _Iterable, Mapping as _Mapping
from typing import ClassVar as _ClassVar, Optional as _Optional, Union as _Union

DESCRIPTOR: _descriptor.FileDescriptor

class Phase(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    PHASE_UNSPECIFIED: _ClassVar[Phase]
    PHASE_IDLE: _ClassVar[Phase]
    PHASE_COLLECTING: _ClassVar[Phase]
    PHASE_RUNNING: _ClassVar[Phase]
    PHASE_STOPPING: _ClassVar[Phase]

class Activity(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    ACTIVITY_UNSPECIFIED: _ClassVar[Activity]
    ACTIVITY_NONE: _ClassVar[Activity]
    ACTIVITY_QUEUED: _ClassVar[Activity]
    ACTIVITY_RUNNING: _ClassVar[Activity]
PHASE_UNSPECIFIED: Phase
PHASE_IDLE: Phase
PHASE_COLLECTING: Phase
PHASE_RUNNING: Phase
PHASE_STOPPING: Phase
ACTIVITY_UNSPECIFIED: Activity
ACTIVITY_NONE: Activity
ACTIVITY_QUEUED: Activity
ACTIVITY_RUNNING: Activity

class WatchRequest(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class State(_message.Message):
    __slots__ = ("project", "project_dir", "phase", "tests", "collect_errors", "runner_error", "run", "run_all_on_change", "apps", "daemon_connected", "daemon_error")
    PROJECT_FIELD_NUMBER: _ClassVar[int]
    PROJECT_DIR_FIELD_NUMBER: _ClassVar[int]
    PHASE_FIELD_NUMBER: _ClassVar[int]
    TESTS_FIELD_NUMBER: _ClassVar[int]
    COLLECT_ERRORS_FIELD_NUMBER: _ClassVar[int]
    RUNNER_ERROR_FIELD_NUMBER: _ClassVar[int]
    RUN_FIELD_NUMBER: _ClassVar[int]
    RUN_ALL_ON_CHANGE_FIELD_NUMBER: _ClassVar[int]
    APPS_FIELD_NUMBER: _ClassVar[int]
    DAEMON_CONNECTED_FIELD_NUMBER: _ClassVar[int]
    DAEMON_ERROR_FIELD_NUMBER: _ClassVar[int]
    project: str
    project_dir: str
    phase: Phase
    tests: _containers.RepeatedCompositeFieldContainer[TestItem]
    collect_errors: _containers.RepeatedCompositeFieldContainer[CollectError]
    runner_error: str
    run: Run
    run_all_on_change: bool
    apps: _containers.RepeatedScalarFieldContainer[str]
    daemon_connected: bool
    daemon_error: str
    def __init__(self, project: _Optional[str] = ..., project_dir: _Optional[str] = ..., phase: _Optional[_Union[Phase, str]] = ..., tests: _Optional[_Iterable[_Union[TestItem, _Mapping]]] = ..., collect_errors: _Optional[_Iterable[_Union[CollectError, _Mapping]]] = ..., runner_error: _Optional[str] = ..., run: _Optional[_Union[Run, _Mapping]] = ..., run_all_on_change: _Optional[bool] = ..., apps: _Optional[_Iterable[str]] = ..., daemon_connected: _Optional[bool] = ..., daemon_error: _Optional[str] = ...) -> None: ...

class CollectError(_message.Message):
    __slots__ = ("file", "text")
    FILE_FIELD_NUMBER: _ClassVar[int]
    TEXT_FIELD_NUMBER: _ClassVar[int]
    file: str
    text: str
    def __init__(self, file: _Optional[str] = ..., text: _Optional[str] = ...) -> None: ...

class Run(_message.Message):
    __slots__ = ("command", "started_at_epoch_ms", "finished_at_epoch_ms", "exit_code", "selected", "on_change", "stopped")
    COMMAND_FIELD_NUMBER: _ClassVar[int]
    STARTED_AT_EPOCH_MS_FIELD_NUMBER: _ClassVar[int]
    FINISHED_AT_EPOCH_MS_FIELD_NUMBER: _ClassVar[int]
    EXIT_CODE_FIELD_NUMBER: _ClassVar[int]
    SELECTED_FIELD_NUMBER: _ClassVar[int]
    ON_CHANGE_FIELD_NUMBER: _ClassVar[int]
    STOPPED_FIELD_NUMBER: _ClassVar[int]
    command: str
    started_at_epoch_ms: int
    finished_at_epoch_ms: int
    exit_code: int
    selected: int
    on_change: bool
    stopped: bool
    def __init__(self, command: _Optional[str] = ..., started_at_epoch_ms: _Optional[int] = ..., finished_at_epoch_ms: _Optional[int] = ..., exit_code: _Optional[int] = ..., selected: _Optional[int] = ..., on_change: _Optional[bool] = ..., stopped: _Optional[bool] = ...) -> None: ...

class TestItem(_message.Message):
    __slots__ = ("id", "name", "group", "file", "line", "uses_device", "activity", "outcome", "duration_ms", "finished_at_epoch_ms", "outdated", "run_on_change")
    ID_FIELD_NUMBER: _ClassVar[int]
    NAME_FIELD_NUMBER: _ClassVar[int]
    GROUP_FIELD_NUMBER: _ClassVar[int]
    FILE_FIELD_NUMBER: _ClassVar[int]
    LINE_FIELD_NUMBER: _ClassVar[int]
    USES_DEVICE_FIELD_NUMBER: _ClassVar[int]
    ACTIVITY_FIELD_NUMBER: _ClassVar[int]
    OUTCOME_FIELD_NUMBER: _ClassVar[int]
    DURATION_MS_FIELD_NUMBER: _ClassVar[int]
    FINISHED_AT_EPOCH_MS_FIELD_NUMBER: _ClassVar[int]
    OUTDATED_FIELD_NUMBER: _ClassVar[int]
    RUN_ON_CHANGE_FIELD_NUMBER: _ClassVar[int]
    id: str
    name: str
    group: str
    file: str
    line: int
    uses_device: bool
    activity: Activity
    outcome: _test_pb2.TestOutcome
    duration_ms: int
    finished_at_epoch_ms: int
    outdated: bool
    run_on_change: bool
    def __init__(self, id: _Optional[str] = ..., name: _Optional[str] = ..., group: _Optional[str] = ..., file: _Optional[str] = ..., line: _Optional[int] = ..., uses_device: _Optional[bool] = ..., activity: _Optional[_Union[Activity, str]] = ..., outcome: _Optional[_Union[_test_pb2.TestOutcome, str]] = ..., duration_ms: _Optional[int] = ..., finished_at_epoch_ms: _Optional[int] = ..., outdated: _Optional[bool] = ..., run_on_change: _Optional[bool] = ...) -> None: ...

class WatchAttemptRequest(_message.Message):
    __slots__ = ("test_id",)
    TEST_ID_FIELD_NUMBER: _ClassVar[int]
    test_id: str
    def __init__(self, test_id: _Optional[str] = ...) -> None: ...

class Attempt(_message.Message):
    __slots__ = ("id", "test_id", "running", "outcome", "started_at_epoch_ms", "duration_ms", "external", "serials", "steps", "failure", "failure_text", "latest")
    ID_FIELD_NUMBER: _ClassVar[int]
    TEST_ID_FIELD_NUMBER: _ClassVar[int]
    RUNNING_FIELD_NUMBER: _ClassVar[int]
    OUTCOME_FIELD_NUMBER: _ClassVar[int]
    STARTED_AT_EPOCH_MS_FIELD_NUMBER: _ClassVar[int]
    DURATION_MS_FIELD_NUMBER: _ClassVar[int]
    EXTERNAL_FIELD_NUMBER: _ClassVar[int]
    SERIALS_FIELD_NUMBER: _ClassVar[int]
    STEPS_FIELD_NUMBER: _ClassVar[int]
    FAILURE_FIELD_NUMBER: _ClassVar[int]
    FAILURE_TEXT_FIELD_NUMBER: _ClassVar[int]
    LATEST_FIELD_NUMBER: _ClassVar[int]
    id: str
    test_id: str
    running: bool
    outcome: _test_pb2.TestOutcome
    started_at_epoch_ms: int
    duration_ms: int
    external: bool
    serials: _containers.RepeatedScalarFieldContainer[str]
    steps: _containers.RepeatedCompositeFieldContainer[Step]
    failure: _test_pb2.TestFailure
    failure_text: str
    latest: _containers.RepeatedCompositeFieldContainer[Screen]
    def __init__(self, id: _Optional[str] = ..., test_id: _Optional[str] = ..., running: _Optional[bool] = ..., outcome: _Optional[_Union[_test_pb2.TestOutcome, str]] = ..., started_at_epoch_ms: _Optional[int] = ..., duration_ms: _Optional[int] = ..., external: _Optional[bool] = ..., serials: _Optional[_Iterable[str]] = ..., steps: _Optional[_Iterable[_Union[Step, _Mapping]]] = ..., failure: _Optional[_Union[_test_pb2.TestFailure, _Mapping]] = ..., failure_text: _Optional[str] = ..., latest: _Optional[_Iterable[_Union[Screen, _Mapping]]] = ...) -> None: ...

class Step(_message.Message):
    __slots__ = ("event", "running", "before", "after")
    EVENT_FIELD_NUMBER: _ClassVar[int]
    RUNNING_FIELD_NUMBER: _ClassVar[int]
    BEFORE_FIELD_NUMBER: _ClassVar[int]
    AFTER_FIELD_NUMBER: _ClassVar[int]
    event: _event_log_pb2.LoggedEvent
    running: bool
    before: Screen
    after: Screen
    def __init__(self, event: _Optional[_Union[_event_log_pb2.LoggedEvent, _Mapping]] = ..., running: _Optional[bool] = ..., before: _Optional[_Union[Screen, _Mapping]] = ..., after: _Optional[_Union[Screen, _Mapping]] = ...) -> None: ...

class Screen(_message.Message):
    __slots__ = ("evidence_id", "serial", "at_epoch_ms", "width", "height", "display_width", "display_height", "missing", "borrowed")
    EVIDENCE_ID_FIELD_NUMBER: _ClassVar[int]
    SERIAL_FIELD_NUMBER: _ClassVar[int]
    AT_EPOCH_MS_FIELD_NUMBER: _ClassVar[int]
    WIDTH_FIELD_NUMBER: _ClassVar[int]
    HEIGHT_FIELD_NUMBER: _ClassVar[int]
    DISPLAY_WIDTH_FIELD_NUMBER: _ClassVar[int]
    DISPLAY_HEIGHT_FIELD_NUMBER: _ClassVar[int]
    MISSING_FIELD_NUMBER: _ClassVar[int]
    BORROWED_FIELD_NUMBER: _ClassVar[int]
    evidence_id: str
    serial: str
    at_epoch_ms: int
    width: int
    height: int
    display_width: int
    display_height: int
    missing: str
    borrowed: bool
    def __init__(self, evidence_id: _Optional[str] = ..., serial: _Optional[str] = ..., at_epoch_ms: _Optional[int] = ..., width: _Optional[int] = ..., height: _Optional[int] = ..., display_width: _Optional[int] = ..., display_height: _Optional[int] = ..., missing: _Optional[str] = ..., borrowed: _Optional[bool] = ...) -> None: ...

class RunRequest(_message.Message):
    __slots__ = ("test_ids",)
    TEST_IDS_FIELD_NUMBER: _ClassVar[int]
    test_ids: _containers.RepeatedScalarFieldContainer[str]
    def __init__(self, test_ids: _Optional[_Iterable[str]] = ...) -> None: ...

class RunResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class StopRequest(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class StopResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class SetRunOnChangeRequest(_message.Message):
    __slots__ = ("test_id", "on")
    TEST_ID_FIELD_NUMBER: _ClassVar[int]
    ON_FIELD_NUMBER: _ClassVar[int]
    test_id: str
    on: bool
    def __init__(self, test_id: _Optional[str] = ..., on: _Optional[bool] = ...) -> None: ...

class SetRunOnChangeResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class SetAppsRequest(_message.Message):
    __slots__ = ("apps",)
    APPS_FIELD_NUMBER: _ClassVar[int]
    apps: _containers.RepeatedScalarFieldContainer[str]
    def __init__(self, apps: _Optional[_Iterable[str]] = ...) -> None: ...

class SetAppsResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class RefreshRequest(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class RefreshResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class GetSourceRequest(_message.Message):
    __slots__ = ("test_id", "file")
    TEST_ID_FIELD_NUMBER: _ClassVar[int]
    FILE_FIELD_NUMBER: _ClassVar[int]
    test_id: str
    file: str
    def __init__(self, test_id: _Optional[str] = ..., file: _Optional[str] = ...) -> None: ...

class GetSourceResponse(_message.Message):
    __slots__ = ("text", "changed")
    TEXT_FIELD_NUMBER: _ClassVar[int]
    CHANGED_FIELD_NUMBER: _ClassVar[int]
    text: str
    changed: bool
    def __init__(self, text: _Optional[str] = ..., changed: _Optional[bool] = ...) -> None: ...

class GetScreenRequest(_message.Message):
    __slots__ = ("evidence_id",)
    EVIDENCE_ID_FIELD_NUMBER: _ClassVar[int]
    evidence_id: str
    def __init__(self, evidence_id: _Optional[str] = ...) -> None: ...

class GetLogRequest(_message.Message):
    __slots__ = ("test_id", "from_epoch_ms", "until_epoch_ms", "only_apps")
    TEST_ID_FIELD_NUMBER: _ClassVar[int]
    FROM_EPOCH_MS_FIELD_NUMBER: _ClassVar[int]
    UNTIL_EPOCH_MS_FIELD_NUMBER: _ClassVar[int]
    ONLY_APPS_FIELD_NUMBER: _ClassVar[int]
    test_id: str
    from_epoch_ms: int
    until_epoch_ms: int
    only_apps: bool
    def __init__(self, test_id: _Optional[str] = ..., from_epoch_ms: _Optional[int] = ..., until_epoch_ms: _Optional[int] = ..., only_apps: _Optional[bool] = ...) -> None: ...

class GetLogResponse(_message.Message):
    __slots__ = ("rows", "issues", "cut")
    ROWS_FIELD_NUMBER: _ClassVar[int]
    ISSUES_FIELD_NUMBER: _ClassVar[int]
    CUT_FIELD_NUMBER: _ClassVar[int]
    rows: _containers.RepeatedCompositeFieldContainer[LogRow]
    issues: _containers.RepeatedScalarFieldContainer[str]
    cut: bool
    def __init__(self, rows: _Optional[_Iterable[_Union[LogRow, _Mapping]]] = ..., issues: _Optional[_Iterable[str]] = ..., cut: _Optional[bool] = ...) -> None: ...

class LogRow(_message.Message):
    __slots__ = ("at_epoch_ms", "serial", "priority", "tag", "message", "packages")
    AT_EPOCH_MS_FIELD_NUMBER: _ClassVar[int]
    SERIAL_FIELD_NUMBER: _ClassVar[int]
    PRIORITY_FIELD_NUMBER: _ClassVar[int]
    TAG_FIELD_NUMBER: _ClassVar[int]
    MESSAGE_FIELD_NUMBER: _ClassVar[int]
    PACKAGES_FIELD_NUMBER: _ClassVar[int]
    at_epoch_ms: int
    serial: str
    priority: str
    tag: str
    message: str
    packages: _containers.RepeatedScalarFieldContainer[str]
    def __init__(self, at_epoch_ms: _Optional[int] = ..., serial: _Optional[str] = ..., priority: _Optional[str] = ..., tag: _Optional[str] = ..., message: _Optional[str] = ..., packages: _Optional[_Iterable[str]] = ...) -> None: ...

class GetOutputRequest(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class GetOutputResponse(_message.Message):
    __slots__ = ("text", "cut")
    TEXT_FIELD_NUMBER: _ClassVar[int]
    CUT_FIELD_NUMBER: _ClassVar[int]
    text: str
    cut: bool
    def __init__(self, text: _Optional[str] = ..., cut: _Optional[bool] = ...) -> None: ...
