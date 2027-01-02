package io.github.noamcohen48.tap.driver

import android.graphics.Point
import io.github.noamcohen48.tap.api.v1.Tap

/**
 * The touches [GestureCommands] makes on an element it resolved and checked. Most are [pointer] strokes;
 * the rest differ in how the platform puts them on the screen.
 */
abstract class ElementTouch(
    val pointer: PointerGestures,
) {
    open fun tap(element: ScreenElement, point: Point, pace: Pace, onDown: (Long) -> Unit) =
        pointer.tap(point, element.displayId, pace, onDown)

    open fun longTap(element: ScreenElement, point: Point, pace: Pace, onDown: (Long) -> Unit) =
        pointer.longTap(point, element.displayId, pace, onDown)

    /** Moves the content towards [direction] by [fraction] of the element, the finger going from [start] to [end]. */
    open fun scroll(element: ScreenElement, start: Point, end: Point, direction: ScreenDirection, fraction: Float, pace: Pace) =
        pointer.scroll(start, end, element.displayId, pace)

    /** The finger goes towards [finger] by [fraction] of the element, from [TouchPoints.swipeStart]. */
    abstract fun swipe(element: ScreenElement, finger: ScreenDirection, fraction: Float)

    /** A swipe across the whole element, fast enough to leave its content moving. */
    abstract fun fling(element: ScreenElement, finger: ScreenDirection)

    /** Two fingers on the diagonal of the element, apart when [open], by [fraction] of the way to its centre. */
    abstract fun pinch(element: ScreenElement, open: Boolean, fraction: Float)
}

/** Lets a test of the driver itself step in around a tap; see `FaultHooks`. */
interface TapHooks {
    /** Executor: a `tap` passed the mutation gate and is about to click. */
    fun beforeTapClick(
        command: Tap,
        requestId: Long,
    ) {}

    /** Executor: a `tap` clicked; its result is definitive. */
    fun afterTapClick(
        command: Tap,
        requestId: Long,
    ) {}

    companion object {
        val NONE: TapHooks = object : TapHooks {}
    }
}
