package io.github.noamcohen48.tap.companion.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import io.github.noamcohen48.tap.companion.R
import io.github.noamcohen48.tap.companion.readSpeech
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.vosk.Recognizer

/** What the card shows while someone talks. Called from any thread. */
internal interface Hearing {
    fun partial(text: String)
    /** Loudness from 0 to 1. */
    fun level(value: Float)
}

internal interface SpeechInput {
    /** The next thing said, or null when nothing was. */
    suspend fun hear(hearing: Hearing): String?
}

/** The bundled English model. Nothing leaves the phone. */
internal class BuiltInSpeech(private val recognizer: Recognizer, private val phoneReady: () -> Boolean) : SpeechInput {
    override suspend fun hear(hearing: Hearing): String? = withContext(Dispatchers.IO) {
        withTimeoutOrNull(LISTEN_MS) {
            readSpeech(recognizer, phoneReady, waitWhileLocked = false, onReady = {}, hearing = hearing) { it.isNotBlank() }
        }
    }
}

/** Android's recognizer, in the phone's language. */
internal class AndroidSpeech(private val context: Context, private val onDevice: Boolean) : SpeechInput {
    override suspend fun hear(hearing: Hearing): String? = withContext(Dispatchers.Main.immediate) {
        val recognizer = if (onDevice && Build.VERSION.SDK_INT >= 31) SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            else SpeechRecognizer.createSpeechRecognizer(context)
        try {
            val heard = CompletableDeferred<String?>()
            recognizer.setRecognitionListener(listener(heard, hearing))
            recognizer.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true))
            withTimeoutOrNull(LISTEN_MS) { heard.await() }
        } finally {
            recognizer.destroy()
        }
    }

    private fun listener(heard: CompletableDeferred<String?>, hearing: Hearing) = object : RecognitionListener {
        override fun onResults(results: Bundle) { heard.complete(results.text()) }
        override fun onPartialResults(results: Bundle) { results.text()?.let(hearing::partial) }
        override fun onRmsChanged(decibels: Float) = hearing.level(((decibels + 2f) / 12f).coerceIn(0f, 1f))
        override fun onError(error: Int) {
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> heard.complete(null)
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> fail(R.string.voice_language_missing)
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> fail(R.string.voice_offline)
                else -> fail(R.string.voice_failed)
            }
        }

        private fun fail(message: Int) { heard.completeExceptionally(IllegalStateException(context.getString(message))) }
        private fun Bundle.text() = getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }
}

private const val LISTEN_MS = 20_000L
