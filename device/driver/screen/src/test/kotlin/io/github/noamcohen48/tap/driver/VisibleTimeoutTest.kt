package io.github.noamcohen48.tap.driver

import io.github.noamcohen48.tap.protocol.ErrorDetail
import org.junit.Assert.assertEquals
import org.junit.Test

class VisibleTimeoutTest {
    @Test
    fun theLastCountSaysWhyTheWaitTimedOut() {
        assertEquals(ErrorDetail.NO_MATCH, visibleTimeoutDetail(0))
        assertEquals("STABILITY_NOT_REACHED", visibleTimeoutDetail(1))
        assertEquals(ErrorDetail.AMBIGUOUS, visibleTimeoutDetail(2))
    }
}
