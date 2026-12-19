package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.PerformanceEventKind.PERFORMANCE_EVENT_FRAMES_MAYBE_MISSED
import io.github.noamcohen48.tap.api.v1.PerformanceEventKind.PERFORMANCE_EVENT_LIMIT_REACHED
import io.github.noamcohen48.tap.api.v1.PerformanceEventKind.PERFORMANCE_EVENT_PROCESS_GONE
import io.github.noamcohen48.tap.api.v1.PerformanceEventKind.PERFORMANCE_EVENT_PROCESS_STARTED
import io.github.noamcohen48.tap.api.v1.PerformanceEventKind.PERFORMANCE_EVENT_READ_FAILED
import io.github.noamcohen48.tap.api.v1.PerformanceSource.PERFORMANCE_SOURCE_FRAMES
import io.github.noamcohen48.tap.api.v1.PerformanceSource.PERFORMANCE_SOURCE_MEMORY
import io.github.noamcohen48.tap.host.PerformanceFixtures.gfxinfo14
import io.github.noamcohen48.tap.host.PerformanceFixtures.vsync
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PerformanceSamplerTest {
    private val clock = AtomicLong(0)

    private fun sampler(
        adb: Adb,
        options: PerformanceOptions,
        deviceClock: suspend () -> Long? = { null },
    ) = PerformanceSampler(adb, "emulator-5554", "com.example", options, deviceClock, now = { clock.addAndGet(1_000) })

    @Test
    fun `frames merge overlapping reads, drop the baseline and report a gap`() {
        val adb =
            PerformanceAdb(
                loops =
                    mapOf(
                        PerformanceLoop.FRAMES to
                            frameLoop(
                                gfxinfo14(pid = 10, frames = listOf(1, 2, 3)),
                                // Frames 4..5 were never read: the buffer moved on.
                                gfxinfo14(pid = 10, frames = listOf(6, 7)),
                            ),
                    ),
                reads = listOf(gfxinfo14(pid = 10, frames = listOf(0, 1), total = 50), gfxinfo14(pid = 10, frames = listOf(7, 8), total = 90)),
            )
        val capture =
            runBlocking {
                val sampler = sampler(adb, PerformanceOptions(frames = true))
                sampler.start()
                adb.awaitDrained()
                sampler.stop()
            }

        assertEquals(listOf(2, 3, 6, 7, 8).map(::vsync), capture.framesList.map { it.intendedVsyncNs })
        assertEquals(1, capture.windowsCount)
        assertTrue(capture.framesList.all { it.pid == 10 && it.window == 0 && !it.hasHostMonotonicNs() })
        assertEquals(1, capture.eventsList.count { it.kind == PERFORMANCE_EVENT_FRAMES_MAYBE_MISSED })
        assertEquals(listOf(10, 10), capture.frameCountersList.map { it.pid })
        assertEquals(listOf(50L, 90L), capture.frameCountersList.map { it.totalFrames })
        assertEquals("com.example", capture.packageName)
        assertFalse(capture.hasDeviceClock())
        assertTrue(adb.started.getValue(PerformanceLoop.FRAMES).destroyed)
        assertEquals(listOf(Triple(PerformanceLoop.FRAMES, 500L, 600L * 1_000 / 500 + 2)), adb.loopArguments)
    }

    @Test
    fun `the device clock maps frames onto the host clock and bounds them to the capture`() {
        // device = host + 10 s; every reading takes 2 µs of host time (the fake clock advances 1 µs per call).
        val offset = 10_000_000_000L
        val start = vsync(0)
        val adb =
            PerformanceAdb(
                loops = mapOf(PerformanceLoop.FRAMES to frameLoop(gfxinfo14(pid = 10, frames = listOf(1, 2)))),
                reads = listOf(gfxinfo14(pid = 10, frames = listOf(0, 1)), gfxinfo14(pid = 10, frames = listOf(2, 3, 1_000_000))),
            )
        // The capture starts 1 ms after the device drew frame 0.
        clock.set(start - offset + 1_000_000)
        val capture =
            runBlocking {
                val sampler = sampler(adb, PerformanceOptions(frames = true)) { clock.addAndGet(1_000) + offset }
                sampler.start()
                adb.awaitDrained()
                // Let the device "run" to frame 3.
                clock.set(vsync(3) - offset + 1_000_000)
                sampler.stop()
            }
        val mapping = capture.deviceClock
        assertEquals(offset, mapping.deviceMinusHostNs)
        assertEquals(1_000L, mapping.uncertaintyNs)
        assertEquals(0L, mapping.driftNs)
        // Frame 0 precedes the start; the far-future frame follows the stop.
        assertEquals(listOf(1, 2, 3).map(::vsync), capture.framesList.map { it.intendedVsyncNs })
        assertEquals(capture.framesList.map { it.intendedVsyncNs - offset }, capture.framesList.map { it.hostMonotonicNs })
    }

    @Test
    fun `memory and process samples follow the package across a restart`() {
        val adb =
            PerformanceAdb(
                loops =
                    mapOf(
                        PerformanceLoop.MEMORY to
                            loopOutput(
                                10 to PerformanceFixtures.meminfo11(pid = 10),
                                null to "",
                                11 to PerformanceFixtures.meminfo11(pid = 11),
                                12 to "No process found for: 12",
                            ),
                        // The loop's first line is the device's USER_HZ; samples are counted in it.
                        PerformanceLoop.PROCESS to "@@TAP-HZ 250\n" +
                            loopOutput(
                                10 to PerformanceFixtures.proc(pid = 10, utime = 100, stime = 10),
                                10 to PerformanceFixtures.proc(pid = 10, utime = 150, stime = 20),
                                10 to "cat: /proc/10/stat: Permission denied",
                            ),
                    ),
            )
        val capture =
            runBlocking {
                val sampler = sampler(adb, PerformanceOptions(frames = false, memoryIntervalMs = 1_000, processIntervalMs = 100))
                sampler.start()
                adb.awaitDrained()
                sampler.stop()
            }

        assertEquals(listOf(10, 11), capture.memoryList.map { it.pid })
        assertEquals(listOf(100L, 150L), capture.processList.map { it.userTicks })
        assertEquals(listOf(250, 250), capture.processList.map { it.ticksPerSecond })
        assertTrue(capture.memoryList.all { it.hostMonotonicNs > 0 })
        val kinds = capture.eventsList.map { it.kind to it.pid }
        assertTrue(PERFORMANCE_EVENT_PROCESS_STARTED to 10 in kinds, kinds.toString())
        assertTrue(PERFORMANCE_EVENT_PROCESS_GONE to 10 in kinds, kinds.toString())
        assertTrue(PERFORMANCE_EVENT_PROCESS_STARTED to 11 in kinds, kinds.toString())
        // A read the shell refused is reported, not dropped silently.
        assertTrue(capture.eventsList.any { it.kind == PERFORMANCE_EVENT_READ_FAILED && "Permission denied" in it.detail })
        assertTrue(capture.eventsList.zipWithNext().all { (a, b) -> a.hostMonotonicNs <= b.hostMonotonicNs })
    }

    @Test
    fun `a full buffer stops its source and says so`() {
        val adb =
            PerformanceAdb(
                loops =
                    mapOf(
                        PerformanceLoop.MEMORY to
                            loopOutput(
                                10 to PerformanceFixtures.meminfo11(pid = 10),
                                10 to PerformanceFixtures.meminfo11(pid = 10),
                                10 to PerformanceFixtures.meminfo11(pid = 10),
                            ),
                    ),
            )
        val capture =
            runBlocking {
                val sampler = sampler(adb, PerformanceOptions(frames = false, memoryIntervalMs = 250, maxMemorySamples = 2))
                sampler.start()
                adb.awaitDrained()
                sampler.stop()
            }
        assertEquals(2, capture.memoryCount)
        assertEquals(
            listOf(PERFORMANCE_SOURCE_MEMORY),
            capture.eventsList.filter { it.kind == PERFORMANCE_EVENT_LIMIT_REACHED }.map { it.source },
        )
    }

    @Test
    fun `a sampler that ends early is a read failure`() {
        val adb = PerformanceAdb(loops = mapOf(PerformanceLoop.FRAMES to "adb: device 'emulator-5554' not found\n"))
        val capture =
            runBlocking {
                val sampler = sampler(adb, PerformanceOptions(frames = true))
                sampler.start()
                adb.awaitDrained()
                // The reader reports the end right after draining; give it a moment.
                Thread.sleep(200)
                sampler.stop()
            }
        assertTrue(
            capture.eventsList.any {
                it.kind == PERFORMANCE_EVENT_READ_FAILED && it.source == PERFORMANCE_SOURCE_FRAMES && "not found" in it.detail
            },
            capture.eventsList.toString(),
        )
    }

    @Test
    fun `nothing to sample is refused`() {
        assertFailsWith<IllegalArgumentException> { PerformanceOptions(frames = false) }
    }
}
