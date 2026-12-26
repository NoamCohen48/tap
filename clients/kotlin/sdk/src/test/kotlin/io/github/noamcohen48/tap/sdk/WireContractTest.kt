package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.InfoResponse
import io.github.noamcohen48.tap.api.v1.InfoRequest
import io.github.noamcohen48.tap.api.v1.AppServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.AttachRequest
import io.github.noamcohen48.tap.api.v1.AttachResponse
import io.github.noamcohen48.tap.api.v1.ClientConnectionServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.Closing
import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.ConnectRequest
import io.github.noamcohen48.tap.api.v1.ConnectResponse
import io.github.noamcohen48.tap.api.v1.DetachRequest
import io.github.noamcohen48.tap.api.v1.DetachResponse
import io.github.noamcohen48.tap.api.v1.DeviceServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.DisconnectRequest
import io.github.noamcohen48.tap.api.v1.DisconnectResponse
import io.github.noamcohen48.tap.api.v1.Done
import io.github.noamcohen48.tap.api.v1.DriverLogRequest
import io.github.noamcohen48.tap.api.v1.DriverLogResponse
import io.github.noamcohen48.tap.api.v1.ExecuteRequest
import io.github.noamcohen48.tap.api.v1.ExecuteResponse
import io.github.noamcohen48.tap.api.v1.FailureReason
import io.github.noamcohen48.tap.api.v1.ForceStopRequest
import io.github.noamcohen48.tap.api.v1.ForceStopResponse
import io.github.noamcohen48.tap.api.v1.InstallRequest
import io.github.noamcohen48.tap.api.v1.InstallResponse
import io.github.noamcohen48.tap.api.v1.GetVersionRequest
import io.github.noamcohen48.tap.api.v1.GetVersionResponse
import io.github.noamcohen48.tap.api.v1.IsInstalledRequest
import io.github.noamcohen48.tap.api.v1.IsInstalledResponse
import io.github.noamcohen48.tap.api.v1.ObserveRequest
import io.github.noamcohen48.tap.api.v1.ObserveResponse
import io.github.noamcohen48.tap.api.v1.Observing
import io.github.noamcohen48.tap.api.v1.ScreenshotRequest
import io.github.noamcohen48.tap.api.v1.ScreenshotResponse
import io.github.noamcohen48.tap.api.v1.StopRecordingResponse
import io.github.noamcohen48.tap.api.v1.StopRecordingStreamRequest
import io.github.noamcohen48.tap.api.v1.StopRecordingStreamResponse
import com.google.protobuf.ByteString
import io.grpc.ManagedChannel
import io.grpc.Status
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.writeBytes
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import io.github.noamcohen48.tap.api.v1.ImageFormat as WireImageFormat

/**
 * The tap.v1 wire contract as the Kotlin client speaks it: ownership on every device call,
 * absent-means-default timeouts, the typed Observe events, streamed install and client-side
 * screenshot verification.
 */
class WireContractTest {
    private lateinit var serverName: String
    private lateinit var grpcServer: io.grpc.Server
    private lateinit var channel: ManagedChannel
    private val connections = Connections()
    private val devices = Devices()
    private val apps = Apps()

    @BeforeEach
    fun start() {
        serverName = InProcessServerBuilder.generateName()
        grpcServer =
            InProcessServerBuilder
                .forName(serverName)
                .directExecutor()
                .addService(connections)
                .addService(devices)
                .addService(apps)
                .build()
                .start()
        channel = InProcessChannelBuilder.forName(serverName).directExecutor().build()
    }

    @AfterEach
    fun stop() {
        channel.shutdownNow()
        grpcServer.shutdownNow()
    }

    private fun client() = TapClient("inprocess:$serverName", channel)

