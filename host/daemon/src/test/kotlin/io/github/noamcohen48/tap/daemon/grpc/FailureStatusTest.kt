package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.CallOutcome
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.Failure
import io.github.noamcohen48.tap.api.v1.FailureReason
import io.github.noamcohen48.tap.daemon.core.DaemonClosingException
import io.github.noamcohen48.tap.daemon.core.NotOwnerException
import io.github.noamcohen48.tap.daemon.core.UnknownAttachedDeviceException
import io.github.noamcohen48.tap.daemon.core.UnknownClientConnectionException
import io.github.noamcohen48.tap.daemon.snapshot.RefNotAddressableException
import io.github.noamcohen48.tap.daemon.snapshot.UnknownRefException
import io.github.noamcohen48.tap.host.Adb
import io.github.noamcohen48.tap.host.AdbCommandException
import io.github.noamcohen48.tap.host.AppLifecycleException
import io.github.noamcohen48.tap.host.DeviceBusyException
import io.github.noamcohen48.tap.host.DeviceQuarantinedException
import io.github.noamcohen48.tap.host.DeviceDataException
import io.github.noamcohen48.tap.host.DeviceFileException
import io.github.noamcohen48.tap.host.DeviceSettingException
import io.github.noamcohen48.tap.host.DriverBuildMismatchException
import io.github.noamcohen48.tap.host.DriverStartException
import io.github.noamcohen48.tap.host.FakeProcess
import io.github.noamcohen48.tap.host.HostWaitTimeoutException
import io.github.noamcohen48.tap.host.SessionClosingException
import io.github.noamcohen48.tap.host.ShellIndeterminateException
import io.github.noamcohen48.tap.host.ShellOutputLimitException
import io.github.noamcohen48.tap.host.UnsupportedApiException
import io.github.noamcohen48.tap.protocol.InvalidCommandException
import io.grpc.Status
import io.grpc.StatusRuntimeException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File
import io.github.noamcohen48.tap.host.AnalysisException
import io.github.noamcohen48.tap.host.AnalysisInputException
import io.github.noamcohen48.tap.host.AnalysisResultTooLargeException
import io.github.noamcohen48.tap.host.AnalysisTimeoutException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Every mapped failure carries a `tap-failure-bin` trailer whose reason clients switch on. */
class FailureStatusTest {
    private fun failureOf(error: Throwable): Pair<Status.Code, Failure> {
        val status = error.toStatus()
        return status.status.code to checkNotNull(status.trailers?.get(FAILURE_TRAILER)) { "no failure trailer for $error" }
    }

