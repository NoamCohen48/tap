package io.github.noamcohen48.tap.host

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.DataOutputStream
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class ScrcpyVideoSourceTest {
    @TempDir lateinit var temp: Path

    @Test fun `interrupt unblocks idle video and reaps only its own namespace`() =
        runBlocking<Unit> {
            val calls = CopyOnWriteArrayList<String>()
            val child = FakeProcess(stdout = "TAP_VIDEO_PID=1234\n", exitDelayMs = FakeProcess.NEVER)
            ServerSocket(0).use { listener ->
                val sender =
                    thread(isDaemon = true) {
                        listener.accept().use { socket ->
                            DataOutputStream(socket.getOutputStream()).apply {
                                writeByte(0)
                                write(ByteArray(64))
                                writeInt(0x68323634)
                                writeInt(Int.MIN_VALUE)
                                writeInt(498)
                                writeInt(1024)
                                writeLong(1L shl 62)
                                writeInt(5)
                                write(byteArrayOf(0, 0, 0, 1, 0x67))
                                writeLong((1L shl 61) or 100)
                                writeInt(5)
                                write(byteArrayOf(0, 0, 0, 1, 0x65))
                                flush()
                            }
                            socket.getInputStream().read() // deliberately no further frames
                        }
                    }
                val adb =
                    object : Adb() {
                        override val video =
                            object : AdbVideo(this) {
                                override suspend fun pushServer(
                                    serial: String,
                                    server: Path,
                                    scid: String,
                                ) {
                                    calls += "push:$serial:$scid"
                                }

                                override suspend fun forwardSocket(
                                    serial: String,
                                    scid: String,
                                ): Int {
                                    calls += "forward:$serial:$scid"
                                    return listener.localPort
                                }

                                override suspend fun startServer(
                                    serial: String,
                                    scid: String,
                                    version: String,
                                    capture: ScrcpyCapture,
                                ): Process {
                                    calls += "start:$serial:$scid"
                                    return child
                                }

                                override suspend fun stopServer(
                                    serial: String,
                                    scid: String,
                                    pid: Int?,
                                ) {
                                    calls += "stop:$serial:$scid:$pid"
                                }

                                override suspend fun deleteServer(
                                    serial: String,
                                    scid: String,
                                ) {
                                    calls += "delete:$serial:$scid"
                                }
                            }

                        override suspend fun removeForward(
                            serial: String,
                            hostPort: Int,
                        ) {
                            calls += "remove:$serial:$hostPort"
                        }
                    }
                val source = ScrcpyVideoSource(adb, "one-serial", Files.createFile(temp.resolve("server")))
                val ready = CompletableDeferred<VideoSample>()
                val run =
                    async {
                        runCatching {
                            source.run { sample ->
                                val packet = sample.packet
                                if (packet is VideoPacket.Data && packet.key) ready.complete(sample)
                            }
                        }
                    }
                val sample = withTimeout(5000) { ready.await() }
                assertEquals(MediaClock.id, sample.clockId)
                assertTrue(sample.receivedMonotonicNs >= 0 && sample.receivedMonotonicNs <= MediaClock.nowNs())
                assertTrue(sample.receivedEpochMs > 0)
                source.interrupt()
                assertTrue(withTimeout(5000) { run.await() }.isFailure)
                sender.join(1000)
                assertTrue(child.destroyed.get())
                assertFalse(sender.isAlive)
                assertEquals(listOf("push", "forward", "start", "stop", "remove", "delete"), calls.map { it.substringBefore(':') })
                assertTrue(calls.all { it.split(':')[1] == "one-serial" })
                val scid = calls.first().split(':')[2]
                assertEquals("stop:one-serial:$scid:1234", calls[3])
            }
        }

    @Test fun `missing optional server performs no adb calls`() =
        runBlocking<Unit> {
            val source = ScrcpyVideoSource(Adb("not-an-executable"), "serial", temp.resolve("missing"))
            val failure = runCatching { source.run {} }.exceptionOrNull()
            assertInstanceOf(VideoException::class.java, failure)
            assertTrue(failure!!.message!!.contains("--scrcpy-server"))
        }

    @Test fun `a newer compatible server is relaunched once with the version it names`() =
        runBlocking<Unit> {
            val versions = CopyOnWriteArrayList<String>()
            val closed = ServerSocket(0).use { it.localPort } // nothing listens: the refused launch never connects
            ServerSocket(0).use { listener ->
                val sender =
                    thread(isDaemon = true) {
                        listener.accept().use { socket ->
                            DataOutputStream(socket.getOutputStream()).apply {
                                writeByte(0)
                                write(ByteArray(64))
                                writeInt(0x68323634)
                                writeInt(Int.MIN_VALUE)
                                writeInt(498)
                                writeInt(1024)
                                flush()
                            }
                            socket.getInputStream().read()
                        }
                    }
                val adb =
                    object : Adb() {
                        override val video =
                            object : AdbVideo(this) {
                                override suspend fun pushServer(
                                    serial: String,
                                    server: Path,
                                    scid: String,
                                ) {}

                                override suspend fun forwardSocket(
                                    serial: String,
                                    scid: String,
                                ): Int = if (versions.isEmpty()) closed else listener.localPort

                                override suspend fun startServer(
                                    serial: String,
                                    scid: String,
                                    version: String,
                                    capture: ScrcpyCapture,
                                ): Process {
                                    versions += version
                                    return if (versions.size == 1) {
                                        FakeProcess(
                                            stdout =
                                                "TAP_VIDEO_PID=1234\nERROR: The server version (5.0.1) does not match the client (4.1)\n",
                                            exitCode = 1,
                                            exitDelayMs = 200,
                                        )
                                    } else {
                                        FakeProcess(stdout = "TAP_VIDEO_PID=1235\n", exitDelayMs = FakeProcess.NEVER)
                                    }
                                }

                                override suspend fun stopServer(
                                    serial: String,
                                    scid: String,
                                    pid: Int?,
                                ) {}

                                override suspend fun deleteServer(
                                    serial: String,
                                    scid: String,
                                ) {}
                            }

                        override suspend fun removeForward(
                            serial: String,
                            hostPort: Int,
                        ) {}
                    }
                val server = Files.createFile(temp.resolve("server"))
                val source = ScrcpyVideoSource(adb, "serial", server, VideoSettings(maxSize = 512))
                val session = CompletableDeferred<VideoPacket>()
                val run = async { runCatching { source.run { session.complete(it.packet) } } }
                val got = kotlinx.coroutines.withTimeoutOrNull(10_000) { session.await() }
                assertEquals(VideoPacket.Session(498, 1024), got) { run.getCompleted().exceptionOrNull().toString() }
                source.interrupt()
                withTimeout(5000) { run.await() }
                sender.join(1000)
                assertEquals(listOf("4.1", "5.0.1"), versions)
            }
        }

    @Test fun `a cleanup that failed can be repeated and does only what is left`() =
        runBlocking<Unit> {
            val calls = CopyOnWriteArrayList<String>()
            val adb =
                object : Adb() {
                    override val video =
                        object : AdbVideo(this) {
                            override suspend fun pushServer(
                                serial: String,
                                server: Path,
                                scid: String,
                            ) {}

                            override suspend fun forwardSocket(
                                serial: String,
                                scid: String,
                            ): Int = 1

                            override suspend fun startServer(
                                serial: String,
                                scid: String,
                                version: String,
                                capture: ScrcpyCapture,
                            ): Process = FakeProcess(stdout = "TAP_VIDEO_PID=1234\n", exitCode = 1, exitDelayMs = 100)

                            override suspend fun stopServer(
                                serial: String,
                                scid: String,
                                pid: Int?,
                            ) {
                                calls += "stop:$pid"
                                if (calls.count { it.startsWith("stop") } == 1) throw VideoException("device is busy")
                            }

                            override suspend fun deleteServer(
                                serial: String,
                                scid: String,
                            ) {
                                calls += "delete"
                            }
                        }

                    override suspend fun removeForward(
                        serial: String,
                        hostPort: Int,
                    ) {
                        calls += "remove"
                    }
                }
            val source = ScrcpyVideoSource(adb, "serial", Files.createFile(temp.resolve("server")))
            val failure = withTimeout(10_000) { runCatching { source.run {} }.exceptionOrNull() }
            assertInstanceOf(VideoCleanupException::class.java, failure)
            assertTrue(failure!!.message!!.contains("device is busy"), failure.message)
            assertEquals(listOf("stop:1234", "remove", "delete"), calls)
            (failure as VideoCleanupException).retry()
            assertEquals(listOf("stop:1234", "delete"), calls.drop(3))
        }

    @Test fun `a server that never reports its process is a failure with its output and not a cancellation`() =
        runBlocking<Unit> {
            for ((process, says) in listOf(
                FakeProcess(stdout = "app_process: not found\n", exitCode = 127) to "exited on serial: app_process: not found",
                FakeProcess(stdout = "starting\n", exitDelayMs = FakeProcess.NEVER) to "did not report its process on serial: starting",
            )) {
                val adb =
                    object : Adb() {
                        override val video =
                            object : AdbVideo(this) {
                                override suspend fun pushServer(
                                    serial: String,
                                    server: Path,
                                    scid: String,
                                ) {}

                                override suspend fun forwardSocket(
                                    serial: String,
                                    scid: String,
                                ): Int = 1

                                override suspend fun startServer(
                                    serial: String,
                                    scid: String,
                                    version: String,
                                    capture: ScrcpyCapture,
                                ): Process = process

                                override suspend fun stopServer(
                                    serial: String,
                                    scid: String,
                                    pid: Int?,
                                ) {}

                                override suspend fun deleteServer(
                                    serial: String,
                                    scid: String,
                                ) {}
                            }

                        override suspend fun removeForward(
                            serial: String,
                            hostPort: Int,
                        ) {}
                    }
                val source = ScrcpyVideoSource(adb, "serial", temp.resolve("server").also { if (!Files.exists(it)) Files.createFile(it) })
                val failure = withTimeout(10_000) { runCatching { source.run {} }.exceptionOrNull() }
                assertInstanceOf(VideoException::class.java, failure)
                assertTrue(says in failure!!.message!!, failure.message)
            }
        }

    @Test fun `an incompatible server version is refused by name`() {
        assertThrows(IllegalArgumentException::class.java) { videoServerArguments("7fffffff", "3.3.4") }
        val args = videoServerArguments("7fffffff", "5.1", VideoSettings(maxSize = 0, bitRate = 8_000_000))
        assertTrue(args.containsAll(listOf("5.1", "max_size=0", "video_bit_rate=8000000")))
    }
}
