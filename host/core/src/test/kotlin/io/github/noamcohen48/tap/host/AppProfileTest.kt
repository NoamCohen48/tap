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
import kotlin.test.assertTrue

class AppProfileTest {
    private val id = "0123456789abcdef0123456789abcdef"
    private val perfData = "/data/local/tmp/tap-$id.perf.data"
    private val methodTrace = "/data/local/tmp/tap-$id.trace"
    private val clock = AtomicLong(0)

    private fun profile(
        host: ProfileHost,
        config: AppProfileConfig,
    ) = AppProfile(host, "com.example", config, now = { clock.addAndGet(1_000) }, id = id)

    @Test
    fun `simpleperf records until SIGINT and its file is pulled and removed`() {
        val host = ProfileHost()
        host.adb.onSimpleperf = { it.err("@@TAP-PID 4321"); it.outRaw("STARTED") }
        val target = Files.createTempFile("profile", ".perf.data")
        val file =
            runBlocking {
                val profile = profile(host, AppProfileConfig.CpuSampling(frequencyHz = 500, callGraph = AppProfileConfig.CallGraph.FRAME_POINTER))
                profile.start()
                host.adb.process.err("simpleperf I cmd_record.cpp:891] Samples recorded: 812. Samples lost: 0.")
                profile.stop(target)
            }

        assertEquals(listOf("file:$perfData"), host.captured)
        assertEquals(listOf("com.example", perfData, "cpu-clock", "500", "--call-graph fp", "60"), host.adb.simpleperf)
        assertEquals(listOf(4321 to "INT"), host.adb.signals)
        assertEquals(listOf(perfData), host.adb.pulled)
        assertEquals("profile", Files.readString(target))
        assertEquals(listOf<Pair<String, String?>>("file:$perfData" to null), host.adb.written)
        assertEquals(AppProfiles.PERF_DATA_FORMAT, file.format)
        assertContains(file.profilerOutput, "Samples recorded: 812")
        assertFalse("@@TAP-PID" in file.profilerOutput)
        assertFalse(file.endedBeforeStop)
        assertTrue(file.finishedNs > file.startedNs)
    }

    @Test
    fun `an app Android will not profile is refused with simpleperf's reason and nothing is left behind`() {
        val host = ProfileHost()
        host.adb.onSimpleperf = {
            it.err("@@TAP-PID 9")
            it.err("simpleperf E environment.cpp:825] Package com.example doesn't exist or isn't debuggable/profileable.")
            it.exit(1)
        }
        val error = assertFailsWith<AppProfileException> { runBlocking { profile(host, AppProfileConfig.CpuSampling()).start() } }
        assertContains(error.message!!, "Package com.example doesn't exist or isn't debuggable/profileable.")
        assertEquals(listOf<Pair<String, String?>>("file:$perfData" to null), host.adb.written)
    }

    @Test
    fun `a profile simpleperf ended by itself reports it`() {
        val host = ProfileHost()
        host.adb.onSimpleperf = { it.err("@@TAP-PID 7"); it.out("STARTED") }
        val file =
            runBlocking {
                val profile = profile(host, AppProfileConfig.CpuSampling(maxSeconds = 1))
                profile.start()
                host.adb.process.exit(0)
                profile.stop(Files.createTempFile("profile", ".perf.data"))
            }
        assertTrue(file.endedBeforeStop)
        assertTrue(host.adb.signals.isEmpty())
    }

    @Test
    fun `a method trace samples the main process and waits for ART to write the file`() {
        val host = ProfileHost(sizes = mutableListOf(0, 100, 4096, 4096))
        val target = Files.createTempFile("profile", ".trace")
        val (pid, file) =
            runBlocking {
                val profile = profile(host, AppProfileConfig.MethodTrace(samplingIntervalUs = 500))
                profile.start()
                profile.pid to profile.stop(target)
            }
        assertEquals(1234, pid)
        assertEquals(listOf("start 1234 $methodTrace 500", "stop 1234"), host.adb.am)
        assertEquals(4096L, file.sizeBytes)
        assertEquals(AppProfiles.METHOD_TRACE_FORMAT, file.format)
        assertEquals(listOf(methodTrace), host.adb.pulled)
        assertEquals(listOf<Pair<String, String?>>("file:$methodTrace" to null), host.adb.written)
    }

