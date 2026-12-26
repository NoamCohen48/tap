package io.github.noamcohen48.tap.daemon.grpc

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.DeviceCall
import io.github.noamcohen48.tap.api.v1.GetMicrophoneStatusRequest
import io.github.noamcohen48.tap.api.v1.GetMicrophoneStatusResponse
import io.github.noamcohen48.tap.api.v1.InjectMicrophoneHeader
import io.github.noamcohen48.tap.api.v1.InjectMicrophoneRequest
import io.github.noamcohen48.tap.api.v1.InjectMicrophoneResponse
import io.github.noamcohen48.tap.api.v1.MicrophonePlayed
import io.github.noamcohen48.tap.api.v1.MicrophoneStarted
import io.github.noamcohen48.tap.api.v1.PlayMicrophoneRequest
import io.github.noamcohen48.tap.api.v1.PlayMicrophoneResponse
import io.github.noamcohen48.tap.api.v1.StopMicrophoneRequest
import io.github.noamcohen48.tap.api.v1.StopMicrophoneResponse
import io.github.noamcohen48.tap.daemon.core.AttachedDevice
import io.github.noamcohen48.tap.daemon.core.TapDaemon
import io.github.noamcohen48.tap.host.MediaClock
import io.github.noamcohen48.tap.host.MicrophoneInput
import io.github.noamcohen48.tap.host.MicrophonePreset
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The RPCs that play audio on the device's microphone, live or from an upload. */
internal class MicrophoneHandlers(
    private val daemon: TapDaemon,
    private val transfers: FileTransfers,
) {
    /**
     * The header starts the helper; `started` tells the client that apps hear it. PCM is then
     * forwarded chunk by chunk as it arrives. The device paces it: the helper's bounded queue,
     * the pipe, [MicrophoneInput.write] blocking, the 64-message request buffer of [produceIn]
     * and gRPC flow control hold a fast client back, so nothing buffers without bound. No
     * duration limit: the device plays silence while the client sends nothing. A normal end
     * drains and confirms every frame; any failure or cancellation stops the helper at once. The
     * event log holds the whole call, from the header to its end, failures included.
     */
    fun injectMicrophone(requests: Flow<InjectMicrophoneRequest>): Flow<InjectMicrophoneResponse> =
        channelFlow {
            val played =
                coroutineScope {
                    val parts = requests.produceIn(this)
                    try {
                        val first = parts.receiveCatching().getOrNull() ?: throw InvalidArgumentException("the header is required")
                        argument(first.partCase == InjectMicrophoneRequest.PartCase.HEADER) { "the header must come before any PCM" }
                        val preset = microphonePreset(first.header.preset)
                        val device = daemon.attachedDevice(first.header.attachedDeviceId, first.header.clientConnectionId)
                        device.recorded({ setDevice(microphoneCall("inject_microphone", preset)) }) {
                            playOnMicrophone(
                                device,
                                preset,
                                live = { ns ->
                                    val started = MicrophoneStarted.newBuilder().setClockId(MediaClock.id).setStartedMonotonicNs(ns)
                                    send(InjectMicrophoneResponse.newBuilder().setStarted(started).build())
                                },
                                played = { send(InjectMicrophoneResponse.newBuilder().setPlayed(playedFrames(it)).build()) },
                            ) { write ->
                                for (part in parts) {
                                    argument(part.partCase == InjectMicrophoneRequest.PartCase.PCM) {
                                        if (part.partCase == InjectMicrophoneRequest.PartCase.HEADER) "the header must be sent exactly once, first" else "part must be set"
                                    }
                                    write(pcmChunk(part.pcm))
                                }
                            }
                        }
                    } finally {
                        parts.cancel()
                    }
                }
            // Only now: the helper is stopped, the device is back to its real microphone.
            send(InjectMicrophoneResponse.newBuilder().setFinished(playedFrames(played)).build())
        }.buffer(Channel.RENDEZVOUS)
            .catch { error -> throw if (error is CancellationException) error else error.toStatus() }

    /**
     * Takes all of the PCM first, into an owner-only file, then plays it from there: the client
     * is done as soon as apps hear it. The playback counts as use of the connection until it ends.
     */
    suspend fun playMicrophone(requests: Flow<PlayMicrophoneRequest>): PlayMicrophoneResponse =
        reply {
            var owned: Path? = null
            try {
                // Remembered in here: a cancellation right after this block would lose the path.
                withContext(Dispatchers.IO) { owned = transfers.uploadFile("microphone") }
                val upload = checkNotNull(owned)
                var header: InjectMicrophoneHeader? = null
                withContext(Dispatchers.IO) {
                    Files.newOutputStream(upload, StandardOpenOption.TRUNCATE_EXISTING).use { out ->
                        requests.collect { part ->
                            when (part.partCase) {
                                PlayMicrophoneRequest.PartCase.HEADER -> {
                                    argument(header == null) { "the header must be sent exactly once, first" }
                                    // Refused before the audio is uploaded, not after.
                                    microphonePreset(part.header.preset)
                                    daemon.attachedDevice(part.header.attachedDeviceId, part.header.clientConnectionId)
                                    header = part.header
                                }

                                PlayMicrophoneRequest.PartCase.PCM -> {
                                    argument(header != null) { "the header must come before any PCM" }
                                    out.write(pcmChunk(part.pcm))
                                }

                                else -> {
                                    throw InvalidArgumentException("part must be set")
                                }
                            }
                        }
                    }
                }
                val h = argumentNotNull(header) { "the header is required" }
                val frames = withContext(Dispatchers.IO) { Files.size(upload) } / MicrophoneInput.FRAME_BYTES
                argument(frames > 0) { "send at least one pcm chunk" }
                val preset = microphonePreset(h.preset)
                val device = daemon.attachedDevice(h.attachedDeviceId, h.clientConnectionId)
                owned = null
                val status =
                    device.microphone.start(h.preset, frames, cleanup = { Files.deleteIfExists(upload) }) { progress, unlessStopped ->
                        device.recorded({ setDevice(microphoneCall("play_microphone", preset)) }) {
                            daemon.attachedDevice(h.attachedDeviceId, h.clientConnectionId)
                            unlessStopped {
                                playOnMicrophone(device, preset, live = { progress.live(it) }, played = { progress.played(it) }) { write ->
                                    pcmChunks(upload, write)
                                }
                            }
                        }
                    }
                PlayMicrophoneResponse.newBuilder().setStatus(status).build()
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { owned?.let(Files::deleteIfExists) }
            }
        }

    suspend fun stopMicrophone(request: StopMicrophoneRequest): StopMicrophoneResponse =
        reply {
            val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId, requireDriver = false)
            StopMicrophoneResponse.newBuilder().setStatus(attached.microphone.stop()).build()
        }

    suspend fun getMicrophoneStatus(request: GetMicrophoneStatusRequest): GetMicrophoneStatusResponse =
        reply {
            val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId, requireDriver = false)
            GetMicrophoneStatusResponse.newBuilder().setStatus(attached.microphone.status()).build()
        }

    /**
     * Runs one injection: starts the helper, calls [live] once apps hear it, lets [feed] write
     * the PCM while [played] follows the frames the device played, drains, and always stops the
     * helper. Returns the frames played.
     */
    private suspend fun playOnMicrophone(
        device: AttachedDevice,
        preset: MicrophonePreset,
        live: suspend (Long) -> Unit,
        played: suspend (Long) -> Unit,
        feed: suspend (suspend (ByteArray) -> Unit) -> Unit,
    ): Long {
        val stream = device.deviceSession.startMicrophoneInjection(preset)
        var failure: Throwable? = null
        try {
            live(MediaClock.nowNs())
            return coroutineScope {
                // A helper that stops on its own (it lost the host, a device failure) fails the
                // call now, not at the next chunk: a live caller may be silent for as long as it likes.
                val watcher = launch { stream.awaitStopped() }
                val progress = launch { stream.played.collect { if (it > 0) played(it) } }
                feed(stream::write)
                val frames = stream.finish()
                watcher.cancel()
                progress.cancelAndJoin()
                frames
            }
        } catch (error: Throwable) {
            failure = error
            throw error
        } finally {
            withContext(NonCancellable) {
                try {
                    stream.stop()
                } catch (stopFailure: Throwable) {
                    // Detach retries the stop; a failed one never replaces the call's own
                    // outcome, least of all a completed injection (a retry would play twice).
                    failure?.addSuppressed(stopFailure)
                        ?: System.err.println("[tap] microphone stop after a completed injection failed: $stopFailure")
                }
            }
        }
    }

    private suspend fun pcmChunks(
        file: Path,
        write: suspend (ByteArray) -> Unit,
    ) {
        withContext(Dispatchers.IO) { Files.newInputStream(file) }.use { input ->
            while (true) {
                val chunk = withContext(Dispatchers.IO) { input.readNBytes(MicrophoneInput.MAX_CHUNK_BYTES) }
                if (chunk.isEmpty()) return
                write(chunk)
            }
        }
    }

    private fun pcmChunk(pcm: ByteString): ByteArray {
        argument(
            pcm.size() in MicrophoneInput.FRAME_BYTES..MicrophoneInput.MAX_CHUNK_BYTES &&
                pcm.size() % MicrophoneInput.FRAME_BYTES == 0,
        ) { "pcm must be 4..${MicrophoneInput.MAX_CHUNK_BYTES} bytes of whole 4-byte frames, not ${pcm.size()}" }
        return pcm.toByteArray()
    }

    private fun playedFrames(frames: Long) = MicrophonePlayed.newBuilder().setFrames(frames).setMonotonicNs(MediaClock.nowNs())

    private fun microphoneCall(
        operation: String,
        preset: MicrophonePreset,
    ): DeviceCall =
        DeviceCall
            .newBuilder()
            .setOperation(operation)
            .setMicrophonePreset(preset.argument)
            .build()

    private fun microphonePreset(preset: io.github.noamcohen48.tap.api.v1.MicrophonePreset): MicrophonePreset =
        when (preset) {
            io.github.noamcohen48.tap.api.v1.MicrophonePreset.MICROPHONE_PRESET_MIC -> MicrophonePreset.MIC
            io.github.noamcohen48.tap.api.v1.MicrophonePreset.MICROPHONE_PRESET_CAMCORDER -> MicrophonePreset.CAMCORDER
            io.github.noamcohen48.tap.api.v1.MicrophonePreset.MICROPHONE_PRESET_VOICE_RECOGNITION -> MicrophonePreset.VOICE_RECOGNITION
            io.github.noamcohen48.tap.api.v1.MicrophonePreset.MICROPHONE_PRESET_VOICE_COMMUNICATION -> MicrophonePreset.VOICE_COMMUNICATION
            else -> throw InvalidArgumentException("preset must be set")
        }
}
