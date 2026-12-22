package io.github.noamcohen48.tap.sdk

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import io.github.noamcohen48.tap.api.v1.DeviceClockMapping as ProtoDeviceClockMapping
import io.github.noamcohen48.tap.api.v1.LaunchTiming as ProtoLaunchTiming
import io.github.noamcohen48.tap.api.v1.PerformanceCapture as ProtoPerformanceCapture

/**
 * Android's own timing of one `am start -W` ([App.launch], [App.foreground], [App.coldLaunch]),
 * plus when the call ran on the server's clock ([clockId]).
 *
 * [totalTime] is the time until the launched activity first drew (the same value as logcat's
 * `Displayed` line); [waitTime] adds the time `am` itself spent. Android prints no [totalTime]
 * when no window was drawn (the activity was already in front), [launchState] (`COLD`, `WARM`,
 * `HOT`, `RELAUNCH`) only on Android 10+, and [thisTime] only before Android 10.
 */
data class LaunchTiming(
    /** `ok`, `timeout`, ... as `am` printed it; empty when it printed none. */
    val status: String,
    val launchState: String?,
    val totalTime: Duration?,
    val waitTime: Duration?,
    val thisTime: Duration?,
    val clockId: String,
    val startedMonotonicNs: Long,
    val finishedMonotonicNs: Long,
)

internal fun ProtoLaunchTiming.toModel(): LaunchTiming =
    LaunchTiming(
        status = status,
        launchState = launchState.takeIf { hasLaunchState() },
        totalTime = totalTimeMs.takeIf { hasTotalTimeMs() }?.milliseconds,
        waitTime = waitTimeMs.takeIf { hasWaitTimeMs() }?.milliseconds,
        thisTime = thisTimeMs.takeIf { hasThisTimeMs() }?.milliseconds,
        clockId = clockId,
        startedMonotonicNs = startedMonotonicNs,
        finishedMonotonicNs = finishedMonotonicNs,
    )

/**
 * One frame the app drew, from `dumpsys gfxinfo <package> framestats`. Timestamps are the
 * device's CLOCK_MONOTONIC in nanoseconds; [hostMonotonicNs] is [intendedVsyncNs] on the
 * capture's clock when the device clock could be mapped. Fields an Android version does not print
 * are null.
 */
data class FrameTiming(
    val pid: Int,
    /** The window that drew it ([PerformanceCapture.windows]). */
    val window: String,
    /** Nonzero: Android leaves the frame out of its own statistics (first frame, resize, ...). */
    val flags: Long,
    val intendedVsyncNs: Long,
    val vsyncNs: Long,
    val handleInputStartNs: Long,
    val animationStartNs: Long,
    val performTraversalsStartNs: Long,
    val drawStartNs: Long,
    val syncQueuedNs: Long,
    val syncStartNs: Long,
    val issueDrawCommandsStartNs: Long,
    val swapBuffersNs: Long,
    val frameCompletedNs: Long,
    val oldestInputEventNs: Long?,
    val newestInputEventNs: Long?,
    val frameDeadlineNs: Long?,
    val gpuCompletedNs: Long?,
    val swapBuffersCompletedNs: Long?,
    val displayPresentTimeNs: Long?,
    val dequeueBufferDurationNs: Long?,
    val queueBufferDurationNs: Long?,
    val commandSubmissionCompletedNs: Long?,
    val vsyncId: Long?,
    val inputEventId: Long?,
    val frameStartNs: Long?,
    val frameIntervalNs: Long?,
    val hostMonotonicNs: Long?,
) {
    /** From the frame's intended vsync to the render thread finishing it (`FrameCompleted - IntendedVsync`). */
    val duration: Duration get() = (frameCompletedNs - intendedVsyncNs).nanoseconds
}

/** gfxinfo's own counters for one process at one read, counted since the process started. */
data class FrameCounters(
    val pid: Int,
    val hostMonotonicNs: Long,
    val totalFrames: Long,
    val jankyFrames: Long,
    /** Every summary line as Android printed it; labels vary with the Android version. */
    val fields: Map<String, String>,
)

