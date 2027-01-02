package io.github.noamcohen48.tap.driver

import io.github.noamcohen48.tap.api.v1.Direction
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.protocol.CommandFailure
import io.github.noamcohen48.tap.protocol.ErrorDetail
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class CommandSupportTest {
    @Test
    fun wireDirectionsMapOntoUiAutomator() {
        assertEquals(ScreenDirection.UP, screenDirection(Direction.DIR_UP))
        assertEquals(ScreenDirection.DOWN, screenDirection(Direction.DIR_DOWN))
        assertEquals(ScreenDirection.LEFT, screenDirection(Direction.DIR_LEFT))
        assertEquals(ScreenDirection.RIGHT, screenDirection(Direction.DIR_RIGHT))
    }

    @Test
    fun anUnspecifiedDirectionIsAnInvalidRequest() {
        try {
            screenDirection(Direction.DIR_UNSPECIFIED)
            fail("expected INVALID_REQUEST")
        } catch (failure: CommandFailure) {
            assertEquals(ErrorCode.ERR_INVALID_REQUEST, failure.code)
        }
    }

    @Test
    fun postMutationCardinalityFailuresAreStaleWithTheCardinalityAsDetail() {
        val gone = staleTarget(ErrorCode.ERR_NOT_FOUND)
        val ambiguous = staleTarget(ErrorCode.ERR_AMBIGUOUS, "moved")

        assertEquals(ErrorCode.ERR_STALE_DURING_COMMAND, gone.code)
        assertEquals(ErrorDetail.TARGET_GONE, gone.detail)
        assertEquals(ErrorCode.ERR_STALE_DURING_COMMAND, ambiguous.code)
        assertEquals(ErrorDetail.TARGET_AMBIGUOUS, ambiguous.detail)
        assertEquals("moved", ambiguous.remoteMessage)
    }

    @Test
    fun aStaleNodeIsRetryableOnlyBeforeTheMutationGate() {
        val before = staleElement(mutationStarted = false)
        val after = staleElement(mutationStarted = true)

        assertEquals(ErrorCode.ERR_STALE_BEFORE_INPUT, before.code)
        assertEquals(null, before.detail)
        assertEquals(ErrorCode.ERR_STALE_DURING_COMMAND, after.code)
        assertEquals(ErrorDetail.TARGET_GONE, after.detail)
    }

    @Test
    fun aStaleExceptionIsMappedByTheGateStateWhenItIsThrown() {
        var gateOpen = false
        fun staleCode(openGateFirst: Boolean): CommandFailure =
            try {
                mappingStaleElements({ gateOpen }) {
                    if (openGateFirst) gateOpen = true
                    throw StaleElementException()
                }
                fail("expected a failure")
                error("unreachable")
            } catch (failure: CommandFailure) {
                failure
            }

        assertEquals(ErrorCode.ERR_STALE_BEFORE_INPUT, staleCode(openGateFirst = false).code)
        val after = staleCode(openGateFirst = true)
        assertEquals(ErrorCode.ERR_STALE_DURING_COMMAND, after.code)
        assertEquals(ErrorDetail.TARGET_GONE, after.detail)
        assertEquals("done", mappingStaleElements({ gateOpen }) { "done" })
    }

    @Test
    fun distancePercentIsAFraction() {
        assertEquals(0.8f, fraction(80), 0f)
    }
}
