package io.github.noamcohen48.tap.companion.control

import android.graphics.Point
import io.github.noamcohen48.tap.driver.FingerStroke
import org.junit.Assert.assertEquals
import org.junit.Test

class StrokePartsTest {
    private val line = List(5) { Point() }

    @Test
    fun aPressIsOneStillPart() = assertEquals(listOf(1 to 700L), parts(FingerStroke(line.take(1), holdMs = 600, endHoldMs = 100)))

    @Test
    fun aDragRestsAtBothEnds() =
        assertEquals(listOf(1 to 600L, 5 to 80L, 1 to 300L), parts(FingerStroke(line, holdMs = 600, stepMs = 20, endHoldMs = 300)))

    @Test
    fun aRestShorterThanAFrameIsLeftOut() = assertEquals(listOf(5 to 20L), parts(FingerStroke(line, holdMs = 16, stepMs = 5)))

    private fun parts(stroke: FingerStroke) = stroke.parts().map { it.points.size to it.ms }
}
