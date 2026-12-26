package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.ImageFormat
import io.github.noamcohen48.tap.daemon.core.EvidenceRules
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.EvidenceMoment
import io.github.jaredmdobson.concentus.OpusException
import io.github.noamcohen48.tap.api.v1.AudioLevel
import io.github.noamcohen48.tap.api.v1.AudioSource
import io.github.noamcohen48.tap.api.v1.GetMicrophoneStatusRequest
import io.github.noamcohen48.tap.api.v1.GetMicrophoneStatusResponse
import io.github.noamcohen48.tap.api.v1.MicrophonePlayed
import io.github.noamcohen48.tap.api.v1.MicrophoneStarted
import io.github.noamcohen48.tap.api.v1.PcmFormat
import io.github.noamcohen48.tap.api.v1.PlayMicrophoneRequest
import io.github.noamcohen48.tap.api.v1.PlayMicrophoneResponse
import io.github.noamcohen48.tap.api.v1.RecordingTimeline
import io.github.noamcohen48.tap.api.v1.StopMicrophoneRequest
import io.github.noamcohen48.tap.api.v1.StopMicrophoneResponse
import io.github.noamcohen48.tap.api.v1.InjectMicrophoneHeader
import io.github.noamcohen48.tap.daemon.core.InvalidRedactionException
import io.github.noamcohen48.tap.daemon.core.OpusPcm
import io.github.noamcohen48.tap.host.AudioCaptureException
import io.github.noamcohen48.tap.host.CaptureBackendMissingException
import io.github.noamcohen48.tap.host.MICROPHONE_INJECTION_API
import io.github.noamcohen48.tap.host.MICROPHONE_INJECTION_ROOT_API
import io.github.noamcohen48.tap.host.ScrcpyRecorder
import io.github.noamcohen48.tap.host.TapHostException
import io.github.noamcohen48.tap.host.UnsupportedApiException
import io.github.noamcohen48.tap.host.VideoException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.AppProfileResult
import io.github.noamcohen48.tap.api.v1.CpuSamplingConfig
import io.github.noamcohen48.tap.api.v1.StartAppProfileRequest
import io.github.noamcohen48.tap.api.v1.StartAppProfileResponse
import io.github.noamcohen48.tap.api.v1.StopAppProfileRequest
import io.github.noamcohen48.tap.api.v1.StopAppProfileResponse
import io.github.noamcohen48.tap.host.AppProfileConfig
import io.github.noamcohen48.tap.host.AppProfiles
import io.github.noamcohen48.tap.api.v1.AcknowledgeAppDeathsRequest
import io.github.noamcohen48.tap.api.v1.AcknowledgeAppDeathsResponse
import io.github.noamcohen48.tap.api.v1.AddMediaRequest
import io.github.noamcohen48.tap.api.v1.AddMediaResponse
import io.github.noamcohen48.tap.api.v1.ListAvdsRequest
import io.github.noamcohen48.tap.api.v1.ListAvdsResponse
import io.github.noamcohen48.tap.api.v1.StartEmulatorRequest
import io.github.noamcohen48.tap.api.v1.StartEmulatorResponse
import io.github.noamcohen48.tap.api.v1.WaitEmulatorReadyRequest
import io.github.noamcohen48.tap.api.v1.WaitEmulatorReadyResponse
import io.github.noamcohen48.tap.api.v1.StopEmulatorRequest
import io.github.noamcohen48.tap.api.v1.StopEmulatorResponse
import io.github.noamcohen48.tap.api.v1.GetEmulatorNetworkRequest
import io.github.noamcohen48.tap.api.v1.GetEmulatorNetworkResponse
import io.github.noamcohen48.tap.api.v1.SetEmulatorNetworkSpeedRequest
import io.github.noamcohen48.tap.api.v1.SetEmulatorNetworkSpeedResponse
import io.github.noamcohen48.tap.api.v1.SetEmulatorNetworkLatencyRequest
import io.github.noamcohen48.tap.api.v1.SetEmulatorNetworkLatencyResponse
import io.github.noamcohen48.tap.api.v1.EmulatorNetwork
import io.github.noamcohen48.tap.api.v1.SetEmulatorCameraImageRequest
import io.github.noamcohen48.tap.api.v1.SetEmulatorCameraImageResponse
import io.github.noamcohen48.tap.api.v1.ClearEmulatorCameraImageRequest
import io.github.noamcohen48.tap.api.v1.ClearEmulatorCameraImageResponse
import io.github.noamcohen48.tap.api.v1.EmulatorActionRequest
import io.github.noamcohen48.tap.api.v1.EmulatorActionResponse
import io.github.noamcohen48.tap.api.v1.AttachRequest
import io.github.noamcohen48.tap.api.v1.AttachResponse
import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.CommandEvidence
import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.InputOutcome
import io.github.noamcohen48.tap.api.v1.DetachRequest
import io.github.noamcohen48.tap.api.v1.DetachResponse
import io.github.noamcohen48.tap.api.v1.DeviceCall
import io.github.noamcohen48.tap.api.v1.DeviceLogsRequest
import io.github.noamcohen48.tap.api.v1.DeviceLogsResponse
import io.github.noamcohen48.tap.api.v1.DeviceProperties
import io.github.noamcohen48.tap.api.v1.DeviceServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.DumpHeapRequest
import io.github.noamcohen48.tap.api.v1.DumpHeapResponse
import io.github.noamcohen48.tap.api.v1.HeapDumpResult
import io.github.noamcohen48.tap.api.v1.DeviceState
import io.github.noamcohen48.tap.api.v1.DriverLogRequest
import io.github.noamcohen48.tap.api.v1.DriverLogResponse
import io.github.noamcohen48.tap.api.v1.ExecuteRequest
import io.github.noamcohen48.tap.api.v1.ExecuteResponse
import io.github.noamcohen48.tap.api.v1.GetDeviceCapabilitiesRequest
import io.github.noamcohen48.tap.api.v1.GetDeviceCapabilitiesResponse
import io.github.noamcohen48.tap.api.v1.GetForegroundActivityRequest
import io.github.noamcohen48.tap.api.v1.GetForegroundActivityResponse
import io.github.noamcohen48.tap.api.v1.ListAppDeathsRequest
import io.github.noamcohen48.tap.api.v1.ListAppDeathsResponse
import io.github.noamcohen48.tap.api.v1.ListDevicesRequest
import io.github.noamcohen48.tap.api.v1.ListDevicesResponse
import io.github.noamcohen48.tap.api.v1.MatchMode
import io.github.noamcohen48.tap.api.v1.Node
import io.github.noamcohen48.tap.api.v1.UnquarantineRequest
import io.github.noamcohen48.tap.api.v1.UnquarantineResponse
import io.github.noamcohen48.tap.api.v1.VideoTap
import io.github.noamcohen48.tap.api.v1.PullFileRequest
import io.github.noamcohen48.tap.api.v1.PullFileResponse
import io.github.noamcohen48.tap.api.v1.InjectMicrophoneRequest
import io.github.noamcohen48.tap.api.v1.AudioStreamHeader
import io.github.noamcohen48.tap.api.v1.AudioStreamPacket
import io.github.noamcohen48.tap.api.v1.ListenAudioRequest
import io.github.noamcohen48.tap.api.v1.ListenAudioResponse
import io.github.noamcohen48.tap.api.v1.InjectMicrophoneResponse
import io.github.noamcohen48.tap.api.v1.PushFileRequest
import io.github.noamcohen48.tap.api.v1.PushFileResponse
import io.github.noamcohen48.tap.api.v1.ResolveRefRequest
import io.github.noamcohen48.tap.api.v1.ResolveRefResponse
import io.github.noamcohen48.tap.api.v1.ScreenSnapshotRequest
import io.github.noamcohen48.tap.api.v1.ScreenSnapshotResponse
import io.github.noamcohen48.tap.api.v1.ScreenshotRequest
import io.github.noamcohen48.tap.api.v1.ScreenshotResponse
import io.github.noamcohen48.tap.api.v1.SetAccessibilityDisplayRequest
import io.github.noamcohen48.tap.api.v1.SetAccessibilityDisplayResponse
import io.github.noamcohen48.tap.api.v1.SetAnimationsRequest
import io.github.noamcohen48.tap.api.v1.SetAnimationsResponse
import io.github.noamcohen48.tap.api.v1.SetDarkModeRequest
import io.github.noamcohen48.tap.api.v1.SetDarkModeResponse
import io.github.noamcohen48.tap.api.v1.SetDensityRequest
import io.github.noamcohen48.tap.api.v1.SetDensityResponse
import io.github.noamcohen48.tap.api.v1.SetFontScaleRequest
import io.github.noamcohen48.tap.api.v1.SetFontScaleResponse
import io.github.noamcohen48.tap.api.v1.SetLocationRequest
import io.github.noamcohen48.tap.api.v1.SetLocationResponse
import io.github.noamcohen48.tap.api.v1.SetNetworkRequest
import io.github.noamcohen48.tap.api.v1.SetNetworkResponse
import io.github.noamcohen48.tap.api.v1.ConnectWifiRequest
import io.github.noamcohen48.tap.api.v1.ConnectWifiResponse
import io.github.noamcohen48.tap.api.v1.ListWifiNetworksRequest
import io.github.noamcohen48.tap.api.v1.ListWifiNetworksResponse
import io.github.noamcohen48.tap.api.v1.ScanWifiRequest
import io.github.noamcohen48.tap.api.v1.ScanWifiResponse
import io.github.noamcohen48.tap.api.v1.SetShowImeWithHardKeyboardRequest
import io.github.noamcohen48.tap.api.v1.SetShowImeWithHardKeyboardResponse
import io.github.noamcohen48.tap.api.v1.SetStayAwakeRequest
import io.github.noamcohen48.tap.api.v1.SetStayAwakeResponse
import io.github.noamcohen48.tap.api.v1.SetSystemLocalesRequest
import io.github.noamcohen48.tap.api.v1.SetSystemLocalesResponse
import io.github.noamcohen48.tap.api.v1.StartPerformanceCaptureRequest
import io.github.noamcohen48.tap.api.v1.StartPerformanceCaptureResponse
import io.github.noamcohen48.tap.api.v1.StopPerformanceCaptureRequest
import io.github.noamcohen48.tap.api.v1.StopPerformanceCaptureResponse
import io.github.noamcohen48.tap.api.v1.StartSystemTraceRequest
import io.github.noamcohen48.tap.api.v1.StartSystemTraceResponse
import io.github.noamcohen48.tap.api.v1.StopSystemTraceRequest
import io.github.noamcohen48.tap.api.v1.StopSystemTraceResponse
import io.github.noamcohen48.tap.api.v1.SystemTraceResult
import io.github.noamcohen48.tap.api.v1.StartRecordingRequest
import io.github.noamcohen48.tap.api.v1.StartRecordingResponse
import io.github.noamcohen48.tap.api.v1.StopRecordingRequest
import io.github.noamcohen48.tap.api.v1.StopRecordingResponse
import io.github.noamcohen48.tap.api.v1.StopRecordingStreamRequest
import io.github.noamcohen48.tap.api.v1.StopRecordingStreamResponse
import io.github.noamcohen48.tap.api.v1.TextProperty
import io.github.noamcohen48.tap.daemon.cli.restrictToOwner
import io.github.noamcohen48.tap.daemon.core.AppDeaths
import io.github.noamcohen48.tap.daemon.core.AttachedDevice
import io.github.noamcohen48.tap.daemon.core.AudioUpdate
import io.github.noamcohen48.tap.daemon.core.UnknownAttachedDeviceException
import io.github.noamcohen48.tap.daemon.core.DaemonPreconditionException
import io.github.noamcohen48.tap.daemon.core.DeviceEntry
import io.github.noamcohen48.tap.daemon.core.DeviceEvidence
import io.github.noamcohen48.tap.daemon.core.DeviceStatus
import io.github.noamcohen48.tap.daemon.core.TapDaemon
import io.github.noamcohen48.tap.daemon.snapshot.ScreenSnapshots
import io.github.noamcohen48.tap.host.AdbDeviceState
import io.github.noamcohen48.tap.host.CapabilityFacts
import io.github.noamcohen48.tap.host.CommandTransportException
import io.github.noamcohen48.tap.host.MediaClock
import io.github.noamcohen48.tap.host.AudioSettings
import io.github.noamcohen48.tap.host.Mp4Writer
import io.github.noamcohen48.tap.host.DeviceCapabilities
import io.github.noamcohen48.tap.host.EmulatorLifecycle
import io.github.noamcohen48.tap.host.EmulatorControls
import io.github.noamcohen48.tap.host.EmulatorNetworkState
import io.github.noamcohen48.tap.host.EmulatorPosterSlot
import io.github.noamcohen48.tap.host.EmulatorAction
import io.github.noamcohen48.tap.host.DeviceConditions
import io.github.noamcohen48.tap.host.DeviceFiles
import io.github.noamcohen48.tap.host.DeviceWifi
import io.github.noamcohen48.tap.host.DriverClient
import io.github.noamcohen48.tap.host.MicrophoneInput
import io.github.noamcohen48.tap.host.MicrophonePreset
import io.github.noamcohen48.tap.host.ANDROID_PACKAGE_NAME
import io.github.noamcohen48.tap.host.DRIVER_PACKAGE
import io.github.noamcohen48.tap.host.PerformanceOptions
import io.github.noamcohen48.tap.host.PerformanceSampler
import io.github.noamcohen48.tap.host.SystemTraceConfig
import io.github.noamcohen48.tap.host.SystemTraceConfigs
import io.github.noamcohen48.tap.host.canonicalLocales
import io.github.noamcohen48.tap.protocol.CommandValidation
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.ErrorDetail
import io.github.noamcohen48.tap.protocol.OperationRequirements
import io.github.noamcohen48.tap.protocol.Requests
import io.github.noamcohen48.tap.protocol.conjunction
import io.github.noamcohen48.tap.protocol.isMutation
import io.github.noamcohen48.tap.protocol.mayHaveMutated
import io.github.noamcohen48.tap.protocol.selectors
import io.grpc.Context
import io.github.noamcohen48.tap.api.v1.DeviceEventBatch
import io.github.noamcohen48.tap.api.v1.DeviceEventType
import io.github.noamcohen48.tap.api.v1.WatchDeviceEventsRequest
import io.github.noamcohen48.tap.api.v1.WatchDeviceEventsResponse
import io.github.noamcohen48.tap.host.DeviceEventOverflowException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import io.github.noamcohen48.tap.api.v1.Error as CommandError