    @Test
    fun `known exceptions map to a status code and reason`() {
        val cases =
            listOf(
                UnknownClientConnectionException("c") to (Status.Code.NOT_FOUND to FailureReason.FAILURE_REASON_UNKNOWN_CLIENT_CONNECTION),
                UnknownAttachedDeviceException("d") to (Status.Code.NOT_FOUND to FailureReason.FAILURE_REASON_UNKNOWN_ATTACHED_DEVICE),
                AnalysisInputException("bad trace") to (Status.Code.INVALID_ARGUMENT to FailureReason.FAILURE_REASON_INVALID_ARGUMENT),
                AnalysisException("no trace processor") to (Status.Code.FAILED_PRECONDITION to FailureReason.FAILURE_REASON_DAEMON_PRECONDITION),
                AnalysisTimeoutException("slow", 5) to (Status.Code.DEADLINE_EXCEEDED to FailureReason.FAILURE_REASON_HOST_WAIT_TIMEOUT),
                AnalysisResultTooLargeException("big") to (Status.Code.RESOURCE_EXHAUSTED to FailureReason.FAILURE_REASON_DAEMON_PRECONDITION),
                NotOwnerException("d", "c") to (Status.Code.PERMISSION_DENIED to FailureReason.FAILURE_REASON_NOT_OWNER),
                InvalidArgumentException("x") to (Status.Code.INVALID_ARGUMENT to FailureReason.FAILURE_REASON_INVALID_ARGUMENT),
                InvalidCommandException(ErrorCode.ERR_INVALID_SELECTOR, "EMPTY", "x") to
                    (Status.Code.INVALID_ARGUMENT to FailureReason.FAILURE_REASON_INVALID_ARGUMENT),
                DeviceBusyException("s", 0) to (Status.Code.FAILED_PRECONDITION to FailureReason.FAILURE_REASON_DEVICE_BUSY),
                DeviceBusyException("s", 5) to (Status.Code.DEADLINE_EXCEEDED to FailureReason.FAILURE_REASON_DEVICE_BUSY),
                HostWaitTimeoutException("idle", "s", 7, 1, null) to (Status.Code.DEADLINE_EXCEEDED to FailureReason.FAILURE_REASON_HOST_WAIT_TIMEOUT),
                DeviceQuarantinedException("s", "q") to (Status.Code.FAILED_PRECONDITION to FailureReason.FAILURE_REASON_DEVICE_QUARANTINED),
                DeviceDataException("s", "x") to (Status.Code.FAILED_PRECONDITION to FailureReason.FAILURE_REASON_DEVICE_DATA),
                AppLifecycleException("x") to (Status.Code.FAILED_PRECONDITION to FailureReason.FAILURE_REASON_APP_LIFECYCLE),
                io.github.noamcohen48.tap.host.MicrophoneInjectionException("x") to
                    (Status.Code.FAILED_PRECONDITION to FailureReason.FAILURE_REASON_MICROPHONE_INJECTION),
                io.github.noamcohen48.tap.host.RecordingActiveException("x") to
                    (Status.Code.FAILED_PRECONDITION to FailureReason.FAILURE_REASON_RECORDING_ACTIVE),
                io.github.noamcohen48.tap.host.RecordingException("x") to
                    (Status.Code.FAILED_PRECONDITION to FailureReason.FAILURE_REASON_RECORDING),
                io.github.noamcohen48.tap.host.CaptureBackendMissingException() to
                    (Status.Code.FAILED_PRECONDITION to FailureReason.FAILURE_REASON_CAPTURE_BACKEND_MISSING),
                io.github.noamcohen48.tap.host.AudioCaptureException("x") to
                    (Status.Code.UNAVAILABLE to FailureReason.FAILURE_REASON_AUDIO_CAPTURE),
                DriverBuildMismatchException("a", "b", "c", "s") to
                    (Status.Code.FAILED_PRECONDITION to FailureReason.FAILURE_REASON_DRIVER_BUILD_MISMATCH),
                DriverStartException("x") to (Status.Code.UNAVAILABLE to FailureReason.FAILURE_REASON_DRIVER_START_FAILED),
                AdbCommandException("s", listOf("shell"), 1, "") to (Status.Code.UNAVAILABLE to FailureReason.FAILURE_REASON_ADB_FAILED),
                SessionClosingException("s") to (Status.Code.ABORTED to FailureReason.FAILURE_REASON_SESSION_UNUSABLE),
                DaemonClosingException() to (Status.Code.FAILED_PRECONDITION to FailureReason.FAILURE_REASON_DAEMON_PRECONDITION),
                UnknownRefException("e7", 3) to (Status.Code.NOT_FOUND to FailureReason.FAILURE_REASON_UNKNOWN_REF),
                RefNotAddressableException("e9") to (Status.Code.FAILED_PRECONDITION to FailureReason.FAILURE_REASON_REF_NOT_ADDRESSABLE),
                UnsupportedApiException("s", 33, 29, "x") to (Status.Code.FAILED_PRECONDITION to FailureReason.FAILURE_REASON_UNSUPPORTED_API),
                DeviceSettingException("s", "x") to (Status.Code.FAILED_PRECONDITION to FailureReason.FAILURE_REASON_DEVICE_SETTING),
                ShellOutputLimitException("s", "x") to (Status.Code.RESOURCE_EXHAUSTED to FailureReason.FAILURE_REASON_DAEMON_PRECONDITION),
                ShellIndeterminateException("s", null, "x") to (Status.Code.UNAVAILABLE to FailureReason.FAILURE_REASON_ADB_FAILED),
                DeviceFileException("s", "x") to (Status.Code.FAILED_PRECONDITION to FailureReason.FAILURE_REASON_DEVICE_FILE),
            )
        for ((error, expected) in cases) {
            val (code, failure) = failureOf(error)
            assertEquals(expected, code to failure.reason, error.toString())
        }
    }

