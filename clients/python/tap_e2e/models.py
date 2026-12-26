"""The client's own value types. The server API's protobuf messages stay an implementation detail
(mapped in ``_proto.py``), so a schema addition never changes these and callers never import
generated code."""

from __future__ import annotations

import builtins
import datetime
import enum
import json
import os
import pathlib
from dataclasses import asdict, dataclass, fields, replace
from typing import TYPE_CHECKING

from .performance import LaunchTiming

if TYPE_CHECKING:
    from .selectors import Selector

# --- enums ----------------------------------------------------------------------------------------


class MatchMode(enum.Enum):
    """How a text property is compared with a selector's value."""

    EXACT = "EXACT"
    """The whole value equals the text."""
    CONTAINS = "CONTAINS"
    STARTS_WITH = "STARTS_WITH"
    ENDS_WITH = "ENDS_WITH"
    REGEX = "REGEX"
    """The text fully matches the value as an RE2 regular expression."""


class Direction(enum.Enum):
    """Gesture direction: where the finger moves for ``swipe``, the content edge scrolled towards
    for ``scroll`` (``DOWN`` reveals content below)."""

    UP = "UP"
    DOWN = "DOWN"
    LEFT = "LEFT"
    RIGHT = "RIGHT"


class Orientation(enum.Enum):
    """Display geometry: portrait is at least as tall as it is wide, whatever the device's natural
    orientation (``Device.set_orientation``, ``DeviceInfo.orientation``)."""

    PORTRAIT = "PORTRAIT"
    LANDSCAPE = "LANDSCAPE"


class DisplayRotation(enum.Enum):
    """Display rotation relative to the device's natural orientation, named like AndroidX
    ``UiDevice``: ``LEFT`` is ``Surface.ROTATION_90``, ``UPSIDE_DOWN`` 180, ``RIGHT`` 270."""

    NATURAL = "NATURAL"
    LEFT = "LEFT"
    UPSIDE_DOWN = "UPSIDE_DOWN"
    RIGHT = "RIGHT"


class PermissionChoice(enum.Enum):
    """A button of Android's runtime-permission dialog. Which ones a dialog offers depends on the
    permission, the Android version and whether it was asked before
    (``Device.await_permission_prompt``)."""

    ALLOW = "ALLOW"
    """"Allow" (API 29 and older, and permissions without a foreground/one-time split)."""
    ALLOW_FOREGROUND_ONLY = "ALLOW_FOREGROUND_ONLY"
    """"While using the app"."""
    ALLOW_ONE_TIME = "ALLOW_ONE_TIME"
    """"Only this time" (API 30+)."""
    ALLOW_ALWAYS = "ALLOW_ALWAYS"
    """"Allow all the time" (background location on API 29)."""
    ALLOW_SELECTED = "ALLOW_SELECTED"
    """"Select photos and videos" (API 34+ partial media access)."""
    ALLOW_ALL = "ALLOW_ALL"
    """"Allow all" (API 34+ media access)."""
    DENY = "DENY"
    """"Deny" / "Don't allow"."""
    DENY_AND_DONT_ASK_AGAIN = "DENY_AND_DONT_ASK_AGAIN"
    """"Deny & don't ask again" (API 29/30 on a repeated request)."""
    KEEP_FOREGROUND_ONLY = "KEEP_FOREGROUND_ONLY"
    """"Keep while using the app" when an upgrade to background access is offered."""
    KEEP_ONE_TIME = "KEEP_ONE_TIME"
    """"Keep only this time" when an upgrade is offered."""


class LocationAccuracy(enum.Enum):
    """The Precise / Approximate choice of the location permission dialog (API 31+)."""

    PRECISE = "PRECISE"
    APPROXIMATE = "APPROXIMATE"


class StandardAction(enum.Enum):
    """A standard accessibility action that takes no arguments, as a screen reader performs it
    (``Element.perform_action``). Click and long click are not here: ``tap`` / ``long_tap``
    touch the screen. ``PAGE_*`` need API 29+, ``PRESS_AND_HOLD`` API 30+."""

    EXPAND = "EXPAND"
    COLLAPSE = "COLLAPSE"
    DISMISS = "DISMISS"
    SCROLL_FORWARD = "SCROLL_FORWARD"
    SCROLL_BACKWARD = "SCROLL_BACKWARD"
    SCROLL_UP = "SCROLL_UP"
    SCROLL_DOWN = "SCROLL_DOWN"
    SCROLL_LEFT = "SCROLL_LEFT"
    SCROLL_RIGHT = "SCROLL_RIGHT"
    PAGE_UP = "PAGE_UP"
    PAGE_DOWN = "PAGE_DOWN"
    PAGE_LEFT = "PAGE_LEFT"
    PAGE_RIGHT = "PAGE_RIGHT"
    SHOW_ON_SCREEN = "SHOW_ON_SCREEN"
    CONTEXT_CLICK = "CONTEXT_CLICK"
    PRESS_AND_HOLD = "PRESS_AND_HOLD"
    SELECT = "SELECT"
    CLEAR_SELECTION = "CLEAR_SELECTION"
    FOCUS = "FOCUS"
    """Input focus."""
    CLEAR_FOCUS = "CLEAR_FOCUS"
    COPY = "COPY"
    CUT = "CUT"
    PASTE = "PASTE"


class RangeType(enum.Enum):
    """How a range node counts its value."""

    INT = "INT"
    FLOAT = "FLOAT"
    PERCENT = "PERCENT"
    UNKNOWN = "UNKNOWN"


@dataclass(frozen=True)
class OutsideTouch:
    """Where ``Element.tap_outside_panel`` touched: the screen point and how it found the panel,
    its bounds and the side, e.g. ``'window "Popup Window" [150,651][570,828], below'``."""

    x: int
    y: int
    panel: str


@dataclass(frozen=True)
class Range:
    """A range node's (SeekBar, Slider, RatingBar, ProgressBar) value and bounds, in its own
    units (``Element.set_progress``)."""

    type: RangeType
    min: float
    max: float
    current: float


class StabilitySignal(enum.Enum):
    """What ``App.await_screen_stable`` watches: the accessibility tree, the window pixels
    (0.5 % tolerance) or both."""

    TREE = "TREE"
    PIXELS = "PIXELS"
    ALL = "ALL"


