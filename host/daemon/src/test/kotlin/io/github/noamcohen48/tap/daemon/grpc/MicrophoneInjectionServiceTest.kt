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
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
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
    ) : MicrophoneStream {
        /** Completed when the fake helper stops on its own (a stall). */
        val helperStopped = CompletableDeferred<Unit>()
        val chunks = mutableListOf<Int>()
        var finished = false
        var stops = 0

        override suspend fun write(pcm: ByteArray) {
            if (failWrite) throw MicrophoneInjectionException("helper stalled")
            chunks += pcm.size
        }

        override suspend fun finish(): Int {
            finished = true
            return chunks.sum() / 4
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
        block: suspend AttachedHarness.() -> T,
    ): T =
        runBlocking {
            AttachedHarness.with(object : Adb("fake-adb") {}, microphone = { presets += it; stream }, block = block)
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
