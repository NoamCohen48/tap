package io.github.noamcohen48.tap.junit5

import io.github.noamcohen48.tap.api.v1.AttachRequest
import io.github.noamcohen48.tap.api.v1.AttachResponse
import io.github.noamcohen48.tap.api.v1.CaptureEvidenceRequest
import io.github.noamcohen48.tap.api.v1.CaptureEvidenceResponse
import io.github.noamcohen48.tap.api.v1.ClientConnectionServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.ConnectRequest
import io.github.noamcohen48.tap.api.v1.ConnectResponse
import io.github.noamcohen48.tap.api.v1.DetachRequest
import io.github.noamcohen48.tap.api.v1.DetachResponse
import io.github.noamcohen48.tap.api.v1.DeviceServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.DisconnectRequest
import io.github.noamcohen48.tap.api.v1.DisconnectResponse
import io.github.noamcohen48.tap.api.v1.EvidenceServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.ExecuteRequest
import io.github.noamcohen48.tap.api.v1.ExecuteResponse
import io.github.noamcohen48.tap.api.v1.InfoRequest
import io.github.noamcohen48.tap.api.v1.InfoResponse
import io.github.noamcohen48.tap.api.v1.ObserveRequest
import io.github.noamcohen48.tap.api.v1.ObserveResponse
import io.github.noamcohen48.tap.api.v1.Observing
import io.github.noamcohen48.tap.sdk.DeviceQuarantinedException
import io.github.noamcohen48.tap.sdk.Device
import io.github.noamcohen48.tap.sdk.Keys
import io.github.noamcohen48.tap.sdk.TapClient
import io.github.noamcohen48.tap.sdk.TapConnection
import io.github.noamcohen48.tap.sdk.TapUsageException
import io.github.noamcohen48.tap.sdk.WaitTimeoutException
import io.github.noamcohen48.tap.sdk.tapScope
import io.github.noamcohen48.tap.sdk.text
import io.grpc.ManagedChannel
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import io.grpc.protobuf.lite.ProtoLiteUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtensionContext
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * Extension contract without devices: `tapTest` binding/nesting, timeout cancellation of the
 * root job, structured sibling cancellation of an accepted in-flight `Execute`, teardown
 * closing every device while preserving the primary failure, and sorted-serial opens.
 */
private val FAILURE_TRAILER =
    io.grpc.Metadata.Key.of(
        "tap-failure-bin",
        ProtoLiteUtils.metadataMarshaller(io.github.noamcohen48.tap.api.v1.Failure.getDefaultInstance()),
    )

class TapTestBridgeTest {
    private lateinit var serverName: String
    private lateinit var fakeConnections: FakeConnections
    private lateinit var fakeDevices: FakeDevices
    private val evidenceAsks = CopyOnWriteArrayList<String>()
    private val fakeEvidence =
        object : EvidenceServiceGrpcKt.EvidenceServiceCoroutineImplBase() {
            override suspend fun captureEvidence(request: CaptureEvidenceRequest): CaptureEvidenceResponse {
                evidenceAsks += request.attachedDeviceId
                return CaptureEvidenceResponse.newBuilder().setEvidenceId("asked-${request.attachedDeviceId}").build()
            }
        }
    private lateinit var grpcServer: io.grpc.Server
    private lateinit var channel: ManagedChannel

    @BeforeEach
    fun start() {
        serverName = InProcessServerBuilder.generateName()
        fakeConnections = FakeConnections()
        fakeDevices = FakeDevices()
        grpcServer =
            InProcessServerBuilder
                .forName(serverName)
                .directExecutor()
                .addService(fakeConnections)
                .addService(fakeDevices)
                .addService(fakeEvidence)
                .build()
                .start()
        channel = InProcessChannelBuilder.forName(serverName).directExecutor().build()
    }

    @AfterEach
    fun stop() {
        channel.shutdownNow()
        grpcServer.shutdownNow()
        TapTestBinding.current.remove()
        TapTestBinding.inTapTest.remove()
    }

    private fun client() = TapClient("inprocess:$serverName", channel)

    private fun bind(state: TestState) = TapTestBinding.current.set(state)

    @Test
    fun `tapTest without binding fails clearly`() {
        TapTestBinding.current.remove()
        val failure = assertFailsWith<TapUsageException> { tapTest { } }
        assertTrue(failure.message!!.contains("@TapTest"))
    }

    @Test
    fun `nested tapTest fails clearly`() {
        val root = Job()
        bind(TestState(root, emptyMap(), emptyMap(), "nested"))
        try {
            val failure =
                assertFailsWith<TapUsageException> {
                    tapTest {
                        tapTest { }
                    }
                }
            assertTrue(failure.message!!.contains("nested"))
        } finally {
            root.cancel()
            TapTestBinding.current.remove()
        }
    }

