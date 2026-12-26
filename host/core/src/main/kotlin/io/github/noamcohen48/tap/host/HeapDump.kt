package io.github.noamcohen48.tap.host

import java.nio.file.Path
import java.util.UUID

/** A heap dump that cannot be taken: no process, an app Android will not dump, no file written. */
class HeapDumpException(
    message: String,
    cause: Throwable? = null,
) : TapHostException(message, cause)

/** What [dumpHeap] wrote to the host file. */
data class HeapDumpFile(
    val pid: Int,
    val startedNs: Long,
    val finishedNs: Long,
    val sizeBytes: Long,
)

object HeapDumps {
    /** `am dumpheap` returns once the dump is written from Android 10; below it returns at once. */
    const val MIN_API = 29

    private val EXCEPTION = Regex("""^[\w.$]*(Exception|Error): .+""")

    /**
     * Android's refusal: the exception line ("java.lang.SecurityException: Process not
     * debuggable: <pkg>"), which Android 14 prints after "Exception occurred while executing
     * 'dumpheap':"; else the first line that mentions an exception or error; null when none does.
     */
    internal fun failure(output: String): String? {
        val lines = output.lineSequence().map(String::trim).toList()
        return lines.firstOrNull { EXCEPTION.matches(it) }
            ?: lines.firstOrNull { "Exception" in it || it.startsWith("Error") }
    }
}

/**
 * A Java heap dump of [packageName]'s main process (`am dumpheap`), pulled to [target]. The
 * device file is journaled as absent before Android writes it and removed afterwards, also when
 * anything fails; nothing else on the device changes. The app pauses while the dump is written.
 */
internal suspend fun takeHeapDump(
    host: SystemTraceHost,
    packageName: String,
    collectGarbage: Boolean,
    target: Path,
    now: () -> Long = MediaClock::nowNs,
    id: String = UUID.randomUUID().toString().replace("-", ""),
): HeapDumpFile {
    require(ANDROID_PACKAGE_NAME.matches(packageName)) { "$packageName is not a package name" }
    val adb = host.adb
    val serial = host.serial
    val api = host.apiLevel()
    if (api < HeapDumps.MIN_API) throw UnsupportedApiException(serial, HeapDumps.MIN_API, api, "Heap dumps")
    val pid =
        host.guard { adb.processIds(serial, packageName) }.minOrNull()
            ?: throw HeapDumpException("$packageName has no running process on $serial")
    val path = "/data/local/tmp/tap-$id.hprof"
    require(HEAP_DUMP_OUTPUT.matches(path)) { "Bad heap dump id $id" }
    val fileKey = StateKey.DeviceFile(path).id
    host.captureBeforeChange(listOf(fileKey))
    try {
        val started = now()
        val result = host.guard { adb.profiling.dumpHeap(serial, pid, path, collectGarbage) }
        val refusal = HeapDumps.failure(result.output)
        if (result.exitCode != 0 || refusal != null) {
            throw HeapDumpException("Android did not dump the heap of $packageName (pid $pid) on $serial: ${refusal ?: result.output.take(500)}")
        }
        val size = host.guard { adb.files.fileInfo(serial, path) }?.sizeBytes ?: 0L
        if (size <= 0) throw HeapDumpException("Android wrote no heap dump of $packageName (pid $pid) on $serial: ${result.output.take(500)}")
        val finished = now()
        host.guard { adb.files.pull(serial, path, target) }
        return HeapDumpFile(pid, started, finished, size)
    } finally {
        runCatching { host.guard { adb.state.write(serial, fileKey, null) } }
    }
}