class ErrorCode(enum.Enum):
    """Why a driver command failed (``CommandError.code``). ``UNKNOWN`` also stands for a code
    this client version does not know."""

    INVALID_REQUEST = "INVALID_REQUEST"
    INVALID_SELECTOR = "INVALID_SELECTOR"
    UNSUPPORTED = "UNSUPPORTED"
    UNAUTHENTICATED = "UNAUTHENTICATED"
    SESSION_MISMATCH = "SESSION_MISMATCH"
    DUPLICATE_OR_STALE = "DUPLICATE_OR_STALE"
    OVERLOADED = "OVERLOADED"
    AUT_MISMATCH = "AUT_MISMATCH"
    NOT_FOUND = "NOT_FOUND"
    AMBIGUOUS = "AMBIGUOUS"
    NOT_INTERACTABLE = "NOT_INTERACTABLE"
    STALE_BEFORE_INPUT = "STALE_BEFORE_INPUT"
    STALE_DURING_COMMAND = "STALE_DURING_COMMAND"
    ACTION_REJECTED = "ACTION_REJECTED"
    WAIT_TIMEOUT = "WAIT_TIMEOUT"
    CANCELLED = "CANCELLED"
    DEADLINE_EXCEEDED = "DEADLINE_EXCEEDED"
    AUT_NOT_INSTALLED = "AUT_NOT_INSTALLED"
    AUT_CRASHED = "AUT_CRASHED"
    AUT_ANR = "AUT_ANR"
    SYNC_PROVIDER_UNAVAILABLE = "SYNC_PROVIDER_UNAVAILABLE"
    DRIVER_UNHEALTHY = "DRIVER_UNHEALTHY"
    TRANSPORT_LOST = "TRANSPORT_LOST"
    INDETERMINATE = "INDETERMINATE"
    ARTIFACT_TRANSFER_FAILED = "ARTIFACT_TRANSFER_FAILED"
    PAYLOAD_TOO_LARGE = "PAYLOAD_TOO_LARGE"
    INTERNAL = "INTERNAL"
    UNKNOWN = "UNKNOWN"


class FailureReason(enum.Enum):
    """The server's structured reason for a failed call (``ServerError.reason``).
    ``UNSPECIFIED`` means the failure did not come from the daemon (a transport failure, a proxy,
    a cancelled call) or carried a reason this client version does not know."""

    UNSPECIFIED = "UNSPECIFIED"
    INTERNAL = "INTERNAL"
    INVALID_ARGUMENT = "INVALID_ARGUMENT"
    UNAUTHENTICATED = "UNAUTHENTICATED"
    UNKNOWN_CLIENT_CONNECTION = "UNKNOWN_CLIENT_CONNECTION"
    UNKNOWN_ATTACHED_DEVICE = "UNKNOWN_ATTACHED_DEVICE"
    NOT_OWNER = "NOT_OWNER"
    DEVICE_BUSY = "DEVICE_BUSY"
    DEVICE_QUARANTINED = "DEVICE_QUARANTINED"
    HOST_WAIT_TIMEOUT = "HOST_WAIT_TIMEOUT"
    ADB_TIMEOUT = "ADB_TIMEOUT"
    ADB_FAILED = "ADB_FAILED"
    ADB_REAP_UNCERTAIN = "ADB_REAP_UNCERTAIN"
    APP_LIFECYCLE = "APP_LIFECYCLE"
    DRIVER_BUILD_MISMATCH = "DRIVER_BUILD_MISMATCH"
    DRIVER_START_FAILED = "DRIVER_START_FAILED"
    DRIVER_TRANSPORT = "DRIVER_TRANSPORT"
    DRIVER_COMMAND = "DRIVER_COMMAND"
    SESSION_UNUSABLE = "SESSION_UNUSABLE"
    DAEMON_PRECONDITION = "DAEMON_PRECONDITION"
    UNKNOWN_REF = "UNKNOWN_REF"
    UNKNOWN_EVIDENCE = "UNKNOWN_EVIDENCE"
    UNKNOWN_LOG_MARKER = "UNKNOWN_LOG_MARKER"
    REF_NOT_ADDRESSABLE = "REF_NOT_ADDRESSABLE"
    UNSUPPORTED_API = "UNSUPPORTED_API"
    """The device's API level is too low for the call (detail ``REQUIRES_API_<n>``)."""
    DEVICE_SETTING = "DEVICE_SETTING"
    """A device setting did not read back as written (or could not be restored)."""
    APP_DATA = "APP_DATA"
    """Debuggable-app data was refused or failed; ``AppDataError.detail`` identifies why."""
    DEVICE_FILE = "DEVICE_FILE"
    """A device file was not written or read as asked: it exists and this device handle did not
    create it, its directory is missing, it is not a regular file, or it did not read back."""
    MICROPHONE_INJECTION = "MICROPHONE_INJECTION"
    """Microphone injection did not start or finish: one is already running on the device,
    Android refused the audio policy, or the helper stopped or stalled."""
    RECORDING_ACTIVE = "RECORDING_ACTIVE"
    """The device is already recording under that name, or records as much as it can at once."""
    RECORDING = "RECORDING"
    """A recording did not start, produced nothing, or was never started."""
    CAPTURE_BACKEND_MISSING = "CAPTURE_BACKEND_MISSING"
    """Live audio needs the server's scrcpy server: ``tap start --scrcpy-server``."""
    AUDIO_CAPTURE = "AUDIO_CAPTURE"
    """The device's audio capture did not start, or ended."""
    APP_MAP = "APP_MAP"
    """A saved app map or a part of it is not there, its name is taken, the change does not apply to
    it, or the maps are at their storage limit."""


class MicrophonePreset(enum.Enum):
    """Which recordings ``Device.microphone`` replaces: the capture preset (Android
    ``MediaRecorder.AudioSource``) an app opens its microphone stream with. Wherever one is
    taken its name works too, in any case: ``"voice-recognition"``."""

    MIC = "MIC"
    """``AudioSource.MIC``: what most recorders and ``SpeechRecognizer``-free apps use."""
    CAMCORDER = "CAMCORDER"
    VOICE_RECOGNITION = "VOICE_RECOGNITION"
    VOICE_COMMUNICATION = "VOICE_COMMUNICATION"
    """Calls and VoIP apps."""

    @classmethod
    def _missing_(cls, value: object) -> MicrophonePreset | None:
        if isinstance(value, str):
            return cls.__members__.get(value.replace("-", "_").upper())
        return None


class MicrophoneState(enum.Enum):
    """Where ``Device.start_microphone``'s playback is (``MicrophoneStatus.state``)."""

    IDLE = "IDLE"
    """``start_microphone`` was not called on this attachment."""
    PLAYING = "PLAYING"
    FINISHED = "FINISHED"
    """It played to its end."""
    STOPPED = "STOPPED"
    """By ``stop_microphone``."""
    FAILED = "FAILED"
    """See ``MicrophoneStatus.error``."""


@dataclass(frozen=True)
class MicrophoneStatus:
    """The running, or else the last, playback of ``Device.start_microphone``."""

    state: MicrophoneState
    preset: MicrophonePreset | None
    frames_played: int
    frames_total: int
    clock_id: str
    """The clock of the ``*_monotonic_ns`` fields: the one event log entries and recording
    timelines use."""
    started_monotonic_ns: int | None
    ended_monotonic_ns: int | None
    """None while it plays."""
    error: str | None

    @property
    def playing(self) -> bool:
        return self.state is MicrophoneState.PLAYING

    @property
    def played(self) -> float:
        """Seconds played so far."""
        return self.frames_played / 48_000

    @property
    def total(self) -> float:
        """Seconds of audio in all."""
        return self.frames_total / 48_000


