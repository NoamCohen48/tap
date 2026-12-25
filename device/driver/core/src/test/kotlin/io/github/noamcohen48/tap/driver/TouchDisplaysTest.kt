package io.github.noamcohen48.tap.driver

import android.view.Display
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.protocol.CommandFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchDisplaysTest {
    @Test
    fun theDefaultDisplayNeedsNoRouting() {
        assertEquals(Display.DEFAULT_DISPLAY, touchDisplay(Display.DEFAULT_DISPLAY, { true }) { error("Not asked") })
    }

    @Test
    fun anotherDisplayIsUsedWhenEventsCanNameIt() {
        assertEquals(2, touchDisplay(2, { error("Not asked") }) { it == 2 })
    }

    @Test
    fun anotherDisplayIsRefusedWhenEventsCannotNameIt() {
        assertUnsupported { touchDisplay(2, { true }) { false } }
    }

    @Test
    fun anUnknownDisplayIsNotTakenForTheDefaultOne() {
        assertUnsupported { touchDisplay(Display.DEFAULT_DISPLAY, { false }) { true } }
    }

    @Test
    fun aDragStaysOnOneDisplay() {
        requireSameDisplay(0, 0)
        requireSameDisplay(2, 2)
        val message = assertUnsupported { requireSameDisplay(0, 2) }
        assertTrue(message, "source is on display 0" in message && "destination on display 2" in message)
        assertUnsupported { requireSameDisplay(2, 0) }
    }

    private fun assertUnsupported(block: () -> Unit): String {
        val failure = assertThrows(CommandFailure::class.java) { block() }
        assertEquals(ErrorCode.ERR_UNSUPPORTED, failure.code)
        return failure.message.orEmpty()
    }
}
