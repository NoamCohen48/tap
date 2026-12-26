package io.github.noamcohen48.tap.daemon.core

import io.github.noamcohen48.tap.host.AudioPacket
import io.github.noamcohen48.tap.host.AudioSample
import io.github.noamcohen48.tap.host.AudioSettings
import io.github.noamcohen48.tap.host.AudioStreamSource
import io.github.noamcohen48.tap.host.MediaClock
import io.github.noamcohen48.tap.host.RecordingException
import io.github.noamcohen48.tap.host.ScrcpyRecorder
import io.github.noamcohen48.tap.host.VideoException
import io.github.noamcohen48.tap.host.VideoPacket
import io.github.noamcohen48.tap.host.VideoSample
import io.github.noamcohen48.tap.host.VideoSettings
import io.github.noamcohen48.tap.host.VideoSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

class DeviceRecordingTest {
    @TempDir lateinit var temp: Path

    private val config = byteArrayOf(0, 0, 0, 1, 0x67, 0x42, 0xc0.toByte(), 0x1e, 0, 0, 0, 1, 0x68, 0xce.toByte())

    private class Source : VideoSource {
        val packets = Channel<VideoSample>(64)
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()

        override fun interrupt() {
            packets.close()
        }

        override suspend fun run(receive: suspend (VideoSample) -> Unit) {
            started.complete(Unit)
            try {
                for (packet in packets) receive(packet)
            } finally {
                stopped.complete(Unit)
            }
        }

        suspend fun send(packet: VideoPacket, receivedNs: Long = MediaClock.nowNs()) =
            packets.send(VideoSample(packet, receivedNs, 0, MediaClock.id))

        fun fail() = packets.close(VideoException("device went away"))
    }

    private suspend fun Source.stream(
        from: Long,
        count: Int,
    ) {
        for (i in 0 until count) {
            val key = i % 15 == 0
            send(VideoPacket.Data(byteArrayOf(0, 0, 0, 1, if (key) 0x65 else 0x41, i.toByte()), (from + i) * 66_666, key, false))
        }
    }

    private suspend fun Source.begin() {
        send(VideoPacket.Session(320, 240))
        send(VideoPacket.Data(config, 0, false, true))
    }

    private class Audio(
        /** Completed when the fake server's device-side cleanup is done (by default at once). */
        val cleanedUp: CompletableDeferred<Unit> = CompletableDeferred(Unit),
    ) : AudioStreamSource {
        val packets = Channel<AudioSample>(256)
        val started = CompletableDeferred<Unit>()

        override fun interrupt() {
            packets.close()
        }

        override suspend fun run(receive: suspend (AudioSample) -> Unit) {
            started.complete(Unit)
            try {
                for (packet in packets) receive(packet)
            } finally {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { cleanedUp.await() }
            }
        }

        suspend fun packet(
            ptsUs: Long,
            bytes: ByteArray = byteArrayOf(0xfc.toByte(), 0),
        ) = packets.send(AudioSample(AudioPacket(bytes, ptsUs, false), MediaClock.nowNs()))

        suspend fun configure() =
            packets.send(AudioSample(AudioPacket(OPUS_HEAD, 0, true), MediaClock.nowNs()))

        suspend fun stream(
            from: Long,
            count: Int,
        ) = repeat(count) { i ->
            packets.send(AudioSample(AudioPacket(byteArrayOf(0xfc.toByte(), i.toByte()), (from + i) * 20_000, false), MediaClock.nowNs()))
        }

        fun fail() = packets.close(VideoException("audio went away"))
    }

    private fun recording(
        hub: SharedVideo?,
        firstFrameMs: Long = 5_000,
        audio: ((AudioSettings) -> AudioStreamSource)? = null,
    ) = DeviceRecording(
        "serial",
        temp,
        ScrcpyRecorder("serial", temp, "unused-scrcpy"),
        hub,
        audio,
        firstFrameMs = firstFrameMs,
    )

    private fun contains(
        file: Path,
        type: String,
    ) = String(Files.readAllBytes(file), Charsets.ISO_8859_1).contains(type)