class WaitReason(enum.Enum):
    """Why a device-side wait timed out (``WaitTimeoutError.reason``)."""

    NO_MATCH = "NO_MATCH"
    """``visible`` / ``one`` / ``reachable`` / a state wait: nothing matched."""
    AMBIGUOUS = "AMBIGUOUS"
    """``one`` / ``reachable``: several nodes matched (``WaitTimeoutError.match_count`` says how many)."""
    STILL_PRESENT = "STILL_PRESENT"
    """``gone``: the selector still matched."""
    OBSCURED = "OBSCURED"
    """``reachable``: the node was there, but something else would have taken the touch
    (``WaitTimeoutError.last_observation`` names it)."""
    STATE_NOT_REACHED = "STATE_NOT_REACHED"
    """A state wait (``enabled``, ``checked``, ``text_equals``, ...): the node was there but never
    in that state (``WaitTimeoutError.last_state`` is how it was at the end)."""
    COUNT_NOT_REACHED = "COUNT_NOT_REACHED"
    """The exact requested count was not observed."""
    STABILITY_NOT_REACHED = "STABILITY_NOT_REACHED"
    """A matching interval was shorter than the requested duration."""
    SCREEN_CHANGING = "SCREEN_CHANGING"
    """``await_screen_stable``: the screen kept changing."""
    APP_NOT_VISIBLE = "APP_NOT_VISIBLE"
    """``App.await_visible`` / ``App.await_screen_stable``: the package never owned the focused
    window."""
    NO_PERMISSION_PROMPT = "NO_PERMISSION_PROMPT"
    """``await_permission_prompt``: no runtime-permission dialog showed a known choice."""

    NO_TOAST = "NO_TOAST"
    """``await_toast``: no matching toast was shown."""
    NO_NOTIFICATION = "NO_NOTIFICATION"
    """``await_notification``: no matching notification was active."""


class DeviceState(enum.Enum):
    """A device's state in ``TapClient.devices()``. Only ``FREE`` and ``LEASED`` devices can be
    attached; ``UNKNOWN`` is a state this client version does not know."""

    FREE = "FREE"
    LEASED = "LEASED"
    QUARANTINED = "QUARANTINED"
    OFFLINE = "OFFLINE"
    UNAUTHORIZED = "UNAUTHORIZED"
    UNKNOWN = "UNKNOWN"


class NodeFlag(enum.Enum):
    """A boolean property of a node; ``ScreenNode.flags`` holds the ones that are true."""

    ENABLED = "ENABLED"
    CHECKED = "CHECKED"
    CHECKABLE = "CHECKABLE"
    CLICKABLE = "CLICKABLE"
    FOCUSED = "FOCUSED"
    FOCUSABLE = "FOCUSABLE"
    LONG_CLICKABLE = "LONG_CLICKABLE"
    SCROLLABLE = "SCROLLABLE"
    SELECTED = "SELECTED"
    EDITABLE = "EDITABLE"
    """Editable text (``isEditable``), whatever its class."""


class NodeChange(enum.Enum):
    """A ``ScreenNode`` against the previous snapshot of the same attached device. ``NONE``:
    there was no previous snapshot."""

    NONE = "NONE"
    ADDED = "ADDED"
    UNCHANGED = "UNCHANGED"
    REMOVED = "REMOVED"


class WindowKind(enum.Enum):
    """What a ``ScreenNode``'s window is, as the server decides it for every client.
    ``APPLICATION`` .. ``MAGNIFICATION_OVERLAY`` are Android's window types; ``STATUS_BAR`` and
    ``NAVIGATION_BAR`` are the system bars (a SystemUI window along one whole display edge, at most
    64 dp thick); the shade, volume panel and system dialogs are ``SYSTEM``. ``UNKNOWN``: the driver
    did not say, or a kind this client does not know."""

    APPLICATION = "APPLICATION"
    INPUT_METHOD = "INPUT_METHOD"
    SYSTEM = "SYSTEM"
    ACCESSIBILITY_OVERLAY = "ACCESSIBILITY_OVERLAY"
    SPLIT_SCREEN_DIVIDER = "SPLIT_SCREEN_DIVIDER"
    MAGNIFICATION_OVERLAY = "MAGNIFICATION_OVERLAY"
    STATUS_BAR = "STATUS_BAR"
    NAVIGATION_BAR = "NAVIGATION_BAR"
    UNKNOWN = "UNKNOWN"


class SelectorKind(enum.Enum):
    """How a ``SelectorCandidate`` singles out its node. ``PLAIN``: one property (resource id,
    text, description or hint); ``COMBINED``: two of the node's own properties; ``ANCESTOR``: a
    property plus an ancestor it sits under; ``BY_INDEX``: an index pick, right for this dump but
    fragile if the screen reorders. ``UNKNOWN``: a kind this client does not know."""

    PLAIN = "PLAIN"
    COMBINED = "COMBINED"
    ANCESTOR = "ANCESTOR"
    BY_INDEX = "BY_INDEX"
    UNKNOWN = "UNKNOWN"


# --- values ---------------------------------------------------------------------------------------


@dataclass(frozen=True)
class Bounds:
    """A node's bounds in screen pixels."""

    left: int
    top: int
    right: int
    bottom: int

    @property
    def width(self) -> int:
        return self.right - self.left

    @property
    def height(self) -> int:
        return self.bottom - self.top

    @property
    def center(self) -> tuple[int, int]:
        return (self.left + self.right) // 2, (self.top + self.bottom) // 2


def _quote(value: str) -> str:
    return '"' + value.replace("\\", "\\\\").replace('"', '\\"') + '"'


@dataclass(frozen=True)
class NarrowingPart:
    """One part of a selector that matched nothing (``SelectorNarrowing.parts``): an operand of
    its top-level and, such as ``text("Pay")``, ``clickable()`` or the ``app("com.shop")`` scope
    ``App.element`` adds."""

    part: str
    """The part in builder syntax."""
    alone: int
    """Nodes this part matches by itself (capped at 1000)."""
    without: int
    """Nodes every other part matches (capped at 1000). Above zero, this part is what rules those
    nodes out."""
    near_misses: tuple[str, ...]
    """Up to 3 values those nodes have for this part's property (text, description, hint, class,
    package or resource name); empty for flags and relations."""


@dataclass(frozen=True)
class SelectorNarrowing:
    """Why a selector found no node (``CommandError.narrowing``, ``WaitTimeoutError.narrowing``),
    read once on the device right after the failure."""

    selector: str
    """The selector in builder syntax."""
    matches: int
    """Nodes the selector matches with its ``first()`` / ``at(n)`` ignored (capped at 1000)."""
    needed: int
    """Matches the pick needs: ``n + 1`` for ``at(n)``, otherwise 1."""
    parts: tuple[NarrowingPart, ...]
    """With no match and several parts: each part, in order. Otherwise empty."""

    def explain(self) -> str:
        """The narrowing as indented lines, as error messages show it."""
        if self.matches > 0:
            nodes = "1 node matches" if self.matches == 1 else f"{self.matches} nodes match"
            return f"only {nodes} {self.selector}; its pick needs {self.needed}"
        lines = [f"no node matches {self.selector}"]
        if self.parts:
            lines[0] += "; each part:"
        for part in self.parts:
            seen = ", ".join(_quote(value) for value in part.near_misses)
            line = f"  {part.part}: {part.alone} alone, {part.without} without it"
            lines.append(line + (f" (seen: {seen})" if seen else ""))
        return "\n".join(lines)


