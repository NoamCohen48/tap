package io.github.noamcohen48.tap.host

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.io.PrintStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The host half of the helper pipe protocol, against an in-memory helper speaking the device half. */
class MicrophoneInputTest {
    @Test
    fun `only a root ADB shell counts as root, and a failed probe is an error`() =
        runBlocking<Unit> {
            assertTrue(FakeAdb(mapOf("shell id -u" to ok("0\n"))).shellIsRoot("s"))
            assertEquals(false, FakeAdb(mapOf("shell id -u" to ok("2000"))).shellIsRoot("s"))
            assertFailsWith<AdbCommandException> { FakeAdb(mapOf("shell id -u" to Adb.Result(1, "error: closed"))).shellIsRoot("s") }
            Unit
        }

    private val token = "0123456789abcdef01234567"
    private val keepalive = -2

    /** A child whose stdin/stdout are pipes to [helper], run on its own thread like the device process. */
    private class PipedChild(
        private val stdinFailsAfterExit: Boolean = false,
        helper: (DataInputStream, PrintStream) -> Int,
    ) : Process() {
        private val toHelper = PipedInputStream(1 shl 20)
        private val hostOut = PipedOutputStream(toHelper)
        private val fromHelper = PipedInputStream(1 shl 20)
        private val helperOut = PipedOutputStream(fromHelper)
        private val exited = CountDownLatch(1)

        @Volatile private var exit = -1

        @Volatile var destroyed = false
        val frames = mutableListOf<Int>()

        init {
            thread(isDaemon = true) {
                val out = PrintStream(helperOut, true)
                exit =
                    try {
                        helper(DataInputStream(toHelper), out)
                    } catch (_: Exception) {
                        1
                    }
                out.close()
                // As for a real process: writing to the pipe of a helper that exited fails.
                runCatching { toHelper.close() }
                exited.countDown()
            }
        }

        // Like the JDK's process stdin once the child exited: closing it flushes into a dead pipe.
        private val stdin =
            object : OutputStream() {
                override fun write(b: Int) = hostOut.write(b)

                override fun write(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ) = hostOut.write(b, off, len)

                override fun flush() = hostOut.flush()

                override fun close() {
                    if (stdinFailsAfterExit && !isAlive) throw IOException("Stream closed")
                    hostOut.close()
                }
            }

        override fun getOutputStream(): OutputStream = stdin

        override fun getInputStream(): InputStream = fromHelper

        override fun getErrorStream(): InputStream = InputStream.nullInputStream()

        override fun waitFor(): Int {
            exited.await()
            return exit
        }

        override fun waitFor(
            timeout: Long,
            unit: TimeUnit,
        ): Boolean = exited.await(timeout, unit)

        override fun exitValue(): Int = if (exited.count == 0L) exit else throw IllegalThreadStateException()

        override fun isAlive(): Boolean = exited.count != 0L

        override fun destroy() {
            destroyed = true
            runCatching { helperOut.close() }
            runCatching { toHelper.close() }
            exit = 137
            exited.countDown()
        }
    }

    /** The device half: boot, authorization, readiness, length-prefixed frames, END, FINISHED. */
    private fun conformingHelper(child: () -> PipedChild): (DataInputStream, PrintStream) -> Int =
        { input, out ->
            out.println("noise from app_process")
            out.println("TAP_MIC_BOOT $token 4242")
            check(input.readInt() == -1)
            out.println("TAP_MIC_READY $token")
            var frames = 0L
            while (true) {
                val length = input.readInt()
                if (length == keepalive) continue
                if (length == 0) break
                input.readFully(ByteArray(length))
                child().frames += length
                frames += length / 4
            }
            out.println("TAP_MIC_FINISHED $token $frames")
            0
        }

    /**
     * The device helper's liveness rule (MicrophoneInjectionMain): any host message, PCM or
     * keepalive, counts; [silenceMs] without one and it exits. Gaps in the audio do not count.
     */
    private fun livenessHelper(
        silenceMs: Long,
        keepalives: MutableList<Long> = mutableListOf(),
    ): (DataInputStream, PrintStream) -> Int =
        { input, out ->
            out.println("TAP_MIC_BOOT $token 11")
            check(input.readInt() == -1)
            out.println("TAP_MIC_READY $token")
            val seen = java.util.concurrent.atomic.AtomicLong(System.nanoTime())
            val reader =
                thread(isDaemon = true) {
                    runCatching {
                        while (true) {
                            val length = input.readInt()
                            seen.set(System.nanoTime())
                            if (length == keepalive) keepalives += System.nanoTime() else if (length > 0) input.readFully(ByteArray(length))
                        }
                    }
                }
            while (reader.isAlive && System.nanoTime() - seen.get() < silenceMs * 1_000_000) Thread.sleep(5)
            if (reader.isAlive) {
                out.println("Tap microphone injection: no message from the host for ${silenceMs}ms")
                1
            } else {
                0
            }
        }