/** Diagnostic queries left out of the event log: they read the device, they do not test it. */

/** Size of each chunk PullFile streams. */
private const val PULL_CHUNK_BYTES = 256 * 1024

/** `SystemTraceResult.format`: a Perfetto protobuf trace. */
private const val SYSTEM_TRACE_FORMAT = "perfetto-trace"

/** `HeapDumpResult.format`: Android's hprof variant (`hprof-conv` turns it into standard hprof). */
private const val HEAP_DUMP_FORMAT = "android-hprof"
private const val MAX_RECORDING_NAME = 64

/** The capture sources a request may name, as scrcpy calls them; AUTO is resolved to one of the others first. */
private val AUDIO_SOURCES =
    mapOf(
        AudioSource.AUDIO_SOURCE_AUTO to "auto",
        AudioSource.AUDIO_SOURCE_OUTPUT to "output",
        AudioSource.AUDIO_SOURCE_PLAYBACK to "playback",
        AudioSource.AUDIO_SOURCE_MIC to "mic",
    )

private val UNLOGGED_OPS = setOf(Command.OpCase.DEVICE_INFO, Command.OpCase.DUMP_HIERARCHY)

/** Refused before the device looked at its screen, which therefore explains nothing. */
private val REJECTED_UNSEEN =
    setOf(
        ErrorCode.ERR_INVALID_REQUEST,
        ErrorCode.ERR_INVALID_SELECTOR,
        ErrorCode.ERR_UNSUPPORTED,
        ErrorCode.ERR_UNAUTHENTICATED,
        ErrorCode.ERR_SESSION_MISMATCH,
        ErrorCode.ERR_DUPLICATE_OR_STALE,
    )

/**
 * Waits: a death of a watched app while one runs ends it at once (`CANCEL`), as `AUT_CRASHED` /
 * `AUT_ANR` with detail `CANCELLED`. Never a mutation: its outcome rules stay as they are.
 */
internal val WAIT_OPS =
    setOf(
        Command.OpCase.WAIT_VISIBLE,
        Command.OpCase.WAIT_GONE,
        Command.OpCase.WAIT_APP_VISIBLE,
        Command.OpCase.WAIT_SCREEN_STABLE,
        Command.OpCase.WAIT_STATE,
        Command.OpCase.WAIT_REACHABLE,
        Command.OpCase.WAIT_STABLE,
        Command.OpCase.WAIT_COUNT,
        Command.OpCase.WAIT_PERMISSION_PROMPT,
        Command.OpCase.AWAIT_TOAST,
        Command.OpCase.AWAIT_NOTIFICATION,
    )

/** How often a wait ended for a death sends `CANCEL` again until the driver answers. */
private const val CANCEL_RETRY_MS = 50L

/** The longest `ListAppDeathsRequest.settle_ms`. */
private const val MAX_SETTLE_MS = 5_000L

/** The longest `ListAppDeathsRequest.wait_ms`; a client waiting longer asks again. */
private const val MAX_DEATH_WAIT_MS = 600_000L

/**
 * The packages [this] names: `wait_app_visible` / `wait_screen_stable`'s package, and every
 * selector's exact `PROPERTY_PACKAGE_NAME` match at its top level or in its (nested) `all_of`
 * (what an `app(pkg)` scope adds). Not inside `any_of` or a relation: there it does not say the
 * command is about that app.
 */
internal fun Command.packagesNamed(): Set<String> =
    buildSet {
        when (opCase) {
            Command.OpCase.WAIT_APP_VISIBLE -> add(waitAppVisible.packageName)
            Command.OpCase.WAIT_SCREEN_STABLE -> add(waitScreenStable.packageName)
            else -> Unit
        }
        selectors.forEach { selector ->
            selector.node.conjunction.forEach { part ->
                val match = part.match.takeIf { part.kindCase == Node.KindCase.MATCH }
                if (match != null && match.property == TextProperty.PROPERTY_PACKAGE_NAME &&
                    match.mode in setOf(MatchMode.MATCH_EXACT, MatchMode.MATCH_UNSPECIFIED)
                ) {
                    add(match.value)
                }
            }
        }
        remove("")
    }

/** Commands that read the driver's notification listener: the server gives it access first. */
private val NOTIFICATION_OPS =
    setOf(
        Command.OpCase.AWAIT_NOTIFICATION,
        Command.OpCase.LIST_NOTIFICATIONS,
        Command.OpCase.OPEN_NOTIFICATION,
        Command.OpCase.DISMISS_NOTIFICATION,
    )