/**
 * One `dumpsys meminfo <pid>` App Summary, in kilobytes. Rows the Android version does not print
 * are null (RSS needs Android 11+). [fields] holds every row read, PSS rows as `"<row> Pss"` and RSS
 * rows as `"<row> Rss"`, plus the totals and object counts.
 */
data class MemorySample(
    val hostMonotonicNs: Long,
    val pid: Int,
    val javaHeapKb: Long?,
    val nativeHeapKb: Long?,
    val codeKb: Long?,
    val stackKb: Long?,
    val graphicsKb: Long?,
    val privateOtherKb: Long?,
    val systemKb: Long?,
    val totalPssKb: Long?,
    val totalSwapPssKb: Long?,
    val totalRssKb: Long?,
    val views: Long?,
    val viewRoots: Long?,
    val appContexts: Long?,
    val activities: Long?,
    val fields: Map<String, Long>,
)

/** One `/proc/<pid>/stat` + `status` read: cumulative CPU ticks, threads and resident memory. */
data class ProcessSample(
    val hostMonotonicNs: Long,
    val pid: Int,
    val userTicks: Long,
    val systemTicks: Long,
    val ticksPerSecond: Int,
    val threads: Int,
    val rssKb: Long,
    val rssAnonKb: Long?,
    val rssFileKb: Long?,
    val rssShmemKb: Long?,
    val swapKb: Long?,
)

/** CPU use of one process between two consecutive [ProcessSample]s, in percent of one core. */
data class CpuUsage(
    val pid: Int,
    val fromMonotonicNs: Long,
    val toMonotonicNs: Long,
    val percent: Double,
)

/** What happened to a [PerformanceEvent]'s source. */
enum class PerformanceEventKind {
    /** A process of the package appeared (the first one seen, or a new pid after a restart). */
    PROCESS_STARTED,

    /** A read found no process of the package. */
    PROCESS_GONE,

    /** Two frame reads of a window shared no frame: frames between them may be missing. */
    FRAMES_MAYBE_MISSED,

    /** A read failed or its sampler ended early; the source may have stopped. */
    READ_FAILED,

    /** The source stopped at a sample limit or `maxDuration`. */
    LIMIT_REACHED,

    /** A kind this client does not know (a newer server). */
    UNKNOWN,
}

/** Which sampler a [PerformanceEvent] comes from. */
enum class PerformanceSource { FRAMES, MEMORY, PROCESS, UNKNOWN }

/**
 * Something about a capture's sources that the samples alone do not show, at [hostMonotonicNs]
 * on the capture's clock. [detail] is for people (for example the failing read's output).
 */
data class PerformanceEvent(
    val kind: PerformanceEventKind,
    val source: PerformanceSource,
    val hostMonotonicNs: Long,
    /** The process concerned; 0 when none. */
    val pid: Int,
    val detail: String,
)

/**
 * How the device's CLOCK_MONOTONIC maps onto the capture's clock: `host = device -
 * deviceMinusHostNs`, within [uncertaintyNs]. [driftNs] is how much the offset moved between the
 * start and the stop of the capture, when both were measured.
 */
data class DeviceClockMapping(
    val deviceMinusHostNs: Long,
    val uncertaintyNs: Long,
    val driftNs: Long?,
)

/** Percentiles of a set of frame durations ([PerformanceCapture.frameSummary]). */
data class FrameSummary(
    val count: Int,
    val p50: Duration,
    val p90: Duration,
    val p95: Duration,
    val p99: Duration,
    val max: Duration,
)

/**
 * What one performance capture ([Device.stopPerformanceCapture]) collected about one package.
 * Every `*MonotonicNs` value is on the server clock [clockId], the same clock as event-log
 * entries, recording timelines and [LaunchTiming], so a capture can be sliced per step with
 * [between]. Tap reports what Android printed: what counts as slow is the caller's decision.
 */
