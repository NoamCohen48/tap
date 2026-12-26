package io.github.noamcohen48.tap.daemon.core

import io.github.noamcohen48.tap.api.v1.WatchVideoResponse
import io.github.noamcohen48.tap.host.VideoCleanupException
import io.github.noamcohen48.tap.host.VideoException
import io.github.noamcohen48.tap.host.VideoPacket
import io.github.noamcohen48.tap.host.VideoSample
import io.github.noamcohen48.tap.host.VideoSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

class SharedVideoTest {
    private class Source : VideoSource {
        val packets = Channel<VideoSample>(16)
        val stopped = CompletableDeferred<Unit>()
        val interrupts = AtomicInteger()

        override fun interrupt() {
            interrupts.incrementAndGet()
            packets.close()
        }

        override suspend fun run(receive: suspend (VideoSample) -> Unit) {
            try {
                for (packet in packets) receive(packet)
            } finally {
                stopped.complete(Unit)
            }
        }

        suspend fun send(
            packet: VideoPacket,
            ns: Long = 0,
        ) {
            packets.send(VideoSample(packet, ns, 1234, "clock"))
        }
    }

    @Test fun `readers share one producer and cancelling one leaves the other alive`() =
        runBlocking<Unit> {
            val source = Source()
            val opened = CompletableDeferred<Unit>()
            val count = AtomicInteger()
            val hub =
                SharedVideo { _, _ ->
                    count.incrementAndGet()
                    opened.complete(Unit)
                    source
                }
            val headerA = CompletableDeferred<Unit>()
            val frameA = CompletableDeferred<WatchVideoResponse>()
            val first =
                async {
                    hub.watch("serial").collect {
                        if (it.hasHeader()) headerA.complete(Unit)
                        if (it.hasFrame()) frameA.complete(it)
                    }
                }
            withTimeout(5000) { opened.await() }
            source.send(VideoPacket.Session(100, 200))
            source.send(VideoPacket.Data(byteArrayOf(1), 0, false, true))
            withTimeout(5000) { headerA.await() }
            val headerB = CompletableDeferred<WatchVideoResponse>()
            val frameB = CompletableDeferred<WatchVideoResponse>()
            val second =
                async {
                    hub.watch("serial").collect {
                        if (it.hasHeader()) headerB.complete(it)
                        if (it.hasFrame()) frameB.complete(it)
                    }
                }
            assertEquals("clock", withTimeout(5000) { headerB.await() }.header.clockId)
            source.send(VideoPacket.Data(byteArrayOf(2), 10, true, false), 99)
            assertEquals(withTimeout(5000) { frameA.await() }, withTimeout(5000) { frameB.await() })
            assertEquals(99, frameA.await().frame.receivedMonotonicNs)
            first.cancelAndJoin()
            assertEquals(0, source.interrupts.get())
            second.cancelAndJoin()
            withTimeout(5000) { source.stopped.await() }
            assertEquals(1, count.get())
            assertTrue(source.interrupts.get() > 0)
            hub.stop()
            hub.awaitStop(5000)
        }

    @Test fun `a capture whose only reader left before it could start does not block the next one`() =
        runBlocking<Unit> {
            val opened = AtomicInteger()
            val sources = List(2) { Source() }
            val hub = SharedVideo { _, _ -> sources[opened.getAndIncrement()] }
            val first = withBusyIoThreads {
                async(Dispatchers.Default) { hub.watch("serial").collect() }.also {
                    while (opened.get() == 0) delay(5)
                    it.cancelAndJoin()
                }
            }
            assertTrue(first.isCancelled)
            val next = async(Dispatchers.Default) { hub.watch("serial").first() }
            sources[1].send(VideoPacket.Session(100, 200))
            sources[1].send(VideoPacket.Data(byteArrayOf(1), 0, false, true))
            assertTrue(withTimeout(5000) { next.await() }.hasHeader())
            hub.stop()
            hub.awaitStop(5000)
        }

