package io.github.noamcohen48.tap.host

import java.util.UUID

/**
 * Runs several `content` commands in one process on the device.
 *
 * From Android 14 on, each process of the `content` command waits most of a second as it ends, and
 * adding one contact takes several commands. The driver's APK has a small program that runs
 * Android's own command as often as asked and ends at once. Where that program is missing (the
 * driver was uninstalled, or is an older one, when a crashed session is cleaned up) the
 * commands run one by one.
 */
internal class ContentBatch(
    private val adb: Adb,
    private val serial: String,
) {
    /** The result of each of [commands], which are the arguments of `content`; one that fails does not stop the next. */
    suspend fun run(
        commands: List<List<String>>,
        mutation: Boolean,
    ): List<Adb.Result> {
        if (commands.isEmpty()) return emptyList()
        val apk = adb.packages.driverBaseApk(serial) ?: return oneByOne(commands)
        val results = mutableListOf<Adb.Result>()
        for (part in parts(commands)) {
            // A part that did not start has changed nothing, so it can run the other way.
            results += together(apk, part, mutation) ?: oneByOne(part)
        }
        return results
    }

    /** Null when the program did not start. */
    private suspend fun together(
        apk: String,
        commands: List<List<String>>,
        mutation: Boolean,
    ): List<Adb.Result>? {
        val mark = "tap-" + UUID.randomUUID()
        val launch = listOf("env", "CLASSPATH=$apk:$CONTENT_JAR", "app_process", "/system/bin", ENTRY)
        val result = adb.systemShell(serial, launch + commands.flatMap { listOf(mark) + it }, mutation)
        val outputs = result.output.split(Regex("(?m)^$mark$"))
        if (outputs.size == 1) return null
        // What comes before the first mark and after the last one is no command's output.
        val complete = outputs.drop(1).dropLast(1)
        if (complete.size != commands.size) throw DeviceDataException(serial, "$serial stopped in the middle of a change or read of its data")
        return complete.map { Adb.Result(0, it.trim()) }
    }

    private suspend fun oneByOne(commands: List<List<String>>): List<Adb.Result> =
        commands.map { adb.systemShell(serial, listOf("content") + it, mutation = it.first() != "query") }

    /** [commands] in runs that each fit one command line, which Linux limits to 128 KiB. */
    private fun parts(commands: List<List<String>>): List<List<List<String>>> {
        val parts = mutableListOf<MutableList<List<String>>>()
        var size = 0
        for (command in commands) {
            val length = command.sumOf { shellQuote(it).toByteArray().size + 1 }
            if (parts.isEmpty() || size + length > MAX_BYTES) {
                parts += mutableListOf<List<String>>()
                size = 0
            }
            parts.last() += command
            size += length
        }
        return parts
    }

    companion object {
        const val ENTRY = "io.github.noamcohen48.tap.driver.ContentCommandsMain"
        private const val CONTENT_JAR = "/system/framework/content.jar"

        /** Leaves room for the marks and the class path. */
        const val MAX_BYTES = 100_000
    }
}
