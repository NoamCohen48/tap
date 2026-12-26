package io.github.noamcohen48.tap.sdk

import com.google.protobuf.ByteString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.DigestOutputStream
import java.security.MessageDigest

/**
 * Saves what [write] writes to [target], replaced only once [write] returned; returns its result
 * and the file. [file] may name another file for that result.
 */
internal suspend fun <R> saveVerified(
    target: Path,
    prefix: String,
    file: (absolute: Path, result: R) -> Path = { absolute, _ -> absolute },
    write: suspend (OutputStream) -> R,
): Pair<R, Path> {
    val absolute = target.toAbsolutePath()
    var partial: Path? = null
    try {
        withContext(Dispatchers.IO) {
            Files.createDirectories(absolute.parent)
            partial = Files.createTempFile(absolute.parent, prefix, ".part")
        }
        val temporary = checkNotNull(partial)
        val result = Files.newOutputStream(temporary).use { write(it) }
        val saved = file(absolute, result)
        withContext(Dispatchers.IO) { Files.move(temporary, saved, StandardCopyOption.REPLACE_EXISTING) }
        return result to saved
    } finally {
        partial?.let { withContext(NonCancellable + Dispatchers.IO) { Files.deleteIfExists(it) } }
    }
}

/**
 * Writes the chunks of this stream from [serial] to [out] and returns its last message, the
 * [result], once its [sha256] matches what was written. [stream] names it in errors.
 */
internal suspend fun <P, R : Any> Flow<P>.writeVerified(
    out: OutputStream,
    stream: String,
    serial: String,
    result: (P) -> R?,
    chunk: (P) -> ByteString,
    sha256: (R) -> String,
): R {
    val what = stream.removePrefix("the ")
    val digest = MessageDigest.getInstance("SHA-256")
    val destination = DigestOutputStream(out, digest)
    var last: R? = null
    mapped(serial) {
        collect { part ->
            check(last == null) { "Unexpected data after $stream checksum for $serial" }
            last = result(part)
            if (last == null) withContext(Dispatchers.IO) { chunk(part).writeTo(destination) }
        }
    }
    val response = checkNotNull(last) { "Missing $what checksum for $serial" }
    val hash = digest.digest().joinToString("") { "%02x".format(it) }
    check(hash == sha256(response)) { "${what.replaceFirstChar(Char::uppercase)} checksum mismatch for $serial" }
    return response
}
