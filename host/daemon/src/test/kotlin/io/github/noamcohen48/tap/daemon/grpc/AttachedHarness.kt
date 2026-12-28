package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.AppMapServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.AppServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.BeginTestRequest
import io.github.noamcohen48.tap.api.v1.ClientConnectionServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.DeviceLogServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.DeviceServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.EndTestRequest
import io.github.noamcohen48.tap.api.v1.EvidenceServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.ExecuteRequest
import io.github.noamcohen48.tap.api.v1.HistoryServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.SaveTestRequest
import io.github.noamcohen48.tap.api.v1.SourceStack
import io.github.noamcohen48.tap.api.v1.TestFailure
import io.github.noamcohen48.tap.api.v1.TestIdentity
import io.github.noamcohen48.tap.api.v1.TestOutcome
import io.github.noamcohen48.tap.api.v1.TestRecord
import io.github.noamcohen48.tap.api.v1.TestServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.WatchServiceGrpcKt
import io.github.noamcohen48.tap.daemon.appmap.AppLearner
import io.github.noamcohen48.tap.daemon.core.AttachedDevice
import io.github.noamcohen48.tap.daemon.core.DaemonConfig
import io.github.noamcohen48.tap.daemon.core.DaemonDeviceSession
import io.github.noamcohen48.tap.daemon.core.DeviceSessionOpener
import io.github.noamcohen48.tap.daemon.core.EvidenceRules
import io.github.noamcohen48.tap.daemon.core.TapDaemon
import io.github.noamcohen48.tap.daemon.core.TestFile
import io.github.noamcohen48.tap.host.Adb
import io.github.noamcohen48.tap.host.AppLifecycle
import io.github.noamcohen48.tap.host.DeviceSessionConfig
import io.github.noamcohen48.tap.host.DeviceShell
import io.github.noamcohen48.tap.host.DriverClient
import io.github.noamcohen48.tap.host.FakeDriverServer
import io.github.noamcohen48.tap.host.HeapDumpFile
import io.github.noamcohen48.tap.host.LocalShell
import io.github.noamcohen48.tap.host.MicrophonePreset
import io.github.noamcohen48.tap.host.MicrophoneStream
import io.github.noamcohen48.tap.protocol.Responses
import io.github.noamcohen48.tap.protocol.stamped
import io.grpc.ManagedChannel
import io.grpc.Metadata
import io.grpc.Server
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import io.grpc.stub.MetadataUtils
import java.nio.file.Files
import java.security.SecureRandom
import java.util.Base64
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** One attached device on a fake driver, behind in-process Device and App services. */
internal class AttachedHarness private constructor(
    val driver: FakeDriverServer,
    private val client: DriverClient,
    val daemon: TapDaemon,
    val connectionId: String,
    val attached: AttachedDevice,
    private val server: Server,
    private val channel: ManagedChannel,
) {
    val connections = ClientConnectionServiceGrpcKt.ClientConnectionServiceCoroutineStub(channel)
    val devices = DeviceServiceGrpcKt.DeviceServiceCoroutineStub(channel)
    val android = io.github.noamcohen48.tap.api.v1.AndroidSystemServiceGrpcKt.AndroidSystemServiceCoroutineStub(channel)
    val data = io.github.noamcohen48.tap.api.v1.DeviceDataServiceGrpcKt.DeviceDataServiceCoroutineStub(channel)
    val apps = AppServiceGrpcKt.AppServiceCoroutineStub(channel)
    val logs = DeviceLogServiceGrpcKt.DeviceLogServiceCoroutineStub(channel)
    val history = HistoryServiceGrpcKt.HistoryServiceCoroutineStub(channel)
    val evidence = EvidenceServiceGrpcKt.EvidenceServiceCoroutineStub(channel)
    val maps = AppMapServiceGrpcKt.AppMapServiceCoroutineStub(channel)
    val watch = WatchServiceGrpcKt.WatchServiceCoroutineStub(channel)
    val tests = TestServiceGrpcKt.TestServiceCoroutineStub(channel)

    /** Sends [command], with the `tap-step` header when [step] is given, and answers it, as the driver would, with [result]. */
    suspend fun execute(
        command: Command,
        result: CommandResult.Builder,
        step: String? = null,
        source: SourceStack? = null,
    ): CommandResult =
        coroutineScope {
            val headers =
                Metadata().apply {
                    step?.let { put(StepInterceptor.HEADER, it) }
                    source?.let { put(SourceInterceptor.HEADER, it.toByteArray()) }
                }
            val stub = devices.withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers))
            val call =
                async {
                    stub.execute(
                        ExecuteRequest
                            .newBuilder()
                            .setClientConnectionId(connectionId)
                            .setAttachedDeviceId(attached.id)
                            .setCommand(command)
                            .build(),
                    )
                }
            val frame = withTimeout(2_000) { withContext(Dispatchers.IO) { driver.nextFrame() } }
            respond(frame.requestId, result)
            withTimeout(5_000) { call.await() }.result
        }

    /** Says that the test [id] has the device from here on. */
    suspend fun begin(id: String): String =
        tests
            .beginTest(
                BeginTestRequest
                    .newBuilder()
                    .setClientConnectionId(connectionId)
                    .addAttachedDeviceIds(attached.id)
                    .setTest(TestIdentity.newBuilder().setId(id).setProject("/work/shop"))
                    .build(),
            ).testAttemptId

    suspend fun end(
        attempt: String,
        outcome: TestOutcome,
        failure: TestFailure? = null,
    ): Boolean =
        tests
            .endTest(
                EndTestRequest
                    .newBuilder()
                    .setClientConnectionId(connectionId)
                    .setTestAttemptId(attempt)
                    .setOutcome(outcome)
                    .apply { failure?.let(::setFailure) }
                    .build(),
            ).ended

    /** The record in the file of the test [attempt], read as the viewer reads it. */
    suspend fun save(
        attempt: String,
        build: SaveTestRequest.Builder.() -> Unit = {},
    ): TestRecord {
        val parts = tests.saveTest(SaveTestRequest.newBuilder().setTestAttemptId(attempt).apply(build).build()).toList()
        val html = parts.joinToString("") { it.html.toStringUtf8() }
        check(html.startsWith("<html>") && html.endsWith("</html>")) { html }
        val packed = Base64.getDecoder().decode(html.removeSurrounding("<html>", "</html>"))
        return TestRecord.parseFrom(GZIPInputStream(packed.inputStream()))
    }

    /** Answers the driver request [requestId] with [result], as the driver would. */
    fun respond(
        requestId: Long,
        result: CommandResult.Builder,
    ) = driver.respond(
        requestId,
        Responses.of(result, durationMs = 1).stamped(durationMs = 1, requestId = requestId, generation = GENERATION),
    )

    /** The request id of the next `CANCEL` the driver receives. */
    fun FakeDriverServer.nextCancel(): Long {
        val frame = nextFrame()
        check(frame.type == io.github.noamcohen48.tap.protocol.FrameType.CANCEL) { "Expected CANCEL, got ${frame.type}" }
        return frame.requestId
    }

    private suspend fun close() {
        // Detaches (stopping the attachment's log follower) before the driver goes away.
        runCatching { daemon.close(5_000) }
        channel.shutdownNow()
        server.shutdownNow()
        runCatching { client.close() }
    }

    private class Session(
        override val client: DriverClient,
        private val apps: (String) -> AppLifecycle,
        private val microphone: (MicrophonePreset) -> MicrophoneStream,
        private val adb: Adb,
        private val heap: (java.nio.file.Path) -> HeapDumpFile,
        private val onClose: suspend () -> Unit,
    ) : DaemonDeviceSession {
        override val shell = DeviceShell(LocalShell.host(adb, SERIAL))
        override val serial = SERIAL
        override val generation = GENERATION

        override fun app(packageName: String): AppLifecycle = apps(packageName)

        override suspend fun isInstalled(packageName: String): Boolean = adb.packages.isInstalled(serial, packageName)

        override suspend fun appVersion(packageName: String): Pair<String, Long>? = adb.packages.appVersion(serial, packageName)

        override suspend fun startMicrophoneInjection(preset: MicrophonePreset) = microphone(preset)

        override suspend fun dumpHeap(
            packageName: String,
            collectGarbage: Boolean,
            target: java.nio.file.Path,
        ): HeapDumpFile = heap(target)

        override fun checkUsable() = Unit

        override suspend fun close(timeoutMs: Long) = onClose()
    }

    companion object {
        const val SERIAL = "harness-serial"
        private const val GENERATION = 3L

        suspend fun <T> with(
            adb: Adb,
            apps: (String) -> AppLifecycle = { error("no app in this fake") },
            microphone: (MicrophonePreset) -> MicrophoneStream = { error("no microphone in this fake") },
            /** Writes a heap dump. */
            heap: (java.nio.file.Path) -> HeapDumpFile = { error("no heap in this fake") },
            /** Runs as the session closes (detach, connection loss), as the real session stops its helpers. */
            onClose: suspend () -> Unit = {},
            captureLogs: Boolean = false,
            holdIdleMs: Long? = null,
            evidence: EvidenceRules = EvidenceRules.OFF,
            learn: Boolean = true,
            learning: AppLearner.Timing = AppLearner.Timing(),
            stateDir: java.nio.file.Path = Files.createTempDirectory("tap-harness"),
            /** Starts a recording's scrcpy child in place of the executable. */
            scrcpyLaunch: ((List<String>, java.nio.file.Path) -> Process)? = null,
            /** Starts a shared audio capture (live listening, recordings) in place of a scrcpy server; it also configures one. */
            audioSource: ((String, io.github.noamcohen48.tap.host.AudioSettings) -> io.github.noamcohen48.tap.host.AudioStreamSource)? = null,
            block: suspend AttachedHarness.() -> T,
        ): T {
            val secret = ByteArray(32).also(SecureRandom()::nextBytes)
            return FakeDriverServer("harness-session", GENERATION, secret).use { driver ->
                val client =
                    DriverClient.connect(
                        driver.port,
                        "harness-session",
                        GENERATION,
                        secret,
                        serial = SERIAL,
                        heartbeatIntervalMs = 0,
                    )
                val config =
                    DaemonConfig(
                        adb = adb,
                        stateDir = stateDir,
                        driver = null,
                        log = {},
                        scrcpyServer = audioSource?.let { Files.createFile(stateDir.resolve("scrcpy-server")) },
                    )
                val opener =
                    object : DeviceSessionOpener {
                        override suspend fun open(config: DeviceSessionConfig): DaemonDeviceSession = Session(client, apps, microphone, adb, heap, onClose)
                    }
                val daemon = TapDaemon(config, io.github.noamcohen48.tap.daemon.core.DaemonDeps(opener, scrcpyLaunch = scrcpyLaunch, audioSource = audioSource, learning = learning))
                val connection = daemon.connectClient("harness", holdIdleMs)
                // In a scope of its own: the attach is one call, not one that lasts the whole test.
                val attached =
                    coroutineScope {
                        daemon.attachDevice(
                            connection.id,
                            SERIAL,
                            TapDaemon.AttachDeviceOptions(
                                skipDriverInstall = true,
                                defaultTimeoutMs = 5_000,
                                leaseTimeoutMs = 0,
                                captureLogs = captureLogs,
                                evidence = evidence,
                                learn = learn,
                            ),
                        )
                    }
                val name = InProcessServerBuilder.generateName()
                val server =
                    InProcessServerBuilder
                        .forName(name)
                        .directExecutor()
                        .addService(ClientConnectionService(daemon))
                        .addService(DeviceService(daemon))
                        .addService(AppService(daemon))
                        .addService(AndroidSystemService(daemon))
                        .addService(DeviceDataService(daemon))
                        .addService(DeviceLogService(daemon))
                        .addService(HistoryService(daemon))
                        .addService(EvidenceService(daemon))
                        .addService(AppMapService(daemon))
                        .addService(WatchService(daemon))
                        .addService(TestService(daemon) { TestFile("<html>${TestFile.PLACE}</html>") })
                        .intercept(StepInterceptor())
                        .intercept(SourceInterceptor())
                        .build()
                        .start()
                val channel = InProcessChannelBuilder.forName(name).directExecutor().build()
                val harness = AttachedHarness(driver, client, daemon, connection.id, attached, server, channel)
                try {
                    harness.block()
                } finally {
                    harness.close()
                    runCatching { daemon.detachDevice(attached.id, connection.id) }
                }
            }
        }
    }
}
