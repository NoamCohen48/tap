package io.github.noamcohen48.tap.daemon.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OpusPcmTest {
    @Test fun `every rate and channel count decodes to 20 ms of little-endian samples at the tone's level`() {
        val packets = OpusTone.packets(25, 0.5)
        for (rate in OpusPcm.SAMPLE_RATES) {
            for (channels in 1..2) {
                val decoder = OpusPcm(rate, channels)
                val pcm = packets.map { decoder.decode(it) }
                assertTrue(pcm.all { it.size == rate / 50 * channels * 2 }, "$rate/$channels: ${pcm.map { it.size }.distinct()}")
                // Past the codec's start-up, the loudest sample is the tone's own amplitude.
                val samples = pcm.drop(5).flatMap { p -> List(p.size / 2) { (p[2 * it].toInt() and 0xff) or (p[2 * it + 1].toInt() shl 8) } }
                assertTrue(samples.max() in 14_000..19_000, "$rate/$channels peaks at ${samples.max()}")
            }
        }
    }

    @Test fun `the level of nothing and of digital silence is the floor, a full-scale square is 0 dB`() {
        val meter = LevelMeter()
        assertEquals(-100.0, meter.level().peakDbfs)
        meter.add(ShortArray(960), 960)
        assertEquals(-100.0, meter.level().rmsDbfs)
        val loud = LevelMeter().apply { add(ShortArray(960) { Short.MIN_VALUE }, 960) }.level()
        assertEquals(0.0, loud.peakDbfs, 1e-9)
        assertEquals(0.0, loud.rmsDbfs, 1e-9)
        // Only the valid part of the shared buffer counts.
        val part = LevelMeter().apply { add(ShortArray(10) { if (it < 5) 0 else 1_000 }, 5) }.level()
        assertEquals(-100.0, part.peakDbfs)
    }
}
