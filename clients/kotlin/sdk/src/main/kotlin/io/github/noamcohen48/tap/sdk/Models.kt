package io.github.noamcohen48.tap.sdk

import java.time.Instant
import kotlin.time.Duration

/*
 * The SDK's own value types. The server API's protobuf messages stay an implementation detail
 * of the client (mapped in ProtoMapping.kt), so a schema addition never changes these signatures
 * and callers never import generated code.
 */

/** How a text property is compared with a selector's value. */
enum class MatchMode {
    /** The whole value equals the text. */
    EXACT,

    /** The text contains the value. */
    CONTAINS,

    /** The text starts with the value. */
    STARTS_WITH,

    /** The text ends with the value. */
    ENDS_WITH,

    /** The text fully matches the value as an RE2 regular expression (linear time; no backreferences or lookaround). */
    REGEX,
}

/**
 * Gesture direction: where the finger moves for [Element.swipe], the content edge moved
 * towards for [Element.scroll] and [Element.fling] (`DOWN` reveals content below).
 */
enum class Direction { UP, DOWN, LEFT, RIGHT }

/** Display geometry: taller than wide, or wider than tall ([Device.setOrientation], [DeviceInfo.orientation]). */
enum class Orientation { PORTRAIT, LANDSCAPE }

/**
 * Clockwise display rotation relative to the device's natural orientation (portrait on phones,
 * often landscape on tablets): `Surface.ROTATION_0` / `_90` / `_180` / `_270`.
 */
enum class DisplayRotation { NATURAL, LEFT, UPSIDE_DOWN, RIGHT }

/**
 * A button of the runtime-permission dialog, by what it grants ([Device.awaitPermissionPrompt],
 * [Device.choosePermission]). Which ones a dialog offers depends on the permission, the Android
 * version and the device's permission controller.
 */
enum class PermissionChoice {
    /** "Allow". */
    ALLOW,

    /** "While using the app". */
    ALLOW_FOREGROUND_ONLY,

    /** "Only this time". */
    ALLOW_ONE_TIME,

    /** "Allow all the time" (background location on Android 10). */
    ALLOW_ALWAYS,

    /** "Select photos and videos" (partial media access, Android 14). */
    ALLOW_SELECTED,

    /** "Allow all" (media, Android 14). */
    ALLOW_ALL,

    /** "Don't allow" / "Deny". */
    DENY,

    /** "Deny & don't ask again" / "Don't allow" on a repeated request. */
    DENY_AND_DONT_ASK_AGAIN,

    /** "Keep while app is in use": refuses an upgrade to background access. */
    KEEP_FOREGROUND_ONLY,

    /** "Keep only this time": refuses an upgrade of a one-time grant. */
    KEEP_ONE_TIME,
}

/** The Precise / Approximate choice of the location permission dialog (Android 12+). */
enum class LocationAccuracy { PRECISE, APPROXIMATE }

/**
 * The runtime-permission dialog on screen: the [packageName] of its window (`device.app(packageName)`
 * reaches its other elements), the [choices] it offers, in [PermissionChoice] order, and the
 * location [accuracies] it lets the user pick (empty unless it asks for precise location).
 */
data class PermissionPrompt(
    val packageName: String,
    val choices: List<PermissionChoice>,
    val accuracies: List<LocationAccuracy> = emptyList(),
)

/**
 * A standard accessibility action that takes no arguments, as a screen reader performs it
 * ([Element.performAction]). Click and long click are not here: [Element.tap] and
 * [Element.longTap] touch the screen.
 */
enum class StandardAction {
    EXPAND,
    COLLAPSE,
    DISMISS,
    SCROLL_FORWARD,
    SCROLL_BACKWARD,
    SCROLL_UP,
    SCROLL_DOWN,
    SCROLL_LEFT,
    SCROLL_RIGHT,

    /** API 29+. */
    PAGE_UP,

    /** API 29+. */
    PAGE_DOWN,

    /** API 29+. */
    PAGE_LEFT,

    /** API 29+. */
    PAGE_RIGHT,
    SHOW_ON_SCREEN,
    CONTEXT_CLICK,

    /** API 30+. */
    PRESS_AND_HOLD,
    SELECT,
    CLEAR_SELECTION,

    /** Input focus. */
    FOCUS,
    CLEAR_FOCUS,
    COPY,
    CUT,
    PASTE,
}

