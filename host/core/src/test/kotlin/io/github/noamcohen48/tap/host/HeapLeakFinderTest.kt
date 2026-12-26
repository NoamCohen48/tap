package io.github.noamcohen48.tap.host

import com.sun.management.HotSpotDiagnosticMXBean
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.io.TempDir
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A real leak needs an Android dump: the device suites dump the fixture's LeakingActivity. */
class HeapLeakFinderTest {
    @TempDir lateinit var dir: Path

    @Test
    fun `a file that is not a heap dump is the caller's error`() =
        runBlocking<Unit> {
            val file = Files.write(dir.resolve("not.hprof"), "hello".toByteArray())
            assertFailsWith<AnalysisInputException> { HeapLeakFinder.find(file, computeRetainedSize = true, timeoutMs = 60_000) }
            Unit
        }

    @Test
    fun `a JVM heap dump has no Android metadata and is refused`() =
        runBlocking<Unit> {
            val file = dir.resolve("jvm.hprof")
            ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean::class.java).dumpHeap(file.toString(), true)
            val error = assertFailsWith<AnalysisInputException> { HeapLeakFinder.find(file, computeRetainedSize = false, timeoutMs = 120_000) }
            assertTrue(error.message!!.startsWith("Shark could not analyse the heap dump"))
        }
}
