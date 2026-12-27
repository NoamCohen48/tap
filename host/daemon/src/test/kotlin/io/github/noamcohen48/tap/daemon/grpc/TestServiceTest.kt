package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.Activity
import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.Done
import io.github.noamcohen48.tap.api.v1.EndTestRequest
import io.github.noamcohen48.tap.api.v1.EventsRequest
import io.github.noamcohen48.tap.api.v1.LoggedEvent
import io.github.noamcohen48.tap.api.v1.SaveTestRequest
import io.github.noamcohen48.tap.api.v1.SourceExcerpt
import io.github.noamcohen48.tap.api.v1.SourceLocation
import io.github.noamcohen48.tap.api.v1.SourceStack
import io.github.noamcohen48.tap.api.v1.TestFailure
import io.github.noamcohen48.tap.api.v1.TestOutcome
import io.github.noamcohen48.tap.api.v1.WatchRequest
import io.github.noamcohen48.tap.daemon.core.EvidenceRules
import io.github.noamcohen48.tap.daemon.core.TestRecords
import io.github.noamcohen48.tap.host.Adb
import io.github.noamcohen48.tap.host.AdbLogcat
import io.github.noamcohen48.tap.host.AdbPackages
import io.github.noamcohen48.tap.host.FakeProcess
import io.github.noamcohen48.tap.host.LogcatLine
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.Selectors
import io.grpc.Status
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking

class TestServiceTest {
    private val login = Selectors.resource("login")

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

    private fun line(
        message: String,
        uid: Int = SHOP,
    ) = LogcatLine(System.currentTimeMillis(), uid, 10, 11, 'D', "Shop", message)

    @Test
    fun `a saved test holds its own calls, its apps' log and what the runner knows, without secrets`(): Unit =
        runBlocking {
            val adb =
                object : Adb("fake-adb") {
                    override val log =
                        object : AdbLogcat(this) {
                            override fun start(
                                serial: String,
                                since: String?,
                            ): Process = FakeProcess(exitDelayMs = FakeProcess.NEVER, blockingStdout = true, stdoutEndsOnDestroy = true)
                        }

                    override val packages =
                        object : AdbPackages(this) {
                            override suspend fun packageUids(serial: String): Map<String, Int> = mapOf("com.shop" to SHOP, "com.bank" to OTHER)
                        }
                }
            AttachedHarness.with(adb, captureLogs = true, evidence = EvidenceRules.OFF.copy(packages = setOf("com.shop"))) {
                val log = attached.logs!!
                execute(Commands.exists(login), CommandResult.newBuilder().setBool(true))
                log.line(line("too early"))
                delay(5)
                val attempt = begin("tests/test_pay.py::test_pay")
                attached.eventRedactor.literal("hunter2-pin")
                execute(Commands.tap(login), CommandResult.newBuilder().setDone(Done.getDefaultInstance()))
                log.line(line("pays with hunter2-pin"))
                log.line(line("balance 12", uid = OTHER))
                val failure = TestFailure.newBuilder().setType("AssertionError").setMessage("not paid")
                assertEquals(Status.Code.FAILED_PRECONDITION, code { save(attempt) })
                end(attempt, TestOutcome.TEST_OUTCOME_FAILED, failure.build())
                delay(5)
                execute(Commands.count(login), CommandResult.newBuilder().setCount(3))
                log.line(line("too late"))

                val asKnown = save(attempt)
                assertEquals("tests/test_pay.py::test_pay", asKnown.test.id)
                assertEquals(TestOutcome.TEST_OUTCOME_FAILED to "not paid", asKnown.outcome to asKnown.failure.message)
                assertEquals(listOf(attempt), asKnown.callsList.map { it.testAttemptId })
                assertEquals(listOf(AttachedHarness.SERIAL), asKnown.devicesList.map { it.serial })
                assertEquals(listOf("pays with <redacted>"), asKnown.logList.filter { it.hasLine() }.map { it.line.message })
                assertEquals(AttachedHarness.SERIAL, asKnown.logSerialsMap[asKnown.logList.first { it.hasLine() }.sourceId])

                val told =
                    save(attempt) {
                        outcome = TestOutcome.TEST_OUTCOME_FAILED
                        setFailure(TestFailure.newBuilder().setType("CleanupError").setMessage("hunter2-pin is left"))
                        failureText = "Traceback: hunter2-pin"
                        addSources(SourceExcerpt.newBuilder().setFile("tests/test_pay.py").setFirstLine(3).setText("pay(\"hunter2-pin\")"))
                    }
                assertEquals("<redacted> is left", told.failure.message)
                assertEquals("Traceback: <redacted>", told.failureText)
                assertEquals("pay(\"<redacted>\")", told.getSources(0).text)

                assertFalse(save(attempt) { outcome = TestOutcome.TEST_OUTCOME_PASSED }.hasFailure())
                // The history outlives the connection, and so does the file.
                daemon.disconnectClient(connectionId, "done")
                assertEquals(1, save(attempt).callsCount)
            }
        }

