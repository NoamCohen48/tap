package io.github.noamcohen48.tap.host

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Device output shaped like each Android version prints it (AOSP sources, see `.docs/performance-capture.md`). */
internal object PerformanceFixtures {
    const val VSYNC_BASE = 1_000_000_000_000L
    const val INTERVAL = 16_666_666L

    /** Android 13+ framestats columns (`FrameInfoNames`), in print order. */
    private val android14Columns =
        listOf(
            "Flags", "FrameTimelineVsyncId", "IntendedVsync", "Vsync", "InputEventId", "HandleInputStart", "AnimationStart",
            "PerformTraversalsStart", "DrawStart", "FrameDeadline", "FrameInterval", "FrameStartTime", "SyncQueued", "SyncStart",
            "IssueDrawCommandsStart", "SwapBuffers", "FrameCompleted", "DequeueBufferDuration", "QueueBufferDuration",
            "GpuCompleted", "SwapBuffersCompleted", "DisplayPresentTime", "CommandSubmissionCompleted",
        )

    fun vsync(frame: Int) = VSYNC_BASE + frame * INTERVAL

    /** One Android 14 row; values sit under Android's (swapped) FrameInterval / FrameStartTime labels. */
    private fun android14Row(
        frame: Int,
        flags: Long = 0,
        durationNs: Long = 8_000_000,
    ): String {
        val v = vsync(frame)
        val values =
            mapOf(
                "Flags" to flags,
                "FrameTimelineVsyncId" to 5_000L + frame,
                "IntendedVsync" to v,
                "Vsync" to v,
                "InputEventId" to 0L,
                "HandleInputStart" to v + 1_000_000,
                "AnimationStart" to v + 1_100_000,
                "PerformTraversalsStart" to v + 1_200_000,
                "DrawStart" to v + 2_000_000,
                "FrameDeadline" to v + INTERVAL * 2,
                // Android prints the frame start time under "FrameInterval" and the interval under "FrameStartTime".
                "FrameInterval" to v + 500_000,
                "FrameStartTime" to INTERVAL,
                "SyncQueued" to v + 3_000_000,
                "SyncStart" to v + 3_100_000,
                "IssueDrawCommandsStart" to v + 3_500_000,
                "SwapBuffers" to v + 6_000_000,
                "FrameCompleted" to v + durationNs,
                "DequeueBufferDuration" to 30_000L,
                "QueueBufferDuration" to 40_000L,
                "GpuCompleted" to v + durationNs - 100_000,
                "SwapBuffersCompleted" to v + 6_500_000,
                "DisplayPresentTime" to v + INTERVAL * 2,
                "CommandSubmissionCompleted" to v + 6_100_000,
            )
        return android14Columns.joinToString("") { "${values.getValue(it)}," }
    }

    fun gfxinfo14(
        pid: Int,
        frames: List<Int>,
        window: String = "com.example/com.example.MainActivity/android.view.ViewRootImpl@4c0ffee",
        total: Int = 71,
        slow: Set<Int> = emptySet(),
        /** Frames still being drawn: Android reuses an older frame's row, so that one's completion shows. */
        unfinished: Set<Int> = emptySet(),
    ): String =
        buildString {
            appendLine("Applications Graphics Acceleration Info:")
            appendLine("Uptime: 1000 Realtime: 1000")
            appendLine()
            appendLine("** Graphics info for pid $pid [com.example] **")
            appendLine()
            appendLine("Stats since: 1000ns")
            appendLine("Total frames rendered: $total")
            appendLine("Janky frames: 3 (4.23%)")
            appendLine("Janky frames (legacy): 5 (7.04%)")
            appendLine("50th percentile: 5ms")
            appendLine("90th percentile: 9ms")
            appendLine("Number Missed Vsync: 1")
            appendLine("HISTOGRAM: 5ms=50 6ms=10 7ms=11")
            appendLine("50th gpu percentile: 1ms")
            appendLine("Pipeline=Skia (OpenGL)")
            appendLine("CPU Caches:")
            appendLine("  Glyph Cache: 31.29 KB (of 4.00 MB)")
            appendLine("Profile data in ms:")
            appendLine()
            appendLine("\t$window (visibility=0)")
            appendLine("Window: com.example/com.example.MainActivity")
            appendLine("Stats since: 1000ns")
            appendLine("Total frames rendered: $total")
            appendLine()
            appendLine("---PROFILEDATA---")
            appendLine(android14Columns.joinToString("") { "$it," })
            frames.forEach {
                val duration = if (it in unfinished) -6_000_000_000 else if (it in slow) 40_000_000 else 8_000_000
                appendLine(android14Row(it, durationNs = duration))
            }
            appendLine("---PROFILEDATA---")
            appendLine()
            appendLine("View hierarchy:")
            appendLine()
            appendLine("  $window")
            appendLine("  12 views, 10.00 kB of render nodes")
        }

