package io.github.noamcohen48.tap.driver

import android.app.UiAutomation
import android.graphics.Point
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.protocol.CommandFailure
import io.github.noamcohen48.tap.protocol.ErrorDetail
import kotlin.math.hypot
import kotlin.math.roundToLong

/**
 * Single-finger gestures at points the caller already checked (tap, long tap, double tap, drag),
 * injected as touchscreen finger events on the display the caller names ([TouchDisplays]), the
 * way AndroidX `GestureController` injects them: without waiting for the app to handle each event, so a
 * stalled main thread cannot hold the command past its deadline. Each is one timed sequence: it
 * starts after the caller passed the mutation gate and always ends with the finger lifted (or
 * the stream cancelled) before returning; when even that is refused, the command says so.
 */
internal class PointerGestures(
    private val injector: TouchInjector,
    private val density: (Int) -> Float,
) {
    /** One tap at [point]. */
    fun tap(point: Point, displayId: Int, pace: Pace, onDown: (Long) -> Unit) = stroke(listOf(point), displayId, pace, holdMs = pace.tapMs, onDown = onDown)

    /** A physical press with an explicitly selected duration. */
    fun hold(point: Point, displayId: Int, pace: Pace, durationMs: Long, onDown: (Long) -> Unit) =
        stroke(listOf(point), displayId, pace, holdMs = durationMs, onDown = onDown)

    /** One bounded sequence at an already validated point; never re-resolves or retries. */
    fun multiTap(point: Point, displayId: Int, pace: Pace, count: Int, intervalMs: Long, onDown: (Long) -> Unit) {
        repeat(count) { index ->
            if (index > 0) SystemClock.sleep(intervalMs)
            stroke(listOf(point), displayId, pace, holdMs = pace.tapMs, partial = index > 0, onDown = onDown)
        }
    }

    /** A press at [point] held 1.5 × the system long-press timeout, as AndroidX `longClick`. */
    fun longTap(point: Point, displayId: Int, pace: Pace, onDown: (Long) -> Unit) = hold(point, displayId, pace, LONG_PRESS_MS, onDown)

    /** Two taps at [point], the second inside Android's double-tap window. */
    fun doubleTap(point: Point, displayId: Int, pace: Pace, onDown: (Long) -> Unit) {
        multiTap(point, displayId, pace, count = 2, intervalMs = DOUBLE_TAP_GAP_MS, onDown = onDown)
    }

    /** One controlled scroll. Keep the finger still before lifting to avoid a fling. */
    fun scroll(from: Point, to: Point, displayId: Int, pace: Pace) {
        val distance = hypot((to.x - from.x).toDouble(), (to.y - from.y).toDouble())
        val duration = (distance * 1000 / (pace.scrollDpPerS * density(displayId))).roundToLong()
        val steps = (duration / FRAME_MS).coerceAtLeast(1)
        val path = (0..steps).map { interpolate(from, to, it.toFloat() / steps) }
        val stepMs = duration / steps
        stroke(path, displayId, pace, holdMs = stepMs, stepMs = stepMs, endHoldMs = pace.scrollHoldMs - stepMs)
    }

    /**
     * Presses [from] until the press is a long press (1.5 × the system long-press timeout, as
     * AndroidX `longClick`), moves to [to] at [DRAG_SPEED_DP_PER_S], holds there so drop targets
     * see the finger arrive, and lifts.
     */
    fun drag(
        from: Point,
        to: Point,
        displayId: Int,
        pace: Pace,
    ) {
        val distance = hypot((to.x - from.x).toDouble(), (to.y - from.y).toDouble())
        val moveMs = (distance / (DRAG_SPEED_DP_PER_S * density(displayId)) * 1000).roundToLong().coerceIn(MIN_MOVE_MS, MAX_MOVE_MS)
        val steps = (moveMs / FRAME_MS).coerceAtLeast(1)
        val path = (0..steps).map { i -> interpolate(from, to, i.toFloat() / steps) }
        stroke(
            path,
            displayId,
            pace,
            holdMs = LONG_PRESS_MS,
            stepMs = moveMs / steps,
            endHoldMs = DROP_HOLD_MS,
        )
    }

    /**
     * Down at the first point, [holdMs], moves through the rest [stepMs] apart, [endHoldMs] at the
     * last, up there. [partial]: an earlier stroke of the same gesture already reached the screen.
     */
    private fun stroke(
        path: List<Point>,
        displayId: Int,
        pace: Pace,
        holdMs: Long,
        stepMs: Long = 0,
        endHoldMs: Long = 0,
        partial: Boolean = false,
        onDown: ((Long) -> Unit)? = null,
    ) {
        fun inject(
            downTime: Long,
            action: Int,
            point: Point,
        ) = injector.inject(downTime, action, point, displayId, pace.awaitsAnimations)

        val contactNs = System.nanoTime()
        val downTime = SystemClock.uptimeMillis()
        if (!inject(downTime, MotionEvent.ACTION_DOWN, path.first())) {
            // Refused by the input system, so nothing is down; the cancel is only a safeguard.
            inject(downTime, MotionEvent.ACTION_CANCEL, path.first())
            throw CommandFailure(
                ErrorCode.ERR_ACTION_REJECTED,
                if (partial) ErrorDetail.PARTIAL_INPUT else null,
                "The touch was not injected",
            )
        }
        var last = path.first()
        try {
            onDown?.invoke(contactNs)
            SystemClock.sleep(holdMs)
            for (point in path.drop(1)) {
                check(inject(downTime, MotionEvent.ACTION_MOVE, point)) { "A move was not injected" }
                last = point
                SystemClock.sleep(stepMs)
            }
            if (endHoldMs > 0) {
                SystemClock.sleep(endHoldMs)
                check(inject(downTime, MotionEvent.ACTION_MOVE, last)) { "A move was not injected" }
            }
            check(inject(downTime, MotionEvent.ACTION_UP, last)) { "The release was not injected" }
        } catch (failure: IllegalStateException) {
            throw brokenStroke(failure.message) { inject(downTime, MotionEvent.ACTION_CANCEL, last) }
        }
    }

    private fun interpolate(
        from: Point,
        to: Point,
        t: Float,
    ): Point = Point(from.x + ((to.x - from.x) * t).toInt(), from.y + ((to.y - from.y) * t).toInt())

    private companion object {
        /** AndroidX `Gestures.LONG_PRESS_DURATION_MS`: well past the long-press timeout. */
        val LONG_PRESS_MS: Long get() = (ViewConfiguration.getLongPressTimeout() * 1.5f).toLong()

        /** Inside the double-tap window: more than its 40 ms minimum, well under its 300 ms timeout. */
        const val DOUBLE_TAP_GAP_MS = 100L

        /** AndroidX `UiObject2` default drag speed. */
        const val DRAG_SPEED_DP_PER_S = 2_500.0
        const val MIN_MOVE_MS = 300L
        const val MAX_MOVE_MS = 2_000L
        const val FRAME_MS = 16L

        /** Drop targets typically react to the finger arriving (drag-enter) before the release. */
        const val DROP_HOLD_MS = 300L
    }
}

