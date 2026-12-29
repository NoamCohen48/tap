"""Why a command, a wait or a server call failed."""

from __future__ import annotations

import enum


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
    DEVICE_DATA = "DEVICE_DATA"
    """Android refused a contact, calendar event, call or text message, or the one to remove is
    not this attachment's."""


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
