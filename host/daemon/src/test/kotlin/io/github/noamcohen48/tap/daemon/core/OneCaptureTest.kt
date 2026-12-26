package io.github.noamcohen48.tap.daemon.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield

class OneCaptureTest {
    private val ended = mutableListOf<String>()
    private val capture = OneCapture<String>("d1", "a system trace", { ended += it }, ::IllegalStateException)

    @Test
    fun `one runs at a time and the next may start once it was stopped`() =
        runBlocking<Unit> {
            capture.start { "first" }
            assertTrue("already running" in assertFailsWith<IllegalStateException> { capture.start { "second" } }.message!!)
            assertEquals("result of first", capture.stop { "result of $it" })
            assertEquals("no system trace is running on attached device d1", assertFailsWith<IllegalStateException> { capture.stop { } }.message)
            capture.start { "third" }
            assertEquals(listOf("first"), ended)
        }

    @Test
    fun `it is ended when its result cannot be taken or the caller goes away`() =
        runBlocking<Unit> {
            capture.start { "failed" }
            assertFailsWith<IllegalArgumentException> { capture.stop { throw IllegalArgumentException() } }
            capture.start { "cancelled" }
            val taking = CompletableDeferred<Unit>()
            val stopping =
                launch {
                    capture.stop {
                        taking.complete(Unit)
                        awaitCancellation()
                    }
                }
            taking.await()
            stopping.cancelAndJoin()
            assertEquals(listOf("failed", "cancelled"), ended)
        }

    @Test
    fun `a detach ends the running one, and one that was still starting`() =
        runBlocking<Unit> {
            val started = CompletableDeferred<Unit>()
            val starting = async { runCatching { capture.start { started.await().let { "late" } } } }
            yield()
            capture.close()
            started.complete(Unit)
            assertTrue("detaching" in starting.await().exceptionOrNull()!!.message!!)
            assertEquals(listOf("late"), ended)
            assertFailsWith<IllegalStateException> { capture.start { "never" } }

            val other = OneCapture<String>("d2", "an app profile", { ended += it }, ::IllegalStateException)
            other.start { "running" }
            other.close()
            other.close()
            assertEquals(listOf("late", "running"), ended)
        }
}
