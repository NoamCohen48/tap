package io.github.noamcohen48.tap.host

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.DataInputStream
import java.io.InputStream
import java.nio.file.Path

/** One Opus packet, or the stream's `OpusHead` when [configuration]. [ptsUs] is the device's capture time. */
class AudioPacket(
    val bytes: ByteArray,
    val ptsUs: Long,
    val configuration: Boolean,
)

/** An audio packet and its full receipt on the host ([MediaClock], and the wall clock). */
class AudioSample(
    val packet: AudioPacket,
    val receivedMonotonicNs: Long,
    val receivedEpochMs: Long = System.currentTimeMillis(),
)

/** A closeable audio producer. [interrupt] must unblock a read that waits on a silent device. */
interface AudioStreamSource {
    suspend fun run(receive: suspend (AudioSample) -> Unit)

    fun interrupt()
}

/**
 * Independently implemented reader for scrcpy 4.1's audio-only socket, not copied code
 * (Genymobile/scrcpy 2926c06c5dc3064ae6d8db706f1a98a37cfcf3f0, server/.../device/Streamer.java):
 * a codec id (0 = the device cannot capture audio, 1 = the server failed), then 12-byte packet
 * headers (pts with config/key flags, size). The server already reduced the Opus configuration
 * packet to `OpusHead`. The caller consumes the handshake byte and device name first.
 */
class ScrcpyAudioProtocol(
    input: InputStream,
) {
    private val input = DataInputStream(input)

    init {
        when (val codec = this.input.readInt()) {
            OPUS -> Unit
            0 -> throw VideoException("The device cannot capture this audio source")
            1 -> throw VideoException("The device's audio capture failed to start")
            else -> throw VideoException("Audio capture did not negotiate Opus (codec 0x${codec.toString(16)})")
        }
    }

    fun next(): AudioPacket {
        val ptsAndFlags = input.readLong()
        val size = input.readInt()
        if (ptsAndFlags < 0) throw VideoException("Invalid audio packet header")
        if (size !in 1..MAX_PACKET_BYTES) throw VideoException("Invalid audio packet size: $size")
        val configuration = ptsAndFlags and CONFIG != 0L
        val bytes = ByteArray(size)
        input.readFully(bytes)
        if (configuration && !String(bytes, 0, minOf(8, size), Charsets.US_ASCII).startsWith("OpusHead")) {
            throw VideoException("Audio configuration is not an OpusHead")
        }
        return AudioPacket(bytes, ptsAndFlags and PTS_MASK, configuration)
    }

    private companion object {
        const val OPUS = 0x6f707573
        const val CONFIG = 1L shl 62
        const val PTS_MASK = (1L shl 61) - 1
        const val MAX_PACKET_BYTES = 64 * 1024
    }
}

/**
 * One scrcpy server launch capturing audio only (`video=false`): Opus from the source in
 * [settings]. The daemon shares one launch per device and source between its recording and its
 * live listeners.
 */
class ScrcpyAudioSource(
    adb: Adb,
    serial: String,
    server: Path,
    settings: AudioSettings,
) : AudioStreamSource {
    private val session = ScrcpyServerSession(adb, serial, server, settings)

    override fun interrupt() = session.interrupt()

    override suspend fun run(receive: suspend (AudioSample) -> Unit) {
        session.run { input, ready ->
            val protocol = ScrcpyAudioProtocol(input)
            var started = false
            while (true) {
                currentCoroutineContext().ensureActive()
                val packet = protocol.next()
                val sample = AudioSample(packet, MediaClock.nowNs())
                if (!started && packet.configuration) {
                    started = true
                    ready() // nothing playing sends nothing: idle is normal from here on
                }
                receive(sample)
            }
        }
    }
}
