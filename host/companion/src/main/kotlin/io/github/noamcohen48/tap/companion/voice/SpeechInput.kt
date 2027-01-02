package io.github.noamcohen48.tap.companion.voice

import android.content.Context
import android.content.Intent
import android.icu.text.Transliterator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import io.github.noamcohen48.tap.companion.R
import io.github.noamcohen48.tap.companion.TapLog
import io.github.noamcohen48.tap.companion.readSpeech
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.vosk.Recognizer
import java.io.Closeable

/** What the card shows while someone talks. Called from any thread. */
internal interface Hearing {
    fun partial(text: String)
    /** Loudness from 0 to 1. */
    fun level(value: Float)
    /** Whether the microphone is open. */
    fun hearing(active: Boolean)
    /** Between two things said. */
    fun pause()
    /** Whether Android gives the sound to another app. */
    fun muted(active: Boolean)
}

internal interface SpeechInput : Closeable {
    /** The next thing said, or null when nothing was. */
    suspend fun hear(hearing: Hearing): String?

    override fun close() = Unit
}

/** The bundled English model. Nothing leaves the phone. */
internal class BuiltInSpeech(private val recognizer: Recognizer, private val mic: MicWatch, private val phoneReady: () -> Boolean) : SpeechInput {
    override suspend fun hear(hearing: Hearing): String? = withContext(Dispatchers.IO) {
        withTimeoutOrNull(LISTEN_MS) {
            readSpeech(recognizer, mic, phoneReady, onReady = {}, onMuted = hearing::muted, hearing = hearing) { it.isNotBlank() }
        }
    }
}

/** Android's recognizer, in the phone's language. One is kept for the conversation, so little is missed in between. */
internal class AndroidSpeech(private val context: Context, private val mic: MicWatch, private val onDevice: Boolean) : SpeechInput {
    private var recognizer: SpeechRecognizer? = null
    private var failures = 0
    private var quiet = false

    override suspend fun hear(hearing: Hearing): String? = withContext(Dispatchers.Main.immediate) {
        val active = recognizer ?: create().also { recognizer = it }
        val heard = CompletableDeferred<String?>()
        active.setRecognitionListener(listener(heard, hearing))
        active.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .apply { if (Build.VERSION.SDK_INT >= 33) putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, arrayListOf("Bye Tap")) })
        try {
            mic.whileRecognizing(hearing::muted) { withTimeoutOrNull(LISTEN_MS) { heard.await() } }.also {
                failures = 0
                // Once in a row, or a quiet room would fill the log.
                if (it == null && !quiet) TapLog.add("voice", "Nothing heard")
                quiet = it == null
            }
        } catch (busy: RecognizerBusy) {
            // Common right after the last one ended. A new recognizer a moment later gets through.
            drop()
            if (++failures > MAX_FAILURES) error(context.getString(R.string.voice_failed))
            TapLog.add("voice", "Recognizer error ${busy.code}, trying again")
            delay(300L * failures)
            null
        } finally {
            if (!heard.isCompleted) recognizer?.cancel()
        }
    }

    private fun create() = if (onDevice && Build.VERSION.SDK_INT >= 31) SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        else SpeechRecognizer.createSpeechRecognizer(context)

    private fun drop() {
        recognizer?.destroy()
        recognizer = null
    }

    override fun close() {
        if (Looper.myLooper() == Looper.getMainLooper()) drop() else Handler(Looper.getMainLooper()).post(::drop)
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
                else -> heard.completeExceptionally(RecognizerBusy(error))
            }
        }

        private fun fail(message: Int) { heard.completeExceptionally(IllegalStateException(context.getString(message))) }
        private fun Bundle.text() = getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty().let { guesses ->
            // "Bye Tap" is no common phrase, so it can be a later guess.
            (guesses.firstOrNull { Phrases.isGoodbye(latin(it)) } ?: guesses.firstOrNull())?.takeIf { it.isNotBlank() }
        }
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }
}

/** A phone set to another language can write "Bye Tap" in its own alphabet. */
internal fun latin(text: String): String = toLatin.transliterate(text)

private val toLatin by lazy { Transliterator.getInstance("Any-Latin; Latin-ASCII") }

private class RecognizerBusy(val code: Int) : Exception()

private const val LISTEN_MS = 60_000L
private const val MAX_FAILURES = 5
