# ruff: noqa
from . import selector_pb2 as _selector_pb2
from google.protobuf.internal import containers as _containers
from google.protobuf.internal import enum_type_wrapper as _enum_type_wrapper
from google.protobuf import descriptor as _descriptor
from google.protobuf import message as _message
from collections.abc import Iterable as _Iterable, Mapping as _Mapping
from typing import ClassVar as _ClassVar, Optional as _Optional, Union as _Union

DESCRIPTOR: _descriptor.FileDescriptor

class ErrorCode(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    ERR_UNSPECIFIED: _ClassVar[ErrorCode]
    ERR_INVALID_REQUEST: _ClassVar[ErrorCode]
    ERR_INVALID_SELECTOR: _ClassVar[ErrorCode]
    ERR_UNSUPPORTED: _ClassVar[ErrorCode]
    ERR_UNAUTHENTICATED: _ClassVar[ErrorCode]
    ERR_SESSION_MISMATCH: _ClassVar[ErrorCode]
    ERR_DUPLICATE_OR_STALE: _ClassVar[ErrorCode]
    ERR_OVERLOADED: _ClassVar[ErrorCode]
    ERR_AUT_MISMATCH: _ClassVar[ErrorCode]
    ERR_NOT_FOUND: _ClassVar[ErrorCode]
    ERR_AMBIGUOUS: _ClassVar[ErrorCode]
    ERR_NOT_INTERACTABLE: _ClassVar[ErrorCode]
    ERR_STALE_DURING_COMMAND: _ClassVar[ErrorCode]
    ERR_ACTION_REJECTED: _ClassVar[ErrorCode]
    ERR_WAIT_TIMEOUT: _ClassVar[ErrorCode]
    ERR_CANCELLED: _ClassVar[ErrorCode]
    ERR_DEADLINE_EXCEEDED: _ClassVar[ErrorCode]
    ERR_AUT_NOT_INSTALLED: _ClassVar[ErrorCode]
    ERR_AUT_CRASHED: _ClassVar[ErrorCode]
    ERR_AUT_ANR: _ClassVar[ErrorCode]
    ERR_SYNC_PROVIDER_UNAVAILABLE: _ClassVar[ErrorCode]
    ERR_DRIVER_UNHEALTHY: _ClassVar[ErrorCode]
    ERR_TRANSPORT_LOST: _ClassVar[ErrorCode]
    ERR_INDETERMINATE: _ClassVar[ErrorCode]
    ERR_ARTIFACT_TRANSFER_FAILED: _ClassVar[ErrorCode]
    ERR_PAYLOAD_TOO_LARGE: _ClassVar[ErrorCode]
    ERR_INTERNAL: _ClassVar[ErrorCode]
    ERR_UNKNOWN: _ClassVar[ErrorCode]
    ERR_STALE_BEFORE_INPUT: _ClassVar[ErrorCode]

class Direction(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    DIR_UNSPECIFIED: _ClassVar[Direction]
    DIR_UP: _ClassVar[Direction]
    DIR_DOWN: _ClassVar[Direction]
    DIR_LEFT: _ClassVar[Direction]
    DIR_RIGHT: _ClassVar[Direction]

class StabilitySignal(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    STABILITY_UNSPECIFIED: _ClassVar[StabilitySignal]
    STABILITY_TREE: _ClassVar[StabilitySignal]
    STABILITY_PIXELS: _ClassVar[StabilitySignal]
    STABILITY_ALL: _ClassVar[StabilitySignal]

class SystemPanel(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    SYSTEM_PANEL_UNSPECIFIED: _ClassVar[SystemPanel]
    SYSTEM_PANEL_NOTIFICATIONS: _ClassVar[SystemPanel]
    SYSTEM_PANEL_QUICK_SETTINGS: _ClassVar[SystemPanel]

class Orientation(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    ORIENTATION_UNSPECIFIED: _ClassVar[Orientation]
    ORIENTATION_PORTRAIT: _ClassVar[Orientation]
    ORIENTATION_LANDSCAPE: _ClassVar[Orientation]

class DisplayRotation(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    DISPLAY_ROTATION_UNSPECIFIED: _ClassVar[DisplayRotation]
    DISPLAY_ROTATION_NATURAL: _ClassVar[DisplayRotation]
    DISPLAY_ROTATION_LEFT: _ClassVar[DisplayRotation]
    DISPLAY_ROTATION_UPSIDE_DOWN: _ClassVar[DisplayRotation]
    DISPLAY_ROTATION_RIGHT: _ClassVar[DisplayRotation]

class PinchDirection(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    PINCH_UNSPECIFIED: _ClassVar[PinchDirection]
    PINCH_OPEN: _ClassVar[PinchDirection]
    PINCH_CLOSE: _ClassVar[PinchDirection]

class PermissionChoice(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    PERMISSION_CHOICE_UNSPECIFIED: _ClassVar[PermissionChoice]
    PERMISSION_ALLOW: _ClassVar[PermissionChoice]
    PERMISSION_ALLOW_FOREGROUND_ONLY: _ClassVar[PermissionChoice]
    PERMISSION_ALLOW_ONE_TIME: _ClassVar[PermissionChoice]
    PERMISSION_ALLOW_ALWAYS: _ClassVar[PermissionChoice]
    PERMISSION_ALLOW_SELECTED: _ClassVar[PermissionChoice]
    PERMISSION_ALLOW_ALL: _ClassVar[PermissionChoice]
    PERMISSION_DENY: _ClassVar[PermissionChoice]
    PERMISSION_DENY_AND_DONT_ASK_AGAIN: _ClassVar[PermissionChoice]
    PERMISSION_KEEP_FOREGROUND_ONLY: _ClassVar[PermissionChoice]
    PERMISSION_KEEP_ONE_TIME: _ClassVar[PermissionChoice]

class LocationAccuracy(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    LOCATION_ACCURACY_UNSPECIFIED: _ClassVar[LocationAccuracy]
    LOCATION_PRECISE: _ClassVar[LocationAccuracy]
    LOCATION_APPROXIMATE: _ClassVar[LocationAccuracy]

class StandardAction(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    STANDARD_ACTION_UNSPECIFIED: _ClassVar[StandardAction]
    A11Y_EXPAND: _ClassVar[StandardAction]
    A11Y_COLLAPSE: _ClassVar[StandardAction]
    A11Y_DISMISS: _ClassVar[StandardAction]
    A11Y_SCROLL_FORWARD: _ClassVar[StandardAction]
    A11Y_SCROLL_BACKWARD: _ClassVar[StandardAction]
    A11Y_SCROLL_UP: _ClassVar[StandardAction]
    A11Y_SCROLL_DOWN: _ClassVar[StandardAction]
    A11Y_SCROLL_LEFT: _ClassVar[StandardAction]
    A11Y_SCROLL_RIGHT: _ClassVar[StandardAction]
    A11Y_PAGE_UP: _ClassVar[StandardAction]
    A11Y_PAGE_DOWN: _ClassVar[StandardAction]
    A11Y_PAGE_LEFT: _ClassVar[StandardAction]
    A11Y_PAGE_RIGHT: _ClassVar[StandardAction]
    A11Y_SHOW_ON_SCREEN: _ClassVar[StandardAction]
    A11Y_CONTEXT_CLICK: _ClassVar[StandardAction]
    A11Y_PRESS_AND_HOLD: _ClassVar[StandardAction]
    A11Y_SELECT: _ClassVar[StandardAction]
    A11Y_CLEAR_SELECTION: _ClassVar[StandardAction]
    A11Y_FOCUS: _ClassVar[StandardAction]
    A11Y_CLEAR_FOCUS: _ClassVar[StandardAction]
    A11Y_COPY: _ClassVar[StandardAction]
    A11Y_CUT: _ClassVar[StandardAction]
    A11Y_PASTE: _ClassVar[StandardAction]

class RangeType(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    RANGE_TYPE_UNSPECIFIED: _ClassVar[RangeType]
    RANGE_INT: _ClassVar[RangeType]
    RANGE_FLOAT: _ClassVar[RangeType]
    RANGE_PERCENT: _ClassVar[RangeType]

class InputOutcome(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    INPUT_OUTCOME_UNSPECIFIED: _ClassVar[InputOutcome]
    INPUT_OUTCOME_NOT_SENT: _ClassVar[InputOutcome]
    INPUT_OUTCOME_COMPLETED: _ClassVar[InputOutcome]
    INPUT_OUTCOME_UNKNOWN: _ClassVar[InputOutcome]
    INPUT_OUTCOME_NOT_APPLICABLE: _ClassVar[InputOutcome]

class CheckpointStatus(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
    __slots__ = ()
    CHECKPOINT_STATUS_UNSPECIFIED: _ClassVar[CheckpointStatus]
    CHECKPOINT_STATUS_NOT_REQUESTED: _ClassVar[CheckpointStatus]
    CHECKPOINT_STATUS_CAPTURED: _ClassVar[CheckpointStatus]
    CHECKPOINT_STATUS_UNAVAILABLE: _ClassVar[CheckpointStatus]
    CHECKPOINT_STATUS_INTERRUPTED: _ClassVar[CheckpointStatus]
    CHECKPOINT_STATUS_SKIPPED: _ClassVar[CheckpointStatus]
ERR_UNSPECIFIED: ErrorCode
ERR_INVALID_REQUEST: ErrorCode
ERR_INVALID_SELECTOR: ErrorCode
ERR_UNSUPPORTED: ErrorCode
ERR_UNAUTHENTICATED: ErrorCode
ERR_SESSION_MISMATCH: ErrorCode
ERR_DUPLICATE_OR_STALE: ErrorCode
ERR_OVERLOADED: ErrorCode
ERR_AUT_MISMATCH: ErrorCode
ERR_NOT_FOUND: ErrorCode
ERR_AMBIGUOUS: ErrorCode
ERR_NOT_INTERACTABLE: ErrorCode
ERR_STALE_DURING_COMMAND: ErrorCode
ERR_ACTION_REJECTED: ErrorCode
ERR_WAIT_TIMEOUT: ErrorCode
ERR_CANCELLED: ErrorCode
ERR_DEADLINE_EXCEEDED: ErrorCode
ERR_AUT_NOT_INSTALLED: ErrorCode
ERR_AUT_CRASHED: ErrorCode
ERR_AUT_ANR: ErrorCode
ERR_SYNC_PROVIDER_UNAVAILABLE: ErrorCode
ERR_DRIVER_UNHEALTHY: ErrorCode
ERR_TRANSPORT_LOST: ErrorCode
ERR_INDETERMINATE: ErrorCode
ERR_ARTIFACT_TRANSFER_FAILED: ErrorCode
ERR_PAYLOAD_TOO_LARGE: ErrorCode
ERR_INTERNAL: ErrorCode
ERR_UNKNOWN: ErrorCode
ERR_STALE_BEFORE_INPUT: ErrorCode
DIR_UNSPECIFIED: Direction
DIR_UP: Direction
DIR_DOWN: Direction
DIR_LEFT: Direction
DIR_RIGHT: Direction
STABILITY_UNSPECIFIED: StabilitySignal
STABILITY_TREE: StabilitySignal
STABILITY_PIXELS: StabilitySignal
STABILITY_ALL: StabilitySignal
SYSTEM_PANEL_UNSPECIFIED: SystemPanel
SYSTEM_PANEL_NOTIFICATIONS: SystemPanel
SYSTEM_PANEL_QUICK_SETTINGS: SystemPanel
ORIENTATION_UNSPECIFIED: Orientation
ORIENTATION_PORTRAIT: Orientation
ORIENTATION_LANDSCAPE: Orientation
DISPLAY_ROTATION_UNSPECIFIED: DisplayRotation
DISPLAY_ROTATION_NATURAL: DisplayRotation
DISPLAY_ROTATION_LEFT: DisplayRotation
DISPLAY_ROTATION_UPSIDE_DOWN: DisplayRotation
DISPLAY_ROTATION_RIGHT: DisplayRotation
PINCH_UNSPECIFIED: PinchDirection
PINCH_OPEN: PinchDirection
PINCH_CLOSE: PinchDirection
PERMISSION_CHOICE_UNSPECIFIED: PermissionChoice
PERMISSION_ALLOW: PermissionChoice
PERMISSION_ALLOW_FOREGROUND_ONLY: PermissionChoice
PERMISSION_ALLOW_ONE_TIME: PermissionChoice
PERMISSION_ALLOW_ALWAYS: PermissionChoice
PERMISSION_ALLOW_SELECTED: PermissionChoice
PERMISSION_ALLOW_ALL: PermissionChoice
PERMISSION_DENY: PermissionChoice
PERMISSION_DENY_AND_DONT_ASK_AGAIN: PermissionChoice
PERMISSION_KEEP_FOREGROUND_ONLY: PermissionChoice
PERMISSION_KEEP_ONE_TIME: PermissionChoice
LOCATION_ACCURACY_UNSPECIFIED: LocationAccuracy
LOCATION_PRECISE: LocationAccuracy
LOCATION_APPROXIMATE: LocationAccuracy
STANDARD_ACTION_UNSPECIFIED: StandardAction
A11Y_EXPAND: StandardAction
A11Y_COLLAPSE: StandardAction
A11Y_DISMISS: StandardAction
A11Y_SCROLL_FORWARD: StandardAction
A11Y_SCROLL_BACKWARD: StandardAction
A11Y_SCROLL_UP: StandardAction
A11Y_SCROLL_DOWN: StandardAction
A11Y_SCROLL_LEFT: StandardAction
A11Y_SCROLL_RIGHT: StandardAction
A11Y_PAGE_UP: StandardAction
A11Y_PAGE_DOWN: StandardAction
A11Y_PAGE_LEFT: StandardAction
A11Y_PAGE_RIGHT: StandardAction
A11Y_SHOW_ON_SCREEN: StandardAction
A11Y_CONTEXT_CLICK: StandardAction
A11Y_PRESS_AND_HOLD: StandardAction
A11Y_SELECT: StandardAction
A11Y_CLEAR_SELECTION: StandardAction
A11Y_FOCUS: StandardAction
A11Y_CLEAR_FOCUS: StandardAction
A11Y_COPY: StandardAction
A11Y_CUT: StandardAction
A11Y_PASTE: StandardAction
RANGE_TYPE_UNSPECIFIED: RangeType
RANGE_INT: RangeType
RANGE_FLOAT: RangeType
RANGE_PERCENT: RangeType
INPUT_OUTCOME_UNSPECIFIED: InputOutcome
INPUT_OUTCOME_NOT_SENT: InputOutcome
INPUT_OUTCOME_COMPLETED: InputOutcome
INPUT_OUTCOME_UNKNOWN: InputOutcome
INPUT_OUTCOME_NOT_APPLICABLE: InputOutcome
CHECKPOINT_STATUS_UNSPECIFIED: CheckpointStatus
CHECKPOINT_STATUS_NOT_REQUESTED: CheckpointStatus
CHECKPOINT_STATUS_CAPTURED: CheckpointStatus
CHECKPOINT_STATUS_UNAVAILABLE: CheckpointStatus
CHECKPOINT_STATUS_INTERRUPTED: CheckpointStatus
CHECKPOINT_STATUS_SKIPPED: CheckpointStatus

class DeviceInfoQuery(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class PressKey(_message.Message):
    __slots__ = ("key_code", "long_press", "duration_ms", "count", "interval_ms")
    KEY_CODE_FIELD_NUMBER: _ClassVar[int]
    LONG_PRESS_FIELD_NUMBER: _ClassVar[int]
    DURATION_MS_FIELD_NUMBER: _ClassVar[int]
    COUNT_FIELD_NUMBER: _ClassVar[int]
    INTERVAL_MS_FIELD_NUMBER: _ClassVar[int]
    key_code: int
    long_press: bool
    duration_ms: int
    count: int
    interval_ms: int
    def __init__(self, key_code: _Optional[int] = ..., long_press: _Optional[bool] = ..., duration_ms: _Optional[int] = ..., count: _Optional[int] = ..., interval_ms: _Optional[int] = ...) -> None: ...

class OpenSystemPanel(_message.Message):
    __slots__ = ("panel",)
    PANEL_FIELD_NUMBER: _ClassVar[int]
    panel: SystemPanel
    def __init__(self, panel: _Optional[_Union[SystemPanel, str]] = ...) -> None: ...

class SetOrientation(_message.Message):
    __slots__ = ("orientation",)
    ORIENTATION_FIELD_NUMBER: _ClassVar[int]
    orientation: Orientation
    def __init__(self, orientation: _Optional[_Union[Orientation, str]] = ...) -> None: ...

class SetDisplayRotation(_message.Message):
    __slots__ = ("rotation",)
    ROTATION_FIELD_NUMBER: _ClassVar[int]
    rotation: DisplayRotation
    def __init__(self, rotation: _Optional[_Union[DisplayRotation, str]] = ...) -> None: ...

class UnfreezeRotation(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class DismissKeyguard(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class DumpHierarchy(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class Exists(_message.Message):
    __slots__ = ("selector",)
    SELECTOR_FIELD_NUMBER: _ClassVar[int]
    selector: _selector_pb2.Selector
    def __init__(self, selector: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ...) -> None: ...

class Count(_message.Message):
    __slots__ = ("selector",)
    SELECTOR_FIELD_NUMBER: _ClassVar[int]
    selector: _selector_pb2.Selector
    def __init__(self, selector: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ...) -> None: ...

class Snapshot(_message.Message):
    __slots__ = ("selector",)
    SELECTOR_FIELD_NUMBER: _ClassVar[int]
    selector: _selector_pb2.Selector
    def __init__(self, selector: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ...) -> None: ...

class WaitVisible(_message.Message):
    __slots__ = ("selector", "exactly_one")
    SELECTOR_FIELD_NUMBER: _ClassVar[int]
    EXACTLY_ONE_FIELD_NUMBER: _ClassVar[int]
    selector: _selector_pb2.Selector
    exactly_one: bool
    def __init__(self, selector: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ..., exactly_one: _Optional[bool] = ...) -> None: ...

class WaitGone(_message.Message):
    __slots__ = ("selector",)
    SELECTOR_FIELD_NUMBER: _ClassVar[int]
    selector: _selector_pb2.Selector
    def __init__(self, selector: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ...) -> None: ...

class WaitCount(_message.Message):
    __slots__ = ("selector", "expected")
    SELECTOR_FIELD_NUMBER: _ClassVar[int]
    EXPECTED_FIELD_NUMBER: _ClassVar[int]
    selector: _selector_pb2.Selector
    expected: int
    def __init__(self, selector: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ..., expected: _Optional[int] = ...) -> None: ...

class WaitState(_message.Message):
    __slots__ = ("selector", "condition")
    SELECTOR_FIELD_NUMBER: _ClassVar[int]
    CONDITION_FIELD_NUMBER: _ClassVar[int]
    selector: _selector_pb2.Selector
    condition: _selector_pb2.Node
    def __init__(self, selector: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ..., condition: _Optional[_Union[_selector_pb2.Node, _Mapping]] = ...) -> None: ...

class WaitStable(_message.Message):
    __slots__ = ("stable_for_ms", "visible", "gone", "count", "state")
    STABLE_FOR_MS_FIELD_NUMBER: _ClassVar[int]
    VISIBLE_FIELD_NUMBER: _ClassVar[int]
    GONE_FIELD_NUMBER: _ClassVar[int]
    COUNT_FIELD_NUMBER: _ClassVar[int]
    STATE_FIELD_NUMBER: _ClassVar[int]
    stable_for_ms: int
    visible: WaitVisible
    gone: WaitGone
    count: WaitCount
    state: WaitState
    def __init__(self, stable_for_ms: _Optional[int] = ..., visible: _Optional[_Union[WaitVisible, _Mapping]] = ..., gone: _Optional[_Union[WaitGone, _Mapping]] = ..., count: _Optional[_Union[WaitCount, _Mapping]] = ..., state: _Optional[_Union[WaitState, _Mapping]] = ...) -> None: ...

class WaitAppVisible(_message.Message):
    __slots__ = ("package_name",)
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    package_name: str
    def __init__(self, package_name: _Optional[str] = ...) -> None: ...

class WaitScreenStable(_message.Message):
    __slots__ = ("package_name", "stable_for_ms", "signal")
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    STABLE_FOR_MS_FIELD_NUMBER: _ClassVar[int]
    SIGNAL_FIELD_NUMBER: _ClassVar[int]
    package_name: str
    stable_for_ms: int
    signal: StabilitySignal
    def __init__(self, package_name: _Optional[str] = ..., stable_for_ms: _Optional[int] = ..., signal: _Optional[_Union[StabilitySignal, str]] = ...) -> None: ...

class Tap(_message.Message):
    __slots__ = ("selector",)
    SELECTOR_FIELD_NUMBER: _ClassVar[int]
    selector: _selector_pb2.Selector
    def __init__(self, selector: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ...) -> None: ...

class LongTap(_message.Message):
    __slots__ = ("selector",)
    SELECTOR_FIELD_NUMBER: _ClassVar[int]
    selector: _selector_pb2.Selector
    def __init__(self, selector: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ...) -> None: ...

class MultiTap(_message.Message):
    __slots__ = ("selector", "count", "interval_ms")
    SELECTOR_FIELD_NUMBER: _ClassVar[int]
    COUNT_FIELD_NUMBER: _ClassVar[int]
    INTERVAL_MS_FIELD_NUMBER: _ClassVar[int]
    selector: _selector_pb2.Selector
    count: int
    interval_ms: int
    def __init__(self, selector: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ..., count: _Optional[int] = ..., interval_ms: _Optional[int] = ...) -> None: ...

class TimedPress(_message.Message):
    __slots__ = ("selector", "duration_ms")
    SELECTOR_FIELD_NUMBER: _ClassVar[int]
    DURATION_MS_FIELD_NUMBER: _ClassVar[int]
    selector: _selector_pb2.Selector
    duration_ms: int
    def __init__(self, selector: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ..., duration_ms: _Optional[int] = ...) -> None: ...

class TapOutsidePanel(_message.Message):
    __slots__ = ("selector", "allow_reach_below")
    SELECTOR_FIELD_NUMBER: _ClassVar[int]
    ALLOW_REACH_BELOW_FIELD_NUMBER: _ClassVar[int]
    selector: _selector_pb2.Selector
    allow_reach_below: bool
    def __init__(self, selector: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ..., allow_reach_below: _Optional[bool] = ...) -> None: ...

class OutsideTouch(_message.Message):
    __slots__ = ("x", "y", "panel")
    X_FIELD_NUMBER: _ClassVar[int]
    Y_FIELD_NUMBER: _ClassVar[int]
    PANEL_FIELD_NUMBER: _ClassVar[int]
    x: int
    y: int
    panel: str
    def __init__(self, x: _Optional[int] = ..., y: _Optional[int] = ..., panel: _Optional[str] = ...) -> None: ...

class SetText(_message.Message):
    __slots__ = ("selector", "text", "sensitive")
    SELECTOR_FIELD_NUMBER: _ClassVar[int]
    TEXT_FIELD_NUMBER: _ClassVar[int]
    SENSITIVE_FIELD_NUMBER: _ClassVar[int]
    selector: _selector_pb2.Selector
    text: str
    sensitive: bool
    def __init__(self, selector: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ..., text: _Optional[str] = ..., sensitive: _Optional[bool] = ...) -> None: ...

class TypeText(_message.Message):
    __slots__ = ("text", "sensitive")
    TEXT_FIELD_NUMBER: _ClassVar[int]
    SENSITIVE_FIELD_NUMBER: _ClassVar[int]
    text: str
    sensitive: bool
    def __init__(self, text: _Optional[str] = ..., sensitive: _Optional[bool] = ...) -> None: ...

class ClearText(_message.Message):
    __slots__ = ("selector",)
    SELECTOR_FIELD_NUMBER: _ClassVar[int]
    selector: _selector_pb2.Selector
    def __init__(self, selector: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ...) -> None: ...

class Swipe(_message.Message):
    __slots__ = ("selector", "direction", "distance_percent")
    SELECTOR_FIELD_NUMBER: _ClassVar[int]
    DIRECTION_FIELD_NUMBER: _ClassVar[int]
    DISTANCE_PERCENT_FIELD_NUMBER: _ClassVar[int]
    selector: _selector_pb2.Selector
    direction: Direction
    distance_percent: int
    def __init__(self, selector: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ..., direction: _Optional[_Union[Direction, str]] = ..., distance_percent: _Optional[int] = ...) -> None: ...

class Scroll(_message.Message):
    __slots__ = ("selector", "direction", "distance_percent")
    SELECTOR_FIELD_NUMBER: _ClassVar[int]
    DIRECTION_FIELD_NUMBER: _ClassVar[int]
    DISTANCE_PERCENT_FIELD_NUMBER: _ClassVar[int]
    selector: _selector_pb2.Selector
    direction: Direction
    distance_percent: int
    def __init__(self, selector: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ..., direction: _Optional[_Union[Direction, str]] = ..., distance_percent: _Optional[int] = ...) -> None: ...

class DoubleTap(_message.Message):
    __slots__ = ("selector",)
    SELECTOR_FIELD_NUMBER: _ClassVar[int]
    selector: _selector_pb2.Selector
    def __init__(self, selector: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ...) -> None: ...

class Drag(_message.Message):
    __slots__ = ("selector", "target")
    SELECTOR_FIELD_NUMBER: _ClassVar[int]
    TARGET_FIELD_NUMBER: _ClassVar[int]
    selector: _selector_pb2.Selector
    target: _selector_pb2.Selector
    def __init__(self, selector: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ..., target: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ...) -> None: ...

class Pinch(_message.Message):
    __slots__ = ("selector", "direction", "percent")
    SELECTOR_FIELD_NUMBER: _ClassVar[int]
    DIRECTION_FIELD_NUMBER: _ClassVar[int]
    PERCENT_FIELD_NUMBER: _ClassVar[int]
    selector: _selector_pb2.Selector
    direction: PinchDirection
    percent: int
    def __init__(self, selector: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ..., direction: _Optional[_Union[PinchDirection, str]] = ..., percent: _Optional[int] = ...) -> None: ...

class Fling(_message.Message):
    __slots__ = ("selector", "direction")
    SELECTOR_FIELD_NUMBER: _ClassVar[int]
    DIRECTION_FIELD_NUMBER: _ClassVar[int]
    selector: _selector_pb2.Selector
    direction: Direction
    def __init__(self, selector: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ..., direction: _Optional[_Union[Direction, str]] = ...) -> None: ...

class WaitPermissionPrompt(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class ChoosePermission(_message.Message):
    __slots__ = ("choice", "accuracy")
    CHOICE_FIELD_NUMBER: _ClassVar[int]
    ACCURACY_FIELD_NUMBER: _ClassVar[int]
    choice: PermissionChoice
    accuracy: LocationAccuracy
    def __init__(self, choice: _Optional[_Union[PermissionChoice, str]] = ..., accuracy: _Optional[_Union[LocationAccuracy, str]] = ...) -> None: ...

class HideKeyboard(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class PerformImeAction(_message.Message):
    __slots__ = ("selector",)
    SELECTOR_FIELD_NUMBER: _ClassVar[int]
    selector: _selector_pb2.Selector
    def __init__(self, selector: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ...) -> None: ...

class SetClipboard(_message.Message):
    __slots__ = ("text",)
    TEXT_FIELD_NUMBER: _ClassVar[int]
    text: str
    def __init__(self, text: _Optional[str] = ...) -> None: ...

class GetClipboard(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class AwaitToast(_message.Message):
    __slots__ = ("text", "mode", "package_name", "ignore_case")
    TEXT_FIELD_NUMBER: _ClassVar[int]
    MODE_FIELD_NUMBER: _ClassVar[int]
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    IGNORE_CASE_FIELD_NUMBER: _ClassVar[int]
    text: str
    mode: _selector_pb2.MatchMode
    package_name: str
    ignore_case: bool
    def __init__(self, text: _Optional[str] = ..., mode: _Optional[_Union[_selector_pb2.MatchMode, str]] = ..., package_name: _Optional[str] = ..., ignore_case: _Optional[bool] = ...) -> None: ...

class ReadToastHistory(_message.Message):
    __slots__ = ("after_sequence", "stream_id")
    AFTER_SEQUENCE_FIELD_NUMBER: _ClassVar[int]
    STREAM_ID_FIELD_NUMBER: _ClassVar[int]
    after_sequence: int
    stream_id: str
    def __init__(self, after_sequence: _Optional[int] = ..., stream_id: _Optional[str] = ...) -> None: ...

class PerformAccessibilityAction(_message.Message):
    __slots__ = ("selector", "standard", "custom")
    SELECTOR_FIELD_NUMBER: _ClassVar[int]
    STANDARD_FIELD_NUMBER: _ClassVar[int]
    CUSTOM_FIELD_NUMBER: _ClassVar[int]
    selector: _selector_pb2.Selector
    standard: StandardAction
    custom: str
    def __init__(self, selector: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ..., standard: _Optional[_Union[StandardAction, str]] = ..., custom: _Optional[str] = ...) -> None: ...

class SetProgress(_message.Message):
    __slots__ = ("selector", "value")
    SELECTOR_FIELD_NUMBER: _ClassVar[int]
    VALUE_FIELD_NUMBER: _ClassVar[int]
    selector: _selector_pb2.Selector
    value: float
    def __init__(self, selector: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ..., value: _Optional[float] = ...) -> None: ...

class SetLocation(_message.Message):
    __slots__ = ("latitude", "longitude", "accuracy_m", "altitude_m")
    LATITUDE_FIELD_NUMBER: _ClassVar[int]
    LONGITUDE_FIELD_NUMBER: _ClassVar[int]
    ACCURACY_M_FIELD_NUMBER: _ClassVar[int]
    ALTITUDE_M_FIELD_NUMBER: _ClassVar[int]
    latitude: float
    longitude: float
    accuracy_m: float
    altitude_m: float
    def __init__(self, latitude: _Optional[float] = ..., longitude: _Optional[float] = ..., accuracy_m: _Optional[float] = ..., altitude_m: _Optional[float] = ...) -> None: ...

class NotificationMatch(_message.Message):
    __slots__ = ("package_name", "title", "text", "mode", "ignore_case")
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    TITLE_FIELD_NUMBER: _ClassVar[int]
    TEXT_FIELD_NUMBER: _ClassVar[int]
    MODE_FIELD_NUMBER: _ClassVar[int]
    IGNORE_CASE_FIELD_NUMBER: _ClassVar[int]
    package_name: str
    title: str
    text: str
    mode: _selector_pb2.MatchMode
    ignore_case: bool
    def __init__(self, package_name: _Optional[str] = ..., title: _Optional[str] = ..., text: _Optional[str] = ..., mode: _Optional[_Union[_selector_pb2.MatchMode, str]] = ..., ignore_case: _Optional[bool] = ...) -> None: ...

class AwaitNotification(_message.Message):
    __slots__ = ("match",)
    MATCH_FIELD_NUMBER: _ClassVar[int]
    match: NotificationMatch
    def __init__(self, match: _Optional[_Union[NotificationMatch, _Mapping]] = ...) -> None: ...

class ListNotifications(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class OpenNotification(_message.Message):
    __slots__ = ("match", "action")
    MATCH_FIELD_NUMBER: _ClassVar[int]
    ACTION_FIELD_NUMBER: _ClassVar[int]
    match: NotificationMatch
    action: str
    def __init__(self, match: _Optional[_Union[NotificationMatch, _Mapping]] = ..., action: _Optional[str] = ...) -> None: ...

class DismissNotification(_message.Message):
    __slots__ = ("match",)
    MATCH_FIELD_NUMBER: _ClassVar[int]
    match: NotificationMatch
    def __init__(self, match: _Optional[_Union[NotificationMatch, _Mapping]] = ...) -> None: ...

class Command(_message.Message):
    __slots__ = ("timeout_ms", "visual_checkpoint", "device_info", "press_key", "dump_hierarchy", "exists", "count", "snapshot", "wait_visible", "wait_gone", "wait_app_visible", "wait_screen_stable", "tap", "long_tap", "set_text", "type_text", "clear_text", "swipe", "scroll", "open_system_panel", "set_orientation", "set_display_rotation", "unfreeze_rotation", "dismiss_keyguard", "double_tap", "drag", "pinch", "fling", "wait_permission_prompt", "choose_permission", "hide_keyboard", "perform_ime_action", "set_clipboard", "get_clipboard", "await_toast", "perform_accessibility_action", "set_progress", "set_location", "await_notification", "list_notifications", "open_notification", "dismiss_notification", "multi_tap", "hold", "wait_state", "tap_outside_panel", "snapshots", "read_toast_history", "wait_count", "wait_stable")
    TIMEOUT_MS_FIELD_NUMBER: _ClassVar[int]
    VISUAL_CHECKPOINT_FIELD_NUMBER: _ClassVar[int]
    DEVICE_INFO_FIELD_NUMBER: _ClassVar[int]
    PRESS_KEY_FIELD_NUMBER: _ClassVar[int]
    DUMP_HIERARCHY_FIELD_NUMBER: _ClassVar[int]
    EXISTS_FIELD_NUMBER: _ClassVar[int]
    COUNT_FIELD_NUMBER: _ClassVar[int]
    SNAPSHOT_FIELD_NUMBER: _ClassVar[int]
    WAIT_VISIBLE_FIELD_NUMBER: _ClassVar[int]
    WAIT_GONE_FIELD_NUMBER: _ClassVar[int]
    WAIT_APP_VISIBLE_FIELD_NUMBER: _ClassVar[int]
    WAIT_SCREEN_STABLE_FIELD_NUMBER: _ClassVar[int]
    TAP_FIELD_NUMBER: _ClassVar[int]
    LONG_TAP_FIELD_NUMBER: _ClassVar[int]
    SET_TEXT_FIELD_NUMBER: _ClassVar[int]
    TYPE_TEXT_FIELD_NUMBER: _ClassVar[int]
    CLEAR_TEXT_FIELD_NUMBER: _ClassVar[int]
    SWIPE_FIELD_NUMBER: _ClassVar[int]
    SCROLL_FIELD_NUMBER: _ClassVar[int]
    OPEN_SYSTEM_PANEL_FIELD_NUMBER: _ClassVar[int]
    SET_ORIENTATION_FIELD_NUMBER: _ClassVar[int]
    SET_DISPLAY_ROTATION_FIELD_NUMBER: _ClassVar[int]
    UNFREEZE_ROTATION_FIELD_NUMBER: _ClassVar[int]
    DISMISS_KEYGUARD_FIELD_NUMBER: _ClassVar[int]
    DOUBLE_TAP_FIELD_NUMBER: _ClassVar[int]
    DRAG_FIELD_NUMBER: _ClassVar[int]
    PINCH_FIELD_NUMBER: _ClassVar[int]
    FLING_FIELD_NUMBER: _ClassVar[int]
    WAIT_PERMISSION_PROMPT_FIELD_NUMBER: _ClassVar[int]
    CHOOSE_PERMISSION_FIELD_NUMBER: _ClassVar[int]
    HIDE_KEYBOARD_FIELD_NUMBER: _ClassVar[int]
    PERFORM_IME_ACTION_FIELD_NUMBER: _ClassVar[int]
    SET_CLIPBOARD_FIELD_NUMBER: _ClassVar[int]
    GET_CLIPBOARD_FIELD_NUMBER: _ClassVar[int]
    AWAIT_TOAST_FIELD_NUMBER: _ClassVar[int]
    PERFORM_ACCESSIBILITY_ACTION_FIELD_NUMBER: _ClassVar[int]
    SET_PROGRESS_FIELD_NUMBER: _ClassVar[int]
    SET_LOCATION_FIELD_NUMBER: _ClassVar[int]
    AWAIT_NOTIFICATION_FIELD_NUMBER: _ClassVar[int]
    LIST_NOTIFICATIONS_FIELD_NUMBER: _ClassVar[int]
    OPEN_NOTIFICATION_FIELD_NUMBER: _ClassVar[int]
    DISMISS_NOTIFICATION_FIELD_NUMBER: _ClassVar[int]
    MULTI_TAP_FIELD_NUMBER: _ClassVar[int]
    HOLD_FIELD_NUMBER: _ClassVar[int]
    WAIT_STATE_FIELD_NUMBER: _ClassVar[int]
    TAP_OUTSIDE_PANEL_FIELD_NUMBER: _ClassVar[int]
    SNAPSHOTS_FIELD_NUMBER: _ClassVar[int]
    READ_TOAST_HISTORY_FIELD_NUMBER: _ClassVar[int]
    WAIT_COUNT_FIELD_NUMBER: _ClassVar[int]
    WAIT_STABLE_FIELD_NUMBER: _ClassVar[int]
    timeout_ms: int
    visual_checkpoint: bool
    device_info: DeviceInfoQuery
    press_key: PressKey
    dump_hierarchy: DumpHierarchy
    exists: Exists
    count: Count
    snapshot: Snapshot
    wait_visible: WaitVisible
    wait_gone: WaitGone
    wait_app_visible: WaitAppVisible
    wait_screen_stable: WaitScreenStable
    tap: Tap
    long_tap: LongTap
    set_text: SetText
    type_text: TypeText
    clear_text: ClearText
    swipe: Swipe
    scroll: Scroll
    open_system_panel: OpenSystemPanel
    set_orientation: SetOrientation
    set_display_rotation: SetDisplayRotation
    unfreeze_rotation: UnfreezeRotation
    dismiss_keyguard: DismissKeyguard
    double_tap: DoubleTap
    drag: Drag
    pinch: Pinch
    fling: Fling
    wait_permission_prompt: WaitPermissionPrompt
    choose_permission: ChoosePermission
    hide_keyboard: HideKeyboard
    perform_ime_action: PerformImeAction
    set_clipboard: SetClipboard
    get_clipboard: GetClipboard
    await_toast: AwaitToast
    perform_accessibility_action: PerformAccessibilityAction
    set_progress: SetProgress
    set_location: SetLocation
    await_notification: AwaitNotification
    list_notifications: ListNotifications
    open_notification: OpenNotification
    dismiss_notification: DismissNotification
    multi_tap: MultiTap
    hold: TimedPress
    wait_state: WaitState
    tap_outside_panel: TapOutsidePanel
    snapshots: Snapshots
    read_toast_history: ReadToastHistory
    wait_count: WaitCount
    wait_stable: WaitStable
    def __init__(self, timeout_ms: _Optional[int] = ..., visual_checkpoint: _Optional[bool] = ..., device_info: _Optional[_Union[DeviceInfoQuery, _Mapping]] = ..., press_key: _Optional[_Union[PressKey, _Mapping]] = ..., dump_hierarchy: _Optional[_Union[DumpHierarchy, _Mapping]] = ..., exists: _Optional[_Union[Exists, _Mapping]] = ..., count: _Optional[_Union[Count, _Mapping]] = ..., snapshot: _Optional[_Union[Snapshot, _Mapping]] = ..., wait_visible: _Optional[_Union[WaitVisible, _Mapping]] = ..., wait_gone: _Optional[_Union[WaitGone, _Mapping]] = ..., wait_app_visible: _Optional[_Union[WaitAppVisible, _Mapping]] = ..., wait_screen_stable: _Optional[_Union[WaitScreenStable, _Mapping]] = ..., tap: _Optional[_Union[Tap, _Mapping]] = ..., long_tap: _Optional[_Union[LongTap, _Mapping]] = ..., set_text: _Optional[_Union[SetText, _Mapping]] = ..., type_text: _Optional[_Union[TypeText, _Mapping]] = ..., clear_text: _Optional[_Union[ClearText, _Mapping]] = ..., swipe: _Optional[_Union[Swipe, _Mapping]] = ..., scroll: _Optional[_Union[Scroll, _Mapping]] = ..., open_system_panel: _Optional[_Union[OpenSystemPanel, _Mapping]] = ..., set_orientation: _Optional[_Union[SetOrientation, _Mapping]] = ..., set_display_rotation: _Optional[_Union[SetDisplayRotation, _Mapping]] = ..., unfreeze_rotation: _Optional[_Union[UnfreezeRotation, _Mapping]] = ..., dismiss_keyguard: _Optional[_Union[DismissKeyguard, _Mapping]] = ..., double_tap: _Optional[_Union[DoubleTap, _Mapping]] = ..., drag: _Optional[_Union[Drag, _Mapping]] = ..., pinch: _Optional[_Union[Pinch, _Mapping]] = ..., fling: _Optional[_Union[Fling, _Mapping]] = ..., wait_permission_prompt: _Optional[_Union[WaitPermissionPrompt, _Mapping]] = ..., choose_permission: _Optional[_Union[ChoosePermission, _Mapping]] = ..., hide_keyboard: _Optional[_Union[HideKeyboard, _Mapping]] = ..., perform_ime_action: _Optional[_Union[PerformImeAction, _Mapping]] = ..., set_clipboard: _Optional[_Union[SetClipboard, _Mapping]] = ..., get_clipboard: _Optional[_Union[GetClipboard, _Mapping]] = ..., await_toast: _Optional[_Union[AwaitToast, _Mapping]] = ..., perform_accessibility_action: _Optional[_Union[PerformAccessibilityAction, _Mapping]] = ..., set_progress: _Optional[_Union[SetProgress, _Mapping]] = ..., set_location: _Optional[_Union[SetLocation, _Mapping]] = ..., await_notification: _Optional[_Union[AwaitNotification, _Mapping]] = ..., list_notifications: _Optional[_Union[ListNotifications, _Mapping]] = ..., open_notification: _Optional[_Union[OpenNotification, _Mapping]] = ..., dismiss_notification: _Optional[_Union[DismissNotification, _Mapping]] = ..., multi_tap: _Optional[_Union[MultiTap, _Mapping]] = ..., hold: _Optional[_Union[TimedPress, _Mapping]] = ..., wait_state: _Optional[_Union[WaitState, _Mapping]] = ..., tap_outside_panel: _Optional[_Union[TapOutsidePanel, _Mapping]] = ..., snapshots: _Optional[_Union[Snapshots, _Mapping]] = ..., read_toast_history: _Optional[_Union[ReadToastHistory, _Mapping]] = ..., wait_count: _Optional[_Union[WaitCount, _Mapping]] = ..., wait_stable: _Optional[_Union[WaitStable, _Mapping]] = ...) -> None: ...

class Snapshots(_message.Message):
    __slots__ = ("selector",)
    SELECTOR_FIELD_NUMBER: _ClassVar[int]
    selector: _selector_pb2.Selector
    def __init__(self, selector: _Optional[_Union[_selector_pb2.Selector, _Mapping]] = ...) -> None: ...

class Bounds(_message.Message):
    __slots__ = ("left", "top", "right", "bottom")
    LEFT_FIELD_NUMBER: _ClassVar[int]
    TOP_FIELD_NUMBER: _ClassVar[int]
    RIGHT_FIELD_NUMBER: _ClassVar[int]
    BOTTOM_FIELD_NUMBER: _ClassVar[int]
    left: int
    top: int
    right: int
    bottom: int
    def __init__(self, left: _Optional[int] = ..., top: _Optional[int] = ..., right: _Optional[int] = ..., bottom: _Optional[int] = ...) -> None: ...

class ElementSnapshot(_message.Message):
    __slots__ = ("class_name", "package_name", "resource_name", "text", "content_description", "hint", "bounds", "checkable", "checked", "clickable", "enabled", "focusable", "focused", "long_clickable", "scrollable", "selected", "child_count", "showing_hint", "actions", "custom_actions", "range", "editable")
    CLASS_NAME_FIELD_NUMBER: _ClassVar[int]
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    RESOURCE_NAME_FIELD_NUMBER: _ClassVar[int]
    TEXT_FIELD_NUMBER: _ClassVar[int]
    CONTENT_DESCRIPTION_FIELD_NUMBER: _ClassVar[int]
    HINT_FIELD_NUMBER: _ClassVar[int]
    BOUNDS_FIELD_NUMBER: _ClassVar[int]
    CHECKABLE_FIELD_NUMBER: _ClassVar[int]
    CHECKED_FIELD_NUMBER: _ClassVar[int]
    CLICKABLE_FIELD_NUMBER: _ClassVar[int]
    ENABLED_FIELD_NUMBER: _ClassVar[int]
    FOCUSABLE_FIELD_NUMBER: _ClassVar[int]
    FOCUSED_FIELD_NUMBER: _ClassVar[int]
    LONG_CLICKABLE_FIELD_NUMBER: _ClassVar[int]
    SCROLLABLE_FIELD_NUMBER: _ClassVar[int]
    SELECTED_FIELD_NUMBER: _ClassVar[int]
    CHILD_COUNT_FIELD_NUMBER: _ClassVar[int]
    SHOWING_HINT_FIELD_NUMBER: _ClassVar[int]
    ACTIONS_FIELD_NUMBER: _ClassVar[int]
    CUSTOM_ACTIONS_FIELD_NUMBER: _ClassVar[int]
    RANGE_FIELD_NUMBER: _ClassVar[int]
    EDITABLE_FIELD_NUMBER: _ClassVar[int]
    class_name: str
    package_name: str
    resource_name: str
    text: str
    content_description: str
    hint: str
    bounds: Bounds
    checkable: bool
    checked: bool
    clickable: bool
    enabled: bool
    focusable: bool
    focused: bool
    long_clickable: bool
    scrollable: bool
    selected: bool
    child_count: int
    showing_hint: bool
    actions: _containers.RepeatedScalarFieldContainer[StandardAction]
    custom_actions: _containers.RepeatedScalarFieldContainer[str]
    range: Range
    editable: bool
    def __init__(self, class_name: _Optional[str] = ..., package_name: _Optional[str] = ..., resource_name: _Optional[str] = ..., text: _Optional[str] = ..., content_description: _Optional[str] = ..., hint: _Optional[str] = ..., bounds: _Optional[_Union[Bounds, _Mapping]] = ..., checkable: _Optional[bool] = ..., checked: _Optional[bool] = ..., clickable: _Optional[bool] = ..., enabled: _Optional[bool] = ..., focusable: _Optional[bool] = ..., focused: _Optional[bool] = ..., long_clickable: _Optional[bool] = ..., scrollable: _Optional[bool] = ..., selected: _Optional[bool] = ..., child_count: _Optional[int] = ..., showing_hint: _Optional[bool] = ..., actions: _Optional[_Iterable[_Union[StandardAction, str]]] = ..., custom_actions: _Optional[_Iterable[str]] = ..., range: _Optional[_Union[Range, _Mapping]] = ..., editable: _Optional[bool] = ...) -> None: ...

class ElementSnapshotList(_message.Message):
    __slots__ = ("elements",)
    ELEMENTS_FIELD_NUMBER: _ClassVar[int]
    elements: _containers.RepeatedCompositeFieldContainer[ElementSnapshot]
    def __init__(self, elements: _Optional[_Iterable[_Union[ElementSnapshot, _Mapping]]] = ...) -> None: ...

class Range(_message.Message):
    __slots__ = ("type", "min", "max", "current")
    TYPE_FIELD_NUMBER: _ClassVar[int]
    MIN_FIELD_NUMBER: _ClassVar[int]
    MAX_FIELD_NUMBER: _ClassVar[int]
    CURRENT_FIELD_NUMBER: _ClassVar[int]
    type: RangeType
    min: float
    max: float
    current: float
    def __init__(self, type: _Optional[_Union[RangeType, str]] = ..., min: _Optional[float] = ..., max: _Optional[float] = ..., current: _Optional[float] = ...) -> None: ...

class DeviceInfo(_message.Message):
    __slots__ = ("api_level", "manufacturer", "model", "product", "display_width", "display_height", "display_rotation", "current_package", "screen_on", "keyguard_locked", "keyguard_secure", "keyboard_shown", "auto_rotate", "animations_enabled", "dark_mode", "font_scale", "density_dpi", "airplane_mode", "wifi_enabled", "mobile_data_enabled", "system_locales", "stay_awake", "high_contrast_text", "color_inversion", "bold_text", "driver_uid", "show_ime_with_hard_keyboard", "monotonic_ns")
    API_LEVEL_FIELD_NUMBER: _ClassVar[int]
    MANUFACTURER_FIELD_NUMBER: _ClassVar[int]
    MODEL_FIELD_NUMBER: _ClassVar[int]
    PRODUCT_FIELD_NUMBER: _ClassVar[int]
    DISPLAY_WIDTH_FIELD_NUMBER: _ClassVar[int]
    DISPLAY_HEIGHT_FIELD_NUMBER: _ClassVar[int]
    DISPLAY_ROTATION_FIELD_NUMBER: _ClassVar[int]
    CURRENT_PACKAGE_FIELD_NUMBER: _ClassVar[int]
    SCREEN_ON_FIELD_NUMBER: _ClassVar[int]
    KEYGUARD_LOCKED_FIELD_NUMBER: _ClassVar[int]
    KEYGUARD_SECURE_FIELD_NUMBER: _ClassVar[int]
    KEYBOARD_SHOWN_FIELD_NUMBER: _ClassVar[int]
    AUTO_ROTATE_FIELD_NUMBER: _ClassVar[int]
    ANIMATIONS_ENABLED_FIELD_NUMBER: _ClassVar[int]
    DARK_MODE_FIELD_NUMBER: _ClassVar[int]
    FONT_SCALE_FIELD_NUMBER: _ClassVar[int]
    DENSITY_DPI_FIELD_NUMBER: _ClassVar[int]
    AIRPLANE_MODE_FIELD_NUMBER: _ClassVar[int]
    WIFI_ENABLED_FIELD_NUMBER: _ClassVar[int]
    MOBILE_DATA_ENABLED_FIELD_NUMBER: _ClassVar[int]
    SYSTEM_LOCALES_FIELD_NUMBER: _ClassVar[int]
    STAY_AWAKE_FIELD_NUMBER: _ClassVar[int]
    HIGH_CONTRAST_TEXT_FIELD_NUMBER: _ClassVar[int]
    COLOR_INVERSION_FIELD_NUMBER: _ClassVar[int]
    BOLD_TEXT_FIELD_NUMBER: _ClassVar[int]
    DRIVER_UID_FIELD_NUMBER: _ClassVar[int]
    SHOW_IME_WITH_HARD_KEYBOARD_FIELD_NUMBER: _ClassVar[int]
    MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    api_level: int
    manufacturer: str
    model: str
    product: str
    display_width: int
    display_height: int
    display_rotation: int
    current_package: str
    screen_on: bool
    keyguard_locked: bool
    keyguard_secure: bool
    keyboard_shown: bool
    auto_rotate: bool
    animations_enabled: bool
    dark_mode: bool
    font_scale: float
    density_dpi: int
    airplane_mode: bool
    wifi_enabled: bool
    mobile_data_enabled: bool
    system_locales: _containers.RepeatedScalarFieldContainer[str]
    stay_awake: bool
    high_contrast_text: bool
    color_inversion: bool
    bold_text: bool
    driver_uid: int
    show_ime_with_hard_keyboard: bool
    monotonic_ns: int
    def __init__(self, api_level: _Optional[int] = ..., manufacturer: _Optional[str] = ..., model: _Optional[str] = ..., product: _Optional[str] = ..., display_width: _Optional[int] = ..., display_height: _Optional[int] = ..., display_rotation: _Optional[int] = ..., current_package: _Optional[str] = ..., screen_on: _Optional[bool] = ..., keyguard_locked: _Optional[bool] = ..., keyguard_secure: _Optional[bool] = ..., keyboard_shown: _Optional[bool] = ..., auto_rotate: _Optional[bool] = ..., animations_enabled: _Optional[bool] = ..., dark_mode: _Optional[bool] = ..., font_scale: _Optional[float] = ..., density_dpi: _Optional[int] = ..., airplane_mode: _Optional[bool] = ..., wifi_enabled: _Optional[bool] = ..., mobile_data_enabled: _Optional[bool] = ..., system_locales: _Optional[_Iterable[str]] = ..., stay_awake: _Optional[bool] = ..., high_contrast_text: _Optional[bool] = ..., color_inversion: _Optional[bool] = ..., bold_text: _Optional[bool] = ..., driver_uid: _Optional[int] = ..., show_ime_with_hard_keyboard: _Optional[bool] = ..., monotonic_ns: _Optional[int] = ...) -> None: ...

class DeviceNotification(_message.Message):
    __slots__ = ("package_name", "title", "text", "actions", "clearable", "posted_at_ms")
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    TITLE_FIELD_NUMBER: _ClassVar[int]
    TEXT_FIELD_NUMBER: _ClassVar[int]
    ACTIONS_FIELD_NUMBER: _ClassVar[int]
    CLEARABLE_FIELD_NUMBER: _ClassVar[int]
    POSTED_AT_MS_FIELD_NUMBER: _ClassVar[int]
    package_name: str
    title: str
    text: str
    actions: _containers.RepeatedScalarFieldContainer[str]
    clearable: bool
    posted_at_ms: int
    def __init__(self, package_name: _Optional[str] = ..., title: _Optional[str] = ..., text: _Optional[str] = ..., actions: _Optional[_Iterable[str]] = ..., clearable: _Optional[bool] = ..., posted_at_ms: _Optional[int] = ...) -> None: ...

class NotificationList(_message.Message):
    __slots__ = ("notifications",)
    NOTIFICATIONS_FIELD_NUMBER: _ClassVar[int]
    notifications: _containers.RepeatedCompositeFieldContainer[DeviceNotification]
    def __init__(self, notifications: _Optional[_Iterable[_Union[DeviceNotification, _Mapping]]] = ...) -> None: ...

class Toast(_message.Message):
    __slots__ = ("text", "package_name")
    TEXT_FIELD_NUMBER: _ClassVar[int]
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    text: str
    package_name: str
    def __init__(self, text: _Optional[str] = ..., package_name: _Optional[str] = ...) -> None: ...

class ToastEvent(_message.Message):
    __slots__ = ("sequence", "at_epoch_ms", "toast", "text_truncated")
    SEQUENCE_FIELD_NUMBER: _ClassVar[int]
    AT_EPOCH_MS_FIELD_NUMBER: _ClassVar[int]
    TOAST_FIELD_NUMBER: _ClassVar[int]
    TEXT_TRUNCATED_FIELD_NUMBER: _ClassVar[int]
    sequence: int
    at_epoch_ms: int
    toast: Toast
    text_truncated: bool
    def __init__(self, sequence: _Optional[int] = ..., at_epoch_ms: _Optional[int] = ..., toast: _Optional[_Union[Toast, _Mapping]] = ..., text_truncated: _Optional[bool] = ...) -> None: ...

class ToastHistory(_message.Message):
    __slots__ = ("stream_id", "events", "next_sequence", "oldest_sequence", "gap", "reset")
    STREAM_ID_FIELD_NUMBER: _ClassVar[int]
    EVENTS_FIELD_NUMBER: _ClassVar[int]
    NEXT_SEQUENCE_FIELD_NUMBER: _ClassVar[int]
    OLDEST_SEQUENCE_FIELD_NUMBER: _ClassVar[int]
    GAP_FIELD_NUMBER: _ClassVar[int]
    RESET_FIELD_NUMBER: _ClassVar[int]
    stream_id: str
    events: _containers.RepeatedCompositeFieldContainer[ToastEvent]
    next_sequence: int
    oldest_sequence: int
    gap: bool
    reset: bool
    def __init__(self, stream_id: _Optional[str] = ..., events: _Optional[_Iterable[_Union[ToastEvent, _Mapping]]] = ..., next_sequence: _Optional[int] = ..., oldest_sequence: _Optional[int] = ..., gap: _Optional[bool] = ..., reset: _Optional[bool] = ...) -> None: ...

class PermissionPrompt(_message.Message):
    __slots__ = ("package_name", "choices", "accuracies")
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    CHOICES_FIELD_NUMBER: _ClassVar[int]
    ACCURACIES_FIELD_NUMBER: _ClassVar[int]
    package_name: str
    choices: _containers.RepeatedScalarFieldContainer[PermissionChoice]
    accuracies: _containers.RepeatedScalarFieldContainer[LocationAccuracy]
    def __init__(self, package_name: _Optional[str] = ..., choices: _Optional[_Iterable[_Union[PermissionChoice, str]]] = ..., accuracies: _Optional[_Iterable[_Union[LocationAccuracy, str]]] = ...) -> None: ...

class Done(_message.Message):
    __slots__ = ()
    def __init__(self) -> None: ...

class Error(_message.Message):
    __slots__ = ("code", "detail", "message", "match_count", "last_state", "condition_holds", "narrowing", "app_death", "package_name")
    CODE_FIELD_NUMBER: _ClassVar[int]
    DETAIL_FIELD_NUMBER: _ClassVar[int]
    MESSAGE_FIELD_NUMBER: _ClassVar[int]
    MATCH_COUNT_FIELD_NUMBER: _ClassVar[int]
    LAST_STATE_FIELD_NUMBER: _ClassVar[int]
    CONDITION_HOLDS_FIELD_NUMBER: _ClassVar[int]
    NARROWING_FIELD_NUMBER: _ClassVar[int]
    APP_DEATH_FIELD_NUMBER: _ClassVar[int]
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    code: ErrorCode
    detail: str
    message: str
    match_count: int
    last_state: ElementSnapshot
    condition_holds: _containers.RepeatedScalarFieldContainer[bool]
    narrowing: SelectorNarrowing
    app_death: AppDeath
    package_name: str
    def __init__(self, code: _Optional[_Union[ErrorCode, str]] = ..., detail: _Optional[str] = ..., message: _Optional[str] = ..., match_count: _Optional[int] = ..., last_state: _Optional[_Union[ElementSnapshot, _Mapping]] = ..., condition_holds: _Optional[_Iterable[bool]] = ..., narrowing: _Optional[_Union[SelectorNarrowing, _Mapping]] = ..., app_death: _Optional[_Union[AppDeath, _Mapping]] = ..., package_name: _Optional[str] = ...) -> None: ...

class AppDeath(_message.Message):
    __slots__ = ("sequence", "kind", "package_name", "process_name", "pid", "at_epoch_ms", "exception_class", "message", "stack_trace", "watched", "handled")
    class Kind(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
        __slots__ = ()
        KIND_UNSPECIFIED: _ClassVar[AppDeath.Kind]
        KIND_CRASH: _ClassVar[AppDeath.Kind]
        KIND_ANR: _ClassVar[AppDeath.Kind]
    KIND_UNSPECIFIED: AppDeath.Kind
    KIND_CRASH: AppDeath.Kind
    KIND_ANR: AppDeath.Kind
    SEQUENCE_FIELD_NUMBER: _ClassVar[int]
    KIND_FIELD_NUMBER: _ClassVar[int]
    PACKAGE_NAME_FIELD_NUMBER: _ClassVar[int]
    PROCESS_NAME_FIELD_NUMBER: _ClassVar[int]
    PID_FIELD_NUMBER: _ClassVar[int]
    AT_EPOCH_MS_FIELD_NUMBER: _ClassVar[int]
    EXCEPTION_CLASS_FIELD_NUMBER: _ClassVar[int]
    MESSAGE_FIELD_NUMBER: _ClassVar[int]
    STACK_TRACE_FIELD_NUMBER: _ClassVar[int]
    WATCHED_FIELD_NUMBER: _ClassVar[int]
    HANDLED_FIELD_NUMBER: _ClassVar[int]
    sequence: int
    kind: AppDeath.Kind
    package_name: str
    process_name: str
    pid: int
    at_epoch_ms: int
    exception_class: str
    message: str
    stack_trace: str
    watched: bool
    handled: bool
    def __init__(self, sequence: _Optional[int] = ..., kind: _Optional[_Union[AppDeath.Kind, str]] = ..., package_name: _Optional[str] = ..., process_name: _Optional[str] = ..., pid: _Optional[int] = ..., at_epoch_ms: _Optional[int] = ..., exception_class: _Optional[str] = ..., message: _Optional[str] = ..., stack_trace: _Optional[str] = ..., watched: _Optional[bool] = ..., handled: _Optional[bool] = ...) -> None: ...

class SelectorNarrowing(_message.Message):
    __slots__ = ("selector_index", "matches", "parts")
    SELECTOR_INDEX_FIELD_NUMBER: _ClassVar[int]
    MATCHES_FIELD_NUMBER: _ClassVar[int]
    PARTS_FIELD_NUMBER: _ClassVar[int]
    selector_index: int
    matches: int
    parts: _containers.RepeatedCompositeFieldContainer[NarrowingPart]
    def __init__(self, selector_index: _Optional[int] = ..., matches: _Optional[int] = ..., parts: _Optional[_Iterable[_Union[NarrowingPart, _Mapping]]] = ...) -> None: ...

class NarrowingPart(_message.Message):
    __slots__ = ("alone", "without", "near_misses")
    ALONE_FIELD_NUMBER: _ClassVar[int]
    WITHOUT_FIELD_NUMBER: _ClassVar[int]
    NEAR_MISSES_FIELD_NUMBER: _ClassVar[int]
    alone: int
    without: int
    near_misses: _containers.RepeatedScalarFieldContainer[str]
    def __init__(self, alone: _Optional[int] = ..., without: _Optional[int] = ..., near_misses: _Optional[_Iterable[str]] = ...) -> None: ...

class ScrollObservation(_message.Message):
    __slots__ = ("movement", "edge")
    class Movement(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
        __slots__ = ()
        MOVEMENT_UNSPECIFIED: _ClassVar[ScrollObservation.Movement]
        MOVEMENT_MOVED: _ClassVar[ScrollObservation.Movement]
        MOVEMENT_UNCHANGED: _ClassVar[ScrollObservation.Movement]
    MOVEMENT_UNSPECIFIED: ScrollObservation.Movement
    MOVEMENT_MOVED: ScrollObservation.Movement
    MOVEMENT_UNCHANGED: ScrollObservation.Movement
    class Edge(int, metaclass=_enum_type_wrapper.EnumTypeWrapper):
        __slots__ = ()
        EDGE_UNSPECIFIED: _ClassVar[ScrollObservation.Edge]
        EDGE_REACHED: _ClassVar[ScrollObservation.Edge]
        EDGE_NOT_REACHED: _ClassVar[ScrollObservation.Edge]
    EDGE_UNSPECIFIED: ScrollObservation.Edge
    EDGE_REACHED: ScrollObservation.Edge
    EDGE_NOT_REACHED: ScrollObservation.Edge
    MOVEMENT_FIELD_NUMBER: _ClassVar[int]
    EDGE_FIELD_NUMBER: _ClassVar[int]
    movement: ScrollObservation.Movement
    edge: ScrollObservation.Edge
    def __init__(self, movement: _Optional[_Union[ScrollObservation.Movement, str]] = ..., edge: _Optional[_Union[ScrollObservation.Edge, str]] = ...) -> None: ...

class VisualCheckpoint(_message.Message):
    __slots__ = ("jpeg", "screen_width", "screen_height", "targets", "touch_x", "touch_y", "observed_text", "status")
    JPEG_FIELD_NUMBER: _ClassVar[int]
    SCREEN_WIDTH_FIELD_NUMBER: _ClassVar[int]
    SCREEN_HEIGHT_FIELD_NUMBER: _ClassVar[int]
    TARGETS_FIELD_NUMBER: _ClassVar[int]
    TOUCH_X_FIELD_NUMBER: _ClassVar[int]
    TOUCH_Y_FIELD_NUMBER: _ClassVar[int]
    OBSERVED_TEXT_FIELD_NUMBER: _ClassVar[int]
    STATUS_FIELD_NUMBER: _ClassVar[int]
    jpeg: bytes
    screen_width: int
    screen_height: int
    targets: _containers.RepeatedCompositeFieldContainer[Bounds]
    touch_x: int
    touch_y: int
    observed_text: str
    status: CheckpointStatus
    def __init__(self, jpeg: _Optional[bytes] = ..., screen_width: _Optional[int] = ..., screen_height: _Optional[int] = ..., targets: _Optional[_Iterable[_Union[Bounds, _Mapping]]] = ..., touch_x: _Optional[int] = ..., touch_y: _Optional[int] = ..., observed_text: _Optional[str] = ..., status: _Optional[_Union[CheckpointStatus, str]] = ...) -> None: ...

class CommandEvidence(_message.Message):
    __slots__ = ("clock_id", "attached_device_id", "session_generation", "request_id", "started_monotonic_ns", "finished_monotonic_ns", "input_outcome", "checkpoint_status", "after_evidence_id", "before_evidence_id")
    CLOCK_ID_FIELD_NUMBER: _ClassVar[int]
    ATTACHED_DEVICE_ID_FIELD_NUMBER: _ClassVar[int]
    SESSION_GENERATION_FIELD_NUMBER: _ClassVar[int]
    REQUEST_ID_FIELD_NUMBER: _ClassVar[int]
    STARTED_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    FINISHED_MONOTONIC_NS_FIELD_NUMBER: _ClassVar[int]
    INPUT_OUTCOME_FIELD_NUMBER: _ClassVar[int]
    CHECKPOINT_STATUS_FIELD_NUMBER: _ClassVar[int]
    AFTER_EVIDENCE_ID_FIELD_NUMBER: _ClassVar[int]
    BEFORE_EVIDENCE_ID_FIELD_NUMBER: _ClassVar[int]
    clock_id: str
    attached_device_id: str
    session_generation: int
    request_id: int
    started_monotonic_ns: int
    finished_monotonic_ns: int
    input_outcome: InputOutcome
    checkpoint_status: CheckpointStatus
    after_evidence_id: str
    before_evidence_id: str
    def __init__(self, clock_id: _Optional[str] = ..., attached_device_id: _Optional[str] = ..., session_generation: _Optional[int] = ..., request_id: _Optional[int] = ..., started_monotonic_ns: _Optional[int] = ..., finished_monotonic_ns: _Optional[int] = ..., input_outcome: _Optional[_Union[InputOutcome, str]] = ..., checkpoint_status: _Optional[_Union[CheckpointStatus, str]] = ..., after_evidence_id: _Optional[str] = ..., before_evidence_id: _Optional[str] = ...) -> None: ...

class InputTarget(_message.Message):
    __slots__ = ("bounds", "touch_x", "touch_y")
    BOUNDS_FIELD_NUMBER: _ClassVar[int]
    TOUCH_X_FIELD_NUMBER: _ClassVar[int]
    TOUCH_Y_FIELD_NUMBER: _ClassVar[int]
    bounds: _containers.RepeatedCompositeFieldContainer[Bounds]
    touch_x: int
    touch_y: int
    def __init__(self, bounds: _Optional[_Iterable[_Union[Bounds, _Mapping]]] = ..., touch_x: _Optional[int] = ..., touch_y: _Optional[int] = ...) -> None: ...

class EvidencePolicy(_message.Message):
    __slots__ = ("on_failure", "image", "before_input", "after_input", "settle_ms", "packages", "after_wait")
    ON_FAILURE_FIELD_NUMBER: _ClassVar[int]
    IMAGE_FIELD_NUMBER: _ClassVar[int]
    BEFORE_INPUT_FIELD_NUMBER: _ClassVar[int]
    AFTER_INPUT_FIELD_NUMBER: _ClassVar[int]
    SETTLE_MS_FIELD_NUMBER: _ClassVar[int]
    PACKAGES_FIELD_NUMBER: _ClassVar[int]
    AFTER_WAIT_FIELD_NUMBER: _ClassVar[int]
    on_failure: bool
    image: bool
    before_input: bool
    after_input: bool
    settle_ms: int
    packages: _containers.RepeatedScalarFieldContainer[str]
    after_wait: bool
    def __init__(self, on_failure: _Optional[bool] = ..., image: _Optional[bool] = ..., before_input: _Optional[bool] = ..., after_input: _Optional[bool] = ..., settle_ms: _Optional[int] = ..., packages: _Optional[_Iterable[str]] = ..., after_wait: _Optional[bool] = ...) -> None: ...

class CommandResult(_message.Message):
    __slots__ = ("scroll_observation", "visual_checkpoint", "evidence", "mutation_started", "input_target", "duration_ms", "request_id", "session_generation", "done", "bool", "count", "text", "snapshot", "device_info", "error", "permission_prompt", "toast", "notification", "notifications", "outside_touch", "snapshots", "toast_history")
    SCROLL_OBSERVATION_FIELD_NUMBER: _ClassVar[int]
    VISUAL_CHECKPOINT_FIELD_NUMBER: _ClassVar[int]
    EVIDENCE_FIELD_NUMBER: _ClassVar[int]
    MUTATION_STARTED_FIELD_NUMBER: _ClassVar[int]
    INPUT_TARGET_FIELD_NUMBER: _ClassVar[int]
    DURATION_MS_FIELD_NUMBER: _ClassVar[int]
    REQUEST_ID_FIELD_NUMBER: _ClassVar[int]
    SESSION_GENERATION_FIELD_NUMBER: _ClassVar[int]
    DONE_FIELD_NUMBER: _ClassVar[int]
    BOOL_FIELD_NUMBER: _ClassVar[int]
    COUNT_FIELD_NUMBER: _ClassVar[int]
    TEXT_FIELD_NUMBER: _ClassVar[int]
    SNAPSHOT_FIELD_NUMBER: _ClassVar[int]
    DEVICE_INFO_FIELD_NUMBER: _ClassVar[int]
    ERROR_FIELD_NUMBER: _ClassVar[int]
    PERMISSION_PROMPT_FIELD_NUMBER: _ClassVar[int]
    TOAST_FIELD_NUMBER: _ClassVar[int]
    NOTIFICATION_FIELD_NUMBER: _ClassVar[int]
    NOTIFICATIONS_FIELD_NUMBER: _ClassVar[int]
    OUTSIDE_TOUCH_FIELD_NUMBER: _ClassVar[int]
    SNAPSHOTS_FIELD_NUMBER: _ClassVar[int]
    TOAST_HISTORY_FIELD_NUMBER: _ClassVar[int]
    scroll_observation: ScrollObservation
    visual_checkpoint: VisualCheckpoint
    evidence: CommandEvidence
    mutation_started: bool
    input_target: InputTarget
    duration_ms: int
    request_id: int
    session_generation: int
    done: Done
    bool: bool
    count: int
    text: str
    snapshot: ElementSnapshot
    device_info: DeviceInfo
    error: Error
    permission_prompt: PermissionPrompt
    toast: Toast
    notification: DeviceNotification
    notifications: NotificationList
    outside_touch: OutsideTouch
    snapshots: ElementSnapshotList
    toast_history: ToastHistory
    def __init__(self, scroll_observation: _Optional[_Union[ScrollObservation, _Mapping]] = ..., visual_checkpoint: _Optional[_Union[VisualCheckpoint, _Mapping]] = ..., evidence: _Optional[_Union[CommandEvidence, _Mapping]] = ..., mutation_started: _Optional[bool] = ..., input_target: _Optional[_Union[InputTarget, _Mapping]] = ..., duration_ms: _Optional[int] = ..., request_id: _Optional[int] = ..., session_generation: _Optional[int] = ..., done: _Optional[_Union[Done, _Mapping]] = ..., bool: _Optional[bool] = ..., count: _Optional[int] = ..., text: _Optional[str] = ..., snapshot: _Optional[_Union[ElementSnapshot, _Mapping]] = ..., device_info: _Optional[_Union[DeviceInfo, _Mapping]] = ..., error: _Optional[_Union[Error, _Mapping]] = ..., permission_prompt: _Optional[_Union[PermissionPrompt, _Mapping]] = ..., toast: _Optional[_Union[Toast, _Mapping]] = ..., notification: _Optional[_Union[DeviceNotification, _Mapping]] = ..., notifications: _Optional[_Union[NotificationList, _Mapping]] = ..., outside_touch: _Optional[_Union[OutsideTouch, _Mapping]] = ..., snapshots: _Optional[_Union[ElementSnapshotList, _Mapping]] = ..., toast_history: _Optional[_Union[ToastHistory, _Mapping]] = ...) -> None: ...