    @Test
    fun `every call streams the method trace, and close stops it without keeping it`() {
        val host = ProfileHost()
        runBlocking {
            val profile = profile(host, AppProfileConfig.MethodTrace(everyCall = true))
            profile.start()
            profile.close()
            profile.close()
        }
        assertEquals(listOf("start 1234 $methodTrace streaming", "stop 1234"), host.adb.am)
        assertTrue(host.adb.pulled.isEmpty())
        assertEquals(listOf<Pair<String, String?>>("file:$methodTrace" to null), host.adb.written)
    }

    @Test
    fun `a method trace Android refuses or whose process ended is an error`() {
        val refused =
            ProfileHost(
                amOutput =
                    "Exception occurred while executing 'profile':\n" +
                        "java.lang.SecurityException: Process not debuggable, and not profileable by shell: com.example\n\tat com.android...",
                amExit = 255,
            )
        val error = assertFailsWith<AppProfileException> { runBlocking { profile(refused, AppProfileConfig.MethodTrace()).start() } }
        assertContains(error.message!!, "not profileable by shell")
        assertEquals(listOf("start 1234 $methodTrace 1000"), refused.adb.am, "a trace that never started is not stopped")
        assertEquals(listOf<Pair<String, String?>>("file:$methodTrace" to null), refused.adb.written)

        val ended = ProfileHost()
        val gone =
            assertFailsWith<AppProfileException> {
                runBlocking {
                    val profile = profile(ended, AppProfileConfig.MethodTrace())
                    profile.start()
                    ended.adb.pids = listOf(5678)
                    profile.stop(Files.createTempFile("profile", ".trace"))
                }
            }
        assertContains(gone.message!!, "ended")

        val stopped = ProfileHost(pids = emptyList())
        assertContains(assertFailsWith<AppProfileException> { runBlocking { profile(stopped, AppProfileConfig.MethodTrace()).start() } }.message!!, "no running process")
        assertTrue(stopped.captured.isEmpty())
    }

    @Test
    fun `bad values and old Android are refused before anything runs`() {
        val host = ProfileHost()
        assertFailsWith<AppProfileException> { runBlocking { profile(host, AppProfileConfig.CpuSampling(frequencyHz = 0)).start() } }
        assertFailsWith<AppProfileException> { runBlocking { profile(host, AppProfileConfig.CpuSampling(event = "cpu-clock; reboot")).start() } }
        assertFailsWith<AppProfileException> { runBlocking { profile(host, AppProfileConfig.MethodTrace(samplingIntervalUs = 10)).start() } }
        assertFailsWith<UnsupportedApiException> { runBlocking { profile(ProfileHost(apiLevel = 28), AppProfileConfig.CpuSampling()).start() } }
        assertTrue(host.captured.isEmpty())
    }

    @Test
    fun `simpleperf's error lines are the refusal`() {
        assertEquals(
            "Package x doesn't exist or isn't debuggable/profileable.",
            AppProfiles.failure("simpleperf W kallsyms.cpp:163] Access restricted\nsimpleperf E environment.cpp:825] Package x doesn't exist or isn't debuggable/profileable.\n"),
        )
        assertEquals("java.lang.IllegalArgumentException: Unknown process: 9", AppProfiles.failure("Exception occurred while executing:\njava.lang.IllegalArgumentException: Unknown process: 9\n"))
        assertEquals(null, AppProfiles.failure("simpleperf I cmd_record.cpp:891] Samples recorded: 0."))
    }

    private class ProfileHost(
        private val apiLevel: Int = 34,
        pids: List<Int> = listOf(1234),
        sizes: MutableList<Long> = mutableListOf(7),
        amOutput: String = "",
        amExit: Int = 0,
    ) : SystemTraceHost {
        override val adb = ProfileAdb(pids, sizes, amOutput, amExit)
        override val serial = "emulator-5554"
        val captured = mutableListOf<String>()

        override suspend fun apiLevel(): Int = apiLevel

        override suspend fun change(values: Map<String, String?>) = error("a profile changes no setting")

        override suspend fun captureBeforeChange(keys: List<String>) {
            captured += keys
        }

        override suspend fun <T> guard(block: suspend () -> T): T = block()
    }

