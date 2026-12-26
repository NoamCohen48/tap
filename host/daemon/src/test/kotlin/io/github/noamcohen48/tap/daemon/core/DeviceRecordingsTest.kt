package io.github.noamcohen48.tap.daemon.core

import io.github.noamcohen48.tap.host.AudioPacket
import io.github.noamcohen48.tap.host.AudioSample
import io.github.noamcohen48.tap.host.AudioStreamSource
import io.github.noamcohen48.tap.host.MediaClock
import io.github.noamcohen48.tap.host.RecordingActiveException
import io.github.noamcohen48.tap.host.RecordingException
import io.github.noamcohen48.tap.host.ScrcpyRecorder
import io.github.noamcohen48.tap.host.VideoException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertFailsWith

/** Several recordings of one attachment, told apart by name. */
class DeviceRecordingsTest {
    @TempDir lateinit var temp: Path

    private val running = java.util.concurrent.atomic.AtomicInteger()
    private var made = 0
    private var refuse = false

    /** Starts at once and records until it is stopped. */
    private inner class Audio : AudioStreamSource {
        override fun interrupt() = Unit

        override suspend fun run(receive: suspend (AudioSample) -> Unit) {
            if (refuse) throw VideoException("refused")
            running.incrementAndGet()
            try {
                receive(AudioSample(AudioPacket("OpusHead".toByteArray() + ByteArray(11), 0, true), MediaClock.nowNs()))
                awaitCancellation()
            } finally {
                running.decrementAndGet()
            }
        }
    }

    private fun recordings() =
        DeviceRecordings("serial") {
            made++
            DeviceRecording("serial", temp, ScrcpyRecorder("serial", temp, "missing-scrcpy"), null, { Audio() })
        }

    @Test fun `names keep recordings apart, a taken name and a fifth recording are refused`() =
        runBlocking<Unit> {
            val recordings = recordings()
            recordings.start(video = false, audioSource = "mic")
            recordings.start(video = false, audioSource = "mic", name = "steps")
            assertEquals(2, running.get())
            val taken = assertFailsWith<RecordingActiveException> { recordings.start(video = false, audioSource = "mic", name = "steps") }
            assertTrue("'steps'" in taken.message!!, taken.message)
            assertEquals("mp4", recordings.finish("steps") { _, format, _, _ -> format })
            val unknown = assertFailsWith<RecordingException> { recordings.finish("steps") { _, _, _, _ -> } }
            assertTrue("running: ''" in unknown.message!!, unknown.message)
            // The freed recorder is reused, and the unnamed recording never stopped.
            for (name in listOf("steps", "a", "b")) recordings.start(video = false, audioSource = "mic", name = name)
            assertEquals(MAX_RECORDINGS, made)
            assertFailsWith<RecordingActiveException> { recordings.start(video = false, audioSource = "mic", name = "c") }
            recordings.close()
            assertEquals(0, running.get())
            assertEquals(0L, Files.list(temp.resolve("recordings")).use { it.count() })
            assertFailsWith<RecordingException> { recordings.start(video = false, audioSource = "mic") }
            Unit
        }

    @Test fun `only a running recording with a duration has a limit`() =
        runBlocking<Unit> {
            val recordings = recordings()
            recordings.start(video = false, audioSource = "mic")
            assertTrue(recordings.limits.isEmpty())
            recordings.start(video = false, audioSource = "mic", maxDurationMs = 60_000, name = "a")
            assertTrue(recordings.limits.getValue("a") - System.nanoTime() in 50_000_000_000L..60_000_000_000L)
            recordings.finish("a") { _, _, _, _ -> }
            assertTrue(recordings.limits.isEmpty())
            recordings.close()
        }

    @Test fun `a start that fails frees its name`() =
        runBlocking<Unit> {
            val recordings = recordings()
            refuse = true
            assertFailsWith<RecordingException> { recordings.start(video = false, audioSource = "mic", name = "a") }
            refuse = false
            recordings.start(video = false, audioSource = "mic", name = "a")
            recordings.finish("a") { _, _, timeline, _ -> assertTrue(timeline != null) }
            recordings.close()
        }
}
