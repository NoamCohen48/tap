package io.github.noamcohen48.tap.daemon.core

import io.github.noamcohen48.tap.host.AudioPacket
import io.github.noamcohen48.tap.host.AudioSample
import io.github.noamcohen48.tap.host.AudioSettings
import io.github.noamcohen48.tap.host.AudioStreamSource
import io.github.noamcohen48.tap.host.MediaClock
import io.github.noamcohen48.tap.host.VideoCleanupException
import io.github.noamcohen48.tap.host.VideoException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

class SharedAudioTest {
    private class Source(
        /** Completed when the fake server's device-side cleanup is done (by default at once). */
        val cleanedUp: CompletableDeferred<Unit> = CompletableDeferred(Unit),
    ) : AudioStreamSource {
        val packets = Channel<AudioSample>(Channel.UNLIMITED)
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()

        override fun interrupt() {
            packets.close()
        }

        override suspend fun run(receive: suspend (AudioSample) -> Unit) {
            started.complete(Unit)
            try {
                for (packet in packets) receive(packet)
            } finally {
                withContext(NonCancellable) { cleanedUp.await() }
                stopped.complete(Unit)
            }
        }

        fun configure() = packets.trySend(AudioSample(AudioPacket(OPUS_HEAD, 0, true), MediaClock.nowNs(), 1234))

        fun packets(
            from: Int,
            count: Int,
        ) = repeat(count) { i -> packets.trySend(AudioSample(AudioPacket(byteArrayOf(0xfc.toByte(), (from + i).toByte()), (from + i) * 20_000L, false), MediaClock.nowNs(), 1234)) }
    }

    private val mic = AudioSettings("mic")

    @Test fun `listeners and a recording share one capture and a late listener gets the OpusHead first`() =
        runBlocking<Unit> {
            val sources = Collections.synchronizedList(mutableListOf<Source>())
            val hub = SharedAudio { _, _ -> Source().also { sources += it } }
            val first = async(Dispatchers.Default) { hub.listen("serial", mic).take(3).toList() }
            withTimeout(5000) { while (sources.isEmpty()) delay(5) }
            val source = sources.single()
            source.started.await()
            source.configure()
            source.packets(1, 2)
            val heard = withTimeout(5000) { first.await() }
            assertTrue(heard[0].sample.packet.configuration)
            assertEquals(listOf(0L, 1L, 2L), heard.map { it.seq })
            assertEquals(heard[0].streamId, heard[2].streamId)
            assertEquals(1234, heard[1].sample.receivedEpochMs)

            // The first listener left, so that capture stopped; a recording and a listener now share a new one.
            withTimeout(5000) { source.stopped.await() }
            val recorded = Collections.synchronizedList(mutableListOf<AudioSample>())
            val recording = async(Dispatchers.Default) { hub.recordingSource("serial", mic).run { recorded += it } }
            withTimeout(5000) { while (sources.size < 2) delay(5) }
            val shared = sources[1]
            shared.started.await()
            shared.configure()
            val late = async(Dispatchers.Default) { hub.listen("serial", mic).take(2).toList() }
            withTimeout(5000) { while (recorded.isEmpty()) delay(5) }
            delay(50) // the late listener joins the running capture
            shared.packets(7, 1)
            val joined = withTimeout(5000) { late.await() }
            assertTrue(joined[0].sample.packet.configuration)
            assertArrayEquals(OPUS_HEAD, joined[0].sample.packet.bytes)
            assertEquals(1L, joined[1].seq)
            assertEquals(2, sources.size)
            withTimeout(5000) { while (recorded.size < 2) delay(5) }
            recording.cancelAndJoin()
            withTimeout(5000) { shared.stopped.await() }
            hub.stop()
            hub.awaitStop(1000)
        }

    @Test fun `a capture whose only listener left before it could start does not block the next one`() =
        runBlocking<Unit> {
            val sources = Collections.synchronizedList(mutableListOf<Source>())
            val hub = SharedAudio { _, _ -> Source().also { sources += it } }
            withBusyIoThreads {
                val first = async(Dispatchers.Default) { hub.listen("serial", mic).collect() }
                while (sources.isEmpty()) delay(5)
                first.cancelAndJoin()
            }
            val next = async(Dispatchers.Default) { hub.listen("serial", mic).first() }
            withTimeout(5000) { while (sources.size < 2) delay(5) }
            sources[1].configure()
            assertTrue(withTimeout(5000) { next.await() }.sample.packet.configuration)
            hub.stop()
            hub.awaitStop(5000)
        }

