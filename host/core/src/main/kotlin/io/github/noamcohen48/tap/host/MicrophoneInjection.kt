package io.github.noamcohen48.tap.host

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.future.await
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
 * From launching the ADB child to the helper's registered policy (boot, `app_process`, Binder).
 * A first start right after boot took over 5 s to reach `main` on a loaded API 34 emulator.
 */
const val MICROPHONE_START_TIMEOUT_MS = 20_000L

/**
 * One running microphone injection, as the server drives it: [write] chunks in order, then either
 * [finish] (drain and confirm) or [stop] (drop what is buffered). [stop] is always safe to call,
 * also after [finish] or a failure, and never stops a later injection.
 */
interface MicrophoneStream {
    /** One interleaved 48 kHz stereo signed PCM16LE chunk of whole frames, at most [MicrophoneInput.MAX_CHUNK_BYTES]. */
    suspend fun write(pcm: ByteArray)

    /** Ends the input, waits until the virtual input played every frame, and returns the count. */
    suspend fun finish(): Int

    suspend fun stop()

    /**
     * Suspends until the helper stops on its own (its stall or lifetime bound, a device-side
     * failure), then throws [MicrophoneInjectionException]: lets a server fail the call while it
     * waits for the client's next chunk. Cancel it before [finish], whose helper exits normally.
     */
    suspend fun awaitStopped(): Nothing = awaitCancellation()
}

/** One session-owned pipe; only the stream's single collector may write or finish it. */
class MicrophoneInput internal constructor(
    private val child: Process,
    internal val token: String,
) {
    private val input = child.inputStream.buffered()
    private val output = DataOutputStream(child.outputStream.buffered())
    private var frames = 0
    private var finished = false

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
                output.writeInt(-1)
                output.flush()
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
    }

    /** Write one interleaved 48 kHz stereo signed PCM16LE chunk with transport backpressure. */
    suspend fun write(pcm: ByteArray) {
        require(pcm.size in FRAME_BYTES..MAX_CHUNK_BYTES && pcm.size % FRAME_BYTES == 0) { "Invalid PCM chunk size" }
        require(frames + pcm.size / FRAME_BYTES <= MAX_FRAMES) { "Microphone input exceeds 60 seconds of PCM" }
        check(!finished) { "Microphone input already ended" }
        io(stopped = STOPPED) {
            output.writeInt(pcm.size)
            output.write(pcm)
            output.flush()
        }
        frames += pcm.size / FRAME_BYTES
    }

    /** Drain an orderly end of input and return the frame count confirmed by the virtual track. */
    suspend fun finish(): Int {
        require(frames > 0) { "No microphone PCM was sent" }
        check(!finished) { "Microphone input already ended" }
        finished = true
        return io {
            output.writeInt(0)
            output.flush()
            val played = readStatus("FINISHED").toIntOrNull()
            if (played != frames || !child.waitFor(2, TimeUnit.SECONDS) || child.exitValue() != 0) {
                throw IOException("The helper did not confirm completion of all $frames PCM frames")
            }
            played
        }
    }

    /** See [MicrophoneStream.awaitStopped]: the ADB child exits when the helper does. */
    suspend fun awaitStopped(): Nothing {
        child.onExit().await()
        val detail =
            withContext(Dispatchers.IO) {
                // After the child exits, its pipe contains only buffered diagnostics.
                try {
                    readFailureDetail()
                } catch (_: IOException) {
                    // Detach can reap the child and close the pipe before the watcher reads it.
                    null
                }
            }
        throw MicrophoneInjectionException(detail ?: STOPPED)
    }

    internal suspend fun reap(): Unit =
        withContext(Dispatchers.IO) {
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

    private fun readFailureDetail(): String? {
        var detail: String? = null
        repeat(64) {
            val line = readLine() ?: return detail
            if (line.startsWith(ERROR_PREFIX)) detail = line
        }
        return detail
    }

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
        const val MAX_FRAMES = MICROPHONE_SAMPLE_RATE * 60

        /** The helper's own bounds (MicrophoneInjectionMain), named when a write finds it gone. */
        const val STALL_MS = 5_000L
        const val LIFETIME_MS = 90_000L
        private const val ERROR_PREFIX = "Tap microphone injection:"
        private const val STOPPED =
            "The microphone helper stopped: it ends after ${STALL_MS / 1000} s without PCM or ${LIFETIME_MS / 1000} s in all, " +
                "or it was stopped by detach"
    }
}