    @Test
    fun `tapTest failure cancels the root job`() {
        val root = Job()
        bind(TestState(root, emptyMap(), emptyMap(), "failing"))
        try {
            assertFailsWith<AssertionError> {
                tapTest { throw AssertionError("boom") }
            }
            assertTrue(root.isCancelled, "failing tapTest cancels its root job")
        } finally {
            TapTestBinding.current.remove()
        }
    }

    @Test
    fun `thread interruption cancels the root job`() {
        val root = Job()
        val state = TestState(root, emptyMap(), emptyMap(), "interrupted")
        var observed: Throwable? = null
        val thread =
            Thread {
                bind(state)
                try {
                    tapTest { awaitCancellation() }
                } catch (failure: Throwable) {
                    observed = failure
                } finally {
                    TapTestBinding.current.remove()
                }
            }
        thread.start()
        // Let the runBlocking park, then interrupt like JUnit @Timeout does.
        Thread.sleep(300)
        thread.interrupt()
        thread.join(5_000)
        assertTrue(!thread.isAlive, "interrupted tapTest returns")
        assertTrue(root.isCancelled, "interruption cancels the root job")
    }

    @Test
    fun `failing sibling cancels accepted in-flight Execute without replay`() =
        runBlocking<Unit> {
            val connection = client().connect("test")
            try {
                val root = Job()
                bind(TestState(root, emptyMap(), emptyMap(), "sibling-remote"))
                try {
                    val started = System.nanoTime()
                    val failure =
                        assertFailsWith<AssertionError> {
                            tapTest {
                                val device = connection.attachDevice("emulator-5554")
                                try {
                                    // Accepted mutation before the scope: it must run exactly
                                    // once — the cancellation below must never replay it.
                                    device.pressKey(Keys.BACK)
                                    coroutineScope {
                                        // UNDISPATCHED so the waiter reaches its suspension
                                        // before the sibling can fail; the sibling only fails
                                        // after the fake servicer signals the wait's Execute
                                        // was accepted server-side.
                                        async(start = CoroutineStart.UNDISPATCHED) {
                                            device.screen.await(text("Never rendered ${System.nanoTime()}"), timeout = 20.seconds).visible()
                                        }
                                        async {
                                            withTimeout(5_000) { fakeDevices.enteredWait.await() }
                                            throw AssertionError("sibling boom")
                                        }
                                    }
                                } finally {
                                    device.detach()
                                }
                            }
                        }
                    assertEquals("sibling boom", failure.message)
                    withTimeout(2_000) { fakeDevices.cancelledWait.await() }
                    assertEquals(1, fakeDevices.pressKeyExecutes.get(), "mutation executed exactly once, never replayed")
                    assertTrue(root.isCancelled, "failing tapTest cancels its root job")
                    val elapsedMs = (System.nanoTime() - started) / 1_000_000
                    assertTrue(elapsedMs < 10_000, "accepted wait cancelled promptly, took ${elapsedMs}ms")
                } finally {
                    TapTestBinding.current.remove()
                    root.cancel()
                }
            } finally {
                connection.close()
            }
        }

