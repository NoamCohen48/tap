package io.github.noamcohen48.tap.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppAccessTest {
    @Test
    fun allAppsIncludesAppsInstalledLater() {
        assertTrue(AppAccess.ALL.allows("installed.later"))
    }

    @Test
    fun turningOneAppOffKeepsTheRest() {
        val access = AppAccess.ALL.with("bank", allowed = false)
        assertFalse(access.allows("bank"))
        assertTrue(access.allows("maps"))
        assertTrue(access.granted)
        assertEquals(AppAccess.ALL, access.with("bank", allowed = true))
    }

    @Test
    fun withoutAllAppsOnlyTheChosenOnesAreAllowed() {
        val access = AppAccess.NONE.with("maps", allowed = true)
        assertTrue(access.allows("maps"))
        assertFalse(access.allows("bank"))
        assertFalse(access.with("maps", allowed = false).granted)
    }
}
