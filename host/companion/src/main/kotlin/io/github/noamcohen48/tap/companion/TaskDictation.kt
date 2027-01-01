package io.github.noamcohen48.tap.companion

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/** A single on-device recognition session, used only while Ask Tap is visible. */
internal class TaskDictation(
    private val context: Context,
    private val onComplete: (transcript: String?, status: Int?) -> Unit,
) {
    private var recognizer: SpeechRecognizer? = null
    val active: Boolean get() = recognizer != null
    val available: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    @SuppressLint("MissingPermission") // AssistantActivity checks RECORD_AUDIO before starting.
    fun start() {
        if (active) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !available) {
            onComplete(null, R.string.task_voice_unavailable)
            return
        }
        try {
            val session = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            recognizer = session
            session.setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle) {
                    val text = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull { it.isNotBlank() }?.trim()
                    finish(session, text, if (text == null) R.string.task_voice_no_match else null)
                }

                override fun onError(error: Int) {
                    val status = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> R.string.task_voice_no_match
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> R.string.task_voice_permission
                        else -> R.string.task_voice_error
                    }
                    finish(session, null, status)
                }

                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            session.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM))
        } catch (_: UnsupportedOperationException) {
            cancel()
            onComplete(null, R.string.task_voice_unavailable)
        } catch (_: SecurityException) {
            cancel()
            onComplete(null, R.string.task_voice_permission)
        }
    }

    fun cancel() {
        val session = recognizer ?: return
        recognizer = null
        session.destroy()
    }

    private fun finish(session: SpeechRecognizer, transcript: String?, status: Int?) {
        if (recognizer !== session) return
        cancel()
        onComplete(transcript, status)
    }
}