    @Test
    fun `device access outside tapTest fails clearly`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                val device = tapScope { connection.attachDevice("emulator-5554") }
                try {
                    // Bound to a test method, but outside tapTest: no TapContext marker.
                    val root = Job()
                    bind(TestState(root, mapOf("device" to device), mapOf("device" to "emulator-5554"), "outside"))
                    try {
                        assertFailsWith<TapUsageException> { runBlocking { device.info() } }
                        // An owned scope that does not inherit the test scope: suspension
                        // launched outside the bound scope is rejected, never left running
                        // beside the test. Cancelled in finally; never GlobalScope.
                        val probe = CoroutineScope(Job())
                        try {
                            assertFailsWith<TapUsageException> {
                                withTimeout(2_000) {
                                    probe.async { device.info() }.await()
                                }
                            }
                        } finally {
                            probe.coroutineContext[Job]?.cancel()
                        }
                    } finally {
                        TapTestBinding.current.remove()
                        root.cancel()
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
    fun `tapTest returns Unit so expression-bodied tests have a void JVM signature`() {
        val method = BridgeShapes::class.java.getDeclaredMethod("expressionBodied")
        assertEquals(Void.TYPE, method.returnType)
    }

    @Test
    fun `metadata-only test stays possible`() {
        // No devices, no tapTest: pure computation through the bridge is untouched. The point
        // is that binding/nesting rules do not forbid non-device tests; device calls are what
        // fail outside tapTest (covered above).
        val root = Job()
        bind(TestState(root, emptyMap(), emptyMap(), "meta"))
        try {
            var result = 0
            tapTest { result = 40 + 2 }
            assertEquals(42, result)
        } finally {
            TapTestBinding.current.remove()
            root.cancel()
        }
    }

    private fun crash(
        sequence: Long,
        handled: Boolean = false,
    ) = io.github.noamcohen48.tap.api.v1.AppDeath
        .newBuilder()
        .setSequence(sequence)
        .setKind(io.github.noamcohen48.tap.api.v1.AppDeath.Kind.KIND_CRASH)
        .setPackageName("com.example.shop")
        .setProcessName("com.example.shop")
        .setPid(23554)
        .setAtEpochMs(1_790_000_000_000 + sequence)
        .setExceptionClass("java.lang.IllegalStateException")
        .setMessage("Out of stock")
        .setWatched(true)
        .setHandled(handled)
        .build()

    @Test
    fun `the end-of-test check fails a test whose app died unhandled and keeps its own failure suppressed`(): Unit =
        runBlocking {
            val connection = client().connect("test")
            try {
                val extension = TapExtension()
                val config = TapConfig(serials = emptyList(), artifactsDir = Path.of("build/tap-test-artifacts"), acquireTimeout = kotlin.time.Duration.ZERO, pinnedRoles = emptyMap())
                val devices = tapScope { extension.openAll(connection, mapOf("device" to "serial-aaa"), config) }
                try {
                    // Nothing died: the test's own outcome, both ways.
                    extension.checkAppDeaths(devices, "passes") { }
                    assertEquals("own", assertFailsWith<IllegalStateException> { extension.checkAppDeaths(devices, "fails") { error("own") } }.message)

                    // A death before the test is not this test's.
                    fakeDevices.deaths += crash(1)
                    extension.checkAppDeaths(devices, "after an earlier death") { }

                    // A passing test whose app died fails with the death.
                    val died = assertFailsWith<io.github.noamcohen48.tap.sdk.AppDiedException> { extension.checkAppDeaths(devices, "silent") { fakeDevices.deaths += crash(2) } }
                    assertEquals(listOf(2L), died.deaths.map { it.sequence })

                    // A failing test whose app died fails with the death, its failure suppressed.
                    val instead =
                        assertFailsWith<io.github.noamcohen48.tap.sdk.AppDiedException> {
                            extension.checkAppDeaths(devices, "fails too") {
                                fakeDevices.deaths += crash(3)
                                throw AssertionError("Order placed was not shown")
                            }
                        }
                    assertEquals("Order placed was not shown", instead.suppressed.single().message)

                    // A death a command's error already carried was handed to the test.
                    extension.checkAppDeaths(devices, "handled") { fakeDevices.deaths += crash(4, handled = true) }
                    // A skipped test stays skipped.
                    assertFailsWith<org.opentest4j.TestAbortedException> {
                        extension.checkAppDeaths(devices, "skipped") {
                            fakeDevices.deaths += crash(5)
                            throw org.opentest4j.TestAbortedException("no device")
                        }
                    }
                } finally {
                    tapScope { devices.values.forEach { it.detach() } }
                }
            } finally {
                connection.close()
            }
        }

    @Test
    fun `roles open in sorted serial order`() =
        runBlocking<Unit> {
            val connection = client().connect("test")
            try {
                val extension = TapExtension()
                val config =
                    TapConfig(
                        serials = emptyList(),
                        artifactsDir = Path.of("build/tap-test-artifacts"),
                        acquireTimeout = kotlin.time.Duration.ZERO,
                        pinnedRoles = emptyMap(),
                    )
                val devices =
                    tapScope {
                        // Roles declared z-then-a, serials offered high-then-low: opens must take
                        // the locks low-first (sorted serial order) while keeping role mapping.
                        extension.openAll(
                            connection,
                            mapOf("z-role" to "serial-zzz", "a-role" to "serial-aaa"),
                            config,
                        )
                    }
                try {
                    assertEquals(listOf("serial-aaa", "serial-zzz"), fakeDevices.opens.toList())
                    assertEquals("serial-zzz", devices.getValue("z-role").serial)
                    assertEquals("serial-aaa", devices.getValue("a-role").serial)
                } finally {
                    tapScope {
                        devices.values.forEach { it.detach() }
                    }
                }
            } finally {
                connection.close()
            }
        }

    @Test
    fun `a failure keeps its command's evidence and asks for the other devices, once`(): Unit =
        runBlocking {
            client().connect("test").use { connection ->
                val devices = tapScope { mapOf("a" to connection.attachDevice("serial-aaa"), "b" to connection.attachDevice("serial-bbb")) }
                val failure = AssertionError("checkout", WaitTimeoutException("the receipt", "serial-aaa", 5, evidenceId = "e1"))
                val state = TestState(Job(), devices, emptyMap(), "evidence")
                // JUnit calls the extension from a plain thread.
                withContext(Dispatchers.IO) {
                    val extension = TapExtension()
                    extension.noteEvidence(state, org.opentest4j.TestAbortedException("skipped"))
                    assertTrue(state.evidence.isEmpty() && evidenceAsks.isEmpty())
                    extension.noteEvidence(state, failure)
                    extension.noteEvidence(state, AssertionError("a later failure of @AfterEach"))
                }
                assertEquals(mapOf("serial-aaa" to "e1", "serial-bbb" to "asked-sess-serial-bbb"), state.evidence.toMap())
                assertEquals(listOf("sess-serial-bbb"), evidenceAsks.toList())
                tapScope { devices.values.forEach { it.detach() } }
            }
        }

    @Test
    fun `teardown closes every device and preserves the primary failure`() =
        runBlocking<Unit> {
            val connection = client().connect("test")
            try {
                fakeDevices.quarantineSerial = "serial-bbb"
                val devices =
                    tapScope {
                        mapOf(
                            "a" to connection.attachDevice("serial-aaa"),
                            "b" to connection.attachDevice("serial-bbb"),
                        )
                    }
                val state = TestState(Job(), devices, mapOf("a" to "serial-aaa", "b" to "serial-bbb"), "teardown")
                val extension = TapExtension()
                val closeErrors = extension.closeAll(state)
                // Both sessions were asked to close, even though one quarantines.
                assertEquals(setOf("sess-serial-aaa", "sess-serial-bbb"), fakeDevices.closes.toSet())
                assertEquals(1, closeErrors.size, "quarantined close surfaces exactly one error")
                // Primary failure is preserved with cleanup suppressed into it.
                val primary = AssertionError("primary")
                closeErrors.forEach(primary::addSuppressed)
                assertEquals(1, primary.suppressed.size)
                assertTrue(primary.suppressed[0].message!!.contains("serial-bbb"))
            } finally {
                connection.close()
            }
        }

    @Test
    fun `tapTest nested in a child coroutine fails`() {
        val root = Job()
        bind(TestState(root, emptyMap(), emptyMap(), "nested-child"))
        try {
            // The nesting flag travels with the coroutine context, so a child on another
            // thread (no ThreadLocal binding of its own) still reports "nested".
            val failure =
                assertFailsWith<TapUsageException> {
                    tapTest {
                        async(Dispatchers.Default) { tapTest { } }.await()
                    }
                }
            assertTrue(failure.message!!.contains("nested"))
        } finally {
            root.cancel()
            TapTestBinding.current.remove()
        }
    }

    @Test
    fun `duplicate pins fail before any open`() {
        val extension = TapExtension()
        val failure =
            assertFailsWith<IllegalArgumentException> {
                extension.assignSerials(
                    listOf("left", "right"),
                    listOf(listOf("serial-aaa", "serial-bbb")),
                    mapOf("left" to "serial-aaa", "right" to "serial-aaa"),
                )
            }
        assertTrue(failure.message!!.contains("duplicate"), "pins name the offending serials: ${failure.message}")
        assertTrue(fakeDevices.opens.isEmpty(), "no session opened before the duplicate check")
    }

    @Test
    fun `duplicate assignment opens nothing`() =
        runBlocking<Unit> {
            val connection = client().connect("test")
            try {
                val extension = TapExtension()
                val config =
                    TapConfig(
                        serials = emptyList(),
                        artifactsDir = Path.of("build/tap-test-artifacts"),
                        acquireTimeout = kotlin.time.Duration.ZERO,
                        pinnedRoles = emptyMap(),
                    )
                val failure =
                    assertFailsWith<IllegalArgumentException> {
                        tapScope {
                            extension.openAll(connection, mapOf("a" to "serial-aaa", "b" to "serial-aaa"), config)
                        }
                    }
                assertTrue(failure.message!!.contains("duplicate"))
                assertTrue(fakeDevices.opens.isEmpty(), "openAll validates before the first open")
            } finally {
                connection.close()
            }
        }

    @Test
    fun `interrupted tapTest keeps the thread usable and afterEach closes every device`() {
        // Exercises the real AfterEach path (artifacts + closeAll) on the same thread that
        // ran the interrupted test, like JUnit does: the interrupt must be consumed by
        // tapTest, or AfterEach's own runBlocking teardown aborts before closing devices.
        val connection = runBlocking { client().connect("test") }
        try {
            fakeDevices.quarantineSerial = "serial-bbb"
            val devices =
                runBlocking(
                    io.github.noamcohen48.tap.sdk
                        .TapContext("test:setup"),
                ) {
                    mapOf(
                        "a" to connection.attachDevice("serial-aaa"),
                        "b" to connection.attachDevice("serial-bbb"),
                    )
                }
            val state = TestState(Job(), devices, mapOf("a" to "serial-aaa", "b" to "serial-bbb"), "interrupted-teardown")
            val extension = TapExtension()
            val backing = HashMap<Any, Any?>(mapOf("tap.devices" to state))
            val testMethod = TapTestBridgeTest::class.java.getDeclaredMethod("metadata-only test stays possible")
            var observed: Throwable? = null
            val context = stubContext(stubStore(backing), TapTestBridgeTest::class.java, testMethod) { observed }
            var flagAfterTest: Boolean? = null
            var afterEachError: Throwable? = null
            val thread =
                Thread {
                    bind(state)
                    try {
                        tapTest { awaitCancellation() }
                    } catch (failure: Throwable) {
                        observed = failure
                    } finally {
                        TapTestBinding.current.remove()
                    }
                    // tapTest must have consumed the interrupt: a set flag would abort
                    // AfterEach's runBlocking teardown on this same callback thread.
                    flagAfterTest = Thread.currentThread().isInterrupted
                    try {
                        extension.afterEach(context)
                    } catch (failure: Throwable) {
                        afterEachError = failure
                    }
                }
            thread.start()
            Thread.sleep(300)
            thread.interrupt()
            thread.join(15_000)
            assertTrue(!thread.isAlive, "interrupted test plus AfterEach return")
            assertTrue(afterEachError == null, "AfterEach itself must not throw: $afterEachError")
            assertFalse(flagAfterTest ?: true, "tapTest consumes the interrupt flag")
            val primary = observed
            assertTrue(primary is CancellationException, "interruption stays the primary failure, was $primary")
            assertTrue(primary.cause is InterruptedException, "original interruption preserved as the cause")
            assertEquals(setOf("sess-serial-aaa", "sess-serial-bbb"), fakeDevices.closes.toSet(), "AfterEach closes every device")
            assertEquals(1, primary.suppressed.size, "quarantine error suppressed, not replacing")
            assertTrue(primary.suppressed[0].message!!.contains("serial-bbb"))
        } finally {
            runBlocking { connection.close() }
        }
    }

    private fun invocation(body: () -> Unit) =
        object : org.junit.jupiter.api.extension.InvocationInterceptor.Invocation<Void> {
            override fun proceed(): Void? {
                body()
                return null
            }
        }

    /** A live one-device state in a stub method context, as `beforeEach` leaves it. */
    private fun liveTest(
        connection: TapConnection,
        rootJob: Job = Job(),
        failure: () -> Throwable? = { null },
    ): Pair<TestState, ExtensionContext> {
        val devices =
            runBlocking(
                io.github.noamcohen48.tap.sdk
                    .TapContext("test:setup"),
            ) { mapOf("device" to connection.attachDevice("serial-aaa")) }
        val state = TestState(rootJob, devices, mapOf("device" to "serial-aaa"), "lifecycle")
        val testMethod = TapTestBridgeTest::class.java.getDeclaredMethod("metadata-only test stays possible")
        val store = stubStore(HashMap<Any, Any?>(mapOf("tap.devices" to state)))
        return state to stubContext(store, TapTestBridgeTest::class.java, testMethod, failure)
    }

    @Test
    fun `lifecycle methods and test templates can use the devices`() {
        val connection = runBlocking { client().connect("test") }
        try {
            val (state, context) = liveTest(connection)
            val extension = TapExtension()
            val device = state.devices.getValue("device")
            val call = invocation { tapTest { device.pressKey(Keys.BACK) } }
            extension.interceptBeforeEachMethod(call, stubInvocationContext(), context)
            extension.interceptTestTemplateMethod(call, stubInvocationContext(), context)
            extension.interceptAfterEachMethod(call, stubInvocationContext(), context)
            assertEquals(3, fakeDevices.pressKeyExecutes.get())
            assertEquals(null, TapTestBinding.current.get(), "the binding ends with the invocation")
            extension.afterEach(context)
        } finally {
            runBlocking { connection.close() }
        }
    }

    @Test
    fun `an AfterEach method still uses the devices after a failing test`() {
        val connection = runBlocking { client().connect("test") }
        try {
            val (state, context) = liveTest(connection)
            val extension = TapExtension()
            val device = state.devices.getValue("device")
            assertFailsWith<AssertionError> {
                extension.interceptTestMethod(invocation { tapTest { throw AssertionError("boom") } }, stubInvocationContext(), context)
            }
            assertTrue(state.rootJob.isCancelled, "the failing test cancelled the root job")
            extension.interceptAfterEachMethod(invocation { tapTest { device.pressKey(Keys.BACK) } }, stubInvocationContext(), context)
            assertEquals(1, fakeDevices.pressKeyExecutes.get(), "cleanup ran on the devices")
            extension.afterEach(context)
        } finally {
            runBlocking { connection.close() }
        }
    }

    @Test
    fun `a failing lifecycle method captures artifacts and a skipped test does not`() {
        val connection = runBlocking { client().connect("test") }
        try {
            val (_, failed) = liveTest(connection) { IllegalStateException("@BeforeEach failed") }
            TapExtension().afterEach(failed)
            assertEquals(1, fakeDevices.screenshots.get(), "the failure was captured")

            val (_, skipped) = liveTest(connection) { org.opentest4j.TestAbortedException("assumption") }
            TapExtension().afterEach(skipped)
            assertEquals(1, fakeDevices.screenshots.get(), "a skipped test captures nothing")
        } finally {
            runBlocking { connection.close() }
        }
    }

    @Test
    fun `a failed test indexes captured files and collection errors in its run`() {
        val connection = runBlocking { client().connect("test") }
        try {
            val (_, context) = liveTest(connection) { IllegalStateException("original setup failure") }
            val run = RunRecords(java.nio.file.Files.createTempDirectory("tap-run-capture"))
            val recording = Recording(run, context.uniqueId, run.startTest(context.uniqueId))
            RunReports.bind(recording)
            try {
                TapExtension().afterEach(context)
            } finally {
                RunReports.unbind(recording)
            }
            val manifest = java.nio.file.Files.readString(run.directory.resolve("manifest.json"))
            assertTrue("screenshot" in manifest && "sha256" in manifest, manifest)
            assertTrue("logs" in manifest && "error_type" in manifest, manifest)
            assertEquals(1, fakeDevices.screenshots.get())
        } finally {
            runBlocking { connection.close() }
        }
    }

    @Test
    fun `assignSerials pins and keeps declaration order`() {
        val extension = TapExtension()
        val assignment =
            extension.assignSerials(
                listOf("sender", "receiver"),
                listOf(listOf("emulator-5554", "85e49002")),
                mapOf("receiver" to "85e49002"),
            )
        assertEquals("emulator-5554", assignment.getValue("sender"))
        assertEquals("85e49002", assignment.getValue("receiver"))
    }

    @Test
    fun `assignSerials rotates the unpinned devices by the start index`() {
        val extension = TapExtension()
        val serials = listOf("s1", "s2", "s3")
        assertEquals(listOf("s2", "s3", "s1"), extension.rotate(serials, 1))
        assertEquals(listOf("s1", "s2", "s3"), extension.rotate(serials, 3))
        assertEquals(listOf("s3", "s1", "s2"), extension.rotate(serials, -1))
        assertEquals("s3", extension.assignSerials(listOf("a"), listOf(serials), emptyMap(), start = 2).getValue("a"))
        // Pinned serials are taken out before rotating: "b" rotates over s1/s3 only.
        val pinned = extension.assignSerials(listOf("a", "b"), listOf(serials), mapOf("a" to "s2"), start = 1)
        assertEquals("s2", pinned.getValue("a"))
        assertEquals("s3", pinned.getValue("b"))
        // A free device goes before a held one, whatever the start.
        assertEquals(listOf("s3", "s2", "held"), extension.spread(listOf(listOf("s2", "s3"), listOf("held")), 1))
    }

    @Test
    fun `a single role moves past a busy device and waits only when all are busy`() =
        runBlocking<Unit> {
            val connection = client().connect("test")
            try {
                val extension = TapExtension()
                val config =
                    TapConfig(
                        serials = emptyList(),
                        artifactsDir = Path.of("build/tap-test-artifacts"),
                        acquireTimeout = 7.seconds,
                        pinnedRoles = emptyMap(),
                    )
                fakeDevices.busySerials.add("serial-aaa")
                val moved = tapScope { extension.openSingle(connection, "device", listOf("serial-aaa", "serial-bbb"), config) }
                assertEquals("serial-bbb", moved.getValue("device").serial)
                assertEquals(listOf("serial-aaa", "serial-bbb"), fakeDevices.opens.toList())
                assertEquals(listOf(0L, 0L), fakeDevices.waits.toList())
                tapScope { moved.getValue("device").detach() }

                fakeDevices.opens.clear()
                fakeDevices.waits.clear()
                fakeDevices.busySerials.add("serial-bbb")
                val waited = tapScope { extension.openSingle(connection, "device", listOf("serial-bbb", "serial-aaa"), config) }
                // Every device busy: the first candidate is attached again, now with the wait.
                assertEquals("serial-bbb", waited.getValue("device").serial)
                assertEquals(listOf("serial-bbb", "serial-aaa", "serial-bbb"), fakeDevices.opens.toList())
                assertEquals(listOf(0L, 0L, 7_000L), fakeDevices.waits.toList())
                tapScope { waited.getValue("device").detach() }

                // A quarantined device is moved past too; the one worth waiting for is the busy one.
                fakeDevices.busySerials.remove("serial-aaa")
                fakeDevices.quarantinedSerials.add("serial-aaa")
                val past = tapScope { extension.openSingle(connection, "device", listOf("serial-aaa", "serial-bbb"), config) }
                assertEquals("serial-bbb" to 7_000L, past.getValue("device").serial to fakeDevices.waits.last())
                tapScope { past.getValue("device").detach() }
                assertFailsWith<DeviceQuarantinedException> {
                    tapScope { extension.openSingle(connection, "device", listOf("serial-aaa", "serial-aaa"), config) }
                }
            } finally {
                connection.close()
            }
        }

    /** Minimal `ExtensionContext.Store` over a map (only `get`/`put`/`remove` are exercised). */
    private fun stubStore(backing: HashMap<Any, Any?>): ExtensionContext.Store =
        object : ExtensionContext.Store {
            @Suppress("UNCHECKED_CAST")
            override fun <V : Any?> get(
                key: Any?,
                requiredType: Class<V>?,
            ): V? = backing[key] as V?

            override fun get(key: Any?): Any? = backing[key]

            override fun put(
                key: Any?,
                value: Any?,
            ) {
                backing[key as Any] = value
            }

            override fun remove(key: Any?): Any? = backing.remove(key)

            @Suppress("UNCHECKED_CAST")
            override fun <V : Any?> remove(
                key: Any?,
                requiredType: Class<V>?,
            ): V? = backing.remove(key) as V?

            override fun <K : Any, V : Any> getOrComputeIfAbsent(
                key: K,
                defaultCreator: java.util.function.Function<K, V>,
            ): Any? = backing.getOrPut(key as Any) { defaultCreator.apply(key) as Any? }

            @Suppress("UNCHECKED_CAST")
            override fun <K : Any, V : Any> getOrComputeIfAbsent(
                key: K,
                defaultCreator: java.util.function.Function<K, V>,
                requiredType: Class<V>,
            ): V? = backing.getOrPut(key as Any) { defaultCreator.apply(key) as Any? } as V?
        }

    /** Minimal `ExtensionContext`: store, no execution exception, fixed class/method. */
    @Suppress("UNCHECKED_CAST")
    private fun stubInvocationContext(): org.junit.jupiter.api.extension.ReflectiveInvocationContext<Method> =
        Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(org.junit.jupiter.api.extension.ReflectiveInvocationContext::class.java),
        ) { _, method, _ -> throw UnsupportedOperationException(method.name) }
            as org.junit.jupiter.api.extension.ReflectiveInvocationContext<Method>

    private fun stubContext(
        store: ExtensionContext.Store,
        testClass: Class<*>,
        testMethod: Method,
        executionException: () -> Throwable? = { null },
    ): ExtensionContext =
        Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(ExtensionContext::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getStore" -> store
                "getExecutionException" -> java.util.Optional.ofNullable(executionException())
                "getRequiredTestMethod" -> testMethod
                "getRequiredTestClass" -> testClass
                "getDisplayName" -> "stub"
                "getUniqueId" -> "stub:${testClass.name}:${testMethod.name}"
                "toString" -> "stub-context"
                else -> throw UnsupportedOperationException(method.name)
            }
        } as ExtensionContext

