package io.github.noamcohen48.tap.host

import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class HeapDumpTest {
    private val id = "0123456789abcdef0123456789abcdef"
    private val path = "/data/local/tmp/tap-$id.hprof"
    private val fileKey = "file:$path"
    private val clock = AtomicLong(0)

    private fun dump(
        host: HeapHost,
        collectGarbage: Boolean = false,
        target: Path = Files.createTempFile("heap", ".hprof"),
    ) = runBlocking { takeHeapDump(host, "com.example", collectGarbage, target, now = { clock.addAndGet(1_000) }, id = id) }

    @Test
    fun `the main process is dumped, pulled and the device file removed`() {
        val host = HeapHost()
        val target = Files.createTempFile("heap", ".hprof")
        val file = dump(host, collectGarbage = true, target = target)

        assertEquals(listOf(fileKey), host.captured)
        assertEquals(listOf(Triple(1234, path, true)), host.adb.dumps)
        assertEquals(listOf(path), host.adb.pulled)
        assertEquals("hprof", Files.readString(target))
        assertEquals(listOf<Pair<String, String?>>(fileKey to null), host.adb.written)
        assertEquals(1234, file.pid)
        assertEquals(5L, file.sizeBytes)
        assertTrue(file.finishedNs > file.startedNs)
    }

    @Test
    fun `an app Android will not dump is refused and nothing is left behind`() {
        val host = HeapHost(output = "java.lang.SecurityException: Process not debuggable: com.example\n\tat com.android...", exit = 255)
        val refused = assertFailsWith<HeapDumpException> { dump(host) }
        assertContains(refused.message!!, "Process not debuggable")
        assertTrue(host.adb.pulled.isEmpty())
        assertEquals(listOf<Pair<String, String?>>(fileKey to null), host.adb.written)
    }

    @Test
    fun `the exception line is the refusal, also after Android 14's preamble`() {
        val api34 =
            """
            Exception occurred while executing 'dumpheap':
            java.lang.SecurityException: Process not debuggable: com.android.systemui
            	at com.android.server.am.ActivityManagerService.dumpHeap(ActivityManagerService.java:17950)
            """.trimIndent()
        assertEquals("java.lang.SecurityException: Process not debuggable: com.android.systemui", HeapDumps.failure(api34))
        assertEquals("Error: no such process", HeapDumps.failure("Error: no such process"))
        assertEquals(null, HeapDumps.failure("Waiting for dump to finish..."))
    }

    @Test
    fun `an empty dump, no process and an old Android are refused`() {
        val empty = HeapHost(size = 0)
        assertContains(assertFailsWith<HeapDumpException> { dump(empty) }.message!!, "no heap dump")
        assertEquals(listOf<Pair<String, String?>>(fileKey to null), empty.adb.written)

        val stopped = HeapHost(pids = emptyList())
        assertContains(assertFailsWith<HeapDumpException> { dump(stopped) }.message!!, "no running process")
        assertTrue(stopped.captured.isEmpty())

        val old = HeapHost(apiLevel = 28)
        assertFailsWith<UnsupportedApiException> { dump(old) }
        assertTrue(old.adb.dumps.isEmpty())
    }

    private class HeapHost(
        private val apiLevel: Int = 34,
        pids: List<Int> = listOf(1234),
        output: String = "Waiting for dump to finish...\n",
        exit: Int = 0,
        size: Long = 5,
    ) : SystemTraceHost {
        override val adb = HeapAdb(pids, output, exit, size)
        override val serial = "emulator-5554"
        val captured = mutableListOf<String>()

        override suspend fun apiLevel(): Int = apiLevel

        override suspend fun change(values: Map<String, String?>) = error("a heap dump changes no setting")

        override suspend fun captureBeforeChange(keys: List<String>) {
            captured += keys
        }

        override suspend fun <T> guard(block: suspend () -> T): T = block()
    }

    private class HeapAdb(
        private val pids: List<Int>,
        private val output: String,
        private val exit: Int,
        private val size: Long,
    ) : Adb("fake-adb") {
        val dumps = mutableListOf<Triple<Int, String, Boolean>>()
        val pulled = mutableListOf<String>()
        val written = mutableListOf<Pair<String, String?>>()

        override suspend fun processIds(
            serial: String,
            packageName: String,
        ): List<Int> = pids

        override val profiling =
            object : AdbProfiling(this) {
                override suspend fun dumpHeap(
                    serial: String,
                    pid: Int,
                    path: String,
                    collectGarbage: Boolean,
                ): Result {
                    dumps += Triple(pid, path, collectGarbage)
                    return Result(exit, output)
                }
            }

        override val files =
            object : AdbFiles(this) {
                override suspend fun fileInfo(
                    serial: String,
                    path: String,
                ): DeviceFileInfo = DeviceFileInfo(regular = true, sizeBytes = size)

                override suspend fun pull(
                    serial: String,
                    devicePath: String,
                    local: Path,
                    timeoutMs: Long,
                ) {
                    pulled += devicePath
                    Files.writeString(local, "hprof")
                }
            }

        override val state =
            object : DeviceStateCommands(this) {
                override suspend fun write(
                    serial: String,
                    key: String,
                    value: String?,
                ) {
                    written += key to value
                }
            }
    }
}
