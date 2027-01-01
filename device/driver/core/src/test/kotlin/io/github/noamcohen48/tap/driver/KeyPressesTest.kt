package io.github.noamcohen48.tap.driver

import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.protocol.CommandFailure
import io.github.noamcohen48.tap.protocol.ErrorDetail
import io.github.noamcohen48.tap.protocol.KeyStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class KeyPressesTest {
    private var clock = 1_000L
    private val sent = mutableListOf<String>()

    /** Answers the n-th injection with the n-th of [answers], then accepts. */
    private fun keys(vararg answers: Boolean) =
        KeyPresses({ clock }, { clock += it }) { down, keyCode, pressedAt, now, repeat, longPress, quick ->
            val accepted = answers.getOrElse(sent.size) { true }
            sent += "${if (down) "down" else "up"} $keyCode $pressedAt@$now r$repeat${if (longPress) " long" else ""}${if (quick) " fast" else ""}"
            accepted
        }

    private fun failure(vararg answers: Boolean) = assertThrows(CommandFailure::class.java) { keys(*answers).press(4) }

    @Test
    fun aPlainPressIsADownAndAnUp() {
        keys().press(4)
        assertEquals(listOf("down 4 1000@1000 r0", "up 4 1000@1000 r0"), sent)
    }

    @Test
    fun aRefusedDownSendsNothingElse() {
        val failure = failure(false)
        assertEquals(ErrorCode.ERR_ACTION_REJECTED, failure.code)
        assertNull(failure.detail)
        assertEquals(1, sent.size)
    }

    @Test
    fun aRefusedUpIsSentAgainAndReportedAsPartialInput() {
        val failure = failure(true, false)
        assertEquals(ErrorCode.ERR_ACTION_REJECTED, failure.code)
        assertEquals(ErrorDetail.PARTIAL_INPUT, failure.detail)
        assertEquals(3, sent.size)
    }

    @Test
    fun aKeyThatStaysDownIsIndeterminate() {
        val failure = failure(true, false, false)
        assertEquals(ErrorCode.ERR_INDETERMINATE, failure.code)
        assertEquals(ErrorDetail.KEY_RELEASE_FAILED, failure.detail)
    }

    @Test
    fun aRepeatKeepsTheDownTimeOfItsPress() {
        keys().press(4, listOf(KeyStep(0, true), KeyStep(500, true, repeat = 1, longPress = true), KeyStep(500, false)))
        assertEquals(listOf("down 4 1000@1000 r0", "down 4 1000@1500 r1 long", "up 4 1000@1500 r0"), sent)
    }

    @Test
    fun everyEventOfAFastPressIsFast() {
        keys().press(4, Pace.FAST)
        assertEquals(listOf("down 4 1000@1000 r0 fast", "up 4 1000@1000 r0 fast"), sent)
    }
}
