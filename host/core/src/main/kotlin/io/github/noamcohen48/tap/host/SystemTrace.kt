package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.DeviceClockMapping
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** A system trace asked for wrongly, at the wrong time, or that perfetto could not record. */
class SystemTraceException(
    message: String,
    cause: Throwable? = null,
) : TapHostException(message, cause)

/** What a [SystemTrace] records: Tap's config for the device, or the caller's Perfetto text config. */
sealed interface SystemTraceConfig {
    /** Validated by [SystemTraceConfigs.builtIn]. */
    data class BuiltIn(
        val appPackages: List<String> = emptyList(),
        val atraceCategories: List<String> = emptyList(),
        val bufferSizeKb: Int = SystemTraceConfigs.DEFAULT_BUFFER_KB,
        val maxSeconds: Int = SystemTraceConfigs.DEFAULT_MAX_SECONDS,
        /** heapprofd (native malloc) profiles of these apps' processes. */
        val nativeHeapPackages: List<String> = emptyList(),
        val nativeHeapSamplingBytes: Int = SystemTraceConfigs.DEFAULT_HEAP_SAMPLING_BYTES,
        /** `android.java_hprof` heap graphs of these apps' processes, taken as the trace starts. */
        val javaHeapPackages: List<String> = emptyList(),
    ) : SystemTraceConfig

    /** A Perfetto `TraceConfig` in text format; validated by [SystemTraceConfigs.checkText]. */
    data class Text(
        val text: String,
    ) : SystemTraceConfig
}

/** Perfetto configs: the one Tap builds and the checks on a caller's. */
object SystemTraceConfigs {
    /** `perfetto --txt` and the shell's access to `/data/misc/perfetto-traces` (pull) need Android 10. */
    const val MIN_API = 29

    /** From Android 11 the tracing service runs by default on every device. */
    const val TRACED_DEFAULT_ON_API = 30

    /** SurfaceFlinger's frame timeline data source (jank attribution) exists from Android 12. */
    const val FRAME_TIMELINE_API = 31

    /** `android.java_hprof` heap graphs exist from Android 11; heapprofd from Android 10 ([MIN_API]). */
    const val JAVA_HEAP_GRAPH_API = 30

    /** heapprofd's own default: on average one sample per 4 KiB allocated. */
    const val DEFAULT_HEAP_SAMPLING_BYTES = 4_096
    const val MAX_HEAP_SAMPLING_BYTES = 16_777_216

    /**
     * The buffer heap profiles and graphs go to, apart from the ring buffer so scheduling data
     * cannot overwrite them; DISCARD keeps what fits. A small app's Java graph is about 20 MB.
     */
    const val HEAP_BUFFER_KB = 131_072

    /** heapprofd's shared memory with each profiled process; with block_client the app waits instead of losing samples. */
    private const val HEAPPROFD_SHMEM_BYTES = 8_388_608

    const val DEFAULT_BUFFER_KB = 32_768
    const val MIN_BUFFER_KB = 1_024
    const val MAX_BUFFER_KB = 524_288
    const val DEFAULT_MAX_SECONDS = 60
    const val MAX_SECONDS = 3_600
    const val MAX_CONFIG_CHARS = 65_536

    val DEFAULT_CATEGORIES = listOf("am", "wm", "gfx", "view", "input", "dalvik", "binder_driver", "res")

    private val CATEGORY = Regex("[a-z][a-z0-9_]{0,63}")

    /** Scheduling, process lifetimes and CPU frequency/idle: what the Perfetto UI's thread tracks need. */
    private val FTRACE_EVENTS =
        listOf(
            "sched/sched_switch",
            "sched/sched_waking",
            "sched/sched_wakeup_new",
            "sched/sched_process_exit",
            "sched/sched_process_free",
            "task/task_newtask",
            "task/task_rename",
            "power/cpu_frequency",
            "power/cpu_idle",
            "power/suspend_resume",
        )

