package io.github.noamcohen48.tap.daemon.grpc

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.FailureReason
import io.github.noamcohen48.tap.api.v1.InjectMicrophoneHeader
import io.github.noamcohen48.tap.api.v1.InjectMicrophoneRequest
import io.github.noamcohen48.tap.api.v1.MicrophonePreset
import io.github.noamcohen48.tap.host.Adb
import io.github.noamcohen48.tap.host.MicrophoneInjectionException
import io.github.noamcohen48.tap.host.MicrophoneStream
import io.grpc.Status
import io.grpc.StatusException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** InjectMicrophone forwards PCM in order, finishes only on a clean end, and always stops the helper. */
class MicrophoneInjectionServiceTest {
    private class FakeStream(
        private val failWrite: Boolean = false,
        private val failStop: Boolean = false,
        /** Completed to let writes through: until then each write suspends, as a device pacing PCM does. */
        val gate: CompletableDeferred<Unit> = CompletableDeferred(Unit),
    ) : MicrophoneStream {
        /** Completed when the fake helper stops on its own (a stall). */
        val helperStopped = CompletableDeferred<Unit>()
        val chunks = mutableListOf<Int>()
        var finished = false
        var stops = 0

        override suspend fun write(pcm: ByteArray) {
            if (failWrite) throw MicrophoneInjectionException("helper stalled")
            gate.await()
            chunks += pcm.size
        }

        override suspend fun finish(): Long {
            finished = true
            return chunks.sumOf { it.toLong() } / 4
        }

        override suspend fun stop() {
            stops++
            if (failStop) throw IOException("adb went away")
        }

        override suspend fun awaitStopped(): Nothing {
            helperStopped.await()
            throw MicrophoneInjectionException("The microphone helper stopped")
        }
    }

    private val presets = mutableListOf<io.github.noamcohen48.tap.host.MicrophonePreset>()

    private fun AttachedHarness.header(preset: MicrophonePreset = MicrophonePreset.MICROPHONE_PRESET_MIC) =
        InjectMicrophoneRequest
            .newBuilder()
            .setHeader(
                InjectMicrophoneHeader
                    .newBuilder()
                    .setClientConnectionId(connectionId)
                    .setAttachedDeviceId(attached.id)
                    .setPreset(preset),
            ).build()

    private fun pcm(bytes: Int) = InjectMicrophoneRequest.newBuilder().setPcm(ByteString.copyFrom(ByteArray(bytes))).build()

    private fun <T> withStream(
        stream: FakeStream,
        scrcpyLaunch: ((List<String>, java.nio.file.Path) -> Process)? = null,
        block: suspend AttachedHarness.() -> T,
    ): T =
        runBlocking {
            AttachedHarness.with(
                object : Adb("fake-adb") {},
                microphone = { presets += it; stream },
                // As DeviceSession.close does: the helper is killed, which the stream reports.
                onClose = { stream.helperStopped.complete(Unit) },
                scrcpyLaunch = scrcpyLaunch,
                block = block,
            )
        }

    /** A scrcpy child that has written [bytes] to its `--record` file and exits when stopped. */
    private class Scrcpy : Process() {
        @Volatile var alive = true

        override fun getOutputStream() = java.io.ByteArrayOutputStream()

        override fun getInputStream() = java.io.ByteArrayInputStream(ByteArray(0))

        override fun getErrorStream() = java.io.ByteArrayInputStream(ByteArray(0))

        override fun waitFor(): Int = 0.also { alive = false }

        override fun waitFor(
            timeout: Long,
            unit: java.util.concurrent.TimeUnit,
        ) = !alive

        override fun exitValue(): Int = if (alive) throw IllegalThreadStateException() else 0

        override fun destroy() {
            alive = false
        }

        override fun isAlive() = alive
    }

    private suspend fun AttachedHarness.stopRecording(): Pair<ByteArray, String> =
        coroutineScope {
            val bytes = java.io.ByteArrayOutputStream()
            var format = ""
            devices
                .stopRecordingStream(
                    io.github.noamcohen48.tap.api.v1.StopRecordingStreamRequest
                        .newBuilder()
                        .setClientConnectionId(connectionId)
                        .setAttachedDeviceId(attached.id)
                        .build(),
                ).collect { if (it.hasChunk()) bytes.write(it.chunk.toByteArray()) else format = it.result.format }
            bytes.toByteArray() to format
        }

