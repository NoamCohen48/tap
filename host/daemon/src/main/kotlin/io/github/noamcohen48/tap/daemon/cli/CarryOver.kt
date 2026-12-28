package io.github.noamcohen48.tap.daemon.cli

import io.github.noamcohen48.tap.api.v1.TAP_API_COMPATIBILITY
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** What a person set up or saved. History stays where it is: it is large and expires by itself. */
private val CARRIED = listOf("logging-policy.properties", "learning.pb", "app-maps")
private const val DONE = "carried-over"
private const val PENDING = "carry-over.tmp"

/**
 * Copies the log retention settings, learned apps and saved maps of the daemon this one follows
 * (the newest older epoch, else Tap up to 0.5.0) into [directory], once. What is there already
 * stays. While the older daemon runs its maps may change, so then nothing is copied and the next
 * start tries again. The older daemon keeps its own files. Called with the lock of [directory] held.
 */
internal fun carryOver(
    root: Path,
    directory: Path,
    log: (String) -> Unit,
) {
    if (Files.exists(directory.resolve(DONE))) return
    val source =
        otherDirectories(root)
            .filter { (it.epoch ?: 0) < TAP_API_COMPATIBILITY }
            .map { it.path }
            .firstOrNull { path -> CARRIED.any { Files.exists(path.resolve(it), NOFOLLOW_LINKS) } }
    if (source != null) {
        val lock = DaemonLock.tryAcquire(source)
        if (lock == null) {
            log("the daemon in $source is running: its saved maps and settings are copied at the first start after it stopped")
            return
        }
        lock.use { copyFrom(source, directory) }
        log("copied the saved maps and settings of $source")
    }
    Files.createFile(directory.resolve(DONE))
}

private fun copyFrom(
    source: Path,
    directory: Path,
) {
    val pending = directory.resolve(PENDING)
    pending.toFile().deleteRecursively()
    createPrivateDirectories(pending)
    for (name in CARRIED) {
        val from = source.resolve(name)
        val to = directory.resolve(name)
        if (!Files.exists(from, NOFOLLOW_LINKS) || Files.exists(to, NOFOLLOW_LINKS)) continue
        Files.walk(from).use { paths ->
            paths.forEach {
                Files.copy(it, pending.resolve(source.relativize(it).toString()), StandardCopyOption.COPY_ATTRIBUTES, NOFOLLOW_LINKS)
            }
        }
        // Complete or absent: an interrupted copy starts over.
        Files.move(pending.resolve(name), to, StandardCopyOption.ATOMIC_MOVE)
    }
    Files.delete(pending)
}
