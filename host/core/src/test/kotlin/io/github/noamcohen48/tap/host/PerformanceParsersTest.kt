package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.host.PerformanceFixtures.INTERVAL
import io.github.noamcohen48.tap.host.PerformanceFixtures.vsync
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PerformanceParsersTest {
    @Test
    fun `android 14 framestats are read by column name with the swapped interval labels corrected`() {
        val process = GfxinfoParser.parse(PerformanceFixtures.gfxinfo14(pid = 4321, frames = listOf(0, 1, 2))).single()

        assertEquals(4321, process.pid)
        assertEquals("71", process.summary["Total frames rendered"])
        assertEquals("5 (7.04%)", process.summary["Janky frames (legacy)"])
        assertEquals("9ms", process.summary["90th percentile"])
        assertEquals(71L, GfxinfoParser.count(process.summary["Total frames rendered"]))
        assertEquals(3L, GfxinfoParser.count(process.summary["Janky frames"]))
        // The window's own stats after "Profile data in ms" are not the process summary.
        assertFalse(process.summary.keys.any { it.startsWith("Window") })

        val window = process.windows.single()
        assertEquals("com.example/com.example.MainActivity/android.view.ViewRootImpl@4c0ffee", window.name)
        assertEquals(3, window.frames.size)

        val timing = GfxinfoParser.timing(window.frames[1]).build()
        assertEquals(vsync(1), timing.intendedVsyncNs)
        assertEquals(vsync(1) + 8_000_000, timing.frameCompletedNs)
        assertEquals(5_001L, timing.vsyncId)
        assertEquals(vsync(1) + 500_000, timing.frameStartNs)
        assertEquals(INTERVAL, timing.frameIntervalNs)
        assertEquals(vsync(1) + INTERVAL * 2, timing.displayPresentTimeNs)
        assertTrue(timing.hasCommandSubmissionCompletedNs())
        assertFalse(timing.hasOldestInputEventNs())
    }

    @Test
    fun `android 6 framestats keep input event columns and flags`() {
        val process = GfxinfoParser.parse(PerformanceFixtures.gfxinfo6(pid = 77)).single()
        assertEquals("12", process.summary["Total frames rendered"])
        val frames = process.windows.single().frames.map { GfxinfoParser.timing(it).build() }
        assertEquals(listOf(1L, 0L), frames.map { it.flags })
        assertEquals(190_000L, frames[1].oldestInputEventNs)
        assertEquals(230_000L, frames[1].frameCompletedNs)
        assertFalse(frames[1].hasFrameDeadlineNs())
        assertFalse(frames[1].hasFrameIntervalNs())
    }

    @Test
    fun `gfxinfo without a process or table yields nothing`() {
        assertEquals(emptyList(), GfxinfoParser.parse("No process found for: com.example\n"))
        val empty = GfxinfoParser.parse(PerformanceFixtures.gfxinfo14(pid = 5, frames = emptyList())).single()
        assertTrue(empty.windows.single().frames.isEmpty())
    }

    @Test
    fun `android 11 meminfo assigns summary values to the pss or rss column they align with`() {
        val sample = checkNotNull(MeminfoParser.parse(PerformanceFixtures.meminfo11(pid = 123))).build()
        assertEquals(123, sample.pid)
        assertEquals(2412L, sample.javaHeapKb)
        assertEquals(3964L, sample.nativeHeapKb)
        assertEquals(7156L, sample.codeKb)
        assertEquals(1004L, sample.privateOtherKb)
        assertEquals(4123L, sample.systemKb)
        assertEquals(20587L, sample.totalPssKb)
        assertEquals(72652L, sample.totalRssKb)
        assertEquals(65L, sample.totalSwapPssKb)
        assertEquals(12L, sample.views)
        assertEquals(1L, sample.viewRoots)
        assertEquals(4L, sample.appContexts)
        assertEquals(1L, sample.activities)
        // RSS-only rows stay RSS; the main table's TOTAL row is not the summary's.
        assertEquals(1820L, sample.fieldsMap["Unknown Rss"])
        assertNull(sample.fieldsMap["Unknown Pss"])
        assertEquals(12860L, sample.fieldsMap["Java Heap Rss"])
        assertEquals(3L, sample.fieldsMap["Parcel memory"])
        assertNull(sample.fieldsMap["MEMORY_USED"])
    }

    @Test
    fun `android 10 meminfo has pss only and a bare TOTAL`() {
        val sample = checkNotNull(MeminfoParser.parse(PerformanceFixtures.meminfo10(pid = 9))).build()
        assertEquals(2000L, sample.javaHeapKb)
        assertEquals(9000L, sample.totalPssKb)
        assertEquals(12L, sample.totalSwapPssKb)
        assertFalse(sample.hasTotalRssKb())
        assertEquals(7L, sample.views)
    }

    @Test
    fun `meminfo of a gone process is null`() {
        assertNull(MeminfoParser.parse("No process found for: 123\n"))
    }

    @Test
    fun `proc stat fields are counted after the command name`() {
        val sample = checkNotNull(ProcStatParser.parse(PerformanceFixtures.proc(pid = 55, utime = 250, stime = 75))).build()
        assertEquals(55, sample.pid)
        assertEquals(250L, sample.userTicks)
        assertEquals(75L, sample.systemTicks)
        assertEquals(100, sample.ticksPerSecond)
        assertEquals(42, sample.threads)
        assertEquals(90_000L, sample.rssKb)
        assertEquals(30_000L, sample.rssAnonKb)
        assertEquals(100L, sample.swapKb)
        assertNull(ProcStatParser.parse("cat: /proc/55/stat: No such file or directory\n"))
    }

    @Test
    fun `am start timing reads every android version's lines`() {
        val android14 =
            LaunchTimingParser
                .parse(
                    """
                    Starting: Intent { cmp=com.example/.MainActivity }
                    Status: ok
                    LaunchState: COLD
                    Activity: com.example/.MainActivity
                    TotalTime: 812
                    WaitTime: 820
                    Complete
                    """.trimIndent(),
                ).build()
        assertEquals("ok", android14.status)
        assertEquals("COLD", android14.launchState)
        assertEquals(812L, android14.totalTimeMs)
        assertEquals(820L, android14.waitTimeMs)
        assertFalse(android14.hasThisTimeMs())

        val android9 = LaunchTimingParser.parse("Status: ok\nActivity: a/.B\nThisTime: 300\nTotalTime: 310\nWaitTime: 330\nComplete\n").build()
        assertEquals(300L, android9.thisTimeMs)
        assertFalse(android9.hasLaunchState())

        // An already-visible activity: no TotalTime at all.
        val hot = LaunchTimingParser.parse("Warning: Activity not started, intent has been delivered to currently running top-most instance.\nStatus: ok\nLaunchState: UNKNOWN (0)\nWaitTime: 12\nComplete\n").build()
        assertFalse(hot.hasTotalTimeMs())
        assertEquals("UNKNOWN (0)", hot.launchState)
    }
}
