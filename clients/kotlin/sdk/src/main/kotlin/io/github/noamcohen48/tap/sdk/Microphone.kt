package io.github.noamcohen48.tap.sdk

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Which recordings [Device.injectMicrophone] replaces: the capture preset (Android
 * `MediaRecorder.AudioSource`) an app opens its microphone stream with.
 */
enum class MicrophonePreset {
    /** `AudioSource.MIC`: what most recorders use. */
    MIC,
    CAMCORDER,
    VOICE_RECOGNITION,

    /** Calls and VoIP apps. */
    VOICE_COMMUNICATION,
}

/** Microphone injection's wire format: 48 kHz, 2 channels, signed 16-bit little-endian PCM. */
object MicrophonePcm {
    const val SAMPLE_RATE = 48_000
    const val FRAME_BYTES = 4
    const val MAX_CHUNK_BYTES = 32_768
    const val MAX_SECONDS = 60

    /** 20 ms per message: small enough that a cancelled call stops promptly. */
    internal const val CHUNK_BYTES = SAMPLE_RATE * FRAME_BYTES / 50

    // KSDATAFORMAT_SUBTYPE_PCM, serialized in the WAV GUID byte order.
    private val pcmSubformat = byteArrayOf(1, 0, 0, 0, 0, 0, 0x10, 0, 0x80.toByte(), 0, 0, 0xaa.toByte(), 0, 0x38, 0x9b.toByte(), 0x71)

    /**
     * The PCM of a 16-bit PCM WAV file's [bytes] as 48 kHz stereo PCM16LE: mono is duplicated to
     * both channels, another sample rate is resampled linearly. Anything but 1 or 2 channels of
     * 16-bit integer PCM (`WAVE_FORMAT_PCM` or its extensible form), or more than 60 s, is refused
     * with [IllegalArgumentException]. A data size past the end of the file (a WAV written to a
     * pipe) means "to the end".
     */
    fun fromWav(bytes: ByteArray): ByteArray {
        val wav = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(bytes.size >= 12 && ascii(bytes, 0) == "RIFF" && ascii(bytes, 8) == "WAVE") { "not a RIFF/WAVE file" }
        var format = -1
        var channels = 0
        var rate = 0
        var bits = 0
        var data: ByteBuffer? = null
        val total = bytes.size.toLong()
        var offset = 12L
        while (offset + 8 <= total) {
            val at = offset.toInt()
            val id = ascii(bytes, at)
            val size = wav.getInt(at + 4).toLong() and 0xffffffffL
            val body = offset + 8
            val fits = body + size <= total
            if (id == "data") {
                val length = (if (fits) size else total - body).toInt()
                data = ByteBuffer.wrap(bytes, body.toInt(), length).slice().order(ByteOrder.LITTLE_ENDIAN)
                if (!fits) break
            } else if (!fits) {
                break // a truncated chunk after the audio is ignored; before it, fmt or data is missing
            } else if (id == "fmt ") {
                require(size >= 16) { "fmt chunk shorter than 16 bytes" }
                val b = body.toInt()
                format = wav.getShort(b).toInt() and 0xffff
                if (format == 0xfffe) {
                    // WAVE_FORMAT_EXTENSIBLE
                    require(size >= 40) { "extensible fmt chunk shorter than 40 bytes" }
                    require(bytes.copyOfRange(b + 24, b + 40).contentEquals(pcmSubformat)) { "expected the extensible PCM subformat" }
                    format = 1
                }
                channels = wav.getShort(b + 2).toInt() and 0xffff
                rate = wav.getInt(b + 4)
                bits = wav.getShort(b + 14).toInt() and 0xffff
            }
            offset = body + size + (size and 1L)
        }
        require(format != -1) { "no fmt chunk" }
        require(format == 1 && bits == 16 && channels in 1..2 && rate > 0) {
            "expected 16-bit PCM WAV with 1 or 2 channels, not format $format, $bits-bit, $channels channels"
        }
        val samples = requireNotNull(data) { "no data chunk" }.asShortBuffer()
        val frames = samples.remaining() / channels
        require(frames > 0) { "the WAV has no audio" }
        require(frames.toLong() <= rate.toLong() * MAX_SECONDS) { "the WAV is longer than $MAX_SECONDS s" }
        val outFrames = maxOf(1, (frames.toLong() * SAMPLE_RATE / rate).toInt())
        val out = ByteBuffer.allocate(outFrames * FRAME_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val step = rate.toDouble() / SAMPLE_RATE
        fun sample(
            frame: Int,
            channel: Int,
        ) = samples.get(frame * channels + if (channels == 1) 0 else channel).toInt()
        for (i in 0 until outFrames) {
            val position = i * step
            val j = minOf(position.toInt(), frames - 1)
            val k = minOf(j + 1, frames - 1)
            val t = position - j
            for (c in 0..1) {
                val a = sample(j, c)
                out.putShort((a + (sample(k, c) - a) * t).toInt().toShort())
            }
        }
        return out.array()
    }

    internal fun checkPcm(pcm: ByteArray) {
        require(pcm.isNotEmpty() && pcm.size % FRAME_BYTES == 0) { "pcm must be a non-empty run of whole $FRAME_BYTES-byte frames, not ${pcm.size} bytes" }
        require(pcm.size.toLong() <= SAMPLE_RATE.toLong() * FRAME_BYTES * MAX_SECONDS) { "pcm is longer than $MAX_SECONDS s" }
    }

    internal fun checkChunk(chunk: ByteArray) =
        require(chunk.size in FRAME_BYTES..MAX_CHUNK_BYTES && chunk.size % FRAME_BYTES == 0) {
            "each chunk must be $FRAME_BYTES..$MAX_CHUNK_BYTES bytes of whole frames, not ${chunk.size}"
        }

    private fun ascii(
        bytes: ByteArray,
        at: Int,
    ) = String(bytes, at, 4, Charsets.US_ASCII)
}
