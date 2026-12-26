package io.github.noamcohen48.tap.host

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.absolutePathString

/**
 * Files on the device's shared storage and the media index over them.
 */
open class AdbFiles(
    adb: Adb,
) : AdbCommands(adb) {
    /** A device file's type and size (`stat`), or null when nothing is at [path]. */
    open suspend fun fileInfo(
        serial: String,
        path: String,
    ): DeviceFileInfo? {
        val command = listOf("shell", "stat", "-c", "'%F|%s'", shellQuote(path))
        val result = execResult(serial, *command.toTypedArray())
        if (result.exitCode != 0) {
            if ("No such file" in result.output) return null
            throw AdbCommandException(serial, command, result.exitCode, result.output, "Unable to stat $path on $serial: ${result.output}")
        }
        val (type, size) =
            result.output
                .trim()
                .split('|')
                .takeIf { it.size == 2 }
                ?: throw AdbCommandException(serial, command, null, result.output, "Unreadable stat of $path on $serial: ${result.output}")
        return DeviceFileInfo(regular = type == "regular file" || type == "regular empty file", sizeBytes = size.toLongOrNull() ?: -1)
    }

    /** `mkdir -p` [path] on the device. */
    open suspend fun makeDirectories(
        serial: String,
        path: String,
    ) {
        exec(serial, "shell", "mkdir", "-p", shellQuote(path))
    }

    /** Whether [path] is a directory on the device. */
    open suspend fun isDirectory(
        serial: String,
        path: String,
    ): Boolean = execResult(serial, "shell", "test", "-d", shellQuote(path)).exitCode == 0

    /** Whether the shell user may read [path] (system files often are not, on OEM builds). */
    open suspend fun isReadable(
        serial: String,
        path: String,
    ): Boolean = execResult(serial, "shell", "test", "-r", shellQuote(path)).exitCode == 0

    /** `adb push`: an adb client command with a real argv, so neither path is shell-quoted. */
    open suspend fun push(
        serial: String,
        local: Path,
        devicePath: String,
        timeoutMs: Long = 300_000,
    ) {
        exec(serial, "push", local.absolutePathString(), devicePath, timeoutMs = timeoutMs)
    }

    /** `adb pull` of [devicePath] into [local]. */
    open suspend fun pull(
        serial: String,
        devicePath: String,
        local: Path,
        timeoutMs: Long = 300_000,
    ) {
        exec(serial, "pull", devicePath, local.absolutePathString(), timeoutMs = timeoutMs)
    }

    /**
     * Asks the media scanner to (re)index [path]: MediaProvider's synchronous `scan_file` call on
     * API 30+, the asynchronous `MEDIA_SCANNER_SCAN_FILE` broadcast otherwise, and when the call
     * fails (API 29's MediaProvider wants a Uri extra `content call` cannot send, and throws). A
     * path that is gone leaves the index. The broadcast returns before the scan: poll [mediaIndexed].
     * `scan_file` gets the canonical path: MediaProvider picks the volume by it, and one outside
     * `/storage` (such as `/sdcard/…`) is scanned as the internal volume, which fails in the
     * provider's log only.
     */
    open suspend fun scanMedia(
        serial: String,
        path: String,
    ) {
        if (adb.apiLevel(serial) >= 30) {
            val canonical = exec(serial, "shell", "readlink", "-f", shellQuote(path)).trim().ifEmpty { path }
            val output =
                exec(
                    serial,
                    "shell",
                    "content",
                    "call",
                    "--uri",
                    "content://media/",
                    "--method",
                    "scan_file",
                    "--arg",
                    shellQuote(canonical),
                )
            if ("Exception" !in output) return
        }
        exec(serial, "shell", "am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE", "-d", shellQuote("file://$path"))
    }

    /**
     * Whether the media index lists the file [name] in the folder [folder] (e.g. `Pictures/Tap`)
     * where a gallery app looks: the images collection, or the video one under `Movies/`. Writing
     * the file through shared storage already adds a bare row to the files table, which is
     * no proof that the media scanner indexed it as a photo or a video.
     */
    open suspend fun mediaIndexed(
        serial: String,
        folder: String,
        name: String,
    ): Boolean {
        val collection = if (folder.startsWith("Movies/")) "video" else "images"
        val where = "_display_name='$name' AND _data LIKE '%/$folder/$name'"
        val command =
            listOf(
                "shell",
                "content",
                "query",
                "--uri",
                "content://media/external/$collection/media",
                "--projection",
                "_id",
                "--where",
                shellQuote(where),
            )
        val output = exec(serial, *command.toTypedArray())
        return output.lineSequence().any { it.trim().startsWith("Row:") }
    }
}

/** A device file as `stat` reports it; [sizeBytes] is -1 when unreadable. */
data class DeviceFileInfo(
    val regular: Boolean,
    val sizeBytes: Long,
)
