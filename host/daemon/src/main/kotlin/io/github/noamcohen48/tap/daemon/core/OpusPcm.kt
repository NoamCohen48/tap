package io.github.noamcohen48.tap.daemon.core

import io.github.jaredmdobson.concentus.OpusDecoder
import io.github.noamcohen48.tap.api.v1.AudioLevel
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Decodes one stream's Opus packets, in order, to interleaved signed 16-bit PCM. Opus decodes to
 * any of its own rates and to mono directly, so nothing is resampled here.
 */
internal class OpusPcm(
    private val sampleRate: Int,
    private val channels: Int,
) {
    private val decoder = OpusDecoder(sampleRate, channels)
    private val samples = ShortArray(sampleRate / 1_000 * MAX_PACKET_MS * channels)

    /** Decodes [packet] and gives [use] the shared sample buffer and how many of its samples are valid. */
    fun <T> decode(
        packet: ByteArray,
        use: (ShortArray, Int) -> T,
    ): T {
        val frames = decoder.decode(packet, 0, packet.size, samples, 0, samples.size / channels, false)
        return use(samples, frames * channels)
    }

    /** [packet] as little-endian bytes. */
    fun decode(packet: ByteArray): ByteArray =
        decode(packet) { decoded, count ->
            ByteArray(count * 2).also { bytes ->
                for (i in 0 until count) {
                    bytes[2 * i] = decoded[i].toByte()
                    bytes[2 * i + 1] = (decoded[i].toInt() shr 8).toByte()
                }
            }
        }

    companion object {
        /** The longest Opus packet (RFC 6716). */
        private const val MAX_PACKET_MS = 120

        /** The rates Opus decodes to. */
        val SAMPLE_RATES = setOf(8_000, 12_000, 16_000, 24_000, 48_000)
    }
}

/** The loudest sample and the average loudness of everything [add]ed. Not thread-safe. */
internal class LevelMeter {
    private var peak = 0
    private var squares = 0.0
    private var count = 0L

    fun add(
        samples: ShortArray,
        size: Int,
    ) {
        for (i in 0 until size) {
            val value = samples[i].toInt()
            peak = maxOf(peak, abs(value))
            squares += value.toDouble() * value
        }
        count += size
    }

    fun level(): AudioLevel =
        AudioLevel
            .newBuilder()
            .setPeakDbfs(dbfs(peak.toDouble()))
            .setRmsDbfs(dbfs(if (count == 0L) 0.0 else sqrt(squares / count)))
            .build()

    private fun dbfs(value: Double): Double = if (value <= 0) SILENCE_DBFS else maxOf(SILENCE_DBFS, 20 * log10(value / FULL_SCALE))

    companion object {
        const val SILENCE_DBFS = -100.0
        private const val FULL_SCALE = 32_768.0
    }
}
