package io.github.noamcohen48.tap.daemon.grpc

import com.google.protobuf.ByteString
import io.github.jaredmdobson.concentus.OpusException
import io.github.noamcohen48.tap.api.v1.AudioLevel
import io.github.noamcohen48.tap.api.v1.AudioSource
import io.github.noamcohen48.tap.api.v1.AudioStreamHeader
import io.github.noamcohen48.tap.api.v1.AudioStreamPacket
import io.github.noamcohen48.tap.api.v1.ListenAudioRequest
import io.github.noamcohen48.tap.api.v1.ListenAudioResponse
import io.github.noamcohen48.tap.api.v1.PcmFormat
import io.github.noamcohen48.tap.api.v1.RecordingTimeline
import io.github.noamcohen48.tap.api.v1.StartRecordingRequest
import io.github.noamcohen48.tap.api.v1.StartRecordingResponse
import io.github.noamcohen48.tap.api.v1.StopRecordingRequest
import io.github.noamcohen48.tap.api.v1.StopRecordingResponse
import io.github.noamcohen48.tap.api.v1.StopRecordingStreamRequest
import io.github.noamcohen48.tap.api.v1.StopRecordingStreamResponse
import io.github.noamcohen48.tap.daemon.core.AttachedDevice
import io.github.noamcohen48.tap.daemon.core.AudioUpdate
import io.github.noamcohen48.tap.daemon.core.OpusPcm
import io.github.noamcohen48.tap.daemon.core.TapDaemon
import io.github.noamcohen48.tap.daemon.core.UnknownAttachedDeviceException
import io.github.noamcohen48.tap.host.AudioCaptureException
import io.github.noamcohen48.tap.host.AudioSettings
import io.github.noamcohen48.tap.host.CaptureBackendMissingException
import io.github.noamcohen48.tap.host.MediaClock
import io.github.noamcohen48.tap.host.Mp4Writer
import io.github.noamcohen48.tap.host.ScrcpyRecorder
import io.github.noamcohen48.tap.host.UnsupportedApiException
import io.github.noamcohen48.tap.host.VideoException
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.OperationRequirements
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The RPCs that record the screen and sound, and stream live audio. */
internal class RecordingHandlers(
    private val daemon: TapDaemon,
) {
    suspend fun startRecording(request: StartRecordingRequest): StartRecordingResponse =
        reply {
            val wanted = request.audioSource
            argument(request.video || wanted != AudioSource.AUDIO_SOURCE_UNSPECIFIED) { "video or audio_source must be set" }
            argument(request.maxDurationMs >= 0) { "max_duration_ms must be nonnegative" }
            val maxSize = request.maxSize.takeIf { request.hasMaxSize() }
            argument(maxSize == null || (request.video && maxSize >= 0)) { "max_size must be nonnegative and requires video" }
            argument(request.name.length <= MAX_RECORDING_NAME) { "name must be at most $MAX_RECORDING_NAME characters" }
            val audio = wanted != AudioSource.AUDIO_SOURCE_UNSPECIFIED
            if (audio) argument(wanted in AUDIO_SOURCES) { "audio_source is unknown" }
            val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId)
            val source = if (audio) audioSource(attached, wanted) else null
            attached.recording.start(request.video, source?.let(AUDIO_SOURCES::getValue), request.maxDurationMs, maxSize, request.name)
            StartRecordingResponse.newBuilder().apply { source?.let { audioSource = it } }.build()
        }

    /** The whole recording in one reply, up to [ScrcpyRecorder.UNARY_MAX_BYTES]. */
    suspend fun stopRecording(request: StopRecordingRequest): StopRecordingResponse =
        reply {
            val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId, requireDriver = false)
            attached.recording.finish(request.name) { file, format, timeline, level ->
                val bytes =
                    withContext(Dispatchers.IO) {
                        ScrcpyRecorder.checkUnarySize(Files.size(file), attached.deviceSession.serial)
                        Files.readAllBytes(file)
                    }
                recordingResult(attached, format, timeline, level, MessageDigest.getInstance("SHA-256").digest(bytes))
                    .setData(ByteString.copyFrom(bytes))
                    .build()
            }
        }

    fun stopRecordingStream(request: StopRecordingStreamRequest): Flow<StopRecordingStreamResponse> =
        flow {
            val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId, requireDriver = false)
            attached.recording.finish(request.name) { file, format, timeline, level ->
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(PULL_CHUNK_BYTES)
                Files.newInputStream(file).use { input ->
                    while (true) {
                        val read = withContext(Dispatchers.IO) { input.read(buffer) }
                        if (read < 0) break
                        digest.update(buffer, 0, read)
                        emit(StopRecordingStreamResponse.newBuilder().setChunk(ByteString.copyFrom(buffer, 0, read)).build())
                    }
                }
                emit(StopRecordingStreamResponse.newBuilder().setResult(recordingResult(attached, format, timeline, level, digest.digest())).build())
            }
        }.catch { error ->
            throw if (error is CancellationException) error else error.toStatus()
        }

    private fun recordingResult(
        attached: AttachedDevice,
        format: String,
        timeline: RecordingTimeline?,
        level: AudioLevel?,
        sha256: ByteArray,
    ): StopRecordingResponse.Builder =
        StopRecordingResponse
            .newBuilder()
            .setFormat(format)
            .setSha256(sha256.joinToString("") { "%02x".format(it) })
            .apply {
                timeline?.let { setTimeline(it.toBuilder().setAttachedDeviceId(attached.id)) }
                level?.let { audioLevel = it }
            }

    /**
     * Live audio from the daemon's shared capture of the device and source ([SharedAudio]):
     * the header, then packets until the time asked for passed, the client cancels, the capture
     * fails or the device is detached. The listener is lossy: it never holds back the capture, a
     * recording or another listener; what it was too slow for is counted in the next packet's
     * `dropped_before`. PCM is decoded here, per listener: the capture itself stays Opus.
     */
    fun listenAudio(request: ListenAudioRequest): Flow<ListenAudioResponse> =
        channelFlow {
            argument(request.source in AUDIO_SOURCES) { "source must be set" }
            argument(request.maxDurationMs >= 0) { "max_duration_ms must be nonnegative" }
            val pcm = request.pcm.takeIf { request.hasPcm() }
            if (pcm != null) {
                argument(pcm.sampleRate in OpusPcm.SAMPLE_RATES) { "pcm.sample_rate must be one of ${OpusPcm.SAMPLE_RATES.joinToString()}" }
                argument(pcm.channels in 1..2) { "pcm.channels must be 1 or 2" }
            }
            val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId)
            if (!attached.recording.serverAvailable()) throw CaptureBackendMissingException()
            val source = audioSource(attached, request.source)
            val detach =
                launch {
                    attached.detached.await()
                    throw UnknownAttachedDeviceException(attached.id)
                }
            val decoder = pcm?.let { OpusPcm(it.sampleRate, it.channels) }
            val started = CompletableDeferred<Unit>()
            val listening =
                launch {
                    daemon.sharedAudio.listen(attached.deviceSession.serial, AudioSettings(AUDIO_SOURCES.getValue(source))).collect { update ->
                        if (!update.sample.packet.configuration) {
                            send(audioPacket(update, decoder))
                        } else if (!started.isCompleted) {
                            send(audioHeader(update, source, pcm))
                            started.complete(Unit)
                        }
                    }
                }
            listening.invokeOnCompletion { started.complete(Unit) }
            started.await()
            if (request.maxDurationMs > 0) {
                withTimeoutOrNull(request.maxDurationMs) { listening.join() } ?: listening.cancelAndJoin()
            } else {
                listening.join()
            }
            detach.cancel()
        }.buffer(Channel.RENDEZVOUS)
            .catch { error ->
                throw when (error) {
                    is CancellationException -> error
                    is VideoException -> AudioCaptureException(error.message ?: "The audio capture failed", error).toStatus()
                    else -> error.toStatus()
                }
            }

    /** The source [wanted] means on this device (AUTO picks one); [UnsupportedApiException] when it is too old for it. */
    private suspend fun audioSource(
        attached: AttachedDevice,
        wanted: AudioSource,
    ): AudioSource {
        val api =
            attached.deviceSession.client
                .execute(Commands.deviceInfo(), Defaults.ACTION_TIMEOUT_MS)
                .deviceInfo.apiLevel
        val source =
            when {
                wanted != AudioSource.AUDIO_SOURCE_AUTO -> wanted
                api >= OperationRequirements.RECORD_PLAYBACK_API -> AudioSource.AUDIO_SOURCE_PLAYBACK
                else -> AudioSource.AUDIO_SOURCE_OUTPUT
            }
        val required =
            if (source == AudioSource.AUDIO_SOURCE_PLAYBACK) OperationRequirements.RECORD_PLAYBACK_API else OperationRequirements.RECORD_AUDIO_API
        if (api < required) {
            throw UnsupportedApiException(attached.deviceSession.serial, required, api, "Capturing ${AUDIO_SOURCES.getValue(source)} audio")
        }
        return source
    }

    private fun audioHeader(
        update: AudioUpdate,
        source: AudioSource,
        pcm: PcmFormat?,
    ): ListenAudioResponse =
        ListenAudioResponse
            .newBuilder()
            .setHeader(
                AudioStreamHeader
                    .newBuilder()
                    .setStreamId(update.streamId)
                    .setClockId(MediaClock.id)
                    .setSource(source)
                    .apply { if (pcm == null) opusHead = ByteString.copyFrom(update.sample.packet.bytes) }
                    .setSampleRate(pcm?.sampleRate ?: 48_000)
                    .setChannels(pcm?.channels ?: 2)
                    .setStartedMonotonicNs(MediaClock.nowNs()),
            ).build()

    private fun audioPacket(
        update: AudioUpdate,
        decoder: OpusPcm?,
    ): ListenAudioResponse {
        val packet = update.sample.packet
        val data =
            try {
                decoder?.decode(packet.bytes) ?: packet.bytes
            } catch (error: OpusException) {
                throw AudioCaptureException("The device sent audio that is not Opus: ${error.message}", error)
            }
        return ListenAudioResponse
            .newBuilder()
            .setPacket(
                AudioStreamPacket
                    .newBuilder()
                    .setSeq(update.seq)
                    .setPtsUs(packet.ptsUs)
                    .setData(ByteString.copyFrom(data))
                    .setDurationUs(Mp4Writer.opusSamples(packet.bytes) * 1_000_000L / 48_000)
                    .setReceivedMonotonicNs(update.sample.receivedMonotonicNs)
                    .setReceivedEpochMs(update.sample.receivedEpochMs)
                    .setDroppedBefore(update.droppedBefore),
            ).build()
    }
}

private const val MAX_RECORDING_NAME = 64

/** The capture sources a request may name, as scrcpy calls them; AUTO is resolved to one of the others first. */
private val AUDIO_SOURCES =
    mapOf(
        AudioSource.AUDIO_SOURCE_AUTO to "auto",
        AudioSource.AUDIO_SOURCE_OUTPUT to "output",
        AudioSource.AUDIO_SOURCE_PLAYBACK to "playback",
        AudioSource.AUDIO_SOURCE_MIC to "mic",
    )
