package io.github.noamcohen48.tap.protocol

import io.github.noamcohen48.tap.api.v1.MatchMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TextMatcherTest {
    @Test
    fun unspecifiedModeIsExact() {
        assertTrue(TextMatcher(MatchMode.MATCH_UNSPECIFIED, "Save").matches("Save"))
        assertFalse(TextMatcher(MatchMode.MATCH_UNSPECIFIED, "Save").matches("Save all"))
    }

    @Test
    fun substringModes() {
        assertTrue(TextMatcher(MatchMode.MATCH_CONTAINS, "ave").matches("Save all"))
        assertTrue(TextMatcher(MatchMode.MATCH_STARTS_WITH, "Save").matches("Save all"))
        assertTrue(TextMatcher(MatchMode.MATCH_ENDS_WITH, "all").matches("Save all"))
        assertFalse(TextMatcher(MatchMode.MATCH_ENDS_WITH, "Save").matches("Save all"))
    }

    @Test
    fun regexMustMatchTheWholeValue() {
        val matcher = TextMatcher(MatchMode.MATCH_REGEX, "Item [0-9]+")

        assertTrue(matcher.matches("Item 42"))
        assertFalse(matcher.matches("Item 42 selected"))
    }

    @Test
    fun anAbsentPropertyNeverMatches() {
        assertFalse(TextMatcher(MatchMode.MATCH_CONTAINS, "").matches(null))
        assertFalse(TextMatcher(MatchMode.MATCH_CONTAINS, "", ignoreCase = true).matches(null))
    }

    @Test
    fun everyModeIsCaseSensitiveUnlessAskedOtherwise() {
        val matches =
            listOf(
                MatchMode.MATCH_UNSPECIFIED to "Sign in now",
                MatchMode.MATCH_EXACT to "Sign in now",
                MatchMode.MATCH_CONTAINS to "gn in",
                MatchMode.MATCH_STARTS_WITH to "Sign",
                MatchMode.MATCH_ENDS_WITH to "Now",
                MatchMode.MATCH_REGEX to "sign (in|up) now",
            )
        matches.forEach { (mode, value) ->
            assertFalse(TextMatcher(mode, value).matches("SIGN IN NOW"), "$mode")
            assertTrue(TextMatcher(mode, value, ignoreCase = true).matches("SIGN IN NOW"), "$mode")
            assertFalse(TextMatcher(mode, value, ignoreCase = true).matches("LOG OUT"), "$mode")
        }
    }

    @Test
    fun ignoringCaseKeepsTheModeTheWhitespaceAndLiteralMetacharacters() {
        assertFalse(TextMatcher(MatchMode.MATCH_EXACT, "sign in", ignoreCase = true).matches("SIGN IN NOW"))
        assertFalse(TextMatcher(MatchMode.MATCH_EXACT, "sign in", ignoreCase = true).matches("SIGN  IN"))
        assertFalse(TextMatcher(MatchMode.MATCH_EXACT, "sign in", ignoreCase = true).matches("SIGN IN "))
        assertFalse(TextMatcher(MatchMode.MATCH_CONTAINS, "a.c", ignoreCase = true).matches("ABC"))
        assertTrue(TextMatcher(MatchMode.MATCH_CONTAINS, "a.c", ignoreCase = true).matches("first\nA.C\nlast"))
        assertTrue(TextMatcher(MatchMode.MATCH_EXACT, "x\\Ey", ignoreCase = true).matches("X\\eY"))
    }

    @Test
    fun ignoringCaseCoversLettersOutsideAscii() {
        listOf(MatchMode.MATCH_EXACT, MatchMode.MATCH_REGEX).forEach { mode ->
            assertTrue(TextMatcher(mode, "übersicht", ignoreCase = true).matches("ÜBERSICHT"), "$mode")
            assertTrue(TextMatcher(mode, "войти", ignoreCase = true).matches("ВОЙТИ"), "$mode")
        }
    }

    @Test
    fun aRegexIsNeverALiteralPattern() {
        assertEquals("\\QOK\\E", literalPattern(MatchMode.MATCH_EXACT, "OK").pattern())
        assertFailsWith<IllegalStateException> { literalPattern(MatchMode.MATCH_REGEX, "OK") }
    }
}
