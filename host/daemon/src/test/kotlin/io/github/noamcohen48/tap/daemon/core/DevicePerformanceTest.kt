package io.github.noamcohen48.tap.daemon.core

import io.github.noamcohen48.tap.api.v1.WatchPerformanceRequest
import io.github.noamcohen48.tap.api.v1.WatchPerformanceResponse
import io.github.noamcohen48.tap.daemon.grpc.AttachedHarness
import io.github.noamcohen48.tap.host.Adb
import io.github.noamcohen48.tap.host.AdbProfiling
import io.github.noamcohen48.tap.host.MediaClock
import io.github.noamcohen48.tap.host.PerformanceLoop
import io.github.noamcohen48.tap.host.PerformanceOptions
import io.github.noamcohen48.tap.host.PerformanceSampler
import io.grpc.Status
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class DevicePerformanceTest {
    /** Its `/proc` loop prints one sample of process [pid], then stays open. */
    private class ProcAdb(
        private val pid: Int,
    ) : Adb("fake-adb") {
        override val profiling =
            object : AdbProfiling(this) {
                override fun startPerformanceLoop(
                    serial: String,
                    packageName: String,
                    source: PerformanceLoop,
                    intervalMs: Long,
                    iterations: Long,
                ): Process {
                    val stat = "$pid (com.example) S 1 1 0 0 -1 0 0 0 0 0 100 10 0 0 20 0 5 0 1 1 1 1"
                    val status = "Name:\tcom.example\nVmRSS:\t  2048 kB\nThreads:\t5"
                    return ProcessBuilder("sh", "-c", "printf '%s\\n' \"\$1\"; exec sleep 30", "sh", "@@TAP 0 $pid\n$stat\n$status\n@@TAP-END 0")
                        .start()
                }
            }
    }

    private fun sampler(
        packageName: String,
        pid: Int,
    ) = PerformanceSampler(ProcAdb(pid), "serial", packageName, PerformanceOptions(frames = false, processIntervalMs = 100), { null })

    private suspend fun List<WatchPerformanceResponse>.awaitSamples(count: Int) {
        while (sumOf { it.samples.processCount } < count) delay(10)
    }

    @Test
    fun `a watcher follows every capture of the attachment and ends with it`(): Unit =
        runBlocking {
            withTimeout(20_000) {
                val performance = DevicePerformance("a1")
                val seen = CopyOnWriteArrayList<WatchPerformanceResponse>()
                val watching = async { performance.watch(intervalMs = 10).onEach(seen::add).toList() }
                while (seen.isEmpty()) delay(10)
                performance.start(sampler("com.first", 10))
                seen.awaitSamples(1)
                val first = performance.stop()
                performance.start(sampler("com.second", 20))
                seen.awaitSamples(2)
                // The device is detached with the capture still running: watchers get its end.
                performance.close()
                watching.await()

                assertEquals(0L, seen.first().captureNumber)
                assertEquals(MediaClock.id, seen.first().samples.clockId)
                val one = seen.filter { it.captureNumber == 1L }
                val two = seen.filter { it.captureNumber == 2L }
                assertEquals(seen.drop(1), one + two)
                assertEquals(first.processList, one.flatMap { it.samples.processList })
                assertEquals(first.eventsList, one.flatMap { it.samples.eventsList })
                assertEquals(first.finishedMonotonicNs, one.last().samples.finishedMonotonicNs)
                assertTrue(one.dropLast(1).all { it.samples.finishedMonotonicNs == 0L })
                assertEquals(listOf(20), two.flatMap { it.samples.processList }.map { it.pid })
                assertTrue(two.last().samples.finishedMonotonicNs > 0)
                assertEquals(setOf("com.second"), two.map { it.samples.packageName }.toSet())

                // One that starts now still gets the last capture, whole, and ends.
                val late = performance.watch(intervalMs = 10).toList()
                assertEquals(listOf(20), late.flatMap { it.samples.processList }.map { it.pid })
            }
        }

    @Test
    fun `watching an attachment without a capture says so and changes nothing`(): Unit =
        runBlocking {
            AttachedHarness.with(Adb("fake-adb")) {
                val response = watch.watchPerformance(WatchPerformanceRequest.newBuilder().setAttachedDeviceId(attached.id).build()).first()
                assertEquals(0L, response.captureNumber)
                assertEquals(MediaClock.id, response.samples.clockId)
                for ((id, code) in listOf("" to Status.Code.INVALID_ARGUMENT, "gone" to Status.Code.NOT_FOUND)) {
                    val request = WatchPerformanceRequest.newBuilder().setAttachedDeviceId(id).build()
                    val error = assertFailsWith<Exception> { watch.watchPerformance(request).toList() }
                    assertEquals(code, Status.fromThrowable(error).code)
                }
            }
        }
}
