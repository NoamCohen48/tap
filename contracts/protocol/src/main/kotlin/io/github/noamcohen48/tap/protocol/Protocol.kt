package io.github.noamcohen48.tap.protocol

import io.github.noamcohen48.tap.wire.v1.ProtocolVersion

const val FRAMING_VERSION: Byte = 1
const val MAX_CONTROL_PAYLOAD = 1024 * 1024
const val MAX_REQUEST_TIMEOUT_MS = 120_000L
const val MAX_TEXT_INPUT_CHARS = 256

/** Longest `set_clipboard` text. */
const val MAX_CLIPBOARD_CHARS = 4_096

/**
 * How long the driver lets a running command overrun its deadline before its watchdog poisons
 * the session and answers `INDETERMINATE`/`DRIVER_UNHEALTHY` (instrumentation argument
 * `tapUninterruptibleGraceMs` overrides it on the driver).
 */
const val DRIVER_UNINTERRUPTIBLE_GRACE_MS = 10_000L

/**
 * Host response budget beyond a command's own timeout. It must exceed
 * [DRIVER_UNINTERRUPTIBLE_GRACE_MS] so the driver's own verdict on a late command (plus watchdog
 * poll and transit) arrives before the host gives up and poisons a healthy session.
 */
const val HOST_RESPONSE_PADDING_MS = DRIVER_UNINTERRUPTIBLE_GRACE_MS + 5_000L
const val HOST_BUILD_ID = ENGINE_VERSION
const val DRIVER_APK_BUILD_ID = ENGINE_VERSION
const val DRIVER_TEST_APK_BUILD_ID = ENGINE_VERSION
const val UIAUTOMATOR_BUILD_ID = UIAUTOMATOR_VERSION

/**
 * 5.3: accessibility events: the host's EVENT_FILTER names the types the driver forwards in
 * DEVICE_EVENTS batches (both request ID 0).
 * 5.2: capability-gated clean runtime parking with fresh next-session credentials.
 * 5.1: adds the `STALE_BEFORE_INPUT` error code.
 * 5.0: no selector scopes (package ownership is a `PROPERTY_PACKAGE_NAME` predicate, every lookup
 * searches all windows), `ResourceId` has no `aut_package`, gestures fail `NOT_INTERACTABLE`/`OBSCURED`
 * on a covered touch point, and sync requests name their package and authority.
 * 4.0: no `scroll_until`, `swipe`/`scroll` report `done`, any-package and any-window selector
 * scopes. 3.0: payloads are protobuf (`tap.wire.v1`); 2.0 was canonical JSON.
 */
val PROTOCOL_VERSION: ProtocolVersion = protocolVersion(5, 3)
val SUPPORTED_PROTOCOL_VERSIONS: List<ProtocolVersion> = listOf(protocolVersion(5, 1), protocolVersion(5, 2), PROTOCOL_VERSION)
const val RUNTIME_PARK_CAPABILITY = "runtime.park.v1"

/** Accessibility events (`EVENT_FILTER` / `DEVICE_EVENTS`); used only when 5.3 is negotiated too. */
const val DEVICE_EVENTS_CAPABILITY = "events.accessibility.v1"
/** `ArtifactInfo.media_type` of a JPEG screenshot. */
const val JPEG_MEDIA_TYPE = "image/jpeg"

const val SCREENSHOT_GEOMETRY_CAPABILITY = "artifact.screenshot.geometry.v1"

/** `CaptureEvidence`: the screen and a picture after a command, within a budget of their own. */
const val EVIDENCE_CAPABILITY = "evidence.capture.v1"

/** Longest time a capture may spend reading; the next command waits no longer than about this. */
const val MAX_EVIDENCE_BUDGET_MS = 10_000L

/** Longest wait for the accessibility events to pause before a capture. */
const val MAX_EVIDENCE_SETTLE_MS = 5_000L

/** Largest picture in a `CapturedEvidence`: with the largest hierarchy it still fits one control frame. */
const val MAX_EVIDENCE_IMAGE_BYTES = 256 * 1024
const val MIN_RUNTIME_IDLE_MS = 1_000L
const val MAX_RUNTIME_IDLE_MS = 300_000L

/**
 * How much longer a parked driver waits than the server that parked it. The server ends an idle
 * driver, under the device lock and with its port forward. The driver's own exit is for a server
 * that is gone, so it must not come first when the server has to wait for the lock.
 */
const val RUNTIME_IDLE_GRACE_MS = 10_000L
val SUPPORTED_CAPABILITIES =
    listOf(
        SCREENSHOT_GEOMETRY_CAPABILITY,
        "artifact.screenshot.v1",
        "diagnostic.hierarchy.v1",
        DEVICE_EVENTS_CAPABILITY,
        EVIDENCE_CAPABILITY,
        "input.key-events.v1",
        "product.probe.v1",
        RUNTIME_PARK_CAPABILITY,
        "synchronization.v1",
    )

fun protocolVersion(
    major: Int,
    minor: Int,
): ProtocolVersion {
    require(major >= 0 && minor >= 0) { "Protocol versions must not be negative" }
    return ProtocolVersion
        .newBuilder()
        .setMajor(major)
        .setMinor(minor)
        .build()
}

operator fun ProtocolVersion.compareTo(other: ProtocolVersion): Int =
    compareValuesBy(this, other, ProtocolVersion::getMajor, ProtocolVersion::getMinor)

