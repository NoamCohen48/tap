# ruff: noqa
from . import command_pb2 as _command_pb2
from . import evidence_pb2 as _evidence_pb2
from . import history_pb2 as _history_pb2
from google.protobuf.internal import containers as _containers
from google.protobuf.internal import enum_type_wrapper as _enum_type_wrapper
from google.protobuf import descriptor as _descriptor
from google.protobuf import message as _message
from collections.abc import Iterable as _Iterable, Mapping as _Mapping
from typing import ClassVar as _ClassVar, Optional as _Optional, Union as _Union

DESCRIPTOR: _descriptor.FileDescriptor

class MapSignKind(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    MAP_SIGN_KIND_UNSPECIFIED: _ClassVar[MapSignKind]
    MAP_SIGN_KIND_MESSAGE: _ClassVar[MapSignKind]
    MAP_SIGN_KIND_ERROR: _ClassVar[MapSignKind]
    MAP_SIGN_KIND_SHOWS: _ClassVar[MapSignKind]
    MAP_SIGN_KIND_HIDES: _ClassVar[MapSignKind]
    MAP_SIGN_KIND_ENABLED: _ClassVar[MapSignKind]
    MAP_SIGN_KIND_DISABLED: _ClassVar[MapSignKind]
    MAP_SIGN_KIND_CHECKED: _ClassVar[MapSignKind]
    MAP_SIGN_KIND_UNCHECKED: _ClassVar[MapSignKind]
    MAP_SIGN_KIND_SELECTED: _ClassVar[MapSignKind]

class ScreenChangeKind(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    SCREEN_CHANGE_KIND_UNSPECIFIED: _ClassVar[ScreenChangeKind]
    SCREEN_CHANGE_KIND_NEW: _ClassVar[ScreenChangeKind]
    SCREEN_CHANGE_KIND_NOT_REACHED: _ClassVar[ScreenChangeKind]
    SCREEN_CHANGE_KIND_CHANGED: _ClassVar[ScreenChangeKind]

class UnopenedReason(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    UNOPENED_REASON_UNSPECIFIED: _ClassVar[UnopenedReason]
    UNOPENED_REASON_HELD: _ClassVar[UnopenedReason]
    UNOPENED_REASON_NEEDS_INPUT: _ClassVar[UnopenedReason]
    UNOPENED_REASON_NO_SELECTOR: _ClassVar[UnopenedReason]
    UNOPENED_REASON_FAILED: _ClassVar[UnopenedReason]
    UNOPENED_REASON_NOT_REACHED: _ClassVar[UnopenedReason]
    UNOPENED_REASON_ALIKE: _ClassVar[UnopenedReason]
MAP_SIGN_KIND_UNSPECIFIED: MapSignKind
MAP_SIGN_KIND_MESSAGE: MapSignKind
MAP_SIGN_KIND_ERROR: MapSignKind
MAP_SIGN_KIND_SHOWS: MapSignKind
MAP_SIGN_KIND_HIDES: MapSignKind
MAP_SIGN_KIND_ENABLED: MapSignKind
MAP_SIGN_KIND_DISABLED: MapSignKind
MAP_SIGN_KIND_CHECKED: MapSignKind
MAP_SIGN_KIND_UNCHECKED: MapSignKind
MAP_SIGN_KIND_SELECTED: MapSignKind
SCREEN_CHANGE_KIND_UNSPECIFIED: ScreenChangeKind
SCREEN_CHANGE_KIND_NEW: ScreenChangeKind
SCREEN_CHANGE_KIND_NOT_REACHED: ScreenChangeKind
SCREEN_CHANGE_KIND_CHANGED: ScreenChangeKind
UNOPENED_REASON_UNSPECIFIED: UnopenedReason
UNOPENED_REASON_HELD: UnopenedReason
UNOPENED_REASON_NEEDS_INPUT: UnopenedReason
UNOPENED_REASON_NO_SELECTOR: UnopenedReason
UNOPENED_REASON_FAILED: UnopenedReason
UNOPENED_REASON_NOT_REACHED: UnopenedReason
UNOPENED_REASON_ALIKE: UnopenedReason

class GetMapRequest(_message.Message):
    __slots__ = ("selection", "package_name", "map_name")
    SELECTION_FIELD_NUMBER: _ClassVar[int]
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    MAP_NAME_FIELD_NUMBER: _ClassVar[int]
    selection: _history_pb2.HistorySelection
    package_name: str
    map_name: str
    def __init__(self, selection: _Optional[_Union[_history_pb2.HistorySelection, _Mapping]] = ..., package_name: _Optional[str] = ..., map_name: _Optional[str] = ...) -> None: ...

class GetMapResponse(_message.Message):
    __slots__ = ("map",)
    MAP_FIELD_NUMBER: _ClassVar[int]
    map: AppMap
    def __init__(self, map: _Optional[_Union[AppMap, _Mapping]] = ...) -> None: ...

class AppMap(_message.Message):
    __slots__ = ("package_name", "look_rule", "screens", "arrows", "lanes", "issues", "name", "edits")
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    LOOK_RULE_FIELD_NUMBER: _ClassVar[int]
    SCREENS_FIELD_NUMBER: _ClassVar[int]
    ARROWS_FIELD_NUMBER: _ClassVar[int]
    LANES_FIELD_NUMBER: _ClassVar[int]
    ISSUES_FIELD_NUMBER: _ClassVar[int]
    NAME_FIELD_NUMBER: _ClassVar[int]
    EDITS_FIELD_NUMBER: _ClassVar[int]
    package_name: str
    look_rule: int
    screens: _containers.RepeatedCompositeFieldContainer[MapScreen]
    arrows: _containers.RepeatedCompositeFieldContainer[MapArrow]
    lanes: _containers.RepeatedCompositeFieldContainer[MapLane]
    issues: _containers.RepeatedCompositeFieldContainer[_history_pb2.HistoryIssue]
    name: str
    edits: _containers.RepeatedCompositeFieldContainer[MapEdit]
    def __init__(self, package_name: _Optional[str] = ..., look_rule: _Optional[int] = ..., screens: _Optional[_Iterable[_Union[MapScreen, _Mapping]]] = ..., arrows: _Optional[_Iterable[_Union[MapArrow, _Mapping]]] = ..., lanes: _Optional[_Iterable[_Union[MapLane, _Mapping]]] = ..., issues: _Optional[_Iterable[_Union[_history_pb2.HistoryIssue, _Mapping]]] = ..., name: _Optional[str] = ..., edits: _Optional[_Iterable[_Union[MapEdit, _Mapping]]] = ...) -> None: ...

class MapScreen(_message.Message):
    __slots__ = ("id", "name", "over_screen_id", "small_window", "looks", "exits", "hidden", "unopened", "states")
    ID_FIELD_NUMBER: _ClassVar[int]
    NAME_FIELD_NUMBER: _ClassVar[int]
    OVER_SCREEN_ID_FIELD_NUMBER: _ClassVar[int]
    SMALL_WINDOW_FIELD_NUMBER: _ClassVar[int]
    LOOKS_FIELD_NUMBER: _ClassVar[int]
    EXITS_FIELD_NUMBER: _ClassVar[int]
    HIDDEN_FIELD_NUMBER: _ClassVar[int]
    UNOPENED_FIELD_NUMBER: _ClassVar[int]
    STATES_FIELD_NUMBER: _ClassVar[int]
    id: str
    name: str
    over_screen_id: str
    small_window: bool
    looks: _containers.RepeatedCompositeFieldContainer[MapLook]
    exits: _containers.RepeatedCompositeFieldContainer[MapExit]
    hidden: bool
    unopened: _containers.RepeatedCompositeFieldContainer[UnopenedControl]
    states: _containers.RepeatedCompositeFieldContainer[MapState]
    def __init__(self, id: _Optional[str] = ..., name: _Optional[str] = ..., over_screen_id: _Optional[str] = ..., small_window: _Optional[bool] = ..., looks: _Optional[_Iterable[_Union[MapLook, _Mapping]]] = ..., exits: _Optional[_Iterable[_Union[MapExit, _Mapping]]] = ..., hidden: _Optional[bool] = ..., unopened: _Optional[_Iterable[_Union[UnopenedControl, _Mapping]]] = ..., states: _Optional[_Iterable[_Union[MapState, _Mapping]]] = ...) -> None: ...

class MapState(_message.Message):
    __slots__ = ("id", "signs", "causes", "evidence_id", "hidden")
    ID_FIELD_NUMBER: _ClassVar[int]
    SIGNS_FIELD_NUMBER: _ClassVar[int]
    CAUSES_FIELD_NUMBER: _ClassVar[int]
    EVIDENCE_ID_FIELD_NUMBER: _ClassVar[int]
    HIDDEN_FIELD_NUMBER: _ClassVar[int]
    id: str
    signs: _containers.RepeatedCompositeFieldContainer[MapSign]
    causes: _containers.RepeatedCompositeFieldContainer[MapStateCause]
    evidence_id: str
    hidden: bool
    def __init__(self, id: _Optional[str] = ..., signs: _Optional[_Iterable[_Union[MapSign, _Mapping]]] = ..., causes: _Optional[_Iterable[_Union[MapStateCause, _Mapping]]] = ..., evidence_id: _Optional[str] = ..., hidden: _Optional[bool] = ...) -> None: ...

class MapSign(_message.Message):
    __slots__ = ("kind", "resource_name", "label", "text", "text_before", "summary")
    KIND_FIELD_NUMBER: _ClassVar[int]
    RESOURCE_NAME_FIELD_NUMBER: _ClassVar[int]
    LABEL_FIELD_NUMBER: _ClassVar[int]
    TEXT_FIELD_NUMBER: _ClassVar[int]
    TEXT_BEFORE_FIELD_NUMBER: _ClassVar[int]
    SUMMARY_FIELD_NUMBER: _ClassVar[int]
    kind: MapSignKind
    resource_name: str
    label: str
    text: str
    text_before: str
    summary: str
    def __init__(self, kind: _Optional[_Union[MapSignKind, str]] = ..., resource_name: _Optional[str] = ..., label: _Optional[str] = ..., text: _Optional[str] = ..., text_before: _Optional[str] = ..., summary: _Optional[str] = ...) -> None: ...

class MapStateCause(_message.Message):
    __slots__ = ("from_screen_id", "action", "filled", "passages")
    FROM_SCREEN_ID_FIELD_NUMBER: _ClassVar[int]
    ACTION_FIELD_NUMBER: _ClassVar[int]
    FILLED_FIELD_NUMBER: _ClassVar[int]
    PASSAGES_FIELD_NUMBER: _ClassVar[int]
    from_screen_id: str
    action: MapAction
    filled: _containers.RepeatedScalarFieldContainer[str]
    passages: _containers.RepeatedCompositeFieldContainer[MapPassage]
    def __init__(self, from_screen_id: _Optional[str] = ..., action: _Optional[_Union[MapAction, _Mapping]] = ..., filled: _Optional[_Iterable[str]] = ..., passages: _Optional[_Iterable[_Union[MapPassage, _Mapping]]] = ...) -> None: ...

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
    __slots__ = ("id", "connection_id", "serial", "started_at_ms", "visits", "app_version", "crawled", "learned")
    ID_FIELD_NUMBER: _ClassVar[int]
    CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    SERIAL_FIELD_NUMBER: _ClassVar[int]
    STARTED_AT_MS_FIELD_NUMBER: _ClassVar[int]
    VISITS_FIELD_NUMBER: _ClassVar[int]
    APP_VERSION_FIELD_NUMBER: _ClassVar[int]
    CRAWLED_FIELD_NUMBER: _ClassVar[int]
    LEARNED_FIELD_NUMBER: _ClassVar[int]
    id: str
    connection_id: str
    serial: str
    started_at_ms: int
    visits: _containers.RepeatedCompositeFieldContainer[MapVisit]
    app_version: _evidence_pb2.AppVersion
    crawled: bool
    learned: bool
    def __init__(self, id: _Optional[str] = ..., connection_id: _Optional[str] = ..., serial: _Optional[str] = ..., started_at_ms: _Optional[int] = ..., visits: _Optional[_Iterable[_Union[MapVisit, _Mapping]]] = ..., app_version: _Optional[_Union[_evidence_pb2.AppVersion, _Mapping]] = ..., crawled: _Optional[bool] = ..., learned: _Optional[bool] = ...) -> None: ...

class MapVisit(_message.Message):
    __slots__ = ("screen_id", "look", "call_seq", "evidence_id", "action", "target", "touch_x", "touch_y", "display_width", "display_height", "locales", "night_mode", "font_scale", "after_cut")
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
    LOCALES_FIELD_NUMBER: _ClassVar[int]
    NIGHT_MODE_FIELD_NUMBER: _ClassVar[int]
    FONT_SCALE_FIELD_NUMBER: _ClassVar[int]
    AFTER_CUT_FIELD_NUMBER: _ClassVar[int]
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
    locales: str
    night_mode: bool
    font_scale: float
    after_cut: bool
    def __init__(self, screen_id: _Optional[str] = ..., look: _Optional[str] = ..., call_seq: _Optional[int] = ..., evidence_id: _Optional[str] = ..., action: _Optional[_Union[MapAction, _Mapping]] = ..., target: _Optional[_Union[_command_pb2.Bounds, _Mapping]] = ..., touch_x: _Optional[int] = ..., touch_y: _Optional[int] = ..., display_width: _Optional[int] = ..., display_height: _Optional[int] = ..., locales: _Optional[str] = ..., night_mode: _Optional[bool] = ..., font_scale: _Optional[float] = ..., after_cut: _Optional[bool] = ...) -> None: ...

class LocateScreenRequest(_message.Message):
    __slots__ = ("client_connection_id", "attached_device_id", "snapshot_id", "selection", "package_name", "map_name")
    CLIENT_CONNECTION_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    SNAPSHOT_ID_FIELD_NUMBER: _ClassVar[int]
    SELECTION_FIELD_NUMBER: _ClassVar[int]
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    MAP_NAME_FIELD_NUMBER: _ClassVar[int]
    client_connection_id: str
    attached_device_id: str
    snapshot_id: int
    selection: _history_pb2.HistorySelection
    package_name: str
    map_name: str
    def __init__(self, client_connection_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., snapshot_id: _Optional[int] = ..., selection: _Optional[_Union[_history_pb2.HistorySelection, _Mapping]] = ..., package_name: _Optional[str] = ..., map_name: _Optional[str] = ...) -> None: ...

class LocateScreenResponse(_message.Message):
    __slots__ = ("screen_id", "known", "look", "other_package")
    SCREEN_ID_FIELD_NUMBER: _ClassVar[int]
    KNOWN_FIELD_NUMBER: _ClassVar[int]
    LOOK_FIELD_NUMBER: _ClassVar[int]
    OTHER_PACKAGE_FIELD_NUMBER: _ClassVar[int]
    screen_id: str
    known: bool
    look: str
    other_package: str
    def __init__(self, screen_id: _Optional[str] = ..., known: _Optional[bool] = ..., look: _Optional[str] = ..., other_package: _Optional[str] = ...) -> None: ...

class CompareMapsRequest(_message.Message):
    __slots__ = ("before", "after")
    BEFORE_FIELD_NUMBER: _ClassVar[int]
    AFTER_FIELD_NUMBER: _ClassVar[int]
    before: MapSide
    after: MapSide
    def __init__(self, before: _Optional[_Union[MapSide, _Mapping]] = ..., after: _Optional[_Union[MapSide, _Mapping]] = ...) -> None: ...

class MapSide(_message.Message):
    __slots__ = ("selection", "package_name", "map_name", "app_version")
    SELECTION_FIELD_NUMBER: _ClassVar[int]
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    MAP_NAME_FIELD_NUMBER: _ClassVar[int]
    APP_VERSION_FIELD_NUMBER: _ClassVar[int]
    selection: _history_pb2.HistorySelection
    package_name: str
    map_name: str
    app_version: str
    def __init__(self, selection: _Optional[_Union[_history_pb2.HistorySelection, _Mapping]] = ..., package_name: _Optional[str] = ..., map_name: _Optional[str] = ..., app_version: _Optional[str] = ...) -> None: ...

class CompareMapsResponse(_message.Message):
    __slots__ = ("map", "before_lane_ids", "after_lane_ids", "changes")
    MAP_FIELD_NUMBER: _ClassVar[int]
    BEFORE_LANE_IDS_FIELD_NUMBER: _ClassVar[int]
    AFTER_LANE_IDS_FIELD_NUMBER: _ClassVar[int]
    CHANGES_FIELD_NUMBER: _ClassVar[int]
    map: AppMap
    before_lane_ids: _containers.RepeatedScalarFieldContainer[str]
    after_lane_ids: _containers.RepeatedScalarFieldContainer[str]
    changes: _containers.RepeatedCompositeFieldContainer[ScreenChange]
    def __init__(self, map: _Optional[_Union[AppMap, _Mapping]] = ..., before_lane_ids: _Optional[_Iterable[str]] = ..., after_lane_ids: _Optional[_Iterable[str]] = ..., changes: _Optional[_Iterable[_Union[ScreenChange, _Mapping]]] = ...) -> None: ...

class ScreenChange(_message.Message):
    __slots__ = ("screen_id", "kind", "added", "removed", "before_evidence_id", "after_evidence_id", "new_state_ids", "not_seen_state_ids")
    SCREEN_ID_FIELD_NUMBER: _ClassVar[int]
    KIND_FIELD_NUMBER: _ClassVar[int]
    ADDED_FIELD_NUMBER: _ClassVar[int]
    REMOVED_FIELD_NUMBER: _ClassVar[int]
    BEFORE_EVIDENCE_ID_FIELD_NUMBER: _ClassVar[int]
    AFTER_EVIDENCE_ID_FIELD_NUMBER: _ClassVar[int]
    NEW_STATE_IDS_FIELD_NUMBER: _ClassVar[int]
    NOT_SEEN_STATE_IDS_FIELD_NUMBER: _ClassVar[int]
    screen_id: str
    kind: ScreenChangeKind
    added: _containers.RepeatedCompositeFieldContainer[MapControl]
    removed: _containers.RepeatedCompositeFieldContainer[MapControl]
    before_evidence_id: str
    after_evidence_id: str
    new_state_ids: _containers.RepeatedScalarFieldContainer[str]
    not_seen_state_ids: _containers.RepeatedScalarFieldContainer[str]
    def __init__(self, screen_id: _Optional[str] = ..., kind: _Optional[_Union[ScreenChangeKind, str]] = ..., added: _Optional[_Iterable[_Union[MapControl, _Mapping]]] = ..., removed: _Optional[_Iterable[_Union[MapControl, _Mapping]]] = ..., before_evidence_id: _Optional[str] = ..., after_evidence_id: _Optional[str] = ..., new_state_ids: _Optional[_Iterable[str]] = ..., not_seen_state_ids: _Optional[_Iterable[str]] = ...) -> None: ...

class FindWayRequest(_message.Message):
    __slots__ = ("selection", "package_name", "map_name", "from_screen_id", "to_screen_id")
    SELECTION_FIELD_NUMBER: _ClassVar[int]
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    MAP_NAME_FIELD_NUMBER: _ClassVar[int]
    FROM_SCREEN_ID_FIELD_NUMBER: _ClassVar[int]
    TO_SCREEN_ID_FIELD_NUMBER: _ClassVar[int]
    selection: _history_pb2.HistorySelection
    package_name: str
    map_name: str
    from_screen_id: str
    to_screen_id: str
    def __init__(self, selection: _Optional[_Union[_history_pb2.HistorySelection, _Mapping]] = ..., package_name: _Optional[str] = ..., map_name: _Optional[str] = ..., from_screen_id: _Optional[str] = ..., to_screen_id: _Optional[str] = ...) -> None: ...

class FindWayResponse(_message.Message):
    __slots__ = ("found", "steps")
    FOUND_FIELD_NUMBER: _ClassVar[int]
    STEPS_FIELD_NUMBER: _ClassVar[int]
    found: bool
    steps: _containers.RepeatedCompositeFieldContainer[MapWayStep]
    def __init__(self, found: _Optional[bool] = ..., steps: _Optional[_Iterable[_Union[MapWayStep, _Mapping]]] = ...) -> None: ...

class MapWayStep(_message.Message):
    __slots__ = ("arrow", "before")
    ARROW_FIELD_NUMBER: _ClassVar[int]
    BEFORE_FIELD_NUMBER: _ClassVar[int]
    arrow: MapArrow
    before: _containers.RepeatedCompositeFieldContainer[MapAction]
    def __init__(self, arrow: _Optional[_Union[MapArrow, _Mapping]] = ..., before: _Optional[_Iterable[_Union[MapAction, _Mapping]]] = ...) -> None: ...

class MapControl(_message.Message):
    __slots__ = ("resource_name", "text")
    RESOURCE_NAME_FIELD_NUMBER: _ClassVar[int]
    TEXT_FIELD_NUMBER: _ClassVar[int]
    resource_name: str
    text: str
    def __init__(self, resource_name: _Optional[str] = ..., text: _Optional[str] = ...) -> None: ...

class SavedMap(_message.Message):
    __slots__ = ("name", "package_name", "created_at_ms", "updated_at_ms", "lanes", "visits", "retained_bytes")
    NAME_FIELD_NUMBER: _ClassVar[int]
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    CREATED_AT_MS_FIELD_NUMBER: _ClassVar[int]
    UPDATED_AT_MS_FIELD_NUMBER: _ClassVar[int]
    LANES_FIELD_NUMBER: _ClassVar[int]
    VISITS_FIELD_NUMBER: _ClassVar[int]
    RETAINED_BYTES_FIELD_NUMBER: _ClassVar[int]
    name: str
    package_name: str
    created_at_ms: int
    updated_at_ms: int
    lanes: int
    visits: int
    retained_bytes: int
    def __init__(self, name: _Optional[str] = ..., package_name: _Optional[str] = ..., created_at_ms: _Optional[int] = ..., updated_at_ms: _Optional[int] = ..., lanes: _Optional[int] = ..., visits: _Optional[int] = ..., retained_bytes: _Optional[int] = ...) -> None: ...

class AddToMapRequest(_message.Message):
    __slots__ = ("map_name", "selection", "package_name", "crawl", "read_screens")
    MAP_NAME_FIELD_NUMBER: _ClassVar[int]
    SELECTION_FIELD_NUMBER: _ClassVar[int]
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    CRAWL_FIELD_NUMBER: _ClassVar[int]
    READ_SCREENS_FIELD_NUMBER: _ClassVar[int]
    map_name: str
    selection: _history_pb2.HistorySelection
    package_name: str
    crawl: CrawlReport
    read_screens: bool
    def __init__(self, map_name: _Optional[str] = ..., selection: _Optional[_Union[_history_pb2.HistorySelection, _Mapping]] = ..., package_name: _Optional[str] = ..., crawl: _Optional[_Union[CrawlReport, _Mapping]] = ..., read_screens: _Optional[bool] = ...) -> None: ...

class CrawlReport(_message.Message):
    __slots__ = ("unopened",)
    UNOPENED_FIELD_NUMBER: _ClassVar[int]
    unopened: _containers.RepeatedCompositeFieldContainer[UnopenedControl]
    def __init__(self, unopened: _Optional[_Iterable[_Union[UnopenedControl, _Mapping]]] = ...) -> None: ...

class UnopenedControl(_message.Message):
    __slots__ = ("evidence_id", "control", "reason", "detail")
    EVIDENCE_ID_FIELD_NUMBER: _ClassVar[int]
    CONTROL_FIELD_NUMBER: _ClassVar[int]
    REASON_FIELD_NUMBER: _ClassVar[int]
    DETAIL_FIELD_NUMBER: _ClassVar[int]
    evidence_id: str
    control: str
    reason: UnopenedReason
    detail: str
    def __init__(self, evidence_id: _Optional[str] = ..., control: _Optional[str] = ..., reason: _Optional[_Union[UnopenedReason, str]] = ..., detail: _Optional[str] = ...) -> None: ...

class AddToMapResponse(_message.Message):
    __slots__ = ("map", "added_visits", "unread_screens")
    MAP_FIELD_NUMBER: _ClassVar[int]
    ADDED_VISITS_FIELD_NUMBER: _ClassVar[int]
    UNREAD_SCREENS_FIELD_NUMBER: _ClassVar[int]
    map: SavedMap
    added_visits: int
    unread_screens: _containers.RepeatedCompositeFieldContainer[UnreadScreen]
    def __init__(self, map: _Optional[_Union[SavedMap, _Mapping]] = ..., added_visits: _Optional[int] = ..., unread_screens: _Optional[_Iterable[_Union[UnreadScreen, _Mapping]]] = ...) -> None: ...

class UnreadScreen(_message.Message):
    __slots__ = ("serial", "reason", "detail")
    SERIAL_FIELD_NUMBER: _ClassVar[int]
    REASON_FIELD_NUMBER: _ClassVar[int]
    DETAIL_FIELD_NUMBER: _ClassVar[int]
    serial: str
    reason: _evidence_pb2.EvidenceMissingReason
    detail: str
    def __init__(self, serial: _Optional[str] = ..., reason: _Optional[_Union[_evidence_pb2.EvidenceMissingReason, str]] = ..., detail: _Optional[str] = ...) -> None: ...

class ListMapsRequest(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class ListMapsResponse(_message.Message):
    __slots__ = ("maps",)
    MAPS_FIELD_NUMBER: _ClassVar[int]
    maps: _containers.RepeatedCompositeFieldContainer[SavedMap]
    def __init__(self, maps: _Optional[_Iterable[_Union[SavedMap, _Mapping]]] = ...) -> None: ...

class DeleteMapRequest(_message.Message):
    __slots__ = ("map_name",)
    MAP_NAME_FIELD_NUMBER: _ClassVar[int]
    map_name: str
    def __init__(self, map_name: _Optional[str] = ...) -> None: ...

class DeleteMapResponse(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class EditMapRequest(_message.Message):
    __slots__ = ("map_name", "merge", "separate", "rename", "hide", "undo_edit_id", "merge_states", "hide_state")
    MAP_NAME_FIELD_NUMBER: _ClassVar[int]
    MERGE_FIELD_NUMBER: _ClassVar[int]
    SEPARATE_FIELD_NUMBER: _ClassVar[int]
    RENAME_FIELD_NUMBER: _ClassVar[int]
    HIDE_FIELD_NUMBER: _ClassVar[int]
    UNDO_EDIT_ID_FIELD_NUMBER: _ClassVar[int]
    MERGE_STATES_FIELD_NUMBER: _ClassVar[int]
    HIDE_STATE_FIELD_NUMBER: _ClassVar[int]
    map_name: str
    merge: MergeScreens
    separate: SeparateLook
    rename: RenameScreen
    hide: HideScreen
    undo_edit_id: str
    merge_states: MergeStates
    hide_state: HideState
    def __init__(self, map_name: _Optional[str] = ..., merge: _Optional[_Union[MergeScreens, _Mapping]] = ..., separate: _Optional[_Union[SeparateLook, _Mapping]] = ..., rename: _Optional[_Union[RenameScreen, _Mapping]] = ..., hide: _Optional[_Union[HideScreen, _Mapping]] = ..., undo_edit_id: _Optional[str] = ..., merge_states: _Optional[_Union[MergeStates, _Mapping]] = ..., hide_state: _Optional[_Union[HideState, _Mapping]] = ...) -> None: ...

class EditMapResponse(_message.Message):
    __slots__ = ("map",)
    MAP_FIELD_NUMBER: _ClassVar[int]
    map: AppMap
    def __init__(self, map: _Optional[_Union[AppMap, _Mapping]] = ...) -> None: ...

class MergeScreens(_message.Message):
    __slots__ = ("screen_ids",)
    SCREEN_IDS_FIELD_NUMBER: _ClassVar[int]
    screen_ids: _containers.RepeatedScalarFieldContainer[str]
    def __init__(self, screen_ids: _Optional[_Iterable[str]] = ...) -> None: ...

class SeparateLook(_message.Message):
    __slots__ = ("screen_id", "evidence_id")
    SCREEN_ID_FIELD_NUMBER: _ClassVar[int]
    EVIDENCE_ID_FIELD_NUMBER: _ClassVar[int]
    screen_id: str
    evidence_id: str
    def __init__(self, screen_id: _Optional[str] = ..., evidence_id: _Optional[str] = ...) -> None: ...

class RenameScreen(_message.Message):
    __slots__ = ("screen_id", "name")
    SCREEN_ID_FIELD_NUMBER: _ClassVar[int]
    NAME_FIELD_NUMBER: _ClassVar[int]
    screen_id: str
    name: str
    def __init__(self, screen_id: _Optional[str] = ..., name: _Optional[str] = ...) -> None: ...

class HideScreen(_message.Message):
    __slots__ = ("screen_id",)
    SCREEN_ID_FIELD_NUMBER: _ClassVar[int]
    screen_id: str
    def __init__(self, screen_id: _Optional[str] = ...) -> None: ...

class MergeStates(_message.Message):
    __slots__ = ("state_ids",)
    STATE_IDS_FIELD_NUMBER: _ClassVar[int]
    state_ids: _containers.RepeatedScalarFieldContainer[str]
    def __init__(self, state_ids: _Optional[_Iterable[str]] = ...) -> None: ...

class HideState(_message.Message):
    __slots__ = ("state_id",)
    STATE_ID_FIELD_NUMBER: _ClassVar[int]
    state_id: str
    def __init__(self, state_id: _Optional[str] = ...) -> None: ...

class MapEdit(_message.Message):
    __slots__ = ("id", "at_ms", "summary")
    ID_FIELD_NUMBER: _ClassVar[int]
    AT_MS_FIELD_NUMBER: _ClassVar[int]
    SUMMARY_FIELD_NUMBER: _ClassVar[int]
    id: str
    at_ms: int
    summary: str
    def __init__(self, id: _Optional[str] = ..., at_ms: _Optional[int] = ..., summary: _Optional[str] = ...) -> None: ...

class GetMapPictureRequest(_message.Message):
    __slots__ = ("map_name", "evidence_id")
    MAP_NAME_FIELD_NUMBER: _ClassVar[int]
    EVIDENCE_ID_FIELD_NUMBER: _ClassVar[int]
    map_name: str
    evidence_id: str
    def __init__(self, map_name: _Optional[str] = ..., evidence_id: _Optional[str] = ...) -> None: ...

class GetMapPictureResponse(_message.Message):
    __slots__ = ("jpeg",)
    JPEG_FIELD_NUMBER: _ClassVar[int]
    jpeg: bytes
    def __init__(self, jpeg: _Optional[bytes] = ...) -> None: ...

class ExportMapRequest(_message.Message):
    __slots__ = ("map_name",)
    MAP_NAME_FIELD_NUMBER: _ClassVar[int]
    map_name: str
    def __init__(self, map_name: _Optional[str] = ...) -> None: ...

class ExportMapResponse(_message.Message):
    __slots__ = ("chunk",)
    CHUNK_FIELD_NUMBER: _ClassVar[int]
    chunk: bytes
    def __init__(self, chunk: _Optional[bytes] = ...) -> None: ...

class ImportMapRequest(_message.Message):
    __slots__ = ("map_name", "chunk")
    MAP_NAME_FIELD_NUMBER: _ClassVar[int]
    CHUNK_FIELD_NUMBER: _ClassVar[int]
    map_name: str
    chunk: bytes
    def __init__(self, map_name: _Optional[str] = ..., chunk: _Optional[bytes] = ...) -> None: ...

class ImportMapResponse(_message.Message):
    __slots__ = ("map",)
    MAP_FIELD_NUMBER: _ClassVar[int]
    map: SavedMap
    def __init__(self, map: _Optional[_Union[SavedMap, _Mapping]] = ...) -> None: ...

class SetLearningRequest(_message.Message):
    __slots__ = ("package_name", "on", "map_name", "pictures")
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    ON_FIELD_NUMBER: _ClassVar[int]
    MAP_NAME_FIELD_NUMBER: _ClassVar[int]
    PICTURES_FIELD_NUMBER: _ClassVar[int]
    package_name: str
    on: bool
    map_name: str
    pictures: bool
    def __init__(self, package_name: _Optional[str] = ..., on: _Optional[bool] = ..., map_name: _Optional[str] = ..., pictures: _Optional[bool] = ...) -> None: ...

class SetLearningResponse(_message.Message):
    __slots__ = ("app",)
    APP_FIELD_NUMBER: _ClassVar[int]
    app: LearnedApp
    def __init__(self, app: _Optional[_Union[LearnedApp, _Mapping]] = ...) -> None: ...

class ListLearningRequest(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class ListLearningResponse(_message.Message):
    __slots__ = ("apps",)
    APPS_FIELD_NUMBER: _ClassVar[int]
    apps: _containers.RepeatedCompositeFieldContainer[LearnedApp]
    def __init__(self, apps: _Optional[_Iterable[_Union[LearnedApp, _Mapping]]] = ...) -> None: ...

class LearnedApp(_message.Message):
    __slots__ = ("package_name", "map_name", "pictures", "since_ms", "last_added_at_ms", "visits", "stopped")
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    MAP_NAME_FIELD_NUMBER: _ClassVar[int]
    PICTURES_FIELD_NUMBER: _ClassVar[int]
    SINCE_MS_FIELD_NUMBER: _ClassVar[int]
    LAST_ADDED_AT_MS_FIELD_NUMBER: _ClassVar[int]
    VISITS_FIELD_NUMBER: _ClassVar[int]
    STOPPED_FIELD_NUMBER: _ClassVar[int]
    package_name: str
    map_name: str
    pictures: bool
    since_ms: int
    last_added_at_ms: int
    visits: int
    stopped: str
    def __init__(self, package_name: _Optional[str] = ..., map_name: _Optional[str] = ..., pictures: _Optional[bool] = ..., since_ms: _Optional[int] = ..., last_added_at_ms: _Optional[int] = ..., visits: _Optional[int] = ..., stopped: _Optional[str] = ...) -> None: ...