    @Test
    fun `device failures name the serial and the wait`() {
        val (_, busy) = failureOf(DeviceBusyException("emulator-5554", 1_200))
        assertEquals("emulator-5554", busy.serial)
        assertEquals(1_200, busy.waitedMs)
        val (_, timeout) = failureOf(HostWaitTimeoutException("window", "85e49002", 3_000, 4, "none"))
        assertEquals("85e49002", timeout.serial)
        assertEquals(3_000, timeout.waitedMs)
        val (_, old) = failureOf(UnsupportedApiException("85e49002", 33, 29, "Per-app languages"))
        assertEquals("85e49002" to "REQUIRES_API_33", old.serial to old.detail)
    }

    @Test
    fun `the defaults echoed in Info match the client conformance table`() {
        // Gradle runs tests in the module directory.
        val table = File("../../contracts/conformance/client-conformance.json")
        val defaults = Json.parseToJsonElement(table.readText()).jsonObject.getValue("defaults").jsonObject
        val expected = defaults.mapValues { it.value.jsonPrimitive.long }
        val message = Defaults.message
        assertEquals(
            expected,
            mapOf(
                "action_timeout_ms" to message.actionTimeoutMs,
                "wait_timeout_ms" to message.waitTimeoutMs,
                "lifecycle_timeout_ms" to message.lifecycleTimeoutMs,
                "idle_stable_ms" to message.idleStableMs,
                "acquire_timeout_ms" to message.acquireTimeoutMs,
            ),
        )
    }

    @Test
    fun `a bare require or check failure is INTERNAL, not caller input`() {
        for (error in listOf(IllegalArgumentException("bug"), IllegalStateException("bug"), NoSuchElementException("bug"))) {
            val (code, failure) = failureOf(error)
            assertEquals(Status.Code.INTERNAL, code, error.toString())
            assertEquals(FailureReason.FAILURE_REASON_INTERNAL, failure.reason)
        }
    }

    private suspend fun outcomeOf(block: suspend () -> Unit): CallOutcome =
        checkNotNull(assertFailsWith<StatusRuntimeException> { reply(block) }.trailers?.get(FAILURE_TRAILER)).outcome

    @Test
    fun `a failure says what the call had sent to the device`() =
        runBlocking<Unit> {
            fun adb(vararg answers: FakeProcess): Adb {
                val left = ArrayDeque(answers.toList())
                return Adb("fake-adb", { left.removeFirst() })
            }

            assertEquals(CallOutcome.CALL_OUTCOME_NOT_STARTED, outcomeOf { throw InvalidArgumentException("x") })
            assertEquals(
                CallOutcome.CALL_OUTCOME_NOT_STARTED,
                outcomeOf {
                    adb(FakeProcess("package:/data/app/base.apk")).packages.isInstalled("s", "com.example")
                    throw AppLifecycleException("refused after a read")
                },
            )
            // `pm clear` did its work; the app was then not seen to stop.
            assertEquals(
                CallOutcome.CALL_OUTCOME_FAILED_AFTER_START,
                outcomeOf {
                    adb(FakeProcess("Success")).packages.clearData("s", "com.example")
                    throw HostWaitTimeoutException("pm clear", "s", 7, 1, null)
                },
            )
            // The device went away under the command.
            assertEquals(
                CallOutcome.CALL_OUTCOME_UNKNOWN,
                outcomeOf {
                    val result = adb(FakeProcess("error: device offline", exitCode = 1)).packages.clearData("s", "com.example")
                    throw AppLifecycleException(result)
                },
            )
        }

    @Test
    fun `a failure the counted commands cannot explain is not called harmless`() =
        runBlocking<Unit> {
            assertEquals(CallOutcome.CALL_OUTCOME_UNKNOWN, outcomeOf { error("a bug") })
            assertEquals(CallOutcome.CALL_OUTCOME_UNKNOWN, outcomeOf { throw DriverStartException("x") })
            assertEquals(CallOutcome.CALL_OUTCOME_UNSPECIFIED, failureOf(AppLifecycleException("x")).second.outcome)
        }
}