data class PerformanceCapture(
    val clockId: String,
    val attachedDeviceId: String,
    val packageName: String,
    val startedMonotonicNs: Long,
    val finishedMonotonicNs: Long,
    val frames: List<FrameTiming>,
    val windows: List<String>,
    val frameCounters: List<FrameCounters>,
    val memory: List<MemorySample>,
    val process: List<ProcessSample>,
    val events: List<PerformanceEvent>,
    /** Null when the device clock could not be read: frames then have no host time. */
    val deviceClock: DeviceClockMapping?,
    /**
     * The display's refresh period when the frame capture started and when it stopped, so a
     * frame's [FrameTiming.duration] can be read in vsyncs. Empty without frames or when the read
     * failed. On Android 12+ each frame also carries its own [FrameTiming.frameIntervalNs].
     */
    val displayRefresh: List<DisplayRefresh> = emptyList(),
) {
    /**
     * The samples taken in `[startNs, endNs]` on [clockId]. Frames are kept by their host time,
     * so frames without one (no [deviceClock]) are dropped.
     */
    fun between(
        startNs: Long,
        endNs: Long,
    ): PerformanceCapture {
        val range = startNs..endNs
        return copy(
            startedMonotonicNs = maxOf(startedMonotonicNs, startNs),
            finishedMonotonicNs = minOf(finishedMonotonicNs, endNs),
            frames = frames.filter { it.hostMonotonicNs != null && it.hostMonotonicNs in range },
            frameCounters = frameCounters.filter { it.hostMonotonicNs in range },
            memory = memory.filter { it.hostMonotonicNs in range },
            process = process.filter { it.hostMonotonicNs in range },
            events = events.filter { it.hostMonotonicNs in range },
        )
    }

    /** Frames whose [FrameTiming.duration] exceeds [threshold], flagged frames included only on request. */
    fun framesOver(
        threshold: Duration,
        includeFlagged: Boolean = false,
    ): List<FrameTiming> = frames.filter { (includeFlagged || it.flags == 0L) && it.duration > threshold }

    /**
     * Nearest-rank percentiles of [FrameTiming.duration]; frames with nonzero flags are left out
     * unless [includeFlagged], as Android's own statistics do. Null without frames.
     */
    fun frameSummary(includeFlagged: Boolean = false): FrameSummary? {
        val durations = frames.filter { includeFlagged || it.flags == 0L }.map { it.duration }.sorted()
        if (durations.isEmpty()) return null

        fun rank(p: Int) = durations[((p * durations.size + 99) / 100 - 1).coerceIn(0, durations.size - 1)]
        return FrameSummary(durations.size, rank(50), rank(90), rank(95), rank(99), durations.last())
    }

    /** CPU use between consecutive [process] samples of the same pid. */
    fun cpuUsage(): List<CpuUsage> =
        process.zipWithNext().mapNotNull { (a, b) ->
            val elapsedNs = b.hostMonotonicNs - a.hostMonotonicNs
            if (a.pid != b.pid || elapsedNs <= 0 || b.ticksPerSecond <= 0) return@mapNotNull null
            val ticks = (b.userTicks + b.systemTicks) - (a.userTicks + a.systemTicks)
            val cpuNs = ticks * 1_000_000_000.0 / b.ticksPerSecond
            CpuUsage(b.pid, a.hostMonotonicNs, b.hostMonotonicNs, 100.0 * cpuNs / elapsedNs)
        }
}