    /** Tap's config for a device at [apiLevel]; IllegalArgumentException for a value out of range. */
    fun builtIn(
        config: SystemTraceConfig.BuiltIn,
        apiLevel: Int,
    ): String {
        require(config.maxSeconds in 1..MAX_SECONDS) { "max_seconds must be 0 (default $DEFAULT_MAX_SECONDS) or 1..$MAX_SECONDS" }
        require(config.bufferSizeKb in MIN_BUFFER_KB..MAX_BUFFER_KB) {
            "buffer_size_kb must be 0 (default $DEFAULT_BUFFER_KB) or $MIN_BUFFER_KB..$MAX_BUFFER_KB"
        }
        config.appPackages.forEach { require(ANDROID_PACKAGE_NAME.matches(it)) { "app_packages: $it is not a package name" } }
        config.atraceCategories.forEach { require(CATEGORY.matches(it)) { "atrace_categories: $it is not a category name" } }
        config.nativeHeapPackages.forEach { require(ANDROID_PACKAGE_NAME.matches(it)) { "native_heap_packages: $it is not a package name" } }
        config.javaHeapPackages.forEach { require(ANDROID_PACKAGE_NAME.matches(it)) { "java_heap_packages: $it is not a package name" } }
        require(config.nativeHeapSamplingBytes in 1..MAX_HEAP_SAMPLING_BYTES) {
            "native_heap_sampling_bytes must be 0 (default $DEFAULT_HEAP_SAMPLING_BYTES) or 1..$MAX_HEAP_SAMPLING_BYTES"
        }
        val heaps = config.nativeHeapPackages.isNotEmpty() || config.javaHeapPackages.isNotEmpty()
        val categories = config.atraceCategories.ifEmpty { DEFAULT_CATEGORIES }.distinct()
        return buildString {
            appendLine("buffers {")
            appendLine("  size_kb: ${config.bufferSizeKb}")
            appendLine("  fill_policy: RING_BUFFER")
            appendLine("}")
            appendLine("buffers {")
            appendLine("  size_kb: 4096")
            appendLine("  fill_policy: RING_BUFFER")
            appendLine("}")
            if (heaps) {
                appendLine("buffers {")
                appendLine("  size_kb: $HEAP_BUFFER_KB")
                appendLine("  fill_policy: DISCARD")
                appendLine("}")
            }
            appendLine("data_sources {")
            appendLine("  config {")
            appendLine("    name: \"linux.ftrace\"")
            appendLine("    ftrace_config {")
            FTRACE_EVENTS.forEach { appendLine("      ftrace_events: \"$it\"") }
            categories.forEach { appendLine("      atrace_categories: \"$it\"") }
            config.appPackages.distinct().forEach { appendLine("      atrace_apps: \"$it\"") }
            appendLine("    }")
            appendLine("  }")
            appendLine("}")
            appendLine("data_sources {")
            appendLine("  config {")
            appendLine("    name: \"linux.process_stats\"")
            appendLine("    target_buffer: 1")
            appendLine("    process_stats_config {")
            appendLine("      scan_all_processes_on_start: true")
            appendLine("    }")
            appendLine("  }")
            appendLine("}")
            if (apiLevel >= FRAME_TIMELINE_API) {
                appendLine("data_sources {")
                appendLine("  config {")
                appendLine("    name: \"android.surfaceflinger.frametimeline\"")
                appendLine("  }")
                appendLine("}")
            }
            if (config.nativeHeapPackages.isNotEmpty()) {
                appendLine("data_sources {")
                appendLine("  config {")
                appendLine("    name: \"android.heapprofd\"")
                appendLine("    target_buffer: 2")
                appendLine("    heapprofd_config {")
                appendLine("      sampling_interval_bytes: ${config.nativeHeapSamplingBytes}")
                config.nativeHeapPackages.distinct().forEach { appendLine("      process_cmdline: \"$it\"") }
                appendLine("      shmem_size_bytes: $HEAPPROFD_SHMEM_BYTES")
                appendLine("      block_client: true")
                appendLine("    }")
                appendLine("  }")
                appendLine("}")
            }
            if (config.javaHeapPackages.isNotEmpty()) {
                appendLine("data_sources {")
                appendLine("  config {")
                appendLine("    name: \"android.java_hprof\"")
                appendLine("    target_buffer: 2")
                appendLine("    java_hprof_config {")
                config.javaHeapPackages.distinct().forEach { appendLine("      process_cmdline: \"$it\"") }
                appendLine("    }")
                appendLine("  }")
                appendLine("}")
            }
            appendLine("duration_ms: ${config.maxSeconds * 1_000L}")
        }
    }

