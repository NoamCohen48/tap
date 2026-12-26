package io.github.noamcohen48.tap.host

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** An app profile asked for wrongly, at the wrong time, or that Android refused or did not write. */
class AppProfileException(
    message: String,
    cause: Throwable? = null,
) : TapHostException(message, cause)

/** Which profiler an [AppProfile] runs, and how. */
sealed interface AppProfileConfig {
    /** simpleperf sampling the app's call stacks (`simpleperf record --app`). */
    data class CpuSampling(
        val frequencyHz: Int = AppProfiles.DEFAULT_FREQUENCY_HZ,
        val event: String = AppProfiles.DEFAULT_EVENT,
        val callGraph: CallGraph = CallGraph.DWARF,
        val maxSeconds: Int = AppProfiles.DEFAULT_MAX_SECONDS,
    ) : AppProfileConfig

    /** ART's method tracer on the app's main process (`am profile start`). */
    data class MethodTrace(
        val samplingIntervalUs: Int = AppProfiles.DEFAULT_SAMPLING_INTERVAL_US,
        /** Every method entry and exit (`--streaming`, no sampling) instead of samples. */
        val everyCall: Boolean = false,
    ) : AppProfileConfig

    enum class CallGraph(
        internal val flags: List<String>,
    ) {
        DWARF(listOf("--call-graph", "dwarf")),
        FRAME_POINTER(listOf("--call-graph", "fp")),
        NONE(emptyList()),
    }
}

object AppProfiles {
    /** simpleperf's `--app` for profileable apps and `am profile` on a pid both work from Android 10. */
    const val MIN_API = 29

    const val DEFAULT_FREQUENCY_HZ = 1_000
    const val MAX_FREQUENCY_HZ = 20_000

    /** Time on a CPU: works everywhere, emulators included; `cpu-cycles` needs hardware counters. */
    const val DEFAULT_EVENT = "cpu-clock"
    const val DEFAULT_MAX_SECONDS = 60
    const val MAX_SECONDS = 3_600
    const val DEFAULT_SAMPLING_INTERVAL_US = 1_000
    const val MIN_SAMPLING_INTERVAL_US = 100
    const val MAX_SAMPLING_INTERVAL_US = 1_000_000

    /** `AppProfileResult.format` of each profiler's file. */
    const val PERF_DATA_FORMAT = "simpleperf-perf-data"
    const val METHOD_TRACE_FORMAT = "art-method-trace"

    private val EVENT = Regex("[a-z][a-z0-9_:.-]{0,127}")
    private val SIMPLEPERF_ERROR = Regex("""^simpleperf [EF] .*?\] (.+)$""")

    /** IllegalArgumentException for a value out of range. */
    fun check(config: AppProfileConfig) {
        when (config) {
            is AppProfileConfig.CpuSampling -> {
                require(config.frequencyHz in 1..MAX_FREQUENCY_HZ) { "frequency_hz must be 0 (default $DEFAULT_FREQUENCY_HZ) or 1..$MAX_FREQUENCY_HZ" }
                require(EVENT.matches(config.event)) { "event ${config.event} is not a perf event name" }
                require(config.maxSeconds in 1..MAX_SECONDS) { "max_seconds must be 0 (default $DEFAULT_MAX_SECONDS) or 1..$MAX_SECONDS" }
            }

            is AppProfileConfig.MethodTrace -> {
                require(config.samplingIntervalUs in MIN_SAMPLING_INTERVAL_US..MAX_SAMPLING_INTERVAL_US) {
                    "sampling_interval_us must be 0 (default $DEFAULT_SAMPLING_INTERVAL_US) or $MIN_SAMPLING_INTERVAL_US..$MAX_SAMPLING_INTERVAL_US"
                }
            }
        }
    }

    /**
     * What a profiler refused with: simpleperf's error lines ("Package X doesn't exist or isn't
     * debuggable/profileable."), else Android's exception line as for [HeapDumps.failure].
     */
    internal fun failure(output: String): String? {
        val errors = output.lineSequence().mapNotNull { SIMPLEPERF_ERROR.find(it.trim())?.groupValues?.get(1) }.toList()
        return errors.takeIf { it.isNotEmpty() }?.joinToString("; ") ?: HeapDumps.failure(output)
    }
}