    // --- Fakes ----------------------------------------------------------------------------------

    private class FakeConnections : ClientConnectionServiceGrpcKt.ClientConnectionServiceCoroutineImplBase() {
        override suspend fun connect(request: ConnectRequest): ConnectResponse =
            ConnectResponse.newBuilder().setClientConnectionId("conn-1").build()

        override fun observe(request: ObserveRequest): Flow<ObserveResponse> =
            flow {
                emit(ObserveResponse.newBuilder().setObserving(Observing.newBuilder().setClientConnectionId(request.clientConnectionId)).build())
                try {
                    awaitCancellation()
                } catch (_: CancellationException) {
                    throw CancellationException("attach dropped")
                }
            }

        override suspend fun disconnect(request: DisconnectRequest): DisconnectResponse = DisconnectResponse.getDefaultInstance()

        override suspend fun info(request: InfoRequest): InfoResponse = InfoResponse.newBuilder().setApiCompatibility(io.github.noamcohen48.tap.api.v1.TAP_API_COMPATIBILITY).build()
    }

    private class FakeDevices : DeviceServiceGrpcKt.DeviceServiceCoroutineImplBase() {
        override suspend fun listDevices(request: io.github.noamcohen48.tap.api.v1.ListDevicesRequest): io.github.noamcohen48.tap.api.v1.ListDevicesResponse =
            io.github.noamcohen48.tap.api.v1.ListDevicesResponse
                .getDefaultInstance()

