package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.BeginTestRequest
import io.github.noamcohen48.tap.api.v1.BeginTestResponse
import io.github.noamcohen48.tap.api.v1.EndTestRequest
import io.github.noamcohen48.tap.api.v1.EndTestResponse
import io.github.noamcohen48.tap.api.v1.SaveTestRequest
import io.github.noamcohen48.tap.api.v1.SaveTestResponse
import io.github.noamcohen48.tap.api.v1.TestFailure
import io.github.noamcohen48.tap.api.v1.TestOutcome
import io.github.noamcohen48.tap.api.v1.TestServiceGrpcKt
import io.github.noamcohen48.tap.daemon.core.DaemonPreconditionException
import io.github.noamcohen48.tap.daemon.core.HistoryReader
import io.github.noamcohen48.tap.daemon.core.TapDaemon
import io.github.noamcohen48.tap.daemon.core.TestFile
import io.github.noamcohen48.tap.daemon.core.TestRecords
import io.github.noamcohen48.tap.daemon.core.UnknownClientConnectionException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

/** Which calls belong to which test (`test.proto`). It runs no tests and decides no results. */
class TestService internal constructor(
    private val daemon: TapDaemon,
    viewer: () -> TestFile?,
) : TestServiceGrpcKt.TestServiceCoroutineImplBase() {
    constructor(daemon: TapDaemon) : this(daemon, TestFile::bundled)

    private val viewer by lazy(viewer)
    private val records =
        TestRecords(daemon.evidence, HistoryReader(daemon.retainedLogs, daemon.config.stateDir.resolve("history-logs"))::read, daemon.config.adb)

    override suspend fun beginTest(request: BeginTestRequest): BeginTestResponse =
        reply {
            argument(request.test.id.length in 1..MAX_ID_CHARS) { "test.id must be 1 to $MAX_ID_CHARS characters" }
            argument(request.attachedDeviceIdsCount > 0) { "attached_device_ids is required" }
            // The driver need not work: a test that finds it broken still began.
            val devices = request.attachedDeviceIdsList.distinct().map { daemon.attachedDevice(it, request.clientConnectionId, requireDriver = false) }
            val attempt = daemon.tests.begin(request.clientConnectionId, request.test, devices)
            if (!daemon.clientConnectionExists(request.clientConnectionId)) {
                // It closed meanwhile, maybe before the test was there to be ended with it.
                daemon.tests.connectionClosed(request.clientConnectionId)
                throw UnknownClientConnectionException(request.clientConnectionId)
            }
            BeginTestResponse.newBuilder().setTestAttemptId(attempt).build()
        }

    override suspend fun endTest(request: EndTestRequest): EndTestResponse =
        reply {
            argument(request.testAttemptId.isNotBlank()) { "test_attempt_id is required" }
            argument(request.outcome in REPORTED) { "outcome must be PASSED, FAILED or SKIPPED" }
            val failure = if (request.hasFailure()) checked(request.failure) else null
            EndTestResponse.newBuilder().setEnded(daemon.tests.end(request.clientConnectionId, request.testAttemptId, request.outcome, failure)).build()
        }

    override fun saveTest(request: SaveTestRequest): Flow<SaveTestResponse> =
        flow {
            // Only the building: a reader that goes away is no failure of the daemon.
            val parts =
                reply {
                    argument(request.testAttemptId.isNotBlank()) { "test_attempt_id is required" }
                    argument(request.sourcesCount <= MAX_SOURCES && request.sourcesList.sumOf { it.text.length.toLong() } <= MAX_SOURCE_CHARS) {
                        "sources must be at most $MAX_SOURCES excerpts and $MAX_SOURCE_CHARS characters"
                    }
                    argument(request.sourcesList.all { it.firstLine > 0 && it.file.length in 1..MAX_ID_CHARS }) {
                        "every source needs a file and a first_line from 1"
                    }
                    val file = viewer ?: throw DaemonPreconditionException("This daemon was built without the viewer: run bun run build in web/run first")
                    val test = daemon.tests.ended(request.testAttemptId)
                    val asked = if (request.hasFailure()) request.toBuilder().setFailure(checked(request.failure)).build() else request
                    withContext(Dispatchers.IO) {
                        val record = records.fit(records.record(test, asked), file.room(TestFile.MAX_BYTES)) { TestFile.packed(it).size.toLong() }
                        file.parts(record)
                    }
                }
            parts.forEach { emit(SaveTestResponse.newBuilder().setHtml(it).build()) }
        }

    private fun checked(failure: TestFailure): TestFailure {
        argument(failure.sourceCount <= SourceInterceptor.MAX_FRAMES && failure.sourceList.all(SourceInterceptor::valid)) {
            "failure.source must be at most ${SourceInterceptor.MAX_FRAMES} frames"
        }
        return failure
            .toBuilder()
            .setType(failure.type.take(MAX_TYPE_CHARS))
            .setMessage(failure.message.take(MAX_MESSAGE_CHARS))
            .build()
    }

    private companion object {
        const val MAX_SOURCES = 500
        const val MAX_SOURCE_CHARS = 1024 * 1024
        const val MAX_ID_CHARS = 2_048
        const val MAX_TYPE_CHARS = 256
        const val MAX_MESSAGE_CHARS = 8_192
        val REPORTED = setOf(TestOutcome.TEST_OUTCOME_PASSED, TestOutcome.TEST_OUTCOME_FAILED, TestOutcome.TEST_OUTCOME_SKIPPED)
    }
}
