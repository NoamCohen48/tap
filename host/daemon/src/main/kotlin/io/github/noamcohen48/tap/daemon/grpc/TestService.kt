package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.BeginTestRequest
import io.github.noamcohen48.tap.api.v1.BeginTestResponse
import io.github.noamcohen48.tap.api.v1.EndTestRequest
import io.github.noamcohen48.tap.api.v1.EndTestResponse
import io.github.noamcohen48.tap.api.v1.TestOutcome
import io.github.noamcohen48.tap.api.v1.TestServiceGrpcKt
import io.github.noamcohen48.tap.daemon.core.TapDaemon

/** Which calls belong to which test (`test.proto`). It runs no tests and decides no results. */
class TestService(
    private val daemon: TapDaemon,
) : TestServiceGrpcKt.TestServiceCoroutineImplBase() {
    override suspend fun beginTest(request: BeginTestRequest): BeginTestResponse =
        reply {
            argument(request.test.id.length in 1..MAX_ID_CHARS) { "test.id must be 1 to $MAX_ID_CHARS characters" }
            argument(request.attachedDeviceIdsCount > 0) { "attached_device_ids is required" }
            // The driver need not work: a test that finds it broken still began.
            val devices = request.attachedDeviceIdsList.distinct().map { daemon.attachedDevice(it, request.clientConnectionId, requireDriver = false) }
            BeginTestResponse.newBuilder().setTestAttemptId(daemon.tests.begin(request.clientConnectionId, request.test, devices)).build()
        }

    override suspend fun endTest(request: EndTestRequest): EndTestResponse =
        reply {
            argument(request.testAttemptId.isNotBlank()) { "test_attempt_id is required" }
            argument(request.outcome in REPORTED) { "outcome must be PASSED, FAILED or SKIPPED" }
            argument(request.failure.sourceCount <= SourceInterceptor.MAX_FRAMES && request.failure.sourceList.all(SourceInterceptor::valid)) {
                "failure.source must be at most ${SourceInterceptor.MAX_FRAMES} frames"
            }
            val failure =
                if (request.hasFailure()) {
                    request.failure
                        .toBuilder()
                        .setType(request.failure.type.take(MAX_TYPE_CHARS))
                        .setMessage(request.failure.message.take(MAX_MESSAGE_CHARS))
                        .build()
                } else {
                    null
                }
            EndTestResponse.newBuilder().setEnded(daemon.tests.end(request.clientConnectionId, request.testAttemptId, request.outcome, failure)).build()
        }

    private companion object {
        const val MAX_ID_CHARS = 2_048
        const val MAX_TYPE_CHARS = 256
        const val MAX_MESSAGE_CHARS = 8_192
        val REPORTED = setOf(TestOutcome.TEST_OUTCOME_PASSED, TestOutcome.TEST_OUTCOME_FAILED, TestOutcome.TEST_OUTCOME_SKIPPED)
    }
}
