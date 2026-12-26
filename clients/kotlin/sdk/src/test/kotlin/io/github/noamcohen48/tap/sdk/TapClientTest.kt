package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.AppServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.AttachRequest
import io.github.noamcohen48.tap.api.v1.AttachResponse
import io.github.noamcohen48.tap.api.v1.ClientConnectionServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.ConnectRequest
import io.github.noamcohen48.tap.api.v1.ConnectResponse
import io.github.noamcohen48.tap.api.v1.DetachRequest
import io.github.noamcohen48.tap.api.v1.DetachResponse
import io.github.noamcohen48.tap.api.v1.DeviceServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.Direction
import io.github.noamcohen48.tap.api.v1.DisconnectRequest
import io.github.noamcohen48.tap.api.v1.DisconnectResponse
import io.github.noamcohen48.tap.api.v1.Done
import io.github.noamcohen48.tap.api.v1.OutsideTouch
import io.github.noamcohen48.tap.api.v1.ElementSnapshot
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.ExecuteRequest
import io.github.noamcohen48.tap.api.v1.ExecuteResponse
import io.github.noamcohen48.tap.api.v1.FailureReason
import io.github.noamcohen48.tap.api.v1.Heartbeat
import io.github.noamcohen48.tap.api.v1.InfoRequest
import io.github.noamcohen48.tap.api.v1.InfoResponse
import io.github.noamcohen48.tap.api.v1.ListDevicesRequest
import io.github.noamcohen48.tap.api.v1.ListDevicesResponse
import io.github.noamcohen48.tap.api.v1.NarrowingPart
import io.github.noamcohen48.tap.api.v1.ObserveRequest
import io.github.noamcohen48.tap.api.v1.ObserveResponse
import io.github.noamcohen48.tap.api.v1.Observing
import io.github.noamcohen48.tap.api.v1.ReadLogRequest
import io.github.noamcohen48.tap.api.v1.SelectorNarrowing
import io.github.noamcohen48.tap.api.v1.SystemPanel
import io.grpc.ClientCall
import io.grpc.ManagedChannel
import io.grpc.MethodDescriptor
import io.grpc.Status
import io.grpc.StatusRuntimeException
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import io.github.noamcohen48.tap.api.v1.LogAction as LogActionProto
import io.github.noamcohen48.tap.api.v1.LogEntry as LogEntryProto
import io.github.noamcohen48.tap.api.v1.LogLine as LogLineProto
import io.github.noamcohen48.tap.api.v1.LogPriority as LogPriorityProto

/**
 * In-process grpc-kotlin fakes for the coroutine client: linearized Observe ownership/lifetime,
 * single-flight closes, device admission vs. close, cancellation propagation and the process /
 * channel teardown seams. No real devices involved.
 */
class TapClientTest {
    private lateinit var serverName: String
    private lateinit var fakeConnections: FakeConnections
    private lateinit var fakeDevices: FakeDevices
    private lateinit var fakeApps: FakeApps
    private lateinit var fakeAppData: FakeAppPrivateDataService
    private lateinit var fakeLogs: FakeDeviceLogService

    /** The `tap-step` header of every call the server got, by method name (`Execute`); null when it had none. */
    private val steps = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String?>>()
    private lateinit var grpcServer: io.grpc.Server
    private lateinit var channel: ManagedChannel

    @BeforeEach
    fun start() {
        serverName = InProcessServerBuilder.generateName()
        fakeConnections = FakeConnections()
        fakeDevices = FakeDevices()
        fakeApps = FakeApps()
        fakeAppData = FakeAppPrivateDataService()
        fakeLogs = FakeDeviceLogService()
        grpcServer =
            InProcessServerBuilder
                .forName(serverName)
                .directExecutor()
                .addService(fakeConnections)
                .addService(fakeDevices)
                .addService(fakeApps)
                .addService(object : io.github.noamcohen48.tap.api.v1.AndroidSystemServiceGrpcKt.AndroidSystemServiceCoroutineImplBase() {
                    override suspend fun fragmentStack(
                        request: io.github.noamcohen48.tap.api.v1.FragmentStackRequest,
                    ): io.github.noamcohen48.tap.api.v1.FragmentStackResponse {
                        assertTrue(request.app.attachedDeviceId.isNotEmpty())
                        val component = io.github.noamcohen48.tap.api.v1.AndroidComponent.newBuilder()
                            .setPackageName(request.app.packageName).setClassName("test.app.Main")
                        val fragment = io.github.noamcohen48.tap.api.v1.AndroidFragment.newBuilder()
                            .setId("1").setClassName("HomeFragment").setAdded(true)
                        val manager = io.github.noamcohen48.tap.api.v1.AndroidFragmentManager.newBuilder().addFragments(fragment)
                            .addBackStack(io.github.noamcohen48.tap.api.v1.AndroidFragmentBackStackEntry.newBuilder().setName("home"))
                        return io.github.noamcohen48.tap.api.v1.FragmentStackResponse.newBuilder()
                            .addActivities(
                                io.github.noamcohen48.tap.api.v1.AndroidActivityFragments.newBuilder()
                                    .setComponent(component).setLoaded(true).setFragmentManager(manager),
                            )
                            .addActivities(io.github.noamcohen48.tap.api.v1.AndroidActivityFragments.newBuilder().setComponent(component))
                            .build()
                    }

                    override suspend fun startIntentActivity(
                        request: io.github.noamcohen48.tap.api.v1.StartIntentActivityRequest,
                    ): io.github.noamcohen48.tap.api.v1.StartIntentActivityResponse {
                        assertTrue(request.clientConnectionId.isNotEmpty())
                        assertTrue(request.attachedDeviceId.isNotEmpty())
                        assertEquals("content://fixture/item", request.intent.dataUri)
                        assertEquals("payload", request.intent.extrasList.single().stringValue)
                        return io.github.noamcohen48.tap.api.v1.StartIntentActivityResponse.newBuilder().setActivity(
                            io.github.noamcohen48.tap.api.v1.AndroidComponent.newBuilder()
                                .setPackageName("test.app").setClassName("test.app.Entry"),
                        ).build()
                    }

                    override suspend fun audioUsage(
                        request: io.github.noamcohen48.tap.api.v1.AudioUsageRequest,
                    ): io.github.noamcohen48.tap.api.v1.AudioUsageResponse {
                        assertEquals("test.app", request.app.packageName)
                        return io.github.noamcohen48.tap.api.v1.AudioUsageResponse.newBuilder()
                            .addFocus(io.github.noamcohen48.tap.api.v1.AndroidAudioFocus.newBuilder().setGain("GAIN")).build()
                    }

                    override suspend fun listLocationRequests(
                        request: io.github.noamcohen48.tap.api.v1.ListLocationRequestsRequest,
                    ): io.github.noamcohen48.tap.api.v1.ListLocationRequestsResponse =
                        io.github.noamcohen48.tap.api.v1.ListLocationRequestsResponse.newBuilder().addRequests(
                            io.github.noamcohen48.tap.api.v1.AndroidLocationRequest.newBuilder().setProvider("gps")
                                .setIntervalMs(0).setRequesterPackage(request.app.packageName),
                        ).build()
                })
                .addService(fakeAppData)
                .addService(fakeLogs)
                .intercept(
                    object : io.grpc.ServerInterceptor {
                        override fun <ReqT, RespT> interceptCall(
                            call: io.grpc.ServerCall<ReqT, RespT>,
                            headers: io.grpc.Metadata,
                            next: io.grpc.ServerCallHandler<ReqT, RespT>,
                        ): io.grpc.ServerCall.Listener<ReqT> {
                            val step =
                                headers.get(
                                    io.grpc.Metadata.Key
                                        .of("tap-step", io.grpc.Metadata.ASCII_STRING_MARSHALLER),
                                )
                            steps += call.methodDescriptor.bareMethodName.orEmpty() to step
                            return next.startCall(call, headers)
                        }
                    },
                ).build()
                .start()
        channel = InProcessChannelBuilder.forName(serverName).directExecutor().build()
    }

    @Test
    fun `Android intents cross the SDK transport with the attachment identity`() = runBlocking<Unit> {
        withDevice { device ->
            val result = device.android.startIntentActivity(
                AndroidIntent(dataUri = "content://fixture/item", extras = mapOf("text" to "payload")),
            )
            assertEquals(AndroidComponent("test.app", "test.app.Entry"), result.activity)
        }
    }

    @Test
    fun `app usage reads keep what Android left out apart from zero`() = runBlocking<Unit> {
        withDevice { device ->
            assertEquals(
                AndroidAudioUsage(emptyList(), emptyList(), listOf(AndroidAudioFocus("GAIN", null))),
                device.android.audioUsage("test.app"),
            )
            assertEquals(
                listOf(AndroidLocationRequest("gps", 0, null, false, "test.app")),
                device.android.listLocationRequests("test.app"),
            )
        }
    }

    @Test
    fun `fragment stack maps absent managers, tags and children to null`() = runBlocking<Unit> {
        withDevice { device ->
            val (top, unloaded) = device.android.fragmentStack("test.app")
            val fragment = checkNotNull(top.fragmentManager).fragments.single()
            assertEquals("HomeFragment", fragment.className)
            assertEquals(listOf<Any?>(null, null), listOf(fragment.tag, fragment.children))
            assertEquals(listOf(FragmentBackStackEntry("home", emptyList())), top.fragmentManager?.backStack)
            assertEquals(null, unloaded.fragmentManager)
        }
    }

    @AfterEach
    fun stop() {
        channel.shutdownNow()
        grpcServer.shutdownNow()
    }

    private fun client() = TapClient("inprocess:$serverName", channel)