@dataclass(frozen=True)
class ConditionPart:
    """One part of a state wait's condition at its timeout (``WaitTimeoutError.condition_parts``):
    an operand of the condition's top-level ``&`` / ``|``, or the whole condition."""

    part: str
    """The part in builder syntax, such as ``text("Pay")`` or ``enabled()``."""
    holds: bool
    """Whether it held on the node after the deadline."""
    observed: str | None
    """What the node had for a property or flag part, such as ``"Paying…"`` or ``False``; None
    for relations and combinations."""


@dataclass(frozen=True)
class ElementSnapshot:
    """The state of one node at one instant (``Element.snapshot()``). Text properties are None
    when the node has none. ``text`` is the raw accessibility text: on API 26+ an empty field
    reports its hint there and ``showing_hint`` is True."""

    class_name: str | None
    package_name: str | None
    resource_name: str | None
    text: str | None
    content_description: str | None
    hint: str | None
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
    actions: tuple[StandardAction, ...] = ()
    """The standard actions the node offers (``Element.perform_action``)."""
    custom_actions: tuple[str, ...] = ()
    """The labels of the custom actions the node offers (``Element.perform_custom_action``)."""
    range: Range | None = None
    """The node's range, when it is a range node (``Element.set_progress``)."""
    editable: bool = False
    """Editable text (``isEditable``), whatever its class."""


@dataclass(frozen=True)
class AppProcess:
    """A process of an app as the host sees it: PID plus the ``/proc`` start token that tells
    reused PIDs apart."""

    pid: int
    start_token: str
    launch_timing: LaunchTiming | None = None
    """Android's timing of the launch that started it, when ``App.cold_launch`` returned it."""


@dataclass(frozen=True)
class DeviceEntry:
    """One device ADB lists (``TapClient.devices()``). ``client_connection_id`` is the holding
    connection when this daemon holds the device; ``quarantine_reason`` says why it is
    ``QUARANTINED``."""

    serial: str
    state: DeviceState
    client_connection_id: str | None
    quarantine_reason: str | None
    properties: DeviceProperties | None = None
    """What the device is; ``None`` for a device the server could not read (offline,
    unauthorized)."""
    retry_on_attach: bool = False
    """``QUARANTINED`` only because device settings a session changed did not read back when it
    put them back: attaching writes them again first, and goes ahead once they do."""
    under_inspection: bool = False
    """``QUARANTINED`` and attached by someone inspecting it (``inspect_quarantined``)."""


@dataclass(frozen=True)
class UnquarantineResult:
    """What ``TapClient.unquarantine`` did."""

    was_quarantined: bool
    """``False`` when the device was not quarantined: nothing was done."""
    quarantine_reason: str
    """Why it had been quarantined; empty when it was not."""
    cleaned: list[str]
    """What the cleanup retry put right."""
    remaining: list[str]
    """What it could not; the device keeps it."""


@dataclass(frozen=True)
class DeviceProperties:
    """What a device is (``DeviceEntry.properties``), read by the server from its system
    properties: ``ro.build.version.sdk``, ``ro.product.manufacturer``, ``ro.product.model``, and
    whether it is an Android emulator."""

    api_level: int
    manufacturer: str
    model: str
    emulator: bool


@dataclass(frozen=True)
class ServerDefaults:
    """The daemon's default timeouts in seconds (``ServerInfo.defaults``)."""

    action: float
    wait: float
    lifecycle: float
    idle_stable: float
    acquire: float


@dataclass(frozen=True)
class ServerInfo:
    """What the server reports about itself (``TapClient.info()``)."""

    daemon_version: str
    host_build_id: str
    protocol_version: str
    adb_executable: str
    state_dir: str
    driver_available: bool
    pid: int
    defaults: ServerDefaults
    api_compatibility: int = 0
    """tap.v1 compatibility epoch; zero means the daemon does not report one."""


@dataclass(frozen=True)
class EvidencePolicy:
    """What the server captures around commands (``TapConnection.attach_device(evidence=...)``,
    or ``evidence_policy()`` for one block). None leaves a field as it is: at attach the server's
    default, in a block the device's own policy."""

    on_failure: bool | None = None
    """Capture the screen of a command that failed. Default on: a command that succeeds costs
    nothing, one that fails delays only the next command, while the screen is read."""
    image: bool | None = None
    """Take a picture as well as the structured screen. Default on. Pictures are not redacted."""
    before_input: bool | None = None
    """Keep the screen every input is made on in the connection's history (``HistoryEntry.evidence``),
    read just before the input. Default off. The screen an input led to is the one before the next
    input, as settled as your own waits made it; the last one is captured when this is switched
    off or the device is detached. Each input waits for the read."""
    after_input: bool | None = None
    """Keep the screen right after every input that succeeded too. Default off. Nothing waits for
    the app to react unless ``settle`` asks for it; the next command waits for the capture."""
    after_wait: bool | None = None
    """Keep the screen that ended every wait command that succeeded too, read right after it.
    Default off. Unlike the screen before the next input, it is there when no input follows. The
    next command waits for the capture. A wait the client polls itself is not one command and has
    none: use ``Device.capture_evidence``."""
    settle: float | None = None
    """For ``after_input``: wait up to this many seconds (at most 5) for the screen's accessibility
    events to pause before reading it. Default 0. ``EvidenceInfo.settled`` says whether they did."""
    packages: tuple[str, ...] | None = None
    """Keep only screens of these apps in history; another app's screen is kept as missing, with
    the reason ``OTHER_APP``. None or empty: every app at attach, the device's list in a block."""
    history_image: bool | None = None
    """Take a picture with the screens ``before_input``, ``after_input`` and ``after_wait`` keep.
    None: as ``image``, which decides for failures."""

    def __post_init__(self) -> None:
        if isinstance(self.packages, str):
            raise TypeError("packages is a sequence of package names, not one string")
        if self.packages is not None:
            object.__setattr__(self, "packages", tuple(self.packages) or None)
        if self.settle is not None and not 0 <= self.settle <= 5:
            raise ValueError("settle must be 0 to 5 seconds")

    def _over(self, base: EvidencePolicy | None) -> EvidencePolicy:
        """This policy, with ``base`` where it says nothing."""
        if base is None:
            return self
        return replace(base, **{f.name: v for f in fields(self) if (v := getattr(self, f.name)) is not None})


@dataclass(frozen=True)
class AttachedDeviceEntry:
    """A device attached to a connection (``ConnectionEntry.attached_devices``)."""

    attached_device_id: str
    serial: str
    generation: int
    evidence: EvidencePolicy | None = None
    """What the server captures around its commands."""
    learned_packages: tuple[str, ...] = ()
    """The apps that are learned from it now (``Device.learned_packages``)."""
    learn: bool = True
    """Whether it may be learned from (``attach_device(learn=…)``), also while no app is."""


@dataclass(frozen=True)
class ConnectionEntry:
    """A live client connection (``TapClient.connections()``). ``hold`` is the idle timeout in
    seconds of a held connection, None for an observed one; ``idle`` is how long, in seconds,
    no call has named it (0 while one is running)."""

    id: str
    name: str
    hold: float | None
    idle: float
    attached_devices: tuple[AttachedDeviceEntry, ...]