/** How a range node counts its value. */
enum class RangeType { INT, FLOAT, PERCENT, UNKNOWN }

/** A range node's (SeekBar, Slider, RatingBar, ProgressBar) value and bounds, in its own units. */
data class Range(
    val type: RangeType,
    val min: Float,
    val max: Float,
    val current: Float,
)

/**
 * A toast [Device.awaitToast] saw: its [text] and the [packageName] that showed it (on Android 11+
 * a text toast is drawn by SystemUI but still reported under the app that posted it).
 */
data class Toast(
    val text: String,
    val packageName: String,
)

/**
 * An active notification ([Device.notifications], [Device.awaitNotification]): the [packageName]
 * that posted it, its [title] and [text] (the `android.title` / `android.text` extras, null when
 * it has none), the titles of its action buttons ([actions], what [Device.openNotification]'s
 * `action` names), whether a swipe dismisses it ([clearable]: false for an ongoing one, such as a
 * foreground service's), and when it was posted.
 */
data class Notification(
    val packageName: String,
    val title: String?,
    val text: String?,
    val actions: List<String>,
    val clearable: Boolean,
    val postedAt: Instant,
)

/**
 * The activity on top of the screen ([Device.foregroundActivity]): its app's [packageName] and
 * its fully qualified [className].
 */
data class ForegroundActivity(
    val packageName: String,
    val className: String,
)

/** What [App.awaitScreenStable] watches for changes. */
enum class StabilitySignal {
    /** The accessibility tree of the focused window. */
    TREE,

    /** The window's pixels (0.5 % tolerance). */
    PIXELS,

    /** Both [TREE] and [PIXELS]. */
    ALL,
}

/**
 * Why a driver command failed ([CommandException.code]). [UNKNOWN] also stands for a code this
 * client version does not know.
 */
enum class ErrorCode {
    INVALID_REQUEST,
    INVALID_SELECTOR,
    UNSUPPORTED,
    UNAUTHENTICATED,
    SESSION_MISMATCH,
    DUPLICATE_OR_STALE,
    OVERLOADED,
    AUT_MISMATCH,

    /** No node matched a selector that needs one. */
    NOT_FOUND,

    /** More than one node matched a selector that needs exactly one. */
    AMBIGUOUS,
    NOT_INTERACTABLE,

    /**
     * The matched node went stale (its view was detached or replaced, often by a re-render)
     * before any input was sent. Nothing changed; looking the node up again may succeed.
     */
    STALE_BEFORE_INPUT,

    /** The target changed after the input started; the device state may have changed. */
    STALE_DURING_COMMAND,

    /** The node refused the action (for example `ACTION_SET_TEXT`). */
    ACTION_REJECTED,

    /** A device-side wait ran out of time; waits raise [WaitTimeoutException] instead. */
    WAIT_TIMEOUT,
    CANCELLED,
    DEADLINE_EXCEEDED,
    AUT_NOT_INSTALLED,
    AUT_CRASHED,
    AUT_ANR,
    SYNC_PROVIDER_UNAVAILABLE,
    DRIVER_UNHEALTHY,

    /** The driver connection dropped; [CommandException.detail] says whether the command was sent. */
    TRANSPORT_LOST,

    /** The command may or may not have run. Never retry a mutation after this. */
    INDETERMINATE,
    ARTIFACT_TRANSFER_FAILED,
    PAYLOAD_TOO_LARGE,
    INTERNAL,
    UNKNOWN,
}

/**
 * The server's structured reason for a failed call ([ServerException.reason]). [UNSPECIFIED]
 * means the failure did not come from the daemon (a transport failure, a proxy, a cancelled
 * call) or carried a reason this client version does not know.
 */
enum class FailureReason {
    UNSPECIFIED,

    /** A bug in the daemon or host core. Report it with the daemon log. */
    INTERNAL,

    /** Caller input the daemon rejected before doing anything. */
    INVALID_ARGUMENT,

    /** Missing or wrong daemon token. */
    UNAUTHENTICATED,

    /** The client connection is not (or no longer) known to the daemon. */
    UNKNOWN_CLIENT_CONNECTION,

    /** The attached device is not (or no longer) attached. */
    UNKNOWN_ATTACHED_DEVICE,

    /** The device is attached by another client connection. */
    NOT_OWNER,

