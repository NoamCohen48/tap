package io.github.noamcohen48.tap.companion.voice

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest

/** Keeps listening while Tap thinks and acts. Closed while Tap talks, or it would answer itself. */
internal class Ears(private val input: SpeechInput, private val hearing: Hearing) {
    private val open = MutableStateFlow(true)

    suspend fun listen(onSaid: (String) -> Unit): Nothing {
        open.collectLatest { listening ->
            hearing.hearing(listening)
            while (listening) {
                input.hear(hearing)?.let(onSaid) ?: delay(100)
                hearing.pause()
            }
        }
        error("A state flow does not end.")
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