class AppDeathKind(enum.Enum):
    """How an app died (``AppDeath.kind``)."""

    CRASH = "crash"
    """A Java exception or a native crash ended the process."""
    ANR = "anr"
    """The app stopped answering input, or a broadcast or service, in time."""


@dataclass(frozen=True)
class AppDeath:
    """A crash or ANR of an app on the device, as Android logged it and the server recorded it
    (``Device.app_deaths()``, ``CommandError.app_death``, ``AppDiedError``).

    Only *watched* deaths (``watched``) explain command failures, end waits and fail tests: those
    of an app started through this attachment (``launch``, ``cold_launch``, ``foreground``,
    ``open_link``) or named by a command's selector (anything inside ``device.app(pkg)``), from
    then on.

    Attributes:
        sequence: Per attachment, from 1, in the order Android logged the deaths.
        kind: Crash or ANR.
        package_name: The app.
        process_name: ``package_name`` or ``package_name:suffix``.
        pid: The process id.
        at: The device clock when Android logged it, in Unix seconds.
        exception_class: A crash's exception class (``java.lang.IllegalStateException``, or
            ``Native crash``); empty for an ANR.
        message: A crash's exception message, or an ANR's reason.
        stack_trace: A crash's stack trace from the crash buffer (at most 32 KiB); empty when it
            scrolled out, and for an ANR.
        watched: Whether the app was watched when it died.
        handled: Whether a client already has it: a command's error carried it, or a ``guard()``,
            ``allow_deaths()`` or ``expect_death()`` block or an end-of-test check took it. A
            handled death explains no later failure, ends no wait and fails no test.
        serial: The serial of the device it died on.
    """

    sequence: int
    kind: AppDeathKind
    package_name: str
    process_name: str
    pid: int
    at: float
    exception_class: str
    message: str
    stack_trace: str
    watched: bool
    handled: bool
    serial: str

    @property
    def summary(self) -> str:
        """``com.shop crashed (pid 23554): java.lang.IllegalStateException: Out of stock``."""
        if self.kind is AppDeathKind.ANR:
            return f"{self.package_name} stopped responding (pid {self.pid}): {self.message}"
        what = ": ".join(part for part in (self.exception_class, self.message) if part)
        return f"{self.package_name} crashed (pid {self.pid}): {what}"


class InputOutcome(str, enum.Enum):
    """What Tap knows about input dispatch."""

    NOT_SENT = "not_sent"
    COMPLETED = "completed"
    UNKNOWN = "unknown"
    NOT_APPLICABLE = "not_applicable"


@dataclass(frozen=True)
class CommandEvidence:
    """A daemon-clock interval and request identity shared with the command event and logs."""

    clock_id: str
    attached_device_id: str
    generation: int
    request_id: int | None
    started_monotonic_ns: int
    finished_monotonic_ns: int
    input_outcome: InputOutcome
    after_evidence_id: str | None = None
    """The screen after the command ended (``Device.evidence``); None when none was asked for."""
    before_evidence_id: str | None = None
    """The screen the input was made on; None unless ``EvidencePolicy.before_input`` asked."""

    def to_dict(self) -> dict:
        """JSON-ready metadata with lossless 64-bit request IDs and times."""
        return {
            "clock_id": self.clock_id,
            "attached_device_id": self.attached_device_id,
            "session_generation": str(self.generation),
            "request_id": str(self.request_id) if self.request_id is not None else None,
            "started_monotonic_ns": str(self.started_monotonic_ns),
            "finished_monotonic_ns": str(self.finished_monotonic_ns),
            "input_outcome": self.input_outcome.value,
            "after_evidence_id": self.after_evidence_id,
            "before_evidence_id": self.before_evidence_id,
        }


@dataclass(frozen=True)
class LoggedEvent:
    """One device call from a connection's event log (``TapConnection.event_log()``).

    The call and its outcome are the server API's own messages in proto3 JSON form with the
    ``.proto`` field names, so any language's protobuf library can parse them: ``command`` is a
    ``tap.v1.Command`` (for Execute) and ``app`` a ``tap.v1.AppCall`` (for an app lifecycle call);
    exactly one is set. ``error`` is the ``tap.v1.Error`` the driver returned and ``failure`` the
    ``tap.v1.Failure`` of a call that failed as an RPC; both are None when the call succeeded.
    ``at`` is when the call started (Unix seconds); ``duration`` is in seconds."""

    seq: int
    at: float
    duration: float
    serial: str
    command: dict | None
    app: dict | None
    error: dict | None
    failure: dict | None
    step: str | None = None
    """The step the call was made in (``tap_e2e.step``), or None."""
    device: dict | None = None
    """Device-condition/file call, as a ``tap.v1.DeviceCall`` JSON object."""
    indeterminate: bool = False
    """Cancellation or loss of a terminal result leaves the effect unknown. Never replay it."""
    clock_id: str = ""
    started_monotonic_ns: int | None = None
    finished_monotonic_ns: int | None = None
    attached_device_id: str = ""
    """The original attachment identity, not a later attachment of the same serial."""
    evidence: dict | None = None

    @property
    def ok(self) -> bool:
        return not self.indeterminate and self.error is None and self.failure is None

    def to_dict(self) -> dict:
        """A JSON-ready dict: the fields above with ``at`` as an ISO 8601 UTC timestamp and
        ``duration_ms``; None fields are left out."""
        import datetime

        at = datetime.datetime.fromtimestamp(self.at, datetime.timezone.utc)
        out: dict = {
            "seq": self.seq,
            "at": at.isoformat(timespec="milliseconds").replace("+00:00", "Z"),
            "duration_ms": round(self.duration * 1000),
            "serial": self.serial,
            "ok": self.ok,
        }
        if self.indeterminate:
            out["indeterminate"] = True
        if self.clock_id:
            out["clock_id"] = self.clock_id
        if self.attached_device_id:
            out["attached_device_id"] = self.attached_device_id
        for key in ("started_monotonic_ns", "finished_monotonic_ns"):
            value = getattr(self, key)
            if value is not None:
                out[key] = str(value)
        for key in ("command", "app", "device", "error", "failure", "step", "evidence"):
            value = getattr(self, key)
            if value is not None:
                out[key] = value
        return out


@dataclass(frozen=True)
class EventLog:
    """``TapConnection.event_log()``: the kept events, oldest first, and how many older ones the
    server evicted (it keeps each connection's last 2000)."""

    events: tuple[LoggedEvent, ...]
    dropped: int


