package io.github.noamcohen48.tap.companion.voice

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Keeps listening while Tap thinks and acts. Closed while Tap talks, or it would answer itself.
 *
 * Recognizers take a short breath for the end. So what was heard waits for [pauseMs], and goes out as one
 * request with what the person adds meanwhile. Only what is [urgent] does not wait.
 */
internal class Ears(
    private val input: SpeechInput,
    private val hearing: Hearing,
    private val pauseMs: Long = 1_500,
    private val urgent: (String) -> Boolean,
) {
    private val open = MutableStateFlow(true)
    private val heard = mutableListOf<String>()
    private var sending: Job? = null

    suspend fun listen(onSaid: (String) -> Unit): Nothing {
        open.collectLatest { listening ->
            hearing.hearing(listening)
            if (listening) coroutineScope {
                sendAfterPause(onSaid) // Left from before Tap talked.
                while (true) {
                    val text = input.hear(Waiting())
                    if (text == null) delay(100) else take(text, onSaid)
                    sendAfterPause(onSaid)
                }
            }
        }
        error("A state flow does not end.")
    }

    private fun take(text: String, onSaid: (String) -> Unit) {
        val now = urgent(text)
        synchronized(heard) {
            sending?.cancel()
            // "Bye Tap" and "Stop" also take back what was said right before and not sent yet.
            if (now) heard.clear() else heard += text
        }
        if (now) onSaid(text)
    }

    private fun CoroutineScope.sendAfterPause(onSaid: (String) -> Unit) = synchronized(heard) {
        if (heard.isEmpty()) return@synchronized hearing.pause()
        if (sending?.isActive == true) return@synchronized
        sending = launch {
            delay(pauseMs)
            val request = synchronized(heard) {
                if (!isActive) return@launch
                heard.joinToString(" ").also { heard.clear() }
            }
            hearing.pause()
            onSaid(request)
        }
    }

    /** The first sign of more words stops the clock until they are complete. */
    private inner class Waiting : Hearing by hearing {
        override fun partial(text: String) {
            val before = synchronized(heard) {
                sending?.cancel()
                heard.joinToString(" ")
            }
            hearing.partial("$before $text".trim())
        }
    }

    suspend fun <T> closed(block: suspend () -> T): T {
        open.value = false
        try {
            return block()
        } finally {
            open.value = true
        }
    }
}
