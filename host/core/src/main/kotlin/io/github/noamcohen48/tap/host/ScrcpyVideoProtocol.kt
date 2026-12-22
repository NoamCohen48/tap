package io.github.noamcohen48.tap.host

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream

/** A refused capture or malformed external bitstream, not an AUT/driver failure. */
open class VideoException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

/**
 * A capture's scrcpy server, forward or JAR may still be on the device: the caller must start no
 * new capture on this serial until [retry], the same cleanup again, has returned.
 */
class VideoCleanupException(
    message: String,
    cause: Throwable,
    val retry: suspend () -> Unit,
) : VideoException(message, cause)

sealed interface VideoPacket {
    data class Session(
        val width: Int,
        val height: Int,
    ) : VideoPacket

    /** H.264 Annex B access unit (or SPS/PPS when [configuration]); bytes are immutable after receipt. */
    data class Data(
        val bytes: ByteArray,
        val ptsUs: Long,
        val key: Boolean,
        val configuration: Boolean,
    ) : VideoPacket
}

/**
 * Independently implemented reader for scrcpy 4.1's video-only socket, not copied code.
 * Protocol reference: Genymobile/scrcpy 2926c06c5dc3064ae6d8db706f1a98a37cfcf3f0,
 * server/.../device/Streamer.java. Older releases have different flags and headers: reject them.
 * The caller consumes the forward handshake's dummy byte before constructing this reader.
 */
class ScrcpyVideoProtocol(
    input: InputStream,
) {
    private val input = DataInputStream(input)
    private var session = false

    init {
        if (this.input.readInt() != 0x68323634) throw VideoException("Capture did not negotiate H.264")
    }

    fun next(): VideoPacket {
        val flags = input.readInt()
        val middle = input.readInt()
        val size = input.readInt()
        if (flags < 0) {
            if ((flags and 0x7ffffffe) != 0 || middle !in 1..8192 || size !in 1..8192) {
                throw VideoException("Invalid video session header")
            }
            session = true
            return VideoPacket.Session(middle, size)
        }
        if (!session) throw VideoException("Video packet arrived before session metadata")
        if (size !in 1..MAX_PACKET_BYTES) throw VideoException("Invalid video packet size: $size")
        val configuration = flags and 0x40000000 != 0
        val key = flags and 0x20000000 != 0
        val ptsUs = ((flags.toLong() and 0x1fffffff) shl 32) or (middle.toLong() and 0xffffffffL)
        if (configuration && (key || ptsUs != 0L)) throw VideoException("Invalid codec configuration flags")
        val bytes = ByteArray(size)
        input.readFully(bytes)
        return VideoPacket.Data(bytes, ptsUs, key, configuration)
    }

    companion object {
        const val MAX_PACKET_BYTES = 1024 * 1024
    }
}

/** The scrcpy server version Tap launches first; [SCRCPY_SERVER_VERSIONS] lists every one it speaks. */
const val SCRCPY_SERVER_VERSION = "4.1"

/**
 * Server releases whose video socket is byte-identical to 4.1's (`Streamer`, `DesktopConnection`
 * handshake and the options Tap passes are unchanged through 5.1). The server refuses a client of
 * another version, so [ScrcpyVideoSource] relaunches once with the version the server names.
 */
val SCRCPY_SERVER_VERSIONS = setOf("4.1", "5.0", "5.0.1", "5.1")

/** What one scrcpy server launch captures: a shared video stream ([VideoSettings]) or one recording's audio ([AudioSettings]). */
sealed interface ScrcpyCapture

/**
 * What one capture asks the device encoder for. Producers are shared only between readers that
 * ask for the same settings: a recording at another size runs its own encoder.
 */
data class VideoSettings(
    /** Long edge in pixels; 0 = the display's own size. */
    val maxSize: Int = DEFAULT_MAX_SIZE,
    val maxFps: Int = DEFAULT_MAX_FPS,
    val bitRate: Int = DEFAULT_BIT_RATE,
) : ScrcpyCapture {
    init {
        require(maxSize in 0..8192) { "max_size must be between 0 and 8192" }
        require(maxFps in 1..120) { "max_fps must be between 1 and 120" }
        require(bitRate in 100_000..100_000_000) { "bit rate must be between 100 kbit/s and 100 Mbit/s" }
    }

    companion object {
        const val DEFAULT_MAX_SIZE = 1024
        const val DEFAULT_MAX_FPS = 15
        const val DEFAULT_BIT_RATE = 2_000_000

        /** A recording's settings: a smaller long edge gets a proportionally lower bit rate (≥ 500 kbit/s). */
        fun forRecording(maxSize: Int?): VideoSettings {
            val size = maxSize ?: DEFAULT_MAX_SIZE
            val rate =
                if (size in 1 until DEFAULT_MAX_SIZE) {
                    (DEFAULT_BIT_RATE.toLong() * size / DEFAULT_MAX_SIZE).toInt().coerceAtLeast(500_000)
                } else {
                    DEFAULT_BIT_RATE
                }
            return VideoSettings(size, DEFAULT_MAX_FPS, rate)
        }
    }
}

/**
 * One recording's Opus audio. [source] is scrcpy's: `output` (remote submix; local playback is
 * redirected away from the speakers), `playback` (Android 13+ playback capture, duplicated so
 * the device keeps playing) or `mic`.
 */
data class AudioSettings(
    val source: String,
    val bitRate: Int = DEFAULT_BIT_RATE,
) : ScrcpyCapture {
    init {
        require(source in SOURCES) { "audio source must be one of ${SOURCES.joinToString()}" }
        require(bitRate in 6_000..510_000) { "Opus bit rate must be between 6 and 510 kbit/s" }
    }

    companion object {
        val SOURCES = setOf("output", "playback", "mic")
        const val DEFAULT_BIT_RATE = 128_000
    }
}

/** Fixed, passive server invocation. Keeping its argv below 256 bytes avoids a tested Samsung native crash. */
internal fun videoServerArguments(
    scid: String,
    version: String = SCRCPY_SERVER_VERSION,
    capture: ScrcpyCapture = VideoSettings(),
): List<String> {
    require(scid.matches(Regex("[0-7][0-9a-f]{7}")))
    require(version in SCRCPY_SERVER_VERSIONS) { "unsupported scrcpy server version $version" }
    val stream =
        when (capture) {
            is VideoSettings ->
                listOf(
                    "audio=false",
                    "max_size=${capture.maxSize}",
                    "max_fps=${capture.maxFps}",
                    "video_bit_rate=${capture.bitRate}",
                    "video_codec_options=i-frame-interval=1",
                )
            is AudioSettings ->
                listOfNotNull(
                    "video=false",
                    "audio_source=${capture.source}",
                    "audio_codec=opus",
                    "audio_bit_rate=${capture.bitRate}",
                    "audio_dup=true".takeIf { capture.source == "playback" },
                )
        }
    return listOf(
        "app_process",
        "/",
        "--nice-name=tapv-$scid",
        "com.genymobile.scrcpy.Server",
        version,
        "scid=$scid",
        "tunnel_forward=true",
        "control=false",
        "power_on=false",
        "cleanup=false",
    ).plus(stream).also { require(it.joinToString(" ").toByteArray(Charsets.UTF_8).size < 256) }
}

internal fun videoServerPath(scid: String): String {
    videoServerArguments(scid) // validates the namespace before it enters an Android shell
    return "/data/local/tmp/tap-video-$scid.jar"
}
