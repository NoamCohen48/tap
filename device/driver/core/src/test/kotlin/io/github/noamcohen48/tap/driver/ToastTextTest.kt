package io.github.noamcohen48.tap.driver

import org.junit.Assert.assertEquals
import org.junit.Test

class ToastTextTest {
    @Test
    fun leavesOutTheAppNameAndroid12AddsToATextToast() {
        assertEquals("Saved 1", toastText(listOf("Saved 1", "Tap Fixture"), sdk = 31))
        assertEquals("Saved 1", toastText(listOf("Saved 1", "Tap Fixture"), sdk = 35))
    }

    @Test
    fun keepsAMessageThatComesAlone() {
        assertEquals("Saved 1", toastText(listOf("Saved 1"), sdk = 35))
        assertEquals("", toastText(emptyList(), sdk = 35))
    }

    @Test
    fun joinsTheTextsOfACustomView() {
        assertEquals("abc", toastText(listOf("a", "b", "c"), sdk = 35))
        assertEquals("ab", toastText(listOf("a", "b"), sdk = 30))
    }
}