    @Test
    fun `a microphone recording and an injection run together in either order, and detach stops both`() {
        val stream = FakeStream()
        val launches = mutableListOf<List<String>>()
        val children = mutableListOf<Scrcpy>()
        val launch: (List<String>, java.nio.file.Path) -> Process = { command, _ ->
            launches += command
            java.nio.file.Files.write(java.nio.file.Path.of(command.last().removePrefix("--record=")), byteArrayOf(7, 7, 7))
            Scrcpy().also { children += it }
        }
        withStream(stream, launch) {
            coroutineScope {
                // Recording first, then an injection that starts and ends inside it.
                attached.recording.start(video = false, audioSource = "mic", maxSeconds = 0)
                assertEquals(250L, devices.injectMicrophone(flowOf(header(), pcm(1_000))).frames)
                assertEquals(byteArrayOf(7, 7, 7).toList() to "opus", stopRecording().let { it.first.toList() to it.second })
                // An injection first, then a recording that starts and stops while it plays.
                val release = CompletableDeferred<Unit>()
                val call = async { devices.injectMicrophone(flow { emit(header()); emit(pcm(400)); release.await(); emit(pcm(400)) }).frames }
                while (stream.chunks.size < 2) delay(10)
                attached.recording.start(video = false, audioSource = "mic", maxSeconds = 0)
                assertEquals("opus", stopRecording().second)
                release.complete(Unit)
                assertEquals(450L, call.await()) // the one fake helper counts every chunk it was given
                // Both running when the device is detached: both stop.
                attached.recording.start(video = false, audioSource = "output", maxSeconds = 0)
                val open = async { runCatching { devices.injectMicrophone(flow { emit(header()); emit(pcm(400)); awaitCancellation() }) } }
                while (stream.chunks.size < 4) delay(10)
                daemon.detachDevice(attached.id, connectionId)
                assertTrue(withTimeout(5_000) { open.await() }.isFailure)
            }
        }
        // Audio only runs until stopped, like video: no default time limit.
        assertEquals(3, launches.size)
        assertTrue(launches.all { command -> command.none { it.startsWith("--time-limit") } }, launches.toString())
        assertTrue(children.none { it.alive })
        assertEquals(3, stream.stops)
    }

    @Test
    fun `a stream longer than 60 s of audio is forwarded in full`() {
        val stream = FakeStream()
        val chunks = 48_000 * 4 * 61 / 32_768 + 1
        val frames =
            withStream(stream) {
                devices.injectMicrophone(flow { emit(header()); repeat(chunks) { emit(pcm(32_768)) } }).frames
            }
        assertEquals(chunks * 32_768 / 4L, frames)
        assertTrue(frames > 48_000L * 61)
        assertEquals(chunks, stream.chunks.size)
    }

    @Test
    fun `a client faster than the device is held back instead of buffered`() {
        val stream = FakeStream(gate = CompletableDeferred())
        var emitted = 0
        val frames =
            withStream(stream) {
                coroutineScope {
                    val call =
                        async {
                            devices.injectMicrophone(
                                flow {
                                    emit(header())
                                    repeat(1_000) {
                                        emit(pcm(4))
                                        emitted++
                                    }
                                },
                            )
                        }
                    // The device takes nothing: flow control stops the client at a bounded number.
                    delay(500)
                    val held = emitted
                    assertTrue(held in 1..200, "the client got $held chunks ahead of the device")
                    stream.gate.complete(Unit)
                    call.await().frames
                }
            }
        assertEquals(1_000L, frames)
    }

    @Test
    fun `detach during an open-ended stream ends the call and stops the helper`() {
        val stream = FakeStream()
        val failure =
            withStream(stream) {
                coroutineScope {
                    val call =
                        async {
                            runCatching {
                                devices.injectMicrophone(
                                    flow {
                                        emit(header())
                                        emit(pcm(400))
                                        awaitCancellation() // a live caller that is silent
                                    },
                                )
                            }.exceptionOrNull()
                        }
                    while (stream.chunks.isEmpty()) delay(10)
                    daemon.detachDevice(attached.id, connectionId)
                    withTimeout(5_000) { call.await() }
                }
            }
        assertTrue(failure is StatusException, "$failure")
        assertEquals(false, stream.finished)
        assertEquals(1, stream.stops)
    }

