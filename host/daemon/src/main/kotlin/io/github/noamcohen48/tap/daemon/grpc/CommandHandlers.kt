package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.CommandEvidence
import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.Error as CommandError
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.EvidenceMoment
import io.github.noamcohen48.tap.api.v1.ExecuteRequest
import io.github.noamcohen48.tap.api.v1.ExecuteResponse
import io.github.noamcohen48.tap.api.v1.InputOutcome
import io.github.noamcohen48.tap.api.v1.MatchMode
import io.github.noamcohen48.tap.api.v1.Node
import io.github.noamcohen48.tap.api.v1.TextProperty
import io.github.noamcohen48.tap.api.v1.VideoTap
import io.github.noamcohen48.tap.daemon.core.AppDeaths
import io.github.noamcohen48.tap.daemon.core.DaemonPreconditionException
import io.github.noamcohen48.tap.daemon.core.InvalidRedactionException
import io.github.noamcohen48.tap.daemon.core.TapDaemon
import io.github.noamcohen48.tap.host.CommandTransportException
import io.github.noamcohen48.tap.host.DriverClient
import io.github.noamcohen48.tap.host.MediaClock
import io.github.noamcohen48.tap.protocol.CommandValidation
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.ErrorDetail
import io.github.noamcohen48.tap.protocol.Requests
import io.github.noamcohen48.tap.protocol.conjunction
import io.github.noamcohen48.tap.protocol.isMutation
import io.github.noamcohen48.tap.protocol.mayHaveMutated
import io.github.noamcohen48.tap.protocol.selectors
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

