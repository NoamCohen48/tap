package io.github.noamcohen48.tap.companion

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DriveLinksTest {
    @Test
    fun wazeDestinationIsOneParameterAndDoesNotStartGuidance() = runBlocking<Unit> {
        val uri = DriveLinks.waze(" Main & 2nd #3?navigate=yes ")
        assertEquals("waze.com", uri.host)
        assertEquals("/ul", uri.path)
        assertEquals("q=Main%20%26%202nd%20%233%3Fnavigate%3Dyes&utm_source=tap_companion", uri.rawQuery)
        assertEquals(null, uri.fragment)
    }

    @Test
    fun browserSearchKeepsUnicodeAndPlusSigns() = runBlocking<Unit> {
        assertEquals("q=%D7%A1%D7%95%D7%A4%D7%A8%20%2B%20parking", DriveLinks.search("סופר + parking").rawQuery)
    }

    @Test
    fun blankQueriesAreRejected() = runBlocking<Unit> {
        assertThrows(IllegalArgumentException::class.java) { DriveLinks.waze(" ") }
        assertThrows(IllegalArgumentException::class.java) { DriveLinks.search("") }
    }
}