    private fun samples(file: Path): Int {
        // Each trun's sample count, summed.
        val bytes = Files.readAllBytes(file)
        var total = 0
        var i = 0
        while (i + 8 <= bytes.size) {
            if (String(bytes, i + 4, 4, Charsets.US_ASCII) == "trun") {
                total += java.nio.ByteBuffer.wrap(bytes, i + 12, 4).int
            }
            i++
        }
        return total
    }

    /** Where track [trackId]'s first fragment begins, in its timescale. */
    private fun firstDecodeTime(
        file: Path,
        trackId: Int,
    ): Long {
        val bytes = java.nio.ByteBuffer.wrap(Files.readAllBytes(file))
        var track = 0
        for (i in 0 until bytes.limit() - 8) {
            when (String(bytes.array(), i + 4, 4, Charsets.US_ASCII)) {
                "tfhd" -> track = bytes.getInt(i + 12)
                "tfdt" -> if (track == trackId) return bytes.getLong(i + 12)
            }
        }
        error("track $trackId has no fragment")
    }

    /** Every sample duration of track [trackId]'s fragments, in order. */
    private fun durations(
        file: Path,
        trackId: Int,
    ): List<Int> {
        val bytes = java.nio.ByteBuffer.wrap(Files.readAllBytes(file))
        val out = mutableListOf<Int>()
        var track = 0
        for (i in 0 until bytes.limit() - 8) {
            when (String(bytes.array(), i + 4, 4, Charsets.US_ASCII)) {
                "tfhd" -> track = bytes.getInt(i + 12)
                "trun" ->
                    if (track == trackId) {
                        // Entries of duration, size and flags after count and data offset.
                        repeat(bytes.getInt(i + 12)) { k -> out += bytes.getInt(i + 20 + 12 * k) }
                    }
            }
        }
        return out
    }

    @Test fun `a recording shares the watched producer, starts after its first frame and stops to an MP4`() =
        runBlocking<Unit> {
            val settings = CopyOnWriteArrayList<VideoSettings>()
            val source = Source()
            val hub =
                SharedVideo { _, wanted ->
                    settings += wanted
                    source
                }
            val seen = Channel<Unit>(Channel.UNLIMITED)
            val watched = async { hub.watch("serial", VideoSettings.forRecording(null)).collect { if (it.hasFrame()) seen.send(Unit) } }
            withTimeout(5000) { source.started.await() }
            source.begin()
            source.stream(0, 20)
            repeat(20) { withTimeout(5000) { seen.receive() } } // published: the hub's GOP is 15..19
            val recording = recording(hub)
            recording.start(video = true, audioSource = null, maxDurationMs = 0)
            source.stream(20, 20)
            delay(200)
            val saved = temp.resolve("saved.mp4")
            val (format, timeline) = recording.finishWithTimeline { file, format, timeline, _ ->
                Files.copy(file, saved)
                format to checkNotNull(timeline)
            }
            assertEquals("mp4", format)
            assertEquals(MediaClock.id, timeline.clockId)
            assertEquals(timeline.startedMonotonicNs, timeline.videoAnchorsList.first().hostMonotonicNs)
            assertEquals(0L, timeline.videoAnchorsList.first().videoTimeUs)
            assertEquals(timeline.finishedMonotonicNs, timeline.videoAnchorsList.last().hostMonotonicNs)
            assertTrue(timeline.videoAnchorsList.zipWithNext().all { (a, b) ->
                a.hostMonotonicNs < b.hostMonotonicNs && a.videoTimeUs <= b.videoTimeUs
            })
            assertEquals(1, settings.size) // one encoder for the watcher and the recording
            // The joining GOP (frames 15..19) plus the 20 live frames.
            assertEquals(25, samples(saved))
            assertTrue(Files.list(temp.resolve("recordings")).use { it.count() } == 0L)
            watched.cancelAndJoin()
            recording.close()
            hub.stop()
            hub.awaitStop(5000)
        }

