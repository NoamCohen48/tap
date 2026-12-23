package io.github.noamcohen48.tap.driver

import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.protocol.ErrorDetail
import org.junit.Assert.assertEquals
import org.junit.Test

class BrokenStrokeTest {
    @Test
    fun aLiftedFingerIsAPartialGesture() {
        var attempts = 0
        val failure = brokenStroke("A move was not injected") { ++attempts == 2 }

        assertEquals(ErrorCode.ERR_ACTION_REJECTED, failure.code)
        assertEquals(ErrorDetail.PARTIAL_INPUT, failure.detail)
        assertEquals(2, attempts)
    }

    @Test
    fun aFingerThatStaysDownIsIndeterminate() {
        var attempts = 0
        val failure = brokenStroke("The release was not injected") { attempts++; false }

        assertEquals(ErrorCode.ERR_INDETERMINATE, failure.code)
        assertEquals(ErrorDetail.POINTER_RELEASE_FAILED, failure.detail)
        assertEquals(3, attempts)
    }
}
