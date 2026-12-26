package io.github.noamcohen48.tap.host

/**
 * The device log: reading it once, following it, and writing a line.
 */
open class AdbLogcat(
    adb: Adb,
) : AdbCommands(adb) {
    /**
     * `logcat -d -v threadtime` of [buffers] (`main`, `system`, `crash`, `events`, …), from
     * [sinceEpochSeconds] on the device clock (the whole buffers when null), limited to [tags]
     * when given. The buffers are ring buffers: what scrolled out before the call is gone.
     */
    open suspend fun dump(
        serial: String,
        buffers: List<String>,
        sinceEpochSeconds: Long?,
        tags: List<String> = emptyList(),
    ): String {
        val arguments =
            buildList {
                add("logcat")
                add("-d")
                addAll(listOf("-v", "threadtime"))
                buffers.forEach { addAll(listOf("-b", it)) }
                sinceEpochSeconds?.let { addAll(listOf("-T", "$it.000")) }
                if (tags.isNotEmpty()) {
                    add("-s")
                    addAll(tags)
                }
            }
        return exec(serial, *arguments.toTypedArray(), timeoutMs = 30_000)
    }

    /**
     * A long-lived `logcat` of the main, system and crash buffers that prints new lines as the
     * device logs them, each with its epoch time and uid (see [parseLogcatLine]). It starts at
     * [since] on the device clock (`seconds.millis`), or at the next line when null. The caller
     * reads its output and destroys it; it takes no slot of the serial's command lane.
     */
    open fun start(
        serial: String,
        since: String?,
    ): Process =
        processStarter.start(
            listOf(executable, "-s", serial, "logcat") +
                LOGCAT_STREAM_FORMAT +
                listOf("-b", "main", "-b", "system", "-b", "crash", "-T", since ?: "1"),
        )

    /**
     * The activity manager's lines from the system and main buffers, timed on the device's
     * CLOCK_MONOTONIC (`logcat -d -v monotonic`), for [LaunchReportParser].
     */
    open suspend fun launchLog(serial: String): String =
        exec(
            serial, "shell", "logcat", "-d", "-b", "system,main", "-v", "monotonic",
            "-s", "ActivityTaskManager:I", "ActivityManager:I",
            timeoutMs = 10_000,
        )

    /** Logs [message] under [tag] at info priority on the device's main buffer (`log -t`). */
    open suspend fun write(
        serial: String,
        tag: String,
        message: String,
    ) {
        exec(serial, "shell", "log", "-t", shellQuote(tag), shellQuote(message), timeoutMs = 10_000)
    }

    /**
     * `logcat -d -v epoch` of [buffers] limited to [tags], from [sinceEpochMs] on the device clock
     * (the whole buffers when null). Lines start with the device time in seconds and milliseconds.
     */
    open suspend fun dumpEpoch(
        serial: String,
        buffers: List<String>,
        sinceEpochMs: Long?,
        tags: List<String>,
    ): String = exec(serial, *epochArguments(buffers, sinceEpochMs, tags, dump = true).toTypedArray(), timeoutMs = 30_000)

    /**
     * A long-lived `logcat -v epoch` child following [buffers] limited to [tags] from [sinceEpochMs]
     * (the whole buffers when null), stderr merged. Outside ADB admission, like the video server:
     * it runs for an attachment's lifetime. The caller reads its output and destroys it.
     */
    open fun startEpoch(
        serial: String,
        buffers: List<String>,
        sinceEpochMs: Long?,
        tags: List<String>,
    ): Process = processStarter.start(listOf(executable, "-s", serial) + epochArguments(buffers, sinceEpochMs, tags, dump = false))

    private fun epochArguments(
        buffers: List<String>,
        sinceEpochMs: Long?,
        tags: List<String>,
        dump: Boolean,
    ): List<String> =
        buildList {
            add("logcat")
            if (dump) add("-d")
            addAll(listOf("-v", "epoch"))
            buffers.forEach { addAll(listOf("-b", it)) }
            sinceEpochMs?.let { addAll(listOf("-T", "%d.%03d".format(it / 1000, it % 1000))) }
            add("-s")
            addAll(tags)
        }
}

/** The line format [AdbLogcat.start] asks for and [parseLogcatLine] reads. */
internal val LOGCAT_STREAM_FORMAT = listOf("-v", "threadtime", "-v", "epoch", "-v", "uid")