    /**
     * [text] if it is a config Tap runs: at most [MAX_CONFIG_CHARS], no NUL, and exactly one
     * top-level `duration_ms` of 1 to [MAX_SECONDS] seconds, so perfetto ends by itself even when
     * nobody stops it. IllegalArgumentException otherwise.
     */
    fun checkText(text: String): String {
        require(text.isNotBlank()) { "config_text is empty" }
        require(text.length <= MAX_CONFIG_CHARS) { "config_text must be at most $MAX_CONFIG_CHARS characters" }
        require('\u0000' !in text) { "config_text has a NUL character" }
        val durations = topLevelValues(text, "duration_ms")
        require(durations.size == 1) { "config_text must set one top-level duration_ms (1 to ${MAX_SECONDS * 1_000L}), not ${durations.size}" }
        val duration = durations.single().toLongOrNull()
        require(duration != null && duration in 1..MAX_SECONDS * 1_000L) {
            "config_text duration_ms must be 1 to ${MAX_SECONDS * 1_000L}, not ${durations.single()}"
        }
        return text
    }

    /**
     * The values of [field] at the top level of a text-format message: outside every `{ }` / `< >`
     * block, comments (`#` to the end of the line) and quoted strings.
     */
    internal fun topLevelValues(
        text: String,
        field: String,
    ): List<String> {
        val values = mutableListOf<String>()
        var depth = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '#' -> {
                    while (i < text.length && text[i] != '\n') i++
                }

                c == '"' || c == '\'' -> {
                    i++
                    while (i < text.length && text[i] != c) i += if (text[i] == '\\') 2 else 1
                    i++
                }

                c == '{' || c == '<' -> {
                    depth++
                    i++
                }

                c == '}' || c == '>' -> {
                    depth--
                    i++
                }

                c.isLetter() || c == '_' -> {
                    val start = i
                    while (i < text.length && (text[i].isLetterOrDigit() || text[i] == '_')) i++
                    if (depth == 0 && text.substring(start, i) == field) {
                        var j = i
                        while (j < text.length && text[j].isWhitespace()) j++
                        if (j < text.length && text[j] == ':') {
                            j++
                            while (j < text.length && text[j].isWhitespace()) j++
                            val valueStart = j
                            while (j < text.length && !text[j].isWhitespace() && text[j] != ';' && text[j] != ',' && text[j] != '#') j++
                            values += text.substring(valueStart, j)
                            i = j
                        }
                    }
                }

                else -> {
                    i++
                }
            }
        }
        return values
    }
}

/** What [SystemTrace.stop] pulled. */
data class SystemTraceFile(
    val startedNs: Long,
    val finishedNs: Long,
    val sizeBytes: Long,
    /** The trace had already ended (its duration) before Stop. */
    val endedBeforeStop: Boolean,
    /** Perfetto's own output, the last [SystemTrace.MAX_OUTPUT_CHARS]. */
    val perfettoOutput: String,
    val deviceClock: DeviceClockMapping?,
)

/** What a [SystemTrace] needs from its session: the ADB runner, the API level and journaled changes. */
internal interface SystemTraceHost {
    val adb: Adb
    val serial: String

