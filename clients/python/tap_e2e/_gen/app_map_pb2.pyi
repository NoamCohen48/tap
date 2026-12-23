# ruff: noqa
from . import command_pb2 as _command_pb2
from . import history_pb2 as _history_pb2
from google.protobuf.internal import containers as _containers
from google.protobuf import descriptor as _descriptor
from google.protobuf import message as _message
from collections.abc import Iterable as _Iterable, Mapping as _Mapping
from typing import ClassVar as _ClassVar, Optional as _Optional, Union as _Union

DESCRIPTOR: _descriptor.FileDescriptor

class GetMapRequest(_message.Message):
    __slots__ = ("selection", "package_name")
    SELECTION_FIELD_NUMBER: _ClassVar[int]
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    selection: _history_pb2.HistorySelection
    package_name: str
    def __init__(self, selection: _Optional[_Union[_history_pb2.HistorySelection, _Mapping]] = ..., package_name: _Optional[str] = ...) -> None: ...

class GetMapResponse(_message.Message):
    __slots__ = ("map",)
    MAP_FIELD_NUMBER: _ClassVar[int]
    map: AppMap
    def __init__(self, map: _Optional[_Union[AppMap, _Mapping]] = ...) -> None: ...

class AppMap(_message.Message):
    __slots__ = ("package_name", "look_rule", "screens", "arrows", "lanes", "issues")
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    LOOK_RULE_FIELD_NUMBER: _ClassVar[int]
    SCREENS_FIELD_NUMBER: _ClassVar[int]
    ARROWS_FIELD_NUMBER: _ClassVar[int]
    LANES_FIELD_NUMBER: _ClassVar[int]
    ISSUES_FIELD_NUMBER: _ClassVar[int]
    package_name: str
    look_rule: int
    screens: _containers.RepeatedCompositeFieldContainer[MapScreen]
    arrows: _containers.RepeatedCompositeFieldContainer[MapArrow]
    lanes: _containers.RepeatedCompositeFieldContainer[MapLane]
    issues: _containers.RepeatedCompositeFieldContainer[_history_pb2.HistoryIssue]
    def __init__(self, package_name: _Optional[str] = ..., look_rule: _Optional[int] = ..., screens: _Optional[_Iterable[_Union[MapScreen, _Mapping]]] = ..., arrows: _Optional[_Iterable[_Union[MapArrow, _Mapping]]] = ..., lanes: _Optional[_Iterable[_Union[MapLane, _Mapping]]] = ..., issues: _Optional[_Iterable[_Union[_history_pb2.HistoryIssue, _Mapping]]] = ...) -> None: ...

class MapScreen(_message.Message):
    __slots__ = ("id", "name", "over_screen_id", "small_window", "looks", "exits")
    ID_FIELD_NUMBER: _ClassVar[int]
    NAME_FIELD_NUMBER: _ClassVar[int]
    OVER_SCREEN_ID_FIELD_NUMBER: _ClassVar[int]
    SMALL_WINDOW_FIELD_NUMBER: _ClassVar[int]
    LOOKS_FIELD_NUMBER: _ClassVar[int]
    EXITS_FIELD_NUMBER: _ClassVar[int]
    id: str
    name: str
    over_screen_id: str
    small_window: bool
    looks: _containers.RepeatedCompositeFieldContainer[MapLook]
    exits: _containers.RepeatedCompositeFieldContainer[MapExit]
    def __init__(self, id: _Optional[str] = ..., name: _Optional[str] = ..., over_screen_id: _Optional[str] = ..., small_window: _Optional[bool] = ..., looks: _Optional[_Iterable[_Union[MapLook, _Mapping]]] = ..., exits: _Optional[_Iterable[_Union[MapExit, _Mapping]]] = ...) -> None: ...

class MapLook(_message.Message):
    __slots__ = ("look", "visits", "evidence_id")
    LOOK_FIELD_NUMBER: _ClassVar[int]
    VISITS_FIELD_NUMBER: _ClassVar[int]
    EVIDENCE_ID_FIELD_NUMBER: _ClassVar[int]
    look: str
    visits: int
    evidence_id: str
    def __init__(self, look: _Optional[str] = ..., visits: _Optional[int] = ..., evidence_id: _Optional[str] = ...) -> None: ...

class MapExit(_message.Message):
    __slots__ = ("package_name", "times")
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    TIMES_FIELD_NUMBER: _ClassVar[int]
    package_name: str
    times: int
    def __init__(self, package_name: _Optional[str] = ..., times: _Optional[int] = ...) -> None: ...