    /** Another session holds the device's lock ([DeviceBusyException]). */
    DEVICE_BUSY,

    /** The device's journal keeps it out of service ([DeviceQuarantinedException]). */
    DEVICE_QUARANTINED,

    /** A host-side wait (app process, window, idle) ran out of time ([WaitTimeoutException]). */
    HOST_WAIT_TIMEOUT,

    /** An ADB command did not finish within its timeout. */
    ADB_TIMEOUT,

    /** An ADB command failed. */
    ADB_FAILED,

    /** An ADB command left an uncertain residual; the device may have changed. */
    ADB_REAP_UNCERTAIN,

    /** An app lifecycle postcondition did not hold ([AppLifecycleException]). */
    APP_LIFECYCLE,

    /** The installed driver is not the build this daemon expects. */
    DRIVER_BUILD_MISMATCH,

    /** The driver could not be started or authenticated. */
    DRIVER_START_FAILED,

    /** The driver connection was lost around a host-issued command. */
    DRIVER_TRANSPORT,

    /** A host-issued driver command failed. */
    DRIVER_COMMAND,

    /** The session can no longer run operations: detach and attach again. */
    SESSION_UNUSABLE,

    /** The daemon cannot serve the request in its current state. */
    DAEMON_PRECONDITION,

    /** The ref is not in the attached device's latest screen snapshot. */
    UNKNOWN_REF,

    /** The device log has no marker with the name a read starts from. */
    UNKNOWN_LOG_MARKER,

    /** The ref's node had no selector that matched it alone. */
    REF_NOT_ADDRESSABLE,

    /** The device's API level is too low for the call (detail `REQUIRES_API_<n>`). */
    UNSUPPORTED_API,

    /** A device setting did not read back as written (or could not be restored). */
    DEVICE_SETTING,

    /**
     * A device file was not written or read as asked: it exists and this device handle did not
     * create it, its directory is missing, it is not a regular file, or it did not read back.
     */
    DEVICE_FILE,

    /** Debuggable-app private data was refused or failed; [AppDataException.detail] identifies why. */
    APP_DATA,

    /**
     * Microphone injection did not start or finish: one is already running on the device,
     * Android refused the audio policy, or the helper stopped or stalled.
     */
    MICROPHONE_INJECTION,

    /** The evidence is no longer kept, or never was: a connection keeps its newest 16, history what [EvidencePolicy.beforeInput] recorded. */
    UNKNOWN_EVIDENCE,

    /** The device is already recording under that name, or records as much as it can at once. */
    RECORDING_ACTIVE,

    /** A recording did not start, produced nothing, or was never started. */
    RECORDING,

    /** Live audio needs the server's scrcpy server: `tap start --scrcpy-server`. */
    CAPTURE_BACKEND_MISSING,

    /** The device's audio capture did not start, or ended. */
    AUDIO_CAPTURE,

    /** A saved app map or a part of it is not there, its name is taken, the change does not apply to it, or the maps are at their storage limit. */
    APP_MAP,

    /** Android refused a contact, calendar event, call or text message, or the one to remove is not this attachment's. */
    DEVICE_DATA,
}

/** Why a device-side wait timed out ([WaitTimeoutException.reason]). */
enum class WaitReason {
    /** `visible` / `one` / `reachable` / a state wait: nothing matched. */
    NO_MATCH,

    /** `one` / `reachable`: several nodes matched ([WaitTimeoutException.matchCount] says how many). */
    AMBIGUOUS,

    /** `gone`: the selector still matched. */
    STILL_PRESENT,

    /**
     * `reachable`: the node was there, but something else would have taken the touch
     * ([WaitTimeoutException.lastObservation] names it).
     */
    OBSCURED,

    /**
     * A state wait (`enabled`, `checked`, `textEquals`, ...): the node was there but never in that
     * state ([WaitTimeoutException.lastState] is how it was at the end).
     */
    STATE_NOT_REACHED,

    /** `count`: the exact requested count was not observed. */
    COUNT_NOT_REACHED,
    STABILITY_NOT_REACHED,

    /** `awaitScreenStable`: the screen kept changing. */
    SCREEN_CHANGING,

    /** `App.awaitVisible` / `App.awaitScreenStable`: the package never owned the focused window. */
    APP_NOT_VISIBLE,

    /** `awaitPermissionPrompt`: no runtime-permission dialog showed a known choice. */
    NO_PERMISSION_PROMPT,

