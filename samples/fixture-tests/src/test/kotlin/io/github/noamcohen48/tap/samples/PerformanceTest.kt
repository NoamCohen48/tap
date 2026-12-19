package io.github.noamcohen48.tap.samples

import io.github.noamcohen48.tap.junit5.TapTest
import io.github.noamcohen48.tap.junit5.tapTest
import io.github.noamcohen48.tap.sdk.Device
import io.github.noamcohen48.tap.sdk.PerformanceEventKind
import io.github.noamcohen48.tap.sdk.res
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Performance capture reads the app from the outside; the fixture app carries nothing for it. */
@TapTest
class PerformanceTest {
    @Test
    fun capturesTheFramesOfAnAnimation(device: Device): Unit {
        tapTest {
            val app = Fixture.launch(device, ".MotionActivity")
            val capture =
                app.capturePerformance(memoryInterval = 1.seconds, processInterval = 200.milliseconds) {
                    app.element(res("motion_button")).tap()
                    app.awaitAnimationEnd(stableFor = 500.milliseconds, timeout = 10.seconds)
                }

            // The box moves for 2 s: a frame per vsync, read every 0.5 s without a gap.
            val drawn = capture.frames.filter { it.flags == 0L }
            assertTrue(drawn.size >= 30, "${drawn.size} frames")
            val kinds = capture.events.map { it.kind }
            assertTrue(PerformanceEventKind.FRAMES_MAYBE_MISSED !in kinds, capture.events.toString())
            assertTrue(PerformanceEventKind.READ_FAILED !in kinds, capture.events.toString())
            val clock = assertNotNull(capture.deviceClock)
            assertTrue(clock.uncertaintyNs < 50_000_000, clock.toString())
            assertTrue(
                capture.frames.all { frame ->
                    val at = assertNotNull(frame.hostMonotonicNs)
                    at in capture.startedMonotonicNs..capture.finishedMonotonicNs
                },
            )
            val summary = assertNotNull(capture.frameSummary())
            assertTrue(summary.p50 > 0.milliseconds && summary.p50 <= summary.max)
            assertTrue(capture.memory.size >= 2 && capture.memory.all { (it.totalPssKb ?: 0) > 0 })
            assertTrue(capture.process.size >= 5 && capture.process.all { it.threads > 0 })
            assertEquals(setOf(100), capture.process.map { it.ticksPerSecond }.toSet())
            assertTrue(capture.cpuUsage().isNotEmpty())
        }
    }

    @Test
    fun launchesReportAndroidTiming(device: Device): Unit {
        tapTest {
            val app = Fixture.launch(device, ".MotionActivity")
            val timing = assertNotNull(app.coldLaunch(".MotionActivity").launchTiming)
            assertEquals("ok", timing.status)
            assertTrue((timing.totalTime ?: 0.milliseconds) > 0.milliseconds, timing.toString())
            if (device.info().apiLevel >= 29) assertEquals("COLD", timing.launchState)
            device.pressHome()
            assertEquals("ok", app.foreground().status)
        }
    }
}