/** Injects one event of a single finger on a display; false when it was not injected. */
internal fun interface TouchInjector {
    fun inject(
        downTime: Long,
        action: Int,
        point: Point,
        displayId: Int,
        awaitAnimations: Boolean,
    ): Boolean
}

internal class FingerInjector(
    private val uiAutomation: () -> UiAutomation,
) : TouchInjector {
    override fun inject(
        downTime: Long,
        action: Int,
        point: Point,
        displayId: Int,
        awaitAnimations: Boolean,
    ): Boolean {
        // A new PointerProperties has id INVALID_POINTER_ID (-1), which the input system refuses.
        val properties =
            MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        val coordinates =
            MotionEvent.PointerCoords().apply {
                x = point.x.toFloat()
                y = point.y.toFloat()
                pressure = 1f
                size = 1f
            }
        // As AndroidX GestureController: a finger, 1 × 1 precision, touchscreen source.
        val event =
            MotionEvent.obtain(
                downTime, SystemClock.uptimeMillis(), action, 1, arrayOf(properties), arrayOf(coordinates),
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
        return try {
            EventDisplay.set(event, displayId) && uiAutomation().inject(event, sync = false, awaitAnimations)
        } finally {
            event.recycle()
        }
    }
}

/**
 * Lifts the finger of a stroke that broke off for [reason] with [cancel] (true = injected), and
 * returns what the command reports: a partial gesture, or `INDETERMINATE` when the finger may
 * still be down, since the device then takes the next touch for part of this one.
 */
internal fun brokenStroke(
    reason: String?,
    cancel: () -> Boolean,
): CommandFailure {
    repeat(CANCEL_ATTEMPTS) {
        if (cancel()) return CommandFailure(ErrorCode.ERR_ACTION_REJECTED, ErrorDetail.PARTIAL_INPUT, "$reason; the gesture was cancelled")
    }
    return CommandFailure(ErrorCode.ERR_INDETERMINATE, ErrorDetail.POINTER_RELEASE_FAILED, "$reason; the touch may still be down")
}

/** As often as a stuck key is released ([PressedKeys]). */
private const val CANCEL_ATTEMPTS = 3