    @Test fun `the first live frame keeps its receipt anchor when later frames arrive within the sampling interval`() =
        runBlocking<Unit> {
            val source = Source()
            val hub = SharedVideo { _, _ -> source }
            val recording = recording(hub)
            try {
                val started = async { recording.start(video = true, audioSource = null, maxDurationMs = 0) }
                withTimeout(5_000) { source.started.await() }
                source.begin()
                delay(30)
                val firstReceipt = MediaClock.nowNs()
                source.send(VideoPacket.Data(byteArrayOf(0, 0, 0, 1, 0x65), 0, true, false), firstReceipt)
                started.await()
                source.stream(1, 1)
                delay(120)
                val timeline = recording.finishWithTimeline { file, _, timeline, _ ->
                    assertEquals(2, samples(file))
                    checkNotNull(timeline)
                }
                assertTrue(firstReceipt - timeline.startedMonotonicNs in 1 until 1_000_000_000L)
                assertEquals(0L, timeline.videoAnchorsList.single { it.hostMonotonicNs == firstReceipt }.videoTimeUs)
            } finally {
                recording.close()
                hub.stop()
                hub.awaitStop(5_000)
            }
        }

    @Test fun `a muxer failure stops the capture and prevents a successful download`() =
        runBlocking<Unit> {
            val source = Source()
            val hub = SharedVideo { _, _ -> source }
            val recording = recording(hub)
            try {
                val started = async { recording.start(video = true, audioSource = null, maxDurationMs = 0) }
                withTimeout(5_000) { source.started.await() }
                source.begin()
                source.stream(0, 1)
                started.await()
                source.send(VideoPacket.Data(byteArrayOf(0, 0, 0, 1, 0x67), 0, false, true))
                withTimeout(5_000) { source.stopped.await() }
                val failure = assertThrows(RecordingException::class.java) {
                    runBlocking { recording.finish { _, _ -> error("A failed recording was offered for download") } }
                }
                assertTrue(failure.message!!.contains("Cannot write recording"))
                assertEquals(0L, Files.list(temp.resolve("recordings")).use { it.count() })
            } finally {
                recording.close()
                hub.stop()
                hub.awaitStop(5_000)
            }
        }

    @Test fun `a recording keeps its file across a lost stream and re-joins the device`() =
        runBlocking<Unit> {
            val sources = Channel<Source>(Channel.UNLIMITED)
            val hub =
                SharedVideo { _, _ ->
                    Source().also { sources.trySend(it) }
                }
            val recording = recording(hub)
            val started = async { recording.start(video = true, audioSource = null, maxDurationMs = 0) }
            val first = withTimeout(5000) { sources.receive() }
            first.begin()
            first.stream(0, 10)
            started.await()
            first.fail()
            val second = withTimeout(10_000) { sources.receive() }
            second.begin()
            second.stream(100, 16)
            delay(200)
            val saved = temp.resolve("rejoined.mp4")
            recording.finish { file, _ -> Files.copy(file, saved) }
            assertEquals(26, samples(saved))
            recording.close()
            hub.stop()
            hub.awaitStop(5000)
        }

    @Test fun `no first frame fails the start and leaves nothing behind`() =
        runBlocking<Unit> {
            val source = Source()
            val hub = SharedVideo { _, _ -> source }
            val recording = recording(hub, firstFrameMs = 300)
            val failure = runCatching { recording.start(video = true, audioSource = null, maxDurationMs = 0) }.exceptionOrNull()
            assertTrue(failure is RecordingException, failure.toString())
            assertTrue(failure!!.message!!.contains("No video frame"))
            assertEquals(0L, Files.list(temp.resolve("recordings")).use { it.count() })
            assertThrows(RecordingException::class.java) { runBlocking { recording.finish { _, _ -> } } }
            recording.close()
            hub.stop()
            hub.awaitStop(5000)
        }

