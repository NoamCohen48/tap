package io.github.noamcohen48.tap.daemon.core

import io.github.noamcohen48.tap.api.v1.Activity
import io.github.noamcohen48.tap.api.v1.TestFailure
import io.github.noamcohen48.tap.api.v1.TestFinished
import io.github.noamcohen48.tap.api.v1.TestIdentity
import io.github.noamcohen48.tap.api.v1.TestOutcome
import io.github.noamcohen48.tap.api.v1.TestStarted
import java.util.UUID

/**
 * The tests runners said are using devices (`test.proto`). Each marks its devices
 * ([AttachedDevice.testAttemptId]), so their calls carry the attempt, and is published in [activity].
 * A test ends once: when its runner says so, or as INCOMPLETE when its connection ends or its device
 * goes to another test. Nothing here decides a result.
 */
internal class RunningTests(
    private val activity: ActivityLog,
) {
    private class Attempt(
        val id: String,
        val connectionId: String,
        val test: TestIdentity,
        val devices: List<AttachedDevice>,
    )

    private val attempts = LinkedHashMap<String, Attempt>()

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
        attempt.devices.forEach { if (it.testAttemptId == attemptId) it.testAttemptId = null }
        val finished = TestFinished.newBuilder().setTestAttemptId(attemptId).setTest(attempt.test).setOutcome(outcome)
        failure?.let(finished::setFailure)
        activity.append(Activity.newBuilder().setClientConnectionId(connectionId).setTestFinished(finished))
        return true
    }

    /** The connection is gone, and so is whoever could have said how its tests ended. */
    @Synchronized
    fun connectionClosed(connectionId: String) {
        attempts.values.filter { it.connectionId == connectionId }.forEach { end(connectionId, it.id, TestOutcome.TEST_OUTCOME_INCOMPLETE, null) }
    }
}
