package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.Failure
import io.github.noamcohen48.tap.api.v1.FailureReason
import io.github.noamcohen48.tap.api.v1.CallOutcome
import io.github.noamcohen48.tap.daemon.appmap.SavedMapException
import io.github.noamcohen48.tap.daemon.core.ActivityReaderOverflowException
import io.github.noamcohen48.tap.daemon.core.DaemonPreconditionException
import io.github.noamcohen48.tap.daemon.core.LogReadSelectionLimitException
import io.github.noamcohen48.tap.daemon.core.LogReaderOverflowException
import io.github.noamcohen48.tap.daemon.core.NotOwnerException
import io.github.noamcohen48.tap.daemon.core.UnknownAttachedDeviceException
import io.github.noamcohen48.tap.daemon.core.UnknownClientConnectionException
import io.github.noamcohen48.tap.daemon.core.UnknownLogMarkerException
import io.github.noamcohen48.tap.daemon.core.UnknownEvidenceException
import io.github.noamcohen48.tap.daemon.core.UnknownTestException
import io.github.noamcohen48.tap.daemon.core.UnknownHistoryRecordingException
import io.github.noamcohen48.tap.daemon.core.VideoReaderOverflowException
import io.github.noamcohen48.tap.daemon.snapshot.RefNotAddressableException
import io.github.noamcohen48.tap.daemon.snapshot.UnknownRefException
import io.github.noamcohen48.tap.host.DeviceEventOverflowException
import io.github.noamcohen48.tap.host.DeviceEventSubscriptionLimitException
import io.github.noamcohen48.tap.host.DeviceEventsUnsupportedException
import io.github.noamcohen48.tap.host.AdbCommandException
import io.github.noamcohen48.tap.host.AdbReapUncertainException
import io.github.noamcohen48.tap.host.AdbRunnerGatedException
import io.github.noamcohen48.tap.host.AdbTimeoutException
import io.github.noamcohen48.tap.host.AndroidSystemException
import io.github.noamcohen48.tap.host.AndroidSystemIndeterminateException
import io.github.noamcohen48.tap.host.WifiConnectionIndeterminateException
import io.github.noamcohen48.tap.host.AppDataException
import io.github.noamcohen48.tap.host.AppLifecycleException
import io.github.noamcohen48.tap.host.CommandTransportException
import io.github.noamcohen48.tap.host.DeviceBusyException
import io.github.noamcohen48.tap.host.CommandException
import io.github.noamcohen48.tap.daemon.core.CallJob
import io.github.noamcohen48.tap.host.DeviceDataException
import io.github.noamcohen48.tap.host.DeviceEffect
import io.github.noamcohen48.tap.host.DeviceFileException
import io.github.noamcohen48.tap.host.DeviceQuarantinedException
import io.github.noamcohen48.tap.host.DeviceSettingException
import io.github.noamcohen48.tap.host.DriverBuildMismatchException
import io.github.noamcohen48.tap.host.DriverStartException
import io.github.noamcohen48.tap.host.HostWaitTimeoutException
import io.github.noamcohen48.tap.host.EmulatorEffectUnknownException
import io.github.noamcohen48.tap.host.EmulatorUnavailableException
import io.github.noamcohen48.tap.host.MicrophoneInjectionException
import io.github.noamcohen48.tap.host.PerformanceCaptureException
import io.github.noamcohen48.tap.host.SystemTraceException
import io.github.noamcohen48.tap.host.AppProfileException
import io.github.noamcohen48.tap.host.HeapDumpException
import io.github.noamcohen48.tap.host.AnalysisException
import io.github.noamcohen48.tap.host.AnalysisInputException
import io.github.noamcohen48.tap.host.AnalysisResultTooLargeException
import io.github.noamcohen48.tap.host.AnalysisTimeoutException
import io.github.noamcohen48.tap.host.LaunchReportsException
import io.github.noamcohen48.tap.host.AudioCaptureException
import io.github.noamcohen48.tap.host.CaptureBackendMissingException
import io.github.noamcohen48.tap.host.RecordingActiveException
import io.github.noamcohen48.tap.host.RecordingException
import io.github.noamcohen48.tap.host.RemoteCommandException
import io.github.noamcohen48.tap.host.SessionUnusableException
import io.github.noamcohen48.tap.host.ShellIndeterminateException
import io.github.noamcohen48.tap.host.ShellOutputLimitException
import io.github.noamcohen48.tap.host.UnsupportedApiException
import io.github.noamcohen48.tap.host.VideoException
import io.github.noamcohen48.tap.protocol.mayHaveMutated
import io.github.noamcohen48.tap.protocol.ENGINE_VERSION
import io.github.noamcohen48.tap.protocol.InvalidCommandException
import io.github.noamcohen48.tap.protocol.MAX_REQUEST_TIMEOUT_MS
import io.grpc.Metadata
import io.grpc.Status
import io.grpc.StatusRuntimeException
import io.grpc.protobuf.lite.ProtoLiteUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext

const val DAEMON_VERSION = ENGINE_VERSION

/**
 * Defaults applied when a request omits a timeout, echoed in `InfoResponse.defaults` so clients
 * use the same numbers (the conformance table in `clients/conformance` pins the clients' copies).
 */
object Defaults {
    const val ACTION_TIMEOUT_MS = 10_000L
    const val WAIT_TIMEOUT_MS = 10_000L
    const val LIFECYCLE_TIMEOUT_MS = 30_000L

    /** How long the app must stay quiet for `AwaitIdle` when the client sends no `stable_for_ms`. */
    const val IDLE_STABLE_MS = 200L

    /** How long clients wait for a device another session holds. */
    const val ACQUIRE_TIMEOUT_MS = 300_000L

    val message: io.github.noamcohen48.tap.api.v1.Defaults =
        io.github.noamcohen48.tap.api.v1.Defaults
            .newBuilder()
            .setActionTimeoutMs(ACTION_TIMEOUT_MS)
            .setWaitTimeoutMs(WAIT_TIMEOUT_MS)
            .setLifecycleTimeoutMs(LIFECYCLE_TIMEOUT_MS)
            .setIdleStableMs(IDLE_STABLE_MS)
            .setAcquireTimeoutMs(ACQUIRE_TIMEOUT_MS)
            .build()
}

/** Caller input the daemon rejects before doing anything: INVALID_ARGUMENT. */
class InvalidArgumentException(
    message: String,
) : RuntimeException(message)

/** [require] for caller input: a failed check is [InvalidArgumentException], not a daemon bug. */
internal inline fun argument(
    condition: Boolean,
    message: () -> String,
) {
    if (!condition) throw InvalidArgumentException(message())
}

internal inline fun <T : Any> argumentNotNull(
    value: T?,
    message: () -> String,
): T = value ?: throw InvalidArgumentException(message())

/** A client-given duration that must be > 0 (absent fields take the default instead). */
internal fun positive(
    value: Long,
    field: String,
): Long {
    argument(value > 0) { "$field must be > 0 when set, got $value" }
    return value
}

/** A timeout the driver enforces: it takes no longer one than [MAX_REQUEST_TIMEOUT_MS]. */
internal fun driverTimeout(
    value: Long,
    field: String,
): Long {
    argument(value in 1..MAX_REQUEST_TIMEOUT_MS) { "$field must be 1 to $MAX_REQUEST_TIMEOUT_MS when set, got $value" }
    return value
}

internal fun nonNegative(
    value: Long,
    field: String,
): Long {
    argument(value >= 0) { "$field must be >= 0 when set, got $value" }
    return value
}

/** The binary trailer carrying a serialized [Failure] on every non-OK status (`failure.proto`). */
val FAILURE_TRAILER: Metadata.Key<Failure> =
    Metadata.Key.of("tap-failure-bin", ProtoLiteUtils.metadataMarshaller(Failure.getDefaultInstance()))