    @Test fun `the duration limit releases a static video stream before stop`() =
        runBlocking<Unit> {
            val source = Source()
            val hub = SharedVideo { _, _ -> source }
            val recording = recording(hub)
            try {
                val start = async { recording.start(video = true, audioSource = null, maxDurationMs = 1_000) }
                withTimeout(5_000) { source.started.await() }
                source.begin()
                source.stream(0, 1)
                start.await()
                withTimeout(5_000) { source.stopped.await() }
                recording.finish { file, _ -> assertEquals(1, samples(file)) }
            } finally {
                recording.close()
                hub.stop()
                hub.awaitStop(5_000)
            }
        }

    @Test fun `cancelling a start before the first frame cleans up the recording`() =
        runBlocking<Unit> {
            val source = Source()
            val hub = SharedVideo { _, _ -> source }
            val recording = recording(hub)
            try {
                val start = async { recording.start(video = true, audioSource = null, maxDurationMs = 0) }
                withTimeout(5_000) { source.started.await() }
                start.cancelAndJoin()
                assertEquals(0L, Files.list(temp.resolve("recordings")).use { it.count() })
            } finally {
                recording.close()
                hub.stop()
                hub.awaitStop(5_000)
            }
        }

    @Test fun `capability discovery checks the configured server without a scrcpy executable`() =
        runBlocking<Unit> {
            val server = temp.resolve("scrcpy-server.jar")
            val recording = DeviceRecording(
                "serial",
                temp,
                ScrcpyRecorder("serial", temp, temp.resolve("missing-scrcpy").toString()),
                null,
                scrcpyServer = server,
            )
            try {
                assertEquals(false, recording.captureAvailable())
                Files.createFile(server)
                assertEquals(true, recording.captureAvailable())
            } finally {
                recording.close()
            }
        }

    @Test fun `a second recording on the same device is refused and another size gets its own encoder`() =
        runBlocking<Unit> {
            val settings = CopyOnWriteArrayList<VideoSettings>()
            val sources = Channel<Source>(Channel.UNLIMITED)
            val hub =
                SharedVideo { _, wanted ->
                    settings += wanted
                    Source().also { sources.trySend(it) }
                }
            val recording = recording(hub)
            val started = async { recording.start(video = true, audioSource = null, maxDurationMs = 0, maxSize = 512) }
            val source = withTimeout(5000) { sources.receive() }
            source.begin()
            source.stream(0, 1)
            started.await()
            assertEquals(listOf(VideoSettings.forRecording(512)), settings)
            assertEquals(512, settings.single().maxSize)
            assertTrue(settings.single().bitRate < VideoSettings.DEFAULT_BIT_RATE)
            val again = runCatching { recording.start(video = true, audioSource = null, maxDurationMs = 0) }.exceptionOrNull()
            assertTrue(again is RecordingException && again.message!!.contains("already"), again.toString())
            recording.close()
            assertFalse(Files.exists(temp.resolve("recordings").resolve("x")))
            hub.stop()
            hub.awaitStop(5000)
        }

    @Test fun `video and audio go into one MP4, and start waits until the audio has started`() =
        runBlocking<Unit> {
            val source = Source()
            val hub = SharedVideo { _, _ -> source }
            val audio = Audio()
            val asked = CopyOnWriteArrayList<AudioSettings>()
            val recording =
                recording(hub) { settings ->
                    asked += settings
                    audio
                }
            val started = async { recording.start(video = true, audioSource = "playback", maxDurationMs = 0) }
            withTimeout(5000) { source.started.await() }
            source.begin()
            source.stream(0, 1)
            withTimeout(5000) { audio.started.await() }
            delay(200)
            assertFalse(started.isCompleted) // the video frame alone is not enough
            audio.configure()
            started.await()
            assertEquals(listOf(AudioSettings("playback")), asked)
            audio.stream(0, 30)
            source.stream(1, 14)
            delay(200)
            val saved = temp.resolve("av.mp4")
            val format = recording.finish { file, format -> Files.copy(file, saved).let { format } }
            assertEquals("mp4", format)
            assertTrue(contains(saved, "avc1") && contains(saved, "Opus"))
            assertEquals(15 + 30, samples(saved))
            assertEquals(0L, Files.list(temp.resolve("recordings")).use { it.count() })
            recording.close()
            hub.stop()
            hub.awaitStop(5000)
        }

