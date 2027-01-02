package io.github.noamcohen48.tap.driver

import android.graphics.Point
import android.os.SystemClock
import android.view.ViewConfiguration
import kotlin.math.hypot
import kotlin.math.roundToLong

/**
 * Single-finger gestures at points the caller already checked (tap, long tap, double tap, drag), as
 * strokes on the display the caller names ([TouchDisplays]) that a [StrokePlayer] puts on the screen.
 */
class PointerGestures(
    private val player: StrokePlayer,
    private val density: (Int) -> Float,
) {
    /** One tap at [point]. */
    fun tap(point: Point, displayId: Int, pace: Pace, onDown: (Long) -> Unit) = stroke(listOf(point), displayId, pace, holdMs = pace.tapMs, onDown = onDown)

    /** A physical press with an explicitly selected duration. */
    fun hold(point: Point, displayId: Int, pace: Pace, durationMs: Long, onDown: (Long) -> Unit) =
        stroke(listOf(point), displayId, pace, holdMs = durationMs, onDown = onDown)

    /** One bounded sequence at an already validated point; never re-resolves or retries. */
    fun multiTap(point: Point, displayId: Int, pace: Pace, count: Int, intervalMs: Long, onDown: (Long) -> Unit) {
        player.playTimes(FingerStroke(listOf(point), holdMs = pace.tapMs), count, intervalMs, displayId, pace.awaitsAnimations, onDown)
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

    private fun stroke(
        path: List<Point>,
        displayId: Int,
        pace: Pace,
        holdMs: Long,
        stepMs: Long = 0,
        endHoldMs: Long = 0,
        onDown: ((Long) -> Unit)? = null,
    ) = player.play(FingerStroke(path, holdMs, stepMs, endHoldMs), displayId, pace.awaitsAnimations, partial = false, onDown)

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

/**
 * One finger: down at the first point of [path], still for [holdMs], through the other points [stepMs]
 * apart, still for [endHoldMs] at the last one, and up there.
 */
class FingerStroke(
    val path: List<Point>,
    val holdMs: Long,
    val stepMs: Long = 0,
    val endHoldMs: Long = 0,
)

/**
 * Puts a [FingerStroke] on the screen. It starts after the caller passed the mutation gate, and before it
 * returns the finger is lifted or the touch cancelled; when even that fails, the command says so.
 */
fun interface StrokePlayer {
    /** [partial]: an earlier stroke of the same gesture already reached the screen. [onDown] gets `System.nanoTime` of the contact. */
    fun play(
        stroke: FingerStroke,
        displayId: Int,
        awaitAnimations: Boolean,
        partial: Boolean,
        onDown: ((Long) -> Unit)?,
    )

    /** [stroke] [count] times, each [gapMs] after the finger lifted. Part of it may have happened when this fails. */
    fun playTimes(stroke: FingerStroke, count: Int, gapMs: Long, displayId: Int, awaitAnimations: Boolean, onDown: (Long) -> Unit) =
        repeat(count) { index ->
            if (index > 0) SystemClock.sleep(gapMs)
            play(stroke, displayId, awaitAnimations, partial = index > 0, onDown)
        }
}