    /** Android 6.0 framestats: 14 columns, input event timestamps, no 50th percentile. */
    fun gfxinfo6(pid: Int): String =
        """
        |** Graphics info for pid $pid [com.example] **
        |
        |Stats since: 1000ns
        |Total frames rendered: 12
        |Janky frames: 1 (8.33%)
        |90th percentile: 18ms
        |Number Missed Vsync: 0
        |Caches:
        |Current memory usage / total memory usage (bytes):
        |Profile data in ms:
        |
        |	com.example/com.example.MainActivity/android.view.ViewRootImpl@1 (visibility=0)
        |---PROFILEDATA---
        |Flags,IntendedVsync,Vsync,OldestInputEvent,NewestInputEvent,HandleInputStart,AnimationStart,PerformTraversalsStart,DrawStart,SyncQueued,SyncStart,IssueDrawCommandsStart,SwapBuffers,FrameCompleted,
        |1,100000,100000,9223372036854775807,0,100100,100200,100300,100400,100500,100600,100700,100800,120000,
        |0,200000,200000,190000,195000,200100,200200,200300,200400,200500,200600,200700,200800,230000,
        |---PROFILEDATA---
        |
        """.trimMargin()

    private fun two(
        name: String,
        pss: Long?,
        rss: Long?,
    ) = String.format("%21s %8s %21s %8s", name, pss?.toString() ?: "", "", rss?.toString() ?: "").trimEnd()

    /** Android 11+ meminfo (`ActivityThread.dumpMemInfoTable` with the RSS column). */
    fun meminfo11(pid: Int): String =
        listOf(
            "Applications Memory Usage (in Kilobytes):",
            "Uptime: 12345 Realtime: 12345",
            "",
            "** MEMINFO in pid $pid [com.example] **",
            "                   Pss  Private  Private  SwapPss      Rss     Heap     Heap     Heap",
            "                 Total    Dirty    Clean    Dirty    Total     Size    Alloc     Free",
            "                ------   ------   ------   ------   ------   ------   ------   ------",
            "  Native Heap     3964     3900        0       10     5868     8000     5000     3000",
            "        TOTAL    20587    12000     4000       65    72652    20000    10000    10000",
            "",
            " App Summary",
            String.format("%21s %8s %21s %8s", "", "Pss(KB)", "", "Rss(KB)"),
            String.format("%21s %8s %21s %8s", "", "------", "", "------"),
            two("Java Heap:", 2412, 12860),
            two("Native Heap:", 3964, 5868),
            two("Code:", 7156, 50164),
            two("Stack:", 600, 612),
            two("Graphics:", 1328, 1328),
            two("Private Other:", 1004, null),
            two("System:", 4123, null),
            two("Unknown:", null, 1820),
            "",
            String.format("%21s %8s %21s %8s %21s %8s", "TOTAL PSS:", 20587, "TOTAL RSS:", 72652, "TOTAL SWAP PSS:", 65),
            "",
            " Objects",
            String.format("%21s %8d %21s %8d", "Views:", 12, "ViewRootImpl:", 1),
            String.format("%21s %8d %21s %8d", "AppContexts:", 4, "Activities:", 1),
            String.format("%21s %8d %21s %8d", "Assets:", 30, "AssetManagers:", 0),
            String.format("%21s %8d %21s %8s", "Parcel memory:", 3, "Parcel count:", 12),
            "",
            " SQL",
            String.format("%21s %8d", "MEMORY_USED:", 0),
            "",
        ).joinToString("\n")

    /** Android 10 meminfo: PSS only, `TOTAL:`. */
    fun meminfo10(pid: Int): String =
        listOf(
            "** MEMINFO in pid $pid [com.example] **",
            " App Summary",
            String.format("%21s %8s", "", "Pss(KB)"),
            String.format("%21s %8s", "", "------"),
            String.format("%21s %8d", "Java Heap:", 2000),
            String.format("%21s %8d", "Native Heap:", 3000),
            "",
            String.format("%21s %8d %21s %8d", "TOTAL:", 9000, "TOTAL SWAP PSS:", 12),
            "",
            " Objects",
            String.format("%21s %8d %21s %8d", "Views:", 7, "ViewRootImpl:", 1),
        ).joinToString("\n")