/** What [AppProfile.stop] pulled. */
data class AppProfileFile(
    val startedNs: Long,
    val finishedNs: Long,
    val sizeBytes: Long,
    val endedBeforeStop: Boolean,
    /** The profiler's own output, the last [AppProfile.MAX_OUTPUT_CHARS]. */
    val profilerOutput: String,
    val format: String,
)

/**
 * One CPU profile of an app. The profile is written to a device file under `/data/local/tmp`,
 * journaled as absent before the profiler starts, so detach (or the next attach after a dead
 * daemon) removes it, and pulled at [stop]. Nothing else on the device changes.
 *
 * - [AppProfileConfig.CpuSampling]: `simpleperf record --app` in a long-lived `adb shell`
 *   ([AdbProfiling.startSimpleperf]). It reports `STARTED` once it records, ends by itself after
 *   `maxSeconds`, and writes its file on SIGINT ([stop]).
 * - [AppProfileConfig.MethodTrace]: `am profile start` on the app's main process; ART keeps the
 *   samples in the app and writes them when `am profile stop` asks, after the command returns, so
 *   [stop] waits for the file size to settle.
 */
class AppProfile internal constructor(
    private val host: SystemTraceHost,
    val packageName: String,
    private val config: AppProfileConfig,
    private val now: () -> Long = MediaClock::nowNs,
    private val log: (String) -> Unit = {},
    id: String = UUID.randomUUID().toString().replace("-", ""),
) {
    private val adb get() = host.adb
    private val serial get() = host.serial
    private val path = "/data/local/tmp/tap-$id." + if (config is AppProfileConfig.CpuSampling) "perf.data" else "trace"
    private val fileKey = StateKey.DeviceFile(path).id

    private val lock = Any()
    private val output = StringBuilder()
    private var process: Process? = null
    private var readers: List<Thread> = emptyList()
    private var journaled = false

    @Volatile private var shellPid: Int? = null

    @Volatile private var recording = false

    /** `am profile start` succeeded and no `am profile stop` was sent yet. */
    @Volatile private var tracing = false

    /** The process a method trace runs in; 0 for CPU sampling, which follows every process of the app. */
    var pid: Int = 0
        private set

    var startedNs: Long = 0
        private set

    val format: String
        get() = if (config is AppProfileConfig.CpuSampling) AppProfiles.PERF_DATA_FORMAT else AppProfiles.METHOD_TRACE_FORMAT

    init {
        require(APP_PROFILE_OUTPUT.matches(path)) { "Bad app profile id $id" }
    }

    /** Starts the profiler and waits until it records; on failure everything started is undone. */
    suspend fun start(): Long {
        require(ANDROID_PACKAGE_NAME.matches(packageName)) { "$packageName is not a package name" }
        try {
            AppProfiles.check(config)
        } catch (invalid: IllegalArgumentException) {
            throw AppProfileException(invalid.message ?: "invalid profile config", invalid)
        }
        val api = host.apiLevel()
        if (api < AppProfiles.MIN_API) throw UnsupportedApiException(serial, AppProfiles.MIN_API, api, "App profiles")
        try {
            when (config) {
                is AppProfileConfig.CpuSampling -> startSimpleperf(config)
                is AppProfileConfig.MethodTrace -> startMethodTrace(config)
            }
            startedNs = now()
            return startedNs
        } catch (error: Throwable) {
            close()
            if (error is CancellationException || error is TapHostException) throw error
            throw AppProfileException("Cannot start the profile of $packageName on $serial: ${error.message}", error)
        }
    }

    private suspend fun journal() {
        host.captureBeforeChange(listOf(fileKey))
        synchronized(lock) { journaled = true }
    }

    private suspend fun startSimpleperf(config: AppProfileConfig.CpuSampling) {
        journal()
        log("$serial: profiling $packageName with simpleperf (${config.event}, ${config.frequencyHz} Hz, up to ${config.maxSeconds}s)")
        val started =
            withContext(Dispatchers.IO) {
                adb.profiling.startSimpleperf(serial, packageName, path, config.event, config.frequencyHz, config.callGraph.flags, config.maxSeconds)
            }
        synchronized(lock) { process = started }
        readers =
            listOf(
                thread(name = "tap-simpleperf-log-$serial", isDaemon = true) {
                    runCatching { started.errorStream.bufferedReader().forEachLine(::line) }
                },
                thread(name = "tap-simpleperf-ready-$serial", isDaemon = true) {
                    // simpleperf writes "STARTED" without a newline and the stream stays open
                    // until the shell exits, so read what arrives instead of lines.
                    runCatching {
                        val seen = StringBuilder()
                        val buffer = ByteArray(64)
                        while (!recording) {
                            val read = started.inputStream.read(buffer)
                            if (read < 0) break
                            seen.append(String(buffer, 0, read, Charsets.US_ASCII))
                            if ("STARTED" in seen) recording = true
                            if (seen.length > 1_024) seen.delete(0, seen.length - 16)
                        }
                    }
                },
            )
        val deadline = System.nanoTime() + START_TIMEOUT_MS * 1_000_000
        while (!recording) {
            if (!started.isAlive) {
                withContext(Dispatchers.IO) { readers.forEach { it.join(JOIN_MS) } }
                val said = profilerOutput()
                throw AppProfileException(
                    "simpleperf did not profile $packageName on $serial: ${AppProfiles.failure(said) ?: said.ifBlank { "no output" }}",
                )
            }
            if (System.nanoTime() >= deadline) throw AppProfileException("simpleperf did not start recording $packageName on $serial within ${START_TIMEOUT_MS}ms")
            delay(POLL_MS)
        }
    }

    private suspend fun startMethodTrace(config: AppProfileConfig.MethodTrace) {
        pid = host.guard { adb.processIds(serial, packageName) }.minOrNull()
            ?: throw AppProfileException("$packageName has no running process on $serial")
        journal()
        val result = host.guard { adb.profiling.startMethodTrace(serial, pid, path, config.samplingIntervalUs.takeUnless { config.everyCall }) }
        append(result.output)
        val refusal = AppProfiles.failure(result.output)
        if (result.exitCode != 0 || refusal != null) {
            throw AppProfileException("Android did not trace $packageName (pid $pid) on $serial: ${refusal ?: result.output.take(500)}")
        }
        tracing = true
    }

    private fun line(line: String) {
        if (shellPid == null && line.startsWith("@@TAP-PID ")) {
            shellPid = line.removePrefix("@@TAP-PID ").trim().toIntOrNull()
            return
        }
        append(line + "\n")
    }

    private fun append(text: String) {
        synchronized(lock) {
            output.append(text)
            if (output.length > MAX_OUTPUT_CHARS * 2) output.delete(0, output.length - MAX_OUTPUT_CHARS)
        }
    }

    private fun profilerOutput(): String = synchronized(lock) { output.takeLast(MAX_OUTPUT_CHARS).toString() }

    /** Ends the profile, waits for its file and pulls it to [target]; the device file is removed. */
    suspend fun stop(target: Path): AppProfileFile {
        if (startedNs == 0L) throw AppProfileException("The profile of $packageName on $serial was not started")
        try {
            val endedBeforeStop =
                when (config) {
                    is AppProfileConfig.CpuSampling -> stopSimpleperf()
                    is AppProfileConfig.MethodTrace -> stopMethodTrace()
                }
            val size = host.guard { adb.files.fileInfo(serial, path) }?.sizeBytes ?: 0L
            if (size <= 0) throw AppProfileException("No profile of $packageName was written on $serial: ${profilerOutput().ifBlank { "no output" }}")
            if (size > DeviceFiles.MAX_FILE_BYTES) {
                throw AppProfileException("The profile on $serial is $size bytes, more than ${DeviceFiles.MAX_FILE_BYTES}")
            }
            host.guard { adb.files.pull(serial, path, target) }
            return AppProfileFile(startedNs, now(), size, endedBeforeStop, profilerOutput(), format)
        } finally {
            close()
        }
    }

    /** SIGINT, so simpleperf writes its file, unless it already ended; true when it had. */
    private suspend fun stopSimpleperf(): Boolean {
        val running = checkNotNull(synchronized(lock) { process })
        val endedBeforeStop = !running.isAlive
        if (!endedBeforeStop) {
            val target = shellPid ?: throw AppProfileException("simpleperf on $serial never reported its pid")
            host.guard { adb.signal(serial, target, "INT") }
        }
        val exited = withContext(Dispatchers.IO) { running.waitFor(WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
        if (!exited) throw AppProfileException("simpleperf on $serial did not finish writing the profile within ${WRITE_TIMEOUT_MS}ms")
        withContext(Dispatchers.IO) { readers.forEach { it.join(JOIN_MS) } }
        if (running.exitValue() != 0) {
            val said = profilerOutput()
            throw AppProfileException("simpleperf failed on $serial: ${AppProfiles.failure(said) ?: said.ifBlank { "exit ${running.exitValue()}" }}")
        }
        return endedBeforeStop
    }

    /**
     * `am profile stop`, then waits until the file has a size that holds for [SETTLE_MS]. ART
     * keeps a sampled trace in the app's memory, so a process that ended first wrote nothing.
     */
    private suspend fun stopMethodTrace(): Boolean {
        if (pid !in host.guard { adb.processIds(serial, packageName) }) {
            throw AppProfileException("$packageName (pid $pid) ended on $serial before the method trace was stopped; ART wrote no trace")
        }
        tracing = false
        val result = host.guard { adb.profiling.stopMethodTrace(serial, pid) }
        append(result.output)
        val refusal = AppProfiles.failure(result.output)
        if (result.exitCode != 0 || refusal != null) {
            throw AppProfileException("Android did not stop the method trace of $packageName (pid $pid) on $serial: ${refusal ?: result.output.take(500)}")
        }
        val deadline = System.nanoTime() + WRITE_TIMEOUT_MS * 1_000_000
        var last = -1L
        var since = System.nanoTime()
        while (true) {
            val size = host.guard { adb.files.fileInfo(serial, path) }?.sizeBytes ?: 0L
            if (size != last) {
                last = size
                since = System.nanoTime()
            } else if (size > 0 && System.nanoTime() - since >= SETTLE_MS * 1_000_000) {
                return false
            }
            if (System.nanoTime() >= deadline) throw AppProfileException("The method trace on $serial was still being written after ${WRITE_TIMEOUT_MS}ms")
            delay(SETTLE_POLL_MS)
        }
    }

    /**
     * Ends the profiler without keeping its profile and removes the device file; idempotent,
     * never throws. Raw ADB, bounded: it runs while the session closes.
     */
    suspend fun close() = withContext(NonCancellable) { closeNow() }

    private suspend fun closeNow() {
        val running = synchronized(lock) { process.also { process = null } }
        val remove = synchronized(lock) { journaled.also { journaled = false } }
        withTimeoutOrNull(CLOSE_TIMEOUT_MS) {
            runCatching {
                val target = shellPid
                if (running != null && running.isAlive && target != null) adb.signal(serial, target, "INT")
                if (tracing) {
                    tracing = false
                    adb.profiling.stopMethodTrace(serial, pid)
                }
            }
        }
        if (running != null) {
            withContext(Dispatchers.IO) {
                if (!running.waitFor(JOIN_MS, TimeUnit.MILLISECONDS)) running.destroyForcibly()
                readers.forEach { it.join(JOIN_MS) }
            }
        }
        if (remove) withTimeoutOrNull(CLOSE_TIMEOUT_MS) { runCatching { adb.state.write(serial, fileKey, null) } }
    }

    companion object {
        const val MAX_OUTPUT_CHARS = 16_384
        const val START_TIMEOUT_MS = 15_000L
        const val WRITE_TIMEOUT_MS = 120_000L
        const val CLOSE_TIMEOUT_MS = 10_000L
        const val SETTLE_MS = 500L
        const val JOIN_MS = 2_000L
        const val POLL_MS = 50L
        private const val SETTLE_POLL_MS = 100L
    }
}
