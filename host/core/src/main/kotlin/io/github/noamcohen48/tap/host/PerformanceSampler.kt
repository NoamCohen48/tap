package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.DeviceClockMapping
import io.github.noamcohen48.tap.api.v1.DisplayRefresh
import io.github.noamcohen48.tap.api.v1.FrameCounters
import io.github.noamcohen48.tap.api.v1.FrameTiming
import io.github.noamcohen48.tap.api.v1.MemorySample
import io.github.noamcohen48.tap.api.v1.PerformanceCapture
import io.github.noamcohen48.tap.api.v1.PerformanceEvent
import io.github.noamcohen48.tap.api.v1.PerformanceEventKind
import io.github.noamcohen48.tap.api.v1.PerformanceSource
import io.github.noamcohen48.tap.api.v1.ProcessSample
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** A capture the caller asked for wrongly or at the wrong time; never a device failure. */
class PerformanceCaptureException(
    message: String,
    cause: Throwable? = null,
) : TapHostException(message, cause)

/** What one capture samples, already validated by the caller. */
data class PerformanceOptions(
    val frames: Boolean,
    val frameIntervalMs: Long = DEFAULT_FRAME_INTERVAL_MS,
    /** 0 = no memory samples. */
    val memoryIntervalMs: Long = 0,
    /** 0 = no process samples. */
    val processIntervalMs: Long = 0,
    val maxSeconds: Int = DEFAULT_MAX_SECONDS,
    val maxFrames: Int = MAX_FRAMES,
    val maxMemorySamples: Int = MAX_MEMORY_SAMPLES,
    val maxProcessSamples: Int = MAX_PROCESS_SAMPLES,
) {
    init {
        require(frames || memoryIntervalMs > 0 || processIntervalMs > 0) { "Nothing to sample" }
    }

    companion object {
        const val DEFAULT_FRAME_INTERVAL_MS = 500L
        const val DEFAULT_MAX_SECONDS = 600
        const val MAX_SECONDS = 3_600
        const val MIN_FRAME_INTERVAL_MS = 100L
        const val MAX_FRAME_INTERVAL_MS = 2_000L
        const val MIN_MEMORY_INTERVAL_MS = 250L
        const val MIN_PROCESS_INTERVAL_MS = 50L
        const val MAX_SAMPLE_INTERVAL_MS = 60_000L

        /** About 28 minutes at 60 Hz; a frame is ~150 bytes on the wire. */
        const val MAX_FRAMES = 100_000
        const val MAX_MEMORY_SAMPLES = 20_000
        const val MAX_PROCESS_SAMPLES = 100_000
    }
}

/**
 * One performance capture of [packageName]'s main process on [serial]: up to three long-lived
 * `adb shell` loops ([AdbProfiling.startPerformanceLoop]) that only read (`dumpsys gfxinfo framestats`,
 * `dumpsys meminfo`, `/proc`), each parsed on its own reader thread as its output arrives. No
 * device state changes and nothing is journaled: a loop left behind by a dead daemon only reads,
 * and ends by itself after its iterations.
 *
 * Every sample is stamped with [now] (the daemon's [MediaClock]) when its read reached the host.
 * Frame timestamps are the device's CLOCK_MONOTONIC; [deviceClock] reads that clock through the
 * driver (`DeviceInfo.monotonic_ns`) at start and stop, and the best reading (smallest round trip)
 * maps them onto [now]'s clock.
 *
 * Android keeps only the latest frames of each window, so frames are read every
 * `frameIntervalMs` and merged by (pid, window, intended vsync); two reads of a window that share
 * no frame are reported as FRAMES_MAYBE_MISSED. A frame is kept once it completed. A process that dies is reported and its
 * successor (a new pid) followed.
 */