    private class ProfileAdb(
        var pids: List<Int>,
        private val sizes: MutableList<Long>,
        private val amOutput: String,
        private val amExit: Int,
    ) : Adb("fake-adb") {
        val simpleperf = mutableListOf<String>()
        val am = mutableListOf<String>()
        val signals = mutableListOf<Pair<Int, String>>()
        val pulled = mutableListOf<String>()
        val written = mutableListOf<Pair<String, String?>>()
        var onSimpleperf: (FakeProcess) -> Unit = {}
        lateinit var process: FakeProcess

        override val profiling =
            object : AdbProfiling(this) {
                override fun startSimpleperf(
                    serial: String,
                    packageName: String,
                    path: String,
                    event: String,
                    frequencyHz: Int,
                    callGraph: List<String>,
                    maxSeconds: Int,
                ): Process {
                    simpleperf += listOf(packageName, path, event, frequencyHz.toString(), callGraph.joinToString(" "), maxSeconds.toString())
                    process = FakeProcess()
                    onSimpleperf(process)
                    return process
                }

                override suspend fun startMethodTrace(
                    serial: String,
                    pid: Int,
                    path: String,
                    samplingIntervalUs: Int?,
                ): Result {
                    am += "start $pid $path ${samplingIntervalUs ?: "streaming"}"
                    return Result(amExit, amOutput)
                }

                override suspend fun stopMethodTrace(
                    serial: String,
                    pid: Int,
                ): Result {
                    am += "stop $pid"
                    return Result(0, "")
                }
            }

        override suspend fun signal(
            serial: String,
            pid: Int,
            signal: String,
        ): Boolean {
            signals += pid to signal
            process.exit(0)
            return true
        }

        override suspend fun processIds(
            serial: String,
            packageName: String,
        ): List<Int> = pids

        override val files =
            object : AdbFiles(this) {
                override suspend fun fileInfo(
                    serial: String,
                    path: String,
                ): DeviceFileInfo = DeviceFileInfo(regular = true, sizeBytes = if (sizes.size > 1) sizes.removeAt(0) else sizes.single())

                override suspend fun pull(
                    serial: String,
                    devicePath: String,
                    local: Path,
                    timeoutMs: Long,
                ) {
                    pulled += devicePath
                    Files.writeString(local, "profile")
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

    /** A running `adb shell`: lines on stdout/stderr on demand, alive until [exit]. */
    private class FakeProcess : Process() {
        private val stdout = Lines()
        private val stderr = Lines()
        private val exited = CountDownLatch(1)

        @Volatile private var code = 0

        fun out(line: String) = stdout.put(line)

        /** Without a newline, as simpleperf writes `STARTED`. */
        fun outRaw(text: String) = stdout.putRaw(text)

        fun err(line: String) = stderr.put(line)

        fun exit(code: Int) {
            if (exited.count == 0L) return
            this.code = code
            stdout.end()
            stderr.end()
            exited.countDown()
        }

        override fun getInputStream(): InputStream = stdout

        override fun getErrorStream(): InputStream = stderr

        override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()

        override fun waitFor(): Int {
            exited.await()
            return code
        }

        override fun waitFor(
            timeout: Long,
            unit: TimeUnit,
        ): Boolean = exited.await(timeout, unit)

        override fun exitValue(): Int = if (exited.count == 0L) code else throw IllegalThreadStateException()

        override fun isAlive(): Boolean = exited.count > 0

        override fun destroy() = exit(137)
    }

    private class Lines : InputStream() {
        private val bytes = LinkedBlockingQueue<Int>()

        fun put(line: String) = putRaw("$line\n")

        fun putRaw(text: String) = text.toByteArray().forEach { bytes.put(it.toInt() and 0xff) }

        fun end() = bytes.put(-1)

        override fun read(): Int = bytes.take().also { if (it < 0) bytes.put(-1) }

        /** What has arrived, without waiting for a full buffer. */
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
}
