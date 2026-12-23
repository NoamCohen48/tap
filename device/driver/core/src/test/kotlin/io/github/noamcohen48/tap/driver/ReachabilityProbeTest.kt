package io.github.noamcohen48.tap.driver

import androidx.test.uiautomator.StaleObjectException
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.protocol.ErrorDetail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReachabilityProbeTest {
    private val recycled = mutableListOf<String>()

    private fun read(
        node: String?,
        error: ErrorCode? = null,
        coverOf: (String) -> String? = { null },
    ) = ReachabilityProbe(resolve = { node to error }, coverOf = coverOf, recycle = { recycled += it }).read()

    @Test
    fun oneUncoveredNodeIsReachable() {
        assertEquals(Reach.Reachable, read("title"))
        assertEquals(listOf("title"), recycled)
    }

    @Test
    fun aCoveredNodeSaysWhatCoversIt() {
        assertEquals(Reach.Covered("covered by a sheet"), read("title") { "covered by a sheet" })
        assertEquals(listOf("title"), recycled)
    }

    @Test
    fun noNodeAndSeveralNodesAreToldApart() {
        assertEquals(Reach.Missing, read(null, ErrorCode.ERR_NOT_FOUND))
        assertEquals(Reach.Ambiguous, read(null, ErrorCode.ERR_AMBIGUOUS))
    }

    @Test
    fun aStaleReadIsUnknownAndStillRecyclesTheNode() {
        assertNull(read("title") { throw StaleObjectException() })
        assertEquals(listOf("title"), recycled)
        assertNull(ReachabilityProbe<String>({ throw StaleObjectException() }, { null }, {}).read())
    }

    @Test
    fun aTimeoutReportsTheLastRead() {
        val covered = reachableTimeout(Reach.Covered("covered by a sheet")) { error("not counted") }
        assertEquals(ErrorCode.ERR_WAIT_TIMEOUT, covered.code)
        assertEquals(ErrorDetail.OBSCURED, covered.detail)
        assertEquals("covered by a sheet", covered.message)
        assertEquals(ErrorDetail.NO_MATCH, reachableTimeout(Reach.Missing) { error("not counted") }.detail)
        val ambiguous = reachableTimeout(Reach.Ambiguous) { 2 }
        assertEquals(ErrorDetail.AMBIGUOUS, ambiguous.detail)
        assertEquals(2, ambiguous.matchCount)
        assertNull(reachableTimeout(null) { error("not counted") }.detail)
    }
}