@dataclass(frozen=True)
class ScreenNode:
    """One visible node of a ``ScreenSnapshot``, in dump (pre-order) order.

    ``ref`` (``e<N>``) stays the same across snapshots while the node is unchanged and is never
    reused for another node. ``selector`` is one the daemon found to match only this node in the
    dump (None when there is none); ``by_index`` marks one that ends in an index pick, which is
    right for this dump but fragile if the screen reorders. ``window_package`` is the package of
    the window the node is in. ``interactive``: the node accepts input of its own: editable,
    clickable, long-clickable, checkable or scrollable, or it offers a custom action or a standard
    one that acts on it (focus, selection, copy and show-on-screen alone do not count); decided
    from the node, never its class."""

    ref: str
    depth: int
    window_package: str
    class_name: str | None
    resource_name: str | None
    text: str | None
    content_description: str | None
    hint: str | None
    bounds: Bounds
    flags: frozenset[NodeFlag]
    password: bool
    interactive: bool
    selector: Selector | None
    by_index: bool
    change: NodeChange
    candidates: tuple[SelectorCandidate, ...] = ()
    """Only from ``screen_snapshot(selector_candidates=True)``: every selector that matched only
    this node, best first (the first is ``selector``)."""
    showing_hint: bool = False
    """The field shows its hint rather than a value (``text`` then holds the hint)."""
    content_invalid: bool = False
    """The app marked the node's content invalid, e.g. a field that failed validation."""
    error: str | None = None
    """The error the app set on the node (``TextView.setError``), if any."""
    window_index: int = 0
    """One-based window ordinal in this dump, not a persistent window ID; zero if unknown."""
    window_kind: WindowKind = WindowKind.UNKNOWN
    """What the node's window is: an app, the keyboard, the status or navigation bar, …"""
    actions: tuple[StandardAction, ...] = ()
    """The standard actions the node offers that Tap can perform (``Element.perform_action``)."""
    custom_actions: tuple[str, ...] = ()
    """The labels of the custom actions the node offers (``Element.perform_custom_action``)."""


@dataclass(frozen=True)
class SelectorCandidate:
    """One selector that matched only its ``ScreenNode`` in the dump, and how it does so."""

    selector: Selector
    kind: SelectorKind


@dataclass(frozen=True)
class FrontWindow:
    """The window that is over the others (``ScreenSnapshot.front``): the smallest window of any app,
    or a system window that covers it, such as the notification shade. It goes by size, not by focus:
    one app of a split screen and a picture-in-picture window count as a popup."""

    package_name: str
    popup: bool
    """It is smaller than nine tenths of the display: a dialog, a menu or a sheet."""
    title: str | None = None
    """The text that names it on the screen, at most 50 characters: a dialog's or page's heading, or
    a menu's first entries. None when none stands out, such as on a page with only tabs and a list."""
    text: str | None = None
    """Of a popup, its other texts that are not a control, a field or a list row, one per line, at most
    1000 characters, and the title in full when it was cut: two dialogs can have one title and the
    same buttons."""
    moving: bool = False
    """It lies partly outside the display, as a page does while it slides in or out: its nodes are
    not where they will be. Android can report one position for much of a slide, so a second look
    at the same place does not mean that it stands still."""


@dataclass(frozen=True)
class ScreenSnapshot:
    """The visible screen as ref-addressed nodes (``Device.screen_snapshot()``). ``removed``
    lists the previous snapshot's nodes that are gone; their refs no longer resolve.
    ``snapshot_id`` increases per attached device."""

    snapshot_id: int
    nodes: tuple[ScreenNode, ...]
    removed: tuple[ScreenNode, ...]
    rotation: int
    display_width: int = 0
    """The display's width in pixels when the snapshot was taken, as rotated; 0 when unknown."""
    display_height: int = 0
    """The display's height in pixels, as rotated; 0 when unknown."""
    density_dpi: int = 0
    """The display density in dpi (160 = 1 px per dp); 0 when unknown."""
    front: FrontWindow | None = None
    """The window in front; None when no app's or system's window is, or an older server did not say."""

    def node(self, ref: str) -> ScreenNode | None:
        """The node with ``ref`` (with or without the leading ``@``), or None."""
        ref = ref.removeprefix("@")
        return next((n for n in self.nodes if n.ref == ref), None)


# --- artifacts ------------------------------------------------------------------------------------


class Artifact:
    """Something the device produced that a test may keep: a ``Screenshot``, a ``Hierarchy``, a
    ``DeviceInfo`` or a ``DriverLog``. Every artifact is plain data with its serialized ``bytes``
    and ``media_type``, so it can go to a file (``save``), a report, an upload or an assertion
    without touching the device again."""

    media_type: str
    """The IANA media type of ``bytes``, e.g. ``image/png``."""
    extension: str
    """The usual file extension for ``bytes``, without the dot, e.g. ``png``."""

    @property
    def bytes(self) -> builtins.bytes:
        """The serialized form: PNG, UTF-8 XML, UTF-8 JSON or UTF-8 text."""
        raise NotImplementedError

    def save(self, path: str | os.PathLike[str]) -> pathlib.Path:
        """Writes ``bytes`` to ``path`` (parent directories are created) and returns it."""
        target = pathlib.Path(path)
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(self.bytes)
        return target


@dataclass(frozen=True)
class RecordingAnchor:
    host_monotonic_ns: int
    video_time_us: int


@dataclass(frozen=True)
class RecordingTimeline:
    """Clock anchors for host-muxed media. Interpolation between anchors is approximate."""

    clock_id: str
    attached_device_id: str
    started_monotonic_ns: int
    finished_monotonic_ns: int
    video_anchors: tuple[RecordingAnchor, ...]
    video_interruptions: int
    audio_interruptions: int


@dataclass(frozen=True)
class AudioLevel:
    """How loud audio was, in dB relative to full scale: 0 is the loudest there is, -100 digital
    silence. A quiet room through a microphone is around -60, speech -30 to -10."""

    peak_dbfs: float
    rms_dbfs: float
    """The average loudness."""

    def is_silent(self, threshold_dbfs: float = -60.0) -> bool:
        """Nothing in it was as loud as ``threshold_dbfs``."""
        return self.peak_dbfs < threshold_dbfs


@dataclass(frozen=True)
class RecordingInfo:
    """A finished recording: its format (``mp4``, ``mkv`` or ``opus``) and what is known of it."""

    format: str
    sha256: str
    timeline: RecordingTimeline | None
    """When it ran and how its time maps to the event log's; None when the scrcpy executable
    recorded."""
    audio_level: AudioLevel | None = None
    """How loud its audio was; None without audio or when the scrcpy executable recorded."""
    path: pathlib.Path | None = None
    """The file it was saved to; None when the bytes were returned instead."""


class Recording(Artifact):
    """An opt-in device recording: MP4 video, Matroska video+audio, or Opus audio.

    ``Device.stop_recording()`` without a path returns these verified bytes, ``info`` has the
    rest. A recording is never started implicitly on failure.
    """

    def __init__(self, data: builtins.bytes, format: str, info: RecordingInfo | None = None):  # noqa: A002
        if format not in ("mp4", "mkv", "opus"):
            raise ValueError(f"Unknown recording format: {format}")
        self._data = data
        self.extension = format
        self.info = info
        self.media_type = {"mp4": "video/mp4", "mkv": "video/x-matroska", "opus": "audio/ogg"}[format]

    @property
    def bytes(self) -> builtins.bytes:
        """Encoded recording bytes."""
        return self._data


