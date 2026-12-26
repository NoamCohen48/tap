package io.github.noamcohen48.tap.host

import java.io.Closeable
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Runs [block] with a new file (`[prefix]…[suffix]`, in [directory] or else the system's temp
 * directory) that only this user can read, and deletes it however that ends. The file is remembered
 * before the call that made it returns: a cancellation arriving right then would lose its path.
 */
suspend fun <T> withTempFile(
    prefix: String,
    suffix: String,
    directory: Path? = null,
    block: suspend (Path) -> T,
): T {
    var file: Path? = null
    try {
        withContext(Dispatchers.IO) {
            // The JDK creates temp files owner-only.
            file =
                if (directory == null) Files.createTempFile(prefix, suffix) else Files.createTempFile(Files.createDirectories(directory), prefix, suffix)
        }
        return block(checkNotNull(file))
    } finally {
        withContext(NonCancellable + Dispatchers.IO) { file?.let(Files::deleteIfExists) }
    }
}

/**
 * Opens a file with [open], runs [block] on it and closes it however that ends. Like
 * [withTempFile], it remembers what was opened before a cancellation can lose it.
 */
suspend fun <C : Closeable, T> withOpened(
    open: () -> C,
    block: suspend (C) -> T,
): T {
    var opened: C? = null
    try {
        withContext(Dispatchers.IO) { opened = open() }
        return block(checkNotNull(opened))
    } finally {
        withContext(NonCancellable + Dispatchers.IO) { opened?.close() }
    }
}