internal fun ProtoPerformanceCapture.toModel(): PerformanceCapture {
    val windowNames = windowsList.toList()
    return PerformanceCapture(
        clockId = clockId,
        attachedDeviceId = attachedDeviceId,
        packageName = packageName,
        startedMonotonicNs = startedMonotonicNs,
        finishedMonotonicNs = finishedMonotonicNs,
        frames =
            framesList.map { f ->
                FrameTiming(
                    pid = f.pid,
                    window = windowNames.getOrElse(f.window) { "" },
                    flags = f.flags,
                    intendedVsyncNs = f.intendedVsyncNs,
                    vsyncNs = f.vsyncNs,
                    handleInputStartNs = f.handleInputStartNs,
                    animationStartNs = f.animationStartNs,
                    performTraversalsStartNs = f.performTraversalsStartNs,
                    drawStartNs = f.drawStartNs,
                    syncQueuedNs = f.syncQueuedNs,
                    syncStartNs = f.syncStartNs,
                    issueDrawCommandsStartNs = f.issueDrawCommandsStartNs,
                    swapBuffersNs = f.swapBuffersNs,
                    frameCompletedNs = f.frameCompletedNs,
                    oldestInputEventNs = f.oldestInputEventNs.takeIf { f.hasOldestInputEventNs() },
                    newestInputEventNs = f.newestInputEventNs.takeIf { f.hasNewestInputEventNs() },
                    frameDeadlineNs = f.frameDeadlineNs.takeIf { f.hasFrameDeadlineNs() },
                    gpuCompletedNs = f.gpuCompletedNs.takeIf { f.hasGpuCompletedNs() },
                    swapBuffersCompletedNs = f.swapBuffersCompletedNs.takeIf { f.hasSwapBuffersCompletedNs() },
                    displayPresentTimeNs = f.displayPresentTimeNs.takeIf { f.hasDisplayPresentTimeNs() },
                    dequeueBufferDurationNs = f.dequeueBufferDurationNs.takeIf { f.hasDequeueBufferDurationNs() },
                    queueBufferDurationNs = f.queueBufferDurationNs.takeIf { f.hasQueueBufferDurationNs() },
                    commandSubmissionCompletedNs = f.commandSubmissionCompletedNs.takeIf { f.hasCommandSubmissionCompletedNs() },
                    vsyncId = f.vsyncId.takeIf { f.hasVsyncId() },
                    inputEventId = f.inputEventId.takeIf { f.hasInputEventId() },
                    frameStartNs = f.frameStartNs.takeIf { f.hasFrameStartNs() },
                    frameIntervalNs = f.frameIntervalNs.takeIf { f.hasFrameIntervalNs() },
                    hostMonotonicNs = f.hostMonotonicNs.takeIf { f.hasHostMonotonicNs() },
                )
            },
        windows = windowNames,
        frameCounters = frameCountersList.map { FrameCounters(it.pid, it.hostMonotonicNs, it.totalFrames, it.jankyFrames, it.fieldsMap.toMap()) },
        memory =
            memoryList.map { m ->
                MemorySample(
                    hostMonotonicNs = m.hostMonotonicNs,
                    pid = m.pid,
                    javaHeapKb = m.javaHeapKb.takeIf { m.hasJavaHeapKb() },
                    nativeHeapKb = m.nativeHeapKb.takeIf { m.hasNativeHeapKb() },
                    codeKb = m.codeKb.takeIf { m.hasCodeKb() },
                    stackKb = m.stackKb.takeIf { m.hasStackKb() },
                    graphicsKb = m.graphicsKb.takeIf { m.hasGraphicsKb() },
                    privateOtherKb = m.privateOtherKb.takeIf { m.hasPrivateOtherKb() },
                    systemKb = m.systemKb.takeIf { m.hasSystemKb() },
                    totalPssKb = m.totalPssKb.takeIf { m.hasTotalPssKb() },
                    totalSwapPssKb = m.totalSwapPssKb.takeIf { m.hasTotalSwapPssKb() },
                    totalRssKb = m.totalRssKb.takeIf { m.hasTotalRssKb() },
                    views = m.views.takeIf { m.hasViews() },
                    viewRoots = m.viewRoots.takeIf { m.hasViewRoots() },
                    appContexts = m.appContexts.takeIf { m.hasAppContexts() },
                    activities = m.activities.takeIf { m.hasActivities() },
                    fields = m.fieldsMap.toMap(),
                )
            },
        process =
            processList.map { p ->
                ProcessSample(
                    hostMonotonicNs = p.hostMonotonicNs,
                    pid = p.pid,
                    userTicks = p.userTicks,
                    systemTicks = p.systemTicks,
                    ticksPerSecond = p.ticksPerSecond,
                    threads = p.threads,
                    rssKb = p.rssKb,
                    rssAnonKb = p.rssAnonKb.takeIf { p.hasRssAnonKb() },
                    rssFileKb = p.rssFileKb.takeIf { p.hasRssFileKb() },
                    rssShmemKb = p.rssShmemKb.takeIf { p.hasRssShmemKb() },
                    swapKb = p.swapKb.takeIf { p.hasSwapKb() },
                )
            },
        events =
            eventsList.map { e ->
                PerformanceEvent(
                    kind =
                        PerformanceEventKind.entries.firstOrNull { it.name == e.kind.name.removePrefix("PERFORMANCE_EVENT_") }
                            ?: PerformanceEventKind.UNKNOWN,
                    source =
                        PerformanceSource.entries.firstOrNull { it.name == e.source.name.removePrefix("PERFORMANCE_SOURCE_") }
                            ?: PerformanceSource.UNKNOWN,
                    hostMonotonicNs = e.hostMonotonicNs,
                    pid = e.pid,
                    detail = e.detail,
                )
            },
        deviceClock = if (hasDeviceClock()) deviceClock.toModel() else null,
        displayRefresh = displayRefreshList.map { DisplayRefresh(it.hostMonotonicNs, it.refreshPeriodNs) },
    )
}

