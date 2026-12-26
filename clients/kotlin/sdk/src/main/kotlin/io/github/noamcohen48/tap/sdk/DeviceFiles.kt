package io.github.noamcohen48.tap.sdk

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.AddMediaHeader
import io.github.noamcohen48.tap.api.v1.AddMediaRequest
import io.github.noamcohen48.tap.api.v1.DeviceServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.PullFileRequest
import io.github.noamcohen48.tap.api.v1.PushFileHeader
import io.github.noamcohen48.tap.api.v1.PushFileRequest
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/** Streams files to and from the device, and into its gallery. */
internal class DeviceFiles(
    private val device: Device,
) {
    private val ownerConnection get() = device.ownerConnection
    private val client get() = ownerConnection.client
    private val attachedDeviceId get() = device.attachedDeviceId
    private val serial get() = device.serial

    suspend fun pushFile(
        devicePath: String,
        size: Long,
        open: () -> InputStream,
    ) {
        require(size <= MAX_FILE_BYTES) { "at most $MAX_FILE_BYTES bytes are pushed, not $size" }
        val header =
            PushFileHeader
                .newBuilder()
                .setClientConnectionId(ownerConnection.id)
                .setAttachedDeviceId(attachedDeviceId)
                .setDevicePath(devicePath)
                .setSizeBytes(size)
                .build()
        fileCall("Device.pushFile") {
            pushFile(
                uploadParts(
                    PushFileRequest.newBuilder().setHeader(header).build(),
                    { PushFileRequest.newBuilder().setChunk(it).build() },
                    open,
                ),
            )
        }
    }

    suspend fun pullFile(
        devicePath: String,
        target: Path,
    ) {
        val absolute = target.toAbsolutePath()
        val partial = withContext(Dispatchers.IO) { Files.createTempFile(absolute.parent, absolute.fileName.toString(), ".part") }
        try {
            withContext(Dispatchers.IO) { Files.newOutputStream(partial) }.use { pullFile(devicePath, it) }
            withContext(Dispatchers.IO) { Files.move(partial, absolute, StandardCopyOption.REPLACE_EXISTING) }
        } finally {
            withContext(Dispatchers.IO) { Files.deleteIfExists(partial) }
        }
    }

    suspend fun pullFile(
        devicePath: String,
        out: OutputStream,
    ) {
        val request =
            PullFileRequest
                .newBuilder()
                .setClientConnectionId(ownerConnection.id)
                .setAttachedDeviceId(attachedDeviceId)
                .setDevicePath(devicePath)
                .build()
        fileCall("Device.pullFile") {
            var expected = -1L
            var received = 0L
            pullFile(request).collect { part ->
                if (expected < 0) expected = part.sizeBytes
                received += part.chunk.size()
                withContext(Dispatchers.IO) { part.chunk.writeTo(out) }
            }
            check(received == expected) { "pulled $received of $expected bytes of $devicePath" }
        }
    }

    suspend fun addMedia(
        fileName: String,
        size: Long,
        open: () -> InputStream,
    ): String {
        require(size <= MAX_FILE_BYTES) { "at most $MAX_FILE_BYTES bytes are added, not $size" }
        val header =
            AddMediaHeader
                .newBuilder()
                .setClientConnectionId(ownerConnection.id)
                .setAttachedDeviceId(attachedDeviceId)
                .setFileName(fileName)
                .setSizeBytes(size)
                .build()
        var path = ""
        fileCall("Device.addMedia") {
            path =
                addMedia(
                    uploadParts(
                        AddMediaRequest.newBuilder().setHeader(header).build(),
                        { AddMediaRequest.newBuilder().setChunk(it).build() },
                        open,
                    ),
                ).devicePath
        }
        return path
    }

    private fun <R> uploadParts(
        header: R,
        chunk: (ByteString) -> R,
        open: () -> InputStream,
    ): Flow<R> =
        flow {
            emit(header)
            open().use { input ->
                val buffer = ByteArray(FILE_CHUNK_BYTES)
                while (true) {
                    val read = input.readNBytes(buffer, 0, buffer.size)
                    if (read <= 0) break
                    emit(chunk(ByteString.copyFrom(buffer, 0, read)))
                }
            }
        }.flowOn(Dispatchers.IO)

    private suspend fun fileCall(
        operation: String,
        block: suspend DeviceServiceGrpcKt.DeviceServiceCoroutineStub.() -> Unit,
    ) {
        ensureTapBound(operation)
        device.admitted(operation) {
            mapped(serial) {
                client.devices.withDeadlineAfter(FILE_DEADLINE_MS, TimeUnit.MILLISECONDS).block()
            }
        }
    }
}

/** Size of each chunk the file uploads stream. */
private const val FILE_CHUNK_BYTES = 1 shl 20

/** A file transfer's whole-call deadline: the server's 5-minute adb transfer plus the upload. */
private const val FILE_DEADLINE_MS = 10 * 60_000L
