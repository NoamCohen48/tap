package io.github.noamcohen48.tap.companion

import io.github.noamcohen48.tap.companion.voice.Ears
import io.github.noamcohen48.tap.companion.voice.Hearing
import io.github.noamcohen48.tap.companion.voice.SpeechInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EarsTest {
    /** Lines ending in "…" are words still being said. */
    private val voice = Channel<String>(Channel.UNLIMITED)
    private val sent = Channel<String>(Channel.UNLIMITED)
    private val shown = mutableListOf<String>()
    private val screen = object : Hearing {
        override fun partial(text: String) { shown += text }
        override fun level(value: Float) = Unit
        override fun hearing(active: Boolean) = Unit
        override fun pause() = Unit
        override fun muted(active: Boolean) = Unit
    }
    private val recognizer = object : SpeechInput {
        override suspend fun hear(hearing: Hearing): String {
            while (true) {
                val line = voice.receive()
                if (!line.endsWith("…")) return line
                hearing.partial(line.dropLast(1))
            }
        }
    }
    private val ears = Ears(recognizer, screen, pauseMs = 600) { it == "stop" }

    @Test
    fun goingOnAfterAPauseMakesOneRequest() = listening {
        voice.send("write to dana")
        delay(200)
        voice.send("that i…")
        delay(1_000) // Longer than the pause, but the person is talking.
        assertNull(sent.tryReceive().getOrNull())
        voice.send("that i am late")
        assertEquals("write to dana that i am late", sent.receive())
        assertEquals(listOf("write to dana that i"), shown)
    }

    @Test
    fun aRequestGoesOutOnceAfterThePause() = listening {
        voice.send("open messages")
        assertNull(withTimeoutOrNull(300) { sent.receive() })
        assertEquals("open messages", sent.receive())
        voice.send("now the clock")
        assertEquals("now the clock", sent.receive())
        assertNull(withTimeoutOrNull(900) { sent.receive() })
    }

    @Test
    fun anUrgentWordDoesNotWaitAndTakesBackWhatDid() = listening {
        voice.send("open messages")
        voice.send("stop")
        assertEquals("stop", withTimeout(300) { sent.receive() })
        assertNull(withTimeoutOrNull(900) { sent.receive() })
    }

    @Test
    fun wordsFromJustBeforeTapTalkedAreKept() = listening {
        voice.send("and the clock")
        delay(200)
        ears.closed { delay(800) }
        assertEquals("and the clock", sent.receive())
    }

    private fun listening(block: suspend () -> Unit) = runBlocking<Unit> {
        val listener = launch(Dispatchers.Default) { ears.listen { sent.trySend(it) } }
        try {
            withTimeout(10_000) { block() }
        } finally {
            listener.cancel()
        }
    }
}