/** [status] with [failure] attached as the `tap-failure-bin` trailer. */
fun failureStatus(
    status: Status,
    failure: Failure,
): StatusRuntimeException = status.asRuntimeException(Metadata().apply { put(FAILURE_TRAILER, failure) })

/**
 * Maps known daemon and host-core exceptions to a gRPC status plus a [Failure] trailer whose
 * `reason` clients switch on. Anything else — a bare [IllegalArgumentException] or
 * [IllegalStateException] from a `require`/`check` included — is a bug: INTERNAL, logged with
 * its stack. Caller input is rejected with [InvalidArgumentException] or [InvalidCommandException].
 * [effect] is what the call had sent when it failed; without it the failure does not say.
 */
internal fun Throwable.toStatus(effect: DeviceEffect? = null): StatusRuntimeException {
    if (this is StatusRuntimeException) return this
    val failure = Failure.newBuilder()
    val status: Status =
        when (this) {
            is UnknownClientConnectionException -> {
                Status.NOT_FOUND.also {
                    failure.reason =
                        FailureReason.FAILURE_REASON_UNKNOWN_CLIENT_CONNECTION
                }
            }

            is UnknownAttachedDeviceException -> {
                Status.NOT_FOUND.also {
                    failure.reason =
                        FailureReason.FAILURE_REASON_UNKNOWN_ATTACHED_DEVICE
                }
            }

            is UnknownEvidenceException -> {
                Status.NOT_FOUND.also { failure.reason = FailureReason.FAILURE_REASON_UNKNOWN_EVIDENCE }
            }

            is UnknownTestException -> {
                Status.NOT_FOUND.also { failure.reason = FailureReason.FAILURE_REASON_DAEMON_PRECONDITION }
            }

            is SavedMapException -> {
                failure.reason = FailureReason.FAILURE_REASON_APP_MAP
                when (problem) {
                    SavedMapException.Problem.NOT_FOUND -> Status.NOT_FOUND
                    SavedMapException.Problem.NAME_TAKEN -> Status.ALREADY_EXISTS
                    SavedMapException.Problem.NOT_APPLICABLE -> Status.FAILED_PRECONDITION
                    SavedMapException.Problem.STORAGE -> Status.RESOURCE_EXHAUSTED
                }
            }

            is NotOwnerException -> {
                Status.PERMISSION_DENIED.also { failure.reason = FailureReason.FAILURE_REASON_NOT_OWNER }
            }

            is InvalidArgumentException, is InvalidCommandException -> {
                Status.INVALID_ARGUMENT.also { failure.reason = FailureReason.FAILURE_REASON_INVALID_ARGUMENT }
            }

            // A busy device is a precondition failure when no wait was asked for, a timeout when it was.
            is DeviceBusyException -> {
                failure.setReason(FailureReason.FAILURE_REASON_DEVICE_BUSY).setSerial(serial).setWaitedMs(waitedMs)
                if (waitedMs > 0) Status.DEADLINE_EXCEEDED else Status.FAILED_PRECONDITION
            }

            is HostWaitTimeoutException -> {
                failure.setReason(FailureReason.FAILURE_REASON_HOST_WAIT_TIMEOUT).setSerial(serial).setWaitedMs(elapsedMs)
                Status.DEADLINE_EXCEEDED
            }

            is AdbTimeoutException -> {
                failure.setReason(FailureReason.FAILURE_REASON_ADB_TIMEOUT).setSerial(serial.orEmpty())
                Status.DEADLINE_EXCEEDED
            }

            is DeviceQuarantinedException -> {
                failure.setReason(FailureReason.FAILURE_REASON_DEVICE_QUARANTINED).setSerial(serial)
                Status.FAILED_PRECONDITION
            }

            is AdbReapUncertainException -> {
                failure.setReason(FailureReason.FAILURE_REASON_ADB_REAP_UNCERTAIN).setSerial(serial.orEmpty())
                Status.FAILED_PRECONDITION
            }

            is AppDataException -> {
                failure.setReason(FailureReason.FAILURE_REASON_APP_DATA).setSerial(serial.orEmpty()).setDetail(detail)
                Status.FAILED_PRECONDITION
            }

            is AppLifecycleException -> {
                Status.FAILED_PRECONDITION.also { failure.reason = FailureReason.FAILURE_REASON_APP_LIFECYCLE }
            }

            is AndroidSystemException -> {
                Status.FAILED_PRECONDITION.also { failure.reason = FailureReason.FAILURE_REASON_DAEMON_PRECONDITION }
            }

            is RecordingActiveException -> {
                Status.FAILED_PRECONDITION.also { failure.reason = FailureReason.FAILURE_REASON_RECORDING_ACTIVE }
            }

            is RecordingException -> {
                Status.FAILED_PRECONDITION.also { failure.reason = FailureReason.FAILURE_REASON_RECORDING }
            }

            is CaptureBackendMissingException -> {
                Status.FAILED_PRECONDITION.also { failure.reason = FailureReason.FAILURE_REASON_CAPTURE_BACKEND_MISSING }
            }

            is AudioCaptureException -> {
                Status.UNAVAILABLE.also { failure.reason = FailureReason.FAILURE_REASON_AUDIO_CAPTURE }
            }

            is PerformanceCaptureException -> {
                Status.FAILED_PRECONDITION.also { failure.reason = FailureReason.FAILURE_REASON_DAEMON_PRECONDITION }
            }

            is SystemTraceException -> {
                Status.FAILED_PRECONDITION.also { failure.reason = FailureReason.FAILURE_REASON_DAEMON_PRECONDITION }
            }

            is AppProfileException -> {
                Status.FAILED_PRECONDITION.also { failure.reason = FailureReason.FAILURE_REASON_DAEMON_PRECONDITION }
            }

            // The caller's trace, heap dump or SQL; the analysis tool missing or broken; too slow; too big.
            is AnalysisInputException -> {
                Status.INVALID_ARGUMENT.also { failure.reason = FailureReason.FAILURE_REASON_INVALID_ARGUMENT }
            }

            is AnalysisException -> {
                Status.FAILED_PRECONDITION.also { failure.reason = FailureReason.FAILURE_REASON_DAEMON_PRECONDITION }
            }

            is AnalysisTimeoutException -> {
                failure.setReason(FailureReason.FAILURE_REASON_HOST_WAIT_TIMEOUT).setWaitedMs(timeoutMs)
                Status.DEADLINE_EXCEEDED
            }

            is AnalysisResultTooLargeException -> {
                Status.RESOURCE_EXHAUSTED.also { failure.reason = FailureReason.FAILURE_REASON_DAEMON_PRECONDITION }
            }

            is HeapDumpException -> {
                Status.FAILED_PRECONDITION.also { failure.reason = FailureReason.FAILURE_REASON_DAEMON_PRECONDITION }
            }

            is LaunchReportsException -> {
                Status.FAILED_PRECONDITION.also { failure.reason = FailureReason.FAILURE_REASON_DAEMON_PRECONDITION }
            }

            is EmulatorUnavailableException -> {
                Status.FAILED_PRECONDITION.also { failure.reason = FailureReason.FAILURE_REASON_DAEMON_PRECONDITION }
            }

            is AndroidSystemIndeterminateException -> {
                failure.setReason(FailureReason.FAILURE_REASON_DAEMON_PRECONDITION).setSerial(serial)
                Status.UNAVAILABLE
            }

            is EmulatorEffectUnknownException -> {
                failure.setReason(FailureReason.FAILURE_REASON_DEVICE_SETTING).setSerial(serial)
                Status.UNAVAILABLE
            }

            is MicrophoneInjectionException -> {
                Status.FAILED_PRECONDITION.also { failure.reason = FailureReason.FAILURE_REASON_MICROPHONE_INJECTION }
            }

            is ShellOutputLimitException -> {
                failure.setReason(FailureReason.FAILURE_REASON_DAEMON_PRECONDITION).setSerial(serial)
                Status.RESOURCE_EXHAUSTED
            }

            is ShellIndeterminateException -> {
                failure.setReason(FailureReason.FAILURE_REASON_ADB_FAILED).setSerial(serial)
                Status.UNAVAILABLE
            }

            is UnsupportedApiException -> {
                failure.setReason(FailureReason.FAILURE_REASON_UNSUPPORTED_API).setSerial(serial).setDetail("REQUIRES_API_$requiredApi")
                Status.FAILED_PRECONDITION
            }

            is DeviceDataException -> {
                failure.setReason(FailureReason.FAILURE_REASON_DEVICE_DATA).setSerial(serial)
                Status.FAILED_PRECONDITION
            }

            is DeviceFileException -> {
                failure.setReason(FailureReason.FAILURE_REASON_DEVICE_FILE).setSerial(serial)
                Status.FAILED_PRECONDITION
            }

            is DeviceSettingException -> {
                failure.setReason(FailureReason.FAILURE_REASON_DEVICE_SETTING).setSerial(serial)
                Status.FAILED_PRECONDITION
            }

            is WifiConnectionIndeterminateException -> {
                failure.setReason(FailureReason.FAILURE_REASON_DEVICE_SETTING).setSerial(serial)
                Status.UNAVAILABLE
            }

            is DeviceEventsUnsupportedException -> {
                Status.FAILED_PRECONDITION.also { failure.reason = FailureReason.FAILURE_REASON_DAEMON_PRECONDITION }
            }

            is DriverBuildMismatchException -> {
                Status.FAILED_PRECONDITION.also { failure.reason = FailureReason.FAILURE_REASON_DRIVER_BUILD_MISMATCH }
            }

            is RemoteCommandException -> {
                failure
                    .setReason(FailureReason.FAILURE_REASON_DRIVER_COMMAND)
                    .setSerial(serial.orEmpty())
                    .setErrorCode(code)
                    .setDetail(detail.orEmpty())
                Status.FAILED_PRECONDITION
            }

            is CommandTransportException -> {
                failure.setReason(FailureReason.FAILURE_REASON_DRIVER_TRANSPORT).setSerial(serial.orEmpty()).setErrorCode(code)
                Status.UNAVAILABLE
            }

            is DaemonPreconditionException -> {
                Status.FAILED_PRECONDITION.also { failure.reason = FailureReason.FAILURE_REASON_DAEMON_PRECONDITION }
            }

            // A watcher fell behind: it reconnects from its last seq (activity) or key frame (video).
            // Accessibility events were lost, or the attachment has too many event streams.
            is DeviceEventOverflowException, is DeviceEventSubscriptionLimitException -> {
                Status.RESOURCE_EXHAUSTED.also { failure.reason = FailureReason.FAILURE_REASON_DAEMON_PRECONDITION }
            }

            is ActivityReaderOverflowException, is VideoReaderOverflowException, is LogReaderOverflowException, is LogReadSelectionLimitException -> {
                Status.RESOURCE_EXHAUSTED.also { failure.reason = FailureReason.FAILURE_REASON_DAEMON_PRECONDITION }
            }

            // Video capture could not start or stopped; the device and its connections are untouched.
            is VideoException -> {
                Status.UNAVAILABLE.also { failure.reason = FailureReason.FAILURE_REASON_DAEMON_PRECONDITION }
            }

            is UnknownHistoryRecordingException -> {
                Status.NOT_FOUND.also {
                    failure.reason = FailureReason.FAILURE_REASON_DAEMON_PRECONDITION
                    failure.detail =
                        "UNKNOWN_HISTORY_RECORDING"
                }
            }

            is UnknownLogMarkerException -> {
                Status.NOT_FOUND.also { failure.reason = FailureReason.FAILURE_REASON_UNKNOWN_LOG_MARKER }
            }

            is UnknownRefException -> {
                Status.NOT_FOUND.also { failure.reason = FailureReason.FAILURE_REASON_UNKNOWN_REF }
            }

            is RefNotAddressableException -> {
                Status.FAILED_PRECONDITION.also { failure.reason = FailureReason.FAILURE_REASON_REF_NOT_ADDRESSABLE }
            }

            // The session is unusable: detach and attach again.
            is SessionUnusableException -> {
                failure.setReason(FailureReason.FAILURE_REASON_SESSION_UNUSABLE).setSerial(serial)
                Status.ABORTED
            }

            is DriverStartException -> {
                Status.UNAVAILABLE.also { failure.reason = FailureReason.FAILURE_REASON_DRIVER_START_FAILED }
            }

            is AdbCommandException -> {
                failure.setReason(FailureReason.FAILURE_REASON_ADB_FAILED).setSerial(serial.orEmpty())
                Status.UNAVAILABLE
            }

            is AdbRunnerGatedException -> {
                failure.setReason(FailureReason.FAILURE_REASON_ADB_FAILED).setSerial(attemptSerial.orEmpty())
                Status.UNAVAILABLE
            }

            else -> {
                System.err.println("[tap] INTERNAL: unexpected ${this::class.qualifiedName}")
                printStackTrace()
                return failureStatus(
                    Status.INTERNAL.withDescription("${this::class.simpleName}: $message").withCause(this),
                    Failure.newBuilder().setReason(FailureReason.FAILURE_REASON_INTERNAL).setOutcome(CallOutcome.CALL_OUTCOME_UNKNOWN).build(),
                )
            }
        }
    return failureStatus(status.withDescription(message).withCause(this), failure.setOutcome(outcome(effect)).build())
}