    @Test fun `sound stays with the picture when the first frame is late`() =
        runBlocking<Unit> {
            val source = Source()
            val hub = SharedVideo { _, _ -> source }
            val audio = Audio()
            val recording = recording(hub) { audio }
            val started = async { recording.start(video = true, audioSource = "playback", maxDurationMs = 0) }
            withTimeout(5000) { audio.started.await() }
            audio.configure()
            audio.stream(0, 10) // before there is a picture
            delay(1_000)
            source.begin()
            source.stream(0, 1)
            started.await()
            audio.stream(60, 5)
            delay(200)
            val saved = temp.resolve("late.mp4")
            recording.finish { file, _ -> Files.copy(file, saved) }
            assertEquals(5, durations(saved, 2).size)
            // The first sound begins with the first frame, not a second after it.
            assertTrue(firstDecodeTime(saved, 2) in 0..24_000, "audio begins at ${firstDecodeTime(saved, 2)}")
            recording.close()
            hub.stop()
            hub.awaitStop(5000)
        }

    @Test fun `audio that cannot start fails the start and leaves nothing behind`() =
        runBlocking<Unit> {
            val recording =
                recording(null) {
                    object : AudioStreamSource {
                        override suspend fun run(receive: suspend (AudioSample) -> Unit) = throw VideoException("The device cannot capture this audio source")

                        override fun interrupt() = Unit
                    }
                }
            val failure = runCatching { recording.start(video = false, audioSource = "output", maxDurationMs = 0) }.exceptionOrNull()
            assertTrue(failure is RecordingException && failure.message!!.contains("cannot capture"), failure.toString())
            assertEquals(0L, Files.list(temp.resolve("recordings")).use { it.count() })
            recording.close()
        }

    @Test fun `audio only runs past a minute when no limit was given`() =
        runBlocking<Unit> {
            val source = Audio()
            val recording = recording(null) { source }
            val started = async { recording.start(video = false, audioSource = "mic", maxDurationMs = 0) }
            withTimeout(5000) { source.started.await() }
            source.configure()
            started.await()
            source.stream(0, 3_100) // 62 s of 20 ms packets: once cut at 60 s
            delay(300)
            val saved = temp.resolve("long-audio.mp4")
            recording.finish { file, _ -> Files.copy(file, saved) }
            assertEquals(3_100, samples(saved))
            recording.close()
        }

    @Test fun `audio only is relaunched after a lost stream and keeps one file`() =
        runBlocking<Unit> {
            val sources = Channel<Audio>(Channel.UNLIMITED)
            val recording = recording(null) { Audio().also { sources.trySend(it) } }
            val started = async { recording.start(video = false, audioSource = "mic", maxDurationMs = 0) }
            val first = withTimeout(5000) { sources.receive() }
            first.configure()
            started.await()
            first.stream(0, 10)
            delay(100)
            first.fail()
            val second = withTimeout(10_000) { sources.receive() }
            second.configure()
            second.stream(0, 5) // a new server's clock starts over
            delay(200)
            val saved = temp.resolve("audio.mp4")
            val timeline = recording.finishWithTimeline { file, _, timeline, _ ->
                Files.copy(file, saved)
                checkNotNull(timeline)
            }
            assertEquals(1, timeline.audioInterruptions)
            assertTrue(timeline.videoAnchorsList.isEmpty())
            assertEquals(15, samples(saved))
            assertTrue(contains(saved, "Opus") && !contains(saved, "avc1"))
            recording.close()
        }