    @Test
    fun `a stream authorizes the helper, frames its PCM and confirms every frame`() =
        runBlocking<Unit> {
            lateinit var child: PipedChild
            child = PipedChild(helper = conformingHelper { child })
            val stream = MicrophoneInput(child, token)
            stream.start(5_000)
            stream.write(ByteArray(4_800))
            stream.write(ByteArray(MicrophoneInput.MAX_CHUNK_BYTES))
            assertEquals((4_800 + MicrophoneInput.MAX_CHUNK_BYTES) / 4L, stream.finish())
            assertEquals(listOf(4_800, MicrophoneInput.MAX_CHUNK_BYTES), child.frames)
        }

    @Test
    fun `the frames played so far follow the helper's reports, and only its own`() =
        runBlocking<Unit> {
            val resume = CountDownLatch(1)
            val child =
                PipedChild { input, out ->
                    out.println("TAP_MIC_BOOT $token 9")
                    input.readInt()
                    out.println("TAP_MIC_READY $token")
                    input.readFully(ByteArray(input.readInt()))
                    out.println("TAP_MIC_PLAYED ffffffffffffffffffffffff 7")
                    out.println("TAP_MIC_PLAYED $token 60")
                    resume.await()
                    while (input.readInt() != 0) Unit
                    out.println("TAP_MIC_PLAYED $token 100")
                    out.println("TAP_MIC_FINISHED $token 100")
                    0
                }
            val stream = MicrophoneInput(child, token)
            assertEquals(0L, stream.played.value)
            stream.start(5_000)
            stream.write(ByteArray(400))
            assertEquals(60L, kotlinx.coroutines.withTimeout(5_000) { stream.played.first { it > 0 } })
            resume.countDown()
            assertEquals(100L, stream.finish())
            assertEquals(100L, stream.played.value)
        }

    @Test
    fun `reaping a killed helper whose stdin cannot be closed still succeeds`() =
        runBlocking<Unit> {
            lateinit var child: PipedChild
            child = PipedChild(stdinFailsAfterExit = true, helper = conformingHelper { child })
            val stream = MicrophoneInput(child, token)
            stream.start(5_000)
            stream.write(ByteArray(4_800))
            stream.reap()
            assertTrue(child.destroyed)
        }

    @Test
    fun `a helper that exits on its own is reported by awaitStopped`() =
        runBlocking<Unit> {
            val child =
                PipedChild { input, out ->
                    out.println("TAP_MIC_BOOT $token 9")
                    input.readInt()
                    out.println("TAP_MIC_READY $token")
                    out.println("Tap microphone injection: AudioTrack write failed (-6)")
                    1
                }
            val stream = MicrophoneInput(child, token)
            stream.start(5_000)
            val failure = assertFailsWith<MicrophoneInjectionException> { stream.awaitStopped() }
            assertEquals("Tap microphone injection: AudioTrack write failed (-6)", failure.message)
        }

    @Test
    fun `cancelling a write blocked on a helper that reads nothing returns at once and kills the child`() =
        runBlocking<Unit> {
            val child =
                PipedChild { input, out ->
                    out.println("TAP_MIC_BOOT $token 9")
                    input.readInt()
                    out.println("TAP_MIC_READY $token")
                    Thread.sleep(60_000) // never reads the PCM: the 1 MiB pipe fills and writes block
                    0
                }
            val stream = MicrophoneInput(child, token)
            stream.start(5_000)
            val started = System.nanoTime()
            val written =
                kotlinx.coroutines.withTimeoutOrNull(500) {
                    repeat(300) { stream.write(ByteArray(MicrophoneInput.MAX_CHUNK_BYTES)) }
                }
            assertEquals(null, written)
            assertTrue(System.nanoTime() - started < 3_000_000_000L, "cancellation waited for the blocked write")
            assertTrue(child.destroyed)
        }

    @Test
    fun `invalid chunks are refused before the helper sees them, and an empty stream ends with no frames`() =
        runBlocking<Unit> {
            lateinit var child: PipedChild
            child = PipedChild(helper = conformingHelper { child })
            val stream = MicrophoneInput(child, token)
            stream.start(5_000)
            assertFailsWith<IllegalArgumentException> { stream.write(ByteArray(6)) }
            assertFailsWith<IllegalArgumentException> { stream.write(ByteArray(MicrophoneInput.MAX_CHUNK_BYTES + 4)) }
            assertEquals(0L, stream.finish())
            assertTrue(child.frames.isEmpty())
        }