    @Test fun `a joining reader gets the header and only the current GOP`() =
        runBlocking<Unit> {
            val source = Source()
            val hub = SharedVideo { _, _ -> source }
            val live = Channel<WatchVideoResponse>(Channel.UNLIMITED)
            val first = async { hub.watch("serial").collect { live.send(it) } }
            source.send(VideoPacket.Session(100, 200))
            source.send(VideoPacket.Data(byteArrayOf(0), 0, false, true))
            source.send(VideoPacket.Data(byteArrayOf(1), 1, false, false)) // before any key frame
            for ((pts, key) in listOf(10L to true, 11L to false, 20L to true, 21L to false)) {
                source.send(VideoPacket.Data(byteArrayOf(pts.toByte()), pts, key, false))
            }
            val seen = List(5) { withTimeout(5000) { live.receive() } }
            assertTrue(seen[0].hasHeader())
            assertEquals(listOf(10L, 11L, 20L, 21L), seen.drop(1).map { it.frame.ptsUs })
            val joined = Channel<WatchVideoResponse>(Channel.UNLIMITED)
            val second = async { hub.watch("serial").collect { joined.send(it) } }
            val backlog = List(3) { withTimeout(5000) { joined.receive() } }
            assertTrue(backlog[0].hasHeader())
            assertEquals(listOf(20L, 21L), backlog.drop(1).map { it.frame.ptsUs })
            assertTrue(backlog[1].frame.keyFrame)
            first.cancelAndJoin()
            second.cancelAndJoin()
            hub.stop()
            hub.awaitStop(5000)
        }

    @Test fun `a viewer that returns while the capture ends waits for a new one`() =
        runBlocking<Unit> {
            val ending = CompletableDeferred<Unit>()
            val ended = CompletableDeferred<Unit>()
            val count = AtomicInteger()
            val next = Source()
            val hub =
                SharedVideo { _, _ ->
                    if (count.incrementAndGet() > 1) return@SharedVideo next
                    object : VideoSource {
                        override fun interrupt() {}

                        override suspend fun run(receive: suspend (VideoSample) -> Unit) {
                            receive(VideoSample(VideoPacket.Session(100, 200), 0, 1234, "clock"))
                            receive(VideoSample(VideoPacket.Data(byteArrayOf(1), 0, false, true), 0, 1234, "clock"))
                            try {
                                kotlinx.coroutines.awaitCancellation()
                            } finally {
                                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                                    ending.complete(Unit)
                                    ended.await()
                                }
                            }
                        }
                    }
                }
            withTimeout(5000) { hub.watch("serial").first() }
            withTimeout(5000) { ending.await() }
            val back = async { hub.watch("serial").first() }
            kotlinx.coroutines.delay(100)
            assertTrue(back.isActive)
            assertEquals(1, count.get(), "one capture at a time")
            ended.complete(Unit)
            next.send(VideoPacket.Session(100, 200))
            next.send(VideoPacket.Data(byteArrayOf(1), 0, false, true))
            assertTrue(withTimeout(5000) { back.await() }.hasHeader())
            hub.stop()
            hub.awaitStop(5000)
        }

    @Test fun `cleanup failure gates restart instead of launching another encoder`() =
        runBlocking<Unit> {
            val count = AtomicInteger()
            val hub =
                SharedVideo { _, _ ->
                    count.incrementAndGet()
                    object : VideoSource {
                        override fun interrupt() {}

                        override suspend fun run(receive: suspend (VideoSample) -> Unit): Unit =
                            throw VideoCleanupException("unknown child", IllegalStateException()) {
                                throw VideoException("unproven")
                            }
                    }
                }
            val failure = runCatching { withTimeout(5000) { hub.watch("serial").first() } }.exceptionOrNull()
            assertInstanceOf(VideoCleanupException::class.java, failure)
            val gated = runCatching { hub.watch("serial").first() }.exceptionOrNull()
            assertInstanceOf(VideoException::class.java, gated)
            assertTrue(gated!!.message!!.contains("unproven"))
            assertEquals(1, count.get())
            hub.stop()
            hub.awaitStop(5000)
        }
}
