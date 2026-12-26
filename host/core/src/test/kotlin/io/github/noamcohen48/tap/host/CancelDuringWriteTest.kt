package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.DeviceEventType
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.Frame
import io.github.noamcohen48.tap.protocol.FrameType
import io.github.noamcohen48.tap.protocol.Requests
import io.github.noamcohen48.tap.protocol.Responses
import io.github.noamcohen48.tap.protocol.Selectors
import io.github.noamcohen48.tap.protocol.ok
import io.github.noamcohen48.tap.wire.v1.DeviceEventFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A caller cancelled between the first byte of its frame and the moment the client sees the write end. */
class CancelDuringWriteTest {
    private val selector = Selectors.text("hello")

    private class Fixture(
        val driver: FakeDriverServer,
        val hooks: TestTransportHooks,
        val client: DriverClient,
    )

    private fun withClient(
        responseBudgetPaddingMs: Long = DEFAULT_RESPONSE_BUDGET_PADDING_MS,
        block: suspend Fixture.(CoroutineScope) -> Unit,
    ) = runBlocking<Unit> {
        val secret = ByteArray(32).also(SecureRandom()::nextBytes)
        FakeDriverServer("session-1", 7, secret).use { driver ->
            val hooks = TestTransportHooks()
            val client =
                DriverClient.connect(
                    driver.port,
                    "session-1",
                    7,
                    secret,
                    heartbeatIntervalMs = 0,
                    responseBudgetPaddingMs = responseBudgetPaddingMs,
                    hooks = hooks,
                )
            try {
                supervisorScope { Fixture(driver, hooks, client).block(this) }
            } finally {
                client.close()
            }
        }
    }

    /**
     * Runs [send], cancels it once its frame reached the driver while the writer has not returned
     * yet, and gives back that frame. [send] must end with its own cancellation.
     */
    private suspend fun Fixture.cancelOnceTheBytesAreOut(
        scope: CoroutineScope,
        send: suspend () -> Unit,
    ): Frame {
        val releaseWriter = CountDownLatch(1)
        hooks.onAfterPhysicalWrite = { check(releaseWriter.await(5, TimeUnit.SECONDS)) }
        try {
            val sending: Deferred<Unit> = scope.async(Dispatchers.IO) { send() }
            val frame = withContext(Dispatchers.IO) { driver.nextFrame() }
            sending.cancel(CancellationException("original cancellation"))
            hooks.onAfterPhysicalWrite = null
            releaseWriter.countDown()
            val thrown = assertFailsWith<CancellationException> { withTimeout(2_000) { sending.await() } }
            assertEquals("original cancellation", thrown.message)
            return frame
        } finally {
            releaseWriter.countDown()
        }
    }

    private suspend fun Fixture.assertNextCommandWorks(scope: CoroutineScope) {
        val next = scope.async(Dispatchers.IO) { client.execute(Requests.health()) }
        val frame = withContext(Dispatchers.IO) { driver.nextFrame() }
        assertEquals(FrameType.REQUEST, frame.type)
        driver.respond(frame.requestId, Responses.done(1))
        assertTrue(withTimeout(2_000) { next.await() }.ok)
        assertFalse(client.isPoisoned)
    }

    @Test
    fun aRequestThatWasSentIsCancelledAndTheConnectionLives() =
        withClient { scope ->
            val request = cancelOnceTheBytesAreOut(scope) { client.submit(Commands.tap(selector)) }
            assertEquals(FrameType.REQUEST, request.type)
            val cancel = driver.nextFrame()
            assertEquals(FrameType.CANCEL to request.requestId, cancel.type to cancel.requestId)
            assertFalse(client.isPoisoned)
            // The late terminal response is still expected: an unknown ID would poison.
            driver.respond(request.requestId, Responses.failure(ErrorCode.ERR_CANCELLED, durationMs = 1))
            assertNextCommandWorks(scope)
        }

    @Test
    fun anAbandonedRequestTheDriverNeverAnswersStillEndsWithItsBudget() =
        withClient(responseBudgetPaddingMs = 100) { scope ->
            cancelOnceTheBytesAreOut(scope) { client.submit(Commands.tap(selector), timeoutMs = 100) }
            assertEquals(FrameType.CANCEL, driver.nextFrame().type)
            withTimeout(5_000) { while (!client.isPoisoned) delay(10) }
            assertEquals("No terminal response within 200 ms", client.poisonCause?.message)
        }

    @Test
    fun anAbandonedCaptureStillHoldsTheNextCommandBack() =
        withClient { scope ->
            val capture = cancelOnceTheBytesAreOut(scope) { client.submitEvidence(afterRequestId = 0, image = false) }
            assertEquals(FrameType.CANCEL, driver.nextFrame().type)
            val next = scope.async(Dispatchers.IO) { client.submit(Commands.exists(selector)) }
            delay(150)
            assertFalse(next.isCompleted, "a command would pay for the capture out of its own budget")
            driver.respond(capture.requestId, Responses.failure(ErrorCode.ERR_CANCELLED, durationMs = 1))
            withTimeout(2_000) { next.await() }
        }

    @Test
    fun aPingThatWasSentDoesNotEndTheConnection() =
        withClient { scope ->
            assertEquals(FrameType.PING, cancelOnceTheBytesAreOut(scope) { client.ping() }.type)
            driver.pong()
            assertNextCommandWorks(scope)
        }

    @Test
    fun anEventSubscriptionNobodyGotIsTakenBack() =
        withClient { scope ->
            val filter =
                cancelOnceTheBytesAreOut(scope) { client.events.subscribe(setOf(DeviceEventType.DEVICE_EVENT_TOAST)) }
            assertEquals(1, DeviceEventFilter.parseFrom(filter.payload).typesCount)
            val undone = driver.nextFrame()
            assertEquals(FrameType.EVENT_FILTER, undone.type)
            assertEquals(0, DeviceEventFilter.parseFrom(undone.payload).typesCount)
            assertNextCommandWorks(scope)
        }

    @Test
    fun aWriteThatNeverFinishesEndsTheConnectionSoon() =
        withClient { scope ->
            val entered = CompletableDeferred<Unit>()
            // Like a blocked socket write: cancelling the writer does not end it.
            val unblock = CountDownLatch(1)
            hooks.onPhysicalWrite = {
                entered.complete(Unit)
                unblock.await(10, TimeUnit.SECONDS)
            }
            try {
                val outcome = CompletableDeferred<Throwable?>()
                val sending =
                    scope.async(Dispatchers.IO) {
                        outcome.complete(runCatching { client.submit(Commands.tap(selector)) }.exceptionOrNull())
                    }
                withTimeout(2_000) { entered.await() }
                sending.cancel()
                val failure = withTimeout(CANCELLED_WRITE_GRACE_MS + WRITE_REAP_TIMEOUT_MS + 1_500) { outcome.await() }
                assertTrue(failure is CommandTransportException, "a write that may be half sent threw $failure")
                assertEquals(ErrorCode.ERR_INDETERMINATE, failure.code)
                assertTrue(client.isPoisoned)
            } finally {
                hooks.onPhysicalWrite = null
                unblock.countDown()
            }
        }
}