    @Test
    fun `a helper failure before readiness is reported with its own message`() =
        runBlocking<Unit> {
            val child =
                PipedChild { _, out ->
                    out.println("Tap microphone injection: java.lang.IllegalStateException: Android refused the audio policy (-1)")
                    1
                }
            val failure = assertFailsWith<MicrophoneInjectionException> { MicrophoneInput(child, token).start(5_000) }
            assertTrue("refused the audio policy" in failure.message!!, failure.message)
        }

    @Test
    fun `a helper that never becomes ready is killed at the bound`() =
        runBlocking<Unit> {
            val child =
                PipedChild { input, _ ->
                    try {
                        input.readInt()
                    } catch (_: EOFException) {
                    }
                    0
                }
            val failure = assertFailsWith<MicrophoneInjectionException> { MicrophoneInput(child, token).start(200) }
            assertTrue("not ready within 200ms" in failure.message!!, failure.message)
            assertTrue(child.destroyed)
        }

    @Test
    fun `a status for another token is not accepted`() =
        runBlocking<Unit> {
            val child =
                PipedChild { _, out ->
                    out.println("TAP_MIC_BOOT ffffffffffffffffffffffff 1")
                    0
                }
            assertFailsWith<MicrophoneInjectionException> { MicrophoneInput(child, token).start(5_000) }
            Unit
        }

    @Test
    fun `a helper that confirms fewer frames than were sent fails the finish`() =
        runBlocking<Unit> {
            val child =
                PipedChild { input, out ->
                    out.println("TAP_MIC_BOOT $token 7")
                    input.readInt()
                    out.println("TAP_MIC_READY $token")
                    while (input.readInt().also { if (it > 0) input.readFully(ByteArray(it)) } != 0) Unit
                    out.println("TAP_MIC_FINISHED $token 1")
                    0
                }
            val stream = MicrophoneInput(child, token)
            stream.start(5_000)
            stream.write(ByteArray(400))
            assertFailsWith<MicrophoneInjectionException> { stream.finish() }
            Unit
        }

    @Test
    fun `cancelling the caller during start kills the child instead of leaving the read blocked`() =
        runBlocking<Unit> {
            val child =
                PipedChild { input, _ ->
                    try {
                        input.readInt()
                    } catch (_: Exception) {
                    }
                    0
                }
            val started = kotlinx.coroutines.withTimeoutOrNull(200) { MicrophoneInput(child, token).start(60_000) }
            assertEquals(null, started)
            assertTrue(child.destroyed)
        }

    @Test
    fun `more than 60 s of PCM goes through, the host sets no duration limit`() =
        runBlocking<Unit> {
            lateinit var child: PipedChild
            child = PipedChild(helper = conformingHelper { child })
            val stream = MicrophoneInput(child, token)
            stream.start(5_000)
            val chunks = MICROPHONE_SAMPLE_RATE * 4 * 61 / MicrophoneInput.MAX_CHUNK_BYTES + 1
            repeat(chunks) { stream.write(ByteArray(MicrophoneInput.MAX_CHUNK_BYTES)) }
            val frames = stream.finish()
            assertEquals(chunks.toLong() * MicrophoneInput.MAX_CHUNK_BYTES / 4, frames)
            assertTrue(frames > MICROPHONE_SAMPLE_RATE * 61L)
        }

    @Test
    fun `keepalives keep a helper alive through a pause far longer than its silence bound`() =
        runBlocking<Unit> {
            val keepalives = java.util.Collections.synchronizedList(mutableListOf<Long>())
            val child = PipedChild(helper = livenessHelper(silenceMs = 300, keepalives = keepalives))
            val stream = MicrophoneInput(child, token, keepaliveMs = 50)
            stream.start(5_000)
            stream.write(ByteArray(400))
            Thread.sleep(1_200) // a caller thinking between sentences: four times the bound
            assertTrue(child.isAlive, "the helper exited during a pause the host was alive for")
            assertTrue(keepalives.size >= 10, "only ${keepalives.size} keepalives in 1.2 s")
            stream.write(ByteArray(400))
            stream.reap()
        }

    @Test
    fun `a host that stops talking is dropped by the helper, and awaitStopped reports it`() =
        runBlocking<Unit> {
            // Keepalives slower than the helper's bound: what a wedged or dead host looks like to it.
            val child = PipedChild(helper = livenessHelper(silenceMs = 200))
            val stream = MicrophoneInput(child, token, keepaliveMs = 60_000)
            stream.start(5_000)
            val failure =
                kotlinx.coroutines.withTimeout(5_000) { assertFailsWith<MicrophoneInjectionException> { stream.awaitStopped() } }
            assertTrue("no message from the host" in failure.message!!, failure.message)
            assertFailsWith<MicrophoneInjectionException> { stream.write(ByteArray(400)) }
            stream.reap()
        }
}
