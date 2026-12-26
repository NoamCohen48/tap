package io.github.noamcohen48.tap.host

import kotlinx.coroutines.runBlocking
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SystemTraceTest {
    private val propKey = "prop:persist.traced.enable"
    private val clock = AtomicLong(0)

    @Test
    fun `the built-in config follows the device's Android version`() {
        val config = SystemTraceConfig.BuiltIn(appPackages = listOf("com.example"), maxSeconds = 30)
        val api34 = SystemTraceConfigs.builtIn(config, 34)
        assertContains(api34, "name: \"android.surfaceflinger.frametimeline\"")
        assertContains(api34, "atrace_apps: \"com.example\"")
        assertContains(api34, "atrace_categories: \"gfx\"")
        assertContains(api34, "ftrace_events: \"sched/sched_switch\"")
        assertContains(api34, "size_kb: 32768")
        assertEquals(listOf("30000"), SystemTraceConfigs.topLevelValues(api34, "duration_ms"))
        assertFalse("frametimeline" in SystemTraceConfigs.builtIn(config, 29))
        val custom = SystemTraceConfigs.builtIn(config.copy(atraceCategories = listOf("sched", "sched")), 34)
        assertEquals(listOf("sched"), Regex("atrace_categories: \"(\\w+)\"").findAll(custom).map { it.groupValues[1] }.toList())
        assertFailsWith<IllegalArgumentException> { SystemTraceConfigs.builtIn(config.copy(maxSeconds = 3_601), 34) }
        assertFailsWith<IllegalArgumentException> { SystemTraceConfigs.builtIn(config.copy(bufferSizeKb = 100), 34) }
        assertFailsWith<IllegalArgumentException> { SystemTraceConfigs.builtIn(config.copy(appPackages = listOf("not a package")), 34) }
        assertFailsWith<IllegalArgumentException> { SystemTraceConfigs.builtIn(config.copy(atraceCategories = listOf("gfx\" }")), 34) }
    }

    @Test
    fun `heap profiles go to their own buffer, the Java graph only from Android 11`() {
        val plain = SystemTraceConfigs.builtIn(SystemTraceConfig.BuiltIn(), 34)
        assertFalse("heapprofd" in plain || "java_hprof" in plain || "DISCARD" in plain)
        val config = SystemTraceConfig.BuiltIn(nativeHeapPackages = listOf("com.example", "com.example"), javaHeapPackages = listOf("com.example"))
        val text = SystemTraceConfigs.builtIn(config, 34)
        assertContains(text, "size_kb: ${SystemTraceConfigs.HEAP_BUFFER_KB}\n  fill_policy: DISCARD")
        assertContains(text, "name: \"android.heapprofd\"\n    target_buffer: 2")
        assertContains(text, "sampling_interval_bytes: 4096")
        assertEquals(1, Regex("process_cmdline: \"com.example\"").findAll(text.substringBefore("java_hprof")).count())
        assertContains(text, "name: \"android.java_hprof\"\n    target_buffer: 2\n    java_hprof_config {\n      process_cmdline: \"com.example\"")
        assertContains(SystemTraceConfigs.builtIn(config.copy(nativeHeapSamplingBytes = 1), 34), "sampling_interval_bytes: 1\n")
        assertFailsWith<IllegalArgumentException> { SystemTraceConfigs.builtIn(config.copy(nativeHeapSamplingBytes = 0), 34) }
        assertFailsWith<IllegalArgumentException> { SystemTraceConfigs.builtIn(config.copy(javaHeapPackages = listOf("x\" }")), 34) }
        val host = TraceHost(apiLevel = 29)
        val error = assertFailsWith<UnsupportedApiException> { runBlocking { trace(host, config).start() } }
        assertContains(error.message.orEmpty(), "Java heap graphs")
        assertTrue(host.captured.isEmpty())
    }

    @Test
    fun `a caller's config needs exactly one top-level duration`() {
        val nested =
            """
            # duration_ms: 1 in a comment
            buffers { size_kb: 1024 }
            data_sources { config { name: "duration_ms: 5" android_power_config { battery_poll_ms: 100 duration_ms: 7 } } }
            duration_ms: 10000
            """.trimIndent()
        assertEquals(listOf("10000"), SystemTraceConfigs.topLevelValues(nested, "duration_ms"))
        assertEquals(nested, SystemTraceConfigs.checkText(nested))
        assertFailsWith<IllegalArgumentException> { SystemTraceConfigs.checkText("buffers { size_kb: 1024 }") }
        assertFailsWith<IllegalArgumentException> { SystemTraceConfigs.checkText("duration_ms: 0") }
        assertFailsWith<IllegalArgumentException> { SystemTraceConfigs.checkText("duration_ms: 3600001") }
        assertFailsWith<IllegalArgumentException> { SystemTraceConfigs.checkText("duration_ms: 1000\nduration_ms: 2000") }
        assertFailsWith<IllegalArgumentException> { SystemTraceConfigs.checkText("duration_ms: 1000\n" + "#".repeat(70_000)) }
        assertEquals(listOf("5"), SystemTraceConfigs.topLevelValues("duration_ms:5", "duration_ms"))
    }

    @Test
    fun `a trace is started, stopped with SIGTERM and streamed to the host`() {
        val host = TraceHost(apiLevel = 34)
        host.adb.onStart = { it.print("@@TAP-PID 4321", "Connected to the Perfetto traced service, TTL: 70s") }
        val trace = trace(host, SystemTraceConfig.BuiltIn(appPackages = listOf("com.example"))) { clock.addAndGet(1_000) + 5_000_000 }
        val target = Files.createTempFile("trace", ".bin")
        val file =
            runBlocking {
                trace.start()
                trace.stop(target)
            }

        assertTrue(host.captured.isEmpty(), "nothing is written on the device")
        assertTrue(host.changes.isEmpty(), "API 34 runs the tracing service already")
        assertContains(host.adb.config, "atrace_apps: \"com.example\"")
        assertEquals(listOf(4321 to "TERM"), host.adb.signals)
        assertEquals("trace", Files.readString(target))
        assertTrue(host.adb.written.isEmpty())
        assertEquals(5L, file.sizeBytes)
        assertFalse(file.endedBeforeStop)
        assertContains(file.perfettoOutput, "Connected to the Perfetto traced service")
        assertFalse("@@TAP-PID" in file.perfettoOutput)
        assertNotNull(file.deviceClock)
        assertTrue(file.finishedNs > file.startedNs)
    }

    @Test
    fun `on Android 10 the tracing service is turned on first`() {
        val host = TraceHost(apiLevel = 29, traced = "0")
        host.adb.onStart = { it.print("@@TAP-PID 7", "Connected to the Perfetto traced service, TTL: 11s") }
        val trace = trace(host, SystemTraceConfig.Text("duration_ms: 1000"))
        runBlocking {
            trace.start()
            host.process.exit()
            trace.stop(Files.createTempFile("trace", ".bin"))
        }

        assertEquals(listOf<Map<String, String?>>(mapOf(propKey to "1")), host.changes)
        assertTrue(host.adb.signals.isEmpty(), "a trace that already ended is not signalled")
    }

    @Test
    fun `on Android 10 heapprofd is turned on for a native heap profile`() {
        val host = TraceHost(apiLevel = 29)
        host.adb.onStart = { it.print("@@TAP-PID 7", "Connected to the Perfetto traced service, TTL: 11s") }
        runBlocking {
            trace(host, SystemTraceConfig.BuiltIn()).also { it.start() }.close()
            assertTrue(host.changes.isEmpty(), "no native heap, no heapprofd")
            trace(host, SystemTraceConfig.BuiltIn(nativeHeapPackages = listOf("com.example"))).also { it.start() }.close()
        }
        assertEquals(listOf<Map<String, String?>>(mapOf("prop:persist.heapprofd.enable" to "1")), host.changes)
        val api30 = TraceHost(apiLevel = 30)
        api30.adb.onStart = host.adb.onStart
        runBlocking { trace(api30, SystemTraceConfig.Text("data_sources { config { name: \"android.heapprofd\" } }\nduration_ms: 1000")).also { it.start() }.close() }
        assertTrue(api30.changes.isEmpty(), "Android 11 runs heapprofd on demand")
    }

    @Test
    fun `a trace that ended by itself reports it`() {
        val host = TraceHost(apiLevel = 34)
        host.adb.onStart = { it.print("@@TAP-PID 7", "Connected to the Perfetto traced service, TTL: 11s") }
        val trace = trace(host, SystemTraceConfig.Text("duration_ms: 1000"))
        val file =
            runBlocking {
                trace.start()
                host.process.print("Wrote 5 bytes")
                host.process.exit()
                trace.stop(Files.createTempFile("trace", ".bin"))
            }
        assertTrue(file.endedBeforeStop)
        assertContains(file.perfettoOutput, "Wrote 5 bytes")
    }

    @Test
    fun `perfetto that fails at start is an error with its output and leaves nothing behind`() {
        val host = TraceHost(apiLevel = 34)
        host.adb.onStart = { process ->
            process.print("@@TAP-PID 9", "Could not connect to the Perfetto traced service")
            process.exit()
        }
        val trace = trace(host, SystemTraceConfig.Text("duration_ms: 1000"))
        val error = assertFailsWith<SystemTraceException> { runBlocking { trace.start() } }
        assertContains(error.message.orEmpty(), "Could not connect")
        assertTrue(host.process.destroyed)
    }

    @Test
    fun `a trace perfetto never wrote is an error`() {
        val host = TraceHost(apiLevel = 34, traceBytes = null)
        host.adb.onStart = { it.print("@@TAP-PID 7", "Connected to the Perfetto traced service, TTL: 11s", "No data sources started") }
        val trace = trace(host, SystemTraceConfig.Text("duration_ms: 1000"))
        val error =
            assertFailsWith<SystemTraceException> {
                runBlocking {
                    trace.start()
                    trace.stop(Files.createTempFile("trace", ".bin"))
                }
            }
        assertContains(error.message.orEmpty(), "No data sources started")
    }

    @Test
    fun `below Android 10 nothing runs`() {
        val host = TraceHost(apiLevel = 28)
        assertFailsWith<UnsupportedApiException> { runBlocking { trace(host, SystemTraceConfig.BuiltIn()).start() } }
        assertTrue(host.captured.isEmpty())
    }

    @Test
    fun `close kills perfetto without keeping a trace`() {
        val host = TraceHost(apiLevel = 34)
        host.adb.onStart = { it.print("@@TAP-PID 4321", "Connected to the Perfetto traced service, TTL: 11s") }
        val trace = trace(host, SystemTraceConfig.Text("duration_ms: 1000"))
        runBlocking {
            trace.start()
            trace.close()
        }
        assertEquals(listOf(4321 to "KILL"), host.adb.signals)
        assertTrue(host.process.destroyed)
    }

    private fun trace(
        host: TraceHost,
        config: SystemTraceConfig,
        deviceClock: suspend () -> Long? = { null },
    ) = SystemTrace(host, config, deviceClock, now = { clock.addAndGet(1_000) })

    private class TraceHost(
        private val apiLevel: Int,
        traced: String? = "1",
        traceBytes: String? = "trace",
    ) : SystemTraceHost {
        override val adb = TraceAdb(traced, traceBytes)
        override val serial = "emulator-5554"
        val changes = mutableListOf<Map<String, String?>>()
        val captured = mutableListOf<String>()
        val process get() = adb.process

        override suspend fun apiLevel(): Int = apiLevel

        override suspend fun change(values: Map<String, String?>) {
            changes += values
            values.forEach { (key, value) -> adb.values[key] = value }
        }

        override suspend fun captureBeforeChange(keys: List<String>) {
            captured += keys
        }

        override suspend fun <T> guard(block: suspend () -> T): T = block()
    }

    private class TraceAdb(
        traced: String?,
        private val traceBytes: String?,
    ) : Adb("fake-adb") {
        val values = mutableMapOf<String, String?>("prop:persist.traced.enable" to traced)
        val signals = mutableListOf<Pair<Int, String>>()
        val written = mutableListOf<Pair<String, String?>>()
        var config = ""
        var onStart: (TraceProcess) -> Unit = {}
        lateinit var process: TraceProcess

        override val profiling =
            object : AdbProfiling(this) {
                override fun startPerfetto(
                    serial: String,
                    configText: String,
                ): Process {
                    config = configText
                    process = TraceProcess(traceBytes)
                    onStart(process)
                    return process
                }
            }

        override suspend fun signal(
            serial: String,
            pid: Int,
            signal: String,
        ): Boolean {
            signals += pid to signal
            process.exit()
            return true
        }

        override suspend fun processRunning(
            serial: String,
            name: String,
        ): Boolean =
            if (name == "heapprofd") values["prop:persist.heapprofd.enable"] == "1" else values["prop:persist.traced.enable"] == "1"

        override val state =
            object : DeviceStateCommands(this) {
                override suspend fun read(
                    serial: String,
                    key: String,
                ): String? = values[key]

                override suspend fun write(
                    serial: String,
                    key: String,
                    value: String?,
                ) {
                    written += key to value
                }
            }

    }

    /** Bytes put on demand, read without waiting for a full buffer; EOF after [end]. */
    private class QueueStream : InputStream() {
        private val bytes = LinkedBlockingQueue<Int>()

        fun put(data: ByteArray) = data.forEach { bytes.put(it.toInt() and 0xff) }

        fun end() = bytes.put(-1)

        override fun read(): Int = bytes.take().also { if (it < 0) bytes.put(-1) }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            if (len == 0) return 0
            val first = read()
            if (first < 0) return -1
            b[off] = first.toByte()
            var n = 1
            while (n < len) {
                val next = bytes.peek() ?: break
                if (next < 0) break
                b[off + n++] = bytes.take().toByte()
            }
            return n
        }
    }

    /**
     * A running perfetto: log lines on stderr on demand, alive until [exit], which first writes
     * the trace to stdout unless the process was destroyed.
     */
    private class TraceProcess(
        private val traceBytes: String?,
    ) : Process() {
        private val stdout = QueueStream()
        private val stderr = QueueStream()
        private val exited = CountDownLatch(1)

        @Volatile var destroyed = false

        fun print(vararg lines: String) = lines.forEach { line -> stderr.put("$line\n".toByteArray()) }

        fun exit() {
            if (exited.count == 0L) return
            if (!destroyed) traceBytes?.let { stdout.put(it.toByteArray()) }
            stdout.end()
            stderr.end()
            exited.countDown()
        }

        override fun getInputStream(): InputStream = stdout

        override fun getErrorStream(): InputStream = stderr

        override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()

        override fun waitFor(): Int {
            exited.await()
            return 0
        }

        override fun waitFor(
            timeout: Long,
            unit: TimeUnit,
        ): Boolean = exited.await(timeout, unit)

        override fun exitValue(): Int = if (exited.count == 0L) 0 else throw IllegalThreadStateException()

        override fun isAlive(): Boolean = exited.count > 0

        override fun destroy() {
            destroyed = true
            exit()
        }
    }
}
