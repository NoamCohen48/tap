package io.github.noamcohen48.tap.daemon.grpc

import io.grpc.StatusRuntimeException
import io.github.noamcohen48.tap.api.v1.CallOutcome
import io.github.noamcohen48.tap.host.DeviceEffect
import io.github.noamcohen48.tap.host.HostWaitTimeoutException
import io.github.noamcohen48.tap.api.v1.EvidenceMoment
import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.CommandEvidence
import io.github.noamcohen48.tap.api.v1.InputTarget
import io.github.noamcohen48.tap.api.v1.LoggedEvent
import io.github.noamcohen48.tap.api.v1.VideoTap
import io.github.noamcohen48.tap.daemon.core.AttachedDevice
import io.github.noamcohen48.tap.daemon.core.EvidenceRules
import io.github.noamcohen48.tap.host.MediaClock
import io.github.noamcohen48.tap.protocol.ActionLog
import io.github.noamcohen48.tap.protocol.isMutation
import io.github.noamcohen48.tap.protocol.label
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import io.github.noamcohen48.tap.api.v1.Error as CommandError

/**
 * Runs [block] (a call on this device that was already validated) and appends it to the owning
 * connection's event log with its outcome: the driver error [errorOf] finds in the result, or
 * the RPC failure it threw (rethrown as its mapped status). A cancelled call is logged as
 * indeterminate: its effect is unknown, never proof that no input occurred. An app or device call is also written to the device's
 * log when it starts and when it ends ([io.github.noamcohen48.tap.daemon.core.DeviceLog.hostAction]). Its start/finish boundaries are on [MediaClock], the
 * clock video frames are received on, so a viewer can line the two up. The step the call carried
 * ([STEP]) is copied to the event and to those log entries; the lines that made it ([SOURCE]), the test
 * the device is in and what a read returned ([resultOf]) to the event. Watchers also see a kept call when it
 * starts ([io.github.noamcohen48.tap.daemon.core.EventLog.started]).
 *
 * An input ([changesTheScreen]) gets the screens [rules] ask for around it, and the one before it when
 * an app is learned ([AttachedDevice.learning]). The one before is read
 * to the end first: it is not part of the call's time, and the input would change it.
 */
internal suspend fun <T> AttachedDevice.recorded(
    call: LoggedEvent.Builder.() -> Unit,
    errorOf: (T) -> CommandError? = { null },
    evidence: CommandEvidence.Builder? = null,
    keepEvent: Boolean = true,
    rules: EvidenceRules = evidenceRules,
    targetOf: (T) -> InputTarget? = { null },
    videoTaps: () -> List<VideoTap> = { emptyList() },
    resultOf: (T) -> String? = { null },
    block: suspend () -> T,
): T {
    val step = STEP.get()
    val before = if (keepEvent) learning(rules) else rules
    val input = (rules.inHistory || before.readsBefore) && keepEvent && LoggedEvent.newBuilder().apply(call).changesTheScreen()
    val wait = rules.afterWait && keepEvent && LoggedEvent.newBuilder().apply(call).isWait()
    val captures = mutableListOf<String>()
    if (input && before.readsBefore) {
        this.evidence?.let { store ->
            val id = store.capture(this, EvidenceMoment.EVIDENCE_MOMENT_BEFORE_INPUT, before, step = step)
            try {
                store.await(id)
            } catch (cancelled: CancellationException) {
                store.link(id, null, null)
                throw cancelled
            }
            captures += id
            // The client hears only of what it asked for.
            if (rules.beforeInput) evidence?.beforeEvidenceId = id
        }
    }
    val started = MediaClock.nowNs()
    val event =
        LoggedEvent
            .newBuilder()
            .setAtEpochMs(System.currentTimeMillis())
            .setSerial(deviceSession.serial)
            .setAttachedDeviceId(id)
            .setStartedMonotonicNs(started)
            .setClockId(MediaClock.id)
            .apply(call)
            .apply {
                step?.let(::setStep)
                SOURCE.get()?.let(::addAllSource)
                this@recorded.testAttemptId?.let(::setTestAttemptId)
            }
    // A call the host runs itself goes into the device log here. A driver command does not: the
    // driver writes its own lines, in order with the app's.
    val operation =
        if (event.hasApp()) {
            event.app.operation
        } else if (event.hasDevice()) {
            event.device.operation
        } else {
            null
        }
    val target =
        if (event.hasApp()) {
            event.app.packageName
        } else if (event.hasDevice() &&
            event.device.hasDevicePath()
        ) {
            event.device.devicePath
        } else {
            null
        }
    if (operation != null) logs?.hostAction(operation, target, step = step)
    if (keepEvent) events.started(event.build())

    fun finish(aimed: InputTarget? = null) {
        val finished = MediaClock.nowNs()
        val durationMs = (finished - started) / 1_000_000L
        if (evidence != null) {
            evidence.setStartedMonotonicNs(started).setFinishedMonotonicNs(finished)
            event.evidence = evidence.build()
        }
        if (keepEvent) {
            aimed?.let(event::setTarget)
            val seq = events.appendRedacted(event.setFinishedMonotonicNs(finished).setDurationMs(durationMs).addAllVideoTaps(videoTaps()), eventRedactor)
            if (evidence?.hasAfterEvidenceId() == true) captures += evidence.afterEvidenceId
            if (event.failure.hasEvidenceId()) captures += event.failure.evidenceId
            captures.distinct().forEach { this.evidence?.link(it, seq, aimed) }
        }
        if (operation != null) {
            val outcome =
                when {
                    event.indeterminate -> {
                        "unknown"
                    }

                    event.hasError() -> {
                        event.error.code.label
                    }

                    event.hasFailure() -> {
                        event.failure.reason.name
                            .removePrefix("FAILURE_REASON_")
                    }

                    else -> {
                        ActionLog.OK
                    }
                }
            logs?.hostAction(operation, target, outcome, durationMs, step)
        }
    }
    val changesPackages = event.hasApp() && (operation == "install" || operation == "uninstall")
    if (changesPackages) logs?.beginPackageChange()
    val result =
        try {
            block()
        } catch (cancelled: CancellationException) {
            event.indeterminate = true
            finish()
            throw cancelled
        } catch (error: Throwable) {
            val status = withEvidence(error, error.toStatus(currentCoroutineContext()[DeviceEffect]), step)
            val failure = status.trailers?.get(FAILURE_TRAILER)
            if (failure != null) {
                event.failure = failure
                event.indeterminate = failure.outcome == CallOutcome.CALL_OUTCOME_UNKNOWN || failure.outcome == CallOutcome.CALL_OUTCOME_UNSPECIFIED
            } else {
                event.indeterminate = true
            }
            finish()
            throw status
        } finally {
            if (changesPackages) logs?.endPackageChange()
        }
    errorOf(result)?.let {
        event.error = it
        if (it.code == io.github.noamcohen48.tap.api.v1.ErrorCode.ERR_INDETERMINATE) event.indeterminate = true
    }
    if (!event.hasError()) resultOf(result)?.let { event.result = eventRedactor.redact(it) }
    try {
        val after =
            when {
                event.hasError() -> null
                input && rules.afterInput -> EvidenceMoment.EVIDENCE_MOMENT_AFTER_INPUT
                wait -> EvidenceMoment.EVIDENCE_MOMENT_AFTER_WAIT
                else -> null
            }
        if (after != null) {
            this.evidence
                ?.capture(this, after, rules, evidence?.requestId?.takeIf { it > 0 }, step)
                ?.let {
                    captures += it
                    evidence?.afterEvidenceId = it
                }
        }
    } finally {
        finish(targetOf(result))
    }
    return result
}

