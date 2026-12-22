package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.FrameTiming
import io.github.noamcohen48.tap.api.v1.LaunchTiming
import io.github.noamcohen48.tap.api.v1.MemorySample
import io.github.noamcohen48.tap.api.v1.ProcessSample

/** One process section of `dumpsys gfxinfo <package> framestats`. */
data class GfxinfoProcess(
    val pid: Int,
    /** gfxinfo's summary (`Total frames rendered: 71`, `Janky frames: 3 (4.23%)`, ...), as printed. */
    val summary: Map<String, String>,
    val windows: List<GfxinfoWindow>,
)

/** One window's framestats table. */
data class GfxinfoWindow(
    /** The window line before the table, without its `(visibility=N)` suffix; empty when absent. */
    val name: String,
    /** One frame per row: column name to value, as Android printed them (device CLOCK_MONOTONIC ns). */
    val frames: List<Map<String, Long>>,
)

/**
 * Parses `dumpsys gfxinfo <package> framestats` output. Columns are read by the header Android
 * prints above each `---PROFILEDATA---` table, so a version that adds, drops or reorders columns
 * needs no change here; rows that do not parse are skipped.
 */
object GfxinfoParser {
    private val processHeader = Regex("""^\*\* Graphics info for pid (\d+) \[[^\]]*] \*\*$""")
    private val summaryLine = Regex("""^([A-Za-z0-9][A-Za-z0-9 ()]*?):\s+(\S.*)$""")
    private val windowLine = Regex("""^(.*\S)\s+\(visibility=\d+\)$""")
    private const val MARKER = "---PROFILEDATA---"

    fun parse(output: String): List<GfxinfoProcess> {
        val processes = mutableListOf<GfxinfoProcess>()
        var pid: Int? = null
        var summary = linkedMapOf<String, String>()
        var inSummary = false
        var windows = mutableListOf<GfxinfoWindow>()
        var window = ""
        var header: List<String>? = null
        var rows: MutableList<Map<String, Long>>? = null

        fun finishProcess() {
            pid?.let { processes += GfxinfoProcess(it, summary, windows) }
            pid = null
            summary = linkedMapOf()
            windows = mutableListOf()
            window = ""
        }

        for (raw in output.lineSequence()) {
            val line = raw.trim()
            val table = rows
            if (table != null) {
                when {
                    line == MARKER -> {
                        windows += GfxinfoWindow(window, table)
                        rows = null
                        header = null
                    }

                    header == null -> header = line.split(',').map(String::trim)

                    else -> row(checkNotNull(header), line)?.let(table::add)
                }
                continue
            }
            processHeader.matchEntire(line)?.let { match ->
                finishProcess()
                pid = match.groupValues[1].toInt()
                inSummary = true
                return@let
            } ?: run {
                if (pid == null) return@run
                when {
                    line == MARKER -> {
                        inSummary = false
                        rows = mutableListOf()
                    }

                    windowLine.matches(line) -> {
                        inSummary = false
                        window = checkNotNull(windowLine.matchEntire(line)).groupValues[1]
                    }

                    line.startsWith("Profile data in ms") || line.startsWith("Caches:") || line.startsWith("Pipeline=") -> inSummary = false

                    inSummary -> summaryLine.matchEntire(line)?.let { summary[it.groupValues[1]] = it.groupValues[2].trim() }
                }
            }
        }
        rows?.let { table -> windows += GfxinfoWindow(window, table) }
        finishProcess()
        return processes
    }

    private fun row(
        header: List<String>,
        line: String,
    ): Map<String, Long>? {
        if (line.isEmpty()) return null
        val values = line.split(',').map(String::trim)
        val frame = LinkedHashMap<String, Long>()
        for ((index, name) in header.withIndex()) {
            if (name.isEmpty()) continue
            val value = values.getOrNull(index)?.toLongOrNull() ?: continue
            frame[name] = value
        }
        return frame.takeIf { "IntendedVsync" in it && "FrameCompleted" in it }
    }

    /** The leading count of a summary value (`3 (4.23%)` is 3). */
    fun count(value: String?): Long? = value?.trim()?.substringBefore(' ')?.toLongOrNull()

