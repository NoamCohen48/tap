package io.github.noamcohen48.tap.daemon.grpc

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.daemon.core.TapDaemon
import io.github.noamcohen48.tap.host.DeviceFiles
import io.github.noamcohen48.tap.host.withTempFile
import io.github.noamcohen48.tap.host.withOpened
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.withContext

/** Bytes on their way between a client and the device, in owner-only files under the state dir. */
internal class FileTransfers(
    private val daemon: TapDaemon,
) {
    fun uploadFile(prefix: String): Path = Files.createTempFile(Files.createDirectories(daemon.config.uploads), prefix, ".bin")

    /**
     * [block] with an owner-only file under the state dir, deleted however it ends. It has no [reply] of
     * its own: [block] may send a response stream, whose parts must leave in the context the stream has.
     */
    suspend fun <T> withUpload(
        prefix: String,
        block: suspend (Path) -> T,
    ): T = withTempFile(prefix, ".bin", daemon.config.uploads, block)

    /** [file] in pieces of at most [PULL_CHUNK_BYTES]; its size and SHA-256. */
    suspend fun chunks(
        file: Path,
        emit: suspend (ByteString) -> Unit,
    ): Pair<Long, String> {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        val buffer = ByteArray(PULL_CHUNK_BYTES)
        withOpened({ Files.newInputStream(file) }) { input ->
            while (true) {
                val read = withContext(Dispatchers.IO) { input.read(buffer) }
                if (read < 0) break
                if (read == 0) continue
                digest.update(buffer, 0, read)
                size += read
                emit(ByteString.copyFrom(buffer, 0, read))
            }
        }
        return size to digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Spools a client upload (one header first, then chunks) to an owner-only file under the
     * state dir, checks it against the header's size, runs [block] on it and deletes it. [target]
     * checks the header and looks up its device as soon as it is there: what is wrong is refused
     * before the bytes, and a held connection is in use for as long as they take.
     */
    suspend fun <R, H : Any, T> spooled(
        requests: Flow<R>,
        header: (R) -> H?,
        chunk: (R) -> ByteString?,
        size: (H) -> Long,
        target: suspend (H) -> Unit,
        block: suspend (H, Path) -> T,
    ): T =
        withUpload("upload") { upload ->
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
                                target(h)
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
            block(h, upload)
        }
}

/** Size of each chunk a file is streamed to a client in. */
internal const val PULL_CHUNK_BYTES = 256 * 1024