/** `Execute`: sends one command to the driver and explains its result. */
internal class CommandHandlers(
    private val daemon: TapDaemon,
) {
    /**
     * Forwards the client's command unchanged: package ownership is already represented by an
     * ordinary selector predicate, and the result comes back as it was sent, unless it failed
     * because an app the attachment launched died ([AppDeaths]). The shared validation
     * runs first as a pre-flight, so a malformed command is `INVALID_ARGUMENT` before any device
     * work. Cancellation propagates to the pending TAP1 command and requests cooperative cancel.
     */
    suspend fun execute(request: ExecuteRequest): ExecuteResponse =
        reply {
            val attachedDevice = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId)
            val command = request.command
            CommandValidation.validate(command)
            val timeoutMs =
                if (command.hasTimeoutMs()) driverTimeout(command.timeoutMs, "command.timeout_ms") else attachedDevice.defaultTimeoutMs
            // Before it is typed: an app that logs what it was given must not leak it through the log.
            command.sensitiveText()?.let {
                try {
                    attachedDevice.eventRedactor.literal(it)
                } catch (full: InvalidRedactionException) {
                    throw DaemonPreconditionException(full.message.orEmpty())
                }
            }
            val evidence = CommandEvidence.newBuilder()
                .setClockId(MediaClock.id)
                .setAttachedDeviceId(attachedDevice.id)
                .setSessionGeneration(attachedDevice.deviceSession.generation)
                .setInputOutcome(if (command.isMutation) InputOutcome.INPUT_OUTCOME_UNKNOWN else InputOutcome.INPUT_OUTCOME_NOT_APPLICABLE)
            val keepEvent = command.opCase !in UNLOGGED_OPS
            val rules = attachedDevice.evidenceRules.with(request.evidence)
            // As soon as the command failed: explaining the failure may wait for the crash log.
            val onFailure: suspend (CommandResult) -> Unit = { result ->
                if (result.hasError() && rules.onFailure && keepEvent && command.opCase != Command.OpCase.SNAPSHOT &&
                    result.error.code !in REJECTED_UNSEEN
                ) {
                    attachedDevice.evidence
                        ?.capture(
                            attachedDevice,
                            EvidenceMoment.EVIDENCE_MOMENT_AFTER_FAILURE,
                            rules,
                            evidence.requestId.takeIf { it > 0 },
                            STEP.get(),
                        )?.let(evidence::setAfterEvidenceId)
                }
            }
            var taps = emptyList<VideoTap>()
            suspend fun observe(contacts: List<VideoTap>) {
                taps = contacts
                attachedDevice.recording.noteTaps(contacts)
            }
            val result =
                attachedDevice.recorded(
                    { setCommand(command.forLog()) },
                    { it.takeIf { it.hasError() }?.error },
                    evidence = evidence,
                    keepEvent = keepEvent,
                    rules = rules,
                    videoTaps = { taps },
                    targetOf = { if (it.hasInputTarget()) it.inputTarget else null },
                    resultOf = { it.readInWords(command, attachedDevice.eventRedactor::redact) },
                ) {
                    if (keepEvent) {
                        if (command.opCase in NOTIFICATION_OPS) attachedDevice.deviceSession.conditions.allowNotificationListener()
                        attachedDevice.appDeaths.watchNamed(command.packagesNamed())
                    }
                    val sentAt = System.currentTimeMillis()
                    val pending =
                        try {
                            attachedDevice.deviceSession.client.submit(Requests.of(command), timeoutMs)
                        } catch (loss: CommandTransportException) {
                            return@recorded transportResult(loss, command, evidence).also { onFailure(it) }
                        }
                    evidence.requestId = pending.requestId
                    if (keepEvent) {
                        // Driver log lines identify the command by its request ID.
                        STEP.get()?.let { step -> attachedDevice.logs?.commandStep(pending.requestId, step, sentAt) }
                        // A death first: an app that crashed was installed.
                        explainMissingApp(
                            command,
                            watchingDeaths(attachedDevice.appDeaths, pending, command, evidence, onFailure, ::observe),
                            attachedDevice.deviceSession::isInstalled,
                        )
                    } else {
                        resultOf(pending, command, evidence, onFailure, ::observe)
                    }
                }
            ExecuteResponse.newBuilder().setResult(result.toBuilder().setEvidence(evidence)).build()
        }

    /**
     * Runs [command] and explains its failure by a watched app's death ([AppDeaths]). A wait is
     * also ended early when such a death arrives while it runs: the daemon sends `CANCEL`, and the
     * `CANCELLED` becomes the death.
     */
    private suspend fun watchingDeaths(
        deaths: AppDeaths,
        pending: DriverClient.PendingCommand,
        command: Command,
        evidence: CommandEvidence.Builder,
        onFailure: suspend (CommandResult) -> Unit,
        observe: suspend (List<VideoTap>) -> Unit,
    ): CommandResult {
        if (command.isMutation) {
            val result =
                try {
                    resultOf(pending, command, evidence, onFailure, observe)
                } finally {
                    deaths.inputSent()
                }
            return deaths.explain(result)
        }
        if (command.opCase !in WAIT_OPS || !deaths.watching) return deaths.explain(resultOf(pending, command, evidence, onFailure, observe))
        val from = deaths.lastSequence
        val endedFor =
            java.util.concurrent.atomic
                .AtomicReference<Long?>(null)
        val result =
            coroutineScope {
                val watcher =
                    launch {
                        endedFor.set(deaths.awaitDeathAfter(from))
                        // Not yet written, it cannot be cancelled yet.
                        while (!pending.isDone && !pending.cancel()) delay(CANCEL_RETRY_MS)
                    }
                try {
                    resultOf(pending, command, evidence, onFailure, observe)
                } finally {
                    watcher.cancel()
                }
            }
        return deaths.explain(result, endedFor.get())
    }

    /**
     * Awaits a submitted command and returns the driver's result as it arrived. Transport loss
     * is reported as an error result (with the transmission state as its detail and the request
     * identity the daemon issued), not thrown, so the client sees `INDETERMINATE` /
     * `TRANSPORT_LOST` through the normal result path. Caller cancellation propagates as
     * cancellation: it is never mapped to a transport-loss result.
     */
    private suspend fun resultOf(
        pending: DriverClient.PendingCommand,
        command: Command,
        evidence: CommandEvidence.Builder,
        onFailure: suspend (CommandResult) -> Unit,
        observe: suspend (List<VideoTap>) -> Unit,
    ): CommandResult =
        try {
            val response = pending.await()
            if (response.tapContactsCount > 0) {
                val received = MediaClock.nowNs()
                observe(response.tapContactsList.map { contact ->
                    VideoTap.newBuilder().setXFraction(contact.xFraction).setYFraction(contact.yFraction)
                        .setDisplayWidth(contact.displayWidth).setDisplayHeight(contact.displayHeight)
                        .setMonotonicNs(received - contact.ageNs).build()
                })
            }
            response.result.also { result ->
                evidence.inputOutcome = inputOutcome(command, result)
            }
        } catch (loss: CommandTransportException) {
            transportResult(loss, command, evidence)
        }.also { onFailure(it) }

    private fun transportResult(
        loss: CommandTransportException,
        command: Command,
        evidence: CommandEvidence.Builder,
    ): CommandResult {
        if (loss.requestId > 0) evidence.requestId = loss.requestId
        if (command.isMutation && !loss.code.mayHaveMutated) {
            evidence.inputOutcome = InputOutcome.INPUT_OUTCOME_NOT_SENT
        }
        return CommandResult
            .newBuilder()
            .setRequestId(loss.requestId)
            .setSessionGeneration(loss.sessionGeneration)
            .setError(
                CommandError
                    .newBuilder()
                    .setCode(loss.code)
                    .setDetail(loss.transmissionState.name)
                    .apply { loss.message?.let { message = it } },
            ).build()
    }
}