private fun ProtoDeviceClockMapping.toModel() = DeviceClockMapping(deviceMinusHostNs, uncertaintyNs, driftNs.takeIf { hasDriftNs() })

/**
 * A Perfetto system trace saved by [Device.stopSystemTrace]: the trace file ([path], open it in
 * ui.perfetto.dev or Trace Processor) and what the server reported about it. Its timestamps are
 * the device's BOOTTIME; the trace's own clock snapshots relate them to CLOCK_MONOTONIC, which
 * [deviceClock] maps onto [clockId] (the clock of every other Tap timestamp).
 */
data class SystemTrace(
    val path: java.nio.file.Path,
    val clockId: String,
    /** When Start returned and when Stop had the trace written, on [clockId]. */
    val startedMonotonicNs: Long,
    val finishedMonotonicNs: Long,
    val sizeBytes: Long,
    /** Lowercase hex SHA-256 of the file, checked by the client. */
    val sha256: String,
    /** `perfetto-trace`. */
    val format: String,
    /** What perfetto printed: warnings about data sources it could not start, the bytes it wrote. */
    val perfettoOutput: String,
    /** True when the trace had already ended by itself (its duration) before Stop. */
    val endedBeforeStop: Boolean,
    val deviceClock: DeviceClockMapping?,
)

internal fun io.github.noamcohen48.tap.api.v1.SystemTraceResult.toModel(path: java.nio.file.Path): SystemTrace =
    SystemTrace(
        path = path,
        clockId = clockId,
        startedMonotonicNs = startedMonotonicNs,
        finishedMonotonicNs = finishedMonotonicNs,
        sizeBytes = sizeBytes,
        sha256 = sha256,
        format = format,
        perfettoOutput = perfettoOutput,
        endedBeforeStop = endedBeforeStop,
        deviceClock = if (hasDeviceClock()) deviceClock.toModel() else null,
    )

/** One read of the display's refresh period ([PerformanceCapture.displayRefresh]). */
data class DisplayRefresh(
    /** When it was read, on the capture's clock. */
    val hostMonotonicNs: Long,
    val refreshPeriodNs: Long,
) {
    /** The refresh rate in Hz (60.0 for a 16.67 ms period). */
    val refreshRateHz: Double get() = 1_000_000_000.0 / refreshPeriodNs
}

/** Which launch time Android logged ([LaunchReport.kind]). */
enum class LaunchReportKind {
    /** `Displayed`: the activity drew its first frame, however it was started. */
    DISPLAYED,

    /** `Fully drawn`: the app called `Activity.reportFullyDrawn()`. */
    FULLY_DRAWN,
}

/**
 * A launch time Android wrote to its log ([App.launchReports]): the activity manager's
 * `Displayed` or `Fully drawn` line for one activity of the app.
 */
data class LaunchReport(
    val kind: LaunchReportKind,
    val packageName: String,
    /** The activity as Android printed it: `.MainActivity` or a full class name. */
    val activity: String,
    /** Android's time from the launch to this report. */
    val duration: Duration,
    /** When Android logged it, on the device's CLOCK_MONOTONIC. */
    val deviceMonotonicNs: Long,
    /** The same time on the server clock ([LaunchTiming.clockId]); null when the device clock could not be read. */
    val hostMonotonicNs: Long?,
)

