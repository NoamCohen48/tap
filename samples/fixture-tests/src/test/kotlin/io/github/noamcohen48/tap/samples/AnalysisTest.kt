package io.github.noamcohen48.tap.samples

import io.github.noamcohen48.tap.junit5.TapTest
import io.github.noamcohen48.tap.junit5.tapTest
import io.github.noamcohen48.tap.sdk.Device
import io.github.noamcohen48.tap.sdk.HeapClassesQuery
import io.github.noamcohen48.tap.sdk.TapException
import io.github.noamcohen48.tap.sdk.res
import kotlinx.coroutines.delay
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** The server's analysis of files it saved: Shark on a heap dump, Trace Processor on a trace and a dump. */
@TapTest
class AnalysisTest {
    /** Skips when the server lacks the tool: `-Ptap.traceProcessor` / `-Ptap.simpleperf`, TAP_TRACE_PROCESSOR / TAP_SIMPLEPERF or PATH. */
    private suspend fun <T> analysed(call: suspend () -> T): T =
        try {
            call()
        } catch (e: TapException) {
            assumeTrue(e.message?.contains("Cannot run Trace Processor") != true, "the server has no Trace Processor")
            assumeTrue(e.message?.contains("Cannot run simpleperf") != true, "the server has no simpleperf")
            throw e
        }

    @Test
    fun findsTheActivityTheFixtureLeaks(device: Device): Unit {
        tapTest {
            assumeTrue(device.info().apiLevel >= 29, "heap dumps need Android 10")
            val app = Fixture.launch(device, ".LeakingActivity")
            delay(1.seconds) // it finishes itself after its first frame; Android then destroys it
            val dump = app.dumpHeap(Files.createTempDirectory("tap-heap").resolve("leaking.hprof"))
            val analysis = device.ownerConnection.analysis

            val leaks = analysis.leaks(dump.path)
            val leak = leaks.applicationLeaks.single { "LeakingActivity" in it.shortDescription }
            assertTrue(leak.traces.first().contains("LeakingActivity.leaked"), leak.traces.first())
            assertTrue((leak.retainedHeapBytes ?: 0) > 0, leak.toString())
            assertEquals(device.info().apiLevel.toString(), leaks.metadata["Build.VERSION.SDK_INT"])

            val classes = analysed { analysis.trace(dump.path, heapClasses = HeapClassesQuery()) }.heapClasses
            val leaking = classes.single { it.className == "io.github.noamcohen48.tap.fixture.LeakingActivity" }
            assertEquals(1, leaking.instances)
            assertEquals("app", leaking.heap)

            // Not minified; a mapping that gives the class another name shows the server applying one.
            val mapping = Files.createTempFile("tap-mapping", ".txt")
            Files.writeString(mapping, "com.shop.Checkout -> io.github.noamcohen48.tap.fixture.LeakingActivity:\n    java.util.List held -> leaked\n")
            val mapped = analysis.leaks(dump.path, computeRetainedSize = false, mapping = mapping)
            assertTrue("Checkout.held" in mapped.applicationLeaks.single().traces.first(), mapped.toString())
        }
    }

    @Test
    fun reportsWhereTheCpuTimeWent(device: Device): Unit {
        tapTest {
            assumeTrue(device.info().apiLevel >= 29, "app profiles need Android 10")
            val app = Fixture.launch(device, ".MotionActivity")
            val profile =
                app.cpuProfile(Files.createTempDirectory("tap-profile").resolve("motion.perf.data"), maxDuration = 30.seconds) {
                    app.element(res("motion_button")).tap()
                    delay(1.seconds)
                }
            val analysis = device.ownerConnection.analysis
            val report = analysed { analysis.cpuProfile(profile.path, mainThreadOnly = true, stacks = true) }
            assertEquals("cpu-clock" to app.packageName, report.event to report.packageName)
            assertTrue(report.threads.single().isMain, report.threads.toString())
            assertTrue(report.functions.any { it.name == "android.os.Looper.loop" && it.totalSamples > 0 }, report.functions.take(10).toString())
            assertEquals(report.samples, report.stacks.sumOf { it.samples })
        }
    }

    @Test
    fun readsAColdStartupFromATrace(device: Device): Unit {
        tapTest {
            assumeTrue(device.info().apiLevel >= 29, "system traces need Android 10")
            val app = Fixture.launch(device)
            app.forceStop()
            val trace =
                device.systemTrace(Files.createTempDirectory("tap-trace").resolve("launch.perfetto-trace"), appPackages = listOf(app.packageName)) {
                    app.coldLaunch()
                    delay(1.seconds)
                }
            val result = analysed { device.ownerConnection.analysis.trace(trace.path, startups = true, framesOf = listOf(app.packageName)) }
            val startup = result.startups.filter { it.packageName == app.packageName }.also { assertEquals(1, it.size, result.toString()) }[0]
            assertEquals("cold", startup.startupType)
            assertTrue(startup.durationNs in 1..60_000_000_000, startup.toString())
            if (device.info().apiLevel >= 31) { // the frame timeline is Android 12+
                val frames = result.frames.getValue(app.packageName)
                assertTrue(frames.isNotEmpty() && frames.all { it.durationNs > 0 }, frames.toString())
            }
        }
    }
}
