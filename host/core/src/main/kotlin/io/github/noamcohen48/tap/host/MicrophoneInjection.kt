package io.github.noamcohen48.tap.host

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.DataOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Keys are fixed helper arguments, not arbitrary ADB input. */
enum class MicrophonePreset(
    val argument: String,
) {
    MIC("mic"),
    CAMCORDER("camcorder"),
    VOICE_RECOGNITION("voice-recognition"),
    VOICE_COMMUNICATION("voice-communication"),
}

class MicrophoneInjectionException(
    message: String,
    cause: Throwable? = null,
) : TapHostException(message, cause)

internal val MICROPHONE_TOKEN = Regex("[a-f0-9]{24}")

const val MICROPHONE_SAMPLE_RATE = 48_000

/** Android 13: the first release whose ADB shell holds MODIFY_AUDIO_ROUTING. */
const val MICROPHONE_INJECTION_API = 33

/**
 * Android 10: from here the same helper works as root (`adb root`; root passes AudioService's
 * MODIFY_AUDIO_ROUTING check, which Android 10 to 12 grant only to system apps).
 */
const val MICROPHONE_INJECTION_ROOT_API = 29

/**
 * From launching the ADB child to the helper's registered policy (boot, `app_process`, Binder).
 * A first start right after boot took over 5 s to reach `main` on a loaded API 34 emulator.
 */
const val MICROPHONE_START_TIMEOUT_MS = 20_000L

/**
 * One running microphone injection, as the server drives it: [write] chunks in order, then either
 * [finish] (drain and confirm) or [stop] (drop what is buffered). [stop] is always safe to call,
 * also after [finish] or a failure, and never stops a later injection. There is no duration
 * limit: between chunks the device plays silence, and the injection lasts until [finish] or
 * [stop] (the host's keepalive, not the audio, keeps the helper alive).
 */
interface MicrophoneStream {
    /** One interleaved 48 kHz stereo signed PCM16LE chunk of whole frames, at most [MicrophoneInput.MAX_CHUNK_BYTES]. */
    suspend fun write(pcm: ByteArray)

    /** How many of the written frames the virtual input has played, updated about every 100 ms. */
    val played: StateFlow<Long> get() = MutableStateFlow(0L)

    /** Ends the input, waits until the virtual input played every frame (none is fine), and returns the count. */
    suspend fun finish(): Long

    suspend fun stop()

    /**
     * Suspends until the helper stops on its own (it lost the host's keepalive, a device-side
     * failure), then throws [MicrophoneInjectionException]: lets a server fail the call while it
     * waits for the client's next chunk. A normal [finish] does not end it.
     */
    suspend fun awaitStopped(): Nothing = awaitCancellation()
}

/**
 * One session-owned pipe; only the stream's single collector may write or finish it. Once the
 * helper is ready a keepalive goes down the same pipe every [keepaliveMs] until [reap], so the
 * helper can tell a silent caller (it plays silence) from a dead host (it exits).
 */