internal fun io.github.noamcohen48.tap.api.v1.LaunchReport.toModel(): LaunchReport? =
    LaunchReport(
        kind =
            when (kind) {
                io.github.noamcohen48.tap.api.v1.LaunchReportKind.LAUNCH_REPORT_KIND_DISPLAYED -> LaunchReportKind.DISPLAYED
                io.github.noamcohen48.tap.api.v1.LaunchReportKind.LAUNCH_REPORT_KIND_FULLY_DRAWN -> LaunchReportKind.FULLY_DRAWN
                else -> return null
            },
        packageName = packageName,
        activity = activity,
        duration = durationMs.milliseconds,
        deviceMonotonicNs = deviceMonotonicNs,
        hostMonotonicNs = hostMonotonicNs.takeIf { hasHostMonotonicNs() },
    )

/**
 * A Java heap dump saved by [Device.dumpHeap] / [App.dumpHeap]: Android's hprof ([path]; open it
 * in ui.perfetto.dev, Android Studio or Shark, or convert it with `hprof-conv`).
 */
data class HeapDump(
    val path: java.nio.file.Path,
    val packageName: String,
    /** The process that was dumped. */
    val pid: Int,
    val clockId: String,
    /** When the dump began and when Android had written it, on [clockId]. */
    val startedMonotonicNs: Long,
    val finishedMonotonicNs: Long,
    val sizeBytes: Long,
    /** Lowercase hex SHA-256 of the file, checked by the client. */
    val sha256: String,
    /** `android-hprof`. */
    val format: String,
)

internal fun io.github.noamcohen48.tap.api.v1.HeapDumpResult.toModel(path: java.nio.file.Path): HeapDump =
    HeapDump(path, packageName, pid, clockId, startedMonotonicNs, finishedMonotonicNs, sizeBytes, sha256, format)

/** How simpleperf unwinds each sample's call stack ([Device.startCpuProfile]). */
enum class CallGraph(
    internal val wire: io.github.noamcohen48.tap.api.v1.CpuSamplingConfig.CallGraph,
) {
    /** With debug info: complete stacks through native and Java code; larger files. */
    DWARF(io.github.noamcohen48.tap.api.v1.CpuSamplingConfig.CallGraph.CALL_GRAPH_DWARF),

    /** Frame pointers: smaller and cheaper, reliable only for arm64 code built with them. */
    FRAME_POINTER(io.github.noamcohen48.tap.api.v1.CpuSamplingConfig.CallGraph.CALL_GRAPH_FRAME_POINTER),

    /** Only the sampled instruction, no stacks. */
    NONE(io.github.noamcohen48.tap.api.v1.CpuSamplingConfig.CallGraph.CALL_GRAPH_NONE),
}

/**
 * An app CPU profile saved by [Device.stopAppProfile]: simpleperf's `perf.data` (open it with
 * `simpleperf report`, its `gecko_profile_generator.py` for the Firefox Profiler, or Android
 * Studio) or ART's method trace (Android Studio, ui.perfetto.dev), per [format].
 */
data class AppProfile(
    val path: java.nio.file.Path,
    val packageName: String,
    val clockId: String,
    /** When Start returned and when Stop had the profile written, on [clockId]. */
    val startedMonotonicNs: Long,
    val finishedMonotonicNs: Long,
    val sizeBytes: Long,
    /** Lowercase hex SHA-256 of the file, checked by the client. */
    val sha256: String,
    /** `simpleperf-perf-data` or `art-method-trace`. */
    val format: String,
    /** What simpleperf or `am profile` printed, e.g. "Samples recorded: 812". */
    val profilerOutput: String,
    /** True when the profile had already ended by itself (simpleperf's max duration) before Stop. */
    val endedBeforeStop: Boolean,
)

internal fun io.github.noamcohen48.tap.api.v1.AppProfileResult.toModel(path: java.nio.file.Path): AppProfile =
    AppProfile(
        path = path,
        packageName = packageName,
        clockId = clockId,
        startedMonotonicNs = startedMonotonicNs,
        finishedMonotonicNs = finishedMonotonicNs,
        sizeBytes = sizeBytes,
        sha256 = sha256,
        format = format,
        profilerOutput = profilerOutput,
        endedBeforeStop = endedBeforeStop,
    )
