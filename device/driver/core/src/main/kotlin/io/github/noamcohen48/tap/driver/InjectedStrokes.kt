package io.github.noamcohen48.tap.driver

import android.app.UiAutomation
import android.graphics.Point
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.protocol.CommandFailure
import io.github.noamcohen48.tap.protocol.ErrorDetail

/**
 * Strokes as touchscreen finger events, injected one by one the way AndroidX `GestureController` does:
 * without waiting for the app to handle each event, so a stalled main thread cannot hold the command past
 * its deadline.
 */
internal class InjectedStrokes(
    private val injector: TouchInjector,
) : StrokePlayer {
    override fun play(
        stroke: FingerStroke,
        displayId: Int,
        awaitAnimations: Boolean,
        partial: Boolean,
        onDown: ((Long) -> Unit)?,
    ) {
        val path = stroke.path

        fun inject(
            downTime: Long,
            action: Int,
            point: Point,
        ) = injector.inject(downTime, action, point, displayId, awaitAnimations)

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
            SystemClock.sleep(stroke.holdMs)
            for (point in path.drop(1)) {
                check(inject(downTime, MotionEvent.ACTION_MOVE, point)) { "A move was not injected" }
                last = point
                SystemClock.sleep(stroke.stepMs)
            }
            if (stroke.endHoldMs > 0) {
                SystemClock.sleep(stroke.endHoldMs)
                check(inject(downTime, MotionEvent.ACTION_MOVE, last)) { "A move was not injected" }
            }
            check(inject(downTime, MotionEvent.ACTION_UP, last)) { "The release was not injected" }
        } catch (failure: IllegalStateException) {
            throw brokenStroke(failure.message) { inject(downTime, MotionEvent.ACTION_CANCEL, last) }
        }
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
