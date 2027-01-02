package io.github.noamcohen48.tap.companion.voice

import io.github.noamcohen48.tap.companion.AssistantTalk
import io.github.noamcohen48.tap.companion.CompanionApplication
import io.github.noamcohen48.tap.companion.R
import io.github.noamcohen48.tap.companion.TapLog
import io.github.noamcohen48.tap.companion.WakeState
import io.github.noamcohen48.tap.companion.playListeningCue
import io.github.noamcohen48.tap.companion.runAssistantTask
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable

/** One request from the tone to the spoken answer, with the questions in between. */
internal class Conversation(
    private val runtime: CompanionApplication,
    private val overlay: AssistantOverlay,
    private val builtIn: SpeechInput,
    private val phoneReady: () -> Boolean,
    private val update: suspend (WakeState) -> Unit,
) : AssistantTalk, Closeable {
    private val speaker = Speaker(runtime)

    /** Returns what Tap said at the end, or null when nothing was asked. */
    suspend fun takeRequest(): String? {
        try {
            TapLog.add("voice", "Heard Hey Tap")
            update(WakeState.CAPTURING)
            overlay.listening()
            val message = try {
                val request = hear() ?: return null.also {
                    TapLog.add("voice", "Heard no request with ${runtime.voice.listener}")
                    overlay.says(runtime.getString(R.string.voice_nothing_heard))
                    delay(1_800)
                }
                TapLog.add("voice", "Heard ${request.length} characters with ${runtime.voice.listener}")
                step(runtime.getString(R.string.step_thinking))
                runAssistantTask(runtime, request.take(MAX_REQUEST), this).also { TapLog.add("task", "Finished") }
            } catch (_: TimeoutCancellationException) {
                TapLog.add("task", "Stopped at the time limit")
                runtime.getString(R.string.task_timeout)
            } catch (cancelled: CancellationException) {
                TapLog.add("task", "Cancelled")
                throw cancelled
            } catch (failure: Exception) {
                TapLog.fail("task", "Request", failure)
                (failure as? IllegalStateException)?.message ?: runtime.getString(R.string.task_failed)
            }
            overlay.says(message)
            say(message)
            return message
        } finally {
            overlay.hide()
        }
    }

    override suspend fun step(text: String) {
        check(phoneReady()) { runtime.getString(R.string.wake_unlock) }
        update(WakeState.RUNNING)
        overlay.working(text)
    }

    override suspend fun ask(question: String, options: List<String>): String? = coroutineScope {
        update(WakeState.ASKING)
        val chosen = CompletableDeferred<String>()
        overlay.asking(question, options) { chosen.complete(it) }
        val spoken = async {
            if (runtime.voice.speaks) speaker.speak(question)
            hear() ?: hear()
        }
        val answer = select { chosen.onAwait { it }; spoken.onAwait { it } }
            ?: withTimeoutOrNull(LAST_CHANCE_MS) { chosen.await() }
        spoken.cancel()
        answer?.also { step(runtime.getString(R.string.step_thinking)) }
    }

    private suspend fun hear(): String? {
        val settings = runtime.voice
        val input = when (val listener = settings.listener) {
            Listener.BUILT_IN -> builtIn
            else -> AndroidSpeech(runtime, onDevice = listener == Listener.ON_DEVICE)
        }
        playListeningCue()
        overlay.hearing(true)
        try {
            return input.hear(overlay)
        } finally {
            overlay.hearing(false)
        }
    }

    /** Says it, or leaves it on screen long enough to read. */
    private suspend fun say(message: String) {
        if (runtime.voice.speaks && speaker.speak(message)) delay(600)
        else delay((2_000L + message.length * 50L).coerceAtMost(12_000))
    }

    override fun close() {
        speaker.close()
        overlay.hide()
    }

    private companion object {
        const val MAX_REQUEST = 1_200
        const val LAST_CHANCE_MS = 20_000L
    }
}
