package io.github.noamcohen48.tap.driver

import android.view.accessibility.AccessibilityNodeInfo
import io.github.noamcohen48.tap.api.v1.Direction
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.driver.engine.CommandContext
import io.github.noamcohen48.tap.protocol.CommandFailure
import io.github.noamcohen48.tap.protocol.ErrorDetail

/*
 * Helpers shared by the command groups (gestures, text input, waits, scrolling, artifacts).
 */

fun CommandContext.elapsed(): Long = nowMs() - acceptedAtMs

/** Pre-mutation resolution; `NOT_FOUND`/`AMBIGUOUS` here still promise no input. */
fun ElementAccess.resolveTarget(
    target: CompiledSelector,
    aim: InputAim? = null,
): ScreenElement {
    val resolved = resolve(target, aim?.let { it::ambiguous })
    return resolved.element ?: throw CommandFailure(requireNotNull(resolved.errorCode))
}

/**
 * A target that resolved before the mutation but not after it. `NOT_FOUND`/`AMBIGUOUS`
 * promise no mutation, so post-mutation cardinality failures report `STALE_DURING_COMMAND`
 * with the cardinality ([resolutionError]) as detail.
 */
fun staleTarget(
    resolutionError: ErrorCode,
    message: String? = null,
): CommandFailure =
    CommandFailure(
        ErrorCode.ERR_STALE_DURING_COMMAND,
        detail =
            when (resolutionError) {
                ErrorCode.ERR_AMBIGUOUS -> ErrorDetail.TARGET_AMBIGUOUS
                else -> ErrorDetail.TARGET_GONE
            },
        message = message,
    )

fun staleTarget(
    resolution: ElementAccess.Resolution,
    message: String? = null,
): CommandFailure = staleTarget(requireNotNull(resolution.errorCode), message)

/**
 * A `StaleElementException`: Android could not refresh a node the command resolved (its view
 * was detached or replaced). Before the mutation gate nothing was sent, so it is
 * `STALE_BEFORE_INPUT`, which a caller may retry with a fresh lookup; after it the input may
 * have started, so it is `STALE_DURING_COMMAND` / `TARGET_GONE`.
 */
fun staleElement(mutationStarted: Boolean): CommandFailure =
    if (mutationStarted) {
        staleTarget(ErrorCode.ERR_NOT_FOUND, "The target went stale after the input started")
    } else {
        CommandFailure(ErrorCode.ERR_STALE_BEFORE_INPUT, message = "The target went stale before any input")
    }

/**
 * Runs [block], turning a `StaleElementException` into [staleElement] by whether the mutation gate
 * had opened when it was thrown ([mutationStarted] is read then, not before).
 */
inline fun <T> mappingStaleElements(
    mutationStarted: () -> Boolean,
    block: () -> T,
): T =
    try {
        block()
    } catch (_: StaleElementException) {
        throw staleElement(mutationStarted())
    }

/** Where a finger or the content moves. */
enum class ScreenDirection {
    UP,
    DOWN,
    LEFT,
    RIGHT,
    ;

    val opposite: ScreenDirection
        get() =
            when (this) {
                UP -> DOWN
                DOWN -> UP
                LEFT -> RIGHT
                RIGHT -> LEFT
            }
}

/** Validation already rejected an unspecified or unknown direction where one is required. */
fun screenDirection(direction: Direction): ScreenDirection =
    when (direction) {
        Direction.DIR_UP -> ScreenDirection.UP
        Direction.DIR_DOWN -> ScreenDirection.DOWN
        Direction.DIR_LEFT -> ScreenDirection.LEFT
        Direction.DIR_RIGHT -> ScreenDirection.RIGHT
        Direction.DIR_UNSPECIFIED, Direction.UNRECOGNIZED ->
            throw CommandFailure(ErrorCode.ERR_INVALID_REQUEST, message = "A direction is required")
    }

/** A wire `distance_percent` (0–100) as a fraction. */
fun fraction(distancePercent: Int): Float = distancePercent / 100f

/** Recycles [element], ignoring an already recycled or stale object. */
fun recycleQuietly(element: ScreenElement) {
    try {
        element.recycle()
    } catch (_: RuntimeException) {
        // Already recycled; nothing to release.
    }
}

/** Recycles a raw node info (a no-op from API 33), ignoring one that was already recycled. */
@Suppress("DEPRECATION")
fun recycleQuietly(node: AccessibilityNodeInfo) {
    try {
        node.recycle()
    } catch (_: IllegalStateException) {
        // Already recycled.
    }
}