class DeviceService(
    private val daemon: TapDaemon,
) : DeviceServiceGrpcKt.DeviceServiceCoroutineImplBase() {
    private val emulators = EmulatorLifecycle(daemon.config.adb, daemon.config.journalRoot, daemon.config.stateDir)

    override suspend fun listAvds(request: ListAvdsRequest): ListAvdsResponse =
        reply { ListAvdsResponse.newBuilder().addAllNames(emulators.list()).build() }

    override suspend fun startEmulator(request: StartEmulatorRequest): StartEmulatorResponse =
        reply {
            daemon.emulatorConnection(request.clientConnectionId)
            val launch = emulatorArguments {
                emulators.start(request.avdName, request.consolePort, launchId(request.launchId), request.headless, request.noSnapshot)
            }
            StartEmulatorResponse.newBuilder().setLaunchId(launch.id.toString()).setSerial(launch.serial).build()
        }

    override suspend fun waitEmulatorReady(request: WaitEmulatorReadyRequest): WaitEmulatorReadyResponse =
        reply {
            daemon.emulatorConnection(request.clientConnectionId)
            val serial = emulatorArguments { emulators.waitReady(launchId(request.launchId), request.timeoutMs) }
            WaitEmulatorReadyResponse.newBuilder().setSerial(serial).build()
        }

    override suspend fun stopEmulator(request: StopEmulatorRequest): StopEmulatorResponse =
        reply {
            daemon.emulatorConnection(request.clientConnectionId)
            emulatorArguments { emulators.stop(launchId(request.launchId)) }
            StopEmulatorResponse.getDefaultInstance()
        }

    override suspend fun getEmulatorNetwork(request: GetEmulatorNetworkRequest): GetEmulatorNetworkResponse =
        reply {
            val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId)
            GetEmulatorNetworkResponse.newBuilder().setNetwork(attached.deviceSession.emulator.network().toProto()).build()
        }

    override suspend fun setEmulatorNetworkSpeed(request: SetEmulatorNetworkSpeedRequest): SetEmulatorNetworkSpeedResponse =
        reply {
            emulatorCall(request.clientConnectionId, request.attachedDeviceId, "set_emulator_network_speed") {
                SetEmulatorNetworkSpeedResponse.newBuilder().setNetwork(setSpeed(request.uploadBps, request.downloadBps).toProto()).build()
            }
        }

    override suspend fun setEmulatorNetworkLatency(request: SetEmulatorNetworkLatencyRequest): SetEmulatorNetworkLatencyResponse =
        reply {
            emulatorCall(request.clientConnectionId, request.attachedDeviceId, "set_emulator_network_latency") {
                SetEmulatorNetworkLatencyResponse.newBuilder().setNetwork(setLatency(request.minMs, request.maxMs).toProto()).build()
            }
        }

    override suspend fun setEmulatorCameraImage(request: SetEmulatorCameraImageRequest): SetEmulatorCameraImageResponse =
        reply {
            emulatorCall(request.clientConnectionId, request.attachedDeviceId, "set_emulator_camera_image") {
                setCameraImage(posterSlot(request.slot.name), request.png.toByteArray(), request.defaultBaseline)
                SetEmulatorCameraImageResponse.getDefaultInstance()
            }
        }

    override suspend fun clearEmulatorCameraImage(request: ClearEmulatorCameraImageRequest): ClearEmulatorCameraImageResponse =
        reply {
            emulatorCall(request.clientConnectionId, request.attachedDeviceId, "clear_emulator_camera_image") {
                clearCameraImage(posterSlot(request.slot.name))
                ClearEmulatorCameraImageResponse.getDefaultInstance()
            }
        }

    override suspend fun emulatorAction(request: EmulatorActionRequest): EmulatorActionResponse =
        reply {
            val output = emulatorCall(request.clientConnectionId, request.attachedDeviceId, "emulator_action") {
                action(
                    EmulatorAction.valueOf(request.kind.name.removePrefix("EMULATOR_ACTION_KIND_")),
                    request.sensor,
                    request.axesList,
                    request.capacityPercent.takeIf { request.hasCapacityPercent() },
                    request.acConnected.takeIf { request.hasAcConnected() },
                    request.fingerprintId,
                    request.phoneNumber,
                    request.message,
                    request.postureId,
                )
            }
            EmulatorActionResponse.newBuilder().setOutput(output).build()
        }

    private fun posterSlot(name: String): EmulatorPosterSlot = EmulatorPosterSlot.valueOf(name.removePrefix("EMULATOR_POSTER_SLOT_"))

    private fun launchId(id: String): java.util.UUID =
        java.util.UUID.fromString(id).also { require(it.toString() == id) { "launch_id must be a canonical UUID" } }

    private fun EmulatorNetworkState.toProto(): EmulatorNetwork =
        EmulatorNetwork.newBuilder().setUploadBps(uploadBps).setDownloadBps(downloadBps)
            .setMinLatencyMs(minLatencyMs).setMaxLatencyMs(maxLatencyMs).build()

    private suspend fun <T> emulatorArguments(block: suspend () -> T): T =
        try {
            block()
        } catch (bad: IllegalArgumentException) {
            throw InvalidArgumentException(bad.message ?: "invalid emulator request")
        }

    private suspend fun <T> emulatorCall(
        connection: String,
        device: String,
        operation: String,
        block: suspend EmulatorControls.() -> T,
    ): T {
        val attached = daemon.attachedDevice(device, connection)
        return attached.recorded({ setDevice(DeviceCall.newBuilder().setOperation(operation)) }) {
            emulatorArguments { block(attached.deviceSession.emulator) }
        }
    }

    override suspend fun listDevices(request: ListDevicesRequest) =
        reply {
            ListDevicesResponse.newBuilder().addAllDevices(daemon.devices().map(::deviceEntry)).build()
        }

    override suspend fun unquarantine(request: UnquarantineRequest): UnquarantineResponse =
        reply {
            argument(request.serial.isNotBlank()) { "serial is required" }
            val released = daemon.unquarantine(request.serial)
            UnquarantineResponse
                .newBuilder()
                .apply {
                    if (released != null) {
                        wasQuarantined = true
                        quarantineReason = released.reason
                        addAllCleaned(released.cleaned)
                        addAllRemaining(released.remaining)
                    }
                }.build()
        }

    private suspend fun <T> attachmentReply(
        serial: String,
        block: suspend () -> T,
    ): T = reply { daemon.measureAttachmentStage(serial, "daemon_attach_total", block) }

    override suspend fun attach(request: AttachRequest): AttachResponse =
        attachmentReply(request.serial) {
            argument(request.serial.isNotBlank()) { "serial is required" }
            val attachedDevice =
                daemon.attachDevice(
                    request.clientConnectionId,
                    request.serial,
                    TapDaemon.AttachDeviceOptions(
                        skipDriverInstall = request.hasSkipDriverInstall() && request.skipDriverInstall,
                        defaultTimeoutMs =
                            if (request.hasDefaultTimeoutMs()) {
                                positive(
                                    request.defaultTimeoutMs,
                                    "default_timeout_ms",
                                )
                            } else {
                                Defaults.ACTION_TIMEOUT_MS
                            },
                        leaseTimeoutMs =
                            if (request.hasLeaseTimeoutMs()) {
                                nonNegative(
                                    request.leaseTimeoutMs,
                                    "lease_timeout_ms",
                                )
                            } else {
                                0L
                            },
                        inspectQuarantined = request.hasInspectQuarantined() && request.inspectQuarantined,
                        captureLogs = !request.hasCaptureLogs() || request.captureLogs,
                        evidence = EvidenceRules.DEFAULT.with(request.evidence),
                        learn = !request.hasLearn() || request.learn,
                        driverStart =
                            when (request.driverStart) {
                                io.github.noamcohen48.tap.api.v1.DriverStartPolicy.DRIVER_START_POLICY_UNSPECIFIED,
                                io.github.noamcohen48.tap.api.v1.DriverStartPolicy.DRIVER_START_AUTO,
                                -> io.github.noamcohen48.tap.host.DriverStart.AUTO

                                io.github.noamcohen48.tap.api.v1.DriverStartPolicy.DRIVER_START_COLD -> io.github.noamcohen48.tap.host.DriverStart.COLD

                                else -> throw InvalidArgumentException("unknown driver_start policy")
                            },
                    ),
                )
            // Attachment is registered by now; a failed first command must not leave it behind.
            val info =
                try {
                    daemon.measureAttachmentStage(request.serial, "daemon_attach_initial_info") {
                        attachedDevice.deviceSession.client
                            .execute(Commands.deviceInfo(), timeoutMs = Defaults.ACTION_TIMEOUT_MS)
                            .deviceInfo
                    }
                } catch (error: Exception) {
                    runCatching { daemon.detachDevice(attachedDevice.id, request.clientConnectionId) }
                    throw error
                }
            // Before the client's first command: from here the driver's own log lines are actions.
            attachedDevice.logs?.driverUid = info.driverUid.takeIf { it > 0 }
            AttachResponse
                .newBuilder()
                .setAttachedDeviceId(attachedDevice.id)
                .setSerial(attachedDevice.deviceSession.serial)
                .setGeneration(attachedDevice.deviceSession.generation)
                .setDeviceInfo(info)
                .setDriverReused(attachedDevice.deviceSession.driverReused)
                .addAllLearnedPackages(attachedDevice.learnedPackages())
                .apply { attachedDevice.deviceSession.inspectedQuarantine?.let { quarantineReason = it } }
                .build()
        }

    override suspend fun getDeviceCapabilities(request: GetDeviceCapabilitiesRequest): GetDeviceCapabilitiesResponse =
        reply {
            val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId)
            val client = attached.deviceSession.client
            val api = client.driverContract.androidApiLevel.takeIf { it > 0 }
            // Asked only where it decides something: microphone injection as root on Android 10 to 12.
            val rootShell =
                if (api != null && api in MICROPHONE_INJECTION_ROOT_API until MICROPHONE_INJECTION_API) {
                    try {
                        daemon.config.adb.shellIsRoot(attached.deviceSession.serial)
                    } catch (_: TapHostException) {
                        null
                    }
                } else {
                    null
                }
            val facts =
                CapabilityFacts(
                    apiLevel = api,
                    serial = attached.deviceSession.serial,
                    negotiatedCapabilities = client.enabledCapabilities,
                    scrcpyAvailable = attached.recording.captureAvailable(),
                    scrcpyServerAvailable = attached.recording.serverAvailable(),
                    rootShell = rootShell,
                )
            GetDeviceCapabilitiesResponse.newBuilder().addAllCapabilities(DeviceCapabilities.discover(facts)).build()
        }

    override suspend fun detach(request: DetachRequest): DetachResponse =
        reply {
            val detail = daemon.detachDevice(request.attachedDeviceId, request.clientConnectionId)
            DetachResponse
                .newBuilder()
                .setClean(detail == null)
                .apply { detail?.let { setDetail(it) } }
                .build()
        }

    /**
     * Forwards the client's command unchanged: package ownership is already represented by an
     * ordinary selector predicate, and the result comes back as it was sent, unless it failed
     * because an app the attachment launched died ([AppDeaths]). The shared validation
     * runs first as a pre-flight, so a malformed command is `INVALID_ARGUMENT` before any device
     * work. Cancellation propagates to the pending TAP1 command and requests cooperative cancel.
     */
    /**
     * Live accessibility events (`device_event.proto`). The first response is `ready`, sent once
     * the driver was told to forward the types; batches follow, each what had arrived when the
     * previous one was sent (at most [EVENT_STREAM_BATCH] events).
     */
    override fun watchDeviceEvents(request: WatchDeviceEventsRequest): Flow<WatchDeviceEventsResponse> =
        flow {
            val types = request.typesList.toSet()
            argument(types.isNotEmpty()) { "types must name at least one event type" }
            argument(types.none { it == DeviceEventType.UNRECOGNIZED || it == DeviceEventType.DEVICE_EVENT_TYPE_UNSPECIFIED }) {
                "types must be known event types"
            }
            argument(!request.hasPackageName() || request.packageName.isNotBlank()) { "package_name must not be blank" }
            val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId)
            val subscription =
                attached.deviceSession.client.events
                    .subscribe(types, if (request.hasPackageName()) request.packageName else null)
            try {
                emit(WatchDeviceEventsResponse.newBuilder().setReady(true).build())
                while (true) {
                    val received = subscription.events.receiveCatching()
                    val first =
                        received.getOrNull() ?: run {
                            val cause = received.exceptionOrNull() ?: return@flow
                            // A transport loss reads as the session's own SESSION_UNUSABLE.
                            if (cause !is DeviceEventOverflowException) attached.deviceSession.checkUsable()
                            throw cause
                        }
                    val batch = DeviceEventBatch.newBuilder().addEvents(first)
                    while (batch.eventsCount < EVENT_STREAM_BATCH) {
                        batch.addEvents(subscription.events.tryReceive().getOrNull() ?: break)
                    }
                    emit(WatchDeviceEventsResponse.newBuilder().setBatch(batch).build())
                }
            } finally {
                subscription.close()
            }
        }.catch { error ->
            throw if (error is CancellationException) error else error.toStatus()
        }

    override suspend fun execute(request: ExecuteRequest): ExecuteResponse =
        reply {
            val attachedDevice = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId)
            val command = request.command
            CommandValidation.validate(command)
            val timeoutMs =
                if (command.hasTimeoutMs()) positive(command.timeoutMs, "command.timeout_ms") else attachedDevice.defaultTimeoutMs
            // Before it is typed: an app that logs what it was given must not leak it through the log.
            command.sensitiveText()?.let {
                try {
                    attachedDevice.eventRedactor.literal(it)
                } catch (full: InvalidRedactionException) {
                    throw DaemonPreconditionException(full.message.orEmpty())
                }
            }
            val evidence = CommandEvidence.newBuilder()
                .setClockId(MediaClock.id)
                .setAttachedDeviceId(attachedDevice.id)
                .setSessionGeneration(attachedDevice.deviceSession.generation)
                .setInputOutcome(if (command.isMutation) InputOutcome.INPUT_OUTCOME_UNKNOWN else InputOutcome.INPUT_OUTCOME_NOT_APPLICABLE)
            val keepEvent = command.opCase !in UNLOGGED_OPS
            val rules = attachedDevice.evidenceRules.with(request.evidence)
            // As soon as the command failed: explaining the failure may wait for the crash log.
            val onFailure: suspend (CommandResult) -> Unit = { result ->
                if (result.hasError() && rules.onFailure && keepEvent && command.opCase != Command.OpCase.SNAPSHOT &&
                    result.error.code !in REJECTED_UNSEEN
                ) {
                    attachedDevice.evidence
                        ?.capture(
                            attachedDevice,
                            EvidenceMoment.EVIDENCE_MOMENT_AFTER_FAILURE,
                            rules,
                            evidence.requestId.takeIf { it > 0 },
                            STEP.get(),
                        )?.let(evidence::setAfterEvidenceId)
                }
            }
            var taps = emptyList<VideoTap>()
            suspend fun observe(contacts: List<VideoTap>) {
                taps = contacts
                attachedDevice.recording.noteTaps(contacts)
            }
            val result =
                attachedDevice.recorded(
                    { setCommand(command.forLog()) },
                    { it.takeIf { it.hasError() }?.error },
                    evidence = evidence,
                    keepEvent = keepEvent,
                    rules = rules,
                    videoTaps = { taps },
                    targetOf = { if (it.hasInputTarget()) it.inputTarget else null },
                    resultOf = { it.readInWords(command, attachedDevice.eventRedactor::redact) },
                ) {
                    if (keepEvent) {
                        if (command.opCase in NOTIFICATION_OPS) attachedDevice.deviceSession.conditions.allowNotificationListener()
                        attachedDevice.appDeaths.watchNamed(command.packagesNamed())
                    }
                    val sentAt = System.currentTimeMillis()
                    val pending =
                        try {
                            attachedDevice.deviceSession.client.submit(Requests.of(command), timeoutMs)
                        } catch (loss: CommandTransportException) {
                            return@recorded transportResult(loss, command, evidence).also { onFailure(it) }
                        }
                    evidence.requestId = pending.requestId
                    if (keepEvent) {
                        // Driver log lines identify the command by its request ID.
                        STEP.get()?.let { step -> attachedDevice.logs?.commandStep(pending.requestId, step, sentAt) }
                        // A death first: an app that crashed was installed.
                        explainMissingApp(
                            command,
                            watchingDeaths(attachedDevice.appDeaths, pending, command, evidence, onFailure, ::observe),
                            attachedDevice.deviceSession::isInstalled,
                        )
                    } else {
                        resultOf(pending, command, evidence, onFailure, ::observe)
                    }
                }
            ExecuteResponse.newBuilder().setResult(result.toBuilder().setEvidence(evidence)).build()
        }

    /**
     * Runs [command] and explains its failure by a watched app's death ([AppDeaths]). A wait is
     * also ended early when such a death arrives while it runs: the daemon sends `CANCEL` (again
     * every [CANCEL_RETRY_MS] until the driver answers) and the `CANCELLED` becomes the death.
     */
    private suspend fun watchingDeaths(
        deaths: AppDeaths,
        pending: DriverClient.PendingCommand,
        command: Command,
        evidence: CommandEvidence.Builder,
        onFailure: suspend (CommandResult) -> Unit,
        observe: suspend (List<VideoTap>) -> Unit,
    ): CommandResult {
        if (command.isMutation) {
            val result =
                try {
                    resultOf(pending, command, evidence, onFailure, observe)
                } finally {
                    deaths.inputSent()
                }
            return deaths.explain(result)
        }
        if (command.opCase !in WAIT_OPS || !deaths.watching) return deaths.explain(resultOf(pending, command, evidence, onFailure, observe))
        val from = deaths.lastSequence
        val endedFor =
            java.util.concurrent.atomic
                .AtomicReference<Long?>(null)
        val result =
            coroutineScope {
                val watcher =
                    launch {
                        endedFor.set(deaths.awaitDeathAfter(from))
                        while (!pending.isDone) {
                            pending.cancel()
                            delay(CANCEL_RETRY_MS)
                        }
                    }
                try {
                    resultOf(pending, command, evidence, onFailure, observe)
                } finally {
                    watcher.cancel()
                }
            }
        return deaths.explain(result, endedFor.get())
    }

    /**
     * Awaits a submitted command and returns the driver's result as it arrived. Transport loss
     * is reported as an error result (with the transmission state as its detail and the request
     * identity the daemon issued), not thrown, so the client sees `INDETERMINATE` /
     * `TRANSPORT_LOST` through the normal result path. Caller cancellation propagates as
     * cancellation: it is never mapped to a transport-loss result.
     */
    private suspend fun resultOf(
        pending: DriverClient.PendingCommand,
        command: Command,
        evidence: CommandEvidence.Builder,
        onFailure: suspend (CommandResult) -> Unit,
        observe: suspend (List<VideoTap>) -> Unit,
    ): CommandResult =
        try {
            val response = pending.await()
            if (response.tapContactsCount > 0) {
                val received = MediaClock.nowNs()
                observe(response.tapContactsList.map { contact ->
                    VideoTap.newBuilder().setXFraction(contact.xFraction).setYFraction(contact.yFraction)
                        .setDisplayWidth(contact.displayWidth).setDisplayHeight(contact.displayHeight)
                        .setMonotonicNs(received - contact.ageNs).build()
                })
            }
            response.result.also { result ->
                evidence.inputOutcome = inputOutcome(command, result)
            }
        } catch (loss: CommandTransportException) {
            transportResult(loss, command, evidence)
        }.also { onFailure(it) }

    private fun transportResult(
        loss: CommandTransportException,
        command: Command,
        evidence: CommandEvidence.Builder,
    ): CommandResult {
        if (loss.requestId > 0) evidence.requestId = loss.requestId
        if (command.isMutation && !loss.code.mayHaveMutated) {
            evidence.inputOutcome = InputOutcome.INPUT_OUTCOME_NOT_SENT
        }
        return CommandResult
            .newBuilder()
            .setRequestId(loss.requestId)
            .setSessionGeneration(loss.sessionGeneration)
            .setError(
                CommandError
                    .newBuilder()
                    .setCode(loss.code)
                    .setDetail(loss.transmissionState.name)
                    .apply { loss.message?.let { message = it } },
            ).build()
    }

    override suspend fun screenshot(request: ScreenshotRequest): ScreenshotResponse =
        reply {
            val attachedDevice = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId)
            val timeout = if (request.hasTimeoutMs()) positive(request.timeoutMs, "timeout_ms") else Defaults.LIFECYCLE_TIMEOUT_MS
            argument(!request.hasElement() || !request.includeSnapshot) { "element and include_snapshot are mutually exclusive" }
            argument(request.format != ImageFormat.UNRECOGNIZED) { "unknown image format ${request.formatValue}" }
            val shot = attachedDevice.deviceSession.client.screenshot(
                timeout, request.element.takeIf { request.hasElement() }, request.includeSnapshot, request.format,
            )
            val frame = shot.info.geometry
            val snapshot =
                if (request.includeSnapshot) {
                    if (!shot.info.hasGeometry() || shot.info.hierarchyXml.isEmpty()) {
                        throw DaemonPreconditionException("Invalid screenshot frame: paired hierarchy metadata is missing")
                    }
                    val screen = withContext(Dispatchers.Default) { ScreenSnapshots.screen(shot.info.hierarchyXml) }
                    if (screen.displayWidth != frame.displayWidth || screen.displayHeight != frame.displayHeight ||
                        screen.rotation != frame.rotation
                    ) {
                        throw DaemonPreconditionException(
                            "Invalid screenshot frame: hierarchy and image geometry disagree",
                        )
                    }
                    attachedDevice.screen.record(screen)
                } else {
                    null
                }
            ScreenshotResponse
                .newBuilder()
                .setImage(ByteString.copyFrom(shot.image))
                .setFormat(shot.format)
                .setSha256(shot.info.sha256)
                .apply {
                    if (shot.info.hasWidth()) width = shot.info.width
                    if (shot.info.hasHeight()) height = shot.info.height
                    if (shot.info.hasGeometry()) geometry = frame
                    snapshot?.let(::setSnapshot)
                }.build()
        }

    /**
     * Runs the diagnostic hierarchy dump and turns it into ref-addressed nodes with synthesised
     * selectors, aligned with the device's previous snapshot. Nothing on the action path reads
     * it: a ref only names a selector, which the driver resolves afresh (`.docs/agent-surface.md`).
     */
    override suspend fun screenSnapshot(request: ScreenSnapshotRequest): ScreenSnapshotResponse =
        reply {
            val attachedDevice = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId)
            val timeoutMs = if (request.hasTimeoutMs()) positive(request.timeoutMs, "timeout_ms") else attachedDevice.defaultTimeoutMs
            val xml =
                attachedDevice.deviceSession.client
                    .execute(Commands.dumpHierarchy().toBuilder().setResponsiveUi(request.responsiveUi).build(), timeoutMs)
                    .text
            val screen = withContext(Dispatchers.Default) { ScreenSnapshots.screen(xml, request.selectorCandidates) }
            if (request.peek) attachedDevice.screen.peek(screen) else attachedDevice.screen.record(screen)
        }

    override suspend fun resolveRef(request: ResolveRefRequest): ResolveRefResponse =
        reply {
            argument(request.ref.removePrefix("@").isNotBlank()) { "ref is required" }
            daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId).screen.resolve(request.ref)
        }

    override suspend fun startPerformanceCapture(request: StartPerformanceCaptureRequest): StartPerformanceCaptureResponse =
        reply {
            val options = performanceOptions(request)
            val pkg = request.packageName
            argument(ANDROID_PACKAGE_NAME.matches(pkg)) { "package_name must be an Android package name" }
            argument(pkg != DRIVER_PACKAGE && !pkg.startsWith("$DRIVER_PACKAGE.")) { "package_name must not be Tap's driver" }
            val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId)
            val client = attached.deviceSession.client
            val sampler =
                PerformanceSampler(
                    adb = daemon.config.adb,
                    serial = attached.deviceSession.serial,
                    packageName = pkg,
                    options = options,
                    deviceClock = { deviceMonotonicNs(client) },
                    log = daemon.config.log,
                )
            val started = attached.performance.start(sampler)
            StartPerformanceCaptureResponse
                .newBuilder()
                .setClockId(MediaClock.id)
                .setStartedMonotonicNs(started)
                .build()
        }

    override suspend fun stopPerformanceCapture(request: StopPerformanceCaptureRequest): StopPerformanceCaptureResponse =
        reply {
            val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId, requireDriver = false)
            StopPerformanceCaptureResponse.newBuilder().setCapture(attached.performance.stop()).build()
        }

    override suspend fun startSystemTrace(request: StartSystemTraceRequest): StartSystemTraceResponse =
        reply {
            val config =
                when (request.configCase) {
                    StartSystemTraceRequest.ConfigCase.BUILT_IN -> {
                        val builtIn = request.builtIn
                        SystemTraceConfig.BuiltIn(
                            appPackages = builtIn.appPackagesList,
                            atraceCategories = builtIn.atraceCategoriesList,
                            bufferSizeKb = builtIn.bufferSizeKb.takeIf { it != 0 } ?: SystemTraceConfigs.DEFAULT_BUFFER_KB,
                            maxSeconds = builtIn.maxSeconds.takeIf { it != 0 } ?: SystemTraceConfigs.DEFAULT_MAX_SECONDS,
                            nativeHeapPackages = builtIn.nativeHeapPackagesList,
                            nativeHeapSamplingBytes =
                                builtIn.nativeHeapSamplingBytes.takeIf { it != 0 } ?: SystemTraceConfigs.DEFAULT_HEAP_SAMPLING_BYTES,
                            javaHeapPackages = builtIn.javaHeapPackagesList,
                        ).also { built ->
                            // Checked here so a bad value is INVALID_ARGUMENT before anything runs.
                            try {
                                SystemTraceConfigs.builtIn(built, SystemTraceConfigs.MIN_API)
                            } catch (invalid: IllegalArgumentException) {
                                throw InvalidArgumentException(invalid.message ?: "invalid built_in config")
                            }
                        }
                    }

                    StartSystemTraceRequest.ConfigCase.CONFIG_TEXT -> {
                        try {
                            SystemTraceConfig.Text(SystemTraceConfigs.checkText(request.configText))
                        } catch (invalid: IllegalArgumentException) {
                            throw InvalidArgumentException(invalid.message ?: "invalid config_text")
                        }
                    }

                    else -> {
                        throw InvalidArgumentException("built_in or config_text is required")
                    }
                }
            val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId)
            val client = attached.deviceSession.client
            val trace =
                attached.systemTrace.start {
                    attached.deviceSession.startSystemTrace(config, { deviceMonotonicNs(client) }, daemon.config.log)
                }
            StartSystemTraceResponse
                .newBuilder()
                .setClockId(MediaClock.id)
                .setStartedMonotonicNs(trace.startedNs)
                .setConfigText(trace.configText)
                .build()
        }

    /**
     * Copies the trace into an owner-only file under the state dir, then streams it in
     * [PULL_CHUNK_BYTES] chunks and the result. Failures before the first chunk are statuses.
     */
    override fun stopSystemTrace(request: StopSystemTraceRequest): Flow<StopSystemTraceResponse> =
        flow {
            val target = reply { withContext(Dispatchers.IO) { uploadFile("trace") } }
            try {
                val (attached, file) =
                    reply {
                        val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId, requireDriver = false)
                        attached to attached.systemTrace.stop(target)
                    }
                val digest = MessageDigest.getInstance("SHA-256")
                var size = 0L
                val buffer = ByteArray(PULL_CHUNK_BYTES)
                withContext(Dispatchers.IO) { Files.newInputStream(target) }.use { input ->
                    while (true) {
                        val read = withContext(Dispatchers.IO) { input.read(buffer) }
                        if (read < 0) break
                        if (read == 0) continue
                        digest.update(buffer, 0, read)
                        size += read
                        emit(StopSystemTraceResponse.newBuilder().setChunk(ByteString.copyFrom(buffer, 0, read)).build())
                    }
                }
                val result =
                    SystemTraceResult
                        .newBuilder()
                        .setClockId(MediaClock.id)
                        .setAttachedDeviceId(attached.id)
                        .setStartedMonotonicNs(file.startedNs)
                        .setFinishedMonotonicNs(file.finishedNs)
                        .setSizeBytes(size)
                        .setSha256(digest.digest().joinToString("") { "%02x".format(it) })
                        .setFormat(SYSTEM_TRACE_FORMAT)
                        .setPerfettoOutput(file.perfettoOutput)
                        .setEndedBeforeStop(file.endedBeforeStop)
                        .apply { file.deviceClock?.let { deviceClock = it } }
                        .build()
                emit(StopSystemTraceResponse.newBuilder().setResult(result).build())
            } finally {
                withContext(Dispatchers.IO) { Files.deleteIfExists(target) }
            }
        }

    /**
     * Dumps the app's Java heap into an owner-only file under the state dir, then streams it like
     * [stopSystemTrace]. Failures before the first chunk are statuses.
     */
    override fun dumpHeap(request: DumpHeapRequest): Flow<DumpHeapResponse> =
        flow {
            val target = reply { withContext(Dispatchers.IO) { uploadFile("heap") } }
            try {
                val (attached, file) =
                    reply {
                        val pkg = request.packageName
                        argument(ANDROID_PACKAGE_NAME.matches(pkg)) { "package_name must be an Android package name" }
                        argument(pkg != DRIVER_PACKAGE && !pkg.startsWith("$DRIVER_PACKAGE.")) { "package_name must not be Tap's driver" }
                        val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId, requireDriver = false)
                        attached to attached.deviceSession.dumpHeap(pkg, request.collectGarbage, target)
                    }
                val digest = MessageDigest.getInstance("SHA-256")
                var size = 0L
                val buffer = ByteArray(PULL_CHUNK_BYTES)
                withContext(Dispatchers.IO) { Files.newInputStream(target) }.use { input ->
                    while (true) {
                        val read = withContext(Dispatchers.IO) { input.read(buffer) }
                        if (read < 0) break
                        if (read == 0) continue
                        digest.update(buffer, 0, read)
                        size += read
                        emit(DumpHeapResponse.newBuilder().setChunk(ByteString.copyFrom(buffer, 0, read)).build())
                    }
                }
                val result =
                    HeapDumpResult
                        .newBuilder()
                        .setClockId(MediaClock.id)
                        .setAttachedDeviceId(attached.id)
                        .setPackageName(request.packageName)
                        .setPid(file.pid)
                        .setStartedMonotonicNs(file.startedNs)
                        .setFinishedMonotonicNs(file.finishedNs)
                        .setSizeBytes(size)
                        .setSha256(digest.digest().joinToString("") { "%02x".format(it) })
                        .setFormat(HEAP_DUMP_FORMAT)
                        .build()
                emit(DumpHeapResponse.newBuilder().setResult(result).build())
            } finally {
                withContext(Dispatchers.IO) { Files.deleteIfExists(target) }
            }
        }

    override suspend fun startAppProfile(request: StartAppProfileRequest): StartAppProfileResponse =
        reply {
            val pkg = request.packageName
            argument(ANDROID_PACKAGE_NAME.matches(pkg)) { "package_name must be an Android package name" }
            argument(pkg != DRIVER_PACKAGE && !pkg.startsWith("$DRIVER_PACKAGE.")) { "package_name must not be Tap's driver" }
            val config =
                when (request.profilerCase) {
                    StartAppProfileRequest.ProfilerCase.CPU_SAMPLING -> {
                        val cpu = request.cpuSampling
                        AppProfileConfig.CpuSampling(
                            frequencyHz = cpu.frequencyHz.takeIf { it != 0 } ?: AppProfiles.DEFAULT_FREQUENCY_HZ,
                            event = cpu.event.ifEmpty { AppProfiles.DEFAULT_EVENT },
                            callGraph =
                                when (cpu.callGraph) {
                                    CpuSamplingConfig.CallGraph.CALL_GRAPH_UNSPECIFIED, CpuSamplingConfig.CallGraph.CALL_GRAPH_DWARF -> {
                                        AppProfileConfig.CallGraph.DWARF
                                    }

                                    CpuSamplingConfig.CallGraph.CALL_GRAPH_FRAME_POINTER -> {
                                        AppProfileConfig.CallGraph.FRAME_POINTER
                                    }

                                    CpuSamplingConfig.CallGraph.CALL_GRAPH_NONE -> {
                                        AppProfileConfig.CallGraph.NONE
                                    }

                                    else -> {
                                        throw InvalidArgumentException("call_graph ${cpu.callGraphValue} is not a call graph")
                                    }
                                },
                            maxSeconds = cpu.maxSeconds.takeIf { it != 0 } ?: AppProfiles.DEFAULT_MAX_SECONDS,
                        )
                    }

                    StartAppProfileRequest.ProfilerCase.METHOD_TRACE -> {
                        AppProfileConfig.MethodTrace(
                            samplingIntervalUs = request.methodTrace.samplingIntervalUs.takeIf { it != 0 } ?: AppProfiles.DEFAULT_SAMPLING_INTERVAL_US,
                            everyCall = request.methodTrace.everyCall,
                        )
                    }

                    else -> {
                        throw InvalidArgumentException("cpu_sampling or method_trace is required")
                    }
                }
            try {
                AppProfiles.check(config)
            } catch (invalid: IllegalArgumentException) {
                throw InvalidArgumentException(invalid.message ?: "invalid profiler config")
            }
            val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId, requireDriver = false)
            val profile = attached.appProfile.start { attached.deviceSession.startAppProfile(pkg, config, daemon.config.log) }
            StartAppProfileResponse
                .newBuilder()
                .setClockId(MediaClock.id)
                .setStartedMonotonicNs(profile.startedNs)
                .setPid(profile.pid)
                .build()
        }

    /** Ends the profile, then streams its file like [stopSystemTrace]. Failures before the first chunk are statuses. */
    override fun stopAppProfile(request: StopAppProfileRequest): Flow<StopAppProfileResponse> =
        flow {
            val target = reply { withContext(Dispatchers.IO) { uploadFile("profile") } }
            try {
                val (attached, stopped) =
                    reply {
                        val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId, requireDriver = false)
                        attached to attached.appProfile.stop(target)
                    }
                val (profile, file) = stopped
                val digest = MessageDigest.getInstance("SHA-256")
                var size = 0L
                val buffer = ByteArray(PULL_CHUNK_BYTES)
                withContext(Dispatchers.IO) { Files.newInputStream(target) }.use { input ->
                    while (true) {
                        val read = withContext(Dispatchers.IO) { input.read(buffer) }
                        if (read < 0) break
                        if (read == 0) continue
                        digest.update(buffer, 0, read)
                        size += read
                        emit(StopAppProfileResponse.newBuilder().setChunk(ByteString.copyFrom(buffer, 0, read)).build())
                    }
                }
                val result =
                    AppProfileResult
                        .newBuilder()
                        .setClockId(MediaClock.id)
                        .setAttachedDeviceId(attached.id)
                        .setPackageName(profile.packageName)
                        .setStartedMonotonicNs(file.startedNs)
                        .setFinishedMonotonicNs(file.finishedNs)
                        .setSizeBytes(size)
                        .setSha256(digest.digest().joinToString("") { "%02x".format(it) })
                        .setFormat(file.format)
                        .setProfilerOutput(file.profilerOutput)
                        .setEndedBeforeStop(file.endedBeforeStop)
                        .build()
                emit(StopAppProfileResponse.newBuilder().setResult(result).build())
            } finally {
                withContext(Dispatchers.IO) { Files.deleteIfExists(target) }
            }
        }

    private fun performanceOptions(request: StartPerformanceCaptureRequest): PerformanceOptions {
        val frameInterval = request.frameIntervalMs.takeIf { it != 0 }?.toLong() ?: PerformanceOptions.DEFAULT_FRAME_INTERVAL_MS
        argument(frameInterval in PerformanceOptions.MIN_FRAME_INTERVAL_MS..PerformanceOptions.MAX_FRAME_INTERVAL_MS) {
            "frame_interval_ms must be 0 (default ${PerformanceOptions.DEFAULT_FRAME_INTERVAL_MS}) or " +
                "${PerformanceOptions.MIN_FRAME_INTERVAL_MS}..${PerformanceOptions.MAX_FRAME_INTERVAL_MS}"
        }
        val memory = request.memoryIntervalMs.toLong()
        argument(memory == 0L || memory in PerformanceOptions.MIN_MEMORY_INTERVAL_MS..PerformanceOptions.MAX_SAMPLE_INTERVAL_MS) {
            "memory_interval_ms must be 0 (off) or ${PerformanceOptions.MIN_MEMORY_INTERVAL_MS}..${PerformanceOptions.MAX_SAMPLE_INTERVAL_MS}"
        }
        val process = request.processIntervalMs.toLong()
        argument(process == 0L || process in PerformanceOptions.MIN_PROCESS_INTERVAL_MS..PerformanceOptions.MAX_SAMPLE_INTERVAL_MS) {
            "process_interval_ms must be 0 (off) or ${PerformanceOptions.MIN_PROCESS_INTERVAL_MS}..${PerformanceOptions.MAX_SAMPLE_INTERVAL_MS}"
        }
        val maxSeconds = request.maxSeconds.takeIf { it != 0 } ?: PerformanceOptions.DEFAULT_MAX_SECONDS
        argument(maxSeconds in 1..PerformanceOptions.MAX_SECONDS) {
            "max_seconds must be 0 (default ${PerformanceOptions.DEFAULT_MAX_SECONDS}) or 1..${PerformanceOptions.MAX_SECONDS}"
        }
        argument(request.frames || memory > 0 || process > 0) { "frames, memory_interval_ms or process_interval_ms must be set" }
        return PerformanceOptions(
            frames = request.frames,
            frameIntervalMs = frameInterval,
            memoryIntervalMs = memory,
            processIntervalMs = process,
            maxSeconds = maxSeconds,
        )
    }

    override suspend fun startRecording(request: StartRecordingRequest): StartRecordingResponse =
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

    /**
     * Live audio from the daemon's shared capture of the device and source ([SharedAudio]):
     * the header, then packets until the time asked for passed, the client cancels, the capture
     * fails or the device is detached. The listener is lossy: it never holds back the capture, a
     * recording or another listener; what it was too slow for is counted in the next packet's
     * `dropped_before`. PCM is decoded here, per listener: the capture itself stays Opus.
     */
    override fun listenAudio(request: ListenAudioRequest): Flow<ListenAudioResponse> =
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

    /** The whole recording in one reply, up to [ScrcpyRecorder.UNARY_MAX_BYTES]. */
    override suspend fun stopRecording(request: StopRecordingRequest): StopRecordingResponse =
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

    override fun stopRecordingStream(request: StopRecordingStreamRequest): Flow<StopRecordingStreamResponse> =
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

    override suspend fun driverLog(request: DriverLogRequest): DriverLogResponse =
        reply {
            DriverLogResponse
                .newBuilder()
                .addAllLines(daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId).driverLog.snapshot())
                .build()
        }

    /** The attachment's record of crashes and ANRs ([AppDeaths]); readable without a usable driver. */
    override suspend fun listAppDeaths(request: ListAppDeathsRequest): ListAppDeathsResponse =
        reply {
            argument(request.afterSequence >= 0) { "after_sequence must not be negative" }
            argument(request.settleMs in 0..MAX_SETTLE_MS) { "settle_ms must be 0 to $MAX_SETTLE_MS" }
            argument(request.waitMs in 0..MAX_DEATH_WAIT_MS) { "wait_ms must be 0 to $MAX_DEATH_WAIT_MS" }
            val attachedDevice =
                daemon.attachedDevice(
                    request.attachedDeviceId,
                    request.clientConnectionId,
                    requireDriver = false,
                    inUse =
                        request.waitMs == 0L,
                )
            val deaths = attachedDevice.appDeaths
            deaths.settle(request.settleMs)
            if (request.waitMs > 0 && !deaths.awaitRecordAfter(request.afterSequence, request.waitMs)) {
                // The attachment ended while waiting: answer as for any device no longer attached.
                daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId, requireDriver = false, inUse = false)
            }
            // A sequence-only call still catches up first, so its sequence counts what is logged.
            val listed =
                deaths.list(
                    if (request.sequenceOnly) Long.MAX_VALUE else request.afterSequence,
                    request.packageName.takeIf {
                        request.hasPackageName()
                    },
                )
            ListAppDeathsResponse
                .newBuilder()
                .addAllDeaths(listed.deaths)
                .setLastSequence(listed.lastSequence)
                .build()
        }

    override suspend fun acknowledgeAppDeaths(request: AcknowledgeAppDeathsRequest): AcknowledgeAppDeathsResponse =
        reply {
            val attachedDevice = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId, requireDriver = false)
            attachedDevice.appDeaths.acknowledge(request.sequencesList)
            AcknowledgeAppDeathsResponse.getDefaultInstance()
        }

    override suspend fun deviceLogs(request: DeviceLogsRequest): DeviceLogsResponse =
        reply {
            val attachedDevice = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId)
            val remainingMs = Context.current().deadline?.timeRemaining(TimeUnit.MILLISECONDS)
            val evidence =
                DeviceEvidence.collect(
                    daemon.config.adb,
                    attachedDevice.deviceSession.serial,
                    attachedDevice.attachedAtEpochSeconds,
                    DeviceEvidence.partTimeoutMs(remainingMs),
                    attachedDevice.logs,
                )
            DeviceLogsResponse
                .newBuilder()
                .setLogcat(evidence.logcat)
                .setLogcatTruncated(evidence.logcatTruncated)
                .setCrashes(evidence.crashes)
                .setActivities(evidence.activities)
                .setWindows(evidence.windows)
                .build()
        }

    override suspend fun setAnimations(request: SetAnimationsRequest): SetAnimationsResponse =
        reply {
            condition(request.clientConnectionId, request.attachedDeviceId, "set_animations", { enabled = request.enabled }) {
                it.setAnimations(request.enabled)
            }
            SetAnimationsResponse.getDefaultInstance()
        }

    override suspend fun setDarkMode(request: SetDarkModeRequest): SetDarkModeResponse =
        reply {
            condition(request.clientConnectionId, request.attachedDeviceId, "set_dark_mode", { enabled = request.enabled }) {
                it.setDarkMode(request.enabled)
            }
            SetDarkModeResponse.getDefaultInstance()
        }

    override suspend fun setFontScale(request: SetFontScaleRequest): SetFontScaleResponse =
        reply {
            val scale = request.scale
            argument(scale.isFinite() && scale in DeviceConditions.MIN_FONT_SCALE..DeviceConditions.MAX_FONT_SCALE) {
                "scale must be ${DeviceConditions.MIN_FONT_SCALE} to ${DeviceConditions.MAX_FONT_SCALE}, not $scale"
            }
            condition(request.clientConnectionId, request.attachedDeviceId, "set_font_scale", { fontScale = scale }) {
                it.setFontScale(scale)
            }
            SetFontScaleResponse.getDefaultInstance()
        }

    override suspend fun setDensity(request: SetDensityRequest): SetDensityResponse =
        reply {
            val dpi = if (request.hasDpi()) request.dpi else null
            argument(dpi == null || dpi in DeviceConditions.MIN_DENSITY..DeviceConditions.MAX_DENSITY) {
                "dpi must be ${DeviceConditions.MIN_DENSITY} to ${DeviceConditions.MAX_DENSITY}, not $dpi"
            }
            condition(request.clientConnectionId, request.attachedDeviceId, "set_density", { dpi?.let { densityDpi = it } }) {
                it.setDensity(dpi)
            }
            SetDensityResponse.getDefaultInstance()
        }

    override suspend fun setNetwork(request: SetNetworkRequest): SetNetworkResponse =
        reply {
            val airplane = if (request.hasAirplaneMode()) request.airplaneMode else null
            val wifi = if (request.hasWifi()) request.wifi else null
            val data = if (request.hasMobileData()) request.mobileData else null
            argument(airplane != null || wifi != null || data != null) { "set at least one of airplane_mode, wifi or mobile_data" }
            val logged: DeviceCall.Builder.() -> Unit = {
                airplane?.let { airplaneMode = it }
                wifi?.let { this.wifi = it }
                data?.let { mobileData = it }
            }
            condition(request.clientConnectionId, request.attachedDeviceId, "set_network", logged) {
                it.setNetwork(airplane, wifi, data)
            }
            SetNetworkResponse.getDefaultInstance()
        }

    override suspend fun setSystemLocales(request: SetSystemLocalesRequest): SetSystemLocalesResponse =
        reply {
            argument(request.localesCount > 0) { "set at least one locale" }
            val locales =
                try {
                    canonicalLocales(request.localesList)
                } catch (bad: IllegalArgumentException) {
                    throw InvalidArgumentException(bad.message ?: "invalid locales")
                }
            condition(request.clientConnectionId, request.attachedDeviceId, "set_system_locales", { addAllLocales(request.localesList) }) {
                it.setSystemLocales(locales)
            }
            SetSystemLocalesResponse.getDefaultInstance()
        }

    override suspend fun listWifiNetworks(request: ListWifiNetworksRequest): ListWifiNetworksResponse =
        reply {
            val networks = wifi(request.clientConnectionId, request.attachedDeviceId, "list_wifi_networks") {
                it.listNetworks(request.saved)
            }
            ListWifiNetworksResponse.newBuilder().setNetworks(networks).build()
        }

    override suspend fun scanWifi(request: ScanWifiRequest): ScanWifiResponse =
        reply {
            val timeout = if (request.hasWaitTimeoutMs()) request.waitTimeoutMs else null
            val networks = wifi(request.clientConnectionId, request.attachedDeviceId, "scan_wifi") { it.scan(timeout) }
            ScanWifiResponse.newBuilder().apply { networks?.let(::setNetworks) }.build()
        }

    override suspend fun connectWifi(request: ConnectWifiRequest): ConnectWifiResponse =
        reply {
            wifi(request.clientConnectionId, request.attachedDeviceId, "connect_wifi") {
                it.connect(
                    request.ssid,
                    if (request.hasSecurity()) request.security else null,
                    if (request.hasPassword()) request.password else null,
                    request.verificationTimeoutMs,
                )
            }
            ConnectWifiResponse.getDefaultInstance()
        }

    override suspend fun setLocation(request: SetLocationRequest): SetLocationResponse =
        reply {
            val accuracy = if (request.hasAccuracyM()) request.accuracyM else null
            val altitude = if (request.hasAltitudeM()) request.altitudeM else null
            argument(request.latitude in -90.0..90.0) { "latitude must be -90 to 90, not ${request.latitude}" }
            argument(request.longitude in -180.0..180.0) { "longitude must be -180 to 180, not ${request.longitude}" }
            argument(
                accuracy == null || (accuracy.isFinite() && accuracy > 0f),
            ) { "accuracy_m must be a positive number of meters, not $accuracy" }
            argument(altitude == null || altitude.isFinite()) { "altitude_m must be finite, not $altitude" }
            val logged: DeviceCall.Builder.() -> Unit = {
                latitude = request.latitude
                longitude = request.longitude
                accuracy?.let { accuracyM = it }
                altitude?.let { altitudeM = it }
            }
            condition(request.clientConnectionId, request.attachedDeviceId, "set_location", logged) {
                it.setLocation(request.latitude, request.longitude, accuracy, altitude)
            }
            SetLocationResponse.getDefaultInstance()
        }

    override suspend fun setStayAwake(request: SetStayAwakeRequest): SetStayAwakeResponse =
        reply {
            condition(request.clientConnectionId, request.attachedDeviceId, "set_stay_awake", { enabled = request.enabled }) {
                it.setStayAwake(request.enabled)
            }
            SetStayAwakeResponse.getDefaultInstance()
        }

    override suspend fun setShowImeWithHardKeyboard(request: SetShowImeWithHardKeyboardRequest): SetShowImeWithHardKeyboardResponse =
        reply {
            condition(request.clientConnectionId, request.attachedDeviceId, "set_show_ime_with_hard_keyboard", { enabled = request.enabled }) {
                it.setShowImeWithHardKeyboard(request.enabled)
            }
            SetShowImeWithHardKeyboardResponse.getDefaultInstance()
        }

    override suspend fun setAccessibilityDisplay(request: SetAccessibilityDisplayRequest): SetAccessibilityDisplayResponse =
        reply {
            val contrast = if (request.hasHighContrastText()) request.highContrastText else null
            val inversion = if (request.hasColorInversion()) request.colorInversion else null
            val bold = if (request.hasBoldText()) request.boldText else null
            argument(
                contrast != null || inversion != null || bold != null,
            ) { "set at least one of high_contrast_text, color_inversion or bold_text" }
            val logged: DeviceCall.Builder.() -> Unit = {
                contrast?.let { highContrastText = it }
                inversion?.let { colorInversion = it }
                bold?.let { boldText = it }
            }
            condition(request.clientConnectionId, request.attachedDeviceId, "set_accessibility_display", logged) {
                it.setAccessibilityDisplay(contrast, inversion, bold)
            }
            SetAccessibilityDisplayResponse.getDefaultInstance()
        }

    override suspend fun getForegroundActivity(request: GetForegroundActivityRequest): GetForegroundActivityResponse =
        reply {
            val attachedDevice = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId)
            val top = attachedDevice.deviceSession.foregroundActivity()
            GetForegroundActivityResponse
                .newBuilder()
                .apply {
                    top?.let { (pkg, activity) ->
                        packageName = pkg
                        this.activity = activity
                    }
                }.build()
        }

    override suspend fun pushFile(requests: Flow<PushFileRequest>): PushFileResponse =
        reply {
            spooled(
                requests,
                header = { if (it.partCase == PushFileRequest.PartCase.HEADER) it.header else null },
                chunk = { if (it.partCase == PushFileRequest.PartCase.CHUNK) it.chunk else null },
                size = { it.sizeBytes },
            ) { h, upload ->
                argumentDevicePath(h.devicePath)
                file(h.clientConnectionId, h.attachedDeviceId, "push_file", h.devicePath, h.sizeBytes) { it.push(upload, h.devicePath) }
            }
            PushFileResponse.getDefaultInstance()
        }

    /**
     * Pulls into an owner-only file under the state dir, then streams it: the size in the first
     * message, [PULL_CHUNK_BYTES] chunks after. Failures before the first message are statuses.
     */
    override fun pullFile(request: PullFileRequest): Flow<PullFileResponse> =
        flow {
            val target = reply { withContext(Dispatchers.IO) { uploadFile("pull") } }
            try {
                val size =
                    reply {
                        argumentDevicePath(request.devicePath)
                        file(request.clientConnectionId, request.attachedDeviceId, "pull_file", request.devicePath, null) {
                            it.pull(request.devicePath, target)
                        }
                        withContext(Dispatchers.IO) { Files.size(target) }
                    }
                emit(PullFileResponse.newBuilder().setSizeBytes(size).build())
                val buffer = ByteArray(PULL_CHUNK_BYTES)
                withContext(Dispatchers.IO) { Files.newInputStream(target) }.use { input ->
                    while (true) {
                        val read = withContext(Dispatchers.IO) { input.read(buffer) }
                        if (read < 0) break
                        if (read > 0) emit(PullFileResponse.newBuilder().setChunk(ByteString.copyFrom(buffer, 0, read)).build())
                    }
                }
            } finally {
                withContext(Dispatchers.IO) { Files.deleteIfExists(target) }
            }
        }

    override suspend fun addMedia(requests: Flow<AddMediaRequest>): AddMediaResponse =
        reply {
            spooled(
                requests,
                header = { if (it.partCase == AddMediaRequest.PartCase.HEADER) it.header else null },
                chunk = { if (it.partCase == AddMediaRequest.PartCase.CHUNK) it.chunk else null },
                size = { it.sizeBytes },
            ) { h, upload ->
                try {
                    DeviceFiles.mediaFolder(h.fileName)
                } catch (invalid: IllegalArgumentException) {
                    throw InvalidArgumentException(invalid.message ?: "file_name is invalid")
                }
                var path = ""
                file(h.clientConnectionId, h.attachedDeviceId, "add_media", h.fileName, h.sizeBytes) {
                    path =
                        it.addMedia(upload, h.fileName)
                }
                AddMediaResponse.newBuilder().setDevicePath(path).build()
            }
        }

    /**
     * The header starts the helper; `started` tells the client that apps hear it. PCM is then
     * forwarded chunk by chunk as it arrives. The device paces it: the helper's bounded queue,
     * the pipe, [MicrophoneInput.write] blocking, the 64-message request buffer of [produceIn]
     * and gRPC flow control hold a fast client back, so nothing buffers without bound. No
     * duration limit: the device plays silence while the client sends nothing. A normal end
     * drains and confirms every frame; any failure or cancellation stops the helper at once. The
     * event log holds the whole call, from the header to its end, failures included.
     */
    override fun injectMicrophone(requests: Flow<InjectMicrophoneRequest>): Flow<InjectMicrophoneResponse> =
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

    private fun pcmChunk(pcm: ByteString): ByteArray {
        argument(
            pcm.size() in MicrophoneInput.FRAME_BYTES..MicrophoneInput.MAX_CHUNK_BYTES &&
                pcm.size() % MicrophoneInput.FRAME_BYTES == 0,
        ) { "pcm must be 4..${MicrophoneInput.MAX_CHUNK_BYTES} bytes of whole 4-byte frames, not ${pcm.size()}" }
        return pcm.toByteArray()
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

    /**
     * Takes all of the PCM first, into an owner-only file, then plays it from there: the client
     * is done as soon as apps hear it. The playback counts as use of the connection until it ends.
     */
    override suspend fun playMicrophone(requests: Flow<PlayMicrophoneRequest>): PlayMicrophoneResponse =
        reply {
            val upload = withContext(Dispatchers.IO) { uploadFile("microphone") }
            var owned = true
            try {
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
                owned = false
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
                if (owned) withContext(NonCancellable + Dispatchers.IO) { Files.deleteIfExists(upload) }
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

    override suspend fun stopMicrophone(request: StopMicrophoneRequest): StopMicrophoneResponse =
        reply {
            val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId, requireDriver = false)
            StopMicrophoneResponse.newBuilder().setStatus(attached.microphone.stop()).build()
        }

    override suspend fun getMicrophoneStatus(request: GetMicrophoneStatusRequest): GetMicrophoneStatusResponse =
        reply {
            val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId, requireDriver = false)
            GetMicrophoneStatusResponse.newBuilder().setStatus(attached.microphone.status()).build()
        }

    private fun microphonePreset(preset: io.github.noamcohen48.tap.api.v1.MicrophonePreset): MicrophonePreset =
        when (preset) {
            io.github.noamcohen48.tap.api.v1.MicrophonePreset.MICROPHONE_PRESET_MIC -> MicrophonePreset.MIC
            io.github.noamcohen48.tap.api.v1.MicrophonePreset.MICROPHONE_PRESET_CAMCORDER -> MicrophonePreset.CAMCORDER
            io.github.noamcohen48.tap.api.v1.MicrophonePreset.MICROPHONE_PRESET_VOICE_RECOGNITION -> MicrophonePreset.VOICE_RECOGNITION
            io.github.noamcohen48.tap.api.v1.MicrophonePreset.MICROPHONE_PRESET_VOICE_COMMUNICATION -> MicrophonePreset.VOICE_COMMUNICATION
            else -> throw InvalidArgumentException("preset must be set")
        }

    private fun argumentDevicePath(path: String) {
        try {
            DeviceFiles.checkDevicePath(path)
        } catch (invalid: IllegalArgumentException) {
            throw InvalidArgumentException(invalid.message ?: "device_path is invalid")
        }
    }

    private fun uploadFile(prefix: String): Path {
        val uploads = daemon.config.stateDir.resolve("uploads")
        Files.createDirectories(uploads)
        return Files.createTempFile(uploads, prefix, ".bin").also { restrictToOwner(it) }
    }

    /**
     * Spools a client upload (one header first, then chunks) to an owner-only file under the
     * state dir, checks it against the header's size, runs [block] on it and deletes it.
     */
    private suspend fun <R, H : Any, T> spooled(
        requests: Flow<R>,
        header: (R) -> H?,
        chunk: (R) -> ByteString?,
        size: (H) -> Long,
        block: suspend (H, Path) -> T,
    ): T {
        val upload = withContext(Dispatchers.IO) { uploadFile("upload") }
        try {
            var first: H? = null
            var received = 0L
            withContext(Dispatchers.IO) {
                Files.newOutputStream(upload, StandardOpenOption.TRUNCATE_EXISTING).use { out ->
                    requests.collect { part ->
                        val h = header(part)
                        val bytes = chunk(part)
                        when {
                            h != null -> {
                                argument(first == null) { "the header must be sent exactly once, first" }
                                argument(
                                    size(h) in 0..DeviceFiles.MAX_FILE_BYTES,
                                ) { "size_bytes must be in 0..${DeviceFiles.MAX_FILE_BYTES}" }
                                first = h
                            }

                            bytes != null -> {
                                val expected = size(argumentNotNull(first) { "the header must come before any chunk" })
                                received += bytes.size()
                                argument(received <= expected) { "upload exceeds size_bytes $expected" }
                                bytes.writeTo(out)
                            }

                            else -> {
                                throw InvalidArgumentException("part must be set")
                            }
                        }
                    }
                }
            }
            val h = argumentNotNull(first) { "the header is required" }
            argument(received == size(h)) { "upload ended after $received of ${size(h)} bytes" }
            return block(h, upload)
        } finally {
            withContext(Dispatchers.IO) { Files.deleteIfExists(upload) }
        }
    }

    /** Runs a file operation on the attached device and logs it as [operation]. */
    private suspend fun file(
        clientConnectionId: String,
        attachedDeviceId: String,
        operation: String,
        devicePath: String,
        sizeBytes: Long?,
        block: suspend (DeviceFiles) -> Unit,
    ) {
        val attachedDevice: AttachedDevice = daemon.attachedDevice(attachedDeviceId, clientConnectionId)
        val logged =
            DeviceCall
                .newBuilder()
                .setOperation(operation)
                .setDevicePath(devicePath)
                .apply { if (sizeBytes != null) setSizeBytes(sizeBytes) }
                .build()
        attachedDevice.recorded({ setDevice(logged) }) { block(attachedDevice.deviceSession.files) }
    }

    /** Runs a device-condition change on the attached device and logs it as [operation]. */
    private suspend fun condition(
        clientConnectionId: String,
        attachedDeviceId: String,
        operation: String,
        call: DeviceCall.Builder.() -> Unit,
        block: suspend (DeviceConditions) -> Unit,
    ) {
        val attachedDevice: AttachedDevice = daemon.attachedDevice(attachedDeviceId, clientConnectionId)
        val logged =
            DeviceCall
                .newBuilder()
                .setOperation(operation)
                .apply(call)
                .build()
        attachedDevice.recorded({ setDevice(logged) }) { block(attachedDevice.deviceSession.conditions) }
    }

    /** Log the operation only. Wi-Fi scan data and credentials are excluded from call history. */
    private suspend fun <T> wifi(
        clientConnectionId: String,
        attachedDeviceId: String,
        operation: String,
        block: suspend (DeviceWifi) -> T,
    ): T {
        val attached = daemon.attachedDevice(attachedDeviceId, clientConnectionId)
        val logged = DeviceCall.newBuilder().setOperation(operation).build()
        return attached.recorded({ setDevice(logged) }) {
            try {
                block(attached.deviceSession.wifi)
            } catch (bad: IllegalArgumentException) {
                throw InvalidArgumentException(bad.message ?: "invalid Wi-Fi request")
            }
        }
    }

    private fun deviceEntry(entry: DeviceEntry): io.github.noamcohen48.tap.api.v1.DeviceEntry =
        io.github.noamcohen48.tap.api.v1.DeviceEntry
            .newBuilder()
            .apply {
                serial = entry.serial
                entry.properties?.let {
                    properties =
                        DeviceProperties
                            .newBuilder()
                            .setApiLevel(it.apiLevel)
                            .setManufacturer(it.manufacturer)
                            .setModel(it.model)
                            .setEmulator(it.emulator)
                            .build()
                }
                when (val status = entry.status) {
                    DeviceStatus.Free -> {
                        state = DeviceState.DEVICE_FREE
                    }

                    is DeviceStatus.Held -> {
                        state = DeviceState.DEVICE_LEASED
                        status.ownerConnectionId?.let { clientConnectionId = it }
                    }

                    is DeviceStatus.Quarantined -> {
                        state = DeviceState.DEVICE_QUARANTINED
                        quarantineReason = status.reason
                        retryOnAttach = status.retryOnAttach
                        underInspection = status.inspected
                        status.ownerConnectionId?.let { clientConnectionId = it }
                    }

                    // OTHER (e.g. `no permissions`, `recovery`) is reported as offline: present, not usable.
                    is DeviceStatus.Unavailable -> {
                        state =
                            if (status.state == AdbDeviceState.UNAUTHORIZED) DeviceState.DEVICE_UNAUTHORIZED else DeviceState.DEVICE_OFFLINE
                    }
                }
            }.build()
}

