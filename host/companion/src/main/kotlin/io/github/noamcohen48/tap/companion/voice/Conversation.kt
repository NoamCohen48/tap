package io.github.noamcohen48.tap.companion.voice

import android.os.PowerManager
import io.github.noamcohen48.tap.companion.Assistant
import io.github.noamcohen48.tap.companion.AssistantTalk
import io.github.noamcohen48.tap.companion.CompanionApplication
import io.github.noamcohen48.tap.companion.R
import io.github.noamcohen48.tap.companion.TapLog
import io.github.noamcohen48.tap.companion.WakeState
import io.github.noamcohen48.tap.companion.playListeningCue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable

/** From "Hey Tap" to "Bye Tap": any number of requests, and the person can talk while Tap works. */
internal class Conversation(
    private val runtime: CompanionApplication,
    private val overlay: AssistantOverlay,
    private val builtIn: SpeechInput,
    private val phoneReady: () -> Boolean,
    private val update: suspend (WakeState) -> Unit,
    private val assistant: (CoroutineScope) -> Assistant,
) : AssistantTalk, Closeable {
    private val speaker = Speaker(runtime)
    private var said = Channel<String>(Channel.UNLIMITED)
    private var ears: Ears? = null
    @Volatile private var turn: Job? = null
    @Volatile private var stopped = false
    private var lastAnswer: String? = null

    /** Returns the last thing Tap said, or null when it said nothing. */
    suspend fun hold(): String? {
        TapLog.add("voice", "Conversation started")
        lastAnswer = null
        said = Channel(Channel.UNLIMITED)
        val input = speechInput()
        try {
            keepingScreenOn { talk(input) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            TapLog.fail("voice", "Conversation", failure)
            val reason = (failure as? IllegalStateException)?.message ?: runtime.getString(R.string.task_failed)
            answer(reason)
            delay(readingTime(reason)) // The card goes away with the conversation.
        } finally {
            TapLog.add("voice", "Conversation ended")
            input.close()
            overlay.hide()
        }
        return lastAnswer
    }

    private suspend fun talk(input: SpeechInput) = coroutineScope {
        update(WakeState.CAPTURING)
        overlay.listening()
        val brain = assistant(this)
        playListeningCue()
        val goodbye = CompletableDeferred<Unit>()
        val open = Ears(input, overlay) { text -> latin(text).let { Phrases.isGoodbye(it) || Phrases.isStop(it) } }.also { ears = it }
        launch {
            open.listen { text ->
                TapLog.add("voice", "Heard “$text” with ${runtime.voice.listener}")
                val working = turn
                when {
                    Phrases.isGoodbye(latin(text)) -> {
                        TapLog.add("voice", "Heard goodbye")
                        goodbye.complete(Unit)
                    }
                    Phrases.isStop(text) -> if (working == null) overlay.pause() else {
                        stopped = true
                        working.cancel()
                    }
                    else -> said.trySend(text)
                }
            }
        }
        launch { brain.ready() } // Without the phone there is nothing to listen for, so a failure ends the conversation.
        val requests = launch { takeRequests(brain) }
        val locked = launch { while (phoneReady()) delay(1_000) }
        select { goodbye.onAwait {}; requests.onJoin {}; locked.onJoin {} }
        coroutineContext.cancelChildren()
    }

    /** Until the person says goodbye in words only the model knows, or nothing for [QUIET_MS]. */
    private suspend fun takeRequests(brain: Assistant) {
        var reading = QUIET_MS // The first card waits; an answer makes room for the app below it.
        while (true) {
            update(WakeState.CAPTURING)
            val request = withTimeoutOrNull(reading) { said.receive() } ?: run {
                if (reading == QUIET_MS) return
                overlay.waiting(runtime.getString(R.string.voice_waiting))
                withTimeoutOrNull(QUIET_MS) { said.receive() }
            } ?: return
            val reply = take(brain, request)
            if (Assistant.GOODBYE in reply) return TapLog.add("voice", "The model heard goodbye")
            // Words meant for someone else leave the card as it was.
            val ignored = Assistant.NOT_FOR_TAP in reply
            if (ignored) TapLog.add("voice", "Not meant for Tap") else answer(reply)
            reading = if (ignored) 1 else readingTime(reply)
        }
    }

    private fun readingTime(text: String) = (3_000L + text.length * 50L).coerceAtMost(12_000)

    private suspend fun take(brain: Assistant, request: String): String = supervisorScope {
        stopped = false
        val work = async {
            step(runtime.getString(R.string.step_thinking))
            withTimeout(TURN_MS) { brain.answer(request.take(MAX_REQUEST), said, this@Conversation) }
        }
        turn = work
        try {
            work.await().also { TapLog.add("task", "Finished") }
        } catch (_: TimeoutCancellationException) {
            TapLog.add("task", "Stopped at the time limit")
            runtime.getString(R.string.task_timeout)
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (!stopped) throw cancelled
            TapLog.add("task", "Stopped by the user")
            runtime.getString(R.string.task_stopped)
        } catch (failure: Exception) {
            TapLog.fail("task", "Request", failure)
            (failure as? IllegalStateException)?.message ?: runtime.getString(R.string.task_failed)
        } finally {
            turn = null
        }
    }

    override suspend fun step(text: String) {
        check(phoneReady()) { runtime.getString(R.string.wake_unlock) }
        update(WakeState.RUNNING)
        overlay.working(text)
    }

    override suspend fun ask(question: String, options: List<String>): String? {
        update(WakeState.ASKING)
        val chosen = CompletableDeferred<String>()
        overlay.asking(question, options) { chosen.complete(it) }
        speak(question)
        val answer = withTimeoutOrNull(ANSWER_MS) { select { chosen.onAwait { it }; said.onReceive { it } } }
        return answer?.also { step(runtime.getString(R.string.step_thinking)) }
    }

    private suspend fun answer(text: String) {
        lastAnswer = text
        overlay.says(text)
        speak(text)
    }

    private suspend fun speak(text: String) {
        if (!runtime.voice.speaks) return
        ears?.closed { speaker.speak(text) } ?: speaker.speak(text)
    }

    private fun speechInput(): SpeechInput = when (val listener = runtime.voice.listener) {
        Listener.BUILT_IN -> builtIn
        else -> AndroidSpeech(runtime, runtime.mic, onDevice = listener == Listener.ON_DEVICE)
    }

    /** A dark screen would lock the phone in the middle of a task. */
    @Suppress("DEPRECATION") // The replacement needs a window, which Tap has only when it may draw over apps.
    private suspend fun <T> keepingScreenOn(block: suspend () -> T): T {
        val lock = runtime.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "AskTap:conversation")
        lock.acquire(SCREEN_MS)
        try {
            return block()
        } finally {
            if (lock.isHeld) lock.release()
        }
    }

    override fun close() {
        speaker.close()
        overlay.hide()
    }

    private companion object {
        const val MAX_REQUEST = 1_200
        const val ANSWER_MS = 45_000L
        const val QUIET_MS = 180_000L
        const val TURN_MS = 300_000L
        const val SCREEN_MS = 3_600_000L
    }
}