class MicrophoneInput internal constructor(
    private val child: Process,
    internal val token: String,
    private val keepaliveMs: Long = KEEPALIVE_MS,
) {
    private val input = child.inputStream.buffered()

    /** Guarded by itself: PCM and keepalives interleave only between whole messages. */
    private val output = DataOutputStream(child.outputStream.buffered())
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var frames = 0L
    private var finished = false

    private val playedFrames = MutableStateFlow(0L)

    /** See [MicrophoneStream.played]. */
    val played: StateFlow<Long> = playedFrames.asStateFlow()

    /** How the helper ended: the frame count of its FINISHED line, or why there was none. */
    private class End(
        val frames: Long?,
        val detail: String?,
    )

    private val ended = CompletableDeferred<End>()

    /**
     * Wait for the helper's identity, authorize it, and wait for its registered policy. Blocking
     * pipe reads ignore cancellation, so the handshake runs outside the caller's job: the bound or
     * the caller's cancellation kills the ADB child, which ends the read, and returns at once.
     */
    internal suspend fun start(timeoutMs: Long) {
        val handshake =
            CoroutineScope(Dispatchers.IO).async {
                val boot = readStatus("BOOT")
                if (boot.toIntOrNull()?.let { it > 0 } != true) throw IOException("Invalid microphone helper identity")
                send { output.writeInt(AUTHORIZE) }
                if (readStatus("READY").isNotEmpty()) throw IOException("Malformed microphone readiness")
            }
        val ready =
            try {
                // Null only for this bound: a caller's own timeout is its cancellation, below.
                withTimeoutOrNull(timeoutMs) { handshake.await() }
            } catch (error: IOException) {
                throw MicrophoneInjectionException(error.message ?: "Microphone helper I/O failed", error)
            } catch (other: Throwable) {
                // The caller was cancelled (or the handshake failed otherwise): never leave the read blocked.
                child.destroyForcibly()
                throw other
            }
        if (ready == null) {
            child.destroyForcibly()
            throw MicrophoneInjectionException("The microphone helper was not ready within ${timeoutMs}ms")
        }
        startKeepalive()
        followStatus()
    }

    /** The only reader of the helper's output once it is ready, until the pipe closes. */
    private fun followStatus(): Job =
        background.launch {
            var detail: String? = null
            try {
                while (true) {
                    val line = readLine() ?: break
                    statusOf(line, "PLAYED")?.toLongOrNull()?.let { playedFrames.value = it }
                    val finished = statusOf(line, "FINISHED")?.toLongOrNull()
                    if (finished != null) {
                        playedFrames.value = finished
                        ended.complete(End(finished, null))
                    }
                    if (line.startsWith(ERROR_PREFIX)) detail = line
                }
            } catch (_: IOException) {
                // Detach reaped the child and closed the pipe under the read.
            }
            ended.complete(End(null, detail))
        }

    /**
     * A blocked write (the helper is pacing PCM) holds the pipe and delays the keepalive, which
     * is fine: the helper hears from the host through the PCM. A failed write means the helper
     * is gone, which [awaitStopped] and the next [write] report.
     */
    private fun startKeepalive(): Job =
        background.launch {
            while (isActive) {
                delay(keepaliveMs)
                try {
                    send { output.writeInt(KEEPALIVE) }
                } catch (_: IOException) {
                    return@launch
                }
            }
        }

    private fun send(message: DataOutputStream.() -> Unit) =
        synchronized(output) {
            output.message()
            output.flush()
        }

    /** Write one interleaved 48 kHz stereo signed PCM16LE chunk with transport backpressure. */
    suspend fun write(pcm: ByteArray) {
        require(pcm.size in FRAME_BYTES..MAX_CHUNK_BYTES && pcm.size % FRAME_BYTES == 0) { "Invalid PCM chunk size" }
        check(!finished) { "Microphone input already ended" }
        io(stopped = STOPPED) {
            send {
                writeInt(pcm.size)
                write(pcm)
            }
        }
        frames += pcm.size / FRAME_BYTES
    }

    /** Drain an orderly end of input and return the frame count confirmed by the virtual track. */
    suspend fun finish(): Long {
        check(!finished) { "Microphone input already ended" }
        finished = true
        // Keepalives continue through the drain: the helper still needs to hear the host.
        io(stopped = STOPPED) { send { writeInt(END) } }
        val end =
            try {
                ended.await()
            } catch (cancelled: CancellationException) {
                child.destroyForcibly()
                throw cancelled
            }
        return io {
            if (end.frames != frames || !child.waitFor(2, TimeUnit.SECONDS) || child.exitValue() != 0) {
                throw IOException(end.detail ?: "The helper did not confirm completion of all $frames PCM frames")
            }
            frames
        }
    }

    /** See [MicrophoneStream.awaitStopped]: the helper's pipe closes when it exits. */
    suspend fun awaitStopped(): Nothing {
        val end = ended.await()
        if (end.frames != null) awaitCancellation()
        throw MicrophoneInjectionException(end.detail ?: STOPPED)
    }

    internal suspend fun reap(): Unit =
        withContext(Dispatchers.IO) {
            background.cancel()
            if (child.isAlive) child.destroyForcibly()
            if (!child.waitFor(2, TimeUnit.SECONDS)) throw MicrophoneInjectionException("ADB microphone child did not exit")
            // The child has exited, which is what cleanup needs. Closing its stdin flushes PCM a
            // stopped write left buffered into the dead pipe and fails; that proves nothing.
            runCatching { child.inputStream.close() }
            runCatching { child.outputStream.close() }
            Unit
        }

    private fun readStatus(kind: String): String {
        val expected = "TAP_MIC_$kind $token"
        var detail: String? = null
        repeat(64) {
            val line = readLine() ?: throw IOException(detail ?: "Microphone helper exited before $kind")
            if (line == expected) return ""
            if (line.startsWith("$expected ")) return line.removePrefix("$expected ")
            if (line.startsWith(ERROR_PREFIX)) detail = line
        }
        throw IOException("Too many unexpected microphone helper messages")
    }

    /** The value of a `TAP_MIC_<kind> <token> <value>` line, or null for any other line. */
    private fun statusOf(
        line: String,
        kind: String,
    ): String? = "TAP_MIC_$kind $token ".let { prefix -> if (line.startsWith(prefix)) line.removePrefix(prefix) else null }

    private fun readLine(): String? {
        val line = StringBuilder()
        while (true) {
            when (val byte = input.read()) {
                -1 -> {
                    return line.takeIf { it.isNotEmpty() }?.toString()
                }

                10 -> {
                    return line.toString().trimEnd('\r')
                }

                else -> {
                    if (line.length == 4096) throw IOException("Oversized microphone helper message")
                    line.append(byte.toChar())
                }
            }
        }
    }

    /**
     * Blocking pipe I/O outside the caller's job, like [start]: a cancelled caller returns at once
     * and kills the ADB child, which ends the blocked write or read.
     */
    private suspend fun <T> io(
        stopped: String? = null,
        block: () -> T,
    ): T {
        val work =
            CoroutineScope(Dispatchers.IO).async {
                try {
                    block()
                } catch (error: IOException) {
                    throw MicrophoneInjectionException(stopped ?: error.message ?: "Microphone helper I/O failed", error)
                }
            }
        try {
            return work.await()
        } catch (cancelled: CancellationException) {
            if (work.isActive) child.destroyForcibly()
            throw cancelled
        }
    }

    companion object {
        const val FRAME_BYTES = 4
        const val MAX_CHUNK_BYTES = 32_768

        /** How often the host tells the helper it is still there; independent of the audio. */
        const val KEEPALIVE_MS = 1_000L

        /** The helper's own bound (MicrophoneInjectionMain): this long without a host message, it exits. */
        const val HOST_SILENCE_MS = 5_000L

        // Pipe control values (MicrophoneInjectionMain); a positive int is a PCM length.
        private const val END = 0
        private const val AUTHORIZE = -1
        private const val KEEPALIVE = -2
        private const val ERROR_PREFIX = "Tap microphone injection:"
        private const val STOPPED =
            "The microphone helper stopped: it ends ${HOST_SILENCE_MS / 1000} s after it last heard from the host " +
                "(a stalled ADB connection), or it was stopped by detach"
    }
}