    fun proc(
        pid: Int,
        utime: Long,
        stime: Long,
        threads: Int = 42,
    ): String =
        """
        |$pid (com.example:svc) S 100 100 0 0 -1 1077952832 5000 0 10 0 $utime $stime 0 0 20 0 $threads 0 1234 4000000000 22500 18446744073709551615
        |Name:	com.example:svc
        |State:	S (sleeping)
        |Pid:	$pid
        |VmRSS:	   90000 kB
        |RssAnon:	   30000 kB
        |RssFile:	   58000 kB
        |RssShmem:	    2000 kB
        |VmSwap:	     100 kB
        |Threads:	$threads
        |
        """.trimMargin()
}

/** A finished sampler child: the given output, then end of stream; [drained] opens once it was all read. */
internal class ScriptedProcess(
    output: String,
) : Process() {
    val drained = CountDownLatch(1)

    @Volatile var destroyed = false
    private val bytes = ByteArrayInputStream(output.toByteArray())
    private val stream =
        object : InputStream() {
            override fun read(): Int = bytes.read().also { if (it < 0) drained.countDown() }

            override fun read(
                b: ByteArray,
                off: Int,
                len: Int,
            ): Int = bytes.read(b, off, len).also { if (it < 0) drained.countDown() }
        }

    override fun getInputStream(): InputStream = stream

    override fun getErrorStream(): InputStream = InputStream.nullInputStream()

    override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()

    override fun waitFor(): Int = 0

    override fun waitFor(
        timeout: Long,
        unit: TimeUnit,
    ): Boolean = true

    override fun exitValue(): Int = 0

    override fun destroy() {
        destroyed = true
    }

    fun awaitDrained() = check(drained.await(10, TimeUnit.SECONDS)) { "the sampler never read its output" }
}

/** An [Adb] whose sampler loops print [loops] and whose single framestats reads return [reads] in turn. */
internal class PerformanceAdb(
    private val loops: Map<PerformanceLoop, String>,
    reads: List<String> = emptyList(),
) : Adb("fake-adb") {
    private val pending = ArrayDeque(reads)
    val started = mutableMapOf<PerformanceLoop, ScriptedProcess>()
    val loopArguments = mutableListOf<Triple<PerformanceLoop, Long, Long>>()

    override val profiling =
        object : AdbProfiling(this) {
            override fun startPerformanceLoop(
                serial: String,
                packageName: String,
                source: PerformanceLoop,
                intervalMs: Long,
                iterations: Long,
            ): Process {
                loopArguments += Triple(source, intervalMs, iterations)
                return ScriptedProcess(loops[source] ?: "").also { started[source] = it }
            }

            override suspend fun gfxinfoFramestats(
                serial: String,
                packageName: String,
            ): String = synchronized(pending) { pending.removeFirstOrNull() } ?: ""

            override suspend fun refreshPeriodNs(serial: String): Long? =
                synchronized(refreshPeriods) { if (refreshPeriods.isEmpty()) 16_666_666L else refreshPeriods.removeFirst() }
        }

    /** What each `dumpsys SurfaceFlinger --latency` read returns in turn; 60 Hz once they run out. */
    val refreshPeriods = ArrayDeque<Long?>()

    fun awaitDrained() = started.values.forEach { it.awaitDrained() }
}

/** Sampler loop output: one `@@TAP n [pid]` … `@@TAP-END n` block per read. */
internal fun loopOutput(vararg reads: Pair<Int?, String>): String =
    buildString {
        reads.forEachIndexed { index, (pid, body) ->
            // The loop prints `pidof`'s first word, nothing when the package has no process.
            appendLine("@@TAP $index ${pid ?: ""}")
            if (body.isNotEmpty()) appendLine(body.trimEnd())
            appendLine("@@TAP-END $index")
        }
    }

internal fun frameLoop(vararg reads: String): String =
    buildString {
        reads.forEachIndexed { index, body ->
            appendLine("@@TAP $index")
            appendLine(body.trimEnd())
            appendLine("@@TAP-END $index")
        }
    }