        val opens = CopyOnWriteArrayList<String>()
        val closes = CopyOnWriteArrayList<String>()
        var quarantineSerial: String? = null

        /** The server's death record; `run` blocks of the end-of-test check add to it. */
        val deaths = CopyOnWriteArrayList<io.github.noamcohen48.tap.api.v1.AppDeath>()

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
        ): io.github.noamcohen48.tap.api.v1.ListAppDeathsResponse =
            io.github.noamcohen48.tap.api.v1.ListAppDeathsResponse
                .newBuilder()
                .addAllDeaths(if (request.sequenceOnly) emptyList() else deaths.filter { it.sequence > request.afterSequence })
                .setLastSequence(deaths.maxOfOrNull { it.sequence } ?: 0)
                .build()

        // Sibling-cancellation support: wait-Execute entry/cancellation plus a count of
        // accepted mutation Executes (pressKey), proving exactly-once under cancellation.
        val enteredWait = CompletableDeferred<Unit>()
        val cancelledWait = CompletableDeferred<Unit>()
        val pressKeyExecutes =
            java.util.concurrent.atomic
                .AtomicInteger(0)

        /** Serials that fail an attach with no wait as held by another session. */
        val busySerials = CopyOnWriteArrayList<String>()
        val quarantinedSerials = CopyOnWriteArrayList<String>()
        val waits = CopyOnWriteArrayList<Long>()

