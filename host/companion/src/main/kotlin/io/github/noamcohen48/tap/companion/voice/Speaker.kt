package io.github.noamcohen48.tap.companion.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.util.UUID

/** Android's text-to-speech, with the voice chosen in Android's settings. */
internal class Speaker(context: Context) : Closeable {
    private val ready = CompletableDeferred<Boolean>()
    private val engine = TextToSpeech(context) { ready.complete(it == TextToSpeech.SUCCESS) }

    /** Returns when the text has been said; false when the phone has no working voice. */
    suspend fun speak(text: String): Boolean {
        if (withTimeoutOrNull(4_000) { ready.await() } != true) return false
        val id = UUID.randomUUID().toString()
        val finished = CompletableDeferred<Boolean>()
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utterance: String) = Unit
            override fun onDone(utterance: String) { if (utterance == id) finished.complete(true) }
            override fun onError(utterance: String, code: Int) { if (utterance == id) finished.complete(false) }
            override fun onStop(utterance: String, interrupted: Boolean) { if (utterance == id) finished.complete(false) }
            @Deprecated("Android still requires it.")
            override fun onError(utterance: String) = onError(utterance, TextToSpeech.ERROR)
        })
        val said = text.take(TextToSpeech.getMaxSpeechInputLength() - 1)
        if (engine.speak(said, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) return false
        return try {
            withTimeoutOrNull(60_000) { finished.await() } == true
        } finally {
            if (!finished.isCompleted) engine.stop()
        }
    }

    override fun close() = engine.shutdown()
}
