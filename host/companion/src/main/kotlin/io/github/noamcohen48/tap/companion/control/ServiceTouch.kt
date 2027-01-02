package io.github.noamcohen48.tap.companion.control

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.GestureDescription.StrokeDescription
import android.graphics.Path
import android.graphics.Point
import android.os.SystemClock
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.driver.ElementTouch
import io.github.noamcohen48.tap.driver.FingerStroke
import io.github.noamcohen48.tap.driver.PointerGestures
import io.github.noamcohen48.tap.driver.ScreenDirection
import io.github.noamcohen48.tap.driver.ScreenElement
import io.github.noamcohen48.tap.driver.StrokePlayer
import io.github.noamcohen48.tap.driver.TouchPoints
import io.github.noamcohen48.tap.protocol.CommandFailure
import io.github.noamcohen48.tap.protocol.ErrorDetail
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.hypot

/** One part of a [FingerStroke]: along [points] in [ms], or still when there is only one. */
internal data class StrokePart(val points: List<Point>, val ms: Long)

/** Android moves a finger evenly along one path, so a stroke that rests first or last has a part for each. */
internal fun FingerStroke.parts(): List<StrokePart> {
    if (path.size == 1) return listOf(StrokePart(path, holdMs + endHoldMs))
    return listOf(
        StrokePart(path.take(1), holdMs),
        StrokePart(path, stepMs * (path.size - 1)),
        StrokePart(path.takeLast(1), endHoldMs),
    ).filterIndexed { index, part -> index == 1 || part.ms > FRAME_MS }
}

/** Touches through `dispatchGesture`. It blocks until Android says that they ended, so never call it on the main thread. */
internal class DispatchedTouch(private val service: AccessibilityService) : StrokePlayer {
    override fun play(stroke: FingerStroke, displayId: Int, awaitAnimations: Boolean, partial: Boolean, onDown: ((Long) -> Unit)?) {
        val parts = stroke.parts()
        var last: StrokeDescription? = null
        parts.forEachIndexed { index, part ->
            val goesOn = index < parts.lastIndex
            val path = path(part.points)
            val ms = part.ms.coerceAtLeast(1)
            val next = last?.continueStroke(path, 0, ms, goesOn) ?: StrokeDescription(path, 0, ms, goesOn)
            last = next
            val until = SystemClock.uptimeMillis() + ms
            dispatch(listOf(next), ms, touched = partial || index > 0) { if (index == 0) onDown?.invoke(System.nanoTime()) }
            // A finger that rests sends nothing, so Android calls a part done at its last movement.
            if (goesOn) SystemClock.sleep((until - SystemClock.uptimeMillis()).coerceAtLeast(0))
        }
    }

    /** As one gesture, since Android says too late that a tap ended to start the next one in time. */
    override fun playTimes(stroke: FingerStroke, count: Int, gapMs: Long, displayId: Int, awaitAnimations: Boolean, onDown: (Long) -> Unit) {
        val path = path(stroke.path.take(1))
        val every = stroke.holdMs + gapMs
        (0 until count).chunked(GestureDescription.getMaxStrokeCount()).forEachIndexed { index, taps ->
            if (index > 0) SystemClock.sleep(gapMs)
            val strokes = List(taps.size) { StrokeDescription(path, it * every, stroke.holdMs) }
            dispatch(strokes, taps.size * every, touched = index > 0) {
                val first = System.nanoTime()
                taps.indices.forEach { onDown(first + it * every * 1_000_000) }
            }
        }
    }

    /** Several fingers at once, each from one point to another. */
    fun together(fingers: List<Pair<Point, Point>>, ms: Long) =
        dispatch(fingers.map { (from, to) -> StrokeDescription(path(listOf(from, to)), 0, ms) }, ms, touched = false)

    /** [touched]: a finger already reached the screen for this command. */
    private fun dispatch(strokes: List<StrokeDescription>, ms: Long, touched: Boolean, onSent: () -> Unit = {}) {
        val ended = ArrayBlockingQueue<Boolean>(1)
        val callback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gesture: GestureDescription?) { ended.offer(true) }
            override fun onCancelled(gesture: GestureDescription?) { ended.offer(false) }
        }
        val gesture = GestureDescription.Builder().apply { strokes.forEach(::addStroke) }.build()
        if (!service.dispatchGesture(gesture, callback, null)) {
            if (touched) throw CommandFailure(ErrorCode.ERR_INDETERMINATE, ErrorDetail.POINTER_RELEASE_FAILED, "Android stopped taking the touch; it may still be down")
            throw CommandFailure(ErrorCode.ERR_ACTION_REJECTED, message = "Android did not take the touch")
        }
        onSent()
        when (ended.poll(ms + ANSWER_MS, TimeUnit.MILLISECONDS)) {
            true -> Unit
            false -> throw CommandFailure(
                ErrorCode.ERR_ACTION_REJECTED, ErrorDetail.PARTIAL_INPUT,
                "Android cancelled the touch, as it does when someone touches the screen",
            )
            null -> throw CommandFailure(ErrorCode.ERR_INDETERMINATE, ErrorDetail.POINTER_RELEASE_FAILED, "Android did not say whether the touch ended")
        }
    }

    private fun path(points: List<Point>) = Path().apply {
        moveTo(points.first().x.toFloat(), points.first().y.toFloat())
        points.drop(1).forEach { lineTo(it.x.toFloat(), it.y.toFloat()) }
    }

    private companion object {
        const val ANSWER_MS = 3_000L
    }
}

/** The same paths and speeds as UiAutomator's swipe, fling and pinch. */
internal class ServiceElementTouch(
    private val touch: DispatchedTouch,
    private val density: (Int) -> Float,
) : ElementTouch(PointerGestures(touch, density)) {
    override fun swipe(element: ScreenElement, finger: ScreenDirection, fraction: Float) = move(element, finger, fraction, SWIPE_DP_PER_S)

    override fun fling(element: ScreenElement, finger: ScreenDirection) = move(element, finger, 1f, FLING_DP_PER_S)

    override fun pinch(element: ScreenElement, open: Boolean, fraction: Float) {
        val fingers = TouchPoints.pinchPaths(element, open, fraction)
        touch.together(fingers, fingers.maxOf { (from, to) -> duration(element, from, to, PINCH_DP_PER_S) })
    }

    private fun move(element: ScreenElement, finger: ScreenDirection, fraction: Float, speed: Int) {
        val (from, to) = TouchPoints.scrollPath(element, finger.opposite, fraction)
        val stroke = FingerStroke(listOf(from, to), holdMs = 0, stepMs = duration(element, from, to, speed))
        touch.play(stroke, element.displayId, awaitAnimations = false, partial = false, onDown = null)
    }

    private fun duration(element: ScreenElement, from: Point, to: Point, dpPerS: Int): Long {
        val distance = hypot((to.x - from.x).toDouble(), (to.y - from.y).toDouble())
        return (distance * 1000 / (dpPerS * density(element.displayId))).toLong().coerceAtLeast(FRAME_MS)
    }

    private companion object {
        const val SWIPE_DP_PER_S = 5_000
        const val FLING_DP_PER_S = 7_500
        const val PINCH_DP_PER_S = 1_000
    }
}

private const val FRAME_MS = 16L
