package io.github.noamcohen48.tap.daemon.cli

import io.github.noamcohen48.tap.api.v1.TAP_API_COMPATIBILITY
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

private val EPOCH_DIRECTORY = Regex("epoch-([1-9][0-9]{0,8})")

/**
 * Where the daemon of API [epoch] keeps its own files (descriptor, lock, log, history, saved maps)
 * inside [root], the `--state-dir`. Clients find a daemon only in the directory of their own epoch,
 * so daemons they could not talk to run beside it. Device locks and journals are in
 * `<root>/sessions`, shared by all of them.
 */
internal fun epochDirectory(
    root: Path,
    epoch: Int = TAP_API_COMPATIBILITY,
): Path = root.resolve("epoch-$epoch")

/** Creates [directory] and its parents, readable by the owner only. */
internal fun createPrivateDirectories(directory: Path) {
    Files.createDirectories(directory)
    runCatching { Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------")) }
}

/** A daemon's own directory in a `--state-dir`; [epoch] is null for the root itself, which Tap up to 0.5.0 used. */
internal data class DaemonDirectory(
    val path: Path,
    val epoch: Int?,
)

/** The directories of [root] that daemons other than this version's kind use or used, the newest epoch first. */
internal fun otherDirectories(root: Path): List<DaemonDirectory> {
    if (!Files.isDirectory(root)) return emptyList()
    val epochs =
        Files.list(root).use { paths ->
            paths
                .toList()
                .mapNotNull { path ->
                    val epoch = EPOCH_DIRECTORY.matchEntire(path.fileName.toString())?.groupValues?.get(1)?.toInt()
                    epoch?.takeIf { it != TAP_API_COMPATIBILITY && Files.isDirectory(path) }?.let { DaemonDirectory(path, it) }
                }.sortedByDescending { it.epoch }
        }
    return epochs + DaemonDirectory(root, null)
}

/** A daemon of another epoch, or of Tap up to 0.5.0, that answers. */
internal data class OtherDaemon(
    val directory: DaemonDirectory,
    val descriptor: DaemonDescriptor,
) {
    override fun toString(): String =
        "tap ${descriptor.daemonVersion}" + directory.epoch?.let { " (API epoch $it)" }.orEmpty() +
            " 127.0.0.1:${descriptor.port} pid=${descriptor.pid} in ${directory.path}"
}

internal fun otherDaemons(root: Path): List<OtherDaemon> =
    otherDirectories(root).mapNotNull { directory -> liveDaemon(directory.path)?.let { OtherDaemon(directory, it) } }