    /**
     * [frame] as a [FrameTiming] (pid, window and host time left for the caller). Columns this
     * Android version did not print stay unset.
     */
    fun timing(frame: Map<String, Long>): FrameTiming.Builder =
        FrameTiming.newBuilder().apply {
            frame["Flags"]?.let { flags = it }
            intendedVsyncNs = checkNotNull(frame["IntendedVsync"])
            frameCompletedNs = checkNotNull(frame["FrameCompleted"])
            frame["Vsync"]?.let { vsyncNs = it }
            frame["OldestInputEvent"]?.let { oldestInputEventNs = it }
            frame["NewestInputEvent"]?.let { newestInputEventNs = it }
            frame["HandleInputStart"]?.let { handleInputStartNs = it }
            frame["AnimationStart"]?.let { animationStartNs = it }
            frame["PerformTraversalsStart"]?.let { performTraversalsStartNs = it }
            frame["DrawStart"]?.let { drawStartNs = it }
            frame["SyncQueued"]?.let { syncQueuedNs = it }
            frame["SyncStart"]?.let { syncStartNs = it }
            frame["IssueDrawCommandsStart"]?.let { issueDrawCommandsStartNs = it }
            frame["SwapBuffers"]?.let { swapBuffersNs = it }
            frame["FrameDeadline"]?.let { frameDeadlineNs = it }
            frame["GpuCompleted"]?.let { gpuCompletedNs = it }
            frame["SwapBuffersCompleted"]?.let { swapBuffersCompletedNs = it }
            frame["DisplayPresentTime"]?.let { displayPresentTimeNs = it }
            frame["DequeueBufferDuration"]?.let { dequeueBufferDurationNs = it }
            frame["QueueBufferDuration"]?.let { queueBufferDurationNs = it }
            frame["CommandSubmissionCompleted"]?.let { commandSubmissionCompletedNs = it }
            frame["FrameTimelineVsyncId"]?.let { vsyncId = it }
            frame["InputEventId"]?.let { inputEventId = it }
            // Android 12+ prints the FrameStartTime value under "FrameInterval" and the other way
            // round (FrameInfoNames and the FrameInfoIndex enum disagree): tell them apart by value.
            val start = frame["FrameStartTime"]
            val interval = frame["FrameInterval"]
            if (start != null && interval != null) {
                frameStartNs = maxOf(start, interval)
                frameIntervalNs = minOf(start, interval)
            }
        }
}

/** Parses `dumpsys meminfo <pid>`: the App Summary and Objects sections. */
object MeminfoParser {
    private val processHeader = Regex("""^\*\* MEMINFO in pid (\d+) \[[^\]]*] \*\*$""")
    private val summaryRow = Regex("""^\s*([A-Za-z][A-Za-z ]*?):((?:\s+\d+){1,2})\s*$""")
    private val number = Regex("""\d+""")
    private val pair = Regex("""([A-Za-z][A-Za-z ]*?):\s+(\d+)""")

    /** The sample, or null when the output holds no meminfo of a process. */
    fun parse(output: String): MemorySample.Builder? {
        var pid: Int? = null
        var section = ""
        // Where the Pss(KB) and Rss(KB) column headings end: a summary row's value belongs to the
        // column it is aligned with (`Unknown:` has only an RSS value on Android 11+).
        var pssEnd = -1
        var rssEnd = -1
        val fields = LinkedHashMap<String, Long>()
        for (raw in output.lineSequence()) {
            val line = raw.trim()
            if (pid == null) {
                processHeader.matchEntire(line)?.let { pid = it.groupValues[1].toInt() }
                continue
            }
            when {
                line == "App Summary" -> {
                    section = "summary"
                    continue
                }

                line == "Objects" -> {
                    section = "objects"
                    continue
                }

                line == "SQL" || line == "DATABASES" || line.startsWith("Asset Allocations") -> section = ""
            }
            when (section) {
                "summary" -> {
                    if ("Pss(KB)" in raw) {
                        pssEnd = raw.indexOf("Pss(KB)") + "Pss(KB)".length
                        rssEnd = raw.indexOf("Rss(KB)").let { if (it < 0) -1 else it + "Rss(KB)".length }
                    } else if (line.startsWith("TOTAL")) {
                        // `TOTAL PSS: 1  TOTAL RSS: 2  TOTAL SWAP PSS: 3`; Android 10 and below: `TOTAL: 1  TOTAL SWAP PSS: 3`.
                        pair.findAll(line).forEach { fields[it.groupValues[1].trim()] = it.groupValues[2].toLong() }
                    } else {
                        summaryRow.matchEntire(raw)?.let { row ->
                            val name = row.groupValues[1].trim()
                            val valuesStart = row.groups[2]!!.range.first
                            for (value in number.findAll(row.groupValues[2])) {
                                val end = valuesStart + value.range.last + 1
                                val rss = rssEnd >= 0 && (pssEnd < 0 || kotlin.math.abs(end - rssEnd) < kotlin.math.abs(end - pssEnd))
                                fields[if (rss) "$name Rss" else "$name Pss"] = value.value.toLong()
                            }
                        }
                    }
                }

                "objects" -> pair.findAll(line).forEach { fields[it.groupValues[1].trim()] = it.groupValues[2].toLong() }
            }
        }
        val process = pid ?: return null
        return MemorySample.newBuilder().apply {
            this.pid = process
            fields["Java Heap Pss"]?.let { javaHeapKb = it }
            fields["Native Heap Pss"]?.let { nativeHeapKb = it }
            fields["Code Pss"]?.let { codeKb = it }
            fields["Stack Pss"]?.let { stackKb = it }
            fields["Graphics Pss"]?.let { graphicsKb = it }
            fields["Private Other Pss"]?.let { privateOtherKb = it }
            fields["System Pss"]?.let { systemKb = it }
            (fields["TOTAL PSS"] ?: fields["TOTAL"])?.let { totalPssKb = it }
            fields["TOTAL SWAP PSS"]?.let { totalSwapPssKb = it }
            fields["TOTAL RSS"]?.let { totalRssKb = it }
            fields["Views"]?.let { views = it }
            fields["ViewRootImpl"]?.let { viewRoots = it }
            fields["AppContexts"]?.let { appContexts = it }
            fields["Activities"]?.let { activities = it }
            putAllFields(fields)
        }
    }
}

