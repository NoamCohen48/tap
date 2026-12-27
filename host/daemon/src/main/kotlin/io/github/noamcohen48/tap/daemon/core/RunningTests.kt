package io.github.noamcohen48.tap.daemon.core

import io.github.noamcohen48.tap.api.v1.Activity
import io.github.noamcohen48.tap.api.v1.TestFailure
import io.github.noamcohen48.tap.api.v1.TestFinished
import io.github.noamcohen48.tap.api.v1.TestIdentity
import io.github.noamcohen48.tap.api.v1.TestOutcome
import io.github.noamcohen48.tap.api.v1.TestStarted
import java.util.UUID

/** No test with this id: NOT_FOUND. */
class UnknownTestException(
    id: String,
) : NoSuchElementException("No test $id: this daemon did not see it end, or has seen too many since")

/** What is remembered of a test that ended: enough to find its history, and no device. */
internal class EndedTest(
    val id: String,
    val connectionId: String,
    val test: TestIdentity,
    val deviceIds: Set<String>,
    val serials: List<String>,
    val startedAtMs: Long,
    val endedAtMs: Long,
    val outcome: TestOutcome,
    failure: TestFailure?,
    /** The apps whose screens its devices kept ([EvidenceRules.packages]). */
    val packages: Set<String>,
    private val redactors: List<LogRedactor>,
) {
    val failure: TestFailure? = failure?.let(::redact)

    /** [text] without the secrets the test's devices know. */
    fun redact(text: String): String = LogRedactor.redact(text, redactors)

    /** [failure] with its message masked, and only then cut to its limit: a secret cut in two is not recognized. */
    fun redact(failure: TestFailure): TestFailure = failure.toBuilder().setMessage(redact(failure.message).take(MAX_MESSAGE_CHARS)).build()

    private companion object {
        const val MAX_MESSAGE_CHARS = 8_192
    }
}

/**
 * The tests runners said are using devices (`test.proto`). Each marks its devices
 * ([AttachedDevice.testAttemptId]), so their calls carry the attempt, and is published in [activity].
 * A test ends once: when its runner says so, or as INCOMPLETE when its connection ends or its device
 * goes to another test. Nothing here decides a result. The newest [REMEMBERED] that ended are
 * remembered for [TestRecords].
 */
internal class RunningTests(
    private val activity: ActivityLog,
) {
    private class Attempt(
        val id: String,
        val connectionId: String,
        val test: TestIdentity,
        val devices: List<AttachedDevice>,
    ) {
        val startedAtMs = System.currentTimeMillis()
        val packages = devices.flatMapTo(HashSet()) { it.evidenceRules.packages }
    }

    private val attempts = LinkedHashMap<String, Attempt>()
    private val ended =
        object : LinkedHashMap<String, EndedTest>() {
            override fun removeEldestEntry(eldest: Map.Entry<String, EndedTest>) = size > REMEMBERED
        }

    /** The test [attemptId], which must have ended. */
    @Synchronized
    fun ended(attemptId: String): EndedTest {
        if (attemptId in attempts) throw DaemonPreconditionException("The test still runs: end it first")
        return ended[attemptId] ?: throw UnknownTestException(attemptId)
    }

    @Synchronized
    fun begin(
        connectionId: String,
        test: TestIdentity,
        devices: List<AttachedDevice>,
    ): String {
        devices.mapNotNull { it.testAttemptId }.distinct().forEach { end(connectionId, it, TestOutcome.TEST_OUTCOME_INCOMPLETE, null) }
        val attempt = Attempt(UUID.randomUUID().toString(), connectionId, test, devices)
        attempts[attempt.id] = attempt
        devices.forEach { it.testAttemptId = attempt.id }
        activity.append(
            Activity.newBuilder().setClientConnectionId(connectionId).setTestStarted(
                TestStarted
                    .newBuilder()
                    .setTestAttemptId(attempt.id)
                    .setTest(test)
                    .addAllAttachedDeviceIds(devices.map { it.id })
                    .addAllSerials(devices.map { it.deviceSession.serial }),
            ),
        )
        return attempt.id
    }

    /** False when [attemptId] is not a running test of [connectionId]. */
    @Synchronized
    fun end(
        connectionId: String,
        attemptId: String,
        outcome: TestOutcome,
        failure: TestFailure?,
    ): Boolean {
        val attempt = attempts[attemptId]?.takeIf { it.connectionId == connectionId } ?: return false
        attempts.remove(attemptId)
        val redactors = attempt.devices.map { it.eventRedactor.copy() }
        attempt.devices.forEach { if (it.testAttemptId == attemptId) it.testAttemptId = null }
        val end =
            EndedTest(
                attemptId,
                connectionId,
                attempt.test,
                attempt.devices.mapTo(HashSet()) { it.id },
                attempt.devices.map { it.deviceSession.serial },
                attempt.startedAtMs,
                System.currentTimeMillis(),
                outcome,
                failure,
                attempt.devices.flatMapTo(attempt.packages) { it.evidenceRules.packages },
                redactors,
            )
        ended[attemptId] = end
        val finished = TestFinished.newBuilder().setTestAttemptId(attemptId).setTest(attempt.test).setOutcome(outcome)
        // A client's message can quote what a test typed: activity readers get it without the secrets.
        end.failure?.let(finished::setFailure)
        activity.append(Activity.newBuilder().setClientConnectionId(connectionId).setTestFinished(finished))
        return true
    }

    /** The connection is gone, and so is whoever could have said how its tests ended. */
    @Synchronized
    fun connectionClosed(connectionId: String) {
        attempts.values.filter { it.connectionId == connectionId }.forEach { end(connectionId, it.id, TestOutcome.TEST_OUTCOME_INCOMPLETE, null) }
    }

    private companion object {
        const val REMEMBERED = 500
    }
}
