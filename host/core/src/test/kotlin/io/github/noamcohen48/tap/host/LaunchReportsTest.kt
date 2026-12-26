package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.LaunchReportKind.LAUNCH_REPORT_KIND_DISPLAYED
import io.github.noamcohen48.tap.api.v1.LaunchReportKind.LAUNCH_REPORT_KIND_FULLY_DRAWN
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LaunchReportsTest {
    @Test
    fun `the Displayed and Fully drawn lines of every Android release parse`() {
        // Android 14 (emulator-5554): ActivityTaskManager, "for user 0".
        val api34 = LaunchReportParser.parse("   812.345  540  580 I ActivityTaskManager: Displayed com.example/.MainActivity for user 0: +808ms")!!
        assertEquals(LAUNCH_REPORT_KIND_DISPLAYED, api34.kind)
        assertEquals("com.example", api34.packageName)
        assertEquals(".MainActivity", api34.activity)
        assertEquals(808L, api34.durationMs)
        assertEquals(812_345_000_000L, api34.deviceMonotonicNs)
        // Android 10 (emulator-5556): no user.
        val api29 = LaunchReportParser.parse("  45.006   502   525 I ActivityTaskManager: Displayed com.example/.Main: +2s281ms")!!
        assertEquals(2_281L, api29.durationMs)
        assertEquals(".Main", api29.activity)
        // Android 9 and older: ActivityManager, and a `(total ...)` suffix.
        val api28 =
            LaunchReportParser.parse("1.000 100 120 I ActivityManager: Displayed com.example/com.example.Main: +1s2ms (total +3s)")!!
        assertEquals(1_002L, api28.durationMs)
        assertEquals("com.example.Main", api28.activity)
        val fully = LaunchReportParser.parse("9.999 1 2 I ActivityTaskManager: Fully drawn com.example/.Main for user 10: +1m2s3ms")!!
        assertEquals(LAUNCH_REPORT_KIND_FULLY_DRAWN, fully.kind)
        assertEquals(62_003L, fully.durationMs)

        assertNull(LaunchReportParser.parse("--------- beginning of system"))
        assertNull(LaunchReportParser.parse("1.000 1 2 I ActivityTaskManager: START u0 {cmp=com.example/.Main} from uid 2000"))
        assertNull(LaunchReportParser.parse("1.000 1 2 I SomeApp: Displayed com.example/.Main: +5ms"))
        assertNull(LaunchReportParser.duration(""))
        assertNull(LaunchReportParser.duration("5x"))
        assertEquals(1L, LaunchReportParser.duration("1ms"))
        assertEquals(90_061_001L, LaunchReportParser.duration("1d1h1m1s1ms"))
    }

    @Test
    fun `reports are those of the package since the time, mapped onto the host clock`() {
        // device = host + 100 s.
        val clock = AtomicLong(1_000_000_000)
        val offset = 100_000_000_000L
        val adb =
            LogAdb(
                """
                --------- beginning of system
                100.500 1 2 I ActivityTaskManager: Displayed com.example/.Old for user 0: +100ms
                102.000 1 2 I ActivityTaskManager: Displayed com.other/.Main for user 0: +200ms
                102.500 1 2 I ActivityTaskManager: Displayed com.example/.Main for user 0: +300ms
                103.000 1 2 I ActivityTaskManager: Fully drawn com.example/.Main for user 0: +800ms
                """.trimIndent(),
            )
        val reports = LaunchReports(adb, "emulator-5554", { clock.addAndGet(1_000) + offset }, now = { clock.addAndGet(1_000) })
        val response = runBlocking { reports.read("com.example", sinceMonotonicNs = 2_000_000_000, awaitFullyDrawnMs = 0) }

        assertEquals(listOf(".Main", ".Main"), response.reportsList.map { it.activity })
        assertEquals(listOf(LAUNCH_REPORT_KIND_DISPLAYED, LAUNCH_REPORT_KIND_FULLY_DRAWN), response.reportsList.map { it.kind })
        assertEquals(listOf(300L, 800L), response.reportsList.map { it.durationMs })
        assertEquals(offset, response.deviceClock.deviceMinusHostNs)
        assertEquals(listOf(2_500_000_000L, 3_000_000_000L), response.reportsList.map { it.hostMonotonicNs })
        assertEquals(MediaClock.id, response.clockId)
    }

    @Test
    fun `a wait for Fully drawn reads again until it appears, or returns without it`() {
        val clock = AtomicLong(0)
        val displayed = "1.000 1 2 I ActivityTaskManager: Displayed com.example/.Main for user 0: +300ms"
        val adb = LogAdb(displayed, displayed, "$displayed\n1.900 1 2 I ActivityTaskManager: Fully drawn com.example/.Main for user 0: +1s200ms")
        val reports = LaunchReports(adb, "emulator-5554", { clock.get() }, now = { clock.addAndGet(1_000_000) }, pollMs = 1)
        val found = runBlocking { reports.read("com.example", 0, awaitFullyDrawnMs = 10_000) }
        assertEquals(3, adb.reads)
        assertEquals(1_200L, found.reportsList.last().durationMs)

        val never = LogAdb(displayed)
        val none =
            runBlocking {
                LaunchReports(never, "emulator-5554", { null }, now = { clock.addAndGet(5_000_000) }, pollMs = 1)
                    .read("com.example", 0, awaitFullyDrawnMs = 50)
            }
        assertTrue(never.reads > 1)
        assertEquals(listOf(LAUNCH_REPORT_KIND_DISPLAYED), none.reportsList.map { it.kind })
        assertFalse(none.hasDeviceClock())
        assertFalse(none.reportsList.single().hasHostMonotonicNs())
    }

    @Test
    fun `a time limit needs the device clock, and arguments are checked`() {
        val reports = LaunchReports(LogAdb(""), "emulator-5554", { null })
        assertFailsWith<LaunchReportsException> { runBlocking { reports.read("com.example", 1, 0) } }
        assertFailsWith<IllegalArgumentException> { runBlocking { reports.read("not a package", 0, 0) } }
        assertFailsWith<IllegalArgumentException> { runBlocking { reports.read("com.example", -1, 0) } }
        assertFailsWith<IllegalArgumentException> { runBlocking { reports.read("com.example", 0, LaunchReports.MAX_AWAIT_MS + 1) } }
    }

    /** Returns [logs] in turn, the last one again once they run out. */
    private class LogAdb(
        vararg logs: String,
    ) : Adb("fake-adb") {
        private val logs = logs.toList()
        var reads = 0

        override val log =
            object : AdbLogcat(this) {
                override suspend fun launchLog(serial: String): String = logs[minOf(reads++, logs.lastIndex)]
            }
    }
}
