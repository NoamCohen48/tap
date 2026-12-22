package io.github.noamcohen48.tap.daemon.core

import io.github.jaredmdobson.concentus.OpusApplication
import io.github.jaredmdobson.concentus.OpusEncoder
import kotlin.math.PI
import kotlin.math.sin

/** Real Opus packets of a 440 Hz tone, as scrcpy sends them: 48 kHz stereo, 20 ms each. */
internal object OpusTone {
    private const val RATE = 48_000
    private const val FRAMES = RATE / 50

    fun packets(
        count: Int,
        amplitude: Double,
    ): List<ByteArray> {
        val encoder = OpusEncoder(RATE, 2, OpusApplication.OPUS_APPLICATION_AUDIO)
        val out = ByteArray(4_000)
        return List(count) { n ->
            val pcm =
                ShortArray(FRAMES * 2) { i ->
                    (amplitude * Short.MAX_VALUE * sin(2 * PI * 440 * (n * FRAMES + i / 2) / RATE)).toInt().toShort()
                }
            out.copyOf(encoder.encode(pcm, 0, FRAMES, out, 0, out.size))
        }
    }
}
