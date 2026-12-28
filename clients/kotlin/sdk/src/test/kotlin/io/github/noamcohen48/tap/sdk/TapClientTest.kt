package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.FailureReason
import io.grpc.ClientCall
import io.grpc.ManagedChannel
import io.grpc.MethodDescriptor
import io.grpc.Status
import io.grpc.StatusRuntimeException
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Test

/** Connections, attachments and the teardown of channel and process, on the fakes of [TapClientFixture]. */
class TapClientTest : TapClientFixture() {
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
            fakeConnections.observeMode = FakeClientConnectionService.ObserveMode.EMPTY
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
            fakeConnections.observeMode = FakeClientConnectionService.ObserveMode.ERROR_BEFORE_FIRST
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
            fakeConnections.observeMode = FakeClientConnectionService.ObserveMode.STUBBORN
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
            Files.writeString(Files.createDirectories(DaemonDiscovery.serverDir(dir)).resolve("daemon.json"), "{\"port\":1}")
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
            Files.writeString(Files.createDirectories(DaemonDiscovery.serverDir(deadDir)).resolve("daemon.json"), "{\"port\":2}")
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
            Files.writeString(Files.createDirectories(DaemonDiscovery.serverDir(timeoutDir)).resolve("daemon.json"), "{\"port\":3}")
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
            Files.writeString(Files.createDirectories(DaemonDiscovery.serverDir(dir)).resolve("daemon.json"), "{\"port\":1}")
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
