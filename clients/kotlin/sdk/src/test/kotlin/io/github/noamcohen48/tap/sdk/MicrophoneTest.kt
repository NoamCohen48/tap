package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.FailureReason
import io.grpc.Status
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Test

class MicrophoneTest : TapClientFixture() {
    @Test
    fun `microphone injection chunks PCM, converts WAV and keeps the failure reason`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                val device = tapScope { connection.attachDevice("emulator-5554") }
                val wav = Files.createTempFile("tap-sdk-mic", ".wav")
                try {
                    // 0.2 s of 24 kHz mono: 9600 frames once converted to 48 kHz stereo.
                    Files.write(wav, wav(channels = 1, rate = 24_000, samples = ShortArray(4_800) { if (it % 2 == 0) 1000 else -1000 }))
                    tapScope {
                        assertEquals(9_600L, device.injectMicrophone(wav, MicrophonePreset.CAMCORDER))
                        assertEquals(2L, device.injectMicrophone(ByteArray(8)))
                        assertEquals(101L, device.injectMicrophone(kotlinx.coroutines.flow.flowOf(ByteArray(4), ByteArray(400))))
                        assertFailsWith<IllegalArgumentException> { device.injectMicrophone(ByteArray(6)) }
                        assertFailsWith<IllegalArgumentException> { device.injectMicrophone(kotlinx.coroutines.flow.flowOf(ByteArray(6))) }
                        val refused = assertFailsWith<ServerException> { device.injectMicrophone(ByteArray(8), MicrophonePreset.VOICE_COMMUNICATION) }
                        assertEquals(io.github.noamcohen48.tap.sdk.FailureReason.MICROPHONE_INJECTION, refused.reason)
                    }
                    val (preset, chunks) = fakeDevices.microphone.first()
                    assertEquals(io.github.noamcohen48.tap.api.v1.MicrophonePreset.MICROPHONE_PRESET_CAMCORDER, preset)
                    assertEquals(List(10) { 3_840 }, chunks)
                    assertEquals(io.github.noamcohen48.tap.api.v1.MicrophonePreset.MICROPHONE_PRESET_MIC, fakeDevices.microphone[1].first)
                } finally {
                    Files.deleteIfExists(wav)
                    tapScope { device.detach() }
                }
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun `a WAV longer than a minute streams in full from a file, with no length limit or deadline`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                val device = tapScope { connection.attachDevice("emulator-5554") }
                val wav = Files.createTempFile("tap-sdk-mic-long", ".wav")
                try {
                    // 75 s of 16 kHz mono: resampled while it streams.
                    Files.write(wav, wav(channels = 1, rate = 16_000, samples = ShortArray(16_000 * 75) { (it % 200).toShort() }))
                    tapScope { assertEquals(48_000L * 75, device.injectMicrophone(wav)) }
                    val chunks = fakeDevices.microphone.single().second
                    assertEquals(48_000L * 75 * 4, chunks.sumOf { it.toLong() })
                    assertTrue(chunks.all { it <= MicrophonePcm.CHUNK_BYTES })
                    assertEquals(48_000 * 4 * 61, MicrophonePcm.fromWav(wav(channels = 2, rate = 48_000, samples = ShortArray(48_000 * 2 * 61))).size)
                } finally {
                    Files.deleteIfExists(wav)
                    tapScope { device.detach() }
                }
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun `streaming WAV conversion gives exactly what converting the whole file at once gives`() {
        for (rate in listOf(8_000, 11_025, 22_050, 44_100, 48_000, 96_000)) {
            for (channels in 1..2) {
                val frames = 4_800 * 3 + 37 // several read blocks and a ragged end
                val samples = ShortArray(frames * channels) { ((it * 7919) % 65_536 - 32_768).toShort() }
                val expected = wholeFileConversion(channels, rate, samples)
                assertTrue(expected.contentEquals(MicrophonePcm.fromWav(wav(channels, rate, samples))), "rate $rate, $channels channels")
            }
        }
    }