    @Test
    fun `every call on an attached device names the owning connection`() =
        runBlocking<Unit> {
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    device.info()
                    device.screenshot()
                    device.driverLog()
                    device.app("com.test").isInstalled()
                    assertEquals(AppVersion("4.2", 420), device.app("com.test").version())
                    device.app("com.test").forceStop()
                    device.detach()
                }
            } finally {
                connection.close()
            }
            assertEquals(listOf("execute", "screenshot", "driverLog", "detach"), devices.owners.map { it.first })
            assertEquals(listOf("isInstalled", "getVersion", "forceStop"), apps.owners.map { it.first })
            assertTrue((devices.owners + apps.owners).all { it.second == "conn-1" }, "owners: ${devices.owners + apps.owners}")
        }

    @Test
    fun `attach sends no lease timeout unless the caller waits`() =
        runBlocking<Unit> {
            val connection = client().connect("test")
            try {
                tapScope {
                    connection.attachDevice("a").detach()
                    connection.attachDevice("b", options = DeviceOptions(waitForDevice = 5.seconds)).detach()
                }
                assertFalse(devices.attaches[0].hasLeaseTimeoutMs(), "absent = fail at once")
                assertEquals(5_000L, devices.attaches[1].leaseTimeoutMs)
                assertTrue(devices.attaches.all { it.clientConnectionId == "conn-1" && it.hasDefaultTimeoutMs() })
            } finally {
                connection.close()
            }
        }

    @Test
    fun `a closing event makes the connection unusable with the daemon's reason`() =
        runBlocking<Unit> {
            val connection = client().connect("test")
            try {
                connections.closeWith.complete("reaped: no heartbeat")
                withTimeout(5_000) { while (connection.isUsable) kotlinx.coroutines.delay(10) }
                val failure = assertFailsWith<ServerException> { tapScope { connection.attachDevice("a") } }
                assertTrue(failure.message!!.contains("reaped: no heartbeat"), failure.message)
                assertEquals(listOf("observing", "closing: reaped: no heartbeat"), connection.recentEvents)
            } finally {
                connection.close()
            }
        }

    @Test
    fun `a closing first event fails connect`() =
        runBlocking<Unit> {
            connections.closeFirst = "daemon shutting down"
            val failure = assertFailsWith<TapException> { client().connect("test") }
            assertTrue(failure.message!!.contains("daemon shutting down"), failure.message)
        }

    @Test
    fun `PERMISSION_DENIED maps to a foreign-connection error`() =
        runBlocking<Unit> {
            devices.denyExecute = true
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    val failure = assertFailsWith<ServerException> { device.info() }
                    assertEquals("PERMISSION_DENIED", failure.status)
                    assertTrue(failure.message!!.contains("another client connection"), failure.message)
                    device.detach()
                }
            } finally {
                connection.close()
            }
        }

    @Test
    fun `install streams a header then 1 MiB chunks of the local APK`() =
        runBlocking<Unit> {
            val apk = Files.createTempFile("tap-test", ".apk")
            val bytes = ByteArray(INSTALL_CHUNK_BYTES * 2 + 123) { (it % 251).toByte() }
            apk.writeBytes(bytes)
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    device.app("com.test").install(apk, timeout = 9.seconds)
                    device.detach()
                }
                val parts = apps.installParts
                assertTrue(parts.first().hasHeader())
                val header = parts.first().header
                assertEquals(bytes.size.toLong(), header.sizeBytes)
                assertEquals(9_000L, header.timeoutMs)
                assertEquals("conn-1", header.app.clientConnectionId)
                assertEquals("com.test", header.app.packageName)
                val chunks = parts.drop(1).map { it.chunk }
                assertEquals(listOf(INSTALL_CHUNK_BYTES, INSTALL_CHUNK_BYTES, 123), chunks.map { it.size() })
                assertTrue(bytes.contentEquals(chunks.fold(ByteString.EMPTY, ByteString::concat).toByteArray()))
            } finally {
                connection.close()
                Files.deleteIfExists(apk)
            }
        }

    @Test
    fun `a JPEG screenshot is asked for and says what the driver encoded`() =
        runBlocking {
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    assertEquals(ImageFormat.PNG, device.screenshot().format)
                    val jpeg = device.screenshot(format = ImageFormat.JPEG)
                    assertEquals(ImageFormat.JPEG, jpeg.format)
                    assertEquals(1080 to 2400, jpeg.width to jpeg.height)
                    assertEquals("jpg", jpeg.extension)
                    devices.oldDriver = true
                    assertEquals(ImageFormat.PNG, device.screenshot(format = ImageFormat.JPEG).format)
                    device.detach()
                }
            } finally {
                connection.close()
            }
        }

    @Test
    fun `screenshot bytes are checked against the returned sha256`() =
        runBlocking<Unit> {
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    assertTrue(byteArrayOf(1, 2, 3).contentEquals(device.screenshot().bytes))
                    devices.corruptScreenshot = true
                    val failure = assertFailsWith<TapException> { device.screenshot() }
                    assertTrue(failure.message!!.contains("checksum"), failure.message)
                    device.detach()
                }
            } finally {
                connection.close()
            }
        }

    @Test
    fun `audio-only recording sends no video and runs until stopped, and bad arguments never reach the server`() =
        runBlocking<Unit> {
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    assertEquals(AudioSource.MIC, device.startRecording(video = false, audio = AudioSource.MIC))
                    assertFalse(devices.mediaStart!!.video)
                    assertEquals(AudioSource.MIC, devices.mediaStart!!.audioSource.toModel())
                    assertEquals(0L, devices.mediaStart!!.maxDurationMs)
                    devices.mediaStart = null
                    assertFailsWith<IllegalArgumentException> { device.startRecording(video = false) }
                    assertFailsWith<IllegalArgumentException> { device.startRecording(video = false, audio = AudioSource.MIC, maxDuration = (-1).seconds) }
                    assertFailsWith<IllegalArgumentException> { device.startRecording(video = false, audio = AudioSource.MIC, maxSize = 512) }
                    assertNull(devices.mediaStart)
                    device.detach()
                }
            } finally {
                connection.close()
            }
        }

    @Test
    fun `recording selects video and audio in one request and verifies the bytes`() = runBlocking<Unit> {
        val connection = client().connect("test")
        try {
            tapScope {
                val device = connection.attachDevice("emulator-5554")
                assertEquals(AudioSource.PLAYBACK, device.startRecording(audio = AudioSource.PLAYBACK, maxDuration = 1.5.seconds, maxSize = 512, name = "both"))
                assertEquals("conn-1", devices.mediaStart?.clientConnectionId)
                assertTrue(devices.mediaStart!!.video)
                assertEquals("both", devices.mediaStart!!.name)
                assertEquals(1_500L, devices.mediaStart!!.maxDurationMs)
                assertEquals(512, devices.mediaStart!!.maxSize)
                val recording = device.stopRecording("both")
                assertEquals("both", devices.mediaStop?.name)
                assertEquals(AudioLevel(-12.0, -20.0), recording.info?.audioLevel)
                assertEquals("mkv", recording.extension)
                assertTrue(recording.bytes.contentEquals(byteArrayOf(4, 5, 6)))
                assertEquals("conn-1", devices.mediaStop?.clientConnectionId)
                assertNull(device.startRecording())
                assertFalse(devices.mediaStart!!.hasMaxSize())
                devices.corruptMedia = true
                assertFailsWith<IllegalStateException> { device.stopRecording() }
                device.detach()
            }
        } finally {
            connection.close()
        }
    }

    @Test
    fun `performance capture sends its options and maps what came back`() = runBlocking<Unit> {
        val connection = client().connect("test")
        try {
            tapScope {
                val device = connection.attachDevice("emulator-5554")
                assertFailsWith<IllegalArgumentException> { device.startPerformanceCapture("com.test", frames = false) }
                assertFailsWith<IllegalArgumentException> { device.startPerformanceCapture("com.test", frameInterval = 50.milliseconds) }
                assertNull(devices.performanceStart)
                val capture =
                    device.app("com.test").capturePerformance(memoryInterval = 2.seconds, processInterval = 100.milliseconds, maxDuration = 30.seconds) {
                        assertEquals("conn-1", devices.performanceStart?.clientConnectionId)
                    }
                val start = devices.performanceStart!!
                assertEquals("com.test", start.packageName)
                assertTrue(start.frames)
                assertEquals(500, start.frameIntervalMs)
                assertEquals(2_000, start.memoryIntervalMs)
                assertEquals(100, start.processIntervalMs)
                assertEquals(30, start.maxSeconds)

                assertEquals(listOf("main"), capture.windows)
                assertEquals("main", capture.frames.first().window)
                assertEquals(null, capture.frames.first().oldestInputEventNs)
                val summary = checkNotNull(capture.frameSummary())
                // The flagged 50 ms frame is left out unless asked for.
                assertEquals(3, summary.count)
                assertEquals(30.milliseconds, summary.max)
                assertEquals(4, capture.frameSummary(includeFlagged = true)!!.count)
                assertEquals(listOf(30.milliseconds), capture.framesOver(20.milliseconds).map { it.duration })
                assertEquals(2, capture.between(1_500, 3_500).frames.size)
                // 15 ticks (150 ms of CPU) over 300 ms of host time.
                assertEquals(50.0, capture.cpuUsage().single().percent, 0.001)
                assertEquals(PerformanceEventKind.PROCESS_STARTED, capture.events.single().kind)
                assertEquals(1_000L, capture.deviceClock?.uncertaintyNs)
                assertNull(capture.deviceClock?.driftNs)
                assertEquals(72_000L, capture.memory.single().totalRssKb)
                assertNull(capture.memory.single().javaHeapKb)

                // A failing block still stops the capture, and its exception wins.
                devices.performanceStops = 0
                assertFailsWith<IllegalStateException> { device.app("com.test").capturePerformance { error("boom") } }
                assertEquals(1, devices.performanceStops)
                device.detach()
            }
        } finally {
            connection.close()
        }
    }

    @Test
    fun `a system trace sends its config and saves the verified file`() = runBlocking<Unit> {
        val connection = client().connect("test")
        try {
            tapScope {
                val device = connection.attachDevice("emulator-5554")
                assertFailsWith<IllegalArgumentException> { device.startSystemTrace(bufferSizeKb = 10) }
                assertNull(devices.traceStart)
                val target = Files.createTempDirectory("tap-trace").resolve("nested/trace.perfetto-trace")
                assertFailsWith<IllegalArgumentException> { device.startSystemTrace(nativeHeapSamplingBytes = 0) }
                val trace = device.systemTrace(
                    target,
                    appPackages = listOf("com.test"),
                    maxDuration = 20.seconds,
                    nativeHeapPackages = listOf("com.native"),
                    javaHeapPackages = listOf("com.java"),
                ) {
                    assertEquals("conn-1", devices.traceStart?.clientConnectionId)
                }
                val built = devices.traceStart!!.builtIn
                assertEquals(listOf("com.test"), built.appPackagesList)
                assertEquals(20, built.maxSeconds)
                assertEquals(32_768, built.bufferSizeKb)
                assertEquals(listOf("com.native"), built.nativeHeapPackagesList)
                assertEquals(4_096, built.nativeHeapSamplingBytes)
                assertEquals(listOf("com.java"), built.javaHeapPackagesList)
                assertEquals(listOf<Byte>(1, 2, 3), Files.readAllBytes(target).toList())
                assertEquals(target.toAbsolutePath(), trace.path)
                assertEquals(3L, trace.sizeBytes)
                assertEquals("perfetto-trace", trace.format)
                assertTrue(trace.endedBeforeStop)
                assertEquals("Wrote 3 bytes", trace.perfettoOutput)
                assertEquals(500L, trace.deviceClock?.uncertaintyNs)

                assertEquals("duration_ms: 1000", device.startSystemTrace("duration_ms: 1000"))
                assertEquals("duration_ms: 1000", devices.traceStart!!.configText)
                devices.corruptTrace = true
                assertFailsWith<IllegalStateException> { device.stopSystemTrace(target) }
                // The earlier file stays when a new one fails its checksum.
                assertEquals(listOf<Byte>(1, 2, 3), Files.readAllBytes(target).toList())
                device.detach()
            }
        } finally {
            connection.close()
        }
    }

    @Test
    fun `app profiles send their profiler and save the verified file`() = runBlocking<Unit> {
        val connection = client().connect("test")
        try {
            tapScope {
                val device = connection.attachDevice("emulator-5554")
                assertFailsWith<IllegalArgumentException> { device.startCpuProfile("com.test", frequencyHz = 0) }
                assertFailsWith<IllegalArgumentException> { device.startMethodTrace("com.test", samplingInterval = 10.microseconds) }
                assertNull(devices.profileStart)
                val target = Files.createTempDirectory("tap-profile").resolve("nested/app.perf.data")
                val profile =
                    device.app("com.test").cpuProfile(target, frequencyHz = 500, callGraph = CallGraph.FRAME_POINTER) {
                        assertEquals("conn-1", devices.profileStart?.clientConnectionId)
                    }
                val cpu = devices.profileStart!!
                assertEquals("com.test", cpu.packageName)
                assertEquals(500, cpu.cpuSampling.frequencyHz)
                assertEquals("cpu-clock", cpu.cpuSampling.event)
                assertEquals(io.github.noamcohen48.tap.api.v1.CpuSamplingConfig.CallGraph.CALL_GRAPH_FRAME_POINTER, cpu.cpuSampling.callGraph)
                assertEquals(60, cpu.cpuSampling.maxSeconds)
                assertEquals(listOf<Byte>(4, 5, 6), Files.readAllBytes(target).toList())
                assertEquals(target.toAbsolutePath(), profile.path)
                assertEquals("com.test", profile.packageName)
                assertEquals("simpleperf-perf-data", profile.format)
                assertEquals("Samples recorded: 3", profile.profilerOutput)

                assertEquals(77, device.startMethodTrace("com.test", samplingInterval = 250.microseconds))
                assertEquals(250, devices.profileStart!!.methodTrace.samplingIntervalUs)
                assertFalse(devices.profileStart!!.methodTrace.everyCall)
                devices.corruptProfile = true
                assertFailsWith<IllegalStateException> { device.stopAppProfile(target) }
                assertEquals(listOf<Byte>(4, 5, 6), Files.readAllBytes(target).toList())
                device.detach()
            }
        } finally {
            connection.close()
        }
    }

    @Test
    fun `launches return android's timing`() = runBlocking<Unit> {
        val connection = client().connect("test")
        try {
            tapScope {
                val device = connection.attachDevice("emulator-5554")
                val timing = device.app("com.test").launch()
                assertEquals("COLD", timing.launchState)
                assertEquals(812.milliseconds, timing.totalTime)
                assertNull(timing.thisTime)
                assertEquals(10L, timing.startedMonotonicNs)
                val process = device.app("com.test").coldLaunch()
                assertEquals(42, process.pid)
                assertEquals(812.milliseconds, process.launchTiming?.totalTime)
                device.detach()
            }
        } finally {
            connection.close()
        }
    }

    @Test
    fun `record saves the block's recording under its real extension, also when the block throws`() = runBlocking<Unit> {
        val connection = client().connect("test")
        val folder = java.nio.file.Files.createTempDirectory("tap-record")
        try {
            tapScope {
                val device = connection.attachDevice("emulator-5554")
                val info = device.record(folder.resolve("new/checkout.mp4"), audio = AudioSource.AUTO) { assertNull(devices.mediaStop) }
                assertEquals(folder.resolve("new/checkout.mkv"), info.path)
                assertEquals(3L, java.nio.file.Files.size(info.path!!))
                assertEquals(devices.mediaStart!!.name, devices.mediaStop!!.name)
                val thrown = assertFailsWith<IllegalStateException> { device.record(folder.resolve("v1.2 run")) { error("the test failed") } }
                assertEquals("the test failed", thrown.message)
                assertTrue(java.nio.file.Files.exists(folder.resolve("v1.2 run.mkv")))
                devices.corruptMedia = true
                val both = assertFailsWith<IllegalStateException> { device.record(folder.resolve("bad")) { error("first") } }
                assertEquals("first", both.message)
                assertEquals(1, both.suppressed.size)
                java.nio.file.Files.list(folder).use { files ->
                    assertEquals(listOf("new", "v1.2 run.mkv"), files.map { it.fileName.toString() }.sorted().toList())
                }
                device.detach()
            }
        } finally {
            connection.close()
        }
    }

    // --- Fakes ----------------------------------------------------------------------------------

    private class Connections : ClientConnectionServiceGrpcKt.ClientConnectionServiceCoroutineImplBase() {
        override suspend fun info(request: InfoRequest): InfoResponse = InfoResponse.newBuilder().setApiCompatibility(io.github.noamcohen48.tap.api.v1.TAP_API_COMPATIBILITY).build()

        val closeWith = CompletableDeferred<String>()

        @Volatile var closeFirst: String? = null

        override suspend fun connect(request: ConnectRequest): ConnectResponse =
            ConnectResponse.newBuilder().setClientConnectionId("conn-1").build()

        override fun observe(request: ObserveRequest): Flow<ObserveResponse> =
            flow {
                closeFirst?.let {
                    emit(closing(it))
                    return@flow
                }
                emit(ObserveResponse.newBuilder().setObserving(Observing.newBuilder().setClientConnectionId(request.clientConnectionId)).build())
                val reason = withTimeout(30_000) { closeWith.await() }
                emit(closing(reason))
                // The daemon completes the stream normally after `closing`.
            }

        private fun closing(reason: String) = ObserveResponse.newBuilder().setClosing(Closing.newBuilder().setReason(reason)).build()

        override suspend fun disconnect(request: DisconnectRequest): DisconnectResponse = DisconnectResponse.getDefaultInstance()
    }

    private class Devices : DeviceServiceGrpcKt.DeviceServiceCoroutineImplBase() {
        val owners = CopyOnWriteArrayList<Pair<String, String>>()
        val attaches = CopyOnWriteArrayList<AttachRequest>()

        @Volatile var denyExecute = false

        @Volatile var corruptScreenshot = false

        /** A driver that knows no image format encodes a PNG whatever is asked. */
        @Volatile var oldDriver = false
        @Volatile var corruptMedia = false
        @Volatile var mediaStart: io.github.noamcohen48.tap.api.v1.StartRecordingRequest? = null
        @Volatile var mediaStop: StopRecordingStreamRequest? = null

        @Volatile var traceStart: io.github.noamcohen48.tap.api.v1.StartSystemTraceRequest? = null
        @Volatile var corruptTrace = false

        override suspend fun startSystemTrace(
            request: io.github.noamcohen48.tap.api.v1.StartSystemTraceRequest,
        ): io.github.noamcohen48.tap.api.v1.StartSystemTraceResponse {
            traceStart = request
            val text = if (request.hasConfigText()) request.configText else "built-in"
            return io.github.noamcohen48.tap.api.v1.StartSystemTraceResponse.newBuilder().setClockId("clock").setConfigText(text).build()
        }

        override fun stopSystemTrace(
            request: io.github.noamcohen48.tap.api.v1.StopSystemTraceRequest,
        ): Flow<io.github.noamcohen48.tap.api.v1.StopSystemTraceResponse> = flow {
            val bytes = byteArrayOf(1, 2, 3)
            emit(io.github.noamcohen48.tap.api.v1.StopSystemTraceResponse.newBuilder().setChunk(ByteString.copyFrom(bytes)).build())
            val sha = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            val result =
                io.github.noamcohen48.tap.api.v1.SystemTraceResult.newBuilder()
                    .setClockId("clock").setAttachedDeviceId(request.attachedDeviceId)
                    .setStartedMonotonicNs(1_000).setFinishedMonotonicNs(9_000).setSizeBytes(3)
                    .setSha256(if (corruptTrace) "0".repeat(64) else sha).setFormat("perfetto-trace")
                    .setPerfettoOutput("Wrote 3 bytes").setEndedBeforeStop(true)
                    .setDeviceClock(io.github.noamcohen48.tap.api.v1.DeviceClockMapping.newBuilder().setDeviceMinusHostNs(7).setUncertaintyNs(500))
            emit(io.github.noamcohen48.tap.api.v1.StopSystemTraceResponse.newBuilder().setResult(result).build())
        }

        @Volatile var profileStart: io.github.noamcohen48.tap.api.v1.StartAppProfileRequest? = null
        @Volatile var corruptProfile = false

        override suspend fun startAppProfile(
            request: io.github.noamcohen48.tap.api.v1.StartAppProfileRequest,
        ): io.github.noamcohen48.tap.api.v1.StartAppProfileResponse {
            profileStart = request
            return io.github.noamcohen48.tap.api.v1.StartAppProfileResponse.newBuilder()
                .setClockId("clock").setPid(if (request.hasMethodTrace()) 77 else 0).build()
        }

        override fun stopAppProfile(
            request: io.github.noamcohen48.tap.api.v1.StopAppProfileRequest,
        ): Flow<io.github.noamcohen48.tap.api.v1.StopAppProfileResponse> = flow {
            val bytes = byteArrayOf(4, 5, 6)
            emit(io.github.noamcohen48.tap.api.v1.StopAppProfileResponse.newBuilder().setChunk(ByteString.copyFrom(bytes)).build())
            val sha = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            val result =
                io.github.noamcohen48.tap.api.v1.AppProfileResult.newBuilder()
                    .setClockId("clock").setAttachedDeviceId(request.attachedDeviceId).setPackageName(profileStart!!.packageName)
                    .setStartedMonotonicNs(1_000).setFinishedMonotonicNs(9_000).setSizeBytes(3)
                    .setSha256(if (corruptProfile) "0".repeat(64) else sha).setFormat("simpleperf-perf-data")
                    .setProfilerOutput("Samples recorded: 3")
            emit(io.github.noamcohen48.tap.api.v1.StopAppProfileResponse.newBuilder().setResult(result).build())
        }

        @Volatile var performanceStart: io.github.noamcohen48.tap.api.v1.StartPerformanceCaptureRequest? = null
        @Volatile var performanceStops = 0

        override suspend fun startPerformanceCapture(
            request: io.github.noamcohen48.tap.api.v1.StartPerformanceCaptureRequest,
        ): io.github.noamcohen48.tap.api.v1.StartPerformanceCaptureResponse {
            performanceStart = request
            return io.github.noamcohen48.tap.api.v1.StartPerformanceCaptureResponse.newBuilder().setClockId("clock").setStartedMonotonicNs(1_000).build()
        }

        override suspend fun stopPerformanceCapture(
            request: io.github.noamcohen48.tap.api.v1.StopPerformanceCaptureRequest,
        ): io.github.noamcohen48.tap.api.v1.StopPerformanceCaptureResponse {
            performanceStops++
            fun frame(host: Long, durationMs: Long, flags: Long = 0) =
                io.github.noamcohen48.tap.api.v1.FrameTiming.newBuilder()
                    .setPid(7).setWindow(0).setFlags(flags)
                    .setIntendedVsyncNs(host + 5_000).setFrameCompletedNs(host + 5_000 + durationMs * 1_000_000)
                    .setHostMonotonicNs(host)
            fun process(host: Long, ticks: Long) =
                io.github.noamcohen48.tap.api.v1.ProcessSample.newBuilder()
                    .setHostMonotonicNs(host).setPid(7).setUserTicks(ticks).setSystemTicks(5).setTicksPerSecond(100).setThreads(9)
            val capture =
                io.github.noamcohen48.tap.api.v1.PerformanceCapture.newBuilder()
                    .setClockId("clock").setAttachedDeviceId(request.attachedDeviceId).setPackageName("com.test")
                    .setStartedMonotonicNs(1_000).setFinishedMonotonicNs(5_000)
                    .addWindows("main")
                    .addFrames(frame(1_000, 50, flags = 1)).addFrames(frame(2_000, 8)).addFrames(frame(3_000, 30)).addFrames(frame(4_000, 9))
                    .addMemory(io.github.noamcohen48.tap.api.v1.MemorySample.newBuilder().setHostMonotonicNs(2_000).setPid(7).setTotalRssKb(72_000))
                    .addProcess(process(1_000_000_000, 10)).addProcess(process(1_300_000_000, 25))
                    .addEvents(
                        io.github.noamcohen48.tap.api.v1.PerformanceEvent.newBuilder()
                            .setKind(io.github.noamcohen48.tap.api.v1.PerformanceEventKind.PERFORMANCE_EVENT_PROCESS_STARTED)
                            .setSource(io.github.noamcohen48.tap.api.v1.PerformanceSource.PERFORMANCE_SOURCE_FRAMES)
                            .setHostMonotonicNs(1_000).setPid(7),
                    )
                    .setDeviceClock(io.github.noamcohen48.tap.api.v1.DeviceClockMapping.newBuilder().setDeviceMinusHostNs(5_000).setUncertaintyNs(1_000))
            return io.github.noamcohen48.tap.api.v1.StopPerformanceCaptureResponse.newBuilder().setCapture(capture).build()
        }

        override suspend fun startRecording(
            request: io.github.noamcohen48.tap.api.v1.StartRecordingRequest,
        ): io.github.noamcohen48.tap.api.v1.StartRecordingResponse {
            mediaStart = request
            return io.github.noamcohen48.tap.api.v1.StartRecordingResponse.newBuilder().setAudioSource(request.audioSource).build()
        }

        override fun stopRecordingStream(request: StopRecordingStreamRequest): Flow<StopRecordingStreamResponse> = flow {
            mediaStop = request
            val bytes = byteArrayOf(4, 5, 6)
            emit(StopRecordingStreamResponse.newBuilder().setChunk(ByteString.copyFrom(bytes, 0, 2)).build())
            emit(StopRecordingStreamResponse.newBuilder().setChunk(ByteString.copyFrom(bytes, 2, 1)).build())
            val result = StopRecordingResponse.newBuilder().setFormat("mkv")
                .setAudioLevel(io.github.noamcohen48.tap.api.v1.AudioLevel.newBuilder().setPeakDbfs(-12.0).setRmsDbfs(-20.0))
                .setSha256(if (corruptMedia) "bad" else sha256Hex(bytes))
            emit(StopRecordingStreamResponse.newBuilder().setResult(result).build())
        }

        override suspend fun attach(request: AttachRequest): AttachResponse {
            attaches.add(request)
            return AttachResponse
                .newBuilder()
                .setAttachedDeviceId("attached-${request.serial}")
                .setSerial(request.serial)
                .setGeneration(1)
                .build()
        }

        override suspend fun execute(request: ExecuteRequest): ExecuteResponse {
            owners.add("execute" to request.clientConnectionId)
            if (denyExecute) throw daemonFailure(Status.PERMISSION_DENIED, FailureReason.FAILURE_REASON_NOT_OWNER, "not your device")
            return ExecuteResponse
                .newBuilder()
                .setResult(CommandResult.newBuilder().setDone(Done.getDefaultInstance()))
                .build()
        }

        override suspend fun screenshot(request: ScreenshotRequest): ScreenshotResponse {
            owners.add("screenshot" to request.clientConnectionId)
            val png = byteArrayOf(1, 2, 3)
            val sent = if (corruptScreenshot) byteArrayOf(1, 2, 4) else png
            val jpeg = request.format == WireImageFormat.IMAGE_FORMAT_JPEG && !oldDriver
            return ScreenshotResponse
                .newBuilder()
                .setFormat(if (jpeg) WireImageFormat.IMAGE_FORMAT_JPEG else WireImageFormat.IMAGE_FORMAT_PNG)
                .setWidth(1080)
                .setHeight(2400)
                .setImage(ByteString.copyFrom(sent))
                .setSha256(sha256Hex(png))
                .build()
        }

        override suspend fun driverLog(request: DriverLogRequest): DriverLogResponse {
            owners.add("driverLog" to request.clientConnectionId)
            return DriverLogResponse.getDefaultInstance()
        }

        override suspend fun detach(request: DetachRequest): DetachResponse {
            owners.add("detach" to request.clientConnectionId)
            return DetachResponse.newBuilder().setClean(true).build()
        }
    }

    private class Apps : AppServiceGrpcKt.AppServiceCoroutineImplBase() {
        val owners = CopyOnWriteArrayList<Pair<String, String>>()
        val installParts = CopyOnWriteArrayList<InstallRequest>()

        override suspend fun isInstalled(request: IsInstalledRequest): IsInstalledResponse {
            owners.add("isInstalled" to request.app.clientConnectionId)
            return IsInstalledResponse.newBuilder().setInstalled(true).build()
        }

        override suspend fun getVersion(request: GetVersionRequest): GetVersionResponse {
            owners.add("getVersion" to request.app.clientConnectionId)
            return GetVersionResponse
                .newBuilder()
                .setVersion(io.github.noamcohen48.tap.api.v1.AppVersion.newBuilder().setName("4.2").setCode(420))
                .build()
        }

        override suspend fun forceStop(request: ForceStopRequest): ForceStopResponse {
            owners.add("forceStop" to request.app.clientConnectionId)
            return ForceStopResponse.getDefaultInstance()
        }

        private val timing =
            io.github.noamcohen48.tap.api.v1.LaunchTiming.newBuilder()
                .setStatus("ok").setLaunchState("COLD").setTotalTimeMs(812).setWaitTimeMs(820)
                .setClockId("clock").setStartedMonotonicNs(10).setFinishedMonotonicNs(900)

        override suspend fun launch(request: io.github.noamcohen48.tap.api.v1.LaunchRequest) =
            io.github.noamcohen48.tap.api.v1.LaunchResponse.newBuilder().setTiming(timing).build()

        override suspend fun coldLaunch(request: io.github.noamcohen48.tap.api.v1.ColdLaunchRequest) =
            io.github.noamcohen48.tap.api.v1.ColdLaunchResponse.newBuilder()
                .setProcess(io.github.noamcohen48.tap.api.v1.ProcessIdentity.newBuilder().setPid(42).setStartToken("t"))
                .setTiming(timing)
                .build()

        override suspend fun install(requests: Flow<InstallRequest>): InstallResponse {
            requests.collect { installParts.add(it) }
            return InstallResponse.getDefaultInstance()
        }
    }
}
