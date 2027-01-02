package io.github.noamcohen48.tap.companion

import io.github.noamcohen48.tap.companion.voice.Recording
import io.github.noamcohen48.tap.companion.voice.RecognizerSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MicWatchTest {
    private val call = Recording(1, silenced = false)
    private val recorder = Recording(2, silenced = true)
    private val heard = Recording(9, silenced = false)
    private val silent = Recording(9, silenced = true)

    @Test
    fun theRecognizerIsMutedWhenAnotherAppHadTheSoundFirst() {
        val recognizer = RecognizerSession(before = listOf(call))
        assertNull(recognizer.muted(listOf(call)))
        assertEquals(true, recognizer.muted(listOf(call, silent)))
        assertEquals(false, recognizer.muted(listOf(heard)))
    }

    @Test
    fun anotherAppCanTakeTheSoundInTheMiddle() {
        val recognizer = RecognizerSession(before = emptyList())
        assertEquals(false, recognizer.muted(listOf(heard)))
        assertEquals(true, recognizer.muted(listOf(silent, call)))
        assertEquals(false, recognizer.muted(listOf(heard)))
    }

    @Test
    fun turningOffMicrophoneAccessMutesItToo() {
        assertEquals(true, RecognizerSession(before = emptyList()).muted(listOf(silent)))
    }

    @Test
    fun anotherAppThatTapTookTheSoundFromIsNoProblem() {
        assertEquals(false, RecognizerSession(before = listOf(recorder)).muted(listOf(recorder, heard)))
    }
}
