package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.FailureReason
import io.grpc.Status
import io.grpc.StatusRuntimeException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test

class DeviceLifecycleTest : TapClientFixture() {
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
}