        override suspend fun attach(request: AttachRequest): AttachResponse {
            opens.add(request.serial)
            waits.add(request.leaseTimeoutMs)
            val reason =
                when {
                    request.serial in quarantinedSerials -> io.github.noamcohen48.tap.api.v1.FailureReason.FAILURE_REASON_DEVICE_QUARANTINED
                    request.serial in busySerials && !request.hasLeaseTimeoutMs() -> io.github.noamcohen48.tap.api.v1.FailureReason.FAILURE_REASON_DEVICE_BUSY
                    else -> null
                }
            if (reason != null) {
                val failure =
                    io.github.noamcohen48.tap.api.v1.Failure
                        .newBuilder()
                        .setReason(reason)
                        .setSerial(request.serial)
                        .build()
                val trailers = io.grpc.Metadata().apply { put(FAILURE_TRAILER, failure) }
                throw io.grpc.Status.FAILED_PRECONDITION
                    .withDescription("device ${request.serial} cannot be attached: $reason")
                    .asException(trailers)
            }
            return AttachResponse
                .newBuilder()
                .setAttachedDeviceId("sess-${request.serial}")
                .setSerial(request.serial)
                .setGeneration(1)
                .build()
        }

        val screenshots = java.util.concurrent.atomic.AtomicInteger()

