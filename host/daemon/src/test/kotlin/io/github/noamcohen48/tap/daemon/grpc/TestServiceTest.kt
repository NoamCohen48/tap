package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.Activity
import io.github.noamcohen48.tap.api.v1.BeginTestRequest
import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.Done
import io.github.noamcohen48.tap.api.v1.EndTestRequest
import io.github.noamcohen48.tap.api.v1.EventsRequest
import io.github.noamcohen48.tap.api.v1.LoggedEvent
import io.github.noamcohen48.tap.api.v1.SourceLocation
import io.github.noamcohen48.tap.api.v1.SourceStack
import io.github.noamcohen48.tap.api.v1.TestFailure
import io.github.noamcohen48.tap.api.v1.TestIdentity
import io.github.noamcohen48.tap.api.v1.TestOutcome
import io.github.noamcohen48.tap.api.v1.WatchRequest
import io.github.noamcohen48.tap.host.Adb
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.Selectors
import io.grpc.Status
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TestServiceTest {
    private val login = Selectors.resource("login")

    private suspend fun AttachedHarness.begin(id: String): String =
        tests
            .beginTest(
                BeginTestRequest
                    .newBuilder()
                    .setClientConnectionId(connectionId)
                    .addAttachedDeviceIds(attached.id)
                    .setTest(TestIdentity.newBuilder().setId(id).setProject("/work/shop"))
                    .build(),
            ).testAttemptId

    private suspend fun AttachedHarness.end(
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

    private suspend fun AttachedHarness.activities(): List<Activity> = watch.watch(WatchRequest.getDefaultInstance()).first().activitiesList

    private suspend fun AttachedHarness.logged(): List<LoggedEvent> =
        connections.events(EventsRequest.newBuilder().setClientConnectionId(connectionId).build()).eventsList

    @Test
    fun `calls between begin and end carry the test, the lines that made them and what they read`(): Unit =
        runBlocking {
            AttachedHarness.with(Adb("fake-adb")) {
                val source =
                    SourceStack
                        .newBuilder()
                        .addFrames(SourceLocation.newBuilder().setFile("pages/login.py").setLine(12).setFunction("sign_in"))
                        .addFrames(SourceLocation.newBuilder().setFile("tests/test_login.py").setLine(7).setFunction("test_login"))
                        .build()
                execute(Commands.tap(login), CommandResult.newBuilder().setDone(Done.getDefaultInstance()))
                val attempt = begin("tests/test_login.py::test_login")
                execute(Commands.tap(login), CommandResult.newBuilder().setDone(Done.getDefaultInstance()), source = source)
                execute(Commands.exists(login), CommandResult.newBuilder().setBool(false))
                assertTrue(end(attempt, TestOutcome.TEST_OUTCOME_FAILED, TestFailure.newBuilder().setType("AssertionError").setMessage("no login").build()))
                execute(Commands.count(login), CommandResult.newBuilder().setCount(3))

                val (before, tap, exists, after) = logged()
                assertEquals(listOf("", attempt, attempt, ""), listOf(before, tap, exists, after).map { it.testAttemptId })
                assertEquals(source.framesList, tap.sourceList)
                assertFalse(tap.hasResult())
                assertEquals("false", exists.result)
                assertTrue(exists.sourceList.isEmpty())
                assertEquals("3", after.result)

                val seen = activities()
                val started = seen.single { it.hasTestStarted() }.testStarted
                assertEquals("tests/test_login.py::test_login", started.test.id)
                assertEquals(listOf(AttachedHarness.SERIAL), started.serialsList)
                assertEquals(listOf(attached.id), started.attachedDeviceIdsList)
                val finished = seen.single { it.hasTestFinished() }.testFinished
                assertEquals(attempt, finished.testAttemptId)
                assertEquals(TestOutcome.TEST_OUTCOME_FAILED, finished.outcome)
                assertEquals("no login", finished.failure.message)
            }
        }

    @Test
    fun `a test ends once, and as incomplete when nobody says how`(): Unit =
        runBlocking {
            AttachedHarness.with(Adb("fake-adb")) {
                val first = begin("a")
                val second = begin("b")
                assertFalse(end(first, TestOutcome.TEST_OUTCOME_PASSED))
                assertTrue(end(second, TestOutcome.TEST_OUTCOME_PASSED))
                assertFalse(end(second, TestOutcome.TEST_OUTCOME_FAILED))
                val third = begin("c")
                daemon.disconnectClient(connectionId, "gone")
                val finished = activities().filter { it.hasTestFinished() }.map { it.testFinished.testAttemptId to it.testFinished.outcome }
                assertEquals(
                    listOf(
                        first to TestOutcome.TEST_OUTCOME_INCOMPLETE,
                        second to TestOutcome.TEST_OUTCOME_PASSED,
                        third to TestOutcome.TEST_OUTCOME_INCOMPLETE,
                    ),
                    finished,
                )
            }
        }

    @Test
    fun `malformed reports are refused before anything runs`(): Unit =
        runBlocking {
            AttachedHarness.with(Adb("fake-adb")) {
                suspend fun refused(block: suspend () -> Unit) = assertEquals(Status.Code.INVALID_ARGUMENT, Status.fromThrowable(assertFails { block() }).code)
                refused { begin("") }
                val attempt = begin("a")
                refused { end(attempt, TestOutcome.TEST_OUTCOME_INCOMPLETE) }
                val absent = SourceStack.newBuilder().addFrames(SourceLocation.newBuilder().setFile("a.py")).build()
                refused {
                    tests
                        .withInterceptors(
                            io.grpc.stub.MetadataUtils.newAttachHeadersInterceptor(
                                io.grpc.Metadata().apply { put(SourceInterceptor.HEADER, absent.toByteArray()) },
                            ),
                        ).endTest(EndTestRequest.getDefaultInstance())
                }
            }
        }
}