    @Test
    fun `losing the client connection during an open-ended stream ends the call`() {
        val stream = FakeStream()
        val failure =
            withStream(stream) {
                coroutineScope {
                    val call =
                        async {
                            runCatching {
                                devices.injectMicrophone(flow { emit(header()); emit(pcm(400)); awaitCancellation() })
                            }.exceptionOrNull()
                        }
                    while (stream.chunks.isEmpty()) delay(10)
                    daemon.disconnectClient(connectionId, "connection lost")
                    withTimeout(5_000) { call.await() }
                }
            }
        assertTrue(failure is StatusException, "$failure")
        assertEquals(1, stream.stops)
    }

    @Test
    fun `a clean end forwards every chunk, drains and stops the helper`() {
        val stream = FakeStream()
        val frames =
            withStream(stream) {
                devices.injectMicrophone(flowOf(header(MicrophonePreset.MICROPHONE_PRESET_CAMCORDER), pcm(4_800), pcm(32_768))).frames
            }
        assertEquals((4_800 + 32_768) / 4L, frames)
        assertEquals(listOf(4_800, 32_768), stream.chunks)
        assertEquals(listOf(io.github.noamcohen48.tap.host.MicrophonePreset.CAMCORDER), presets)
        assertTrue(stream.finished)
        assertEquals(1, stream.stops)
    }

    @Test
    fun `a malformed chunk is INVALID_ARGUMENT and stops without draining`() {
        val stream = FakeStream()
        val code =
            withStream(stream) {
                assertFailsWith<StatusException> { devices.injectMicrophone(flowOf(header(), pcm(400), pcm(6))) }.status.code
            }
        assertEquals(Status.Code.INVALID_ARGUMENT, code)
        assertEquals(false, stream.finished)
        assertEquals(1, stream.stops)
    }

    @Test
    fun `a client that fails mid-stream stops the helper without draining`() {
        val stream = FakeStream()
        withStream(stream) {
            assertFailsWith<Exception> {
                devices.injectMicrophone(
                    flow {
                        emit(header())
                        emit(pcm(400))
                        throw IOException("client went away")
                    },
                )
            }
        }
        assertEquals(false, stream.finished)
        assertEquals(1, stream.stops)
    }

    @Test
    fun `a helper failure is MICROPHONE_INJECTION`() {
        val stream = FakeStream(failWrite = true)
        val failure =
            withStream(stream) {
                assertFailsWith<StatusException> { devices.injectMicrophone(flowOf(header(), pcm(400))) }
            }
        assertEquals(Status.Code.FAILED_PRECONDITION, failure.status.code)
        assertEquals(FailureReason.FAILURE_REASON_MICROPHONE_INJECTION, failure.trailers?.get(FAILURE_TRAILER)?.reason)
        assertEquals(1, stream.stops)
    }

    @Test
    fun `a helper that stops during a client pause fails the call without waiting for the next chunk`() {
        val stream = FakeStream()
        val failure =
            withStream(stream) {
                assertFailsWith<StatusException> {
                    devices.injectMicrophone(
                        flow {
                            emit(header())
                            emit(pcm(400))
                            stream.helperStopped.complete(Unit)
                            awaitCancellation() // the client never sends again
                        },
                    )
                }
            }
        assertEquals(FailureReason.FAILURE_REASON_MICROPHONE_INJECTION, failure.trailers?.get(FAILURE_TRAILER)?.reason)
        assertEquals(false, stream.finished)
        assertEquals(1, stream.stops)
    }

    @Test
    fun `a failed stop never replaces a completed injection, and a failed one is logged too`() {
        val stream = FakeStream(failStop = true)
        val (frames, operations) =
            withStream(stream) {
                val frames = devices.injectMicrophone(flowOf(header(), pcm(400))).frames
                assertFailsWith<StatusException> { devices.injectMicrophone(flowOf(header(), pcm(6))) }
                frames to daemon.eventLog(connectionId).after(0).first.filter { it.hasDevice() }.map { it.device.operation }
            }
        assertEquals(100L, frames)
        assertEquals(listOf("inject_microphone", "inject_microphone"), operations)
    }

    @Test
    fun `no preset, no PCM or PCM before the header start nothing`() {
        val stream = FakeStream()
        withStream(stream) {
            for (parts in listOf(listOf(header(MicrophonePreset.MICROPHONE_PRESET_UNSPECIFIED), pcm(4)), listOf(header()), listOf(pcm(4), header()))) {
                val code = assertFailsWith<StatusException> { devices.injectMicrophone(flowOf(*parts.toTypedArray())) }.status.code
                assertEquals(Status.Code.INVALID_ARGUMENT, code, "$parts")
            }
        }
        assertTrue(presets.isEmpty())
        assertEquals(0, stream.stops)
    }
}
