package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.CommandResult

/** Base of everything the client raises deliberately. */
open class TapException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause) {
    /**
     * What the failed call did to the device. Only [CallOutcome.NOT_STARTED] says that nothing was
     * changed; after anything else look at the device before you repeat the call.
     */
    var outcome: CallOutcome = CallOutcome.UNKNOWN
        internal set
}

/** What a failed call did to the device ([TapException.outcome]). */
enum class CallOutcome {
    /** Nothing that could change the device was sent: the call can be repeated. */
    NOT_STARTED,

    /** The device was changed, or answered a request to change it, and the call failed after that. */
    FAILED_AFTER_START,

    /**
     * A change may have been sent and nothing says what became of it. Also what an exception has
     * when the server never answered.
     */
    UNKNOWN,
}

/**
 * Runs a later step of a call that already [changed] the device: its failure is the call's, and must not
 * say [CallOutcome.NOT_STARTED], which promises that the whole call can be repeated.
 */
internal inline fun <T> afterChange(
    changed: Boolean = true,
    step: () -> T,
): T =
    try {
        step()
    } catch (failure: TapException) {
        if (changed && failure.outcome == CallOutcome.NOT_STARTED) failure.outcome = CallOutcome.FAILED_AFTER_START
        throw failure
    }

/** What a failed driver command did, from the server's word on its input. */
private fun commandOutcome(
    evidence: CommandEvidence?,
    code: ErrorCode? = null,
): CallOutcome =
    when {
        evidence == null || code == ErrorCode.INDETERMINATE -> CallOutcome.UNKNOWN
        else ->
            when (evidence.inputOutcome) {
                InputOutcome.NOT_SENT, InputOutcome.NOT_APPLICABLE -> CallOutcome.NOT_STARTED
                InputOutcome.COMPLETED -> CallOutcome.FAILED_AFTER_START
                InputOutcome.UNKNOWN -> CallOutcome.UNKNOWN
            }
    }

/**
 * The host server rejected or failed a call (unknown connection or device, bad argument, driver
 * start failure, ...). [status] is the gRPC status code name; [reason] is the server's structured
 * failure reason, [FailureReason.UNSPECIFIED] when the failure did not come from the daemon.
 */
class ServerException(
    val status: String,
    val details: String,
    cause: Throwable? = null,
    val reason: FailureReason = FailureReason.UNSPECIFIED,
) : TapException("$status: $details", cause)

/**
 * A driver command's outcome was `error`. [code] is the protocol error code; [detail] refines it
 * (e.g. `NOT_FOUND`/`END_REACHED`); `TRANSPORT_LOST`/`INDETERMINATE` carry the transmission
 * state in [detail]. Never retry a mutation on `INDETERMINATE`. [requestId] and [generation]
 * identify the command in the driver and daemon logs.
 */
open class CommandException(
    val code: ErrorCode,
    val detail: String?,
    /** The driver's human-readable explanation, when it gave one. */
    val driverMessage: String?,
    val operation: String,
    val serial: String,
    val selector: String?,
    val requestId: Long,
    val generation: Long,
    val durationMs: Long,
    /** Why the selector found no node, read on the device after a `NOT_FOUND`; null otherwise. */
    val narrowing: SelectorNarrowing? = null,
    /** For `AUT_CRASHED` / `AUT_ANR`: the app's death that replaced the code; null otherwise. */
    val appDeath: AppDeath? = null,
    val evidence: CommandEvidence? = null,
) : TapException(
        buildString {
            append(code.name)
            if (detail != null) append('/').append(detail)
            append(" during ").append(operation)
            if (selector != null) append(' ').append(selector)
            append(" on ").append(serial)
            append(" (request $requestId, generation $generation, $durationMs ms)")
            if (driverMessage != null) append(": ").append(driverMessage)
            if (narrowing != null) append('\n').append(narrowing.explain())
        },
    ) {
    init {
        outcome = commandOutcome(evidence, code)
    }

    val inputOutcome: InputOutcome get() = evidence?.inputOutcome ?: InputOutcome.UNKNOWN

    /** The screen this command left when it failed, for [Device.evidence]; null when none was captured. */
    val evidenceId: String? get() = evidence?.afterEvidenceId

    internal constructor(
        result: CommandResult,
        operation: String,
        serial: String,
        selector: String?,
        selectors: List<io.github.noamcohen48.tap.api.v1.Selector> = emptyList(),
    ) : this(
        code = result.error.code.toModel(),
        detail = if (result.error.hasDetail()) result.error.detail else null,
        driverMessage = if (result.error.hasMessage()) result.error.message else null,
        operation = operation,
        serial = serial,
        selector = selector,
        requestId = result.requestId,
        generation = result.sessionGeneration,
        durationMs = result.durationMs,
        narrowing = result.error.narrowingOrNull(selectors),
        appDeath = if (result.error.hasAppDeath()) result.error.appDeath.toModel(serial) else null,
        evidence = result.evidenceOrNull(),
    )

    internal companion object {
        /** The exception for a failed [result]: [AppNotInstalledException] when that is why. */
        fun of(
            result: CommandResult,
            operation: String,
            serial: String,
            selector: String?,
            selectors: List<io.github.noamcohen48.tap.api.v1.Selector> = emptyList(),
        ): CommandException =
            if (result.error.code == io.github.noamcohen48.tap.api.v1.ErrorCode.ERR_AUT_NOT_INSTALLED) {
                AppNotInstalledException(result, operation, serial, selector, selectors)
            } else {
                CommandException(result, operation, serial, selector, selectors)
            }.also { if (it.evidence == null && result.hasMutationStarted() && !result.mutationStarted) it.outcome = CallOutcome.NOT_STARTED }
    }
}