    @Test
    fun `capabilities names the owner and attachment without Execute and rejects after detach`() =
        runBlocking<Unit> {
            val connection = client().connect("capabilities")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    val entries = device.capabilities()
                    assertEquals(CapabilityStatus.UNKNOWN, entries[Capability.APP_SET_LOCALES].status)
                    assertEquals(connection.id, fakeDevices.capabilityRequests.single().clientConnectionId)
                    assertEquals(device.attachedDeviceId, fakeDevices.capabilityRequests.single().attachedDeviceId)
                    assertEquals(0, fakeDevices.executeCalls.get())
                    device.detach()
                    assertFailsWith<TapUsageException> { device.capabilities() }
                    assertEquals(1, fakeDevices.capabilityRequests.size)
                }
            } finally {
                connection.close()
            }
        }

    private suspend fun withPrivateApp(block: suspend (App) -> Unit) {
        val connection = client().connect("private-data")
        try {
            tapScope {
                val device = connection.attachDevice("emulator-5554")
                try {
                    block(device.app("com.example.fixture"))
                } finally {
                    device.detach()
                }
            }
        } finally {
            connection.close()
        }
    }

    private suspend fun withDevice(
        options: DeviceOptions = DeviceOptions(),
        block: suspend (Device) -> Unit,
    ) {
        val connection = client().connect("logs")
        try {
            tapScope {
                val device = connection.attachDevice("emulator-5554", options = options)
                try {
                    block(device)
                } finally {
                    device.detach()
                }
            }
        } finally {
            connection.close()
        }
    }

    private fun logLine(
        cursor: Long,
        message: String,
        priority: LogPriorityProto = LogPriorityProto.LOG_PRIORITY_INFO,
        uid: Int? = 10123,
    ): LogEntryProto =
        LogEntryProto
            .newBuilder()
            .setCursor(cursor)
            .setHostTimeMs(1_794_608_507_900 + cursor)
            .setLine(
                LogLineProto
                    .newBuilder()
                    .setDeviceTimeMs(1_794_608_507_879)
                    .setPid(2346)
                    .setTid(2357)
                    .setPriority(priority)
                    .setTag("Shop")
                    .setMessage(message)
                    .apply { uid?.let { setUid(it) } },
            ).build()

    @Test
    fun `the device log decodes every kind of entry and renders it as text`() {
        runBlocking {
            withDevice { device ->
                fakeLogs.dropped = 7
                fakeLogs.entries +=
                    listOf(
                        LogEntryProto
                            .newBuilder()
                            .setCursor(1)
                            .setMarker("checkout")
                            .build(),
                        LogEntryProto
                            .newBuilder()
                            .setCursor(2)
                            .setAction(
                                LogActionProto
                                    .newBuilder()
                                    .setOperation("tap")
                                    .setTarget("text=\"Pay\"")
                                    .setRequestId(42),
                            ).build(),
                        logLine(3, "paying", LogPriorityProto.LOG_PRIORITY_WARN),
                        LogEntryProto
                            .newBuilder()
                            .setCursor(4)
                            .setAction(
                                LogActionProto
                                    .newBuilder()
                                    .setOperation("tap")
                                    .setFinished(true)
                                    .setOutcome("ok")
                                    .setDurationMs(243)
                                    .setRequestId(42),
                            ).build(),
                        LogEntryProto
                            .newBuilder()
                            .setCursor(5)
                            .setGap("logcat ended")
                            .build(),
                        logLine(6, "no uid", uid = null),
                    )

                val entries = device.logs.read()

                assertEquals(7, entries.dropped)
                assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L), entries.map { it.cursor })
                assertEquals("checkout", entries[0].marker)
                assertEquals(LogAction("tap", "text=\"Pay\"", false, null, null, 42), entries[1].action)
                assertEquals(LogAction("tap", null, true, "ok", 243.milliseconds, 42), entries[3].action)
                val warning = assertNotNull(entries[2].line)
                assertEquals(LogPriority.WARN, warning.priority)
                assertEquals(10123, warning.uid)
                assertEquals(1_794_608_507_879, warning.deviceTime.toEpochMilli())
                assertEquals(1_794_608_507_903, entries[2].at.toEpochMilli())
                assertNull(entries[5].line?.uid)
                assertEquals(listOf("paying", "no uid"), entries.messages)
                // Each line starts with the server's time (local), not the device's clock.
                val stamp = { at: java.time.Instant ->
                    java.time.format.DateTimeFormatter
                        .ofPattern("MM-dd HH:mm:ss.SSS")
                        .withZone(java.time.ZoneId.systemDefault())
                        .format(at)
                }
                val s = entries.map { stamp(it.at) }
                assertTrue(s[2].endsWith(":47.903"))
                assertEquals(
                    listOf(
                        "${s[0]} ── marker checkout",
                        "${s[1]} ── tap  text=\"Pay\"",
                        "${s[2]} 10123  2346  2357 W Shop: paying",
                        "${s[3]} ── tap  → ok  243 ms",
                        "${s[4]} ── gap logcat ended",
                        "${s[5]}     ?  2346  2357 I Shop: no uid",
                    ),
                    entries.text.trimEnd().lines(),
                )
            }
        }
    }

    @Test
    fun `a log read sends its starting point and filter`() {
        runBlocking {
            withDevice { device ->
                assertEquals(1, device.logs.mark("checkout"))
                device.logs.read(
                    LogStart.Marker("checkout"),
                    LogFilter(listOf("com.shop"), LogPriority.WARN, listOf("Shop"), "pa.d", actions = false),
                )
                device.logs.read(LogStart.After(12))
                device.logs.read(LogStart.Tail(5), LogFilter(minPriority = LogPriority.FATAL))
                device.logs.read(LogStart.LastAction)
                device.logs.read()
                device.logs.redact("session=(\\w+)", "4111[0-9]{12}")

                val owner =
                    ReadLogRequest
                        .newBuilder()
                        .setClientConnectionId(
                            device.ownerConnection.id,
                        ).setAttachedDeviceId(device.attachedDeviceId)
                assertEquals(
                    listOf(
                        owner
                            .clone()
                            .setMarker("checkout")
                            .addPackages("com.shop")
                            .setMinPriority(LogPriorityProto.LOG_PRIORITY_WARN)
                            .addTags("Shop")
                            .setMessageRegex("pa.d")
                            .setExcludeActions(true)
                            .build(),
                        owner.clone().setAfterCursor(12).build(),
                        owner
                            .clone()
                            .setTail(5)
                            .setMinPriority(LogPriorityProto.LOG_PRIORITY_FATAL)
                            .build(),
                        owner.clone().setLastAction(true).build(),
                        owner.build(),
                    ),
                    fakeLogs.reads.toList(),
                )
                assertEquals("checkout", fakeLogs.marks.single().name)
                assertEquals(listOf("session=(\\w+)", "4111[0-9]{12}"), fakeLogs.redactions.single().patternsList)

                val unknown = assertFailsWith<ServerException> { device.logs.read(LogStart.Marker("never")) }
                assertEquals(io.github.noamcohen48.tap.sdk.FailureReason.UNKNOWN_LOG_MARKER, unknown.reason)
            }
        }
    }

    @Test
    fun `following the log yields the backlog then live entries and does not hold up detach`() {
        runBlocking {
            withDevice { device ->
                fakeLogs.entries += listOf(logLine(1, "old"), logLine(2, "older"))
                fakeLogs.live.trySend(logLine(3, "live"))

                val seen =
                    device.logs
                        .follow(filter = LogFilter(tags = listOf("Shop")))
                        .take(3)
                        .toList()

                assertEquals(listOf("old", "older", "live"), seen.map { it.line?.message })
                assertTrue(fakeLogs.reads.single().follow)
                withTimeout(10_000) { fakeLogs.followerEnded.await() }

                // A follower still collecting when the device is detached ends with the stream.
                coroutineScope {
                    val follower = async { device.logs.follow(LogStart.After(3)).toList() }
                    withTimeout(10_000) { while (fakeLogs.reads.size < 2) delay(10) }
                    fakeLogs.live.close()
                    assertEquals(listOf(1L, 2L), withTimeout(10_000) { follower.await() }.map { it.cursor })
                }
            }
        }
    }

    @Test
    fun `calls inside a step carry its id and a read can ask for the step`() {
        runBlocking {
            withDevice { device ->
                fakeLogs.entries +=
                    LogEntryProto
                        .newBuilder()
                        .setCursor(
                            1,
                        ).setAction(LogActionProto.newBuilder().setOperation("tap").setStep("s-1"))
                        .build()
                device.pressBack()
                val inner =
                    withStep("s-1") { outer ->
                        device.pressBack()
                        val inner =
                            withStep { id ->
                                device.pressBack()
                                id
                            }
                        device.pressBack()
                        assertEquals("s-1", outer)
                        inner
                    }
                device.pressBack()

                assertEquals(listOf(null, "s-1", inner, "s-1", null), steps.filter { it.first == "Execute" }.map { it.second })
                assertEquals(16, inner.length)
                assertEquals(listOf("s-1"), device.logs.read(filter = LogFilter(step = "s-1")).map { it.action?.step })
                assertEquals("s-1", fakeLogs.reads.last().step)
                assertFailsWith<IllegalArgumentException> { withStep("two words") { } }
            }
        }
    }

    @Test
    fun `attaching captures the device log unless turned off`() {
        runBlocking {
            withDevice { assertFalse(fakeDevices.attachRequests.last().hasCaptureLogs()) }
            withDevice(DeviceOptions(captureLogs = false)) {
                val request = fakeDevices.attachRequests.last()
                assertTrue(request.hasCaptureLogs())
                assertFalse(request.captureLogs)
            }
        }
    }

    @Test
    fun `a device tells which apps are learned from it, and attaching can say no`() {
        runBlocking {
            withDevice { device ->
                assertFalse(fakeDevices.attachRequests.last().hasLearn())
                assertEquals(listOf("com.shop"), device.learnedPackages)
            }
            withDevice(DeviceOptions(learn = false)) { device ->
                val request = fakeDevices.attachRequests.last()
                assertTrue(request.hasLearn() && !request.learn)
                assertEquals(emptyList(), device.learnedPackages)
            }
        }
    }

    @Test
    fun `private bytes and WAL bundles stream with owner and overwrite policy`() =
        runBlocking<Unit> {
            withPrivateApp { app ->
                val payload = ByteArray((2 shl 20) + 7) { it.toByte() }
                assertTrue(app.data.capabilities().available)
                fakeAppData.files["files/a"] = payload
                assertContentEquals(payload, app.data.read("files/a"))
                app.data.write("files/a", payload)
                val parts = fakeAppData.uploads.single()
                assertEquals(4, parts.size)
                assertEquals("files/a", parts.first().header.path)
                assertEquals(
                    "conn-1",
                    parts
                        .first()
                        .header.app.clientConnectionId,
                )
                assertFalse(parts.first().header.overwrite)
                assertContentEquals(payload, parts.drop(1).flatMap { it.chunk.toByteArray().toList() }.toByteArray())
                fakeAppData.files["databases/state.db"] = byteArrayOf(1)
                fakeAppData.files["databases/state.db-wal"] = byteArrayOf(2)
                fakeAppData.files["databases/state.db-journal"] = byteArrayOf(3)
                val bundle = app.data.exportDatabase("state.db")
                assertContentEquals(byteArrayOf(2), bundle.wal)
                assertContentEquals(byteArrayOf(3), bundle.journal)
                app.data.importDatabase(bundle, name = "restored.db", overwrite = true)
                val headers =
                    fakeAppData.uploads
                        .last()
                        .filter { it.hasHeader() }
                        .map { it.header }
                assertEquals(
                    listOf("databases/restored.db", "databases/restored.db-wal", "databases/restored.db-journal"),
                    headers.map { it.path },
                )
                assertTrue(headers.all { it.overwrite && it.app.clientConnectionId == "conn-1" })
            }
        }

    @Test
    fun `private downloads reject chunks without a header and incomplete responses`() =
        runBlocking<Unit> {
            withPrivateApp { app ->
                fakeAppData.response = emptyList()
                assertFailsWith<IllegalStateException> { app.data.read("files/a") }
                fakeAppData.response =
                    listOf(
                        io.github.noamcohen48.tap.api.v1.AppDataPart
                            .newBuilder()
                            .setChunk(
                                com.google.protobuf.ByteString
                                    .copyFromUtf8("secret"),
                            ).build(),
                    )
                assertFailsWith<IllegalStateException> { app.data.read("files/a") }
                assertFailsWith<IllegalArgumentException> { app.data.importDatabase(DatabaseBundle("state.db", byteArrayOf())) }
                assertTrue(fakeAppData.uploads.isEmpty())
            }
        }

    @Test
    fun `private data failure maps its stable detail and serial`() {
        val trailers = io.grpc.Metadata()
        trailers.put(
            FAILURE_TRAILER,
            io.github.noamcohen48.tap.api.v1.Failure
                .newBuilder()
                .setReason(
                    FailureReason.FAILURE_REASON_APP_DATA,
                ).setDetail("APP_RUNNING")
                .setSerial("serial")
                .build(),
        )
        val status = Status.FAILED_PRECONDITION.withDescription("private access refused")
        val failure = assertIs<AppDataException>(mapStatus(status, null, status.asRuntimeException(trailers)))
        assertEquals("APP_RUNNING", failure.detail)
        assertEquals("serial", failure.serial)
    }

    @Test
    fun `connect establishes attach before returning`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                assertTrue(connection.recentEvents.isNotEmpty(), "attach first event before connect returns")
                assertEquals(1, fakeConnections.observes.get(), "exactly one Observe")
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun `empty attach fails connect and closes the id`() {
        runBlocking {
            fakeConnections.observeMode = FakeConnections.ObserveMode.EMPTY
            val failure =
                assertFailsWith<TapException> {
                    withTimeout(10_000) { client().connect("test") }
                }
            assertTrue(failure.message!!.contains("empty stream"), "unexpected: ${failure.message}")
            assertEquals(1, fakeConnections.observes.get(), "exactly one Observe even when empty")
            withTimeout(5_000) {
                while (fakeConnections.closes.get() < 1) delay(10)
            }
            assertEquals(listOf("conn-1"), fakeConnections.closeIds.toList())
        }
    }

    @Test
    fun `observe error before first event fails connect and disconnects the id`() {
        runBlocking {
            fakeConnections.observeMode = FakeConnections.ObserveMode.ERROR_BEFORE_FIRST
            fakeConnections.observeError = StatusRuntimeException(Status.UNAVAILABLE.withDescription("attach boom"))
            val failure =
                assertFailsWith<TapException> {
                    withTimeout(10_000) { client().connect("test") }
                }
            assertTrue(
                failure is ServerException && failure.status == "UNAVAILABLE",
                "setup failure keeps gRPC mapping, got $failure",
            )
            withTimeout(5_000) {
                while (fakeConnections.closes.get() < 1) delay(10)
            }
            assertEquals(1, fakeConnections.observes.get())
        }
    }

    @Test
    fun `attach normal termination after first event invalidates devices and rejects opens`() {
        runBlocking {
            val connection = client().connect("test")
            val first = tapScope { connection.attachDevice("emulator-5554") }
            val second = tapScope { connection.attachDevice("emulator-5555") }
            assertEquals(2, connection.liveDeviceCount, "registry retains live handles")
            try {
                // Gate the AttachDevice response so the racing registration is provably in
                // flight when the terminal invalidation lands (deterministic, no sleep). The
                // racing call either fails at the pre-RPC gate or returns only as an
                // invalidated handle; the registry keeps the handle until close either way.
                fakeDevices.openRelease = CompletableDeferred()
                fakeDevices.openEntered = CompletableDeferred()
                val racing =
                    async {
                        runCatching { tapScope { connection.attachDevice("emulator-5559") } }
                    }
                withTimeout(5_000) { fakeDevices.openEntered.await() }
                // Server ends the parked stream after establishment: unexpected termination.
                fakeConnections.finishParkedObserve()
                withTimeout(5_000) {
                    while (!connection.isInvalid) delay(10)
                }
                // Release the gated AttachDevice into the terminal state.
                fakeDevices.openRelease.complete(Unit)
                // Both handles observed the post-establishment termination.
                val executeBefore = fakeDevices.executeCalls.get()
                tapScope {
                    assertFailsWith<ServerException> { first.info() }
                    assertFailsWith<ServerException> { second.screenshot() }
                    assertFailsWith<ServerException> { first.driverLog() }
                    assertFailsWith<ServerException> {
                        first.awaitUntil("x", timeout = 100.milliseconds) { true }
                    }
                    assertFailsWith<ServerException> { first.app("com.test").isRunning() }
                }
                assertEquals(executeBefore, fakeDevices.executeCalls.get(), "invalidated ops rejected without RPC")
                // The racing registration resolved during the terminal drop: either rejected at
                // the gate or returned only as an invalidated handle.
                val raced = withTimeout(5_000) { racing.await() }
                raced.onSuccess { handle ->
                    tapScope { assertFailsWith<ServerException> { handle.info() } }
                    tapScope { runCatching { handle.detach() } }
                }
                val opensAfterRace = fakeDevices.opens.size
                assertFailsWith<ServerException> {
                    tapScope { connection.attachDevice("emulator-5556") }
                }
                assertEquals(opensAfterRace, fakeDevices.opens.size, "no new session opened after invalidation")
                // Closing invalidated handles unregisters them; the registry returns to zero.
                tapScope {
                    runCatching { first.detach() }
                    runCatching { second.detach() }
                }
                withTimeout(5_000) {
                    while (connection.liveDeviceCount != 0) delay(10)
                }
                assertEquals(0, connection.liveDeviceCount, "closed handles leave the registry")
                // Explicit close still sends Disconnect exactly once.
                connection.close()
                assertEquals(1, fakeConnections.closes.get())
            } finally {
                runCatching { connection.close() }
            }
        }
    }

    @Test
    fun `observe error termination after first event invalidates with cause`() {
        runBlocking {
            val connection = client().connect("test")
            val device = tapScope { connection.attachDevice("emulator-5554") }
            fakeConnections.parkError =
                StatusRuntimeException(Status.UNAVAILABLE.withDescription("stream cut"))
            fakeConnections.finishParkedObserve()
            try {
                withTimeout(5_000) {
                    while (!connection.isInvalid) delay(10)
                }
                val failure =
                    assertFailsWith<ServerException> {
                        tapScope { device.info() }
                    }
                assertEquals("UNAVAILABLE", failure.status)
                assertTrue(failure.details.contains("liveness"), "unexpected: ${failure.details}")
            } finally {
                runCatching { connection.close() }
            }
        }
    }

    @Test
    fun `close sends Disconnect before dropping observe`() {
        runBlocking {
            val connection = client().connect("test")
            connection.close()
            // The fake sees the cancellation on its own thread, possibly after close returned.
            withTimeout(5_000) {
                while (!fakeConnections.order.contains("observe-cancelled")) delay(10)
            }
            assertEquals(listOf("disconnect", "observe-cancelled"), fakeConnections.order.toList())
        }
    }

    @Test
    fun `concurrent closes send one Close and share the result`() {
        runBlocking {
            fakeConnections.closeRelease = CompletableDeferred()
            val connection = client().connect("test")
            try {
                val joined = (1..8).map { CompletableDeferred<Unit>() }
                val closers =
                    (1..8).mapIndexed { index, _ ->
                        async(Dispatchers.Default) {
                            joined[index].complete(Unit)
                            connection.close()
                        }
                    }
                withTimeout(5_000) { joined.forEach { it.await() } }
                withTimeout(5_000) { fakeConnections.closeEntered.await() }
                // Deterministic shared-flight proof via the read-only duplicate seam: every
                // duplicate observed the shared closeDeferred before the RPC is released.
                withTimeout(5_000) {
                    while (connection.duplicateCloseCount < 7) delay(10)
                }
                assertEquals(1, fakeConnections.closes.get(), "single-flight while the RPC is in flight")
                // Every duplicate caller joined before the release and none returns early
                // while the single Disconnect RPC is parked.
                assertTrue(closers.none { it.isCompleted }, "duplicate closers joined the shared flight; none returns early")
                fakeConnections.closeRelease.complete(Unit)
                withTimeout(5_000) { closers.forEach { it.await() } }
                assertEquals(1, fakeConnections.closes.get())
                // Repeated close reuses the same completion without a new RPC.
                withTimeout(2_000) { connection.close() }
                assertEquals(1, fakeConnections.closes.get())
            } finally {
                fakeConnections.closeRelease.complete(Unit)
                runCatching { connection.close() }
            }
        }
    }

    @Test
    fun `close failure is shared by duplicate callers with mapping preserved`() {
        runBlocking {
            fakeConnections.closeError =
                daemonFailure(Status.DEADLINE_EXCEEDED, FailureReason.FAILURE_REASON_HOST_WAIT_TIMEOUT, "Timed out waiting for close")
            val connection = client().connect("test")
            try {
                val first = async(Dispatchers.Default) { runCatching { connection.close() } }
                val second = async(Dispatchers.Default) { runCatching { connection.close() } }
                val results = withTimeout(10_000) { listOf(first.await(), second.await()) }
                results.forEach { result ->
                    assertTrue(result.isFailure, "both callers observe the primary failure")
                    assertIs<WaitTimeoutException>(result.exceptionOrNull())
                }
                assertEquals(1, fakeConnections.closes.get(), "exactly one Disconnect RPC even on failure")
                // A later repeated close rethrows the same primary failure, still one RPC.
                assertFailsWith<WaitTimeoutException> {
                    withTimeout(5_000) { connection.close() }
                }
                assertEquals(1, fakeConnections.closes.get())
            } finally {
                runCatching { connection.close() }
            }
        }
    }

    @Test
    fun `cancelled close still records Close and cleans the scope`() {
        runBlocking {
            fakeConnections.closeRelease = CompletableDeferred()
            val connection = client().connect("test")
            try {
                val job = async { connection.close() }
                withTimeout(5_000) { fakeConnections.closeEntered.await() }
                job.cancel()
                // Release the server so the NonCancellable RPC can finish despite the cancel.
                fakeConnections.closeRelease.complete(Unit)
                withTimeout(10_000) { job.join() }
                assertTrue(job.isCompleted, "cancelled close still completes teardown")
                assertEquals(1, fakeConnections.closes.get())
                withTimeout(5_000) {
                    while (!fakeConnections.order.contains("observe-cancelled")) delay(10)
                }
            } finally {
                fakeConnections.closeRelease.complete(Unit)
                runCatching { connection.close() }
            }
        }
    }

    @Test
    fun `stubborn observe collector does not hold close past its bound`() {
        runBlocking {
            fakeConnections.observeMode = FakeConnections.ObserveMode.STUBBORN
            // Isolated per-instance bound (no shared mutation): safe under parallel tests.
            val connection = TapConnection(client(), "conn-stubborn", TapConnectionBounds(teardownMs = 300))
            connection.observe()
            try {
                val started = System.nanoTime()
                withTimeout(10_000) { connection.close() }
                val elapsedMs = (System.nanoTime() - started) / 1_000_000
                assertTrue(elapsedMs < 5_000, "bounded teardown despite stubborn collector, took ${elapsedMs}ms")
                assertEquals(1, fakeConnections.closes.get())
            } finally {
                runCatching { withTimeoutOrNull(10_000) { connection.close() } }
            }
        }
    }

    @Test
    fun `dropped observation still lets close run`() {
        runBlocking {
            val connection = client().connect("test")
            // Server ends the stream after the first event; the client marks the connection
            // unusable, but an explicit Close still runs and the scope still cleans up once.
            fakeConnections.finishParkedObserve()
            withTimeout(5_000) {
                while (!connection.isInvalid) delay(10)
            }
            withTimeout(5_000) {
                while (!fakeConnections.order.contains("observe-cancelled")) delay(10)
            }
            connection.close()
            assertTrue(fakeConnections.order.contains("disconnect"))
            assertEquals(1, fakeConnections.order.count { it == "observe-cancelled" })
        }
    }

    @Test
    fun `execute admitted before detach finishes before DetachDevice and later calls rejected`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                tapScope {
                    fakeDevices.hangExecute.complete(Unit)
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        val running = async { device.info() }
                        withTimeout(5_000) { fakeDevices.enteredExecute.await() }
                        fakeDevices.closeRelease = CompletableDeferred()
                        val closing = async { device.detach() }
                        withTimeout(5_000) {
                            while (!device.isDetached) delay(10)
                        }
                        // New operations after close started are rejected locally, no new RPC.
                        val callsBefore = fakeDevices.executeCalls.get()
                        assertFailsWith<TapUsageException> { device.info() }
                        assertFailsWith<TapUsageException> { device.screenshot() }
                        assertEquals(callsBefore, fakeDevices.executeCalls.get())
                        // Let the admitted Execute finish; the device detach follows it.
                        fakeDevices.hangExecuteResult.complete(CommandResult.getDefaultInstance())
                        withTimeout(5_000) { running.await() }
                        fakeDevices.closeRelease.complete(Unit)
                        withTimeout(5_000) { closing.await() }
                        assertEquals(
                            listOf("execute-enter", "execute-exit", "device-detach"),
                            fakeDevices.order.toList(),
                        )
                        assertEquals(1, fakeDevices.closeCalls.get())
                    } finally {
                        fakeDevices.hangExecuteResult.complete(CommandResult.getDefaultInstance())
                        fakeDevices.closeRelease.complete(Unit)
                        runCatching { device.detach() }
                    }
                }
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun `device drain timeout detaches only that device and keeps the connection`() {
        runBlocking {
            val connection = TapConnection(client(), "conn-failclosed", TapConnectionBounds(), DeviceBounds(drainMs = 300))
            connection.observe()
            try {
                tapScope {
                    val first = connection.attachDevice("emulator-5554")
                    val second = connection.attachDevice("emulator-5555")
                    assertEquals(2, connection.liveDeviceCount)
                    val firstPoll = CompletableDeferred<Unit>()
                    // Permanently parked admitted operation: never released to unblock close.
                    val parked =
                        async {
                            first.awaitUntil("parked", timeout = 30.seconds) {
                                if (!firstPoll.isCompleted) firstPoll.complete(Unit)
                                false
                            }
                        }
                    withTimeout(5_000) { firstPoll.await() }
                    // Duplicate closes share the same drain wait and the same terminal failure.
                    val closer1 = async { runCatching { first.detachAndReport() } }
                    val closer2 = async { runCatching { first.detachAndReport() } }
                    val firstFailure = withTimeout(10_000) { closer1.await() }.exceptionOrNull()
                    val secondFailure = withTimeout(10_000) { closer2.await() }.exceptionOrNull()
                    assertIs<ServerException>(firstFailure)
                    assertEquals("DEADLINE_EXCEEDED", firstFailure.status)
                    assertTrue(firstFailure.details.contains("drain timed out"), "unexpected: ${firstFailure.details}")
                    assertTrue(firstFailure.details.contains("fail-closed"), "unexpected: ${firstFailure.details}")
                    assertSame(firstFailure, secondFailure, "duplicate Device closes share the same timeout instance")
                    // Exactly one best-effort DetachDevice, for this device only; no Disconnect.
                    withTimeout(5_000) {
                        while (first.failClosedHandle?.isCompleted != true) delay(10)
                    }
                    assertEquals(listOf("attached-emulator-5554"), fakeDevices.closes.toList())
                    assertEquals(0, fakeConnections.closes.get(), "the shared connection is not disconnected")
                    assertFalse(connection.isInvalid, "the shared connection stays usable")
                    assertEquals(1, connection.liveDeviceCount, "only the poisoned handle is unregistered")
                    withTimeout(5_000) {
                        while (!first.cleanupTerminated) delay(10)
                    }
                    // The poisoned handle rejects locally; the sibling and new attaches still work.
                    assertFailsWith<TapUsageException> { first.info() }
                    second.info()
                    val third = connection.attachDevice("emulator-5556")
                    // A later duplicate still shares the same terminal failure, no new RPC.
                    val late = runCatching { withTimeout(5_000) { first.detachAndReport() } }.exceptionOrNull()
                    assertSame(firstFailure, late, "late duplicate shares the same terminal failure")
                    assertEquals(1, fakeDevices.closeCalls.get())
                    parked.cancelAndJoin()
                    second.detach()
                    third.detach()
                }
            } finally {
                runCatching { connection.close() }
            }
        }
    }

    @Test
    fun `fail-closed DetachDevice failure is suppressed without stranding`() {
        runBlocking {
            fakeDevices.closeError = StatusRuntimeException(Status.UNAVAILABLE.withDescription("detach boom"))
            val connection = TapConnection(client(), "conn-failclosed-err", TapConnectionBounds(), DeviceBounds(drainMs = 300))
            connection.observe()
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    val firstPoll = CompletableDeferred<Unit>()
                    val parked =
                        async {
                            device.awaitUntil("parked", timeout = 30.seconds) {
                                if (!firstPoll.isCompleted) firstPoll.complete(Unit)
                                false
                            }
                        }
                    withTimeout(5_000) { firstPoll.await() }
                    val failure = assertFailsWith<ServerException> { device.detachAndReport() }
                    assertEquals("DEADLINE_EXCEEDED", failure.status)
                    withTimeout(5_000) {
                        while (device.failClosedHandle?.isCompleted != true) delay(10)
                    }
                    assertTrue(
                        failure.suppressed.any { it.message?.contains("detach boom") == true },
                        "suppressed carries the DetachDevice failure, got: ${failure.suppressed.toList()}",
                    )
                    assertEquals(1, fakeDevices.closeCalls.get(), "exactly one DetachDevice even on failure")
                    assertEquals(0, fakeConnections.closes.get(), "no Disconnect on the fail-closed path")
                    assertEquals(0, connection.liveDeviceCount, "registry cleared even when DetachDevice fails")
                    withTimeout(5_000) {
                        while (!device.cleanupTerminated) delay(10)
                    }
                    val duplicate = assertFailsWith<ServerException> { withTimeout(5_000) { device.detachAndReport() } }
                    assertSame(failure, duplicate, "duplicate shares the same terminal failure with suppressed cause")
                    parked.cancelAndJoin()
                }
            } finally {
                fakeDevices.closeError = null
                runCatching { connection.close() }
            }
        }
    }

    @Test
    fun `awaitVisible maps only WAIT_TIMEOUT to WaitTimeoutException`() {
        waitMapping(ErrorCode.ERR_WAIT_TIMEOUT) { it.app("com.test").awaitVisible() }.let { assertIs<WaitTimeoutException>(it) }
        waitMapping(ErrorCode.ERR_DRIVER_UNHEALTHY) { it.app("com.test").awaitVisible() }.let {
            assertIs<CommandException>(it)
            assertEquals(ErrorCode.ERR_DRIVER_UNHEALTHY.toModel(), it.code)
        }
    }

    @Test
    fun `awaitScreenStable maps only WAIT_TIMEOUT to WaitTimeoutException`() {
        waitMapping(ErrorCode.ERR_WAIT_TIMEOUT) { it.app("com.test").awaitScreenStable() }.let { assertIs<WaitTimeoutException>(it) }
        waitMapping(ErrorCode.ERR_TRANSPORT_LOST) { it.app("com.test").awaitScreenStable() }.let {
            assertIs<CommandException>(it)
            assertEquals(ErrorCode.ERR_TRANSPORT_LOST.toModel(), it.code)
        }
    }

    @Test
    fun `scrollUntil propagates a failing step unchanged`() {
        val scroll: suspend (Device) -> Unit = { it.screen.element(res("list")).scrollUntil(text("row 40")) }
        waitMapping(ErrorCode.ERR_NOT_FOUND, scroll).let {
            assertIs<CommandException>(it)
            assertEquals(ErrorCode.ERR_NOT_FOUND.toModel(), it.code)
        }
    }

    @Test
    fun `element waits map only WAIT_TIMEOUT to WaitTimeoutException`() {
        waitMapping(ErrorCode.ERR_WAIT_TIMEOUT) { it.screen.await(text("x")).visible() }.let { assertIs<WaitTimeoutException>(it) }
        waitMapping(ErrorCode.ERR_DRIVER_UNHEALTHY) { it.screen.await(text("x")).gone() }.let { assertIs<CommandException>(it) }
    }

    @Test
    fun `unquarantine names the device and reports what is still off`() {
        runBlocking {
            assertEquals(
                UnquarantineResult(
                    true,
                    "BOOT_CHANGED: rebooted",
                    listOf("stopped the driver"),
                    listOf("device settings a session changed were not restored"),
                ),
                client().unquarantine("85e49002"),
            )
            assertEquals(listOf("85e49002"), fakeDevices.unquarantined.toList())
        }
    }

    @Test
    fun `driver startup policy is independent of installation and reuse provenance is optional`() =
        runBlocking<Unit> {
            client().connect("runtime policy").use { connection ->
                tapScope("runtime policy") {
                    fakeDevices.reusedReply = true
                    val automatic = connection.attachDevice("emulator-5554")
                    try {
                        assertEquals(true, automatic.driverReused)
                        assertEquals(
                            io.github.noamcohen48.tap.api.v1.DriverStartPolicy.DRIVER_START_AUTO,
                            fakeDevices.attachRequests.last().driverStart,
                        )
                    } finally {
                        automatic.detach()
                    }
                    fakeDevices.reusedReply = false
                    val cold =
                        connection.attachDevice(
                            "emulator-5554",
                            options = DeviceOptions(skipDriverInstall = true, driverStart = DriverStart.COLD),
                        )
                    try {
                        assertEquals(false, cold.driverReused)
                        assertTrue(fakeDevices.attachRequests.last().skipDriverInstall)
                        assertEquals(
                            io.github.noamcohen48.tap.api.v1.DriverStartPolicy.DRIVER_START_COLD,
                            fakeDevices.attachRequests.last().driverStart,
                        )
                    } finally {
                        cold.detach()
                    }
                    fakeDevices.reusedReply = null
                    val older = connection.attachDevice("emulator-5554")
                    try {
                        assertNull(older.driverReused)
                    } finally {
                        older.detach()
                    }
                }
            }
        }

    @Test
    fun `inspecting a quarantined device asks for it and carries the reason`() {
        runBlocking {
            client().connect("test").use { connection ->
                tapScope("inspect") {
                    val device = connection.attachDevice("85e49002", options = DeviceOptions(inspectQuarantined = true))
                    try {
                        assertEquals("BOOT_CHANGED: rebooted", device.quarantineReason)
                        assertTrue(fakeDevices.attachRequests.last().inspectQuarantined)
                    } finally {
                        device.detach()
                    }
                    val plain = connection.attachDevice("emulator-5554")
                    try {
                        assertNull(plain.quarantineReason)
                        assertFalse(fakeDevices.attachRequests.last().hasInspectQuarantined())
                    } finally {
                        plain.detach()
                    }
                }
            }
        }
    }

    @Test
    fun `available serials end with quarantines that attaching retries`() {
        runBlocking {
            fun entry(
                serial: String,
                state: io.github.noamcohen48.tap.api.v1.DeviceState,
                retry: Boolean = false,
            ) = io.github.noamcohen48.tap.api.v1.DeviceEntry
                .newBuilder()
                .setSerial(serial)
                .setState(state)
                .setRetryOnAttach(retry)
                .build()
            fakeDevices.listed =
                listOf(
                    entry("retry", io.github.noamcohen48.tap.api.v1.DeviceState.DEVICE_QUARANTINED, retry = true),
                    entry("stuck", io.github.noamcohen48.tap.api.v1.DeviceState.DEVICE_QUARANTINED),
                    entry("held", io.github.noamcohen48.tap.api.v1.DeviceState.DEVICE_LEASED),
                    entry("free", io.github.noamcohen48.tap.api.v1.DeviceState.DEVICE_FREE),
                )
            assertTrue(client().devices().first().retryOnAttach)
            client().connect("test").use { connection -> assertEquals(listOf("free", "held", "retry"), connection.availableSerials()) }
        }
    }

    @Test
    fun `attach block needs no tapScope and always detaches`() {
        runBlocking {
            client().connect("test").use { connection ->
                assertEquals("done", connection.attach("emulator-5554") { "done" })
                assertEquals(listOf("attached-emulator-5554"), fakeDevices.closes.toList())

                // Inside an existing scope it reuses the caller's TapContext instead of nesting.
                tapScope("outer") {
                    connection.attach("emulator-5554") { assertEquals("outer", currentCoroutineContext()[TapContext]?.owner) }
                }
                assertEquals(2, fakeDevices.closes.size)
            }
        }
    }

    @Test
    fun `attach block failure wins over a detach failure, which is suppressed`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                fakeDevices.closeError = io.grpc.StatusException(Status.INTERNAL.withDescription("detach broke"))
                val failure =
                    assertFailsWith<IllegalStateException> {
                        connection.attach("emulator-5554") { error("body broke") }
                    }
                assertEquals("body broke", failure.message)
                // Stack-trace recovery (debug mode) may hand back a copy whose cause is the original.
                val suppressed = generateSequence<Throwable>(failure) { it.cause }.flatMap { it.suppressed.asSequence() }.toList()
                assertEquals(listOf("INTERNAL: detach broke"), suppressed.map { it.message })
                assertEquals(1, fakeDevices.closeCalls.get())

                fakeDevices.closeError = null
                fakeDevices.quarantineNextClose = "reboot needed"
                val quarantined = assertFailsWith<TapException> { connection.attach("emulator-5554") { } }
                assertTrue(quarantined.message!!.contains("reboot needed"))
            } finally {
                fakeDevices.closeError = null
                connection.close()
            }
        }
    }

    @Test
    fun `use closes the connection after the block, also when it fails`() {
        runBlocking {
            val kept = client().connect("test")
            assertEquals(kept, kept.use { it })
            assertTrue(kept.isClosed)
            lateinit var failed: TapConnection
            assertFailsWith<IllegalStateException> {
                client().connect("test").use {
                    failed = it
                    error("body broke")
                }
            }
            assertTrue(failed.isClosed)
        }
    }

    @Test
    fun `close reports devices the server could not leave clean, after the block's own failure`() {
        runBlocking {
            fakeConnections.cleanupIssues = mapOf("emulator-5554" to "settings not restored")
            try {
                val connection = client().connect("test")
                val failure = assertFailsWith<TapException> { connection.close() }
                assertTrue(failure.message!!.contains("emulator-5554: settings not restored"))
                assertTrue(connection.isClosed)
                val body = assertFailsWith<IllegalStateException> { client().connect("test").use { error("body broke") } }
                val suppressed = generateSequence<Throwable>(body) { it.cause }.flatMap { it.suppressed.asSequence() }.toList()
                assertTrue(suppressed.any { it.message!!.contains("settings not restored") })
            } finally {
                fakeConnections.cleanupIssues = emptyMap()
            }
        }
    }

    @Test
    fun `capture keeps the parts it got and records why the others are missing`() {
        runBlocking {
            fakeDevices.executeResponder = { request ->
                when {
                    request.command.hasDeviceInfo() -> {
                        CommandResult
                            .newBuilder()
                            .setDeviceInfo(
                                io.github.noamcohen48.tap.api.v1.DeviceInfo
                                    .newBuilder()
                                    .setApiLevel(34),
                            ).build()
                    }

                    request.command.hasDumpHierarchy() -> {
                        CommandResult
                            .newBuilder()
                            .setError(
                                io.github.noamcohen48.tap.api.v1.Error
                                    .newBuilder()
                                    .setCode(ErrorCode.ERR_DRIVER_UNHEALTHY),
                            ).build()
                    }

                    else -> {
                        null
                    }
                }
            }
            val dir = Files.createTempDirectory("tap-capture-test")
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        val capture = device.capture()
                        assertEquals(34, capture.info?.apiLevel)
                        assertEquals(null, capture.hierarchy)
                        // Nothing crashed: no crashes part.
                        assertEquals(
                            listOf(
                                Capture.SCREENSHOT,
                                Capture.DEVICE_INFO,
                                Capture.DRIVER_LOG,
                                Capture.LOGCAT,
                                Capture.ACTIVITIES,
                                Capture.WINDOWS,
                            ),
                            capture.artifacts.keys.toList(),
                        )
                        assertEquals(setOf(Capture.HIERARCHY), capture.failures.keys)
                        assertEquals(
                            ErrorCode.ERR_DRIVER_UNHEALTHY.toModel(),
                            assertIs<CommandException>(capture.failures[Capture.HIERARCHY]).code,
                        )
                        val saved = capture.saveTo(dir, "main-emulator-5554").map { it.fileName.toString() }
                        assertEquals(
                            listOf(
                                "main-emulator-5554.screenshot.png",
                                "main-emulator-5554.device-info.json",
                                "main-emulator-5554.driver-log.txt",
                                "main-emulator-5554.logcat.txt",
                                "main-emulator-5554.activities.txt",
                                "main-emulator-5554.windows.txt",
                            ),
                            saved,
                        )
                        fakeDevices.deviceLogs =
                            fakeDevices.deviceLogs
                                .toBuilder()
                                .setCrashes("E AndroidRuntime: FATAL EXCEPTION: main")
                                .build()
                        val logs = device.deviceLogs()
                        assertEquals("E AndroidRuntime: FATAL EXCEPTION: main", logs.crashes)
                        assertEquals(
                            listOf(Capture.LOGCAT, Capture.CRASHES, Capture.ACTIVITIES, Capture.WINDOWS),
                            logs.artifacts.keys.toList(),
                        )
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }
    }

    @Test
    fun `device wait timeouts carry the reason and match count, and one asks for exactly one`() {
        val ambiguous =
            io.github.noamcohen48.tap.api.v1.Error
                .newBuilder()
                .setCode(ErrorCode.ERR_WAIT_TIMEOUT)
                .setDetail("AMBIGUOUS")
                .setMatchCount(3)
        fakeDevices.executeRequests.clear()
        val failure =
            waitMappingWith({ CommandResult.newBuilder().setError(ambiguous).build() }) { it.screen.await(text("Row")).one() }
        assertIs<WaitTimeoutException>(failure)
        assertEquals(WaitReason.AMBIGUOUS, failure.reason)
        assertEquals(3, failure.matchCount)
        assertTrue(failure.message!!.contains("AMBIGUOUS (3 matches)"), failure.message)
        assertTrue(fakeDevices.executeRequests.any { it.command.waitVisible.exactlyOne })

        val unknown = ambiguous.clone().setDetail("SOMETHING_NEW").clearMatchCount()
        val later = waitMappingWith({ CommandResult.newBuilder().setError(unknown).build() }) { it.screen.await(text("Row")).gone() }
        assertIs<WaitTimeoutException>(later)
        assertEquals(null, later.reason)
        assertEquals(null, later.matchCount)
    }

    @Test
    fun `every command carries the timeout and one deadline policy`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554", Timeouts(action = 3.seconds, wait = 7.seconds))
                    device.info()
                    device.app("com.test").awaitVisible()
                    device.execute(
                        timeout = 2.seconds,
                    ) {
                        deviceInfo =
                            io.github.noamcohen48.tap.api.v1.DeviceInfoQuery
                                .getDefaultInstance()
                    }
                    assertEquals(listOf(3_000L, 7_000L, 2_000L), fakeDevices.executeRequests.map { it.command.timeoutMs })
                    device.detach()
                }
            } finally {
                connection.close()
            }
        }
    }

    /** Runs [call] against a fake whose every Execute fails with [code]; returns what it threw. */
    @Test
    fun `an app binds its package into the selector and the screen binds none`() {
        runBlocking {
            fakeDevices.executeResponder = { request ->
                if (request.command.hasExists()) CommandResult.newBuilder().setBool(true).build() else null
            }
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        device.app("com.test").element(text("OK")).exists()
                        device.screen.element(text("OK")).exists()
                        val (inApp, onScreen) =
                            fakeDevices.executeRequests
                                .map { it.command }
                                .filter { it.hasExists() }
                                .map { it.exists.selector }
                        assertEquals(text("OK").inPackage("com.test").proto, inApp)
                        assertEquals(text("OK").proto, onScreen)
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }
    }

    @Test
    fun `bounded scan collects overlapping viewports including final edge`() = runBlocking<Unit> {
        var scrolls = 0
        fun row(value: String) = ElementSnapshot.newBuilder().setContentDescription(value).setText(value).build()
        fakeDevices.executeResponder = { request ->
            when {
                request.command.hasSnapshot() -> CommandResult.newBuilder().setSnapshot(row("container")).build()
                request.command.hasSnapshots() -> CommandResult.newBuilder().setSnapshots(
                    io.github.noamcohen48.tap.api.v1.ElementSnapshotList.newBuilder()
                        .addAllElements(if (scrolls == 0) listOf(row("a"), row("b")) else listOf(row("b"), row("c"))),
                ).build()
                request.command.hasScroll() -> {
                    scrolls++
                    CommandResult.newBuilder().setDone(Done.getDefaultInstance()).setScrollObservation(
                        io.github.noamcohen48.tap.api.v1.ScrollObservation.newBuilder().setMovementValue(1).setEdgeValue(1),
                    ).build()
                }
                else -> null
            }
        }
        client().connect("scan").use { connection ->
            tapScope {
                val device = connection.attachDevice("emulator-5554")
                try {
                    val result = device.screen.element(res("list")).scan(
                        res("row"), { requireNotNull(it.contentDescription) }, maxScrolls = 5, maxItems = 100, timeout = 5.seconds,
                    )
                    assertEquals(listOf("a", "b", "c"), result.observations.map { it.key })
                    assertEquals(2, result.observations[1].seenInReads)
                    assertEquals(ScanStopReason.EDGE_DETECTED, result.stopReason)
                    assertEquals(1, result.scrolls)
                    assertEquals(2, result.reads)
                    assertEquals("NOT_GUARANTEED", result.coverage)
                    val reads = fakeDevices.executeRequests.map { it.command }.filter { it.hasSnapshots() }
                    assertTrue(reads.all { it.snapshots.selector == res("list").descendant(res("row")).proto })
                    assertEquals(listOf("b", "c"), device.screen.elements(res("row")).texts())
                    assertEquals(listOf("b", "c"), device.app("com.test").elements(res("row")).texts())
                    assertEquals(res("row").inPackage("com.test").proto, fakeDevices.executeRequests.last().command.snapshots.selector)
                } finally { device.detach() }
            }
        }
    }

    @Test
    fun `bounded scan limits no progress collisions and command failures stay explicit`() = runBlocking<Unit> {
        var collide = false
        var fail = false
        fakeDevices.executeResponder = { request ->
            when {
                request.command.hasSnapshot() -> CommandResult.newBuilder().setSnapshot(ElementSnapshot.getDefaultInstance()).build()
                request.command.hasSnapshots() -> CommandResult.newBuilder().setSnapshots(
                    io.github.noamcohen48.tap.api.v1.ElementSnapshotList.newBuilder().addAllElements(
                        List(if (collide) 2 else 1) { ElementSnapshot.newBuilder().setText("same").build() },
                    ),
                ).build()
                request.command.hasScroll() && fail -> CommandResult.newBuilder().setError(
                    io.github.noamcohen48.tap.api.v1.Error.newBuilder().setCode(ErrorCode.ERR_INDETERMINATE),
                ).build()
                else -> null
            }
        }
        client().connect("scan").use { connection ->
            tapScope {
                val device = connection.attachDevice("emulator-5554")
                try {
                    val container = device.screen.element(res("list"))
                    suspend fun scan(scrolls: Int = 5, items: Int = 100) = container.scan(
                        res("row"), { requireNotNull(it.text) }, maxScrolls = scrolls, maxItems = items, timeout = 5.seconds,
                    )
                    assertEquals(ScanStopReason.NO_PROGRESS, scan().stopReason)
                    assertEquals(ScanStopReason.SCROLL_LIMIT, scan(scrolls = 0).stopReason)
                    assertEquals(ScanStopReason.ITEM_LIMIT, scan(items = 1).stopReason)
                    collide = true
                    val collision = assertFailsWith<IllegalArgumentException> { scan() }
                    assertNotNull(collision.scanPartial)
                    collide = false
                    fail = true
                    val error = assertFailsWith<CommandException> { scan() }
                    assertEquals(ErrorCode.ERR_INDETERMINATE.toModel(), error.code)
                    assertEquals(1, error.scanPartial!!.scrolls)
                    assertEquals(1, error.scanPartial!!.observations.size)
                    assertNull(error.scanPartial!!.stopReason)
                    assertFailsWith<IllegalArgumentException> { scan(scrolls = -1) }
                    assertFailsWith<IllegalArgumentException> {
                        container.first().scan(res("row"), { it.text ?: "" }, 1, 10, 1.seconds)
                    }
                } finally { device.detach() }
            }
        }
    }

    @Test
    fun `scrollUntil scrolls until the target exists inside the container`() {
        runBlocking {
            var scrolls = 0
            fakeDevices.executeResponder = { request ->
                when {
                    request.command.hasScroll() -> {
                        CommandResult
                            .newBuilder()
                            .setDone(Done.getDefaultInstance())
                            .build()
                            .also { scrolls++ }
                    }

                    request.command.hasExists() -> {
                        CommandResult.newBuilder().setBool(scrolls == 3).build()
                    }

                    else -> {
                        null
                    }
                }
            }
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        val list = device.screen.element(res("list"))
                        val inList = res("list").descendant(text("row 40"))
                        assertEquals(inList, list.scrollUntil(text("row 40")).selector)
                        val ops = fakeDevices.executeRequests.map { it.command }.filter { it.hasExists() || it.hasScroll() }
                        assertEquals(
                            List(3) { listOf("exists", "scroll") }.flatten() + "exists",
                            ops.map { if (it.hasExists()) "exists" else "scroll" },
                        )
                        assertTrue(ops.filter { it.hasExists() }.all { it.exists.selector == inList.proto })
                        assertTrue(
                            ops.filter { it.hasScroll() }.all {
                                it.scroll.selector == res("list").proto &&
                                    it.scroll.direction == Direction.DIR_DOWN
                            },
                        )
                        // A picked container cannot be carried into a relation: the bare target is used.
                        assertEquals(text("row 40"), list.first().scrollUntil(text("row 40")).selector)
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }
    }

    @Test
    fun `count waits fall back to the legacy count command after unsupported`() = runBlocking<Unit> {
        val connection = client().connect("legacy")
        try {
            fakeDevices.executeResponder = { request ->
                when {
                    request.command.hasWaitCount() -> CommandResult.newBuilder().setError(
                        io.github.noamcohen48.tap.api.v1.Error.newBuilder().setCode(ErrorCode.ERR_UNSUPPORTED),
                    ).build()
                    request.command.hasCount() -> CommandResult.newBuilder().setCount(2).build()
                    else -> null
                }
            }
            tapScope {
                val device = connection.attachDevice("emulator-5554")
                device.screen.await(text("Row")).count(2)
                assertEquals(
                    listOf(Command.OpCase.WAIT_COUNT, Command.OpCase.COUNT),
                    fakeDevices.executeRequests.map { it.command.opCase }.filter {
                        it == Command.OpCase.WAIT_COUNT || it == Command.OpCase.COUNT
                    },
                )
            }
        } finally {
            fakeDevices.executeResponder = null
            connection.close()
        }
    }

    @Test
    fun `a state wait is one device command on the picked selector`() {
        runBlocking {
            val sent = mutableListOf<Command>()
            fakeDevices.executeResponder = { request -> null.also { if (request.command.hasWaitState()) sent += request.command } }
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        val picked = text("Row").at(2)
                        val wait = device.screen.await(picked)
                        assertEquals(picked, wait.enabled().selector)
                        wait.unchecked()
                        wait.textContains("Pa")
                        wait.until(enabled() and text("Pay", MatchMode.STARTS_WITH))
                        assertEquals(List(4) { picked.proto }, sent.map { it.waitState.selector })
                        assertEquals(enabled().proto.node, sent[0].waitState.condition)
                        assertEquals(checked(false).proto.node, sent[1].waitState.condition)
                        assertEquals(text("Pa", MatchMode.CONTAINS).proto.node, sent[2].waitState.condition)
                        assertEquals((enabled() and text("Pay", MatchMode.STARTS_WITH)).proto.node, sent[3].waitState.condition)
                        assertFailsWith<IllegalArgumentException> { wait.until(enabled().first()) }
                        assertEquals(4, sent.size)
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }
    }

    @Test
    fun `reachable is a device check and wait on the picked selector`() {
        runBlocking {
            val sent = mutableListOf<Command>()
            fakeDevices.executeResponder = { request ->
                val command = request.command
                if (command.hasReachable() || command.hasWaitReachable() || command.hasWaitStable()) sent += command
                if (command.hasReachable()) CommandResult.newBuilder().setBool(false).build() else null
            }
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        val title = text("Cart").first()
                        assertFalse(device.screen.element(title).isReachable())
                        assertEquals(title, device.screen.await(title).reachable().selector)
                        device.screen.await(title).stableFor(300.milliseconds).reachable()
                        assertEquals(title.proto, sent[0].reachable.selector)
                        assertEquals(title.proto, sent[1].waitReachable.selector)
                        assertEquals(title.proto, sent[2].waitStable.reachable.selector)
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }
    }

    @Test
    fun `a reachable wait says what covers the node`() {
        val covered =
            io.github.noamcohen48.tap.api.v1.Error
                .newBuilder()
                .setCode(ErrorCode.ERR_WAIT_TIMEOUT)
                .setDetail("OBSCURED")
                .setMessage("The touch point is covered by a window of com.shop")
        val title = text("Cart").first()
        val failure =
            waitMappingWith({ CommandResult.newBuilder().setError(covered).build() }) { it.screen.await(title).reachable() }
        assertIs<WaitTimeoutException>(failure)
        assertEquals(WaitReason.OBSCURED, failure.reason)
        assertEquals(covered.message, failure.lastObservation)
    }

    @Test
    fun `a state wait timeout carries the last state, and AMBIGUOUS is a command failure`() {
        val notReached =
            io.github.noamcohen48.tap.api.v1.Error
                .newBuilder()
                .setCode(ErrorCode.ERR_WAIT_TIMEOUT)
                .setDetail("STATE_NOT_REACHED")
                .setLastState(ElementSnapshot.newBuilder().setText("Placing order").setEnabled(false))
        val failure = waitMappingWith({ CommandResult.newBuilder().setError(notReached).build() }) { it.screen.await(res("pay")).enabled() }
        assertIs<WaitTimeoutException>(failure)
        assertEquals(WaitReason.STATE_NOT_REACHED, failure.reason)
        assertEquals("Placing order", failure.lastState?.text)
        assertTrue(failure.message!!.contains("text=Placing order enabled=false"), failure.message)

        val parts = notReached.clone().addConditionHolds(true).addConditionHolds(false)
        val partly =
            waitMappingWith({ CommandResult.newBuilder().setError(parts).build() }) {
                it.screen.await(res("pay")).until(enabled(false) and text("Pay"))
            }
        assertIs<WaitTimeoutException>(partly)
        assertEquals(listOf("enabled(false)" to true, "text(\"Pay\")" to false), partly.conditionParts.map { it.part to it.holds })
        assertTrue(partly.message!!.endsWith("\n  enabled(false): yes\n  text(\"Pay\"): no (\"Placing order\")"), partly.message)

        val ambiguous =
            io.github.noamcohen48.tap.api.v1.Error
                .newBuilder()
                .setCode(ErrorCode.ERR_AMBIGUOUS)
        val many = waitMappingWith({ CommandResult.newBuilder().setError(ambiguous).build() }) { it.screen.await(text("Row")).checked() }
        assertIs<CommandException>(many)
        assertEquals(ErrorCode.ERR_AMBIGUOUS.toModel(), many.code)
    }

    @Test
    fun `NOT_FOUND carries the narrowing of each selector part`() {
        val narrowing =
            SelectorNarrowing
                .newBuilder()
                .addParts(
                    NarrowingPart
                        .newBuilder()
                        .setAlone(0)
                        .setWithout(2)
                        .addNearMisses("Pay now")
                        .addNearMisses("Pay later"),
                ).addParts(NarrowingPart.newBuilder().setAlone(14))
                .addParts(NarrowingPart.newBuilder().setAlone(40))
        val notFound =
            io.github.noamcohen48.tap.api.v1.Error
                .newBuilder()
                .setCode(ErrorCode.ERR_NOT_FOUND)
                .setNarrowing(narrowing)
        val failure =
            waitMappingWith(
                { CommandResult.newBuilder().setError(notFound).build() },
            ) { it.app("com.shop").element(text("Pay").clickable()).tap() }
        assertIs<CommandException>(failure)
        val explained = assertNotNull(failure.narrowing)
        assertEquals(listOf("text(\"Pay\")", "clickable()", "app(\"com.shop\")"), explained.parts.map { it.part })
        assertTrue(
            failure.message!!.endsWith(
                "\nno node matches text(\"Pay\") and clickable() and app(\"com.shop\"); each part:\n" +
                    "  text(\"Pay\"): 0 alone, 2 without it (seen: \"Pay now\", \"Pay later\")\n" +
                    "  clickable(): 14 alone, 0 without it\n" +
                    "  app(\"com.shop\"): 40 alone, 0 without it",
            ),
            failure.message,
        )

        val pick = notFound.clone().setNarrowing(SelectorNarrowing.newBuilder().setMatches(2))
        val picked = waitMappingWith({ CommandResult.newBuilder().setError(pick).build() }) { it.screen.element(text("Row").at(3)).tap() }
        assertIs<CommandException>(picked)
        assertTrue(picked.message!!.endsWith("\nonly 2 nodes match text(\"Row\").at(3); its pick needs 4"), picked.message)

        val drag = notFound.clone().setNarrowing(SelectorNarrowing.newBuilder().setSelectorIndex(1))
        val dragged =
            waitMappingWith({ CommandResult.newBuilder().setError(drag).build() }) { it.screen.element(text("Card")).dragTo(res("bin")) }
        assertIs<CommandException>(dragged)
        assertEquals("res(\"bin\")", dragged.narrowing?.selector)

        val misfit = notFound.clone().setNarrowing(SelectorNarrowing.newBuilder().addParts(NarrowingPart.getDefaultInstance()))
        val dropped =
            waitMappingWith({ CommandResult.newBuilder().setError(misfit).build() }) { it.screen.element(text("Pay").clickable()).tap() }
        assertIs<CommandException>(dropped)
        assertNull(dropped.narrowing)
    }

    @Test
    fun `a NO_MATCH wait timeout carries the narrowing`() {
        val noMatch =
            io.github.noamcohen48.tap.api.v1.Error
                .newBuilder()
                .setCode(ErrorCode.ERR_WAIT_TIMEOUT)
                .setDetail("NO_MATCH")
                .setNarrowing(
                    SelectorNarrowing
                        .newBuilder()
                        .addParts(
                            NarrowingPart.newBuilder().setAlone(1),
                        ).addParts(NarrowingPart.newBuilder().setWithout(1)),
                )
        val failure =
            waitMappingWith({ CommandResult.newBuilder().setError(noMatch).build() }) { it.screen.await(res("terms").enabled()).checked() }
        assertIs<WaitTimeoutException>(failure)
        assertEquals(listOf("res(\"terms\")", "enabled()"), failure.narrowing?.parts?.map { it.part })
        assertTrue(failure.message!!.contains("\n  enabled(): 0 alone, 1 without it"), failure.message)
    }

    @Test
    fun `openNotifications and openQuickSettings send the system panel command`() {
        runBlocking {
            fakeDevices.executeResponder = { request ->
                if (request.command.hasOpenSystemPanel()) CommandResult.newBuilder().setDone(Done.getDefaultInstance()).build() else null
            }
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        device.openNotifications()
                        device.openQuickSettings()
                        val panels =
                            fakeDevices.executeRequests
                                .map { it.command }
                                .filter { it.hasOpenSystemPanel() }
                                .map { it.openSystemPanel.panel }
                        assertEquals(listOf(SystemPanel.SYSTEM_PANEL_NOTIFICATIONS, SystemPanel.SYSTEM_PANEL_QUICK_SETTINGS), panels)
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }
    }

    @Test
    fun `rotation methods send one typed mutation each`() {
        runBlocking {
            fakeDevices.executeResponder = { request ->
                if (request.command.opCase in
                    setOf(
                        Command.OpCase.SET_ORIENTATION,
                        Command.OpCase.SET_DISPLAY_ROTATION,
                        Command.OpCase.UNFREEZE_ROTATION,
                    )
                ) {
                    CommandResult.newBuilder().setDone(Done.getDefaultInstance()).build()
                } else {
                    null
                }
            }
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        device.setOrientation(Orientation.LANDSCAPE)
                        device.setDisplayRotation(DisplayRotation.UPSIDE_DOWN)
                        device.unfreezeRotation()
                        val commands =
                            fakeDevices.executeRequests.map { it.command }.filter {
                                it.opCase in
                                    setOf(
                                        Command.OpCase.SET_ORIENTATION,
                                        Command.OpCase.SET_DISPLAY_ROTATION,
                                        Command.OpCase.UNFREEZE_ROTATION,
                                    )
                            }
                        assertEquals(
                            listOf(
                                Command.OpCase.SET_ORIENTATION,
                                Command.OpCase.SET_DISPLAY_ROTATION,
                                Command.OpCase.UNFREEZE_ROTATION,
                            ),
                            commands.map { it.opCase },
                        )
                        assertEquals(
                            io.github.noamcohen48.tap.api.v1.Orientation.ORIENTATION_LANDSCAPE,
                            commands[0].setOrientation.orientation,
                        )
                        assertEquals(
                            io.github.noamcohen48.tap.api.v1.DisplayRotation.DISPLAY_ROTATION_UPSIDE_DOWN,
                            commands[1].setDisplayRotation.rotation,
                        )
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }
    }

    @Test
    fun `counted taps and timed presses are single bounded commands`() =
        runBlocking<Unit> {
            fakeDevices.executeResponder = { CommandResult.newBuilder().setDone(Done.getDefaultInstance()).build() }
            val connection = client().connect("timed-touch")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        val element = device.screen.element(res("target"))
                        element.tap(2.seconds)
                        element.longTap(2.seconds)
                        val legacy =
                            fakeDevices.executeRequests.map { it.command }.filter {
                                it.opCase == Command.OpCase.TAP || it.opCase == Command.OpCase.LONG_TAP
                            }
                        assertEquals(listOf(Command.OpCase.TAP, Command.OpCase.LONG_TAP), legacy.map { it.opCase })
                        assertTrue(legacy.all { it.timeoutMs == 2000L })
                        element.tripleTap()
                        element.tap(count = 7, interval = 200.milliseconds)
                        element.longTap(duration = 2500.milliseconds, timeout = 4.seconds)
                        val commands =
                            fakeDevices.executeRequests.map { it.command }.filter {
                                it.opCase == Command.OpCase.MULTI_TAP || it.opCase == Command.OpCase.HOLD
                            }
                        assertEquals(3, commands.size)
                        assertEquals(3, commands[0].multiTap.count)
                        assertEquals(100L, commands[0].multiTap.intervalMs)
                        assertEquals(7, commands[1].multiTap.count)
                        assertEquals(200L, commands[1].multiTap.intervalMs)
                        assertEquals(2500L, commands[2].hold.durationMs)
                        assertEquals(4000L, commands[2].timeoutMs)
                        assertEquals(res("target").proto, commands[2].hold.selector)
                        val before = fakeDevices.executeRequests.size
                        assertFailsWith<IllegalArgumentException> { element.tap(count = 0) }
                        assertFailsWith<IllegalArgumentException> { element.tap(count = 101) }
                        assertFailsWith<IllegalArgumentException> { element.tap(count = 1, interval = 39.milliseconds) }
                        assertFailsWith<IllegalArgumentException> { element.tap(count = 100, interval = 1.seconds) }
                        assertFailsWith<IllegalArgumentException> { element.longTap(duration = 0.milliseconds) }
                        assertFailsWith<IllegalArgumentException> { element.longTap(duration = 31.seconds) }
                        assertEquals(before, fakeDevices.executeRequests.size)
                        device.pressKey(25)
                        device.pressKey(Keys.VOLUME_DOWN, count = 2, interval = 300.milliseconds)
                        device.longPressKey(25, duration = 2.seconds)
                        device.longPressKey(26)
                        val keys = fakeDevices.executeRequests.map { it.command }.filter { it.opCase == Command.OpCase.PRESS_KEY }
                        assertEquals(listOf(false, false, false, true), keys.map { it.pressKey.longPress })
                        assertFalse(keys[0].pressKey.hasCount() || keys[0].pressKey.hasDurationMs())
                        assertEquals(2 to 300L, keys[1].pressKey.count to keys[1].pressKey.intervalMs)
                        assertEquals(2000L, keys[2].pressKey.durationMs)
                        assertTrue(keys[2].timeoutMs > 2000L, "the default timeout covers the hold")
                        val sent = fakeDevices.executeRequests.size
                        assertFailsWith<IllegalArgumentException> { device.pressKey(25, count = 0) }
                        assertFailsWith<IllegalArgumentException> { device.longPressKey(25, duration = 31.seconds) }
                        assertFailsWith<IllegalArgumentException> { device.longPressKey(25, duration = 1.seconds, count = 100) }
                        // A long press counts at its worst case (1500 ms): twenty do not fit in 30 s.
                        assertFailsWith<IllegalArgumentException> { device.longPressKey(25, count = 20) }
                        assertEquals(sent, fakeDevices.executeRequests.size)
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                connection.close()
            }
        }

    @Test
    fun `tapOutsidePanel sends one command naming the panel's node`() =
        runBlocking<Unit> {
            fakeDevices.executeResponder = {
                CommandResult.newBuilder().setOutsideTouch(OutsideTouch.newBuilder().setX(540).setY(1519).setPanel("window [28,943][1052,1456], below")).build()
            }
            val connection = client().connect("tap-outside")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        device.screen.element(text("Dialog title")).tapOutsidePanel()
                        device.screen.element(res("dropdown")).tapOutsidePanel(timeout = 3.seconds, allowReachBelow = true)
                        val commands = fakeDevices.executeRequests.map { it.command }.filter { it.opCase == Command.OpCase.TAP_OUTSIDE_PANEL }
                        assertEquals(2, commands.size)
                        assertEquals(text("Dialog title").proto, commands[0].tapOutsidePanel.selector)
                        assertFalse(commands[0].tapOutsidePanel.allowReachBelow)
                        assertTrue(commands[1].tapOutsidePanel.allowReachBelow)
                        assertEquals(3000L, commands[1].timeoutMs)
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                connection.close()
            }
        }

    @Test
    fun `screen, permission and gesture methods send their typed commands`() {
        runBlocking {
            val sent =
                setOf(
                    Command.OpCase.PRESS_KEY,
                    Command.OpCase.DISMISS_KEYGUARD,
                    Command.OpCase.WAIT_PERMISSION_PROMPT,
                    Command.OpCase.CHOOSE_PERMISSION,
                    Command.OpCase.DOUBLE_TAP,
                    Command.OpCase.DRAG,
                    Command.OpCase.PINCH,
                    Command.OpCase.FLING,
                )
            fakeDevices.executeResponder = { request ->
                when (request.command.opCase) {
                    Command.OpCase.WAIT_PERMISSION_PROMPT -> {
                        CommandResult
                            .newBuilder()
                            .setPermissionPrompt(
                                io.github.noamcohen48.tap.api.v1.PermissionPrompt
                                    .newBuilder()
                                    .setPackageName("com.android.permissioncontroller")
                                    .addChoices(io.github.noamcohen48.tap.api.v1.PermissionChoice.PERMISSION_ALLOW_FOREGROUND_ONLY)
                                    .addChoices(io.github.noamcohen48.tap.api.v1.PermissionChoice.PERMISSION_DENY),
                            ).build()
                    }

                    Command.OpCase.FLING -> {
                        CommandResult
                            .newBuilder()
                            .setDone(Done.getDefaultInstance())
                            .setScrollObservation(
                                io.github.noamcohen48.tap.api.v1.ScrollObservation
                                    .newBuilder()
                                    .setMovementValue(1)
                                    .setEdgeValue(2),
                            ).build()
                    }

                    in sent -> {
                        CommandResult.newBuilder().setDone(Done.getDefaultInstance()).build()
                    }

                    else -> {
                        null
                    }
                }
            }
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        device.wake()
                        device.sleep()
                        device.dismissKeyguard()
                        val prompt = device.awaitPermissionPrompt()
                        assertEquals(
                            PermissionPrompt(
                                "com.android.permissioncontroller",
                                listOf(PermissionChoice.ALLOW_FOREGROUND_ONLY, PermissionChoice.DENY),
                            ),
                            prompt,
                        )
                        device.choosePermission(PermissionChoice.DENY_AND_DONT_ASK_AGAIN)
                        val card = device.screen.element(res("card"))
                        card.doubleTap()
                        card.dragTo(res("bin"))
                        card.pinchOpen()
                        card.pinchClose(percent = 40)
                        val flung = card.fling(io.github.noamcohen48.tap.sdk.Direction.DOWN)
                        assertEquals(ScrollResult(Movement.MOVED, ScrollEdge.NOT_REACHED), flung)
                        assertEquals(true, flung.canScrollMore)
                        assertEquals(false, ScrollResult(edge = ScrollEdge.REACHED).canScrollMore)
                        assertEquals(null, ScrollResult().canScrollMore)
                        val commands = fakeDevices.executeRequests.map { it.command }.filter { it.opCase in sent }
                        assertEquals(
                            listOf(
                                Command.OpCase.PRESS_KEY,
                                Command.OpCase.PRESS_KEY,
                                Command.OpCase.DISMISS_KEYGUARD,
                                Command.OpCase.WAIT_PERMISSION_PROMPT,
                                Command.OpCase.CHOOSE_PERMISSION,
                                Command.OpCase.DOUBLE_TAP,
                                Command.OpCase.DRAG,
                                Command.OpCase.PINCH,
                                Command.OpCase.PINCH,
                                Command.OpCase.FLING,
                            ),
                            commands.map { it.opCase },
                        )
                        assertEquals(listOf(224, 223), commands.take(2).map { it.pressKey.keyCode })
                        assertEquals(
                            io.github.noamcohen48.tap.api.v1.PermissionChoice.PERMISSION_DENY_AND_DONT_ASK_AGAIN,
                            commands[4].choosePermission.choice,
                        )
                        assertEquals(res("card").proto, commands[6].drag.selector)
                        assertEquals(res("bin").proto, commands[6].drag.target)
                        assertEquals(
                            listOf(
                                io.github.noamcohen48.tap.api.v1.PinchDirection.PINCH_OPEN to 80,
                                io.github.noamcohen48.tap.api.v1.PinchDirection.PINCH_CLOSE to 40,
                            ),
                            commands.slice(7..8).map { it.pinch.direction to it.pinch.percent },
                        )
                        assertEquals(Direction.DIR_DOWN, commands[9].fling.direction)
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }
    }

    @Test
    fun `awaitPermissionPrompt timeout carries NO_PERMISSION_PROMPT`() {
        val none =
            io.github.noamcohen48.tap.api.v1.Error
                .newBuilder()
                .setCode(ErrorCode.ERR_WAIT_TIMEOUT)
                .setDetail("NO_PERMISSION_PROMPT")
        val failure = waitMappingWith({ CommandResult.newBuilder().setError(none).build() }) { it.awaitPermissionPrompt() }
        assertIs<WaitTimeoutException>(failure)
        assertEquals(WaitReason.NO_PERMISSION_PROMPT, failure.reason)
    }

    @Test
    fun `keyboard, clipboard and toast methods send their typed commands`() {
        runBlocking {
            fakeDevices.executeResponder = { request ->
                val result = CommandResult.newBuilder()
                when (request.command.opCase) {
                    Command.OpCase.GET_CLIPBOARD -> {
                        result.setText("copied").build()
                    }

                    Command.OpCase.AWAIT_TOAST -> {
                        result
                            .setToast(
                                io.github.noamcohen48.tap.api.v1.Toast
                                    .newBuilder()
                                    .setText("Saved")
                                    .setPackageName("com.test"),
                            ).build()
                    }

                    Command.OpCase.DEVICE_INFO -> {
                        result
                            .setDeviceInfo(
                                io.github.noamcohen48.tap.api.v1.DeviceInfo
                                    .newBuilder()
                                    .setApiLevel(34)
                                    .setKeyboardShown(true),
                            ).build()
                    }

                    Command.OpCase.HIDE_KEYBOARD, Command.OpCase.PERFORM_IME_ACTION, Command.OpCase.SET_CLIPBOARD -> {
                        result.setDone(Done.getDefaultInstance()).build()
                    }

                    else -> {
                        null
                    }
                }
            }
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        assertTrue(device.keyboardShown())
                        device.hideKeyboard()
                        device.screen.element(res("search")).imeAction()
                        device.setClipboard("hello")
                        assertEquals("copied", device.clipboard())
                        assertEquals(Toast("Saved", "com.test"), device.awaitToast())
                        device.app("com.test").awaitToast("Sav", MatchMode.STARTS_WITH)
                        device.awaitToast(packageName = "com.android.systemui")
                        device.app("com.test").awaitToast("SAVED", ignoreCase = true)
                        val commands = fakeDevices.executeRequests.map { it.command }
                        val toasts = commands.filter { it.hasAwaitToast() }.map { it.awaitToast }
                        assertEquals(4, toasts.size)
                        assertEquals(listOf(false, false, false, true), toasts.map { it.ignoreCase })
                        assertFalse(toasts[0].hasText())
                        assertEquals(io.github.noamcohen48.tap.api.v1.MatchMode.MATCH_UNSPECIFIED, toasts[0].mode)
                        assertFalse(toasts[0].hasPackageName())
                        assertEquals("Sav", toasts[1].text)
                        assertEquals(io.github.noamcohen48.tap.api.v1.MatchMode.MATCH_STARTS_WITH, toasts[1].mode)
                        assertEquals("com.test", toasts[1].packageName)
                        assertEquals("com.android.systemui", toasts[2].packageName)
                        assertEquals(res("search").proto, commands.single { it.hasPerformImeAction() }.performImeAction.selector)
                        assertEquals("hello", commands.single { it.hasSetClipboard() }.setClipboard.text)
                        assertTrue(commands.any { it.hasHideKeyboard() } && commands.any { it.hasGetClipboard() })
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }
    }

    @Test
    fun `accessibility actions, progress and location accuracy send their typed commands`() {
        runBlocking {
            fakeDevices.executeResponder = { request ->
                val result = CommandResult.newBuilder()
                when (request.command.opCase) {
                    Command.OpCase.SNAPSHOT -> {
                        result
                            .setSnapshot(
                                io.github.noamcohen48.tap.api.v1.ElementSnapshot
                                    .newBuilder()
                                    .addActions(io.github.noamcohen48.tap.api.v1.StandardAction.A11Y_COLLAPSE)
                                    .addActionsValue(999)
                                    .addCustomActions("Archive")
                                    .setRange(
                                        io.github.noamcohen48.tap.api.v1.Range
                                            .newBuilder()
                                            .setType(io.github.noamcohen48.tap.api.v1.RangeType.RANGE_INT)
                                            .setMax(100f)
                                            .setCurrent(20f),
                                    ),
                            ).build()
                    }

                    Command.OpCase.PERFORM_ACCESSIBILITY_ACTION, Command.OpCase.SET_PROGRESS, Command.OpCase.CHOOSE_PERMISSION -> {
                        result.setDone(Done.getDefaultInstance()).build()
                    }

                    else -> {
                        null
                    }
                }
            }
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        val card = device.screen.element(res("card"))
                        val snapshot = card.snapshot()
                        assertEquals(listOf(StandardAction.COLLAPSE), snapshot.actions)
                        assertEquals(listOf("Archive"), snapshot.customActions)
                        assertEquals(Range(RangeType.INT, 0f, 100f, 20f), snapshot.range)
                        card.performAction(StandardAction.EXPAND)
                        card.performCustomAction("Archive")
                        card.setProgress(55f)
                        assertFailsWith<IllegalArgumentException> { card.setProgress(Float.NaN) }
                        device.choosePermission(PermissionChoice.ALLOW_FOREGROUND_ONLY, LocationAccuracy.APPROXIMATE)
                        val commands = fakeDevices.executeRequests.map { it.command }
                        val (standard, custom) =
                            commands
                                .filter {
                                    it.hasPerformAccessibilityAction()
                                }.map { it.performAccessibilityAction }
                        assertEquals(io.github.noamcohen48.tap.api.v1.StandardAction.A11Y_EXPAND, standard.standard)
                        assertEquals(res("card").proto, standard.selector)
                        assertEquals("Archive", custom.custom)
                        assertEquals(55f, commands.single { it.hasSetProgress() }.setProgress.value)
                        assertEquals(
                            io.github.noamcohen48.tap.api.v1.LocationAccuracy.LOCATION_APPROXIMATE,
                            commands.single { it.hasChoosePermission() }.choosePermission.accuracy,
                        )
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }
    }

    @Test
    fun `notifications are matched, listed, opened and dismissed through Execute`() {
        runBlocking {
            val message =
                io.github.noamcohen48.tap.api.v1.DeviceNotification
                    .newBuilder()
                    .setPackageName("com.test")
                    .setTitle("New message")
                    .addActions("Reply")
                    .setClearable(true)
                    .setPostedAtMs(1_790_000_000_000)
                    .build()
            fakeDevices.executeResponder = { request ->
                val result = CommandResult.newBuilder()
                when (request.command.opCase) {
                    Command.OpCase.AWAIT_NOTIFICATION -> {
                        result.setNotification(message).build()
                    }

                    Command.OpCase.LIST_NOTIFICATIONS -> {
                        result
                            .setNotifications(
                                io.github.noamcohen48.tap.api.v1.NotificationList
                                    .newBuilder()
                                    .addNotifications(message),
                            ).build()
                    }

                    Command.OpCase.OPEN_NOTIFICATION, Command.OpCase.DISMISS_NOTIFICATION -> {
                        result.setDone(Done.getDefaultInstance()).build()
                    }

                    else -> {
                        null
                    }
                }
            }
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        val expected =
                            Notification(
                                "com.test",
                                "New message",
                                null,
                                listOf("Reply"),
                                true,
                                java.time.Instant.ofEpochMilli(1_790_000_000_000),
                            )
                        assertEquals(expected, device.app("com.test").awaitNotification("New", mode = MatchMode.STARTS_WITH, ignoreCase = true))
                        assertEquals(listOf(expected), device.notifications())
                        device.openNotification(title = "New message", action = "Reply")
                        device.dismissNotification(text = "Sync", packageName = "android")
                        val commands = fakeDevices.executeRequests.map { it.command }
                        val awaited = commands.single { it.hasAwaitNotification() }.awaitNotification.match
                        assertEquals("New", awaited.title)
                        assertEquals(io.github.noamcohen48.tap.api.v1.MatchMode.MATCH_STARTS_WITH, awaited.mode)
                        assertEquals("com.test", awaited.packageName)
                        assertTrue(awaited.ignoreCase)
                        assertFalse(awaited.hasText())
                        val opened = commands.single { it.hasOpenNotification() }.openNotification
                        assertEquals("Reply", opened.action)
                        assertFalse(opened.match.hasPackageName())
                        assertFalse(opened.match.ignoreCase)
                        val dismissed = commands.single { it.hasDismissNotification() }.dismissNotification.match
                        assertEquals("Sync", dismissed.text)
                        assertEquals("android", dismissed.packageName)
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }
    }

    @Test
    fun `awaitNotification timeout carries NO_NOTIFICATION`() {
        val none =
            io.github.noamcohen48.tap.api.v1.Error
                .newBuilder()
                .setCode(ErrorCode.ERR_WAIT_TIMEOUT)
                .setDetail("NO_NOTIFICATION")
        val failure = waitMappingWith({ CommandResult.newBuilder().setError(none).build() }) { it.awaitNotification(title = "New message") }
        assertIs<WaitTimeoutException>(failure)
        assertEquals(WaitReason.NO_NOTIFICATION, failure.reason)
        assertTrue("title \"New message\"" in failure.message.orEmpty(), failure.message)
    }

    @Test
    fun `awaitToast timeout carries NO_TOAST`() {
        val none =
            io.github.noamcohen48.tap.api.v1.Error
                .newBuilder()
                .setCode(ErrorCode.ERR_WAIT_TIMEOUT)
                .setDetail("NO_TOAST")
        val failure = waitMappingWith({ CommandResult.newBuilder().setError(none).build() }) { it.awaitToast("Saved") }
        assertIs<WaitTimeoutException>(failure)
        assertEquals(WaitReason.NO_TOAST, failure.reason)
    }

    @Test
    fun `foreground, background and openLink reach the app service`() {
        runBlocking {
            fakeDevices.executeResponder = { request ->
                if (request.command.hasPressKey()) CommandResult.newBuilder().setDone(Done.getDefaultInstance()).build() else null
            }
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        val app = device.app("com.test")
                        app.background()
                        app.foreground(timeout = 7.seconds)
                        assertEquals("com.test/.Orders", app.openLink("test://orders/42"))
                        assertEquals(null, app.openLink("https://example.com/x", anyApp = true))
                        assertEquals(
                            3,
                            fakeDevices.executeRequests
                                .single { it.command.hasPressKey() }
                                .command.pressKey.keyCode,
                        )
                        val foreground = fakeApps.requests.filterIsInstance<io.github.noamcohen48.tap.api.v1.ForegroundRequest>().single()
                        assertEquals(7_000, foreground.timeoutMs)
                        val links = fakeApps.requests.filterIsInstance<io.github.noamcohen48.tap.api.v1.OpenLinkRequest>()
                        assertEquals(
                            listOf("test://orders/42" to false, "https://example.com/x" to true),
                            links.map { it.uri to it.anyApp },
                        )
                        assertEquals("com.test", links.first().app.packageName)
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }
    }

    @Test
    fun `typeText taps the field, waits for its focus, then types into the focus`() {
        runBlocking {
            fakeDevices.executeResponder = { request ->
                when {
                    request.command.hasTap() || request.command.hasWaitState() || request.command.hasTypeText() -> {
                        CommandResult.newBuilder().setDone(Done.getDefaultInstance()).build()
                    }

                    else -> {
                        null
                    }
                }
            }
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        device.screen.element(res("email")).typeText("abc")
                        val ops =
                            fakeDevices.executeRequests.map { it.command }.filter {
                                it.hasTap() || it.hasSnapshot() || it.hasWaitState() ||
                                    it.hasTypeText()
                            }
                        assertEquals(
                            listOf(Command.OpCase.TAP, Command.OpCase.WAIT_STATE, Command.OpCase.TYPE_TEXT),
                            ops.map { it.opCase },
                        )
                        assertEquals(focused().proto.node, ops[1].waitState.condition)
                        assertEquals("abc", ops.last().typeText.text)

                        fakeDevices.executeRequests.clear()
                        device.screen.element(res("email")).typeText("d", awaitFocus = false)
                        val unwaited = fakeDevices.executeRequests.map { it.command.opCase }.filter { it != Command.OpCase.DEVICE_INFO }
                        assertEquals(listOf(Command.OpCase.TAP, Command.OpCase.TYPE_TEXT), unwaited)
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }
    }

    @Test
    fun `scrollUntil gives up after maxScrolls with WaitTimeoutException`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        val timeout =
                            assertFailsWith<WaitTimeoutException> {
                                device.screen
                                    .element(
                                        res("list"),
                                    ).scrollUntil(text("row 40"), maxScrolls = 2)
                            }
                        assertEquals(2, timeout.polls)
                        val ops = fakeDevices.executeRequests.map { it.command }.filter { it.hasExists() || it.hasScroll() }
                        assertEquals(listOf(true, false, true, false, true), ops.map { it.hasExists() })
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                connection.close()
            }
        }
    }

    private fun waitMapping(
        code: ErrorCode,
        call: suspend (Device) -> Unit,
    ): Throwable =
        waitMappingWith({
            CommandResult
                .newBuilder()
                .setError(
                    io.github.noamcohen48.tap.api.v1.Error
                        .newBuilder()
                        .setCode(code),
                ).build()
        }, call)

    private fun waitMappingWith(
        failure: () -> CommandResult,
        call: suspend (Device) -> Unit,
    ): Throwable =
        runBlocking {
            fakeDevices.executeResponder = { request -> if (request.command.hasDeviceInfo()) null else failure() }
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        assertFailsWith<TapException> { call(device) }
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }

    @Test
    fun `hanging info probe preserves outer cancellation identity`() {
        runBlocking {
            val entered = CompletableDeferred<Unit>()
            val probeChannel = TestChannel()
            var seenAddress: String? = null
            // Deterministic fake for this invocation only: gates `entered` synchronously
            // before parking in the cancellable region, with no socket involved. The large
            // own timeout keeps ownership with the outer 200 ms timeout deterministically.
            val hanging =
                DaemonDiscovery.DiscoveryDeps(
                    channelFactory = { address ->
                        seenAddress = address
                        probeChannel
                    },
                    infoProbe = {
                        if (!entered.isCompleted) entered.complete(Unit)
                        awaitCancellation()
                    },
                    probeTimeoutMs = 10_000L,
                )
            val dir = Files.createTempDirectory("tap-probe")
            Files.writeString(dir.resolve("daemon.json"), "{\"port\":1}")
            // The outer withTimeout owns the probe call directly, so its
            // TimeoutCancellationException is the cancellation identity under test.
            val probing = async { withTimeout(200.milliseconds) { DaemonDiscovery.running(dir, hanging) } }
            withTimeout(10_000) { entered.await() }
            val outer = assertFailsWith<TimeoutCancellationException> { probing.await() }
            assertTrue(
                outer.message!!.contains("200ms") || outer.message!!.contains("Timed out"),
                "outer timeout identity, got: ${outer.message}",
            )
            assertTrue(probing.isCancelled, "hanging probe cancelled, never returned as dead")
            withTimeout(5_000) { probing.join() }
            assertEquals("127.0.0.1:1", seenAddress, "probe dialled the descriptor address")
            assertEquals(1, probeChannel.shutdownNows.get(), "probe channel shut down in NonCancellable")
            assertEquals(1, probeChannel.awaits.get(), "probe channel awaited after shutdownNow")
            // Ordinary probe failure still maps to dead (null), never throws, with cleanup.
            val deadChannel = TestChannel()
            val dead =
                DaemonDiscovery.DiscoveryDeps(
                    channelFactory = { deadChannel },
                    infoProbe = { throw StatusRuntimeException(Status.UNAVAILABLE.withDescription("dead")) },
                )
            val deadDir = Files.createTempDirectory("tap-probe-dead")
            Files.writeString(deadDir.resolve("daemon.json"), "{\"port\":2}")
            assertNull(withTimeout(10_000) { DaemonDiscovery.running(deadDir, dead) }, "probe failure maps to dead")
            assertEquals(1, deadChannel.shutdownNows.get(), "failed probe channel still shut down")
            assertEquals(1, deadChannel.awaits.get(), "failed probe channel awaited after shutdownNow")
            // Own timeout maps to dead (null): a hanging probe with a short injected bound
            // returns null without an outer timeout involved.
            val timeoutChannel = TestChannel()
            val ownTimeout =
                DaemonDiscovery.DiscoveryDeps(
                    channelFactory = { timeoutChannel },
                    infoProbe = { awaitCancellation() },
                    probeTimeoutMs = 200L,
                )
            val timeoutDir = Files.createTempDirectory("tap-probe-timeout")
            Files.writeString(timeoutDir.resolve("daemon.json"), "{\"port\":3}")
            assertNull(withTimeout(10_000) { DaemonDiscovery.running(timeoutDir, ownTimeout) }, "own timeout maps to dead")
            assertEquals(1, timeoutChannel.shutdownNows.get(), "timed-out probe channel still shut down")
            assertEquals(1, timeoutChannel.awaits.get(), "timed-out probe channel awaited after shutdownNow")
        }
    }

    @Test
    fun `discovery preserves known cancellation identity`() {
        runBlocking {
            val entered = CompletableDeferred<Unit>()
            val probeChannel = TestChannel()
            // Deterministic fake for this invocation only: gates `entered` synchronously
            // before parking in the cancellable region, with no socket involved.
            val hanging =
                DaemonDiscovery.DiscoveryDeps(
                    channelFactory = { probeChannel },
                    infoProbe = {
                        if (!entered.isCompleted) entered.complete(Unit)
                        awaitCancellation()
                    },
                    probeTimeoutMs = 10_000L,
                )
            val dir = Files.createTempDirectory("tap-probe-known")
            Files.writeString(dir.resolve("daemon.json"), "{\"port\":1}")
            val known = CancellationException("known-discovery-cancel")
            val probing = async { DaemonDiscovery.running(dir, hanging) }
            withTimeout(10_000) { entered.await() }
            probing.cancel(known)
            val thrown = assertFailsWith<CancellationException> { probing.await() }

            // Coroutine cancellation may wrap the cause; the known instance must still be
            // observable by identity somewhere in the chain (itself or its cause chain).
            fun chainContainsKnown(error: Throwable?): Boolean {
                var current = error
                while (current != null) {
                    if (current === known) return true
                    current = current.cause
                }
                return false
            }
            assertTrue(chainContainsKnown(thrown), "known cancellation preserved in the chain, got: $thrown")
            // Where the machinery propagates without wrapping, assert the identity directly.
            if (thrown === known) {
                assertSame(known, thrown, "known outer cancellation propagates with identity")
            } else {
                var current: Throwable? = thrown
                while (current != null && current !== known) current = current.cause
                assertSame(known, current, "known cancellation preserved as the cause identity")
            }
            withTimeout(5_000) { probing.join() }
            assertEquals(1, probeChannel.shutdownNows.get(), "cancelled probe channel still shut down")
            assertEquals(1, probeChannel.awaits.get(), "cancelled probe channel awaited after shutdownNow")
        }
    }

    @Test
    fun `duplicate device detaches share one DetachDevice including quarantine detail`() {
        runBlocking {
            fakeDevices.quarantineNextClose = "driver would not die"
            fakeDevices.closeRelease = CompletableDeferred()
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    val firstJoined = CompletableDeferred<Unit>()
                    val secondJoined = CompletableDeferred<Unit>()
                    val first =
                        async {
                            firstJoined.complete(Unit)
                            device.detachAndReport()
                        }
                    val second =
                        async {
                            secondJoined.complete(Unit)
                            device.detachAndReport()
                        }
                    withTimeout(5_000) {
                        firstJoined.await()
                        secondJoined.await()
                        fakeDevices.closeEntered.await()
                    }
                    assertEquals(1, fakeDevices.closeCalls.get(), "single-flight session close")
                    fakeDevices.closeRelease.complete(Unit)
                    assertEquals("driver would not die", withTimeout(5_000) { first.await() })
                    assertEquals("driver would not die", withTimeout(5_000) { second.await() })
                    // close() on a quarantined session reports the same detail as a failure.
                    assertFailsWith<TapException> { device.detach() }
                    assertEquals(1, fakeDevices.closeCalls.get())
                }
            } finally {
                fakeDevices.closeRelease.complete(Unit)
                connection.close()
            }
        }
    }

    @Test
    fun `calls after device close fail locally`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    assertEquals(1, connection.liveDeviceCount, "open registers a live handle")
                    device.detach()
                    assertEquals(0, connection.liveDeviceCount, "close unregisters the handle")
                    val executeBefore = fakeDevices.executeCalls.get()
                    assertFailsWith<TapUsageException> { device.info() }
                    assertFailsWith<TapUsageException> { device.screenshot() }
                    assertFailsWith<TapUsageException> { device.driverLog() }
                    assertFailsWith<TapUsageException> {
                        device.awaitUntil("x", timeout = 100.milliseconds) { true }
                    }
                    assertFailsWith<TapUsageException> { device.pressBack() }
                    assertFailsWith<TapUsageException> { device.app("com.test").isRunning() }
                    assertEquals(executeBefore, fakeDevices.executeCalls.get(), "no RPC after close")
                    assertFailsWith<TapUsageException> { device.execute { } }
                    // Many open/close cycles return the live registry to zero.
                    repeat(10) { index ->
                        val cycled = connection.attachDevice("emulator-55${50 + index}")
                        cycled.detach()
                    }
                    assertEquals(0, connection.liveDeviceCount, "registry returns to zero after many cycles")
                }
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun `cancelling execute cancels the grpc call`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                fakeDevices.hangExecute.complete(Unit)
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        val job = async { device.info() }
                        withTimeout(2_000) { fakeDevices.enteredExecute.await() }
                        job.cancelAndJoin()
                        assertTrue(job.isCancelled, "caller cancel cancels the in-flight Execute")
                        withTimeout(2_000) { fakeDevices.cancelledExecute.await() }
                    } finally {
                        // Release the fake server park, then close inside the same scope.
                        fakeDevices.hangExecuteResult.complete(CommandResult.getDefaultInstance())
                        device.detach()
                    }
                }
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun `grpc sibling failure cancels the other in-flight execute`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                fakeDevices.hangExecute.complete(Unit)
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        val failure =
                            assertFailsWith<AssertionError> {
                                kotlinx.coroutines.coroutineScope {
                                    val waiter =
                                        async {
                                            device.info()
                                        }
                                    val boom =
                                        async {
                                            withTimeout(2_000) { fakeDevices.enteredExecute.await() }
                                            throw AssertionError("sibling boom")
                                        }
                                    boom.await()
                                    waiter.await()
                                }
                            }
                        assertEquals("sibling boom", failure.message)
                        // The real gRPC server observed the sibling cancellation, not just a
                        // local awaitCancellation: the in-flight Execute was interrupted.
                        withTimeout(5_000) { fakeDevices.cancelledExecute.await() }
                    } finally {
                        fakeDevices.hangExecuteResult.complete(CommandResult.getDefaultInstance())
                        device.detach()
                    }
                }
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun `sibling failure cancels the other device poll`() {
        runBlocking {
            val connection = client().connect("test")
            // Fresh flag per test (field is reused across tests in this class).
            val flag = CompletableDeferred<Unit>()
            try {
                val started = System.nanoTime()
                val failure =
                    assertFailsWith<AssertionError> {
                        tapScope {
                            // Deterministic structured-concurrency shape: one child parks in a
                            // cancellable wait (the stand-in for an in-flight device wait),
                            // the other fails fast; the scope must cancel the waiter.
                            kotlinx.coroutines.coroutineScope {
                                val waiterStarted = CompletableDeferred<Unit>()
                                val waiter =
                                    async {
                                        waiterStarted.complete(Unit)
                                        try {
                                            awaitCancellation()
                                        } catch (cancelled: CancellationException) {
                                            flag.complete(Unit)
                                            throw cancelled
                                        }
                                    }
                                val boom =
                                    async {
                                        withTimeout(2_000) { waiterStarted.await() }
                                        throw AssertionError("sibling boom")
                                    }
                                boom.await()
                                waiter.await()
                            }
                        }
                    }
                assertEquals("sibling boom", failure.message)
                withTimeout(2_000) { flag.await() }
                val elapsedMs = (System.nanoTime() - started) / 1_000_000
                assertTrue(elapsedMs < 10_000, "cancelled promptly after sibling failure, took ${elapsedMs}ms")
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun `device calls outside scope fail clearly`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                val device = tapScope { connection.attachDevice("emulator-5554") }
                // No TapContext here: direct call must fail, not hang.
                assertFailsWith<TapUsageException> { device.info() }
                // An independently owned scope does not inherit the Tap scope either.
                val detached = CoroutineScope(Dispatchers.Default)
                try {
                    assertFailsWith<TapUsageException> {
                        withTimeout(2_000) { detached.async { device.info() }.await() }
                    }
                } finally {
                    detached.cancel()
                }
                tapScope { device.detach() }
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun `tapScope nesting fails`() {
        runBlocking {
            assertFailsWith<TapUsageException> {
                tapScope {
                    tapScope { }
                }
            }
        }
    }

    @Test
    fun `awaitUntil is delay based and cancellable`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                val device = tapScope { connection.attachDevice("emulator-5554") }
                try {
                    val started = System.nanoTime()
                    val firstPoll = CompletableDeferred<Unit>()
                    var polls = 0
                    val job =
                        CoroutineScope(kotlinx.coroutines.currentCoroutineContext()).async {
                            // Must run inside tapScope to pass the bound check; inherit via child.
                            withContext(TapContext("test")) {
                                device.awaitUntil("never", timeout = 30.seconds, pollInterval = 50.milliseconds) {
                                    polls++
                                    if (!firstPoll.isCompleted) firstPoll.complete(Unit)
                                    false
                                }
                            }
                        }
                    withTimeout(5_000) { firstPoll.await() }
                    job.cancelAndJoin()
                    assertTrue(job.isCancelled)
                    assertTrue(polls >= 1, "poll ran before cancellation")
                    val elapsedMs = (System.nanoTime() - started) / 1_000_000
                    assertTrue(elapsedMs < 5_000, "poll cancelled promptly, took ${elapsedMs}ms")
                    // A close invoked from the same admitted operation fails immediately with
                    // a usage error instead of waiting for itself.
                    tapScope {
                        val recursive =
                            assertFailsWith<TapUsageException> {
                                device.awaitUntil("recursive", timeout = 5.seconds) {
                                    device.detachAndReport()
                                    true
                                }
                            }
                        assertTrue(recursive.message!!.contains("own admitted operation"), "unexpected: ${recursive.message}")
                    }
                } finally {
                    tapScope { device.detach() }
                }
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun `detaching a device from inside another device's operation nested in its own refuses`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                val first = tapScope { connection.attachDevice("emulator-5554") }
                val second = tapScope { connection.attachDevice("emulator-5555") }
                try {
                    // first's operation encloses second's: first stays admitted, so detaching it
                    // fails fast instead of waiting on its own drain.
                    val nested =
                        withTimeout(10_000) {
                            tapScope {
                                assertFailsWith<TapUsageException> {
                                    first.awaitUntil("outer", timeout = 5.seconds) {
                                        second.awaitUntil("inner", timeout = 5.seconds) {
                                            first.detachAndReport()
                                            true
                                        }
                                        true
                                    }
                                }
                            }
                        }
                    assertTrue(nested.message!!.contains("own admitted operation"), "unexpected: ${nested.message}")
                } finally {
                    tapScope {
                        first.detach()
                        second.detach()
                    }
                }
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun `app calls name their target, pass timeouts and stream the apk in chunks`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                val device = tapScope { connection.attachDevice("emulator-5554") }
                try {
                    val app = device.app("com.test")
                    val apk = Files.createTempFile("tap-app-test", ".apk")
                    val bytes = ByteArray(2 * 1024 * 1024 + 17) { it.toByte() }
                    Files.write(apk, bytes)
                    tapScope {
                        assertTrue(app.isRunning())
                        app.install(apk, timeout = 90.seconds)
                        app.grantPermission("android.permission.CAMERA")
                        app.revokePermission("android.permission.CAMERA")
                        assertTrue(app.isPermissionGranted("android.permission.CAMERA"))
                        assertFalse(app.isPermissionGranted("android.permission.RECORD_AUDIO"))
                        app.setLocales(listOf("fr-FR", "en"))
                        assertEquals(listOf("fr-FR", "en"), app.locales())
                        app.launch(".Main", timeout = 7.seconds)
                        app.launch(extras = mapOf("query" to "shoes", "flag" to true, "count" to 3, "id" to 42L, "ratio" to 0.5f))
                        assertEquals(AppProcess(4242, "token"), app.coldLaunch(timeout = 9.seconds, extras = mapOf("id" to 7L)))
                        assertFailsWith<IllegalArgumentException> { app.launch(extras = mapOf("ratio" to 0.5)) }
                        val refused = assertFailsWith<ServerException> { app.grantPermission("android.permission.NOPE") }
                        assertEquals("FAILED_PRECONDITION", refused.status)
                    }
                    assertEquals(listOf(1024 * 1024, 1024 * 1024, 17), fakeApps.installChunks)
                    assertContentEquals(bytes, fakeApps.installed.toByteArray())

                    val requests = fakeApps.requests
                    val header = requests.filterIsInstance<io.github.noamcohen48.tap.api.v1.InstallHeader>().single()
                    assertEquals(bytes.size.toLong(), header.sizeBytes)
                    assertEquals(90_000, header.timeoutMs)
                    val launches = requests.filterIsInstance<io.github.noamcohen48.tap.api.v1.LaunchRequest>()
                    assertEquals(
                        listOf(".Main" to 7_000L, "" to device.timeouts.lifecycle.inWholeMilliseconds),
                        launches.map {
                            it.activity to
                                it.timeoutMs
                        },
                    )
                    assertFalse(launches[1].hasActivity())
                    assertEquals(
                        listOf("query" to "shoes", "flag" to true, "count" to 3, "id" to 42L, "ratio" to 0.5f),
                        launches[1].extrasList.map {
                            it.key to
                                when (it.valueCase) {
                                    io.github.noamcohen48.tap.api.v1.IntentExtra.ValueCase.STRING_VALUE -> it.stringValue
                                    io.github.noamcohen48.tap.api.v1.IntentExtra.ValueCase.BOOL_VALUE -> it.boolValue
                                    io.github.noamcohen48.tap.api.v1.IntentExtra.ValueCase.INT_VALUE -> it.intValue
                                    io.github.noamcohen48.tap.api.v1.IntentExtra.ValueCase.LONG_VALUE -> it.longValue
                                    else -> it.floatValue
                                }
                        },
                    )
                    val cold = requests.filterIsInstance<io.github.noamcohen48.tap.api.v1.ColdLaunchRequest>().single()
                    assertEquals(9_000, cold.timeoutMs)
                    assertEquals(7L, cold.extrasList.single().longValue)
                    val revoke = requests.filterIsInstance<io.github.noamcohen48.tap.api.v1.RevokePermissionRequest>().single()
                    assertEquals("android.permission.CAMERA", revoke.permission)
                    val targets =
                        requests.map { request ->
                            when (request) {
                                is io.github.noamcohen48.tap.api.v1.IsRunningRequest -> request.app
                                is io.github.noamcohen48.tap.api.v1.InstallHeader -> request.app
                                is io.github.noamcohen48.tap.api.v1.GrantPermissionRequest -> request.app
                                is io.github.noamcohen48.tap.api.v1.RevokePermissionRequest -> request.app
                                is io.github.noamcohen48.tap.api.v1.IsPermissionGrantedRequest -> request.app
                                is io.github.noamcohen48.tap.api.v1.SetLocalesRequest -> request.app
                                is io.github.noamcohen48.tap.api.v1.GetLocalesRequest -> request.app
                                is io.github.noamcohen48.tap.api.v1.LaunchRequest -> request.app
                                is io.github.noamcohen48.tap.api.v1.ColdLaunchRequest -> request.app
                                else -> error("unexpected request $request")
                            }
                        }
                    assertEquals(12, targets.size)
                    assertEquals(
                        listOf("fr-FR", "en"),
                        requests.filterIsInstance<io.github.noamcohen48.tap.api.v1.SetLocalesRequest>().single().localesList,
                    )
                    for (target in targets) {
                        assertEquals("com.test", target.packageName)
                        assertEquals(connection.id, target.clientConnectionId)
                        assertEquals(device.attachedDeviceId, target.attachedDeviceId)
                    }
                } finally {
                    tapScope { device.detach() }
                }
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun `microphone injection chunks PCM, converts WAV and keeps the failure reason`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                val device = tapScope { connection.attachDevice("emulator-5554") }
                val wav = Files.createTempFile("tap-sdk-mic", ".wav")
                try {
                    // 0.2 s of 24 kHz mono: 9600 frames once converted to 48 kHz stereo.
                    Files.write(wav, wav(channels = 1, rate = 24_000, samples = ShortArray(4_800) { if (it % 2 == 0) 1000 else -1000 }))
                    tapScope {
                        assertEquals(9_600L, device.injectMicrophone(wav, MicrophonePreset.CAMCORDER))
                        assertEquals(2L, device.injectMicrophone(ByteArray(8)))
                        assertEquals(101L, device.injectMicrophone(kotlinx.coroutines.flow.flowOf(ByteArray(4), ByteArray(400))))
                        assertFailsWith<IllegalArgumentException> { device.injectMicrophone(ByteArray(6)) }
                        assertFailsWith<IllegalArgumentException> { device.injectMicrophone(kotlinx.coroutines.flow.flowOf(ByteArray(6))) }
                        val refused = assertFailsWith<ServerException> { device.injectMicrophone(ByteArray(8), MicrophonePreset.VOICE_COMMUNICATION) }
                        assertEquals(io.github.noamcohen48.tap.sdk.FailureReason.MICROPHONE_INJECTION, refused.reason)
                    }
                    val (preset, chunks) = fakeDevices.microphone.first()
                    assertEquals(io.github.noamcohen48.tap.api.v1.MicrophonePreset.MICROPHONE_PRESET_CAMCORDER, preset)
                    assertEquals(List(10) { 3_840 }, chunks)
                    assertEquals(io.github.noamcohen48.tap.api.v1.MicrophonePreset.MICROPHONE_PRESET_MIC, fakeDevices.microphone[1].first)
                } finally {
                    Files.deleteIfExists(wav)
                    tapScope { device.detach() }
                }
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun `a WAV longer than a minute streams in full from a file, with no length limit or deadline`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                val device = tapScope { connection.attachDevice("emulator-5554") }
                val wav = Files.createTempFile("tap-sdk-mic-long", ".wav")
                try {
                    // 75 s of 16 kHz mono: resampled while it streams.
                    Files.write(wav, wav(channels = 1, rate = 16_000, samples = ShortArray(16_000 * 75) { (it % 200).toShort() }))
                    tapScope { assertEquals(48_000L * 75, device.injectMicrophone(wav)) }
                    val chunks = fakeDevices.microphone.single().second
                    assertEquals(48_000L * 75 * 4, chunks.sumOf { it.toLong() })
                    assertTrue(chunks.all { it <= MicrophonePcm.CHUNK_BYTES })
                    assertEquals(48_000 * 4 * 61, MicrophonePcm.fromWav(wav(channels = 2, rate = 48_000, samples = ShortArray(48_000 * 2 * 61))).size)
                } finally {
                    Files.deleteIfExists(wav)
                    tapScope { device.detach() }
                }
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun `streaming WAV conversion gives exactly what converting the whole file at once gives`() {
        for (rate in listOf(8_000, 11_025, 22_050, 44_100, 48_000, 96_000)) {
            for (channels in 1..2) {
                val frames = 4_800 * 3 + 37 // several read blocks and a ragged end
                val samples = ShortArray(frames * channels) { ((it * 7919) % 65_536 - 32_768).toShort() }
                val expected = wholeFileConversion(channels, rate, samples)
                assertTrue(expected.contentEquals(MicrophonePcm.fromWav(wav(channels, rate, samples))), "rate $rate, $channels channels")
            }
        }
    }

    /** The pre-streaming whole-file algorithm, kept as the reference the streaming reader must match. */
    private fun wholeFileConversion(
        channels: Int,
        rate: Int,
        samples: ShortArray,
    ): ByteArray {
        val frames = samples.size / channels
        val outFrames = maxOf(1, (frames.toLong() * 48_000 / rate).toInt())
        val out = java.nio.ByteBuffer.allocate(outFrames * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val step = rate.toDouble() / 48_000
        fun sample(
            frame: Int,
            channel: Int,
        ) = samples[frame * channels + if (channels == 1) 0 else channel].toInt()
        for (i in 0 until outFrames) {
            val position = i * step
            val j = minOf(position.toInt(), frames - 1)
            val k = minOf(j + 1, frames - 1)
            val t = position - j
            for (c in 0..1) {
                val a = sample(j, c)
                out.putShort((a + (sample(k, c) - a) * t).toInt().toShort())
            }
        }
        return out.array()
    }

    /** Runs [body] with an attached device, then detaches it. */
    private fun onDevice(body: suspend CoroutineScope.(Device) -> Unit) {
        runBlocking {
            val connection = client().connect("test")
            try {
                val device = tapScope { connection.attachDevice("emulator-5554") }
                try {
                    withTimeout(20_000) { tapScope { body(device) } }
                } finally {
                    tapScope { device.detach() }
                }
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun `an open microphone is live before the block, and plays live writes with a pause between them`() =
        onDevice { device ->
            val frames =
                device.microphone(MicrophonePreset.VOICE_RECOGNITION) {
                    assertEquals("clock-1" to 1_000L, clockId to startedMonotonicNs)
                    write(ByteArray(10_000))
                    delay(300) // a gap: the device plays silence, the call stays open
                    write(ByteArray(4))
                    awaitPlayed()
                    framesPlayed
                }
            assertEquals(2_501L, frames)
            assertEquals("quiet", device.microphone { "quiet" }) // apps hear silence without any write
            assertFailsWith<IllegalArgumentException> { device.microphone { write(ByteArray(6)) } }
            val (preset, chunks) = fakeDevices.microphone.first()
            assertEquals(io.github.noamcohen48.tap.api.v1.MicrophonePreset.MICROPHONE_PRESET_VOICE_RECOGNITION, preset)
            assertEquals(listOf(3_840, 3_840, 2_320, 4), chunks)
        }

    @Test
    fun `play runs in the background in calling order and knows when it was heard`() =
        onDevice { device ->
            fakeDevices.microphoneGate = CompletableDeferred()
            var outside: Microphone? = null
            device.microphone {
                outside = this
                val first = play(ByteArray(48_000 * 4)) // a second: more than runs ahead of the device
                val second = play(kotlinx.coroutines.flow.flowOf(ByteArray(400), ByteArray(400)))
                delay(200)
                assertFalse(first.done || second.done)
                assertNull(first.startedMonotonicNs)
                assertTrue(device.supports(Capability.INJECT_MICROPHONE)) // the test goes on meanwhile
                fakeDevices.microphoneGate.complete(Unit)
                second.await()
                assertTrue(first.done)
                assertEquals(48_000L to 200L, first.frames to second.frames)
                assertEquals(1_000L, first.startedMonotonicNs)
                assertTrue(first.finishedMonotonicNs!! <= second.finishedMonotonicNs!!)
                assertEquals(48_200L, framesPlayed)
            }
            assertFailsWith<IllegalStateException> { outside!!.write(ByteArray(4)) }
            assertFailsWith<IllegalStateException> { outside!!.play(ByteArray(4)) }
        }

    @Test
    fun `a playback is done before the one after it`() =
        onDevice { device ->
            device.microphone {
                // Its source takes a while to close: the next one starts and ends meanwhile.
                val first = play(MicrophoneAudio(kotlinx.coroutines.flow.flowOf(ByteArray(4)), { Thread.sleep(500) }))
                play(ByteArray(4)).await()
                assertTrue(first.done)
            }
        }

    @Test
    fun `leaving the block plays out the rest`() =
        onDevice { device ->
            var playback: Playback? = null
            device.microphone { playback = play(ByteArray(48_000 * 4 * 2)) }
            assertTrue(playback!!.done)
            assertEquals(96_000 * 4, fakeDevices.microphone.single().second.sum())
        }

    @Test
    fun `stopping a playback drops the rest of it only`() =
        onDevice { device ->
            fakeDevices.microphoneGate = CompletableDeferred()
            device.microphone {
                val long = play(ByteArray(48_000 * 4 * 60))
                val queued = play(ByteArray(48_000 * 4 * 60))
                val short = play(ByteArray(400))
                delay(200)
                queued.stop()
                long.stop()
                fakeDevices.microphoneGate.complete(Unit)
                short.await()
                long.await()
                queued.await()
                assertTrue(long.frames in 1..MicrophonePcm.LEAD_FRAMES + 960, "${long.frames}")
                assertEquals(0L to 100L, queued.frames to short.frames)
            }
        }

    @Test
    fun `abort stops the audio at once and leaves the block quietly`() =
        onDevice { device ->
            fakeDevices.microphoneGate = CompletableDeferred()
            val result =
                device.microphone {
                    val playback = play(ByteArray(48_000 * 4 * 60))
                    abort()
                    assertTrue("stopped" in assertFailsWith<TapException> { playback.await() }.message.orEmpty())
                    assertFailsWith<TapException> { write(ByteArray(4)) }
                    assertFailsWith<TapException> { awaitPlayed() }
                    "went on"
                }
            assertEquals("went on", result)
            fakeDevices.microphoneCancelled.await()
        }

    @Test
    fun `a failing audio source stops the microphone and is thrown`() =
        onDevice { device ->
            val thrown =
                assertFailsWith<IllegalStateException> {
                    device.microphone {
                        play(kotlinx.coroutines.flow.flow { emit(ByteArray(4)); error("no more speech") })
                        delay(10_000)
                    }
                }
            assertEquals("no more speech", thrown.message)
            val notWav = Files.write(Files.createTempFile("tap-sdk", ".wav"), ByteArray(20))
            assertFailsWith<IllegalArgumentException> { device.microphone { play(notWav) } }
        }

    @Test
    fun `an exception in the block or a cancellation stops the call, and a refusal never runs the block`() =
        onDevice { device ->
            fakeDevices.microphoneGate = CompletableDeferred()
            val thrown =
                assertFailsWith<IllegalStateException> {
                    device.microphone {
                        write(ByteArray(4))
                        error("the test gave up")
                    }
                }
            assertEquals("the test gave up", thrown.message)
            fakeDevices.microphoneCancelled.await()
            fakeDevices.microphoneCancelled = CompletableDeferred()
            assertNull(kotlinx.coroutines.withTimeoutOrNull(300) { device.injectMicrophone(ByteArray(48_000 * 4)) })
            fakeDevices.microphoneCancelled.await()
            val refused =
                assertFailsWith<ServerException> { device.microphone(MicrophonePreset.VOICE_COMMUNICATION) { error("ran although nobody hears it") } }
            assertEquals(io.github.noamcohen48.tap.sdk.FailureReason.MICROPHONE_INJECTION, refused.reason)
        }

    @Test
    fun `a microphone stopped by cancellation, abort or the server never reports another failure`() {
        // The call and the writers end at the same time on other threads: enough rounds to meet every order.
        val audio = ByteArray(48_000 * 4)
        onDevice { device ->
            fakeDevices.microphoneGate = CompletableDeferred()
            repeat(300) { round ->
                val live = CompletableDeferred<Unit>()
                val call =
                    async(Dispatchers.Default) {
                        device.microphone {
                            val playback = play(audio)
                            live.complete(Unit)
                            if (round % 2 == 0) playback.await() else awaitPlayed()
                        }
                    }
                live.await()
                call.cancel()
                val ended = runCatching { call.await() }.exceptionOrNull()
                assertTrue(ended is kotlinx.coroutines.CancellationException, "round $round: $ended")

                val aborted =
                    device.microphone {
                        play(audio)
                        abort()
                        "went on"
                    }
                assertEquals("went on", aborted)
            }
        }
        onDevice { device ->
            fakeDevices.microphoneGate = CompletableDeferred<Unit>().apply { completeExceptionally(Status.UNAVAILABLE.withDescription("helper died").asException()) }
            repeat(300) { round ->
                val failure =
                    runCatching {
                        device.microphone {
                            val playback = play(audio)
                            if (round % 2 == 0) playback.await() else awaitPlayed()
                        }
                    }.exceptionOrNull()
                assertTrue(failure is ServerException && "helper died" in failure.message.orEmpty(), "round $round: $failure")
            }
        }
    }

    @Test
    fun `an open microphone is held back by a device that takes nothing, instead of buffering`() =
        onDevice { device ->
            fakeDevices.microphoneGate = CompletableDeferred()
            val written = java.util.concurrent.atomic.AtomicInteger()
            val call =
                async {
                    device.microphone {
                        repeat(1_000) {
                            write(ByteArray(MicrophonePcm.CHUNK_BYTES))
                            written.incrementAndGet()
                        }
                        awaitPlayed()
                        framesPlayed
                    }
                }
            fakeDevices.microphoneStarted.await()
            delay(500)
            assertEquals(25, written.get()) // half a second
            fakeDevices.microphoneGate.complete(Unit)
            assertEquals(1_000L * MicrophonePcm.CHUNK_BYTES / 4, call.await())
        }

    @Test
    fun `the server plays all of the audio itself, and says how far it is`() =
        onDevice { device ->
            assertEquals(MicrophoneState.IDLE, device.microphoneStatus().state)
            val started = device.startMicrophone(ByteArray(48_000 * 4 * 2), MicrophonePreset.CAMCORDER)
            assertTrue(started.playing)
            assertEquals(MicrophonePreset.CAMCORDER, started.preset)
            assertEquals(2.seconds, started.total)
            assertNull(started.endedMonotonicNs)
            val stopped = device.stopMicrophone()
            assertEquals(MicrophoneState.STOPPED, stopped.state)
            assertEquals(0.5.seconds, stopped.played)
            assertFailsWith<IllegalArgumentException> { device.startMicrophone(ByteArray(6)) }
        }

    @Test
    fun `detach stops an open-ended injection at once instead of waiting for it to drain`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                val device = tapScope { connection.attachDevice("emulator-5554") }
                tapScope {
                    val call =
                        async {
                            runCatching {
                                device.injectMicrophone(
                                    kotlinx.coroutines.flow.flow {
                                        while (true) {
                                            emit(ByteArray(MicrophonePcm.CHUNK_BYTES))
                                            delay(20)
                                        }
                                    },
                                )
                            }
                        }
                    fakeDevices.microphoneStarted.await()
                    delay(100)
                    withTimeout(10_000) { device.detach() }
                    val failure = call.await().exceptionOrNull()
                    assertTrue(failure is TapException && "detached" in failure.message.orEmpty(), "$failure")
                }
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun `listenAudio gives the header, then packets with their losses, alongside an injection`() =
        onDevice { device ->
            val (header, packets, dropped) =
                device.listenAudio(AudioSource.MIC, format = AudioFormat.Opus) {
                    assertEquals(100L, device.injectMicrophone(ByteArray(400)))
                    val heard = packets.take(6).toList()
                    Triple(header, heard, dropped)
                }
            assertEquals(AudioSource.MIC, header.source)
            assertEquals(AudioFormat.Opus, header.format)
            assertEquals(48_000 to 2, header.sampleRate to header.channels)
            assertEquals(listOf(1L, 2L, 3L, 4L, 7L, 8L), packets.map { it.seq })
            assertEquals(2L, packets[4].droppedBefore)
            assertEquals(2L, dropped)
            assertEquals(1_001L, packets[0].receivedEpochMs)
            withTimeout(5_000) { fakeDevices.listenEnded.await() } // leaving the block ended the call
            val request = fakeDevices.listens.single()
            assertFalse(request.hasPcm())
            assertEquals(0L, request.maxDurationMs)
        }

    @Test
    fun `hear returns PCM with its level, silence for what was lost, and a WAV`() =
        onDevice { device ->
            val heard = device.hear(duration = 500.milliseconds, format = AudioFormat.Pcm(16_000, 1))
            val request = fakeDevices.listens.single()
            assertEquals(io.github.noamcohen48.tap.api.v1.AudioSource.AUDIO_SOURCE_AUTO, request.source)
            assertEquals(500L, request.maxDurationMs)
            assertEquals(16_000 to 1, request.pcm.sampleRate to request.pcm.channels)
            assertEquals(AudioSource.PLAYBACK, heard.source) // what auto chose
            assertEquals(160.milliseconds, heard.duration) // six packets and two lost ones
            assertEquals(2L, heard.dropped)
            assertEquals(5_001L, heard.startedMonotonicNs)
            assertEquals(-6.0, heard.peakDbfs, 0.1)
            assertTrue(heard.rmsDbfs in -8.0..-6.0, "${heard.rmsDbfs}")
            assertFalse(heard.isSilent())
            assertTrue(heard.isSilent(-3.0))
            val gap = heard.pcm.copyOfRange(4 * 640, 6 * 640)
            assertTrue(gap.all { it == 0.toByte() })
            assertEquals(44 + heard.pcm.size, heard.bytes.size)
            val folder = Files.createTempDirectory("tap-heard")
            val saved = heard.save(folder.resolve("new/heard.wav"))
            assertEquals(heard.duration.inWholeMilliseconds * 48 * 4, MicrophonePcm.fromWav(Files.readAllBytes(saved)).size.toLong())
            assertTrue(HeardAudio(ByteArray(0), 48_000, 2, AudioSource.MIC, "", 0, 0).isSilent())
        }

    @Test
    fun `a listener hears for a while, then saves the rest, and refuses the wrong file type`() =
        onDevice { device ->
            val folder = Files.createTempDirectory("tap-listen")
            val saved =
                device.listenAudio(AudioSource.OUTPUT) {
                    assertFailsWith<IllegalArgumentException> { save(folder.resolve("x.opus")) }
                    assertFailsWith<IllegalArgumentException> { hear((-1).seconds) }
                    assertEquals(6, packets.take(6).toList().size)
                    assertTrue(hear(100.milliseconds).pcm.isEmpty()) // nothing more: ends on time
                    save(folder.resolve("rest.wav"), 100.milliseconds)
                }
            assertEquals(44L, Files.size(saved))
            val whole = folder.resolve("a/whole.wav")
            device.listenAudio(duration = 1.seconds) { save(whole) }
            assertEquals(44L + 8 * 3_840, Files.size(whole))
            assertEquals(8 * 3_840, MicrophonePcm.fromWav(Files.readAllBytes(whole)).size)
            device.listenAudio(format = AudioFormat.Opus) {
                assertFailsWith<IllegalStateException> { hear(1.seconds) }
                save(folder.resolve("heard.opus"), 100.milliseconds)
            }
            assertEquals("OggS", String(Files.readAllBytes(folder.resolve("heard.opus")), 0, 4))
            assertFailsWith<IllegalArgumentException> { AudioFormat.Pcm(44_100) }
        }

    @Test
    fun `detach stops a listener with a TapException`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                val device = tapScope { connection.attachDevice("emulator-5554") }
                tapScope {
                    val listening = async { runCatching { device.listenAudio { packets.collect { } } } }
                    while (fakeDevices.listens.isEmpty()) delay(10)
                    withTimeout(10_000) { device.detach() }
                    val failure = withTimeout(5_000) { listening.await() }.exceptionOrNull()
                    assertTrue(failure is TapException && "detached" in failure.message.orEmpty(), "$failure")
                }
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun `OggOpusWriter writes RFC 7845 pages with valid checksums and fills gaps`() {
        val out = java.io.ByteArrayOutputStream()
        val header = AudioStreamHeader("stream-1", "clock", AudioSource.OUTPUT, "OpusHead".toByteArray() + ByteArray(11), 48_000, 2)
        OggOpusWriter(out, header).use { ogg ->
            for ((seq, pts) in listOf(1L to 0L, 2L to 20_000L, 3L to 100_000L)) {
                ogg.write(AudioStreamPacket(seq, pts, byteArrayOf(0xFC.toByte(), seq.toByte()), 20_000, 0, 0, 0))
            }
            assertEquals(6L, ogg.packets)
        }
        val bytes = out.toByteArray()
        val pages = mutableListOf<Triple<Int, Long, ByteArray>>()
        var offset = 0
        while (offset < bytes.size) {
            val buffer = java.nio.ByteBuffer.wrap(bytes, offset, bytes.size - offset).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            assertEquals("OggS", String(bytes, offset, 4))
            val flags = bytes[offset + 5].toInt()
            val granule = buffer.getLong(offset + 6)
            val count = bytes[offset + 26].toInt() and 0xff
            val size = 27 + count + (0 until count).sumOf { bytes[offset + 27 + it].toInt() and 0xff }
            val page = bytes.copyOfRange(offset, offset + size)
            val crc = java.nio.ByteBuffer.wrap(page, 22, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
            java.nio.ByteBuffer.wrap(page).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(22, 0)
            assertEquals(oggCrc(page), crc)
            pages += Triple(flags, granule, page.copyOfRange(27 + count, size))
            offset += size
        }
        assertEquals(2, pages[0].first)
        assertTrue(String(pages[1].third).startsWith("OpusTags"))
        val audio = pages.drop(2)
        assertEquals(listOf(2, 2, 1, 1, 1, 2), audio.map { it.third.size })
        assertEquals((1..6).map { 960L * it }, audio.map { it.second })
        assertEquals(4, audio.last().first)
        assertFailsWith<IllegalArgumentException> { OggOpusWriter(java.io.ByteArrayOutputStream(), AudioStreamHeader("s", "c", AudioSource.MIC, ByteArray(3), 48_000, 2)) }
    }

    /** CRC-32 of Ogg pages (polynomial 0x04C11DB7, no reflection), written out independently of the SDK. */
    private fun oggCrc(data: ByteArray): Int {
        var crc = 0L
        for (byte in data) {
            crc = crc xor ((byte.toLong() and 0xff) shl 24)
            repeat(8) { crc = if (crc and 0x80000000L != 0L) ((crc shl 1) xor 0x04C11DB7L) and 0xffffffffL else (crc shl 1) and 0xffffffffL }
        }
        return crc.toInt()
    }

    @Test
    fun `a mono WAV is duplicated to both channels and resampled to 48 kHz`() {
        val pcm = MicrophonePcm.fromWav(wav(channels = 1, rate = 48_000, samples = shortArrayOf(1000, -2000)))
        val samples = java.nio.ByteBuffer.wrap(pcm).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        assertEquals(listOf<Short>(1000, 1000, -2000, -2000), List(samples.remaining()) { samples.get(it) })
        assertEquals(8, MicrophonePcm.fromWav(wav(channels = 2, rate = 96_000, samples = ShortArray(8))).size)
        assertFailsWith<IllegalArgumentException> { MicrophonePcm.fromWav(ByteArray(44)) }
    }

    @Test
    fun `a piped WAV size means to the end, and bad sizes or formats are refused, never looped on`() {
        fun withDataSize(
            bytes: ByteArray,
            size: Int,
        ) = bytes.copyOf().also { java.nio.ByteBuffer.wrap(it).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(40, size) }
        val stereo = wav(channels = 2, rate = 48_000, samples = ShortArray(8))
        assertEquals(16, MicrophonePcm.fromWav(withDataSize(stereo, -1)).size) // 0xFFFFFFFF: written to a pipe
        assertEquals(16, MicrophonePcm.fromWav(withDataSize(stereo, -8)).size) // 0xFFFFFFF8 once looped forever
        val unknownChunkFirst =
            stereo.copyOfRange(0, 12) + "LIST".toByteArray() + byteArrayOf(-8, -1, -1, 127) + stereo.copyOfRange(12, stereo.size)
        assertFailsWith<IllegalArgumentException> { MicrophonePcm.fromWav(unknownChunkFirst) } // ends the scan before fmt
        val shortFmt = stereo.copyOf().also { java.nio.ByteBuffer.wrap(it).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(16, 12) }
        assertFailsWith<IllegalArgumentException> { MicrophonePcm.fromWav(shortFmt) }
        val eightBit = stereo.copyOf().also { java.nio.ByteBuffer.wrap(it).order(java.nio.ByteOrder.LITTLE_ENDIAN).putShort(34, 8) }
        assertFailsWith<IllegalArgumentException> { MicrophonePcm.fromWav(eightBit) }
    }

    private fun wav(
        channels: Int,
        rate: Int,
        samples: ShortArray,
        extensible: Boolean = false,
    ): ByteArray {
        val data = samples.size * 2
        val formatSize = if (extensible) 40 else 16
        return java.nio.ByteBuffer
            .allocate(28 + formatSize + data)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .apply {
                put("RIFF".toByteArray()).putInt(20 + formatSize + data).put("WAVE".toByteArray())
                put("fmt ".toByteArray()).putInt(formatSize).putShort(if (extensible) 0xfffe.toShort() else 1)
                putShort(channels.toShort()).putInt(rate)
                putInt(rate * channels * 2).putShort((channels * 2).toShort()).putShort(16)
                if (extensible) {
                    putShort(22).putShort(16).putInt(3)
                    putLong(0x0010000000000001).putLong(0x719b3800aa000080)
                }
                put("data".toByteArray()).putInt(data)
                samples.forEach { putShort(it) }
            }.array()
    }

    @Test
    fun `an extensible WAV has to identify the PCM subformat`() {
        val extensible = wav(channels = 2, rate = 48_000, samples = ShortArray(8), extensible = true)
        assertEquals(16, MicrophonePcm.fromWav(extensible).size)
        extensible[59] = 0 // Same leading format tag, different GUID.
        assertFailsWith<IllegalArgumentException> { MicrophonePcm.fromWav(extensible) }
    }

    @Test
    fun `files stream in chunks both ways, name the attached device and keep the failure reason`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                val device = tapScope { connection.attachDevice("emulator-5554") }
                val local = Files.createTempFile("tap-sdk-push", ".bin")
                val pulled = Files.createTempFile("tap-sdk-pull", ".bin")
                try {
                    // Over one chunk, so the upload is split.
                    val big = ByteArray((1 shl 20) + 3) { it.toByte() }
                    Files.write(local, big)
                    tapScope {
                        device.pushFile("/data/local/tmp/a.txt", "hello".toByteArray())
                        device.pushFile("/data/local/tmp/big.bin", local)
                        assertEquals("hello", device.pullFile("/data/local/tmp/a.txt").decodeToString())
                        device.pullFile("/data/local/tmp/big.bin", pulled)
                        assertTrue(big.contentEquals(Files.readAllBytes(pulled)))
                        val taken = assertFailsWith<ServerException> { device.pushFile("/data/local/tmp/a.txt", ByteArray(1)) }
                        assertEquals(io.github.noamcohen48.tap.sdk.FailureReason.DEVICE_FILE, taken.reason)
                        assertEquals("/sdcard/Pictures/Tap/cat.png", device.addMedia("cat.png", byteArrayOf(1, 2)))
                        assertEquals("/sdcard/Pictures/Tap/${local.fileName}", device.addMedia(local))
                    }
                    assertEquals(listOf(1 shl 20, 3), fakeDevices.fileChunks.drop(1).take(2))
                    for (header in fakeDevices.fileHeaders) {
                        val ids =
                            when (header) {
                                is io.github.noamcohen48.tap.api.v1.PushFileHeader -> header.clientConnectionId to header.attachedDeviceId
                                is io.github.noamcohen48.tap.api.v1.PullFileRequest -> header.clientConnectionId to header.attachedDeviceId
                                is io.github.noamcohen48.tap.api.v1.AddMediaHeader -> header.clientConnectionId to header.attachedDeviceId
                                else -> error("unexpected request $header")
                            }
                        assertEquals(connection.id to device.attachedDeviceId, ids)
                    }
                    val sizes =
                        fakeDevices.fileHeaders.filterIsInstance<io.github.noamcohen48.tap.api.v1.PushFileHeader>().map {
                            it.sizeBytes
                        }
                    assertEquals(listOf(5L, big.size.toLong(), 1L), sizes)
                } finally {
                    Files.deleteIfExists(local)
                    Files.deleteIfExists(pulled)
                    tapScope { device.detach() }
                }
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun `device conditions name the attached device and keep the failure reason`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                val device = tapScope { connection.attachDevice("emulator-5554") }
                try {
                    tapScope {
                        device.setAnimations(false)
                        device.setFontScale(1.3f)
                        device.setDensity(320)
                        device.setDensity(null)
                        val old = assertFailsWith<ServerException> { device.setDarkMode(true) }
                        assertEquals("FAILED_PRECONDITION", old.status)
                        assertEquals(io.github.noamcohen48.tap.sdk.FailureReason.UNSUPPORTED_API, old.reason)
                        val stuck = assertFailsWith<ServerException> { device.setDensity(999) }
                        assertEquals(io.github.noamcohen48.tap.sdk.FailureReason.DEVICE_SETTING, stuck.reason)
                        device.setNetwork(airplaneMode = true, mobileData = false)
                        assertFailsWith<IllegalArgumentException> { device.setNetwork() }
                        device.setSystemLocales("fr-FR", "en")
                        assertFailsWith<IllegalArgumentException> { device.setSystemLocales(emptyList()) }
                        device.setLocation(48.8584, 2.2945, accuracyM = 3.5f)
                        assertFailsWith<IllegalArgumentException> { device.setLocation(91.0, 0.0) }
                        assertFailsWith<IllegalArgumentException> { device.setLocation(0.0, 0.0, accuracyM = 0f) }
                        device.setStayAwake(true)
                        device.setAccessibilityDisplay(highContrastText = true, boldText = false)
                        assertFailsWith<IllegalArgumentException> { device.setAccessibilityDisplay() }
                        device.setShowImeWithHardKeyboard(true)
                        assertEquals(ForegroundActivity("io.example", "io.example.MainActivity"), device.foregroundActivity())
                        fakeDevices.foreground = null
                        assertEquals(null, device.foregroundActivity())
                    }
                    val sent = fakeDevices.conditions
                    assertFalse((sent[0] as io.github.noamcohen48.tap.api.v1.SetAnimationsRequest).enabled)
                    assertEquals(1.3f, (sent[1] as io.github.noamcohen48.tap.api.v1.SetFontScaleRequest).scale)
                    assertEquals(320, (sent[2] as io.github.noamcohen48.tap.api.v1.SetDensityRequest).dpi)
                    assertFalse((sent[3] as io.github.noamcohen48.tap.api.v1.SetDensityRequest).hasDpi())
                    assertTrue((sent[4] as io.github.noamcohen48.tap.api.v1.SetDarkModeRequest).enabled)
                    val network = sent[6] as io.github.noamcohen48.tap.api.v1.SetNetworkRequest
                    assertTrue(network.airplaneMode && network.hasMobileData() && !network.mobileData && !network.hasWifi())
                    assertEquals(listOf("fr-FR", "en"), (sent[7] as io.github.noamcohen48.tap.api.v1.SetSystemLocalesRequest).localesList)
                    val location = sent[8] as io.github.noamcohen48.tap.api.v1.SetLocationRequest
                    assertTrue(location.latitude == 48.8584 && location.accuracyM == 3.5f && !location.hasAltitudeM())
                    assertTrue((sent[9] as io.github.noamcohen48.tap.api.v1.SetStayAwakeRequest).enabled)
                    assertTrue((sent.last() as io.github.noamcohen48.tap.api.v1.SetShowImeWithHardKeyboardRequest).enabled)
                    val display = sent[10] as io.github.noamcohen48.tap.api.v1.SetAccessibilityDisplayRequest
                    assertTrue(display.highContrastText && display.hasBoldText() && !display.boldText && !display.hasColorInversion())
                    for (request in sent) {
                        val ids =
                            when (request) {
                                is io.github.noamcohen48.tap.api.v1.SetAnimationsRequest -> {
                                    request.clientConnectionId to
                                        request.attachedDeviceId
                                }

                                is io.github.noamcohen48.tap.api.v1.SetFontScaleRequest -> {
                                    request.clientConnectionId to
                                        request.attachedDeviceId
                                }

                                is io.github.noamcohen48.tap.api.v1.SetDensityRequest -> {
                                    request.clientConnectionId to
                                        request.attachedDeviceId
                                }

                                is io.github.noamcohen48.tap.api.v1.SetDarkModeRequest -> {
                                    request.clientConnectionId to
                                        request.attachedDeviceId
                                }

                                is io.github.noamcohen48.tap.api.v1.SetNetworkRequest -> {
                                    request.clientConnectionId to
                                        request.attachedDeviceId
                                }

                                is io.github.noamcohen48.tap.api.v1.SetSystemLocalesRequest -> {
                                    request.clientConnectionId to
                                        request.attachedDeviceId
                                }

                                is io.github.noamcohen48.tap.api.v1.SetLocationRequest -> {
                                    request.clientConnectionId to
                                        request.attachedDeviceId
                                }

                                is io.github.noamcohen48.tap.api.v1.SetStayAwakeRequest -> {
                                    request.clientConnectionId to
                                        request.attachedDeviceId
                                }

                                is io.github.noamcohen48.tap.api.v1.SetShowImeWithHardKeyboardRequest -> {
                                    request.clientConnectionId to
                                        request.attachedDeviceId
                                }

                                is io.github.noamcohen48.tap.api.v1.SetAccessibilityDisplayRequest -> {
                                    request.clientConnectionId to
                                        request.attachedDeviceId
                                }

                                else -> {
                                    error("unexpected request $request")
                                }
                            }
                        assertEquals(connection.id to device.attachedDeviceId, ids)
                    }
                } finally {
                    tapScope { device.detach() }
                }
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun `quarantined close reports detail`() {
        runBlocking {
            fakeDevices.quarantineNextClose = "driver would not die"
            val connection = client().connect("test")
            try {
                val device = tapScope { connection.attachDevice("emulator-5554") }
                val detail = tapScope { device.detachAndReport() }
                assertEquals("driver would not die", detail)
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun `session close deadline mapping is preserved`() {
        runBlocking {
            fakeDevices.closeError =
                daemonFailure(Status.DEADLINE_EXCEEDED, FailureReason.FAILURE_REASON_HOST_WAIT_TIMEOUT, "Timed out waiting for close")
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    assertFailsWith<WaitTimeoutException> { device.detachAndReport() }
                    assertEquals(1, fakeDevices.closeCalls.get())
                }
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun `tap client close forces termination with a second bounded await`() {
        runBlocking {
            val probe = TestChannel(firstAwaitResult = false, secondAwaitResult = true)
            val probeClient = TapClient("test", probe)
            withTimeout(10_000) { probeClient.close() }
            assertEquals(1, probe.shutdowns.get(), "shutdown called once")
            assertEquals(1, probe.shutdownNows.get(), "forced shutdownNow after the first await timed out")
            assertEquals(2, probe.awaits.get(), "second bounded await after shutdownNow")
        }
    }

    @Test
    fun `tap client close completes even when the caller is cancelled`() {
        runBlocking {
            val probe = TestChannel(firstAwaitResult = true)
            val probeClient = TapClient("test", probe)
            // Slow the first await so there is a window to cancel the caller; the NonCancellable
            // close must still finish the shutdown sequence.
            probe.blockFirstAwaitMs = 300
            val job = async { probeClient.close() }
            withTimeout(5_000) {
                while (probe.awaits.get() < 1) delay(10)
            }
            job.cancel()
            withTimeout(10_000) { job.join() }
            assertTrue(job.isCompleted)
            assertEquals(1, probe.shutdowns.get())
        }
    }

    @Test
    fun `daemon process cancellation destroys a long-lived executable promptly`() {
        runBlocking {
            val fake = FakeProcess("started 127.0.0.1:9999\n", alive = true)
            val starterEntered = CompletableDeferred<Unit>()
            val starter: (List<String>) -> Process = {
                starterEntered.complete(Unit)
                fake
            }
            run {
                val started = System.nanoTime()
                val job = async(Dispatchers.IO) { TapDaemonProcess.start(binary = "fake", timeout = 30.seconds, starter = starter) }
                // Handshake: the executable really started before cancellation is requested.
                withTimeout(5_000) { starterEntered.await() }
                job.cancelAndJoin()
                assertTrue(job.isCancelled, "cancelling start cancels the process wait promptly")
                val elapsedMs = (System.nanoTime() - started) / 1_000_000
                assertTrue(elapsedMs < 5_000, "prompt cancellation, took ${elapsedMs}ms")
                assertTrue(fake.destroyed.get(), "long-lived process destroyed on cancellation")
                // Outer timeout identity: an outer withTimeout is preserved as cancellation,
                // never reported as the executable's own bounded-wait timeout.
                val fake2 = FakeProcess("", alive = true)
                val starter2Entered = CompletableDeferred<Unit>()
                val starter2: (List<String>) -> Process = {
                    starter2Entered.complete(Unit)
                    fake2
                }
                val outer =
                    assertFailsWith<TimeoutCancellationException> {
                        withTimeout(200.milliseconds) {
                            TapDaemonProcess.start(binary = "fake", timeout = 30.seconds, starter = starter2)
                        }
                    }
                assertTrue(fake2.destroyed.get(), "outer-timed-out process destroyed and reaped")
            }
        }
    }

    @Test
    fun `daemon process death returns parsed output`() {
        runBlocking {
            val result =
                withTimeout(10_000) {
                    TapDaemonProcess.start(binary = "fake", timeout = 5.seconds) { FakeProcess("started 127.0.0.1:1234\n", alive = false) }
                }
            assertEquals("127.0.0.1:1234", result.address)
            assertTrue(result.started)
        }
    }

    @Test
    fun `daemon process timeout destroys and reports boundedly`() {
        runBlocking {
            val fake = FakeProcess("", alive = true)
            val failure =
                assertFailsWith<TapException> {
                    withTimeout(10_000) {
                        TapDaemonProcess.start(binary = "fake", timeout = 200.milliseconds) { fake }
                    }
                }
            assertTrue(failure.message!!.contains("did not finish"), "unexpected: ${failure.message}")
            assertTrue(fake.destroyed.get(), "timed-out process destroyed and reaped")
        }
    }

    // --- Fakes ----------------------------------------------------------------------------------

    private fun death(
        sequence: Long,
        packageName: String = "com.example.shop",
        watched: Boolean = true,
        handled: Boolean = false,
    ): io.github.noamcohen48.tap.api.v1.AppDeath =
        io.github.noamcohen48.tap.api.v1.AppDeath
            .newBuilder()
            .setSequence(sequence)
            .setKind(io.github.noamcohen48.tap.api.v1.AppDeath.Kind.KIND_CRASH)
            .setPackageName(packageName)
            .setProcessName(packageName)
            .setPid(23554)
            .setAtEpochMs(1_790_000_014_107)
            .setExceptionClass("java.lang.IllegalStateException")
            .setMessage("Out of stock")
            .setStackTrace("FATAL EXCEPTION: main\n\tat com.example.shop.Cart.pay(Cart.kt:41)")
            .setWatched(watched)
            .setHandled(handled)
            .build()

    private fun crashedResult(death: io.github.noamcohen48.tap.api.v1.AppDeath): CommandResult =
        CommandResult
            .newBuilder()
            .setError(
                io.github.noamcohen48.tap.api.v1.Error
                    .newBuilder()
                    .setCode(ErrorCode.ERR_AUT_CRASHED)
                    .setDetail("WAIT_TIMEOUT")
                    .setMessage("com.example.shop crashed (pid 23554): java.lang.IllegalStateException: Out of stock")
                    .setAppDeath(death),
            ).build()

    @Test
    fun `app deaths are listed and mapped, and an app's are its own`(): Unit =
        runBlocking {
            val connection = client().connect("deaths")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    fakeDevices.deaths += death(1)
                    fakeDevices.deaths += death(2, packageName = "com.google.android.gms", watched = false)
                    val listed = device.appDeaths()
                    assertEquals(listOf(1L, 2L), listed.map { it.sequence })
                    val first = listed.first()
                    assertEquals(AppDeath.Kind.CRASH, first.kind)
                    assertEquals(java.time.Instant.ofEpochMilli(1_790_000_014_107), first.at)
                    assertEquals("com.example.shop crashed (pid 23554): java.lang.IllegalStateException: Out of stock", first.summary)
                    assertEquals("emulator-5554", first.serial)
                    assertEquals(listOf(2L), device.appDeaths(after = 1).map { it.sequence })
                    assertEquals(listOf("com.example.shop"), device.app("com.example.shop").deaths().map { it.packageName })
                    assertEquals("com.example.shop", fakeDevices.deathRequests.last().packageName)
                    device.detach()
                }
            } finally {
                connection.close()
            }
        }

    @Test
    fun `an app that is not installed is its own exception`(): Unit =
        runBlocking {
            val connection = client().connect("missing")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    fakeDevices.executeResponder = {
                        CommandResult
                            .newBuilder()
                            .setError(
                                io.github.noamcohen48.tap.api.v1.Error
                                    .newBuilder()
                                    .setCode(ErrorCode.ERR_AUT_NOT_INSTALLED)
                                    .setDetail("NOT_FOUND")
                                    .setPackageName("com.example.shop"),
                            ).build()
                    }
                    val app = device.app("com.example.shop")
                    val tapped = assertFailsWith<AppNotInstalledException> { app.element(text("Pay")).tap() }
                    assertEquals("com.example.shop", tapped.packageName)
                    assertEquals("NOT_FOUND", tapped.detail)
                    assertFailsWith<AppNotInstalledException> { app.await(text("Pay")).visible() }
                    assertFailsWith<AppNotInstalledException> { app.awaitVisible() }
                    fakeDevices.executeResponder = null
                    device.detach()
                }
            } finally {
                connection.close()
            }
        }

    @Test
    fun `a failure carries the death that replaced its code`(): Unit =
        runBlocking {
            val connection = client().connect("deaths")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    fakeDevices.executeResponder = { crashedResult(death(1, handled = true)) }
                    val failure = assertFailsWith<CommandException> { device.screen.element(text("Pay")).tap() }
                    assertEquals(ErrorCode.ERR_AUT_CRASHED.toModel(), failure.code)
                    assertEquals(1L, failure.appDeath?.sequence)
                    assertEquals("Out of stock", failure.appDeath?.message)
                    assertEquals("emulator-5554", failure.appDeath?.serial)
                    fakeDevices.executeResponder = null
                    device.detach()
                }
            } finally {
                connection.close()
            }
        }

    @Test
    fun `guard passes values through, and throws for a death during the block however it was learned`(): Unit =
        runBlocking {
            val connection = client().connect("deaths")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    assertEquals(42, device.guard { 42 })

                    // A death that failed no command: thrown when the block ends.
                    val silent = assertFailsWith<AppDiedException> { device.guard { fakeDevices.deaths += death(1) } }
                    assertEquals(listOf(1L), silent.deaths.map { it.sequence })
                    assertTrue("Cart.kt:41" in silent.message!!, silent.message)
                    assertTrue(silent.message!!.startsWith("[emulator-5554] com.example.shop crashed"), silent.message)
                    // Taken on the server: neither a later block nor the end-of-test check sees it again.
                    assertEquals(listOf(1L), fakeDevices.acknowledged)
                    assertEquals(Unit, device.guard { })

                    // A command that failed because of it: that failure is the cause.
                    fakeDevices.executeResponder = { crashedResult(death(2, handled = true).also { fakeDevices.deaths += it }) }
                    val carried = assertFailsWith<AppDiedException> { device.guard { device.screen.element(text("Pay")).tap() } }
                    assertEquals(2L, carried.death.sequence)
                    assertIs<CommandException>(carried.cause)
                    fakeDevices.executeResponder = null

                    // The block's own failure, with a death: the death wins, the failure is suppressed.
                    val own =
                        assertFailsWith<AppDiedException> {
                            device.guard {
                                fakeDevices.deaths += death(3)
                                error("Order placed was not shown")
                            }
                        }
                    assertEquals("Order placed was not shown", own.suppressed.single().message)

                    // An unwatched app, and a death a client already has, change nothing.
                    device.guard {
                        fakeDevices.deaths += death(4, packageName = "com.google.android.gms", watched = false)
                        fakeDevices.deaths += death(5, handled = true)
                    }
                    // App.guard sees only its own app.
                    assertEquals(7, device.app("com.example.other").guard { fakeDevices.deaths += death(6); 7 })
                    device.detach()
                }
            } finally {
                connection.close()
            }
        }

    @Test
    fun `allowDeaths takes the deaths and expectDeath requires one and takes only it`(): Unit =
        runBlocking {
            val connection = client().connect("deaths")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    val app = device.app("com.example.shop")
                    assertEquals("done", app.allowDeaths { fakeDevices.deaths += death(1); "done" })
                    assertEquals(listOf(1L), fakeDevices.acknowledged)
                    // Exceptions come through as they are, and the deaths are still taken.
                    fakeDevices.executeResponder = { crashedResult(death(2, handled = true).also { fakeDevices.deaths += it }) }
                    assertFailsWith<CommandException> { app.allowDeaths { app.element(desc("crash")).tap() } }

                    // The command that met the death does not fail the block.
                    fakeDevices.executeResponder = { crashedResult(death(3, handled = true).also { fakeDevices.deaths += it }) }
                    assertEquals(3L, app.expectDeath { app.element(desc("crash")).tap() }.sequence)
                    // A carried death of another kind than expected is a failure.
                    assertFailsWith<CommandException> { app.expectDeath(kind = AppDeath.Kind.ANR) { app.element(desc("crash")).tap() } }
                    fakeDevices.executeResponder = null

                    // A death logged a little after the block still counts; only it is taken.
                    val later = launch { delay(300); fakeDevices.deaths += death(5); fakeDevices.deaths += death(6) }
                    assertEquals(5L, app.expectDeath(timeout = 5.seconds) { }.sequence)
                    later.join()
                    assertEquals(listOf(6L), device.takeUnhandledDeaths(4).map { it.sequence }, "a second crash still fails the test")
                    assertTrue(fakeDevices.deathRequests.any { it.settleMs == 300L }, "checks ask the server to settle")

                    // awaitAppDeaths waits for the next death of the app, past another app's, and changes nothing.
                    val mark = device.deathSequence()
                    val dying = launch {
                        delay(200); fakeDevices.deaths += death(7, packageName = "com.google.android.gms", watched = false)
                        delay(200); fakeDevices.deaths += death(8)
                    }
                    assertEquals(listOf(8L), device.awaitAppDeaths(mark, 5.seconds, "com.example.shop").map { it.sequence })
                    dying.join()
                    assertEquals(emptyList(), device.awaitAppDeaths(8, 300.milliseconds))
                    assertTrue(fakeDevices.deathRequests.any { it.waitMs > 0 })
                    assertFalse(8L in fakeDevices.acknowledged)

                    val none = assertFailsWith<AssertionError> { app.expectDeath(timeout = 300.milliseconds) { } }
                    assertTrue("com.example.shop" in none.message!!, none.message)
                    assertFailsWith<IllegalStateException> { app.expectDeath { error("not a death") } }
                    device.detach()
                }
            } finally {
                connection.close()
            }
        }

    @Test
    fun `a block ignores a death of another device or from before it`(): Unit =
        runBlocking {
            val connection = client().connect("deaths")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    val other = connection.attachDevice("emulator-5556")
                    val app = device.app("com.example.shop")
                    fakeDevices.executeResponder = { crashedResult(death(1, handled = true)) }
                    val elsewhere = other.app("com.example.shop").element(desc("crash"))
                    assertFailsWith<CommandException> { app.expectDeath { elsewhere.tap() } }
                    assertFailsWith<CommandException> { app.guard { elsewhere.tap() } }
                    // Logged before the block, so the block did not cause it.
                    fakeDevices.deaths += death(1, handled = true)
                    assertFailsWith<CommandException> { app.expectDeath { app.element(desc("crash")).tap() } }
                    assertFailsWith<CommandException> { app.guard { app.element(desc("crash")).tap() } }
                    other.detach()
                    device.detach()
                }
            } finally {
                connection.close()
            }
        }

    private class FakeConnections : ClientConnectionServiceGrpcKt.ClientConnectionServiceCoroutineImplBase() {
        enum class ObserveMode {
            HELLO_THEN_PARK,
            EMPTY,
            ERROR_BEFORE_FIRST,
            HELLO_THEN_ERROR,
            HELLO_THEN_COMPLETE,
            STUBBORN,
        }

        val observes = AtomicInteger(0)
        val closes = AtomicInteger(0)
        val closeIds = CopyOnWriteArrayList<String>()
        val order = CopyOnWriteArrayList<String>()
        var observeMode: ObserveMode = ObserveMode.HELLO_THEN_PARK
        var observeError: Throwable = StatusRuntimeException(Status.UNAVAILABLE.withDescription("attach boom"))
        var closeError: Throwable? = null
        var closeEntered = CompletableDeferred<Unit>()
        var closeRelease: CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { it.complete(Unit) }
        val parkCompletions = CompletableDeferred<Unit>()

        @Volatile var parkError: Throwable? = null

        fun finishParkedObserve() {
            parkCompletions.complete(Unit)
        }

        override suspend fun connect(request: ConnectRequest): ConnectResponse =
            ConnectResponse.newBuilder().setClientConnectionId("conn-1").build()

        override fun observe(request: ObserveRequest): Flow<ObserveResponse> =
            flow {
                observes.incrementAndGet()
                when (observeMode) {
                    ObserveMode.EMPTY -> {
                        // Complete without emitting: connect must fail and close the id.
                    }

                    ObserveMode.ERROR_BEFORE_FIRST -> {
                        throw observeError
                    }

                    ObserveMode.HELLO_THEN_PARK -> {
                        emit(
                            ObserveResponse
                                .newBuilder()
                                .setObserving(
                                    Observing.newBuilder().setClientConnectionId(request.clientConnectionId),
                                ).build(),
                        )
                        try {
                            while (!parkCompletions.isCompleted) {
                                delay(10)
                            }
                            parkError?.let { throw it }
                            emit(ObserveResponse.newBuilder().setHeartbeat(Heartbeat.getDefaultInstance()).build())
                        } finally {
                            order.add("observe-cancelled")
                        }
                    }

                    ObserveMode.HELLO_THEN_ERROR -> {
                        emit(
                            ObserveResponse
                                .newBuilder()
                                .setObserving(
                                    Observing.newBuilder().setClientConnectionId(request.clientConnectionId),
                                ).build(),
                        )
                        try {
                            delay(20)
                            throw observeError
                        } finally {
                            order.add("observe-cancelled")
                        }
                    }

                    ObserveMode.HELLO_THEN_COMPLETE -> {
                        emit(
                            ObserveResponse
                                .newBuilder()
                                .setObserving(
                                    Observing.newBuilder().setClientConnectionId(request.clientConnectionId),
                                ).build(),
                        )
                        try {
                            delay(20)
                        } finally {
                            order.add("observe-cancelled")
                        }
                    }

                    ObserveMode.STUBBORN -> {
                        emit(
                            ObserveResponse
                                .newBuilder()
                                .setObserving(
                                    Observing.newBuilder().setClientConnectionId(request.clientConnectionId),
                                ).build(),
                        )
                        try {
                            awaitCancellation()
                        } finally {
                            // Ignore cancellation for 10 s: the client's bounded teardown must win.
                            withContext(NonCancellable) { delay(10_000) }
                            order.add("observe-cancelled")
                        }
                    }
                }
            }

        @Volatile var cleanupIssues: Map<String, String> = emptyMap()

        override suspend fun disconnect(request: DisconnectRequest): DisconnectResponse {
            closes.incrementAndGet()
            closeIds.add(request.clientConnectionId)
            if (!closeEntered.isCompleted) closeEntered.complete(Unit)
            withTimeout(30_000) { closeRelease.await() }
            closeError?.let { throw it }
            order.add("disconnect")
            return DisconnectResponse.newBuilder().putAllCleanupIssues(cleanupIssues).build()
        }

        override suspend fun info(request: InfoRequest): InfoResponse =
            InfoResponse.newBuilder().setApiCompatibility(io.github.noamcohen48.tap.api.v1.TAP_API_COMPATIBILITY).build()
    }

    private class FakeDevices : DeviceServiceGrpcKt.DeviceServiceCoroutineImplBase() {
        @Volatile var listed: List<io.github.noamcohen48.tap.api.v1.DeviceEntry> = emptyList()

        override suspend fun listDevices(request: ListDevicesRequest): ListDevicesResponse =
            ListDevicesResponse.newBuilder().addAllDevices(listed).build()

        val capabilityRequests = CopyOnWriteArrayList<io.github.noamcohen48.tap.api.v1.GetDeviceCapabilitiesRequest>()

        override suspend fun getDeviceCapabilities(
            request: io.github.noamcohen48.tap.api.v1.GetDeviceCapabilitiesRequest,
        ): io.github.noamcohen48.tap.api.v1.GetDeviceCapabilitiesResponse {
            capabilityRequests.add(request)
            return io.github.noamcohen48.tap.api.v1.GetDeviceCapabilitiesResponse
                .getDefaultInstance()
        }

        val unquarantined = CopyOnWriteArrayList<String>()

        override suspend fun unquarantine(
            request: io.github.noamcohen48.tap.api.v1.UnquarantineRequest,
        ): io.github.noamcohen48.tap.api.v1.UnquarantineResponse {
            unquarantined.add(request.serial)
            return io.github.noamcohen48.tap.api.v1.UnquarantineResponse
                .newBuilder()
                .setWasQuarantined(true)
                .setQuarantineReason("BOOT_CHANGED: rebooted")
                .addCleaned("stopped the driver")
                .addRemaining("device settings a session changed were not restored")
                .build()
        }

        val enteredExecute = CompletableDeferred<Unit>()
        val cancelledExecute = CompletableDeferred<Unit>()
        val hangExecute = CompletableDeferred<Unit>()
        val hangExecuteResult = CompletableDeferred<CommandResult>()
        var quarantineNextClose: String? = null
        var closeError: Throwable? = null
        var closeEntered = CompletableDeferred<Unit>()
        var closeRelease: CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { it.complete(Unit) }
        val opens = CopyOnWriteArrayList<String>()
        val closes = CopyOnWriteArrayList<String>()
        val order = CopyOnWriteArrayList<String>()
        val executeCalls = AtomicInteger(0)
        val closeCalls = AtomicInteger(0)

        // AttachDevice gate for the invalidation/open race test: the test parks the response
        // to prove the AttachDevice RPC was admitted before the terminal invalidation lands.
        var openEntered = CompletableDeferred<Unit>()
        var openRelease: CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { it.complete(Unit) }

        val attachRequests = CopyOnWriteArrayList<AttachRequest>()
        var reusedReply: Boolean? = null

        override suspend fun attach(request: AttachRequest): AttachResponse {
            opens.add(request.serial)
            attachRequests.add(request)
            if (!openEntered.isCompleted) openEntered.complete(Unit)
            withTimeout(30_000) { openRelease.await() }
            return AttachResponse
                .newBuilder()
                .setAttachedDeviceId("attached-${request.serial}")
                .setSerial(request.serial)
                .setGeneration(1)
                .apply {
                    if (request.inspectQuarantined) setQuarantineReason("BOOT_CHANGED: rebooted")
                    if (!request.hasLearn() || request.learn) addLearnedPackages("com.shop")
                    reusedReply?.let { setDriverReused(it) }
                }.build()
        }

        /** When set, answers Execute with its result (null falls through to the default). */
        @Volatile var executeResponder: ((ExecuteRequest) -> CommandResult?)? = null
        val executeRequests = CopyOnWriteArrayList<ExecuteRequest>()

        override suspend fun execute(request: ExecuteRequest): ExecuteResponse =
            ExecuteResponse.newBuilder().setResult(result(request)).build()

        private suspend fun result(request: ExecuteRequest): CommandResult {
            executeCalls.incrementAndGet()
            executeRequests.add(request)
            executeResponder?.invoke(request)?.let { return it }
            if (hangExecute.isCompleted) {
                if (!enteredExecute.isCompleted) enteredExecute.complete(Unit)
                order.add("execute-enter")
                try {
                    // Park until the test releases; client cancel must interrupt this.
                    withTimeout(30_000) { hangExecuteResult.await() }
                    order.add("execute-exit")
                    return hangExecuteResult.await()
                } catch (cancelled: CancellationException) {
                    if (!cancelledExecute.isCompleted) cancelledExecute.complete(Unit)
                    order.add("execute-cancelled")
                    throw cancelled
                }
            }
            return CommandResult.getDefaultInstance()
        }

        override suspend fun detach(request: DetachRequest): DetachResponse {
            closeCalls.incrementAndGet()
            closes.add(request.attachedDeviceId)
            if (!closeEntered.isCompleted) closeEntered.complete(Unit)
            withTimeout(30_000) { closeRelease.await() }
            closeError?.let { throw it }
            order.add("device-detach")
            val detail = quarantineNextClose?.also { quarantineNextClose = null }
            return DetachResponse
                .newBuilder()
                .setClean(detail == null)
                .apply { detail?.let { setDetail(it) } }
                .build()
        }

        override suspend fun screenshot(
            request: io.github.noamcohen48.tap.api.v1.ScreenshotRequest,
        ): io.github.noamcohen48.tap.api.v1.ScreenshotResponse =
            io.github.noamcohen48.tap.api.v1.ScreenshotResponse
                .getDefaultInstance()

        override suspend fun driverLog(
            request: io.github.noamcohen48.tap.api.v1.DriverLogRequest,
        ): io.github.noamcohen48.tap.api.v1.DriverLogResponse =
            io.github.noamcohen48.tap.api.v1.DriverLogResponse
                .getDefaultInstance()

        @Volatile var deviceLogs: io.github.noamcohen48.tap.api.v1.DeviceLogsResponse =
            io.github.noamcohen48.tap.api.v1.DeviceLogsResponse
                .newBuilder()
                .setLogcat("I ActivityManager: Start proc\n")
                .setActivities("ACTIVITIES")
                .setWindows("WINDOWS")
                .build()

        override suspend fun deviceLogs(
            request: io.github.noamcohen48.tap.api.v1.DeviceLogsRequest,
        ): io.github.noamcohen48.tap.api.v1.DeviceLogsResponse = deviceLogs

        /** The server's death record, as the test writes it; ListAppDeaths filters it like the daemon. */
        val deaths = CopyOnWriteArrayList<io.github.noamcohen48.tap.api.v1.AppDeath>()
        val deathRequests = CopyOnWriteArrayList<io.github.noamcohen48.tap.api.v1.ListAppDeathsRequest>()

        val acknowledged = CopyOnWriteArrayList<Long>()

        override suspend fun acknowledgeAppDeaths(
            request: io.github.noamcohen48.tap.api.v1.AcknowledgeAppDeathsRequest,
        ): io.github.noamcohen48.tap.api.v1.AcknowledgeAppDeathsResponse {
            acknowledged += request.sequencesList
            deaths.replaceAll { if (it.sequence in request.sequencesList) it.toBuilder().setHandled(true).build() else it }
            return io.github.noamcohen48.tap.api.v1.AcknowledgeAppDeathsResponse.getDefaultInstance()
        }

        override suspend fun listAppDeaths(
            request: io.github.noamcohen48.tap.api.v1.ListAppDeathsRequest,
        ): io.github.noamcohen48.tap.api.v1.ListAppDeathsResponse {
            deathRequests += request
            // wait_ms: as the server, wait for any app's death after after_sequence.
            val until = System.nanoTime() + request.waitMs * 1_000_000
            while (request.waitMs > 0 && deaths.none { it.sequence > request.afterSequence } && System.nanoTime() < until) delay(20)
            val listed =
                if (request.sequenceOnly) {
                    emptyList()
                } else {
                    deaths.filter { it.sequence > request.afterSequence && (!request.hasPackageName() || it.packageName == request.packageName) }
                }
            return io.github.noamcohen48.tap.api.v1.ListAppDeathsResponse
                .newBuilder()
                .addAllDeaths(listed)
                .setLastSequence(deaths.maxOfOrNull { it.sequence } ?: 0)
                .build()
        }

        val conditions = CopyOnWriteArrayList<Any>()

        override suspend fun setAnimations(
            request: io.github.noamcohen48.tap.api.v1.SetAnimationsRequest,
        ): io.github.noamcohen48.tap.api.v1.SetAnimationsResponse =
            io.github.noamcohen48.tap.api.v1.SetAnimationsResponse
                .getDefaultInstance()
                .also { conditions += request }

        override suspend fun setDarkMode(
            request: io.github.noamcohen48.tap.api.v1.SetDarkModeRequest,
        ): io.github.noamcohen48.tap.api.v1.SetDarkModeResponse {
            conditions += request
            throw daemonFailure(
                Status.FAILED_PRECONDITION,
                FailureReason.FAILURE_REASON_UNSUPPORTED_API,
                "dark mode needs API 29",
                "emulator-5554",
            )
        }

        override suspend fun setFontScale(
            request: io.github.noamcohen48.tap.api.v1.SetFontScaleRequest,
        ): io.github.noamcohen48.tap.api.v1.SetFontScaleResponse =
            io.github.noamcohen48.tap.api.v1.SetFontScaleResponse
                .getDefaultInstance()
                .also { conditions += request }

        override suspend fun setDensity(
            request: io.github.noamcohen48.tap.api.v1.SetDensityRequest,
        ): io.github.noamcohen48.tap.api.v1.SetDensityResponse {
            conditions += request
            if (request.dpi == 999) {
                throw daemonFailure(
                    Status.FAILED_PRECONDITION,
                    FailureReason.FAILURE_REASON_DEVICE_SETTING,
                    "density read back 420",
                    "emulator-5554",
                )
            }
            return io.github.noamcohen48.tap.api.v1.SetDensityResponse
                .getDefaultInstance()
        }

        var foreground: Pair<String, String>? = "io.example" to "io.example.MainActivity"

        override suspend fun setStayAwake(
            request: io.github.noamcohen48.tap.api.v1.SetStayAwakeRequest,
        ): io.github.noamcohen48.tap.api.v1.SetStayAwakeResponse =
            io.github.noamcohen48.tap.api.v1.SetStayAwakeResponse
                .getDefaultInstance()
                .also { conditions += request }

        override suspend fun setShowImeWithHardKeyboard(
            request: io.github.noamcohen48.tap.api.v1.SetShowImeWithHardKeyboardRequest,
        ): io.github.noamcohen48.tap.api.v1.SetShowImeWithHardKeyboardResponse =
            io.github.noamcohen48.tap.api.v1.SetShowImeWithHardKeyboardResponse
                .getDefaultInstance()
                .also { conditions += request }

        override suspend fun setAccessibilityDisplay(
            request: io.github.noamcohen48.tap.api.v1.SetAccessibilityDisplayRequest,
        ): io.github.noamcohen48.tap.api.v1.SetAccessibilityDisplayResponse =
            io.github.noamcohen48.tap.api.v1.SetAccessibilityDisplayResponse
                .getDefaultInstance()
                .also { conditions += request }

        override suspend fun getForegroundActivity(
            request: io.github.noamcohen48.tap.api.v1.GetForegroundActivityRequest,
        ): io.github.noamcohen48.tap.api.v1.GetForegroundActivityResponse =
            io.github.noamcohen48.tap.api.v1.GetForegroundActivityResponse
                .newBuilder()
                .apply { foreground?.let { (pkg, activity) -> setPackageName(pkg).setActivity(activity) } }
                .build()

        override suspend fun setNetwork(
            request: io.github.noamcohen48.tap.api.v1.SetNetworkRequest,
        ): io.github.noamcohen48.tap.api.v1.SetNetworkResponse =
            io.github.noamcohen48.tap.api.v1.SetNetworkResponse
                .getDefaultInstance()
                .also { conditions += request }

        override suspend fun setSystemLocales(
            request: io.github.noamcohen48.tap.api.v1.SetSystemLocalesRequest,
        ): io.github.noamcohen48.tap.api.v1.SetSystemLocalesResponse =
            io.github.noamcohen48.tap.api.v1.SetSystemLocalesResponse
                .getDefaultInstance()
                .also { conditions += request }

        override suspend fun setLocation(
            request: io.github.noamcohen48.tap.api.v1.SetLocationRequest,
        ): io.github.noamcohen48.tap.api.v1.SetLocationResponse =
            io.github.noamcohen48.tap.api.v1.SetLocationResponse
                .getDefaultInstance()
                .also { conditions += request }

        /** Device files by path, and the headers and chunk sizes the uploads carried. */
        val files = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
        val fileHeaders = CopyOnWriteArrayList<Any>()
        val fileChunks = CopyOnWriteArrayList<Int>()

        /** Microphone injections: the preset and chunk sizes each carried. */
        val microphone = CopyOnWriteArrayList<Pair<io.github.noamcohen48.tap.api.v1.MicrophonePreset, List<Int>>>()

        /** Completed once an injection call reached the server; each chunk waits on the gate. */
        val microphoneStarted = CompletableDeferred<Unit>()
        var microphoneGate: CompletableDeferred<Unit> = CompletableDeferred(Unit)

        /** Completed once an injection was cancelled before it finished. */
        @Volatile var microphoneCancelled = CompletableDeferred<Unit>()

        override fun injectMicrophone(
            requests: kotlinx.coroutines.flow.Flow<io.github.noamcohen48.tap.api.v1.InjectMicrophoneRequest>,
        ): kotlinx.coroutines.flow.Flow<io.github.noamcohen48.tap.api.v1.InjectMicrophoneResponse> =
            kotlinx.coroutines.flow.flow {
                fun response() = io.github.noamcohen48.tap.api.v1.InjectMicrophoneResponse.newBuilder()

                fun played(frames: Long) =
                    io.github.noamcohen48.tap.api.v1.MicrophonePlayed.newBuilder().setFrames(frames).setMonotonicNs(1_000 + frames * 1_000_000 / 48)
                var preset = io.github.noamcohen48.tap.api.v1.MicrophonePreset.MICROPHONE_PRESET_UNSPECIFIED
                val chunks = mutableListOf<Int>()
                var frames = 0L
                try {
                    requests.collect {
                        if (it.hasHeader()) {
                            preset = it.header.preset
                            // Stands in for firmware that refuses the shell's audio policy.
                            if (preset == io.github.noamcohen48.tap.api.v1.MicrophonePreset.MICROPHONE_PRESET_VOICE_COMMUNICATION) {
                                throw daemonFailure(Status.FAILED_PRECONDITION, FailureReason.FAILURE_REASON_MICROPHONE_INJECTION, "policy refused", "emulator-5554")
                            }
                            emit(
                                response().setStarted(
                                    io.github.noamcohen48.tap.api.v1.MicrophoneStarted.newBuilder().setClockId("clock-1").setStartedMonotonicNs(1_000),
                                ).build(),
                            )
                            microphoneStarted.complete(Unit)
                        } else {
                            microphoneGate.await()
                            chunks += it.pcm.size()
                            frames += it.pcm.size() / 4
                            emit(response().setPlayed(played(frames)).build())
                        }
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    microphoneCancelled.complete(Unit)
                    throw cancelled
                }
                microphone += preset to chunks
                emit(response().setFinished(played(frames)).build())
            }

        private var playback: io.github.noamcohen48.tap.api.v1.MicrophoneStatus? = null

        override suspend fun playMicrophone(
            requests: kotlinx.coroutines.flow.Flow<io.github.noamcohen48.tap.api.v1.PlayMicrophoneRequest>,
        ): io.github.noamcohen48.tap.api.v1.PlayMicrophoneResponse {
            val status =
                io.github.noamcohen48.tap.api.v1.MicrophoneStatus.newBuilder().setClockId("clock-1").setStartedMonotonicNs(1_000)
                    .setState(io.github.noamcohen48.tap.api.v1.MicrophoneState.MICROPHONE_STATE_PLAYING)
            requests.collect {
                if (it.hasHeader()) status.setPreset(it.header.preset) else status.setFramesTotal(status.framesTotal + it.pcm.size() / 4)
            }
            return io.github.noamcohen48.tap.api.v1.PlayMicrophoneResponse.newBuilder().setStatus(status.build().also { playback = it }).build()
        }

        override suspend fun stopMicrophone(
            request: io.github.noamcohen48.tap.api.v1.StopMicrophoneRequest,
        ): io.github.noamcohen48.tap.api.v1.StopMicrophoneResponse =
            io.github.noamcohen48.tap.api.v1.StopMicrophoneResponse.newBuilder().setStatus(
                playback!!.toBuilder().setFramesPlayed(24_000).setEndedMonotonicNs(2_000)
                    .setState(io.github.noamcohen48.tap.api.v1.MicrophoneState.MICROPHONE_STATE_STOPPED),
            ).build()

        override suspend fun getMicrophoneStatus(
            request: io.github.noamcohen48.tap.api.v1.GetMicrophoneStatusRequest,
        ): io.github.noamcohen48.tap.api.v1.GetMicrophoneStatusResponse =
            io.github.noamcohen48.tap.api.v1.GetMicrophoneStatusResponse.newBuilder().setStatus(
                playback?.toBuilder() ?: io.github.noamcohen48.tap.api.v1.MicrophoneStatus.newBuilder()
                    .setState(io.github.noamcohen48.tap.api.v1.MicrophoneState.MICROPHONE_STATE_IDLE),
            ).build()

        /** Each ListenAudio call: a header, six packets (two lost before the fifth), then it waits until its limit. */
        val listens = CopyOnWriteArrayList<io.github.noamcohen48.tap.api.v1.ListenAudioRequest>()
        val listenEnded = CompletableDeferred<Unit>()

        override fun listenAudio(
            request: io.github.noamcohen48.tap.api.v1.ListenAudioRequest,
        ): kotlinx.coroutines.flow.Flow<io.github.noamcohen48.tap.api.v1.ListenAudioResponse> =
            kotlinx.coroutines.flow.flow {
                listens += request
                val auto = request.source == io.github.noamcohen48.tap.api.v1.AudioSource.AUDIO_SOURCE_AUTO
                val header =
                    io.github.noamcohen48.tap.api.v1.AudioStreamHeader.newBuilder().setStreamId("stream-1").setClockId("clock-1")
                        .setSource(if (auto) io.github.noamcohen48.tap.api.v1.AudioSource.AUDIO_SOURCE_PLAYBACK else request.source)
                        .setStartedMonotonicNs(5_000)
                if (request.hasPcm()) {
                    header.setSampleRate(request.pcm.sampleRate).setChannels(request.pcm.channels)
                } else {
                    header.setSampleRate(48_000).setChannels(2)
                        .setOpusHead(com.google.protobuf.ByteString.copyFrom("OpusHead".toByteArray() + ByteArray(11)))
                }
                // Half of full scale, both signs.
                val tone = java.nio.ByteBuffer.allocate(header.sampleRate / 50 * 2 * header.channels).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                while (tone.hasRemaining()) tone.putShort(if (tone.position() % 8 < 4) 16_384 else -16_384)
                try {
                    emit(io.github.noamcohen48.tap.api.v1.ListenAudioResponse.newBuilder().setHeader(header).build())
                    var pts = 0L
                    for (seq in 1..6L) {
                        val dropped = if (seq == 5L) 2L else 0L
                        pts += dropped * 20_000
                        val data = if (request.hasPcm()) tone.array() else byteArrayOf(0xFC.toByte(), seq.toByte())
                        emit(
                            io.github.noamcohen48.tap.api.v1.ListenAudioResponse.newBuilder().setPacket(
                                io.github.noamcohen48.tap.api.v1.AudioStreamPacket.newBuilder()
                                    .setSeq(if (seq >= 5) seq + 2 else seq).setPtsUs(pts)
                                    .setData(com.google.protobuf.ByteString.copyFrom(data))
                                    .setReceivedMonotonicNs(5_000 + seq)
                                    .setDurationUs(20_000).setReceivedEpochMs(1_000 + seq).setDroppedBefore(dropped),
                            ).build(),
                        )
                        pts += 20_000
                    }
                    if (request.maxDurationMs > 0) delay(request.maxDurationMs) else kotlinx.coroutines.awaitCancellation()
                } finally {
                    listenEnded.complete(Unit)
                }
            }

        override suspend fun pushFile(
            requests: kotlinx.coroutines.flow.Flow<io.github.noamcohen48.tap.api.v1.PushFileRequest>,
        ): io.github.noamcohen48.tap.api.v1.PushFileResponse {
            var path = ""
            val bytes = java.io.ByteArrayOutputStream()
            requests.collect {
                if (it.hasHeader()) {
                    fileHeaders += it.header
                    path = it.header.devicePath
                } else {
                    fileChunks += it.chunk.size()
                    it.chunk.writeTo(bytes)
                }
            }
            if (files.containsKey(path)) {
                throw daemonFailure(
                    Status.FAILED_PRECONDITION,
                    FailureReason.FAILURE_REASON_DEVICE_FILE,
                    "$path already exists",
                    "emulator-5554",
                )
            }
            files[path] = bytes.toByteArray()
            return io.github.noamcohen48.tap.api.v1.PushFileResponse
                .getDefaultInstance()
        }

        override fun pullFile(
            request: io.github.noamcohen48.tap.api.v1.PullFileRequest,
        ): kotlinx.coroutines.flow.Flow<io.github.noamcohen48.tap.api.v1.PullFileResponse> =
            kotlinx.coroutines.flow.flow {
                fileHeaders += request
                val bytes = files[request.devicePath] ?: throw Status.NOT_FOUND.asException()
                emit(
                    io.github.noamcohen48.tap.api.v1.PullFileResponse
                        .newBuilder()
                        .setSizeBytes(bytes.size.toLong())
                        .build(),
                )
                // Two chunks, so the client stitches them.
                for (part in listOf(bytes.copyOfRange(0, bytes.size / 2), bytes.copyOfRange(bytes.size / 2, bytes.size))) {
                    emit(
                        io.github.noamcohen48.tap.api.v1.PullFileResponse
                            .newBuilder()
                            .setChunk(
                                com.google.protobuf.ByteString
                                    .copyFrom(part),
                            ).build(),
                    )
                }
            }

        override suspend fun addMedia(
            requests: kotlinx.coroutines.flow.Flow<io.github.noamcohen48.tap.api.v1.AddMediaRequest>,
        ): io.github.noamcohen48.tap.api.v1.AddMediaResponse {
            var name = ""
            val bytes = java.io.ByteArrayOutputStream()
            requests.collect {
                if (it.hasHeader()) {
                    fileHeaders += it.header
                    name = it.header.fileName
                } else {
                    it.chunk.writeTo(bytes)
                }
            }
            val path = "/sdcard/Pictures/Tap/$name"
            files[path] = bytes.toByteArray()
            return io.github.noamcohen48.tap.api.v1.AddMediaResponse
                .newBuilder()
                .setDevicePath(path)
                .build()
        }
    }

    private class FakeApps : AppServiceGrpcKt.AppServiceCoroutineImplBase() {
        val requests = java.util.concurrent.CopyOnWriteArrayList<Any>()
        val installChunks = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val installed = java.io.ByteArrayOutputStream()

        override suspend fun isRunning(
            request: io.github.noamcohen48.tap.api.v1.IsRunningRequest,
        ): io.github.noamcohen48.tap.api.v1.IsRunningResponse =
            io.github.noamcohen48.tap.api.v1.IsRunningResponse
                .newBuilder()
                .setRunning(true)
                .build()
                .also { requests += request }

        override suspend fun install(
            requests: kotlinx.coroutines.flow.Flow<io.github.noamcohen48.tap.api.v1.InstallRequest>,
        ): io.github.noamcohen48.tap.api.v1.InstallResponse {
            requests.collect { part ->
                if (part.hasHeader()) {
                    this.requests += part.header
                } else {
                    installChunks += part.chunk.size()
                    synchronized(installed) { part.chunk.writeTo(installed) }
                }
            }
            return io.github.noamcohen48.tap.api.v1.InstallResponse
                .getDefaultInstance()
        }

        override suspend fun grantPermission(
            request: io.github.noamcohen48.tap.api.v1.GrantPermissionRequest,
        ): io.github.noamcohen48.tap.api.v1.GrantPermissionResponse {
            requests += request
            if (request.permission == "android.permission.NOPE") {
                throw io.grpc.StatusException(
                    io.grpc.Status.FAILED_PRECONDITION
                        .withDescription("not granted after pm grant"),
                )
            }
            return io.github.noamcohen48.tap.api.v1.GrantPermissionResponse
                .getDefaultInstance()
        }

        override suspend fun revokePermission(
            request: io.github.noamcohen48.tap.api.v1.RevokePermissionRequest,
        ): io.github.noamcohen48.tap.api.v1.RevokePermissionResponse {
            requests += request
            return io.github.noamcohen48.tap.api.v1.RevokePermissionResponse
                .getDefaultInstance()
        }

        override suspend fun isPermissionGranted(
            request: io.github.noamcohen48.tap.api.v1.IsPermissionGrantedRequest,
        ): io.github.noamcohen48.tap.api.v1.IsPermissionGrantedResponse {
            requests += request
            return io.github.noamcohen48.tap.api.v1.IsPermissionGrantedResponse
                .newBuilder()
                .setGranted(request.permission == "android.permission.CAMERA")
                .build()
        }

        override suspend fun setLocales(
            request: io.github.noamcohen48.tap.api.v1.SetLocalesRequest,
        ): io.github.noamcohen48.tap.api.v1.SetLocalesResponse {
            requests += request
            return io.github.noamcohen48.tap.api.v1.SetLocalesResponse
                .getDefaultInstance()
        }

        override suspend fun getLocales(
            request: io.github.noamcohen48.tap.api.v1.GetLocalesRequest,
        ): io.github.noamcohen48.tap.api.v1.GetLocalesResponse {
            requests += request
            return io.github.noamcohen48.tap.api.v1.GetLocalesResponse
                .newBuilder()
                .addAllLocales(listOf("fr-FR", "en"))
                .build()
        }

        override suspend fun launch(
            request: io.github.noamcohen48.tap.api.v1.LaunchRequest,
        ): io.github.noamcohen48.tap.api.v1.LaunchResponse {
            requests += request
            return io.github.noamcohen48.tap.api.v1.LaunchResponse
                .getDefaultInstance()
        }

        override suspend fun foreground(
            request: io.github.noamcohen48.tap.api.v1.ForegroundRequest,
        ): io.github.noamcohen48.tap.api.v1.ForegroundResponse {
            requests += request
            return io.github.noamcohen48.tap.api.v1.ForegroundResponse
                .getDefaultInstance()
        }

        override suspend fun openLink(
            request: io.github.noamcohen48.tap.api.v1.OpenLinkRequest,
        ): io.github.noamcohen48.tap.api.v1.OpenLinkResponse {
            requests += request
            return io.github.noamcohen48.tap.api.v1.OpenLinkResponse
                .newBuilder()
                .apply { if (!request.anyApp) setActivity("com.test/.Orders") }
                .build()
        }

        override suspend fun coldLaunch(
            request: io.github.noamcohen48.tap.api.v1.ColdLaunchRequest,
        ): io.github.noamcohen48.tap.api.v1.ColdLaunchResponse {
            requests += request
            return io.github.noamcohen48.tap.api.v1.ColdLaunchResponse
                .newBuilder()
                .setProcess(
                    io.github.noamcohen48.tap.api.v1.ProcessIdentity
                        .newBuilder()
                        .setPid(4242)
                        .setStartToken("token"),
                ).build()
        }
    }

    private class TestChannel(
        val firstAwaitResult: Boolean = false,
        val secondAwaitResult: Boolean = true,
    ) : ManagedChannel() {
        val shutdowns = AtomicInteger(0)
        val shutdownNows = AtomicInteger(0)
        val awaits = AtomicInteger(0)
        var blockFirstAwaitMs: Long = 0

        override fun shutdown(): ManagedChannel {
            shutdowns.incrementAndGet()
            return this
        }

        override fun shutdownNow(): ManagedChannel {
            shutdownNows.incrementAndGet()
            return this
        }

        override fun isShutdown(): Boolean = shutdowns.get() > 0

        override fun isTerminated(): Boolean = false

        override fun awaitTermination(
            timeout: Long,
            unit: TimeUnit,
        ): Boolean {
            val call = awaits.incrementAndGet()
            if (call == 1 && blockFirstAwaitMs > 0) Thread.sleep(blockFirstAwaitMs)
            return if (call == 1) firstAwaitResult else secondAwaitResult
        }

        override fun <RequestT : Any, ResponseT : Any> newCall(
            methodDescriptor: MethodDescriptor<RequestT, ResponseT>,
            callOptions: io.grpc.CallOptions,
        ): ClientCall<RequestT, ResponseT> = throw UnsupportedOperationException("test channel")

        override fun authority(): String = "test"
    }

    private class FakeProcess(
        output: String,
        @Volatile var alive: Boolean,
        private val exitCode: Int = 0,
    ) : Process() {
        val destroyed =
            java.util.concurrent.atomic
                .AtomicBoolean(false)
        private val inputBytes = output.toByteArray()
        private val outputSink = java.io.ByteArrayOutputStream()
        private val exit =
            java.util.concurrent
                .CompletableFuture<Process>()
                .also { if (!alive) it.complete(this) }

        override fun onExit(): java.util.concurrent.CompletableFuture<Process> = exit.thenApply { it }

        override fun getOutputStream(): java.io.OutputStream = outputSink

        override fun getInputStream(): java.io.InputStream = java.io.ByteArrayInputStream(inputBytes)

        override fun getErrorStream(): java.io.InputStream = java.io.ByteArrayInputStream(ByteArray(0))

        override fun waitFor(): Int = throw UnsupportedOperationException("fake")

        override fun waitFor(
            timeout: Long,
            unit: TimeUnit,
        ): Boolean = throw UnsupportedOperationException("fake")

        override fun exitValue(): Int {
            if (alive) throw IllegalThreadStateException("process has not exited")
            return exitCode
        }

        override fun destroy() {
            destroyed.set(true)
            alive = false
            exit.complete(this)
        }

        override fun destroyForcibly(): Process {
            destroy()
            return this
        }
    }
}
