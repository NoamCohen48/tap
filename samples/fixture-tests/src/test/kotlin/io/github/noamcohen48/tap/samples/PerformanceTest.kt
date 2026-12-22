package io.github.noamcohen48.tap.samples

import io.github.noamcohen48.tap.junit5.TapTest
import io.github.noamcohen48.tap.junit5.tapTest
import io.github.noamcohen48.tap.sdk.Device
import io.github.noamcohen48.tap.sdk.LaunchReportKind
import io.github.noamcohen48.tap.sdk.PerformanceEventKind
import io.github.noamcohen48.tap.sdk.res
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.microseconds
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
            assertEquals(2, capture.displayRefresh.size, capture.displayRefresh.toString())
            assertTrue(capture.displayRefresh.all { it.refreshRateHz in 20.0..240.0 }, capture.displayRefresh.toString())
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

    @Test
    fun reportsFullyDrawnAfterTheFirstFrame(device: Device): Unit {
        tapTest {
            val app = Fixture.launch(device, ".MotionActivity")
            val timing = assertNotNull(app.coldLaunch(".FullyDrawnActivity").launchTiming)
            val first = assertNotNull(timing.totalTime)
            // The activity calls reportFullyDrawn() 400 ms after onCreate, so after its first frame.
            val drawn = assertNotNull(app.awaitFullyDrawn(timing, timeout = 10.seconds))
            assertTrue(drawn.activity.endsWith(".FullyDrawnActivity"), drawn.toString())
            assertTrue(drawn.duration >= 400.milliseconds && drawn.duration > first, "$drawn after $first")
            val reports = app.launchReports(sinceMonotonicNs = timing.startedMonotonicNs)
            assertEquals(listOf(LaunchReportKind.DISPLAYED, LaunchReportKind.FULLY_DRAWN), reports.map { it.kind })
            assertEquals(first, reports[0].duration)
        }
    }

    @Test
    fun dumpsTheHeapOfADebuggableApp(device: Device): Unit {
        tapTest {
            assumeTrue(device.info().apiLevel >= 29, "heap dumps need Android 10")
            val app = Fixture.launch(device, ".MotionActivity")
            val pid = app.process().pid
            val target = Files.createTempDirectory("tap-heap").resolve("fixture.hprof")
            val dump = app.dumpHeap(target)
            val bytes = Files.readAllBytes(target)
            assertEquals(bytes.size.toLong(), dump.sizeBytes)
            assertTrue(String(bytes, 0, 18, Charsets.ISO_8859_1) == "JAVA PROFILE 1.0.3", "not an hprof")
            assertEquals(pid, dump.pid)
            assertEquals("android-hprof", dump.format)
        }
    }

    @Test
    fun recordsASystemTraceOfAnAnimation(device: Device): Unit {
        tapTest {
            assumeTrue(device.info().apiLevel >= 29, "system traces need Android 10")
            val app = Fixture.launch(device, ".MotionActivity")
            val target = Files.createTempDirectory("tap-trace").resolve("motion.perfetto-trace")
            val trace =
                device.systemTrace(target, appPackages = listOf(app.packageName), maxDuration = 30.seconds) {
                    app.element(res("motion_button")).tap()
                    app.awaitAnimationEnd(stableFor = 500.milliseconds, timeout = 10.seconds)
                }
            val bytes = Files.readAllBytes(target)
            assertEquals(bytes.size.toLong(), trace.sizeBytes)
            assertTrue(bytes.size > 100_000, "${bytes.size} bytes")
            assertTrue(!trace.endedBeforeStop)
            // Process names and the view system's trace sections are in the trace as strings.
            val text = String(bytes, Charsets.ISO_8859_1)
            assertContains(text, app.packageName)
            assertContains(text, "Choreographer#doFrame")
            assertTrue(assertNotNull(trace.deviceClock).uncertaintyNs < 50_000_000)
        }
    }

    @Test
    fun recordsNativeAndJavaHeapProfilesInATrace(device: Device): Unit {
        tapTest {
            val api = device.info().apiLevel
            // From Android 11 the trace names the heap heapprofd sampled; Android 10's has no such string.
            assumeTrue(api >= 30, "checked on Android 11+; the Python suite checks Android 10 with Trace Processor")
            val app = Fixture.launch(device, ".MotionActivity")
            val target = Files.createTempDirectory("tap-trace").resolve("heap.perfetto-trace")
            val java = listOf(app.packageName)
            device.systemTrace(target, maxDuration = 30.seconds, nativeHeapPackages = listOf(app.packageName), javaHeapPackages = java) {
                app.element(res("motion_button")).tap()
                app.awaitAnimationEnd(stableFor = 500.milliseconds, timeout = 10.seconds)
            }
            val text = String(Files.readAllBytes(target), Charsets.ISO_8859_1)
            // heapprofd names the heap it sampled; the config never says "libc.malloc".
            assertContains(text, "libc.malloc")
            assertContains(text, "io.github.noamcohen48.tap.fixture.MotionActivity")
        }
    }

    @Test
    fun samplesTheCpuAndTracesTheMethodsOfADebuggableApp(device: Device): Unit {
        tapTest {
            assumeTrue(device.info().apiLevel >= 29, "app profiles need Android 10")
            val app = Fixture.launch(device, ".MotionActivity")
            val directory = Files.createTempDirectory("tap-profile")
            val cpu =
                app.cpuProfile(directory.resolve("motion.perf.data"), maxDuration = 30.seconds) {
                    app.element(res("motion_button")).tap()
                    app.awaitAnimationEnd(stableFor = 500.milliseconds, timeout = 10.seconds)
                }
            val perfData = Files.readAllBytes(cpu.path)
            assertEquals("PERFILE2", String(perfData, 0, 8, Charsets.ISO_8859_1))
            assertEquals("simpleperf-perf-data", cpu.format)
            assertContains(cpu.profilerOutput, "Samples recorded")

            val methods =
                app.methodTrace(directory.resolve("motion.trace"), samplingInterval = 500.microseconds) {
                    app.element(res("motion_button")).tap()
                    app.awaitAnimationEnd(stableFor = 500.milliseconds, timeout = 10.seconds)
                }
            val trace = String(Files.readAllBytes(methods.path), Charsets.ISO_8859_1)
            assertTrue(trace.startsWith("*version\n"), trace.take(32))
            assertEquals("art-method-trace", methods.format)
        }
    }
}