    @Test fun `a slow listener loses packets and the next packet counts them, a recording loses none`() =
        runBlocking<Unit> {
            val source = Source()
            val hub = SharedAudio { _, _ -> source }
            val listenerReady = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val got = Collections.synchronizedList(mutableListOf<AudioUpdate>())
            val listener =
                async(Dispatchers.Default) {
                    hub.listen("serial", mic).first {
                        got += it
                        if (it.sample.packet.configuration) {
                            listenerReady.complete(Unit)
                            release.await() // a listener that stops reading
                        }
                        it.seq == 1_001L
                    }
                }
            val recorded = Collections.synchronizedList(mutableListOf<AudioSample>())
            val recording = async(Dispatchers.Default) { hub.recordingSource("serial", mic).run { recorded += it } }
            source.started.await()
            source.configure()
            withTimeout(5000) { listenerReady.await() }
            // Both readers must have joined: a packet sent before the recording joins is not recorded.
            withTimeout(5000) { while (recorded.isEmpty()) delay(5) }
            source.packets(1, 1_000)
            withTimeout(10_000) { while (recorded.size < 1_001) delay(5) }
            release.complete(Unit)
            // The listener reads what its queue held, then the next packet tells it what it lost.
            withTimeout(10_000) { while (got.size < 1 + AUDIO_READER_PACKETS) delay(5) }
            delay(50)
            source.packets(1_001, 1)
            withTimeout(10_000) { listener.await() }
            val packets = got.filterNot { it.sample.packet.configuration }
            assertEquals(1_001L, packets.sumOf { 1 + it.droppedBefore })
            assertTrue(packets.size <= AUDIO_READER_PACKETS + 2, "${packets.size} packets queued")
            assertEquals(1_001L - packets.size, packets.last().droppedBefore)
            assertEquals(packets.map { it.seq }, packets.map { it.seq }.sorted())
            withTimeout(10_000) { while (recorded.size < 1_002) delay(5) }
            assertEquals((1..1_001).map { it * 20_000L }, recorded.drop(1).map { it.packet.ptsUs })
            recording.cancelAndJoin()
            hub.stop()
            hub.awaitStop(1000)
        }

    @Test fun `a recording leaves only after the capture it ended is cleaned up, and a new reader waits for that`() =
        runBlocking<Unit> {
            val cleanup = CompletableDeferred<Unit>()
            val sources = Collections.synchronizedList(mutableListOf<Source>())
            val hub = SharedAudio { _, _ -> Source(if (sources.isEmpty()) cleanup else CompletableDeferred(Unit)).also { sources += it } }
            val recording = async(Dispatchers.Default) { hub.recordingSource("serial", mic).run { } }
            withTimeout(5000) { while (sources.isEmpty()) delay(5) }
            sources[0].started.await()
            recording.cancel()
            delay(100)
            assertFalse(recording.isCompleted, "the recording left before the device cleaned up")
            val next = async(Dispatchers.Default) { hub.listen("serial", mic).first() }
            delay(100)
            assertEquals(1, sources.size, "a second capture started while the first was cleaning up")
            cleanup.complete(Unit)
            withTimeout(5000) { recording.join() }
            withTimeout(5000) { while (sources.size < 2) delay(5) }
            sources[1].started.await()
            sources[1].configure()
            assertTrue(withTimeout(5000) { next.await() }.sample.packet.configuration)
            hub.stop()
            hub.awaitStop(1000)
        }

    @Test fun `a failed capture fails its readers and a failed cleanup is repeated before the next capture`() =
        runBlocking<Unit> {
            val retries = AtomicInteger()
            val source =
                object : AudioStreamSource {
                    override fun interrupt() = Unit

                    override suspend fun run(receive: suspend (AudioSample) -> Unit): Unit =
                        throw VideoCleanupException("not cleaned up", IllegalStateException()) {
                            if (retries.incrementAndGet() == 1) throw VideoException("server still runs")
                        }
                }
            val launches = AtomicInteger()
            val hub = SharedAudio { _, _ -> source.also { launches.incrementAndGet() } }
            val failure = runCatching { hub.listen("serial", mic).collect { } }.exceptionOrNull()
            assertInstanceOf(VideoCleanupException::class.java, failure)
            val gated = runCatching { hub.listen("serial", mic).collect { } }.exceptionOrNull()
            assertInstanceOf(VideoCleanupException::class.java, gated)
            assertTrue(gated!!.message!!.contains("server still runs"), gated.message)
            assertEquals(1, launches.get())
            // The next attempt proves the cleanup, so a new capture starts.
            runCatching { hub.listen("serial", mic).collect { } }
            assertEquals(2, retries.get())
            assertEquals(2, launches.get())
            // Another device is unaffected by the gate.
            hub.stop()
            val closed = runCatching { hub.listen("other", mic).collect { } }.exceptionOrNull()
            assertInstanceOf(VideoException::class.java, closed)
            hub.awaitStop(1000)
        }

    private companion object {
        val OPUS_HEAD = "OpusHead".toByteArray() + ByteArray(11)
    }
}