    /** The pre-streaming whole-file algorithm, kept as the reference the streaming reader must match. */
    private fun wholeFileConversion(
        channels: Int,
        rate: Int,
        samples: ShortArray,
    ): ByteArray {
        val frames = samples.size / channels
        val outFrames = maxOf(1, (frames.toLong() * 48_000 / rate).toInt())
        val out = java.nio.ByteBuffer.allocate(outFrames * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val step = rate.toDouble() / 48_000
        fun sample(
            frame: Int,
            channel: Int,
        ) = samples[frame * channels + if (channels == 1) 0 else channel].toInt()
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

    @Test
    fun `an open microphone is live before the block, and plays live writes with a pause between them`() =
        onDevice { device ->
            val frames =
                device.microphone(MicrophonePreset.VOICE_RECOGNITION) {
                    assertEquals("clock-1" to 1_000L, clockId to startedMonotonicNs)
                    write(ByteArray(10_000))
                    delay(300) // a gap: the device plays silence, the call stays open
                    write(ByteArray(4))
                    awaitPlayed()
                    framesPlayed
                }
            assertEquals(2_501L, frames)
            assertEquals("quiet", device.microphone { "quiet" }) // apps hear silence without any write
            assertFailsWith<IllegalArgumentException> { device.microphone { write(ByteArray(6)) } }
            val (preset, chunks) = fakeDevices.microphone.first()
            assertEquals(io.github.noamcohen48.tap.api.v1.MicrophonePreset.MICROPHONE_PRESET_VOICE_RECOGNITION, preset)
            assertEquals(listOf(3_840, 3_840, 2_320, 4), chunks)
        }

    @Test
    fun `play runs in the background in calling order and knows when it was heard`() =
        onDevice { device ->
            fakeDevices.microphoneGate = CompletableDeferred()
            var outside: Microphone? = null
            device.microphone {
                outside = this
                val first = play(ByteArray(48_000 * 4)) // a second: more than runs ahead of the device
                val second = play(kotlinx.coroutines.flow.flowOf(ByteArray(400), ByteArray(400)))
                delay(200)
                assertFalse(first.done || second.done)
                assertNull(first.startedMonotonicNs)
                assertTrue(device.supports(Capability.INJECT_MICROPHONE)) // the test goes on meanwhile
                fakeDevices.microphoneGate.complete(Unit)
                second.await()
                assertTrue(first.done)
                assertEquals(48_000L to 200L, first.frames to second.frames)
                assertEquals(1_000L, first.startedMonotonicNs)
                assertTrue(first.finishedMonotonicNs!! <= second.finishedMonotonicNs!!)
                assertEquals(48_200L, framesPlayed)
            }
            assertFailsWith<IllegalStateException> { outside!!.write(ByteArray(4)) }
            assertFailsWith<IllegalStateException> { outside!!.play(ByteArray(4)) }
        }

    @Test
    fun `a playback is done before the one after it`() =
        onDevice { device ->
            device.microphone {
                // Its source takes a while to close: the next one starts and ends meanwhile.
                val first = play(MicrophoneAudio(kotlinx.coroutines.flow.flowOf(ByteArray(4)), { Thread.sleep(500) }))
                play(ByteArray(4)).await()
                assertTrue(first.done)
            }
        }

    @Test
    fun `leaving the block plays out the rest`() =
        onDevice { device ->
            var playback: Playback? = null
            device.microphone { playback = play(ByteArray(48_000 * 4 * 2)) }
            assertTrue(playback!!.done)
            assertEquals(96_000 * 4, fakeDevices.microphone.single().second.sum())
        }

    @Test
    fun `stopping a playback drops the rest of it only`() =
        onDevice { device ->
            fakeDevices.microphoneGate = CompletableDeferred()
            device.microphone {
                val long = play(ByteArray(48_000 * 4 * 60))
                val queued = play(ByteArray(48_000 * 4 * 60))
                val short = play(ByteArray(400))
                delay(200)
                queued.stop()
                long.stop()
                fakeDevices.microphoneGate.complete(Unit)
                short.await()
                long.await()
                queued.await()
                assertTrue(long.frames in 1..MicrophonePcm.LEAD_FRAMES + 960, "${long.frames}")
                assertEquals(0L to 100L, queued.frames to short.frames)
            }
        }

    @Test
    fun `abort stops the audio at once and leaves the block quietly`() =
        onDevice { device ->
            fakeDevices.microphoneGate = CompletableDeferred()
            val result =
                device.microphone {
                    val playback = play(ByteArray(48_000 * 4 * 60))
                    abort()
                    assertTrue("stopped" in assertFailsWith<TapException> { playback.await() }.message.orEmpty())
                    assertFailsWith<TapException> { write(ByteArray(4)) }
                    assertFailsWith<TapException> { awaitPlayed() }
                    "went on"
                }
            assertEquals("went on", result)
            fakeDevices.microphoneCancelled.await()
        }

    @Test
    fun `a failing audio source stops the microphone and is thrown`() =
        onDevice { device ->
            val thrown =
                assertFailsWith<IllegalStateException> {
                    device.microphone {
                        play(kotlinx.coroutines.flow.flow { emit(ByteArray(4)); error("no more speech") })
                        delay(10_000)
                    }
                }
            assertEquals("no more speech", thrown.message)
            val notWav = Files.write(Files.createTempFile("tap-sdk", ".wav"), ByteArray(20))
            assertFailsWith<IllegalArgumentException> { device.microphone { play(notWav) } }
        }

    @Test
    fun `an exception in the block or a cancellation stops the call, and a refusal never runs the block`() =
        onDevice { device ->
            fakeDevices.microphoneGate = CompletableDeferred()
            val thrown =
                assertFailsWith<IllegalStateException> {
                    device.microphone {
                        write(ByteArray(4))
                        error("the test gave up")
                    }
                }
            assertEquals("the test gave up", thrown.message)
            fakeDevices.microphoneCancelled.await()
            fakeDevices.microphoneCancelled = CompletableDeferred()
            assertNull(kotlinx.coroutines.withTimeoutOrNull(300) { device.injectMicrophone(ByteArray(48_000 * 4)) })
            fakeDevices.microphoneCancelled.await()
            val refused =
                assertFailsWith<ServerException> { device.microphone(MicrophonePreset.VOICE_COMMUNICATION) { error("ran although nobody hears it") } }
            assertEquals(io.github.noamcohen48.tap.sdk.FailureReason.MICROPHONE_INJECTION, refused.reason)
        }

    @Test
    fun `a microphone stopped by cancellation, abort or the server never reports another failure`() {
        // The call and the writers end at the same time on other threads: enough rounds to meet every order.
        val audio = ByteArray(48_000 * 4)
        onDevice { device ->
            fakeDevices.microphoneGate = CompletableDeferred()
            repeat(300) { round ->
                val live = CompletableDeferred<Unit>()
                val call =
                    async(Dispatchers.Default) {
                        device.microphone {
                            val playback = play(audio)
                            live.complete(Unit)
                            if (round % 2 == 0) playback.await() else awaitPlayed()
                        }
                    }
                live.await()
                call.cancel()
                val ended = runCatching { call.await() }.exceptionOrNull()
                assertTrue(ended is kotlinx.coroutines.CancellationException, "round $round: $ended")

                val aborted =
                    device.microphone {
                        play(audio)
                        abort()
                        "went on"
                    }
                assertEquals("went on", aborted)
            }
        }
        onDevice { device ->
            fakeDevices.microphoneGate = CompletableDeferred<Unit>().apply { completeExceptionally(Status.UNAVAILABLE.withDescription("helper died").asException()) }
            repeat(300) { round ->
                val failure =
                    runCatching {
                        device.microphone {
                            val playback = play(audio)
                            if (round % 2 == 0) playback.await() else awaitPlayed()
                        }
                    }.exceptionOrNull()
                assertTrue(failure is ServerException && "helper died" in failure.message.orEmpty(), "round $round: $failure")
            }
        }
    }

    @Test
    fun `an open microphone is held back by a device that takes nothing, instead of buffering`() =
        onDevice { device ->
            fakeDevices.microphoneGate = CompletableDeferred()
            val written = java.util.concurrent.atomic.AtomicInteger()
            val call =
                async {
                    device.microphone {
                        repeat(1_000) {
                            write(ByteArray(MicrophonePcm.CHUNK_BYTES))
                            written.incrementAndGet()
                        }
                        awaitPlayed()
                        framesPlayed
                    }
                }
            fakeDevices.microphoneStarted.await()
            delay(500)
            assertEquals(25, written.get()) // half a second
            fakeDevices.microphoneGate.complete(Unit)
            assertEquals(1_000L * MicrophonePcm.CHUNK_BYTES / 4, call.await())
        }

    @Test
    fun `the server plays all of the audio itself, and says how far it is`() =
        onDevice { device ->
            assertEquals(MicrophoneState.IDLE, device.microphoneStatus().state)
            val started = device.startMicrophone(ByteArray(48_000 * 4 * 2), MicrophonePreset.CAMCORDER)
            assertTrue(started.playing)
            assertEquals(MicrophonePreset.CAMCORDER, started.preset)
            assertEquals(2.seconds, started.total)
            assertNull(started.endedMonotonicNs)
            val stopped = device.stopMicrophone()
            assertEquals(MicrophoneState.STOPPED, stopped.state)
            assertEquals(0.5.seconds, stopped.played)
            assertFailsWith<IllegalArgumentException> { device.startMicrophone(ByteArray(6)) }
        }

    @Test
    fun `detach stops an open-ended injection at once instead of waiting for it to drain`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                val device = tapScope { connection.attachDevice("emulator-5554") }
                tapScope {
                    val call =
                        async {
                            runCatching {
                                device.injectMicrophone(
                                    kotlinx.coroutines.flow.flow {
                                        while (true) {
                                            emit(ByteArray(MicrophonePcm.CHUNK_BYTES))
                                            delay(20)
                                        }
                                    },
                                )
                            }
                        }
                    fakeDevices.microphoneStarted.await()
                    delay(100)
                    withTimeout(10_000) { device.detach() }
                    val failure = call.await().exceptionOrNull()
                    assertTrue(failure is TapException && "detached" in failure.message.orEmpty(), "$failure")
                }
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun `a mono WAV is duplicated to both channels and resampled to 48 kHz`() {
        val pcm = MicrophonePcm.fromWav(wav(channels = 1, rate = 48_000, samples = shortArrayOf(1000, -2000)))
        val samples = java.nio.ByteBuffer.wrap(pcm).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        assertEquals(listOf<Short>(1000, 1000, -2000, -2000), List(samples.remaining()) { samples.get(it) })
        assertEquals(8, MicrophonePcm.fromWav(wav(channels = 2, rate = 96_000, samples = ShortArray(8))).size)
        assertFailsWith<IllegalArgumentException> { MicrophonePcm.fromWav(ByteArray(44)) }
    }

    @Test
    fun `a piped WAV size means to the end, and bad sizes or formats are refused, never looped on`() {
        fun withDataSize(
            bytes: ByteArray,
            size: Int,
        ) = bytes.copyOf().also { java.nio.ByteBuffer.wrap(it).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(40, size) }
        val stereo = wav(channels = 2, rate = 48_000, samples = ShortArray(8))
        assertEquals(16, MicrophonePcm.fromWav(withDataSize(stereo, -1)).size) // 0xFFFFFFFF: written to a pipe
        assertEquals(16, MicrophonePcm.fromWav(withDataSize(stereo, -8)).size) // 0xFFFFFFF8 once looped forever
        val unknownChunkFirst =
            stereo.copyOfRange(0, 12) + "LIST".toByteArray() + byteArrayOf(-8, -1, -1, 127) + stereo.copyOfRange(12, stereo.size)
        assertFailsWith<IllegalArgumentException> { MicrophonePcm.fromWav(unknownChunkFirst) } // ends the scan before fmt
        val shortFmt = stereo.copyOf().also { java.nio.ByteBuffer.wrap(it).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(16, 12) }
        assertFailsWith<IllegalArgumentException> { MicrophonePcm.fromWav(shortFmt) }
        val eightBit = stereo.copyOf().also { java.nio.ByteBuffer.wrap(it).order(java.nio.ByteOrder.LITTLE_ENDIAN).putShort(34, 8) }
        assertFailsWith<IllegalArgumentException> { MicrophonePcm.fromWav(eightBit) }
    }

    private fun wav(
        channels: Int,
        rate: Int,
        samples: ShortArray,
        extensible: Boolean = false,
    ): ByteArray {
        val data = samples.size * 2
        val formatSize = if (extensible) 40 else 16
        return java.nio.ByteBuffer
            .allocate(28 + formatSize + data)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .apply {
                put("RIFF".toByteArray()).putInt(20 + formatSize + data).put("WAVE".toByteArray())
                put("fmt ".toByteArray()).putInt(formatSize).putShort(if (extensible) 0xfffe.toShort() else 1)
                putShort(channels.toShort()).putInt(rate)
                putInt(rate * channels * 2).putShort((channels * 2).toShort()).putShort(16)
                if (extensible) {
                    putShort(22).putShort(16).putInt(3)
                    putLong(0x0010000000000001).putLong(0x719b3800aa000080)
                }
                put("data".toByteArray()).putInt(data)
                samples.forEach { putShort(it) }
            }.array()
    }

    @Test
    fun `an extensible WAV has to identify the PCM subformat`() {
        val extensible = wav(channels = 2, rate = 48_000, samples = ShortArray(8), extensible = true)
        assertEquals(16, MicrophonePcm.fromWav(extensible).size)
        extensible[59] = 0 // Same leading format tag, different GUID.
        assertFailsWith<IllegalArgumentException> { MicrophonePcm.fromWav(extensible) }
    }
}