class ImageFormat(enum.Enum):
    """The encoding of a ``Screenshot``'s bytes."""

    PNG = "PNG"
    """Exact pixels: for comparing images."""
    JPEG = "JPEG"
    """Faster to take, but lossy: for looking at."""

    @property
    def media_type(self) -> str:
        return {"PNG": "image/png", "JPEG": "image/jpeg"}[self.value]

    @property
    def extension(self) -> str:
        return {"PNG": "png", "JPEG": "jpg"}[self.value]


@dataclass(frozen=True)
class ScreenshotGeometry:
    """Mapping from current-orientation display pixels to image pixels.

    Subtract the region's left and top to get image coordinates. Right and bottom are
    exclusive. For an element crop, target_bounds is the original accessibility rectangle.
    """

    display_width: int
    display_height: int
    rotation: int
    region: Bounds
    target_bounds: Bounds | None = None


class Screenshot(Artifact):
    """A screen capture (``Device.screenshot()``): the encoded image in ``format`` and its size
    in pixels."""

    def __init__(
        self, data: builtins.bytes, format: ImageFormat, width: int, height: int, *,  # noqa: A002
        geometry: ScreenshotGeometry | None = None, snapshot: ScreenSnapshot | None = None,
    ):
        self._data = data
        self.format = format
        self.width = width
        self.height = height
        self.geometry = geometry
        self.snapshot = snapshot

    @classmethod
    def _png(
        cls, data: builtins.bytes, *, geometry: ScreenshotGeometry | None = None,
        snapshot: ScreenSnapshot | None = None,
    ) -> Screenshot:
        """A PNG with its size read from the ``IHDR`` chunk (0 x 0 when the header is not a PNG's)."""
        width, height = 0, 0
        if len(data) >= 24 and data[:4] == b"\x89PNG":
            width, height = int.from_bytes(data[16:20], "big"), int.from_bytes(data[20:24], "big")
        return cls(data, ImageFormat.PNG, width, height, geometry=geometry, snapshot=snapshot)

    @property
    def bytes(self) -> builtins.bytes:
        return self._data

    @property
    def media_type(self) -> str:  # type: ignore[override]
        return self.format.media_type

    @property
    def extension(self) -> str:  # type: ignore[override]
        return self.format.extension

    def __eq__(self, other: object) -> bool:
        return isinstance(other, Screenshot) and (self.format, self.width, self.height, self._data) == (
            other.format,
            other.width,
            other.height,
            other._data,
        )

    def __hash__(self) -> int:
        return hash(self._data)

    def __repr__(self) -> str:
        return f"Screenshot({self.format.name} {self.width}x{self.height}, {len(self._data)} bytes)"


class Hierarchy(Artifact):
    """The accessibility hierarchy as XML (``Device.dump_hierarchy()``). Diagnostic only:
    selectors never use it, so keep it out of assertions."""

    media_type = "application/xml"
    extension = "xml"

    def __init__(self, xml: str):
        self.xml = xml

    @property
    def bytes(self) -> builtins.bytes:
        return self.xml.encode()

    def __eq__(self, other: object) -> bool:
        return isinstance(other, Hierarchy) and other.xml == self.xml

    def __hash__(self) -> int:
        return hash(self.xml)

    def __repr__(self) -> str:
        return f"Hierarchy({len(self.xml)} chars)"


@dataclass(frozen=True)
class DeviceInfo(Artifact):
    """Snapshot of device facts, display, screen and focus state (``Device.info()``).
    Does not wait for UI idle. Serialized as JSON."""

    api_level: int
    manufacturer: str
    model: str
    product: str
    display_width: int
    display_height: int
    display_rotation: DisplayRotation
    current_package: str | None
    """The active accessibility root's package; None when no root/package is available."""
    screen_on: bool
    """The screen is on (interactive)."""
    keyguard_locked: bool
    """The keyguard (lock screen) is showing."""
    keyguard_secure: bool
    """A PIN, pattern or password is set: Tap cannot dismiss this keyguard."""
    keyboard_shown: bool
    """A soft keyboard (any input method's window) is on screen."""
    auto_rotate: bool
    """Auto-rotate is on: the sensor turns the display (off while a rotation is frozen)."""
    animations_enabled: bool
    """Window, transition or animator animations run (any of the three scales is not 0)."""
    dark_mode: bool
    """The UI is in night mode (dark theme)."""
    font_scale: float
    """The font scale apps see (1.0 = the default size)."""
    density_dpi: int
    """The display density apps see, in dpi."""
    airplane_mode: bool
    """Airplane mode is on."""
    wifi_enabled: bool
    """Wi-Fi is switched on (also while airplane mode is on); says nothing about a connection."""
    mobile_data_enabled: bool
    """Mobile data is switched on; ``False`` on a device without telephony."""
    system_locales: tuple[str, ...] = ()
    """The device's languages, BCP-47 tags in preference order (``Device.set_system_locales``)."""
    stay_awake: bool = False
    """The screen stays on while the device is plugged in (``Device.set_stay_awake``)."""
    high_contrast_text: bool | None = None
    """High-contrast text is on; ``None`` when the driver cannot read it."""
    color_inversion: bool | None = None
    """Colour inversion is on; ``None`` when the driver cannot read it."""
    bold_text: bool = False
    """The system font is bold (API 31+; always ``False`` below)."""
    show_ime_with_hard_keyboard: bool | None = None
    """The soft keyboard shows while a hardware keyboard is connected (``Device.set_show_ime_with_hard_keyboard``);
    ``None`` when the driver cannot read it."""

    media_type = "application/json"
    extension = "json"

    @property
    def orientation(self) -> Orientation:
        """``PORTRAIT`` when the display is at least as tall as it is wide."""
        return Orientation.PORTRAIT if self.display_height >= self.display_width else Orientation.LANDSCAPE

    @property
    def bytes(self) -> builtins.bytes:
        fields = asdict(self)
        fields["display_rotation"] = self.display_rotation.value
        return json.dumps(fields).encode()


@dataclass(frozen=True)
class PermissionPrompt:
    """A runtime-permission dialog on screen (``Device.await_permission_prompt``): the package
    of its window (what ``in_package`` scopes its other elements with), the choices it offers,
    in ``PermissionChoice`` order, and the location accuracies it lets the user pick (empty
    unless it asks for precise location)."""

    package_name: str
    choices: tuple[PermissionChoice, ...]
    accuracies: tuple[LocationAccuracy, ...] = ()


@dataclass(frozen=True)
class Toast:
    """A toast ``Device.await_toast`` saw: its text and the package that showed it (on Android
    11+ a text toast is drawn by SystemUI but still reported under the app that posted it)."""

    text: str
    package_name: str


@dataclass(frozen=True)
class ToastEvent:
    """One retained accessibility toast observation, ordered by ``sequence`` within its stream.

    ``at_epoch_ms`` is device wall time, not host time. ``text_truncated`` marks text capped at
    1024 UTF-16 code units. This is history, not evidence that the toast is still on screen.
    """

    sequence: int
    at_epoch_ms: int
    toast: Toast
    text_truncated: bool