        override suspend fun execute(request: ExecuteRequest): ExecuteResponse = ExecuteResponse.newBuilder().setResult(result(request)).build()

        private suspend fun result(request: ExecuteRequest): CommandResult {
            if (request.command.opCase == Command.OpCase.WAIT_VISIBLE) {
                // An accepted in-flight remote wait: signal entry, then park until caller
                // (sibling-failure) cancellation arrives; the test asserts the server saw
                // the cancel. Never completes normally.
                if (!enteredWait.isCompleted) enteredWait.complete(Unit)
                try {
                    withTimeout(30_000) { awaitCancellation() }
                    error("unreachable")
                } catch (cancelled: CancellationException) {
                    if (!cancelledWait.isCompleted) cancelledWait.complete(Unit)
                    throw cancelled
                }
            }
            if (request.command.opCase == Command.OpCase.PRESS_KEY) pressKeyExecutes.incrementAndGet()
            return CommandResult.getDefaultInstance()
        }

        override suspend fun detach(request: DetachRequest): DetachResponse {
            closes.add(request.attachedDeviceId)
            val quarantined = request.attachedDeviceId.endsWith(quarantineSerial ?: "@@none@@")
            return DetachResponse
                .newBuilder()
                .setClean(!quarantined)
                .apply { if (quarantined) setDetail("serial-bbb quarantined: driver would not die") }
                .build()
        }

        override suspend fun screenshot(request: io.github.noamcohen48.tap.api.v1.ScreenshotRequest): io.github.noamcohen48.tap.api.v1.ScreenshotResponse {
            screenshots.incrementAndGet()
            return io.github.noamcohen48.tap.api.v1.ScreenshotResponse
                .getDefaultInstance()
        }

        override suspend fun driverLog(request: io.github.noamcohen48.tap.api.v1.DriverLogRequest): io.github.noamcohen48.tap.api.v1.DriverLogResponse =
            io.github.noamcohen48.tap.api.v1.DriverLogResponse
                .getDefaultInstance()
    }
}

/** An expression-bodied test shape whose last statement is non-Unit (never invoked). */
private class BridgeShapes {
    @Suppress("unused")
    fun expressionBodied() = tapTest { 40 + 2 }
}
