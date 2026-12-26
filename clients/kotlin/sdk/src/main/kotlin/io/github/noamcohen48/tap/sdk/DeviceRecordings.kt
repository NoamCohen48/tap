package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.StartRecordingRequest
import io.github.noamcohen48.tap.api.v1.StopRecordingStreamRequest
import java.io.OutputStream
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Starts and stops recordings, and downloads them. */
internal class DeviceRecordings(
    private val device: Device,
) {
    private val ownerConnection get() = device.ownerConnection
    private val client get() = ownerConnection.client
    private val attachedDeviceId get() = device.attachedDeviceId
    private val serial get() = device.serial

    suspend fun record(
        path: Path,
        video: Boolean,
        audio: AudioSource?,
        maxDuration: Duration?,
        maxSize: Int?,
        block: suspend () -> Unit,
    ): RecordingInfo {
        val name = "record-${java.util.UUID.randomUUID()}"
        startRecording(video, audio, maxDuration, maxSize, name)
        try {
            block()
        } catch (failure: Throwable) {
            withContext(NonCancellable) {
                runCatching { saveRecording(path, name, fitName = true) }.onFailure(failure::addSuppressed)
            }
            throw failure
        }
        return saveRecording(path, name, fitName = true)
    }

    suspend fun startRecording(
        video: Boolean,
        audio: AudioSource?,
        maxDuration: Duration?,
        maxSize: Int?,
        name: String,
    ): AudioSource? {
        ensureTapBound("Device.startRecording")
        require(video || audio != null) { "nothing to record: keep video or choose an audio source" }
        require(maxSize == null || (video && maxSize >= 0)) { "maxSize must be nonnegative and requires video" }
        val request =
            StartRecordingRequest
                .newBuilder()
                .setClientConnectionId(ownerConnection.id)
                .setAttachedDeviceId(attachedDeviceId)
                .setVideo(video)
                .setMaxDurationMs(limitMs(maxDuration))
                .setName(name)
                .apply {
                    if (audio != null) setAudioSource(audio.toProto())
                    if (maxSize != null) setMaxSize(maxSize)
                }.build()
        return device.admitted("Device.startRecording") {
            mapped(serial) {
                client.devices.withDeadlineAfter(30, TimeUnit.SECONDS).startRecording(request).audioSource.toModel()
            }
        }
    }

    /** [fitName]: the file gets the recording's own extension, whatever format the server recorded. */
    suspend fun saveRecording(
        target: Path,
        name: String,
        fitName: Boolean,
    ): RecordingInfo {
        val (info, file) =
            saveVerified(
                target,
                ".tap-recording-",
                { absolute, info: RecordingInfo -> if (fitName) absolute.withRecordingExtension(info.format) else absolute },
            ) { downloadRecording(it, name) }
        return info.copy(path = file)
    }

    private fun Path.withRecordingExtension(format: String): Path {
        val name = fileName.toString()
        val known = name.contains('.') && name.substringAfterLast('.').lowercase() in RECORDING_FORMATS
        return resolveSibling("${if (known) name.substringBeforeLast('.') else name}.$format")
    }

    suspend fun downloadRecording(
        out: OutputStream,
        name: String,
    ): RecordingInfo {
        ensureTapBound("Device.stopRecording")
        return device.admitted("Device.stopRecording") {
            val request =
                StopRecordingStreamRequest
                    .newBuilder()
                    .setClientConnectionId(ownerConnection.id)
                    .setAttachedDeviceId(attachedDeviceId)
                    .setName(name)
                    .build()
            val response =
                client.devices
                    .stopRecordingStream(request)
                    .writeVerified(out, "recording", serial, { if (it.hasResult()) it.result else null }, { it.chunk }, { it.sha256 })
            check(response.format in RECORDING_FORMATS) { "Unknown recording format: ${response.format}" }
            response.recordingInfo()
        }
    }
}

private val RECORDING_FORMATS = setOf("mp4", "mkv", "opus")
