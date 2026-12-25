package io.github.noamcohen48.tap.driver

import android.graphics.Point
import android.view.Display
import android.view.MotionEvent
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.protocol.CommandFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Every event of a gesture, its cancel included, goes to the display the gesture was given. */
class PointerGesturesTest {
    private val sent = mutableListOf<Pair<Int, Int>>()
    private var refuse: (Int) -> Boolean = { false }
    private val densityOf = mutableListOf<Int>()
    private val pointer =
        PointerGestures({ _, action, _, displayId ->
            sent += action to displayId
            !refuse(action)
        }) { displayId ->
            densityOf += displayId
            1f
        }

    private val onSecond = { action: Int -> action to SECOND }

    @Test
    fun aDoubleTapStaysOnItsDisplay() {
        var contacts = 0
        pointer.doubleTap(Point(), SECOND) { contacts++ }

        assertEquals(listOf(DOWN, UP, DOWN, UP).map(onSecond), sent)
        assertEquals(2, contacts)
    }

    @Test
    fun aDragStaysOnItsDisplayAndUsesItsDensity() {
        pointer.drag(Point(), Point(), SECOND)

        assertEquals(DOWN to SECOND, sent.first())
        assertEquals(UP to SECOND, sent.last())
        assertEquals(setOf(MOVE to SECOND), sent.drop(1).dropLast(1).toSet())
        assertEquals(listOf(SECOND), densityOf.distinct())
    }

    @Test
    fun countedTapsAndAHoldStayOnTheirDisplay() {
        pointer.multiTap(Point(), SECOND, count = 3, intervalMs = 40) {}
        pointer.hold(Point(), SECOND, durationMs = 1) {}

        assertEquals(List(4) { listOf(DOWN, UP) }.flatten().map(onSecond), sent)
    }

    @Test
    fun aBrokenDragIsCancelledOnItsDisplay() {
        refuse = { it == MOVE }
        val failure = assertThrows(CommandFailure::class.java) { pointer.drag(Point(), Point(), SECOND) }

        assertEquals(ErrorCode.ERR_ACTION_REJECTED, failure.code)
        assertEquals(listOf(DOWN, MOVE, MotionEvent.ACTION_CANCEL).map(onSecond), sent)
    }

    @Test
    fun gesturesOnTheDefaultDisplayStayThere() {
        pointer.doubleTap(Point(), Display.DEFAULT_DISPLAY) {}
        pointer.drag(Point(), Point(), Display.DEFAULT_DISPLAY)

        assertEquals(listOf(DOWN, UP, DOWN, UP, DOWN), sent.take(5).map { it.first })
        assertEquals(setOf(Display.DEFAULT_DISPLAY), sent.map { it.second }.toSet())
    }

    private companion object {
        const val SECOND = 2
        const val DOWN = MotionEvent.ACTION_DOWN
        const val MOVE = MotionEvent.ACTION_MOVE
        const val UP = MotionEvent.ACTION_UP
    }
}