/** `3.0`. */
fun ProtocolVersion.render(): String = "$major.$minor"

val PROTOCOL_VERSION_ORDER: Comparator<ProtocolVersion> = compareBy({ it.major }, { it.minor })

enum class FrameType(
    val wireValue: Byte,
) {
    HELLO(1),
    CHALLENGE(2),
    AUTH(3),
    AUTH_RESULT(4),
    REQUEST(5),
    RESPONSE(6),
    CLOSE(7),
    CANCEL(8),
    PING(9),
    PONG(10),
    BLOB_START(11),
    BLOB_CHUNK(12),
    BLOB_END(13),
    PARK_RUNTIME(14),
    RUNTIME_PARKED(15),
    DEVICE_EVENTS(16),
    EVENT_FILTER(17),
    ;

    companion object {
        fun fromWireValue(value: Byte): FrameType =
            entries.firstOrNull { it.wireValue == value }
                ?: throw ProtocolException("Unknown frame type: $value")
    }
}

// Defaults of optional command fields. The driver is the one place they are applied.

const val TAP_DURATION_MS = 50L
const val DEFAULT_TAP_INTERVAL_MS = 100L
const val MAX_TOUCH_SEQUENCE_MS = 30_000L
const val MAX_TAP_COUNT = 100

/** The longest long-press timeout Android offers (Settings › Accessibility › Touch & hold delay, long). */
const val LONG_PRESS_WORST_CASE_MS = 1_500L

/** Duration of all presses and release-to-press gaps; validate count/interval before calling. */
fun multiTapDurationMs(
    count: Int,
    intervalMs: Long,
): Long = count * TAP_DURATION_MS + (count - 1L) * intervalMs

/** How long each press of a [PressKey] stays down: the device's [longPressMs] for `long_press`, `duration_ms`, else none. */
fun keyHoldMs(
    key: io.github.noamcohen48.tap.api.v1.PressKey,
    longPressMs: Long,
): Long =
    when (key.holdCase) {
        io.github.noamcohen48.tap.api.v1.PressKey.HoldCase.LONG_PRESS -> if (key.longPress) longPressMs else 0
        io.github.noamcohen48.tap.api.v1.PressKey.HoldCase.DURATION_MS -> key.durationMs
        else -> 0
    }

/** Duration of all of [key]'s presses and the gaps between them; validate the fields before calling. */
fun keyPressesDurationMs(
    key: io.github.noamcohen48.tap.api.v1.PressKey,
    longPressMs: Long,
): Long {
    val presses = if (key.hasCount()) key.count else 1
    val interval = if (key.hasIntervalMs()) key.intervalMs else DEFAULT_TAP_INTERVAL_MS
    return presses * keyHoldMs(key, longPressMs) + (presses - 1L) * interval
}

/** One key event of a [keyPressPlan]: when, from the first down, and how. */
data class KeyStep(
    val atMs: Long,
    val down: Boolean,
    val repeat: Int = 0,
    val longPress: Boolean = false,
)

/**
 * The key events [key] sends, as a real key would: each press is a down; a press held past
 * [longPressMs] repeats then (repeat 1, marked as the long press) and every [repeatDelayMs] after,
 * as Android's key repeat does; then an up. `long_press` holds for exactly [longPressMs], so its one
 * repeat is the long press. Presses are `interval_ms` apart, release to press.
 */
fun keyPressPlan(
    key: io.github.noamcohen48.tap.api.v1.PressKey,
    longPressMs: Long,
    repeatDelayMs: Long,
): List<KeyStep> {
    require(longPressMs > 0 && repeatDelayMs > 0) { "Key timeouts must be positive" }
    val presses = if (key.hasCount()) key.count else 1
    val interval = if (key.hasIntervalMs()) key.intervalMs else DEFAULT_TAP_INTERVAL_MS
    val hold = keyHoldMs(key, longPressMs)
    val steps = mutableListOf<KeyStep>()
    var start = 0L
    repeat(presses) {
        steps += KeyStep(start, down = true)
        var repeat = 1
        var at = longPressMs
        while (at <= hold) {
            steps += KeyStep(start + at, down = true, repeat = repeat, longPress = repeat == 1)
            repeat++
            at += repeatDelayMs
        }
        steps += KeyStep(start + hold, down = false)
        start += hold + interval
    }
    return steps
}

/** `Swipe`/`Scroll.distance_percent`. */
const val DEFAULT_GESTURE_PERCENT = 80

/** `WaitScreenStable.stable_for_ms`: how long the AUT window must stay unchanged. */
const val DEFAULT_STABLE_FOR_MS = 500L
const val MAX_STABLE_FOR_MS = 30_000L

/** `Count` stops counting here; a screen with more matches reports this value. */
const val MAX_MATCH_COUNT = 1_000

/** Bulk reads reject overflow rather than returning a truncated collection. */
const val MAX_SNAPSHOT_MATCHES = 1_000
const val MAX_SNAPSHOT_LIST_BYTES = 1_048_576

/** Android key codes the host may name symbolically; any non-negative code is accepted. */
const val KEYCODE_HOME = 3
const val KEYCODE_BACK = 4
const val KEYCODE_ENTER = 66

class Frame(
    val type: FrameType,
    val requestId: Long,
    val payload: ByteArray,
) {
    override fun toString(): String = "Frame($type, requestId=$requestId, ${payload.size} bytes)"
}

class ProtocolException(
    message: String,
) : RuntimeException(message)