@dataclass(frozen=True)
class ToastHistory:
    """Non-consuming driver history (last 128 toasts, oldest first). Not disk-persistent.

    Use ``stream_id`` and ``next_sequence`` together for the next read. ``gap`` reports lost
    observations; ``reset`` reports a different stream or an ahead-of-stream cursor. An empty
    result still carries the high-water mark. Retention has no age-based expiry.
    """

    stream_id: str
    events: tuple[ToastEvent, ...]
    next_sequence: int
    oldest_sequence: int
    gap: bool
    reset: bool


@dataclass(frozen=True)
class Notification:
    """An active notification (``Device.notifications``, ``Device.await_notification``): the
    package that posted it, its title and text (the ``android.title`` / ``android.text`` extras,
    ``None`` when it has none), the titles of its action buttons (what
    ``Device.open_notification``'s ``action`` names), whether a swipe dismisses it (``False`` for
    an ongoing one, such as a foreground service's), and when it was posted (UTC)."""

    package_name: str
    title: str | None
    text: str | None
    actions: tuple[str, ...]
    clearable: bool
    posted_at: datetime.datetime


@dataclass(frozen=True)
class ForegroundActivity:
    """The activity on top of the screen (``Device.foreground_activity``): its package and its
    fully qualified class name."""

    package_name: str
    class_name: str


@dataclass(frozen=True)
class Long:
    """An ``int`` sent as a 64-bit intent extra (``am start --el``), for an app that reads it with
    ``getLongExtra``: a plain ``int`` extra is 32-bit, and ``getLongExtra`` on it returns the
    default. ``App.launch(extras={"id": Long(42)})``."""

    value: int

    def __post_init__(self) -> None:
        if isinstance(self.value, bool) or not isinstance(self.value, int):
            raise TypeError(f"Long needs an int, not {type(self.value).__name__}")
        if not -(2**63) <= self.value < 2**63:
            raise ValueError(f"{self.value} does not fit in 64 bits")


class DriverLog(Artifact):
    """The driver instrumentation's recent output (``Device.driver_log()``), one entry per line."""

    media_type = "text/plain"
    extension = "txt"

    def __init__(self, lines: list[str]):
        self.lines = list(lines)

    @property
    def text(self) -> str:
        """The lines joined with ``\\n``."""
        return "\n".join(self.lines)

    @property
    def bytes(self) -> builtins.bytes:
        return self.text.encode()

    def __eq__(self, other: object) -> bool:
        return isinstance(other, DriverLog) and other.lines == self.lines

    def __hash__(self) -> int:
        return hash(tuple(self.lines))

    def __repr__(self) -> str:
        return f"DriverLog({len(self.lines)} lines)"


class TextLog(Artifact):
    """A plain-text record from the device (a ``DeviceLogs`` part)."""

    media_type = "text/plain"
    extension = "txt"

    def __init__(self, text: str):
        self.text = text

    @property
    def bytes(self) -> builtins.bytes:
        return self.text.encode()

    def __eq__(self, other: object) -> bool:
        return isinstance(other, TextLog) and other.text == self.text

    def __hash__(self) -> int:
        return hash(self.text)

    def __repr__(self) -> str:
        return f"TextLog({len(self.text)} chars)"


@dataclass(frozen=True)
class DeviceLogs:
    """What the device itself recorded since the attachment opened (``Device.device_logs()``):
    the evidence the driver cannot see. A part the server could not read holds one
    ``<unavailable: …>`` line."""

    logcat: str
    """The device log since the attachment (``Device.logs``): logcat lines of the main, system
    and crash buffers, with ``──`` lines for the markers and for the actions Tap ran, secrets
    redacted. When the attachment turned log capture off: ``logcat -v threadtime`` of what the
    device's ring buffers still hold."""
    logcat_truncated: bool
    """The log was longer than the server keeps or returns, and has its newest lines."""
    crashes: str
    """Crashes (``FATAL EXCEPTION``, native) and ANRs since the attachment; empty when none."""
    activities: str
    """``dumpsys activity activities`` at the time of the call."""
    windows: str
    """``dumpsys window windows`` at the time of the call."""

    @property
    def artifacts(self) -> dict[str, TextLog]:
        """``logcat``, ``crashes`` (only when something crashed), ``activities``, ``windows``."""
        parts = {
            Capture.LOGCAT: self.logcat,
            Capture.CRASHES: self.crashes,
            Capture.ACTIVITIES: self.activities,
            Capture.WINDOWS: self.windows,
        }
        return {name: TextLog(text) for name, text in parts.items() if name != Capture.CRASHES or text}


class Capture:
    """The diagnostics of one device at one moment (``Device.capture()``): a ``Screenshot``, the
    ``Hierarchy``, the ``DeviceInfo``, the ``DriverLog`` and the ``DeviceLogs``. A part is None
    when it could not be produced; ``failures`` says why, by part name (``logs`` for the
    ``DeviceLogs``)."""

    SCREENSHOT = "screenshot"
    HIERARCHY = "hierarchy"
    DEVICE_INFO = "device-info"
    DRIVER_LOG = "driver-log"
    LOGS = "logs"
    LOGCAT = "logcat"
    CRASHES = "crashes"
    ACTIVITIES = "activities"
    WINDOWS = "windows"

    def __init__(
        self,
        serial: str,
        screenshot: Screenshot | None,
        hierarchy: Hierarchy | None,
        info: DeviceInfo | None,
        driver_log: DriverLog | None,
        failures: dict[str, BaseException],
        logs: DeviceLogs | None = None,
    ):
        self.serial = serial
        self.screenshot = screenshot
        self.hierarchy = hierarchy
        self.info = info
        self.driver_log = driver_log
        self.logs = logs
        self.failures = dict(failures)
        """Why each missing part is missing: ``screenshot``, ``hierarchy``, ``device-info``,
        ``driver-log`` or ``logs``."""

    @property
    def artifacts(self) -> dict[str, Artifact]:
        """The parts that were produced, by name: ``screenshot``, ``hierarchy``,
        ``device-info``, ``driver-log``, then the ``DeviceLogs`` parts (``logcat``, ``crashes``
        when something crashed, ``activities``, ``windows``), in that order."""
        parts: list[tuple[str, Artifact | None]] = [
            (self.SCREENSHOT, self.screenshot),
            (self.HIERARCHY, self.hierarchy),
            (self.DEVICE_INFO, self.info),
            (self.DRIVER_LOG, self.driver_log),
        ]
        produced: dict[str, Artifact] = {name: part for name, part in parts if part is not None}
        if self.logs is not None:
            produced.update(self.logs.artifacts)
        return produced

    def save_to(self, directory: str | os.PathLike[str], prefix: str | None = None) -> list[pathlib.Path]:
        """Writes every produced part to ``directory`` as ``<prefix>.<name>.<extension>`` (for
        example ``emulator-5554.screenshot.png``; ``prefix`` defaults to the serial), creating
        ``directory``, and returns the written paths."""
        root = pathlib.Path(directory)
        stem = self.serial if prefix is None else prefix
        return [a.save(root / f"{stem}.{name}.{a.extension}") for name, a in self.artifacts.items()]

    def __repr__(self) -> str:
        missing = f", missing {list(self.failures)}" if self.failures else ""
        return f"Capture({self.serial}: {list(self.artifacts)}{missing})"