/**
 * A command or wait found nothing because the app it names is not installed: a selector inside
 * `device.app(pkg)` (or with `pkg(...)`), `App.awaitVisible`, or a toast or notification wait
 * with a package. [code] is `AUT_NOT_INSTALLED` and [detail] the code it replaced (`NOT_FOUND`,
 * `WAIT_TIMEOUT`). No input was sent.
 */
class AppNotInstalledException internal constructor(
    result: CommandResult,
    operation: String,
    serial: String,
    selector: String?,
    selectors: List<io.github.noamcohen48.tap.api.v1.Selector>,
) : CommandException(result, operation, serial, selector, selectors) {
    /** The package that is not installed. */
    val packageName: String = result.error.packageName
}

/**
 * A wait ran out of time. Carries what was observed so the failure is diagnosable without a
 * rerun: [reason] and [matchCount] for the waits the device runs (`visible`, `one`, `gone`, the
 * state waits, `App.awaitVisible`, `App.awaitScreenStable`), [lastState] for a state wait whose node
 * never reached the state, [lastObservation] and [polls] for the ones the client polls.
 */
class WaitTimeoutException(
    val description: String,
    val serial: String,
    val elapsedMs: Long,
    val polls: Int = 0,
    val lastObservation: String? = null,
    cause: Throwable? = null,
    /** Why the device-side condition was still unmet at its last poll; null for client-polled waits. */
    val reason: WaitReason? = null,
    /** Matches at the last poll of `visible` / `one` / `gone` (capped at 1000). */
    val matchCount: Int? = null,
    /** A state wait's node as the device read it at the end ([WaitReason.STATE_NOT_REACHED]); null otherwise. */
    val lastState: ElementSnapshot? = null,
    /** With [WaitReason.STATE_NOT_REACHED]: each part of the condition on that same node, and whether it held. */
    val conditionParts: List<ConditionPart> = emptyList(),
    /**
     * With [reason] [WaitReason.NO_MATCH] from `visible` / `one` / `reachable` / a state wait: which part of the
     * selector ruled the nodes out, read after the deadline. Null otherwise.
     */
    val narrowing: SelectorNarrowing? = null,
    val evidence: CommandEvidence? = null,
    /** The screen when the time ran out, for [Device.evidence]; null when none was captured. */
    val evidenceId: String? = evidence?.afterEvidenceId,
    /** Why a wait the client polls has no [evidenceId] although evidence is on; null otherwise. */
    val evidenceMissing: String? = null,
) : TapException(
        buildString {
            append("Timed out after ${elapsedMs}ms waiting for $description on $serial")
            if (polls > 0) append(" ($polls polls)")
            if (reason != null) append("; ").append(reason.name).append(matchCount?.let { " ($it matches)" } ?: "")
            if (lastObservation != null) append("; last observed: $lastObservation")
            conditionParts.forEach { part ->
                append("\n  ").append(part.part).append(if (part.holds) ": yes" else ": no")
                if (!part.holds && part.observed != null) append(" (").append(part.observed).append(')')
            }
            if (narrowing != null) append('\n').append(narrowing.explain())
        },
        cause,
    ) {
    init {
        outcome = commandOutcome(evidence)
    }

    internal companion object {
        /** From a device `WAIT_TIMEOUT` result: its `detail`, `match_count` and `last_state`. */
        fun of(
            result: CommandResult,
            description: String,
            serial: String,
            lastObservation: String? = null,
            condition: io.github.noamcohen48.tap.api.v1.Node? = null,
            selectors: List<io.github.noamcohen48.tap.api.v1.Selector> = emptyList(),
        ): WaitTimeoutException {
            val state = if (result.error.hasLastState()) result.error.lastState.toModel() else null
            return WaitTimeoutException(
                description,
                serial,
                result.durationMs,
                lastObservation =
                    lastObservation
                        ?: state?.let { "text=${it.text} enabled=${it.enabled} checked=${it.checked} focused=${it.focused}" }
                        ?: result.error.message.takeIf { result.error.detail == WaitReason.OBSCURED.name && it.isNotEmpty() },
                reason = if (result.error.hasDetail()) WaitReason.of(result.error.detail) else null,
                matchCount = if (result.error.hasMatchCount()) result.error.matchCount else null,
                lastState = state,
                conditionParts = condition?.let { conditionParts(it, result.error) }.orEmpty(),
                narrowing = result.error.narrowingOrNull(selectors),
                evidence = result.evidenceOrNull(),
            )
        }
    }
}

/** An AUT lifecycle postcondition did not hold (process still alive, window never appeared...). */
class AppLifecycleException(
    message: String,
    cause: Throwable? = null,
) : TapException(message, cause)

/**
 * Another session — in this process or any other — holds the device, and [DeviceOptions.waitForDevice]
 * was zero or ran out. The device is fine; try later or pick another serial.
 */
class DeviceBusyException(
    message: String,
    cause: Throwable? = null,
) : TapException(message, cause)

/**
 * The device's session journal keeps it out of service (a mutation whose outcome could not be
 * proven, a corrupt journal, an uncertain ADB cleanup). It stays unusable until an explicit
 * reset; retrying or waiting does not help.
 */
class DeviceQuarantinedException(
    val serial: String,
    message: String,
    cause: Throwable? = null,
) : TapException(message, cause)

/**
 * A suspending framework call was made outside its owning scope: `tapTest { ... }` without an
 * active `@TapTest` binding, a nested `tapTest`/`tapScope`, or a `Device`/`App`/`Element` call
 * from a coroutine that is not a child of that scope (for example `GlobalScope`). Scripts must
 * wrap device use in `tapScope { ... }`; JUnit tests must use `tapTest { ... }`.
 */
class TapUsageException(
    message: String,
    cause: Throwable? = null,
) : TapException(message, cause)