private fun Throwable.outcome(effect: DeviceEffect?): CallOutcome =
    when {
        this is AndroidSystemIndeterminateException || this is EmulatorEffectUnknownException ||
            this is WifiConnectionIndeterminateException || this is ShellIndeterminateException || this is AdbReapUncertainException ||
            this is CommandException && code.mayHaveMutated -> CallOutcome.CALL_OUTCOME_UNKNOWN

        effect == null -> CallOutcome.CALL_OUTCOME_UNSPECIFIED

        else -> when (effect.outcome) {
            DeviceEffect.Outcome.UNKNOWN -> CallOutcome.CALL_OUTCOME_UNKNOWN
            DeviceEffect.Outcome.FAILED_AFTER_START -> CallOutcome.CALL_OUTCOME_FAILED_AFTER_START
            DeviceEffect.Outcome.NOT_STARTED ->
                if (startsItsOwnProcess()) CallOutcome.CALL_OUTCOME_UNKNOWN else CallOutcome.CALL_OUTCOME_NOT_STARTED
        }
    }

/** Failures of work that long-running processes do, which [DeviceEffect] does not see. */
private fun Throwable.startsItsOwnProcess(): Boolean =
    this is DriverStartException || this is MicrophoneInjectionException || this is RecordingException || this is AudioCaptureException ||
        this is VideoException || this is PerformanceCaptureException || this is SystemTraceException || this is AppProfileException ||
        this is HeapDumpException || this is EmulatorUnavailableException

/** The call that runs, also for a [reply] inside its stream. */
private suspend fun callJob(): CallJob = currentCoroutineContext().let { it[CallJob] ?: CallJob(it.job) }

/** What [reply] is for a response stream: a failure of the stream's own work becomes the mapped gRPC status. */
internal fun <T> Flow<T>.replies(): Flow<T> {
    val effect = DeviceEffect()
    return flow { emitAll(flowOn(effect + callJob())) }.catch { error -> throw if (error is CancellationException) error else error.toStatus(effect) }
}

/** Runs [block] and returns its result; failures become the mapped gRPC status. Cancellation
 * propagates untouched: grpc-kotlin reports it as CANCELLED, and mapping it would lie. */
internal suspend fun <T> reply(block: suspend () -> T): T {
    val effect = DeviceEffect()
    return try {
        withContext(effect + callJob()) { block() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        throw error.toStatus(effect)
    }
}
