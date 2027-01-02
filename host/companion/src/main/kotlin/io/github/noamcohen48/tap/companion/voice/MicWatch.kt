package io.github.noamcohen48.tap.companion.voice

import android.content.Context
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.os.Handler
import android.os.Looper
import io.github.noamcohen48.tap.companion.TapLog
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch

/** One recording that is running on the phone. Android does not tell whose it is. */
internal data class Recording(val session: Int, val silenced: Boolean)

/**
 * Notices when Tap hears nothing because Android wants it so. Only one app gets the microphone: the one on
 * the screen, or else the one that started last. The others go on recording and get silence, without an error.
 */
internal class MicWatch(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    @Volatile private var wasMuted = false

    private val recordings: Flow<List<Recording>> = callbackFlow {
        val callback = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) { trySend(configs.recordings()) }
        }
        audio.registerAudioRecordingCallback(callback, Handler(Looper.getMainLooper()))
        trySend(audio.activeRecordingConfigurations.recordings())
        awaitClose { audio.unregisterAudioRecordingCallback(callback) }
    }.conflate()

    /** Runs [block], which records in [session], and tells [onMuted] whenever Android takes the sound or gives it back. */
    suspend fun <T> whileRecording(session: Int, onMuted: suspend (Boolean) -> Unit, block: suspend () -> T): T =
        watching({ all -> all.find { it.session == session }?.silenced }, onMuted, block)

    /** The same for Android's recognizer, which records by itself and does not say in which session. */
    suspend fun <T> whileRecognizing(onMuted: suspend (Boolean) -> Unit, block: suspend () -> T): T {
        val recognizer = RecognizerSession(before = audio.activeRecordingConfigurations.recordings())
        return watching(recognizer::muted, onMuted, block)
    }

    private suspend fun <T> watching(
        muted: (List<Recording>) -> Boolean?,
        onMuted: suspend (Boolean) -> Unit,
        block: suspend () -> T,
    ): T = coroutineScope {
        val watch = launch {
            recordings.mapNotNull(muted).distinctUntilChanged().collectLatest {
                if (it) delay(SETTLE_MS) // Recordings that follow each other overlap for a moment.
                if (it != wasMuted) TapLog.add("voice", if (it) "Android mutes the microphone" else "The microphone is back")
                wasMuted = it
                onMuted(it)
            }
        }
        try {
            block()
        } finally {
            watch.cancel()
        }
    }

    private fun List<AudioRecordingConfiguration>.recordings() = map { Recording(it.clientAudioSessionId, it.isClientSilenced) }

    private companion object { const val SETTLE_MS = 700L }
}

/**
 * Finds the recognizer among all recordings: the first that appears after [before]. One that was already there and
 * is silent counts too, since recognizers can keep a recording open from one sentence to the next.
 */
internal class RecognizerSession(before: List<Recording>) {
    private val others = before.filter { !it.silenced }.map { it.session }
    private var own = emptyList<Int>()

    /** Whether it gets silence, or null while it does not record. */
    fun muted(now: List<Recording>): Boolean? {
        if (now.none { it.session in own }) own = now.map { it.session } - others.toSet()
        return now.filter { it.session in own }.takeIf { it.isNotEmpty() }?.all { it.silenced }
    }
}

/** The microphone could not be opened or was lost, which another app can cause too. */
internal class MicrophoneLost(message: String) : IllegalStateException(message)