    suspend fun apiLevel(): Int

    /** [DeviceSession.change]: captured, written, read back; restored at detach. */
    suspend fun change(values: Map<String, String?>)

    /** [DeviceSession.captureBeforeChange]: journaled before anything is written. */
    suspend fun captureBeforeChange(keys: List<String>)

    /** [DeviceSession.guardAdb]. */
    suspend fun <T> guard(block: suspend () -> T): T
}

/**
 * One Perfetto system trace on a device: `perfetto --txt -c - -o -` in a long-lived `adb shell`
 * ([AdbProfiling.startPerfetto]) that ends at the config's `duration_ms` or when [stop] sends it SIGTERM,
 * and writes the trace to its stdout either way, which is copied into a host file as it arrives.
 * Nothing is written on the device: Android 10 does not let the shell remove a trace file from
 * `/data/misc/perfetto-traces`, so a trace file there would outlive the session.
 *
 * Device changes, journaled before they are made, so detach (or the next attach after a dead
 * daemon) undoes them: on Android 10 [StateKey.TRACED_ENABLE], which is off outside Pixel phones
 * and is turned on for the trace, and [StateKey.HEAPPROFD_ENABLE] when the trace samples native
 * heaps. Perfetto itself is never left running for longer than the
 * config's duration.
 */
