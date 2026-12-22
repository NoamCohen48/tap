package io.github.noamcohen48.tap.daemon.grpc

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.AudioSource
import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.DeviceInfo
import io.github.noamcohen48.tap.api.v1.FailureReason
import io.github.noamcohen48.tap.api.v1.InjectMicrophoneHeader
import io.github.noamcohen48.tap.api.v1.InjectMicrophoneRequest
import io.github.noamcohen48.tap.api.v1.ListenAudioRequest
import io.github.noamcohen48.tap.api.v1.ListenAudioResponse
import io.github.noamcohen48.tap.api.v1.MicrophonePreset
import io.github.noamcohen48.tap.api.v1.PcmFormat
import io.github.noamcohen48.tap.api.v1.StopRecordingStreamRequest
import io.github.noamcohen48.tap.daemon.core.OpusTone
import io.github.noamcohen48.tap.host.Adb
import io.github.noamcohen48.tap.host.AudioPacket
import io.github.noamcohen48.tap.host.AudioSample
import io.github.noamcohen48.tap.host.AudioSettings
import io.github.noamcohen48.tap.host.AudioStreamSource
import io.github.noamcohen48.tap.host.MediaClock
import io.github.noamcohen48.tap.host.MicrophoneStream
import io.grpc.Status
import io.grpc.StatusException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** ListenAudio streams the shared capture alongside a recording and an injection, and ends on detach. */
class ListenAudioServiceTest {
    private class Capture(
        val settings: AudioSettings,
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
                withContext(NonCancellable) { stopped.complete(Unit) }
            }
        }

        fun configure() = packets.trySend(AudioSample(AudioPacket(OPUS_HEAD, 0, true), MediaClock.nowNs(), 1_000))

        fun packet(index: Int) =
            packets.trySend(AudioSample(AudioPacket(byteArrayOf(0xfc.toByte(), index.toByte()), index * 20_000L, false), MediaClock.nowNs(), 1_000L + index))
    }

    private class Microphone : MicrophoneStream {
        var frames = 0L
        var stops = 0

        override suspend fun write(pcm: ByteArray) {
            frames += pcm.size / 4
        }

        override suspend fun finish(): Long = frames

        override suspend fun stop() {
            stops++
        }

        override suspend fun awaitStopped(): Nothing = kotlinx.coroutines.awaitCancellation()
    }

    private val captures = Collections.synchronizedList(mutableListOf<Capture>())

    private fun <T> withListening(
        microphone: Microphone = Microphone(),
        configured: Boolean = true,
        block: suspend AttachedHarness.() -> T,
    ): T =
        runBlocking {
            AttachedHarness.with(
                object : Adb("fake-adb") {},
                microphone = { microphone },
                audioSource = if (configured) { _, settings -> Capture(settings).also { captures += it } } else null,
                block = block,
            )
        }

    private fun AttachedHarness.listenRequest(
        source: AudioSource,
        more: ListenAudioRequest.Builder.() -> Unit = {},
    ) =
        ListenAudioRequest
            .newBuilder()
            .setClientConnectionId(connectionId)
            .setAttachedDeviceId(attached.id)
            .setSource(source)
            .apply(more)
            .build()

    /** Answers the call's device_info, as the driver would, with [api]. */
    private suspend fun AttachedHarness.answerApi(api: Int) {
        val frame = withTimeout(5_000) { withContext(Dispatchers.IO) { driver.nextFrame() } }
        respond(frame.requestId, CommandResult.newBuilder().setDeviceInfo(DeviceInfo.newBuilder().setApiLevel(api)))
    }

    @Test
    fun `a listener hears the capture a recording and an injection share, and detach ends it`() {
        val microphone = Microphone()
        withListening(microphone) {
            coroutineScope {
                val heard = Collections.synchronizedList(mutableListOf<ListenAudioResponse>())
                val listening = async { runCatching { devices.listenAudio(listenRequest(AudioSource.AUDIO_SOURCE_MIC)).collect { heard += it } } }
                answerApi(34)
                withTimeout(5_000) { while (captures.isEmpty()) delay(5) }
                val capture = captures.single()
                capture.started.await()
                capture.configure()
                capture.packet(1)
                withTimeout(5_000) { while (heard.size < 2) delay(5) }

                // A recording of the same source joins the running capture: no second one.
                attached.recording.start(video = false, audioSource = "mic", maxDurationMs = 0)
                capture.packet(2)
                val played =
                    devices
                        .injectMicrophone(
                            flowOf(
                                InjectMicrophoneRequest
                                    .newBuilder()
                                    .setHeader(
                                        InjectMicrophoneHeader
                                            .newBuilder()
                                            .setClientConnectionId(connectionId)
                                            .setAttachedDeviceId(attached.id)
                                            .setPreset(MicrophonePreset.MICROPHONE_PRESET_MIC),
                                    ).build(),
                                InjectMicrophoneRequest.newBuilder().setPcm(ByteString.copyFrom(ByteArray(4_000))).build(),
                            ),
                        ).toList()
                        .last()
                        .finished.frames
                assertEquals(1_000L, played)
                capture.packet(3)
                withTimeout(5_000) { while (heard.size < 4) delay(5) }
                val recorded = java.io.ByteArrayOutputStream()
                devices
                    .stopRecordingStream(
                        StopRecordingStreamRequest
                            .newBuilder()
                            .setClientConnectionId(connectionId)
                            .setAttachedDeviceId(attached.id)
                            .build(),
                    ).collect { if (it.hasChunk()) recorded.write(it.chunk.toByteArray()) else assertEquals("mp4", it.result.format) }
                assertTrue(recorded.size() > 0)
                assertEquals(1, captures.size)
                assertTrue(!capture.stopped.isCompleted, "the recording stopped a capture a listener still reads")

                val header = heard[0].header
                assertEquals(AudioSource.AUDIO_SOURCE_MIC, header.source)
                assertTrue(header.startedMonotonicNs > 0)
                assertEquals(MediaClock.id, header.clockId)
                assertEquals(ByteString.copyFrom(OPUS_HEAD), header.opusHead)
                assertEquals(48_000, header.sampleRate)
                assertEquals(2, header.channels)
                val packets = heard.drop(1).map { it.packet }
                assertEquals(listOf(1L, 2L, 3L), packets.map { it.seq })
                assertEquals(listOf(20_000L, 40_000L, 60_000L), packets.map { it.ptsUs })
                assertEquals(listOf(1_001L, 1_002L, 1_003L), packets.map { it.receivedEpochMs })
                assertTrue(packets.all { it.durationUs == 20_000L && it.droppedBefore == 0L })

                daemon.detachDevice(attached.id, connectionId)
                val ended = withTimeout(5_000) { listening.await() }.exceptionOrNull()
                assertTrue(ended is StatusException, "$ended")
                assertEquals(Status.Code.NOT_FOUND, ended.status.code)
                withTimeout(5_000) { capture.stopped.await() }
            }
        }
        assertEquals(1, microphone.stops)
    }

    @Test
    fun `an unknown source, an old device and a daemon without a scrcpy server are refused`() {
        withListening {
            val unknown = assertFailsWith<StatusException> { devices.listenAudio(listenRequest(AudioSource.AUDIO_SOURCE_UNSPECIFIED)).collect() }
            assertEquals(Status.Code.INVALID_ARGUMENT, unknown.status.code)
            coroutineScope {
                val old = async { runCatching { devices.listenAudio(listenRequest(AudioSource.AUDIO_SOURCE_PLAYBACK)).collect() }.exceptionOrNull() }
                answerApi(32)
                val refused = withTimeout(5_000) { old.await() } as StatusException
                assertEquals(Status.Code.FAILED_PRECONDITION, refused.status.code)
                assertEquals(FailureReason.FAILURE_REASON_UNSUPPORTED_API.name, refused.trailers?.let { failureReason(it) })
                assertTrue("API 32" in refused.status.description.orEmpty(), refused.status.description)
            }
            assertTrue(captures.isEmpty())
        }
        withListening(configured = false) {
            val missing = assertFailsWith<StatusException> { devices.listenAudio(listenRequest(AudioSource.AUDIO_SOURCE_OUTPUT)).collect() }
            assertEquals(Status.Code.FAILED_PRECONDITION, missing.status.code)
            assertEquals(FailureReason.FAILURE_REASON_CAPTURE_BACKEND_MISSING.name, missing.trailers?.let { failureReason(it) })
        }
    }

    @Test
    fun `PCM is decoded to the format asked for, AUTO picks the source, and a time limit ends a silent stream`() {
        withListening {
            coroutineScope {
                val listening =
                    async {
                        devices
                            .listenAudio(
                                listenRequest(AudioSource.AUDIO_SOURCE_AUTO) {
                                    pcm = PcmFormat.newBuilder().setSampleRate(16_000).setChannels(1).build()
                                    maxDurationMs = 700
                                },
                            ).toList()
                    }
                answerApi(34)
                withTimeout(5_000) { while (captures.isEmpty()) delay(5) }
                val capture = captures.single()
                assertEquals(AudioSettings("playback"), capture.settings)
                delay(1_000) // the limit counts from the header, not from the request
                capture.configure()
                val tone = OpusTone.packets(10, 0.5)
                for ((i, bytes) in tone.withIndex()) capture.packets.trySend(AudioSample(AudioPacket(bytes, i * 20_000L, false), MediaClock.nowNs(), 1_000))
                val heard = withTimeout(5_000) { listening.await() } // completes normally although nothing else came
                val header = heard.first().header
                assertEquals(AudioSource.AUDIO_SOURCE_PLAYBACK, header.source)
                assertTrue(header.opusHead.isEmpty)
                assertEquals(16_000 to 1, header.sampleRate to header.channels)
                assertEquals(List(10) { 640 }, heard.drop(1).map { it.packet.data.size() })
                assertTrue(heard.last().packet.data.any { it != 0.toByte() })
                withTimeout(5_000) { capture.stopped.await() }

                val old = async { devices.listenAudio(listenRequest(AudioSource.AUDIO_SOURCE_AUTO) { maxDurationMs = 1 }).toList() }
                answerApi(31)
                withTimeout(5_000) { while (captures.size < 2) delay(5) }
                assertEquals(AudioSettings("output"), captures[1].settings)
                captures[1].configure()
                assertEquals(AudioSource.AUDIO_SOURCE_OUTPUT, withTimeout(5_000) { old.await() }.single().header.source)
            }
            for (format in listOf(PcmFormat.newBuilder().setSampleRate(44_100).setChannels(2), PcmFormat.newBuilder().setSampleRate(48_000).setChannels(3))) {
                val refused = assertFailsWith<StatusException> { devices.listenAudio(listenRequest(AudioSource.AUDIO_SOURCE_MIC) { setPcm(format) }).collect() }
                assertEquals(Status.Code.INVALID_ARGUMENT, refused.status.code)
            }
        }
    }

    private fun failureReason(trailers: io.grpc.Metadata): String? =
        trailers.keys().firstNotNullOfOrNull { key ->
            if (!key.endsWith("-bin")) return@firstNotNullOfOrNull null
            runCatching {
                io.github.noamcohen48.tap.api.v1.Failure
                    .parseFrom(trailers.get(io.grpc.Metadata.Key.of(key, io.grpc.Metadata.BINARY_BYTE_MARSHALLER)))
                    .reason.name
            }.getOrNull()
        }

    private companion object {
        val OPUS_HEAD = "OpusHead".toByteArray() + byteArrayOf(1, 2, 0x38, 1, 0x80.toByte(), 0xbb.toByte(), 0, 0, 0, 0, 0)
    }
}
