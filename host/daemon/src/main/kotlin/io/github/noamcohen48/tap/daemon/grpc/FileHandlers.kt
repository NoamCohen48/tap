package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.AddMediaRequest
import io.github.noamcohen48.tap.api.v1.AddMediaResponse
import io.github.noamcohen48.tap.api.v1.DeviceCall
import io.github.noamcohen48.tap.api.v1.PullFileRequest
import io.github.noamcohen48.tap.api.v1.PullFileResponse
import io.github.noamcohen48.tap.api.v1.PushFileRequest
import io.github.noamcohen48.tap.api.v1.PushFileResponse
import io.github.noamcohen48.tap.daemon.core.AttachedDevice
import io.github.noamcohen48.tap.daemon.core.TapDaemon
import io.github.noamcohen48.tap.host.DeviceFiles
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

/** The RPCs that copy files between the client and the device. */
internal class FileHandlers(
    private val daemon: TapDaemon,
    private val transfers: FileTransfers,
) {
    suspend fun pushFile(requests: Flow<PushFileRequest>): PushFileResponse =
        reply {
            transfers.spooled(
                requests,
                header = { if (it.partCase == PushFileRequest.PartCase.HEADER) it.header else null },
                chunk = { if (it.partCase == PushFileRequest.PartCase.CHUNK) it.chunk else null },
                size = { it.sizeBytes },
                target = {
                    argumentDevicePath(it.devicePath)
                    daemon.attachedDevice(it.attachedDeviceId, it.clientConnectionId)
                },
            ) { h, upload ->
                file(h.clientConnectionId, h.attachedDeviceId, "push_file", h.devicePath, h.sizeBytes) { it.push(upload, h.devicePath) }
            }
            PushFileResponse.getDefaultInstance()
        }

    /**
     * Pulls into an owner-only file under the state dir, then streams it: the size in the first
     * message, [PULL_CHUNK_BYTES] chunks after. Failures before the first message are statuses.
     */
    fun pullFile(request: PullFileRequest): Flow<PullFileResponse> =
        flow {
            transfers.withUpload("pull") { target ->
                argumentDevicePath(request.devicePath)
                file(request.clientConnectionId, request.attachedDeviceId, "pull_file", request.devicePath, null) {
                    it.pull(request.devicePath, target)
                }
                val size = withContext(Dispatchers.IO) { Files.size(target) }
                emit(PullFileResponse.newBuilder().setSizeBytes(size).build())
                transfers.chunks(target) { emit(PullFileResponse.newBuilder().setChunk(it).build()) }
            }
        }.replies()

    suspend fun addMedia(requests: Flow<AddMediaRequest>): AddMediaResponse =
        reply {
            transfers.spooled(
                requests,
                header = { if (it.partCase == AddMediaRequest.PartCase.HEADER) it.header else null },
                chunk = { if (it.partCase == AddMediaRequest.PartCase.CHUNK) it.chunk else null },
                size = { it.sizeBytes },
                target = {
                    argumentMediaName(it.fileName)
                    daemon.attachedDevice(it.attachedDeviceId, it.clientConnectionId)
                },
            ) { h, upload ->
                var path = ""
                file(h.clientConnectionId, h.attachedDeviceId, "add_media", h.fileName, h.sizeBytes) {
                    path =
                        it.addMedia(upload, h.fileName)
                }
                AddMediaResponse.newBuilder().setDevicePath(path).build()
            }
        }

    private fun argumentDevicePath(path: String) {
        try {
            DeviceFiles.checkDevicePath(path)
        } catch (invalid: IllegalArgumentException) {
            throw InvalidArgumentException(invalid.message ?: "device_path is invalid")
        }
    }

    private fun argumentMediaName(name: String) {
        try {
            DeviceFiles.mediaFolder(name)
        } catch (invalid: IllegalArgumentException) {
            throw InvalidArgumentException(invalid.message ?: "file_name is invalid")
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
}