class PerformanceSampler(
    private val adb: Adb,
    private val serial: String,
    val packageName: String,
    private val options: PerformanceOptions,
    private val deviceClock: suspend () -> Long?,
    private val now: () -> Long = MediaClock::nowNs,
    private val log: (String) -> Unit = {},
) {
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loops = mutableListOf<Loop>()
    private val clock = DeviceClockReadings(deviceClock, now)
    private var closed = false

    // Collected state, guarded by [lock].
    private val windows = mutableListOf<String>()
    private val windowIndex = HashMap<String, Int>()
    private val frames = HashMap<FrameKey, FrameTiming.Builder>()

    /** The keys of [frames] in the order they were first read. */
    private val frameOrder = mutableListOf<FrameKey>()
    private val baseline = HashSet<FrameKey>()
    private val lastRead = HashMap<Pair<Int, Int>, LongRange>()
    private val firstCounters = LinkedHashMap<Int, FrameCounters>()
    private val lastCounters = HashMap<Int, FrameCounters>()
    private val memory = mutableListOf<MemorySample>()
    private val process = mutableListOf<ProcessSample>()
    private val events = mutableListOf<PerformanceEvent>()
    private val refresh = mutableListOf<DisplayRefresh>()
    private val limited = HashSet<PerformanceSource>()
    private var currentPid: Int? = null
    private var pidSeen = false

    @Volatile var startedNs: Long = 0
        private set

    /** When sampling was over and everything read was in; null while it may still grow. */
    private var finishedNs: Long? = null

    private data class FrameKey(
        val pid: Int,
        val window: Int,
        val intendedVsyncNs: Long,
    )

    /**
     * Reads the device clock, takes the baseline frame read and starts the loops. On failure
     * everything started is stopped again.
     */
    suspend fun start(): Long {
        try {
            clock.readStart()
            if (options.frames) readRefresh()
            startedNs = now()
            if (options.frames) {
                val output = adb.profiling.gfxinfoFramestats(serial, packageName)
                synchronized(lock) { frameRead(output, now(), baseline = true) }
            }
            synchronized(lock) {
                if (closed) throw PerformanceCaptureException("The performance capture on $serial was closed")
                if (options.frames) loops += Loop(PerformanceLoop.FRAMES, PerformanceSource.PERFORMANCE_SOURCE_FRAMES, options.frameIntervalMs)
                if (options.memoryIntervalMs > 0) {
                    loops += Loop(PerformanceLoop.MEMORY, PerformanceSource.PERFORMANCE_SOURCE_MEMORY, options.memoryIntervalMs)
                }
                if (options.processIntervalMs > 0) {
                    loops += Loop(PerformanceLoop.PROCESS, PerformanceSource.PERFORMANCE_SOURCE_PROCESS, options.processIntervalMs)
                }
                loops.forEach { it.start() }
            }
            scope.launch {
                delay(options.maxSeconds * 1_000L)
                val at = now()
                synchronized(lock) {
                    loops.forEach { loop ->
                        limit(loop.source, at, "max_seconds (${options.maxSeconds}) reached")
                        loop.kill()
                    }
                }
            }
            return startedNs
        } catch (error: Throwable) {
            close()
            if (error is CancellationException || error is TapHostException) throw error
            throw PerformanceCaptureException("Cannot start the performance capture on $serial: ${error.message}", error)
        }
    }

    /**
     * Stops the loops, takes one last frame read (so frames up to this call are in), reads the
     * device clock again and returns everything collected.
     */
    suspend fun stop(): PerformanceCapture {
        val stoppedNs = now()
        withContext(Dispatchers.IO) { stopLoops() }
        if (options.frames && PerformanceSource.PERFORMANCE_SOURCE_FRAMES !in synchronized(lock) { limited }) {
            val output = runCatching { adb.profiling.gfxinfoFramestats(serial, packageName) }
            synchronized(lock) {
                output
                    .onSuccess { frameRead(it, now(), baseline = false) }
                    .onFailure {
                        if (it is CancellationException) throw it
                        event(PerformanceEventKind.PERFORMANCE_EVENT_READ_FAILED, PerformanceSource.PERFORMANCE_SOURCE_FRAMES, now(), 0,
                            "last frame read failed: ${it.message}")
                    }
            }
        }
        runCatching { clock.read() }.onFailure { if (it is CancellationException) throw it }
        if (options.frames) readRefresh()
        val finishedNs = now()
        val capture = synchronized(lock) { build(stoppedNs, finishedNs).also { this.finishedNs = finishedNs } }
        close()
        return capture
    }

    /** One read of the display's refresh period; a failed read is left out. */
    private suspend fun readRefresh() {
        val period =
            try {
                adb.profiling.refreshPeriodNs(serial)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            } ?: return
        val sample = DisplayRefresh.newBuilder().setHostMonotonicNs(now()).setRefreshPeriodNs(period).build()
        synchronized(lock) { refresh += sample }
    }

    /** Ends the loops and the timer; idempotent, never throws. */
    fun close() {
        synchronized(lock) { closed = true }
        scope.cancel()
        stopLoops()
        synchronized(lock) { if (finishedNs == null) finishedNs = now() }
    }

    /**
     * Follows the capture while it runs, without changing it: every [read] returns the samples
     * read since the previous one, as a [PerformanceCapture] holding only those.
     */
    inner class Reader {
        private var frame = 0
        private var memoryAt = 0
        private var processAt = 0
        private var eventAt = 0
        private var refreshAt = 0
        private var opened = false

        /** Whether the last [read] returned the end of a finished capture. */
        var finished = false
            private set

        /** Null when nothing is new since the first read; at most [limit] samples of each kind. */
        fun read(limit: Int = READ_LIMIT): PerformanceCapture? =
            synchronized(lock) {
                if (finished) return null
                val mapping = clock.mapping()
                val startDevice = mapping?.let { startedNs + it.deviceMinusHostNs }
                val keys = frameOrder.next(frame, limit)
                val newMemory = memory.next(memoryAt, limit)
                val newProcess = process.next(processAt, limit)
                val newEvents = events.next(eventAt, limit)
                val newRefresh = refresh.next(refreshAt, limit)
                frame += keys.size
                memoryAt += newMemory.size
                processAt += newProcess.size
                eventAt += newEvents.size
                refreshAt += newRefresh.size
                finished = finishedNs != null && frame == frameOrder.size && memoryAt == memory.size &&
                    processAt == process.size && eventAt == events.size && refreshAt == refresh.size
                val nothing = keys.isEmpty() && newMemory.isEmpty() && newProcess.isEmpty() && newEvents.isEmpty() && newRefresh.isEmpty()
                if (nothing && opened && !finished) return null
                opened = true
                PerformanceCapture
                    .newBuilder()
                    .setClockId(MediaClock.id)
                    .setPackageName(packageName)
                    .setStartedMonotonicNs(startedNs)
                    .setFinishedMonotonicNs(if (finished) finishedNs!! else 0)
                    .addAllFrames(
                        keys
                            .filter { if (startDevice == null) it !in baseline else it.intendedVsyncNs >= startDevice }
                            .map { key -> onHostClock(frames.getValue(key), mapping) },
                    ).addAllWindows(windows)
                    .addAllMemory(newMemory)
                    .addAllProcess(newProcess)
                    .addAllEvents(newEvents)
                    .addAllDisplayRefresh(newRefresh)
                    .apply { mapping?.let { deviceClock = it.toBuilder().clearDriftNs().build() } }
                    .build()
            }

        private fun <T> List<T>.next(
            from: Int,
            limit: Int,
        ): List<T> = subList(from, minOf(size, from + limit)).toList()
    }

    private fun onHostClock(
        frame: FrameTiming.Builder,
        mapping: DeviceClockMapping?,
    ): FrameTiming = frame.apply { mapping?.let { hostMonotonicNs = intendedVsyncNs - it.deviceMinusHostNs } }.build()

    private fun stopLoops() {
        val running = synchronized(lock) { loops.toList() }
        running.forEach { it.kill() }
        running.forEach { it.join() }
    }

    /** Must hold [lock]. */
    private fun build(
        stoppedNs: Long,
        finishedNs: Long,
    ): PerformanceCapture {
        val mapping = clock.mapping()
        val startDevice = mapping?.let { startedNs + it.deviceMinusHostNs }
        val stopDevice = mapping?.let { stoppedNs + it.deviceMinusHostNs }
        val kept =
            frames
                .filter { (key, frame) ->
                    if (startDevice == null || stopDevice == null) {
                        key !in baseline
                    } else {
                        frame.intendedVsyncNs in startDevice..stopDevice
                    }
                }.values
                .sortedWith(compareBy({ it.intendedVsyncNs }, { it.pid }, { it.window }))
                .map { onHostClock(it, mapping) }
        val counters = firstCounters.flatMap { (pid, first) -> listOfNotNull(first, lastCounters[pid]?.takeIf { it !== first }) }
        return PerformanceCapture
            .newBuilder()
            .setClockId(MediaClock.id)
            .setPackageName(packageName)
            .setStartedMonotonicNs(startedNs)
            .setFinishedMonotonicNs(finishedNs)
            .addAllFrames(kept)
            .addAllWindows(windows)
            .addAllFrameCounters(counters)
            .addAllMemory(memory)
            .addAllProcess(process)
            .addAllEvents(events.sortedBy { it.hostMonotonicNs })
            .addAllDisplayRefresh(refresh)
            .apply { mapping?.let { deviceClock = it } }
            .build()
    }

    // ---- Collection (all under [lock]) ----

    private fun event(
        kind: PerformanceEventKind,
        source: PerformanceSource,
        at: Long,
        pid: Int,
        detail: String,
    ) {
        events +=
            PerformanceEvent
                .newBuilder()
                .setKind(kind)
                .setSource(source)
                .setHostMonotonicNs(at)
                .setPid(pid)
                .setDetail(detail)
                .build()
    }

    private fun limit(
        source: PerformanceSource,
        at: Long,
        why: String,
    ) {
        if (limited.add(source)) event(PerformanceEventKind.PERFORMANCE_EVENT_LIMIT_REACHED, source, at, 0, why)
    }

    /** A read saw [pid] (null: no process of the package). */
    private fun observe(
        pid: Int?,
        source: PerformanceSource,
        at: Long,
    ) {
        if (pidSeen && pid == currentPid) return
        if (pid == null) {
            if (pidSeen && currentPid != null) {
                event(PerformanceEventKind.PERFORMANCE_EVENT_PROCESS_GONE, source, at, currentPid!!, "no $packageName process")
            } else if (!pidSeen) {
                event(PerformanceEventKind.PERFORMANCE_EVENT_PROCESS_GONE, source, at, 0, "no $packageName process yet")
            }
        } else {
            event(PerformanceEventKind.PERFORMANCE_EVENT_PROCESS_STARTED, source, at, pid, "$packageName pid $pid")
        }
        pidSeen = true
        currentPid = pid
    }

    private fun window(name: String): Int =
        windowIndex.getOrPut(name) {
            windows += name
            windows.size - 1
        }

    private fun frameRead(
        output: String,
        at: Long,
        baseline: Boolean,
    ) {
        val source = PerformanceSource.PERFORMANCE_SOURCE_FRAMES
        val processes = GfxinfoParser.parse(output)
        if (processes.isEmpty()) {
            observe(null, source, at)
            return
        }
        for (gfx in processes) {
            observe(gfx.pid, source, at)
            val counters =
                FrameCounters
                    .newBuilder()
                    .setPid(gfx.pid)
                    .setHostMonotonicNs(at)
                    .putAllFields(gfx.summary)
                    .apply {
                        GfxinfoParser.count(gfx.summary["Total frames rendered"])?.let { totalFrames = it }
                        GfxinfoParser.count(gfx.summary["Janky frames"])?.let { jankyFrames = it }
                    }.build()
            firstCounters.putIfAbsent(gfx.pid, counters)
            lastCounters[gfx.pid] = counters
            for (table in gfx.windows) {
                if (table.frames.isEmpty()) continue
                val index = window(table.name)
                val range = table.frames.minOf { it.getValue("IntendedVsync") }..table.frames.maxOf { it.getValue("IntendedVsync") }
                val previous = lastRead[gfx.pid to index]
                if (!baseline && previous != null && range.first > previous.last) {
                    event(
                        PerformanceEventKind.PERFORMANCE_EVENT_FRAMES_MAYBE_MISSED,
                        source,
                        at,
                        gfx.pid,
                        "${table.name}: the previous read ended at ${previous.last}, this one starts at ${range.first} (device ns)",
                    )
                }
                lastRead[gfx.pid to index] = range
                for (row in table.frames) {
                    val key = FrameKey(gfx.pid, index, row.getValue("IntendedVsync"))
                    if (baseline) this.baseline += key
                    // Android fills a row while it draws the frame, over the values of an older one: until
                    // the frame completes, that column and others are the older frame's (or 0). A later
                    // read has the whole row; a frame Android skipped never completes.
                    if (row.getValue("FrameCompleted") < key.intendedVsyncNs) continue
                    if (key !in frames && frames.size >= options.maxFrames) {
                        limit(source, at, "${options.maxFrames} frames")
                        loops.firstOrNull { it.source == source }?.kill()
                        continue
                    }
                    if (key !in frames) frameOrder += key
                    // A later read may complete a row (present time arrives after the frame): keep the latest.
                    frames[key] = GfxinfoParser.timing(row).setPid(gfx.pid).setWindow(index)
                }
            }
        }
    }

    private fun memoryRead(
        output: String,
        pid: Int?,
        at: Long,
    ) {
        val source = PerformanceSource.PERFORMANCE_SOURCE_MEMORY
        if (pid == null) return observe(null, source, at)
        val sample = MeminfoParser.parse(output)
        if (sample == null) {
            if (gone(output)) return observe(null, source, at)
            return event(PerformanceEventKind.PERFORMANCE_EVENT_READ_FAILED, source, at, pid, "meminfo: ${excerpt(output)}")
        }
        observe(sample.pid, source, at)
        if (memory.size >= options.maxMemorySamples) {
            limit(source, at, "${options.maxMemorySamples} memory samples")
            loops.firstOrNull { it.source == source }?.kill()
            return
        }
        memory += sample.setHostMonotonicNs(at).build()
    }

    private fun processRead(
        output: String,
        pid: Int?,
        at: Long,
    ) {
        val source = PerformanceSource.PERFORMANCE_SOURCE_PROCESS
        if (pid == null) return observe(null, source, at)
        val sample = ProcStatParser.parse(output, ticksPerSecond)
        if (sample == null) {
            if (gone(output)) return observe(null, source, at)
            return event(PerformanceEventKind.PERFORMANCE_EVENT_READ_FAILED, source, at, pid, "/proc: ${excerpt(output)}")
        }
        observe(sample.pid, source, at)
        if (process.size >= options.maxProcessSamples) {
            limit(source, at, "${options.maxProcessSamples} process samples")
            loops.firstOrNull { it.source == source }?.kill()
            return
        }
        process += sample.setHostMonotonicNs(at).build()
    }

    /** The device's USER_HZ, from the process loop's first line; Android's 100 until then. */
    @Volatile private var ticksPerSecond = ProcStatParser.DEFAULT_TICKS_PER_SECOND

    /** The process died between `pidof` and the read. */
    private fun gone(output: String) = "No such file or directory" in output || "No process found" in output

    private fun excerpt(output: String) = output.trim().lineSequence().firstOrNull().orEmpty().take(200)

    /** One `adb shell` loop and the thread reading it. */
    private inner class Loop(
        private val kind: PerformanceLoop,
        val source: PerformanceSource,
        private val intervalMs: Long,
    ) {
        /** Enough reads to outlast max_seconds even if every read took no time. */
        private val iterations = options.maxSeconds * 1_000L / intervalMs + 2

        @Volatile private var child: Process? = null

        @Volatile private var killed = false
        private val reader = thread(start = false, isDaemon = true, name = "tap-performance-${kind.name.lowercase()}-$serial", block = ::run)

        fun start() {
            child = adb.profiling.startPerformanceLoop(serial, packageName, kind, intervalMs, iterations)
            reader.start()
        }

        fun kill() {
            killed = true
            child?.let { process ->
                runCatching {
                    process.destroy()
                    if (!process.waitFor(REAP_MS, TimeUnit.MILLISECONDS)) process.destroyForcibly()
                }
            }
        }

        fun join() {
            if (reader.isAlive) runCatching { reader.join(JOIN_MS) }
        }

        private fun run() {
            val process = child ?: return
            var noise: String? = null
            var block: StringBuilder? = null
            var blockPid: Int? = null
            var blockAt = 0L
            var last = -1L
            try {
                process.inputStream.bufferedReader().use { output ->
                    while (true) {
                        val line = output.readLine() ?: break
                        when {
                            line.startsWith("@@TAP-END ") -> {
                                val text = block ?: continue
                                last = line.removePrefix("@@TAP-END ").trim().toLongOrNull() ?: last
                                block = null
                                synchronized(lock) {
                                    if (source in limited) return@synchronized
                                    when (kind) {
                                        PerformanceLoop.FRAMES -> frameRead(text.toString(), blockAt, baseline = false)
                                        PerformanceLoop.MEMORY -> memoryRead(text.toString(), blockPid, blockAt)
                                        PerformanceLoop.PROCESS -> processRead(text.toString(), blockPid, blockAt)
                                    }
                                }
                            }

                            block == null && line.startsWith("@@TAP-HZ") -> {
                                line.removePrefix("@@TAP-HZ").trim().toIntOrNull()?.takeIf { it in 1..10_000 }?.let { ticksPerSecond = it }
                            }

                            line.startsWith("@@TAP ") -> {
                                blockAt = now()
                                val parts = line.removePrefix("@@TAP ").trim().split(' ')
                                blockPid = parts.getOrNull(1)?.toIntOrNull()
                                block = StringBuilder()
                            }

                            block != null -> block!!.append(line).append('\n')

                            line.isNotBlank() -> noise = line.trim()
                        }
                    }
                }
            } catch (error: Exception) {
                if (!killed) noise = "the sampler could not be read: ${error.message ?: error}"
            }
            if (killed) return
            val at = now()
            synchronized(lock) {
                if (last >= iterations - 1) {
                    limit(source, at, "max_seconds (${options.maxSeconds}) reached")
                } else {
                    event(PerformanceEventKind.PERFORMANCE_EVENT_READ_FAILED, source, at, 0, "sampler ended" + (noise?.let { ": $it" } ?: ""))
                    log("performance ${kind.name.lowercase()} sampler on $serial ended early" + (noise?.let { ": $it" } ?: ""))
                }
            }
        }
    }

    private companion object {
        const val REAP_MS = 2_000L
        const val JOIN_MS = 2_000L

        /** Samples of a kind in one [Reader.read]; a frame is ~150 bytes, a memory sample under 1 KB. */
        const val READ_LIMIT = 2_000
    }
}