class MapAction(_message.Message):
    __slots__ = ("operation", "target")
    OPERATION_FIELD_NUMBER: _ClassVar[int]
    TARGET_FIELD_NUMBER: _ClassVar[int]
    operation: str
    target: str
    def __init__(self, operation: _Optional[str] = ..., target: _Optional[str] = ...) -> None: ...

class MapArrow(_message.Message):
    __slots__ = ("from_screen_id", "to_screen_id", "action", "through_package", "passages")
    FROM_SCREEN_ID_FIELD_NUMBER: _ClassVar[int]
    TO_SCREEN_ID_FIELD_NUMBER: _ClassVar[int]
    ACTION_FIELD_NUMBER: _ClassVar[int]
    THROUGH_PACKAGE_FIELD_NUMBER: _ClassVar[int]
    PASSAGES_FIELD_NUMBER: _ClassVar[int]
    from_screen_id: str
    to_screen_id: str
    action: MapAction
    through_package: str
    passages: _containers.RepeatedCompositeFieldContainer[MapPassage]
    def __init__(self, from_screen_id: _Optional[str] = ..., to_screen_id: _Optional[str] = ..., action: _Optional[_Union[MapAction, _Mapping]] = ..., through_package: _Optional[str] = ..., passages: _Optional[_Iterable[_Union[MapPassage, _Mapping]]] = ...) -> None: ...

class MapPassage(_message.Message):
    __slots__ = ("lane_id", "call_seq", "uncertain")
    LANE_ID_FIELD_NUMBER: _ClassVar[int]
    CALL_SEQ_FIELD_NUMBER: _ClassVar[int]
    UNCERTAIN_FIELD_NUMBER: _ClassVar[int]
    lane_id: str
    call_seq: int
    uncertain: bool
    def __init__(self, lane_id: _Optional[str] = ..., call_seq: _Optional[int] = ..., uncertain: _Optional[bool] = ...) -> None: ...

class MapLane(_message.Message):
    __slots__ = ("id", "connection_id", "serial", "started_at_ms", "visits")
    ID_FIELD_NUMBER: _ClassVar[int]
    CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    SERIAL_FIELD_NUMBER: _ClassVar[int]
    STARTED_AT_MS_FIELD_NUMBER: _ClassVar[int]
    VISITS_FIELD_NUMBER: _ClassVar[int]
    id: str
    connection_id: str
    serial: str
    started_at_ms: int
    visits: _containers.RepeatedCompositeFieldContainer[MapVisit]
    def __init__(self, id: _Optional[str] = ..., connection_id: _Optional[str] = ..., serial: _Optional[str] = ..., started_at_ms: _Optional[int] = ..., visits: _Optional[_Iterable[_Union[MapVisit, _Mapping]]] = ...) -> None: ...

class MapVisit(_message.Message):
    __slots__ = ("screen_id", "look", "call_seq", "evidence_id", "action", "target", "touch_x", "touch_y", "display_width", "display_height")
    SCREEN_ID_FIELD_NUMBER: _ClassVar[int]
    LOOK_FIELD_NUMBER: _ClassVar[int]
    CALL_SEQ_FIELD_NUMBER: _ClassVar[int]
    EVIDENCE_ID_FIELD_NUMBER: _ClassVar[int]
    ACTION_FIELD_NUMBER: _ClassVar[int]
    TARGET_FIELD_NUMBER: _ClassVar[int]
    TOUCH_X_FIELD_NUMBER: _ClassVar[int]
    TOUCH_Y_FIELD_NUMBER: _ClassVar[int]
    DISPLAY_WIDTH_FIELD_NUMBER: _ClassVar[int]
    DISPLAY_HEIGHT_FIELD_NUMBER: _ClassVar[int]
    screen_id: str
    look: str
    call_seq: int
    evidence_id: str
    action: MapAction
    target: _command_pb2.Bounds
    touch_x: int
    touch_y: int
    display_width: int
    display_height: int
    def __init__(self, screen_id: _Optional[str] = ..., look: _Optional[str] = ..., call_seq: _Optional[int] = ..., evidence_id: _Optional[str] = ..., action: _Optional[_Union[MapAction, _Mapping]] = ..., target: _Optional[_Union[_command_pb2.Bounds, _Mapping]] = ..., touch_x: _Optional[int] = ..., touch_y: _Optional[int] = ..., display_width: _Optional[int] = ..., display_height: _Optional[int] = ...) -> None: ...