    @Test fun `audio packets follow each other by their own length despite jittery device timestamps`() =
        runBlocking<Unit> {
            val source = Audio()
            val recording = recording(null) { source }
            val started = async { recording.start(video = false, audioSource = "mic", maxDurationMs = 0) }
            withTimeout(5000) { source.started.await() }
            source.configure()
            started.await()
            // 20 ms packets whose device timestamps wander by several milliseconds.
            val jitter = longArrayOf(0, 4_000, -3_000, 7_000, -6_000, 1_000)
            for (i in 0 until 30) source.packet(i * 20_000L + jitter[i % jitter.size])
            // The device paused for a second (no packets), then went on.
            delay(1_200)
            for (i in 0 until 5) source.packet(1_620_000L + i * 20_000L)
            delay(100)
            val saved = temp.resolve("jitter.mp4")
            recording.finish { file, _ -> Files.copy(file, saved) }
            val ticks = durations(saved, 1)
            assertEquals(35, ticks.size)
            assertTrue(ticks.take(29).all { it == 960 }, ticks.toString())
            // Kept up to where the packets after it were received (here the burst ran ahead by 600 ms).
            assertTrue(ticks[29] in 20_000..48_000, "the pause is kept: ${ticks[29]}")
            assertTrue(ticks.drop(30).dropLast(1).all { it == 960 }, ticks.toString())
            recording.close()
        }

    @Test fun `stop returns without waiting for the audio server's cleanup, and close waits for it`() =
        runBlocking<Unit> {
            val cleanup = CompletableDeferred<Unit>()
            val source = Audio(cleanup)
            val recording = recording(null) { source }
            val started = async { recording.start(video = false, audioSource = "mic", maxDurationMs = 0) }
            withTimeout(5000) { source.started.await() }
            source.configure()
            started.await()
            source.stream(0, 10)
            delay(100)
            val saved = temp.resolve("fast.mp4")
            withTimeout(2_000) { recording.finish { file, _ -> Files.copy(file, saved) } }
            assertEquals(10, samples(saved))
            val closing = async { recording.close() }
            delay(200)
            assertFalse(closing.isCompleted, "close waits for the device-side cleanup")
            cleanup.complete(Unit)
            withTimeout(2_000) { closing.await() }
        }

    @Test fun `a new recording waits until the previous audio server is cleaned up`() =
        runBlocking<Unit> {
            val cleanup = CompletableDeferred<Unit>()
            val sources = Channel<Audio>(Channel.UNLIMITED)
            var first = true
            val recording =
                recording(null) {
                    (if (first) Audio(cleanup) else Audio()).also {
                        first = false
                        sources.trySend(it)
                    }
                }
            val started = async { recording.start(video = false, audioSource = "mic", maxDurationMs = 0) }
            withTimeout(5000) { sources.receive() }.configure()
            started.await()
            withTimeout(2_000) { recording.finish { _, _ -> } }
            val again = async { recording.start(video = false, audioSource = "mic", maxDurationMs = 0) }
            delay(200)
            assertTrue(sources.isEmpty, "no second audio server while the first cleans up")
            cleanup.complete(Unit)
            withTimeout(5000) { sources.receive() }.configure()
            withTimeout(5000) { again.await() }
            recording.close()
        }

    @Test fun `a recording reports how loud its audio was`() =
        runBlocking<Unit> {
            lateinit var source: Audio
            val recording = recording(null) { source }
            for ((amplitude, peak) in listOf(0.0 to -100.0..-90.0, 0.5 to -9.0..-3.0)) {
                source = Audio()
                val started = async { recording.start(video = false, audioSource = "mic") }
                withTimeout(5000) { source.started.await() }
                source.configure()
                started.await()
                for ((i, packet) in OpusTone.packets(25, amplitude).withIndex()) source.packet(i * 20_000L, packet)
                delay(200)
                val level = recording.finishWithTimeline { _, _, _, level -> checkNotNull(level) }
                assertTrue(level.peakDbfs in peak, "peak ${level.peakDbfs} for amplitude $amplitude")
                assertTrue(level.rmsDbfs <= level.peakDbfs)
            }
            recording.close()
        }

    private companion object {
        val OPUS_HEAD = "OpusHead".toByteArray() + byteArrayOf(1, 2, 0x38, 1, 0x80.toByte(), 0xbb.toByte(), 0, 0, 0, 0, 0)
    }
}