    @Test
    fun `a failure's message is published without what the test hid`(): Unit =
        runBlocking {
            AttachedHarness.with(Adb("fake-adb")) {
                val attempt = begin("a")
                attached.eventRedactor.literal("hunter2-pin")
                end(attempt, TestOutcome.TEST_OUTCOME_FAILED, TestFailure.newBuilder().setMessage("expected hunter2-pin").build())
                val finished = daemon.activity.subscribe(0).backlog.last { it.hasTestFinished() }.testFinished
                assertEquals("expected <redacted>", finished.failure.message)
            }
        }

    @Test
    fun `a secret at the place where a failure is cut is hidden whole`(): Unit =
        runBlocking {
            AttachedHarness.with(Adb("fake-adb")) {
                val attempt = begin("a")
                attached.eventRedactor.literal("hunter2-pin")
                val message = "x".repeat(8_192 - 7) + "hunter2-pin"
                end(attempt, TestOutcome.TEST_OUTCOME_FAILED, TestFailure.newBuilder().setMessage(message).build())
                val finished = daemon.activity.subscribe(0).backlog.last { it.hasTestFinished() }.testFinished
                assertFalse("hunter2" in finished.failure.message)
                assertEquals(8_192, finished.failure.message.length)
                val saved =
                    save(attempt) {
                        setFailure(TestFailure.newBuilder().setMessage(message))
                        // Cut at its start: the last characters are kept.
                        failureText = "hunter2-pin" + "y".repeat(TestRecords.MAX_FAILURE_CHARS - 4)
                    }
                assertFalse("hunter2" in saved.failure.message)
                assertEquals("ted>" + "y".repeat(TestRecords.MAX_FAILURE_CHARS - 4), saved.failureText)
            }
        }

    @Test
    fun `a file is saved only of a known test, by a daemon that has the viewer`(): Unit =
        runBlocking {
            AttachedHarness.with(Adb("fake-adb")) {
                assertEquals(Status.Code.NOT_FOUND, code { save("absent") })
                val attempt = begin("a")
                end(attempt, TestOutcome.TEST_OUTCOME_PASSED)
                assertEquals(Status.Code.INVALID_ARGUMENT, code { save(attempt) { addSources(SourceExcerpt.newBuilder().setFile("a.py")) } })
                assertTrue("The device log is left out: the test named no app" in save(attempt).omittedList)
                val without = TestService(daemon) { null }
                val request = SaveTestRequest.newBuilder().setTestAttemptId(attempt).build()
                val refused = Status.fromThrowable(assertFails { without.saveTest(request).toList() })
                assertEquals(Status.Code.FAILED_PRECONDITION, refused.code)
                assertTrue("web/run" in refused.description!!)
            }
        }

    private suspend fun code(block: suspend () -> Unit): Status.Code = Status.fromThrowable(assertFails { block() }).code

    private companion object {
        const val SHOP = 10_100
        const val OTHER = 10_200
    }
}
