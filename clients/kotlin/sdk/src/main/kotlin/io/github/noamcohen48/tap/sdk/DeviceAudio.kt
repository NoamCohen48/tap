package io.github.noamcohen48.tap.sdk

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.GetMicrophoneStatusRequest
import io.github.noamcohen48.tap.api.v1.InjectMicrophoneHeader
import io.github.noamcohen48.tap.api.v1.ListenAudioRequest
import io.github.noamcohen48.tap.api.v1.PcmFormat
import io.github.noamcohen48.tap.api.v1.PlayMicrophoneRequest
import io.github.noamcohen48.tap.api.v1.StopMicrophoneRequest
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.produceIn

/** The microphone and listening calls of a [Device]. */
internal class DeviceAudio(
    private val device: Device,
    private val lifecycle: DeviceLifecycle,
) {
    private val ownerConnection get() = device.ownerConnection
    private val client get() = ownerConnection.client
    private val attachedDeviceId get() = device.attachedDeviceId
    private val serial get() = device.serial

    suspend fun <T> microphone(
        preset: MicrophonePreset,
        block: suspend Microphone.() -> T,
    ): T {
        ensureTapBound("Device.microphone")
        return device.admitted("Device.microphone") {
            lifecycle.stoppedByDetach("microphone injection") {
                mapped(serial) {
                    coroutineScope {
                        val microphone = Microphone(serial, this)
                        microphone.open(microphoneHeader(preset)) { client.devices.injectMicrophone(it) }
                        val result = microphone.block()
                        microphone.close()
                        result
                    }
                }
            }
        }
    }

    suspend fun injectMicrophone(
        audio: MicrophoneAudio,
        preset: MicrophonePreset,
    ): Long =
        try {
            microphone(preset) {
                play(audio)
                awaitPlayed()
                framesPlayed
            }
        } finally {
            audio.close()
        }

    suspend fun startMicrophone(
        audio: MicrophoneAudio,
        preset: MicrophonePreset,
    ): MicrophoneStatus {
        val parts =
            flow {
                emit(PlayMicrophoneRequest.newBuilder().setHeader(microphoneHeader(preset)).build())
                audio.chunks.collect { emit(PlayMicrophoneRequest.newBuilder().setPcm(ByteString.copyFrom(it)).build()) }
            }
        return try {
            ensureTapBound("Device.startMicrophone")
            device.admitted("Device.startMicrophone") { mapped(serial) { client.devices.playMicrophone(parts).status.toModel() } }
        } finally {
            audio.close()
        }
    }

    suspend fun stopMicrophone(): MicrophoneStatus {
        ensureTapBound("Device.stopMicrophone")
        val request = StopMicrophoneRequest.newBuilder().setClientConnectionId(ownerConnection.id).setAttachedDeviceId(attachedDeviceId).build()
        return device.admitted("Device.stopMicrophone") {
            mapped(serial) { client.devices.withDeadlineAfter(30, TimeUnit.SECONDS).stopMicrophone(request).status.toModel() }
        }
    }

    suspend fun microphoneStatus(): MicrophoneStatus {
        ensureTapBound("Device.microphoneStatus")
        val request = GetMicrophoneStatusRequest.newBuilder().setClientConnectionId(ownerConnection.id).setAttachedDeviceId(attachedDeviceId).build()
        return device.admitted("Device.microphoneStatus") {
            mapped(serial) { client.devices.withDeadlineAfter(30, TimeUnit.SECONDS).getMicrophoneStatus(request).status.toModel() }
        }
    }

    private fun microphoneHeader(preset: MicrophonePreset) =
        InjectMicrophoneHeader
            .newBuilder()
            .setClientConnectionId(ownerConnection.id)
            .setAttachedDeviceId(attachedDeviceId)
            .setPreset(preset.toProto())
            .build()

    suspend fun <T> listenAudio(
        source: AudioSource,
        duration: Duration?,
        format: AudioFormat,
        block: suspend AudioListener.() -> T,
    ): T {
        ensureTapBound("Device.listenAudio")
        val request =
            ListenAudioRequest
                .newBuilder()
                .setClientConnectionId(ownerConnection.id)
                .setAttachedDeviceId(attachedDeviceId)
                .setSource(source.toProto())
                .setMaxDurationMs(limitMs(duration))
                .apply { if (format is AudioFormat.Pcm) setPcm(PcmFormat.newBuilder().setSampleRate(format.sampleRate).setChannels(format.channels)) }
                .build()
        return device.admitted("Device.listenAudio") {
            lifecycle.stoppedByDetach("listening to audio") {
                mapped(serial) {
                    coroutineScope {
                        val responses = client.devices.listenAudio(request).buffer(Channel.RENDEZVOUS).produceIn(this)
                        try {
                            val first = responses.receiveCatching()
                            val header =
                                AudioListener.header(
                                    first.getOrNull()
                                        ?: throw first.exceptionOrNull() ?: TapException("audio from $serial ended before it started"),
                                )
                            AudioListener(header, responses).block()
                        } finally {
                            responses.cancel()
                        }
                    }
                }
            }
        }
    }
}