class SystemTrace internal constructor(
    private val host: SystemTraceHost,
    private val config: SystemTraceConfig,
    deviceClock: suspend () -> Long?,
    private val now: () -> Long = MediaClock::nowNs,
    private val log: (String) -> Unit = {},
) {
    private val adb get() = host.adb
    private val serial get() = host.serial
    private val clock = DeviceClockReadings(deviceClock, now)

    private val lock = Any()
    private val output = StringBuilder()
    private var process: Process? = null
    private var reader: Thread? = null
    private var pump: Thread? = null
    private var spool: Path? = null

    @Volatile private var pid: Int? = null

    @Volatile private var connected = false

    @Volatile private var received = 0L

    @Volatile private var pumpFailure: Throwable? = null

    /** The config perfetto runs, once [start] built or checked it. */
    var configText: String = ""
        private set

    var startedNs: Long = 0
        private set

    /**
     * Checks the config, turns the tracing service on where it is off, starts perfetto and waits
     * until it has connected to the service. On failure everything started is undone.
     */
    suspend fun start(): Long {
        val api = host.apiLevel()
        if (api < SystemTraceConfigs.MIN_API) throw UnsupportedApiException(serial, SystemTraceConfigs.MIN_API, api, "System tracing")
        if (config is SystemTraceConfig.BuiltIn && config.javaHeapPackages.isNotEmpty() && api < SystemTraceConfigs.JAVA_HEAP_GRAPH_API) {
            throw UnsupportedApiException(serial, SystemTraceConfigs.JAVA_HEAP_GRAPH_API, api, "Java heap graphs")
        }
        configText =
            try {
                when (config) {
                    is SystemTraceConfig.BuiltIn -> SystemTraceConfigs.builtIn(config, api)
                    is SystemTraceConfig.Text -> SystemTraceConfigs.checkText(config.text)
                }
            } catch (invalid: IllegalArgumentException) {
                throw SystemTraceException(invalid.message ?: "invalid trace config", invalid)
            }
        try {
            if (api < SystemTraceConfigs.TRACED_DEFAULT_ON_API) {
                enableService(StateKey.TRACED_ENABLE, "traced", "traced_probes")
                if (samplesNativeHeap()) enableService(StateKey.HEAPPROFD_ENABLE, "heapprofd")
            }
            val file = withContext(Dispatchers.IO) { ownerOnlyTempFile() }
            synchronized(lock) { spool = file }
            clock.readStart()
            val started = withContext(Dispatchers.IO) { adb.profiling.startPerfetto(serial, configText) }
            synchronized(lock) { process = started }
            reader =
                thread(name = "tap-perfetto-log-$serial", isDaemon = true) {
                    runCatching {
                        started.errorStream.bufferedReader().forEachLine { line -> line(line) }
                    }
                }
            pump = thread(name = "tap-perfetto-trace-$serial", isDaemon = true) { copyTrace(started, file) }
            awaitConnected(started)
            startedNs = now()
            return startedNs
        } catch (error: Throwable) {
            close()
            if (error is CancellationException || error is TapHostException) throw error
            throw SystemTraceException("Cannot start the system trace on $serial: ${error.message}", error)
        }
    }

    /** Copies perfetto's stdout, the trace, into [file]; past [DeviceFiles.MAX_FILE_BYTES] it is read and dropped. */
    private fun copyTrace(
        started: Process,
        file: Path,
    ) {
        try {
            started.inputStream.use { input ->
                Files.newOutputStream(file).use { out ->
                    val buffer = ByteArray(BUFFER_BYTES)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (received + read <= DeviceFiles.MAX_FILE_BYTES) out.write(buffer, 0, read)
                        received += read
                    }
                }
            }
        } catch (error: Throwable) {
            pumpFailure = error
        }
    }

    /** Whether the trace runs heapprofd: Tap's config with native heap packages, or a caller's naming it. */
    private fun samplesNativeHeap(): Boolean =
        when (config) {
            is SystemTraceConfig.BuiltIn -> config.nativeHeapPackages.isNotEmpty()
            is SystemTraceConfig.Text -> "\"android.heapprofd\"" in config.text
        }

    /** Sets [property] to 1 through the journal (restored at detach) and waits for init to start [processes]. */
    private suspend fun enableService(
        property: String,
        vararg processes: String,
    ) {
        val key = StateKey.Property(property).id
        if (host.guard { adb.state.read(serial, key) } != "1") {
            log("$serial: setting $property=1 for the system trace (restored at detach)")
            host.change(mapOf(key to "1"))
        }
        val deadline = System.nanoTime() + SERVICE_START_TIMEOUT_MS * 1_000_000
        while (!(host.guard { processes.all { adb.processRunning(serial, it) } })) {
            if (System.nanoTime() >= deadline) {
                throw SystemTraceException("${processes.joinToString(" and ")} did not start on $serial after $property=1")
            }
            delay(POLL_MS)
        }
    }

    /** Until perfetto says it connected to traced, ends (a failure), or [CONNECT_TIMEOUT_MS] passes. */
    private suspend fun awaitConnected(started: Process) {
        val deadline = System.nanoTime() + CONNECT_TIMEOUT_MS * 1_000_000
        while (!connected) {
            if (!started.isAlive) {
                withContext(Dispatchers.IO) { reader?.join(JOIN_MS) }
                throw SystemTraceException("perfetto ended at start on $serial: ${perfettoOutput().ifBlank { "no output" }}")
            }
            if (System.nanoTime() >= deadline) {
                // Not every perfetto prints its log to the shell; it is running, so go on.
                log("$serial: perfetto did not report connecting within ${CONNECT_TIMEOUT_MS}ms; continuing")
                return
            }
            delay(POLL_MS)
        }
    }

    private fun line(line: String) {
        if (pid == null && line.startsWith("@@TAP-PID ")) {
            pid = line.removePrefix("@@TAP-PID ").trim().toIntOrNull()
            return
        }
        if ("Connected to the Perfetto traced service" in line) connected = true
        synchronized(lock) {
            output.append(line).append('\n')
            if (output.length > MAX_OUTPUT_CHARS * 2) output.delete(0, output.length - MAX_OUTPUT_CHARS)
        }
    }

    private fun perfettoOutput(): String = synchronized(lock) { output.takeLast(MAX_OUTPUT_CHARS).toString() }

    /**
     * Ends the trace (SIGTERM, unless its duration already ended it), waits for perfetto to write
     * it and moves it to [target].
     */
    suspend fun stop(target: Path): SystemTraceFile {
        val running = synchronized(lock) { process } ?: throw SystemTraceException("The system trace on $serial was not started")
        try {
            val endedBeforeStop = !running.isAlive
            if (!endedBeforeStop) {
                val target = pid ?: throw SystemTraceException("perfetto on $serial never reported its pid")
                host.guard { adb.signal(serial, target, "TERM") }
            }
            val exited = withContext(Dispatchers.IO) { running.waitFor(WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
            if (!exited) throw SystemTraceException("perfetto on $serial did not finish writing the trace within ${WRITE_TIMEOUT_MS}ms")
            withContext(Dispatchers.IO) {
                pump?.join(WRITE_TIMEOUT_MS)
                reader?.join(JOIN_MS)
            }
            if (pump?.isAlive == true) throw SystemTraceException("The trace from $serial did not finish arriving")
            pumpFailure?.let { throw SystemTraceException("Cannot save the trace from $serial: ${it.message}", it) }
            runCatching { clock.read() }.onFailure { if (it is CancellationException) throw it }
            val size = received
            if (size <= 0) throw SystemTraceException("perfetto wrote no trace on $serial: ${perfettoOutput().ifBlank { "no output" }}")
            if (size > DeviceFiles.MAX_FILE_BYTES) {
                throw SystemTraceException("The trace on $serial is $size bytes, more than ${DeviceFiles.MAX_FILE_BYTES}")
            }
            val file = checkNotNull(synchronized(lock) { spool })
            withContext(Dispatchers.IO) { Files.move(file, target, StandardCopyOption.REPLACE_EXISTING) }
            return SystemTraceFile(
                startedNs = startedNs,
                finishedNs = now(),
                sizeBytes = size,
                endedBeforeStop = endedBeforeStop,
                perfettoOutput = perfettoOutput(),
                deviceClock = clock.mapping(),
            )
        } finally {
            close()
        }
    }

    /**
     * Ends perfetto without keeping its trace (SIGKILL: nothing is written) and deletes the host
     * copy; idempotent, never throws. Raw ADB, bounded: it runs while the session closes.
     */
    suspend fun close() = withContext(NonCancellable) { closeNow() }

    private suspend fun closeNow() {
        val running = synchronized(lock) { process.also { process = null } }
        val file = synchronized(lock) { spool.also { spool = null } }
        val target = pid
        if (running != null) {
            withTimeoutOrNull(CLOSE_TIMEOUT_MS) {
                runCatching { if (running.isAlive && target != null) adb.signal(serial, target, "KILL") }
            }
            withContext(Dispatchers.IO) {
                running.destroy()
                if (!running.waitFor(JOIN_MS, TimeUnit.MILLISECONDS)) running.destroyForcibly()
                reader?.join(JOIN_MS)
                pump?.join(JOIN_MS)
            }
        }
        if (file != null) withContext(Dispatchers.IO) { runCatching { Files.deleteIfExists(file) } }
    }

    private fun ownerOnlyTempFile(): Path =
        try {
            Files.createTempFile(
                "tap-trace-",
                ".perfetto-trace",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")),
            )
        } catch (_: UnsupportedOperationException) {
            Files.createTempFile("tap-trace-", ".perfetto-trace")
        }

    companion object {
        const val MAX_OUTPUT_CHARS = 16_384
        const val SERVICE_START_TIMEOUT_MS = 5_000L
        const val CONNECT_TIMEOUT_MS = 10_000L
        const val WRITE_TIMEOUT_MS = 120_000L
        const val CLOSE_TIMEOUT_MS = 10_000L
        const val JOIN_MS = 2_000L
        const val POLL_MS = 50L
        private const val BUFFER_BYTES = 256 * 1024
    }
}