/** Most events one WatchDeviceEvents response carries. */
const val EVENT_STREAM_BATCH = 128

/** Classify the original driver result before app-death attribution can replace its code. */
internal fun inputOutcome(command: Command, result: CommandResult): InputOutcome =
    when {
        !command.isMutation -> InputOutcome.INPUT_OUTCOME_NOT_APPLICABLE
        result.hasMutationStarted() && !result.mutationStarted -> InputOutcome.INPUT_OUTCOME_NOT_SENT
        result.mutationStarted && !result.hasError() &&
            result.outcomeCase != CommandResult.OutcomeCase.OUTCOME_NOT_SET -> InputOutcome.INPUT_OUTCOME_COMPLETED
        result.mutationStarted -> InputOutcome.INPUT_OUTCOME_UNKNOWN
        result.hasError() && !result.error.code.mayHaveMutated -> InputOutcome.INPUT_OUTCOME_NOT_SENT
        result.hasError() && result.error.code == io.github.noamcohen48.tap.api.v1.ErrorCode.ERR_ACTION_REJECTED &&
            result.error.detail in ACTION_REJECTIONS_BEFORE_INPUT ->
            InputOutcome.INPUT_OUTCOME_NOT_SENT
        else -> InputOutcome.INPUT_OUTCOME_UNKNOWN
    }

private val ACTION_REJECTIONS_BEFORE_INPUT =
    setOf(ErrorDetail.KEYGUARD_SECURE, ErrorDetail.ACTION_NOT_OFFERED, ErrorDetail.OUT_OF_RANGE, ErrorDetail.NOT_CLEARABLE)

/** The device's CLOCK_MONOTONIC through the driver, or null (an older driver, no driver). */
internal suspend fun deviceMonotonicNs(client: DriverClient): Long? =
    try {
        client
            .execute(Commands.deviceInfo(), Defaults.ACTION_TIMEOUT_MS)
            .deviceInfo
            .takeIf { it.hasMonotonicNs() }
            ?.monotonicNs
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
