package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.AttachRequest
import io.github.noamcohen48.tap.api.v1.AttachResponse
import io.github.noamcohen48.tap.api.v1.DetachRequest
import io.github.noamcohen48.tap.api.v1.DetachResponse
import io.github.noamcohen48.tap.api.v1.DeviceProperties
import io.github.noamcohen48.tap.api.v1.DeviceState
import io.github.noamcohen48.tap.api.v1.GetDeviceCapabilitiesRequest
import io.github.noamcohen48.tap.api.v1.GetDeviceCapabilitiesResponse
import io.github.noamcohen48.tap.api.v1.ListDevicesRequest
import io.github.noamcohen48.tap.api.v1.ListDevicesResponse
import io.github.noamcohen48.tap.api.v1.UnquarantineRequest
import io.github.noamcohen48.tap.api.v1.UnquarantineResponse
import io.github.noamcohen48.tap.daemon.core.DeviceEntry
import io.github.noamcohen48.tap.daemon.core.DeviceStatus
import io.github.noamcohen48.tap.daemon.core.EvidenceRules
import io.github.noamcohen48.tap.daemon.core.TapDaemon
import io.github.noamcohen48.tap.host.AdbDeviceState
import io.github.noamcohen48.tap.host.CapabilityFacts
import io.github.noamcohen48.tap.host.DeviceCapabilities
import io.github.noamcohen48.tap.host.MICROPHONE_INJECTION_API
import io.github.noamcohen48.tap.host.MICROPHONE_INJECTION_ROOT_API
import io.github.noamcohen48.tap.host.TapHostException
import io.github.noamcohen48.tap.protocol.Commands
import kotlinx.coroutines.flow.catch

/** The RPCs that list devices, attach and detach them, and say what an attached one can do. */
internal class AttachmentHandlers(
    private val daemon: TapDaemon,
) {
    suspend fun listDevices(request: ListDevicesRequest) =
        reply {
            ListDevicesResponse.newBuilder().addAllDevices(daemon.devices().map(::deviceEntry)).build()
        }

    suspend fun unquarantine(request: UnquarantineRequest): UnquarantineResponse =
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

    suspend fun attach(request: AttachRequest): AttachResponse =
        attachmentReply(request.serial) {
            argument(request.serial.isNotBlank()) { "serial is required" }
            argument(request.alternativeSerialsList.none { it.isBlank() }) { "alternative_serials must not be blank" }
            val attachedDevice =
                daemon.attachFirstFree(
                    request.clientConnectionId,
                    (listOf(request.serial) + request.alternativeSerialsList).distinct(),
                    TapDaemon.AttachDeviceOptions(
                        skipDriverInstall = request.hasSkipDriverInstall() && request.skipDriverInstall,
                        defaultTimeoutMs =
                            if (request.hasDefaultTimeoutMs()) {
                                driverTimeout(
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
                    daemon.measureAttachmentStage(attachedDevice.deviceSession.serial, "daemon_attach_initial_info") {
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

    private suspend fun <T> attachmentReply(
        serial: String,
        block: suspend () -> T,
    ): T = reply { daemon.measureAttachmentStage(serial, "daemon_attach_total", block) }

    suspend fun getDeviceCapabilities(request: GetDeviceCapabilitiesRequest): GetDeviceCapabilitiesResponse =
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

    suspend fun detach(request: DetachRequest): DetachResponse =
        reply {
            val detail = daemon.detachDevice(request.attachedDeviceId, request.clientConnectionId)
            DetachResponse
                .newBuilder()
                .setClean(detail == null)
                .apply { detail?.let { setDetail(it) } }
                .build()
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
