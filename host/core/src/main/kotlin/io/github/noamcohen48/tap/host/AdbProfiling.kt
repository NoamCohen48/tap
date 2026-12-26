package io.github.noamcohen48.tap.host

import java.io.IOException

/**
 * What Android measures of an app: frames, memory and CPU, a system trace, heap dumps and app profiles.
 */
open class AdbProfiling(
    adb: Adb,
) : AdbCommands(adb) {
    /**
     * A long-lived `adb shell` loop that reads one performance [source] of [packageName]'s main
     * process [iterations] times, sleeping [intervalMs] after each read, and prints each read
     * between `@@TAP <n> [pid]` and `@@TAP-END <n>` lines ([PerformanceSampler]). Outside ADB
     * admission, like logcat: it runs for a whole capture. The loop only reads (dumpsys, /proc) and
     * ends by itself after its iterations; the caller reads its output and destroys it.
     */
    open fun startPerformanceLoop(
        serial: String,
        packageName: String,
        source: PerformanceLoop,
        intervalMs: Long,
        iterations: Long,
    ): Process {
        require(ANDROID_PACKAGE_NAME.matches(packageName)) { "Not a package name: $packageName" }
        require(intervalMs > 0 && iterations > 0) { "intervalMs and iterations must be positive" }
        val read =
            when (source) {
                PerformanceLoop.FRAMES -> "echo \"@@TAP \$i\"; dumpsys gfxinfo $packageName framestats 2>&1"
                PerformanceLoop.MEMORY ->
                    "set -- \$(pidof $packageName); echo \"@@TAP \$i \$1\"; if [ -n \"\$1\" ]; then dumpsys meminfo \$1 2>&1; fi"
                PerformanceLoop.PROCESS ->
                    "set -- \$(pidof $packageName); echo \"@@TAP \$i \$1\"; " +
                        "if [ -n \"\$1\" ]; then cat /proc/\$1/stat /proc/\$1/status 2>&1; fi"
            }
        val seconds = "%d.%03d".format(intervalMs / 1_000, intervalMs % 1_000)
        // The process loop first reports the kernel's USER_HZ (the unit of /proc/<pid>/stat CPU times).
        val prefix = if (source == PerformanceLoop.PROCESS) "echo \"@@TAP-HZ \$(getconf CLK_TCK 2>/dev/null)\"; " else ""
        val script = prefix + "i=0; while [ \$i -lt $iterations ]; do $read; echo \"@@TAP-END \$i\"; i=\$((i+1)); sleep $seconds; done"
        return processStarter.start(listOf(executable, "-s", serial, "shell", script))
    }

    /**
     * A long-lived `adb shell` running `perfetto --txt -c - -o -` with [configText] as its config:
     * the trace comes on the process's stdout (no PTY, so the bytes arrive unchanged) and
     * perfetto's log on its stderr, after the shell's `@@TAP-PID <pid>` (exec keeps the pid, so
     * it is perfetto's). The config is written to the `adb shell`'s stdin, which then closes, as
     * Perfetto documents: a here-document would not do, because the shell keeps it in a temporary
     * file that SELinux does not let perfetto read (it reports an empty config). Outside ADB
     * admission: it runs for the whole trace. Perfetto ends by itself at the config's
     * `duration_ms`, or on SIGTERM ([signal]), writing the trace either way.
     */
    open fun startPerfetto(
        serial: String,
        configText: String,
    ): Process {
        val script = "echo \"@@TAP-PID $$\" >&2; exec perfetto --txt -c - -o -"
        val process = processStarter.startSeparated(listOf(executable, "-s", serial, "shell", script))
        try {
            process.outputStream.use { it.write(configText.toByteArray(Charsets.UTF_8)) }
        } catch (_: IOException) {
            // adb exited before reading the config: perfetto never starts, and the caller reports
            // the process's output and exit instead.
        }
        return process
    }

    /** One `dumpsys gfxinfo <package> framestats`, through the serial's command lane. */
    open suspend fun gfxinfoFramestats(
        serial: String,
        packageName: String,
    ): String = exec(serial, "shell", "dumpsys", "gfxinfo", shellQuote(packageName), "framestats", timeoutMs = 10_000)

    /**
     * The display's refresh period in nanoseconds: the first line of `dumpsys SurfaceFlinger
     * --latency` (without a layer it prints only that). Null when it prints no number.
     */
    open suspend fun refreshPeriodNs(serial: String): Long? =
        exec(serial, "shell", "dumpsys", "SurfaceFlinger", "--latency", timeoutMs = 10_000)
            .lineSequence()
            .firstOrNull()
            ?.trim()
            ?.toLongOrNull()
            ?.takeIf { it > 0 }

    /**
     * `am dumpheap [-g] <pid> <path>`: the activity manager opens [path] and the app writes its
     * Java heap into it; from Android 10 the command returns once the dump is written. The output
     * (an exception such as "Process not debuggable" included) is returned whatever the exit code.
     */
    open suspend fun dumpHeap(
        serial: String,
        pid: Int,
        path: String,
        collectGarbage: Boolean,
    ): Adb.Result {
        require(HEAP_DUMP_OUTPUT.matches(path)) { "Not a Tap heap dump path: $path" }
        require(pid > 0) { "Bad pid $pid" }
        val gc = if (collectGarbage) listOf("-g") else emptyList()
        return execResult(serial, "shell", "am", "dumpheap", *gc.toTypedArray(), pid.toString(), path, timeoutMs = 180_000)
    }

    /**
     * A long-lived `adb shell` running `simpleperf record --app [packageName]` into [path]:
     * simpleperf's log on stderr after the shell's `@@TAP-PID <pid>` (exec keeps the pid, so a
     * SIGINT to it ends the recording and writes the file), and `STARTED` on stdout once it records
     * (`--start_profiling_fd 1`). It ends by itself after [maxSeconds] or at 512 MiB of samples.
     * Outside ADB admission: it runs for the whole profile.
     */
    open fun startSimpleperf(
        serial: String,
        packageName: String,
        path: String,
        event: String,
        frequencyHz: Int,
        callGraph: List<String>,
        maxSeconds: Int,
    ): Process {
        require(APP_PROFILE_OUTPUT.matches(path)) { "Not a Tap app profile path: $path" }
        require(ANDROID_PACKAGE_NAME.matches(packageName)) { "Bad package $packageName" }
        require(Regex("[a-z][a-z0-9_:.-]*").matches(event)) { "Bad perf event $event" }
        require(callGraph.all { it in setOf("--call-graph", "dwarf", "fp") }) { "Bad call graph $callGraph" }
        val record =
            listOf("simpleperf", "record", "--app", packageName, "-e", event, "-f", frequencyHz.toString()) + callGraph +
                listOf("--duration", maxSeconds.toString(), "--size-limit", "512M", "--start_profiling_fd", "1", "-o", path)
        val script = "echo \"@@TAP-PID $$\" >&2; exec " + record.joinToString(" ")
        return processStarter.startSeparated(listOf(executable, "-s", serial, "shell", script))
    }

    /**
     * `am profile start [--sampling <us> | --streaming] <pid> <path>`: ART's method tracer in
     * the app, sampling every [samplingIntervalUs], or with null every method call, streamed to
     * the file. The activity manager opens [path] as the shell. Output returned whatever the exit.
     */
    open suspend fun startMethodTrace(
        serial: String,
        pid: Int,
        path: String,
        samplingIntervalUs: Int?,
    ): Adb.Result {
        require(APP_PROFILE_OUTPUT.matches(path)) { "Not a Tap app profile path: $path" }
        require(pid > 0) { "Bad pid $pid" }
        val mode = samplingIntervalUs?.let { listOf("--sampling", it.toString()) } ?: listOf("--streaming")
        return execResult(serial, "shell", "am", "profile", "start", *mode.toTypedArray(), pid.toString(), path, timeoutMs = 30_000)
    }

    /** `am profile stop <pid>`; ART writes the trace after it returns. */
    open suspend fun stopMethodTrace(
        serial: String,
        pid: Int,
    ): Adb.Result {
        require(pid > 0) { "Bad pid $pid" }
        return execResult(serial, "shell", "am", "profile", "stop", pid.toString(), timeoutMs = 30_000)
    }
}

/** Where Tap has Android write a heap dump: shell may create and remove files there. */
internal val HEAP_DUMP_OUTPUT = Regex("/data/local/tmp/tap-[0-9a-f]{32}\\.hprof")

/** Where Tap has simpleperf or ART write an app profile. */
internal val APP_PROFILE_OUTPUT = Regex("/data/local/tmp/tap-[0-9a-f]{32}\\.(perf\\.data|trace)")

/** What one [AdbProfiling.startPerformanceLoop] reads. */
enum class PerformanceLoop {
    /** `dumpsys gfxinfo <package> framestats`. */
    FRAMES,

    /** `dumpsys meminfo <pid>` of the package's main process. */
    MEMORY,

    /** `/proc/<pid>/stat` and `/proc/<pid>/status` of the package's main process. */
    PROCESS,
}
