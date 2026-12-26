package io.github.noamcohen48.tap.driver

import io.github.noamcohen48.tap.api.v1.DeviceNotification
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.MatchMode
import io.github.noamcohen48.tap.protocol.CommandFailure
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.ErrorDetail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationMatcherTest {
    private val message = DeviceNotification.newBuilder().setPackageName("com.example").setTitle("New message").setText("from Ada").build()
    private val untitled = DeviceNotification.newBuilder().setPackageName("com.example").build()

    @Test
    fun aButtonIsPressedOnlyWhenOneHasItsTitle() {
        val titles = listOf("Reply", null, "Archive", "Reply")
        assertEquals(2, NotificationCommands.button(titles, "Archive"))
        val two = assertThrows(CommandFailure::class.java) { NotificationCommands.button(titles, "Reply") }
        assertEquals(ErrorCode.ERR_AMBIGUOUS to 2, two.code to two.matchCount)
        val none = assertThrows(CommandFailure::class.java) { NotificationCommands.button(titles, "reply") }
        assertEquals(ErrorCode.ERR_ACTION_REJECTED to ErrorDetail.ACTION_NOT_OFFERED, none.code to none.detail)
    }

    @Test
    fun anEmptyMatchTakesEveryNotification() {
        val any = NotificationCommands.Matcher(Commands.notificationMatch())
        assertTrue(any.matches(message))
        assertTrue(any.matches(untitled))
    }

    @Test
    fun everyGivenFieldMustMatch() {
        assertTrue(NotificationCommands.Matcher(Commands.notificationMatch("com.example", "New message")).matches(message))
        assertFalse(NotificationCommands.Matcher(Commands.notificationMatch("com.other", "New message")).matches(message))
        assertFalse(NotificationCommands.Matcher(Commands.notificationMatch(title = "New")).matches(message))
        assertTrue(NotificationCommands.Matcher(Commands.notificationMatch(title = "New", text = "Ada", mode = MatchMode.MATCH_CONTAINS)).matches(message))
        assertFalse(NotificationCommands.Matcher(Commands.notificationMatch(title = "New", text = "Bob", mode = MatchMode.MATCH_CONTAINS)).matches(message))
    }

    @Test
    fun caseIsIgnoredOnlyOnRequest() {
        assertFalse(NotificationCommands.Matcher(Commands.notificationMatch(title = "NEW MESSAGE")).matches(message))
        assertTrue(NotificationCommands.Matcher(Commands.notificationMatch(title = "NEW MESSAGE", text = "FROM ada", ignoreCase = true)).matches(message))
        assertFalse(NotificationCommands.Matcher(Commands.notificationMatch(title = "NEW", ignoreCase = true)).matches(message))
    }

    @Test
    fun aMissingTitleOrTextMatchesNothing() {
        assertFalse(NotificationCommands.Matcher(Commands.notificationMatch(title = ".*", mode = MatchMode.MATCH_REGEX)).matches(untitled))
        assertFalse(NotificationCommands.Matcher(Commands.notificationMatch(text = "")).matches(untitled))
    }
}