/** App calls and device calls that put another screen in front, or take the current one away. Nobody knows what a shell command does. */
private val SCREEN_CHANGING_OPERATIONS =
    setOf(
        "install",
        "uninstall",
        "force_stop",
        "clear_data",
        "launch",
        "cold_launch",
        "foreground",
        "open_link",
        "set_locales",
        "revoke_permission",
        "start_intent_activity",
        "shell",
    )

private fun LoggedEvent.Builder.changesTheScreen(): Boolean =
    when {
        hasCommand() -> command.isMutation
        hasApp() -> app.operation in SCREEN_CHANGING_OPERATIONS
        hasDevice() -> device.operation in SCREEN_CHANGING_OPERATIONS
        else -> false
    }

private fun LoggedEvent.Builder.isWait(): Boolean = hasCommand() && command.opCase in WAIT_OPS

/** [status] naming the screen when a wait of the host itself ran out of time. */
private suspend fun AttachedDevice.withEvidence(
    error: Throwable,
    status: StatusRuntimeException,
    step: String?,
): StatusRuntimeException {
    if (error !is HostWaitTimeoutException || !evidenceRules.onFailure) return status
    val failure = status.trailers?.get(FAILURE_TRAILER) ?: return status
    val id = evidence?.capture(this, EvidenceMoment.EVIDENCE_MOMENT_AFTER_FAILURE, evidenceRules, step = step) ?: return status
    return failureStatus(status.status, failure.toBuilder().setEvidenceId(id).build())
}

/**
 * This command as the event log keeps it: a `sensitive` set_text / type_text without its text
 * (the flag stays, so a reader knows text was typed and withheld). Everything else as sent.
 */
internal fun Command.forLog(): Command =
    when {
        hasSetText() && setText.sensitive -> toBuilder().setSetText(setText.toBuilder().clearText()).build()
        hasTypeText() && typeText.sensitive -> toBuilder().setTypeText(typeText.toBuilder().clearText()).build()
        else -> this
    }

/** The text of a `sensitive` set_text / type_text, which must not be readable anywhere else. */
internal fun Command.sensitiveText(): String? =
    when {
        hasSetText() && setText.sensitive -> setText.text
        hasTypeText() && typeText.sensitive -> typeText.text
        else -> null
    }