    /** `awaitToast`: no matching toast was shown. */
    NO_TOAST,

    /** `awaitNotification`: no matching notification was active. */
    NO_NOTIFICATION,
    ;

    internal companion object {
        fun of(detail: String): WaitReason? = entries.firstOrNull { it.name == detail }
    }
}

/** A device's state in [TapClient.devices]. Only [FREE] and [LEASED] devices can be attached. */
enum class DeviceState {
    /** Online and not held by any session. */
    FREE,

    /** Held by a session, of this daemon or another process; attaching waits or fails busy. */
    LEASED,

    /** Kept out of service by its journal until an explicit reset. */
    QUARANTINED,
    OFFLINE,
    UNAUTHORIZED,

    /** A state this client version does not know. */
    UNKNOWN,
}

/** A node's bounds in screen pixels. */
data class Bounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
}

/**
 * One part of a state wait's condition at its timeout ([WaitTimeoutException.conditionParts]): an
 * operand of the condition's top-level `and` / `or`, or the whole condition.
 */
data class ConditionPart(
    /** The part in builder syntax, such as `text("Pay")` or `enabled()`. */
    val part: String,
    /** Whether it held on the node after the deadline. */
    val holds: Boolean,
    /** What the node had for a property or flag part, such as `"Paying…"` or `false`; null for relations and combinations. */
    val observed: String?,
)

/**
 * Why a selector found no node ([CommandException.narrowing], [WaitTimeoutException.narrowing]),
 * read once on the device right after the failure.
 */
data class SelectorNarrowing(
    /** The selector in builder syntax. */
    val selector: String,
    /** Nodes the selector matches with its `first()` / `at(n)` ignored (capped at 1000). */
    val matches: Int,
    /** Matches the pick needs: `n + 1` for `at(n)`, otherwise 1. */
    val needed: Int,
    /** With no match and several parts: each part, in order. Otherwise empty. */
    val parts: List<NarrowingPart>,
) {
    /** The narrowing as indented lines, as exception messages show it. */
    fun explain(): String =
        if (matches > 0) {
            val nodes = if (matches == 1) "1 node matches" else "$matches nodes match"
            "only $nodes $selector; its pick needs $needed"
        } else {
            buildString {
                append("no node matches ").append(selector)
                if (parts.isNotEmpty()) append("; each part:")
                parts.forEach { part ->
                    append("\n  ").append(part.part).append(": ${part.alone} alone, ${part.without} without it")
                    if (part.nearMisses.isNotEmpty()) append(" (seen: ").append(part.nearMisses.joinToString(", ") { quoted(it) }).append(')')
                }
            }
        }
}

/**
 * One part of a selector that matched nothing ([SelectorNarrowing.parts]): an operand of its
 * top-level and, such as `text("Pay")`, `clickable()` or the `app("com.shop")` scope
 * [App.element] adds.
 */
data class NarrowingPart(
    /** The part in builder syntax. */
    val part: String,
    /** Nodes this part matches by itself (capped at 1000). */
    val alone: Int,
    /** Nodes every other part matches (capped at 1000). Above zero, this part rules those nodes out. */
    val without: Int,
    /**
     * Up to 3 values those nodes have for this part's property (text, description, hint, class,
     * package or resource name); empty for flags and relations.
     */
    val nearMisses: List<String>,
)

/**
 * The state of one node at one instant ([Element.snapshot]). Text properties are null when the
 * node has none. [text] is the raw accessibility text: on API 26+ an empty field reports its hint
 * there and [showingHint] is true.
 */
data class ElementSnapshot(
    val className: String?,
    val packageName: String?,
    val resourceName: String?,
    val text: String?,
    val contentDescription: String?,
    val hint: String?,
    val bounds: Bounds,
    val checkable: Boolean,
    val checked: Boolean,
    val clickable: Boolean,
    val enabled: Boolean,
    val focusable: Boolean,
    val focused: Boolean,
    val longClickable: Boolean,
    val scrollable: Boolean,
    val selected: Boolean,
    val childCount: Int,
    val showingHint: Boolean,
    /** The standard actions the node offers ([Element.performAction]). */
    val actions: List<StandardAction> = emptyList(),
    /** The labels of the custom actions the node offers ([Element.performCustomAction]). */
    val customActions: List<String> = emptyList(),
    /** The node's range, when it is a range node ([Element.setProgress]). */
    val range: Range? = null,
    /** Editable text (`isEditable`), whatever its class. */
    val editable: Boolean = false,
    /** Part of a web page. [checked] then says nothing, and a cover inside the page is not seen (`docs/guide/web-views.md`). */
    val web: Boolean = false,
)