/** Parses `/proc/<pid>/stat` followed by `/proc/<pid>/status`. */
object ProcStatParser {
    /** Linux USER_HZ, the unit of the stat CPU times, when the device did not report `getconf CLK_TCK`. */
    const val DEFAULT_TICKS_PER_SECOND = 100

    /** [ticksPerSecond] is the device's `getconf CLK_TCK`, which the stat times are counted in. */
    fun parse(
        output: String,
        ticksPerSecond: Int = DEFAULT_TICKS_PER_SECOND,
    ): ProcessSample.Builder? {
        val lines = output.lines()
        val stat = lines.firstOrNull { STAT.matches(it.trim()) }?.trim() ?: return null
        val pid = stat.substringBefore(' ').toIntOrNull() ?: return null
        // The command name is in parentheses and may itself hold spaces and parentheses.
        val rest = stat.substringAfterLast(')').trim().split(Regex("\\s+"))
        // Fields are numbered from 1 (pid); `rest` starts at field 3 (state).
        fun field(number: Int): Long? = rest.getOrNull(number - 3)?.toLongOrNull()
        val status =
            lines
                .mapNotNull { line ->
                    val name = line.substringBefore(':', "").trim()
                    val value = line.substringAfter(':', "").trim().substringBefore(' ').toLongOrNull()
                    if (name.isEmpty() || value == null) null else name to value
                }.toMap()
        return ProcessSample.newBuilder().apply {
            this.pid = pid
            userTicks = field(14) ?: return null
            systemTicks = field(15) ?: return null
            this.ticksPerSecond = ticksPerSecond
            threads = (status["Threads"] ?: field(20))?.toInt() ?: 0
            status["VmRSS"]?.let { rssKb = it }
            status["RssAnon"]?.let { rssAnonKb = it }
            status["RssFile"]?.let { rssFileKb = it }
            status["RssShmem"]?.let { rssShmemKb = it }
            status["VmSwap"]?.let { swapKb = it }
        }
    }

    private val STAT = Regex("""^\d+ \(.*\) [A-Za-z] .*$""")
}

/** Reads the timing lines of `am start -W` output. */
object LaunchTimingParser {
    fun parse(output: String): LaunchTiming.Builder =
        LaunchTiming.newBuilder().apply {
            for (raw in output.lineSequence()) {
                val line = raw.trim()
                val name = line.substringBefore(':', "").trim()
                val value = line.substringAfter(':', "").trim()
                when (name) {
                    "Status" -> status = value
                    "LaunchState" -> launchState = value
                    "TotalTime" -> value.toLongOrNull()?.let { totalTimeMs = it }
                    "WaitTime" -> value.toLongOrNull()?.let { waitTimeMs = it }
                    "ThisTime" -> value.toLongOrNull()?.let { thisTimeMs = it }
                }
            }
        }
}