/**
 * Waits: a death of a watched app while one runs ends it at once (`CANCEL`), as `AUT_CRASHED` /
 * `AUT_ANR` with detail `CANCELLED`. Never a mutation: its outcome rules stay as they are.
 */
internal val WAIT_OPS =
    setOf(
        Command.OpCase.WAIT_VISIBLE,
        Command.OpCase.WAIT_GONE,
        Command.OpCase.WAIT_APP_VISIBLE,
        Command.OpCase.WAIT_SCREEN_STABLE,
        Command.OpCase.WAIT_STATE,
        Command.OpCase.WAIT_REACHABLE,
        Command.OpCase.WAIT_STABLE,
        Command.OpCase.WAIT_COUNT,
        Command.OpCase.WAIT_PERMISSION_PROMPT,
        Command.OpCase.AWAIT_TOAST,
        Command.OpCase.AWAIT_NOTIFICATION,
    )

/**
 * The packages [this] names: `wait_app_visible` / `wait_screen_stable`'s package, and every
 * selector's exact `PROPERTY_PACKAGE_NAME` match at its top level or in its (nested) `all_of`
 * (what an `app(pkg)` scope adds). Not inside `any_of` or a relation: there it does not say the
 * command is about that app.
 */
internal fun Command.packagesNamed(): Set<String> =
    buildSet {
        when (opCase) {
            Command.OpCase.WAIT_APP_VISIBLE -> add(waitAppVisible.packageName)
            Command.OpCase.WAIT_SCREEN_STABLE -> add(waitScreenStable.packageName)
            else -> Unit
        }
        selectors.forEach { selector ->
            selector.node.conjunction.forEach { part ->
                val match = part.match.takeIf { part.kindCase == Node.KindCase.MATCH }
                if (match != null && match.property == TextProperty.PROPERTY_PACKAGE_NAME &&
                    match.mode in setOf(MatchMode.MATCH_EXACT, MatchMode.MATCH_UNSPECIFIED)
                ) {
                    add(match.value)
                }
            }
        }
        remove("")
    }

/** Classify the original driver result before app-death attribution can replace its code. */
internal fun inputOutcome(command: Command, result: CommandResult): InputOutcome =
    when {
        !command.isMutation -> InputOutcome.INPUT_OUTCOME_NOT_APPLICABLE
        result.hasMutationStarted() && !result.mutationStarted -> InputOutcome.INPUT_OUTCOME_NOT_SENT
        result.mutationStarted && !result.hasError() &&
            result.outcomeCase != CommandResult.OutcomeCase.OUTCOME_NOT_SET -> InputOutcome.INPUT_OUTCOME_COMPLETED
        result.mutationStarted -> InputOutcome.INPUT_OUTCOME_UNKNOWN
        result.hasError() && !result.error.code.mayHaveMutated -> InputOutcome.INPUT_OUTCOME_NOT_SENT
        result.hasError() && result.error.code == io.github.noamcohen48.tap.api.v1.ErrorCode.ERR_ACTION_REJECTED &&
            result.error.detail in ACTION_REJECTIONS_BEFORE_INPUT ->
            InputOutcome.INPUT_OUTCOME_NOT_SENT
        else -> InputOutcome.INPUT_OUTCOME_UNKNOWN
    }

private val ACTION_REJECTIONS_BEFORE_INPUT =
    setOf(ErrorDetail.KEYGUARD_SECURE, ErrorDetail.ACTION_NOT_OFFERED, ErrorDetail.OUT_OF_RANGE, ErrorDetail.NOT_CLEARABLE)

/** Diagnostic queries left out of the event log: they read the device, they do not test it. */
private val UNLOGGED_OPS = setOf(Command.OpCase.DEVICE_INFO, Command.OpCase.DUMP_HIERARCHY)

/** Refused before the device looked at its screen, which therefore explains nothing. */
private val REJECTED_UNSEEN =
    setOf(
        ErrorCode.ERR_INVALID_REQUEST,
        ErrorCode.ERR_INVALID_SELECTOR,
        ErrorCode.ERR_UNSUPPORTED,
        ErrorCode.ERR_UNAUTHENTICATED,
        ErrorCode.ERR_SESSION_MISMATCH,
        ErrorCode.ERR_DUPLICATE_OR_STALE,
    )

/** Commands that read the driver's notification listener: the server gives it access first. */
private val NOTIFICATION_OPS =
    setOf(
        Command.OpCase.AWAIT_NOTIFICATION,
        Command.OpCase.LIST_NOTIFICATIONS,
        Command.OpCase.OPEN_NOTIFICATION,
        Command.OpCase.DISMISS_NOTIFICATION,
    )

/** How often a wait ended for a death sends `CANCEL` again until the driver answers. */
private const val CANCEL_RETRY_MS = 50L