/** A process of an app as the host sees it: PID plus the `/proc` start token that tells reused PIDs apart. */
data class AppProcess(
    val pid: Int,
    val startToken: String,
    /** Android's timing of the launch that started it, when [App.coldLaunch] returned it; null otherwise. */
    val launchTiming: LaunchTiming? = null,
)

/** One device ADB lists ([TapClient.devices]). */
data class DeviceEntry(
    val serial: String,
    val state: DeviceState,
    /** The holding client connection when this daemon holds the device; null otherwise. */
    val clientConnectionId: String?,
    /** Why the device is [DeviceState.QUARANTINED]. */
    val quarantineReason: String?,
    /** What the device is; null for a device the server could not read (offline, unauthorized). */
    val properties: DeviceProperties? = null,
    /**
     * [DeviceState.QUARANTINED] only because device settings a session changed did not read back
     * when it put them back: attaching writes them again first, and goes ahead once they do.
     */
    val retryOnAttach: Boolean = false,
    /** [DeviceState.QUARANTINED] and attached by someone inspecting it ([DeviceOptions.inspectQuarantined]). */
    val underInspection: Boolean = false,
)

/** What [TapClient.unquarantine] did. */
data class UnquarantineResult(
    /** False when the device was not quarantined: nothing was done. */
    val wasQuarantined: Boolean,
    /** Why it had been quarantined; empty when it was not. */
    val quarantineReason: String,
    /** What the cleanup retry put right. */
    val cleaned: List<String>,
    /** What it could not; the device keeps it. */
    val remaining: List<String>,
)

/** What a device is ([DeviceEntry.properties]), read by the server from its system properties. */
data class DeviceProperties(
    /** `ro.build.version.sdk`. */
    val apiLevel: Int,
    /** `ro.product.manufacturer`. */
    val manufacturer: String,
    /** `ro.product.model`. */
    val model: String,
    /** An Android emulator. */
    val emulator: Boolean,
)

/** A device attached to a connection ([ConnectionEntry.attachedDevices]). */
data class AttachedDeviceEntry(
    val attachedDeviceId: String,
    val serial: String,
    val generation: Long,
    /** What it captures when a command fails; null from a server that does not say. */
    val evidence: EvidencePolicy? = null,
    /** The apps that are learned from it now ([Device.learnedPackages]). */
    val learnedPackages: List<String> = emptyList(),
    /** Whether it may be learned from (the attachment's `learn`), also while no app is. */
    val learn: Boolean = true,
)

/**
 * A live client connection ([TapClient.connections]), held or observed, with its devices.
 * [hold] is the idle timeout of a held connection, null for an observed one; [idle] is how long
 * no call has named it (zero while one is running).
 */
data class ConnectionEntry(
    val id: String,
    val name: String,
    val hold: Duration?,
    val idle: Duration,
    val attachedDevices: List<AttachedDeviceEntry>,
)

/** What the server reports about itself ([TapClient.info]). */
data class ServerInfo(
    val daemonVersion: String,
    val hostBuildId: String,
    val protocolVersion: String,
    val adbExecutable: String,
    val stateDir: String,
    /** Whether attaching installs a driver this daemon carries. */
    val driverAvailable: Boolean,
    val pid: Long,
    /** The timeouts the daemon applies when a call leaves one out; clients use the same numbers. */
    val defaults: ServerDefaults,
    /** tap.v1 compatibility epoch; zero means the server does not report one. */
    val apiCompatibility: Int = 0,
)

/** The daemon's default timeouts ([ServerInfo.defaults]). */
data class ServerDefaults(
    /** Commands without their own timeout; force-stop, clear-data and process queries. */
    val action: Duration,
    /** `App.awaitIdle` without a timeout. */
    val wait: Duration,
    /** Install, launch and cold launch without a timeout. */
    val lifecycle: Duration,
    /** `App.awaitIdle` quiet period. */
    val idleStable: Duration,
    /** How long to wait for a device another session holds. */
    val acquire: Duration,
)
