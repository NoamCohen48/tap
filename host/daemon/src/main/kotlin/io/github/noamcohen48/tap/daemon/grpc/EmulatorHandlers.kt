package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.ClearEmulatorCameraImageRequest
import io.github.noamcohen48.tap.api.v1.ClearEmulatorCameraImageResponse
import io.github.noamcohen48.tap.api.v1.DeviceCall
import io.github.noamcohen48.tap.api.v1.EmulatorActionRequest
import io.github.noamcohen48.tap.api.v1.EmulatorActionResponse
import io.github.noamcohen48.tap.api.v1.EmulatorNetwork
import io.github.noamcohen48.tap.api.v1.GetEmulatorNetworkRequest
import io.github.noamcohen48.tap.api.v1.GetEmulatorNetworkResponse
import io.github.noamcohen48.tap.api.v1.ListAvdsRequest
import io.github.noamcohen48.tap.api.v1.ListAvdsResponse
import io.github.noamcohen48.tap.api.v1.SetEmulatorCameraImageRequest
import io.github.noamcohen48.tap.api.v1.SetEmulatorCameraImageResponse
import io.github.noamcohen48.tap.api.v1.SetEmulatorNetworkLatencyRequest
import io.github.noamcohen48.tap.api.v1.SetEmulatorNetworkLatencyResponse
import io.github.noamcohen48.tap.api.v1.SetEmulatorNetworkSpeedRequest
import io.github.noamcohen48.tap.api.v1.SetEmulatorNetworkSpeedResponse
import io.github.noamcohen48.tap.api.v1.StartEmulatorRequest
import io.github.noamcohen48.tap.api.v1.StartEmulatorResponse
import io.github.noamcohen48.tap.api.v1.StopEmulatorRequest
import io.github.noamcohen48.tap.api.v1.StopEmulatorResponse
import io.github.noamcohen48.tap.api.v1.WaitEmulatorReadyRequest
import io.github.noamcohen48.tap.api.v1.WaitEmulatorReadyResponse
import io.github.noamcohen48.tap.daemon.core.TapDaemon
import io.github.noamcohen48.tap.host.EmulatorAction
import io.github.noamcohen48.tap.host.EmulatorControls
import io.github.noamcohen48.tap.host.EmulatorLifecycle
import io.github.noamcohen48.tap.host.EmulatorNetworkState
import io.github.noamcohen48.tap.host.EmulatorPosterSlot
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

/** The RPCs that start, stop and drive local SDK emulators. */
internal class EmulatorHandlers(
    private val daemon: TapDaemon,
) {
    private val emulators = EmulatorLifecycle(daemon.config.adb, daemon.config.journalRoot, daemon.config.stateDir)

    suspend fun listAvds(request: ListAvdsRequest): ListAvdsResponse =
        reply { ListAvdsResponse.newBuilder().addAllNames(emulators.list()).build() }

    suspend fun startEmulator(request: StartEmulatorRequest): StartEmulatorResponse =
        reply {
            daemon.emulatorConnection(request.clientConnectionId)
            val launch = emulatorArguments {
                emulators.start(request.avdName, request.consolePort, launchId(request.launchId), request.headless, request.noSnapshot)
            }
            StartEmulatorResponse.newBuilder().setLaunchId(launch.id.toString()).setSerial(launch.serial).build()
        }

    suspend fun waitEmulatorReady(request: WaitEmulatorReadyRequest): WaitEmulatorReadyResponse =
        reply {
            daemon.emulatorConnection(request.clientConnectionId)
            val serial = emulatorArguments { emulators.waitReady(launchId(request.launchId), request.timeoutMs) }
            WaitEmulatorReadyResponse.newBuilder().setSerial(serial).build()
        }

    suspend fun stopEmulator(request: StopEmulatorRequest): StopEmulatorResponse =
        reply {
            daemon.emulatorConnection(request.clientConnectionId)
            emulatorArguments { emulators.stop(launchId(request.launchId)) }
            StopEmulatorResponse.getDefaultInstance()
        }

    suspend fun getEmulatorNetwork(request: GetEmulatorNetworkRequest): GetEmulatorNetworkResponse =
        reply {
            val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId)
            GetEmulatorNetworkResponse.newBuilder().setNetwork(attached.deviceSession.emulator.network().toProto()).build()
        }

    suspend fun setEmulatorNetworkSpeed(request: SetEmulatorNetworkSpeedRequest): SetEmulatorNetworkSpeedResponse =
        reply {
            emulatorCall(request.clientConnectionId, request.attachedDeviceId, "set_emulator_network_speed") {
                SetEmulatorNetworkSpeedResponse.newBuilder().setNetwork(setSpeed(request.uploadBps, request.downloadBps).toProto()).build()
            }
        }

    suspend fun setEmulatorNetworkLatency(request: SetEmulatorNetworkLatencyRequest): SetEmulatorNetworkLatencyResponse =
        reply {
            emulatorCall(request.clientConnectionId, request.attachedDeviceId, "set_emulator_network_latency") {
                SetEmulatorNetworkLatencyResponse.newBuilder().setNetwork(setLatency(request.minMs, request.maxMs).toProto()).build()
            }
        }

    suspend fun setEmulatorCameraImage(request: SetEmulatorCameraImageRequest): SetEmulatorCameraImageResponse =
        reply {
            emulatorCall(request.clientConnectionId, request.attachedDeviceId, "set_emulator_camera_image") {
                setCameraImage(posterSlot(request.slot.name), request.png.toByteArray(), request.defaultBaseline)
                SetEmulatorCameraImageResponse.getDefaultInstance()
            }
        }

    suspend fun clearEmulatorCameraImage(request: ClearEmulatorCameraImageRequest): ClearEmulatorCameraImageResponse =
        reply {
            emulatorCall(request.clientConnectionId, request.attachedDeviceId, "clear_emulator_camera_image") {
                clearCameraImage(posterSlot(request.slot.name))
                ClearEmulatorCameraImageResponse.getDefaultInstance()
            }
        }

    suspend fun emulatorAction(request: EmulatorActionRequest): EmulatorActionResponse =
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

    private suspend fun <T> emulatorArguments(block: suspend () -> T): T =
        try {
            block()
        } catch (bad: IllegalArgumentException) {
            throw InvalidArgumentException(bad.message ?: "invalid emulator request")
        }

    private fun posterSlot(name: String): EmulatorPosterSlot = EmulatorPosterSlot.valueOf(name.removePrefix("EMULATOR_POSTER_SLOT_"))

    private fun launchId(id: String): java.util.UUID =
        java.util.UUID.fromString(id).also { require(it.toString() == id) { "launch_id must be a canonical UUID" } }

    private fun EmulatorNetworkState.toProto(): EmulatorNetwork =
        EmulatorNetwork.newBuilder().setUploadBps(uploadBps).setDownloadBps(downloadBps)
            .setMinLatencyMs(minLatencyMs).setMaxLatencyMs(maxLatencyMs).build()
}
