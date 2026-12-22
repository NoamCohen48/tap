package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.CommandResult

/** What Tap knows about dispatch. Completion says nothing about the app's reaction. */
enum class InputOutcome { NOT_SENT, COMPLETED, UNKNOWN, NOT_APPLICABLE }

/** A daemon-clock interval and request identity shared with the command event and logs. */
data class CommandEvidence(
    val clockId: String,
    val attachedDeviceId: String,
    val generation: Long,
    val requestId: Long?,
    val startedMonotonicNs: Long,
    val finishedMonotonicNs: Long,
    val inputOutcome: InputOutcome,
    /** The evidence of this command's failure ([Device.evidence]); null when none was captured. */
    val afterEvidenceId: String? = null,
    /** The screen the input was made on; null unless [EvidencePolicy.beforeInput] asked. */
    val beforeEvidenceId: String? = null,
)

internal fun CommandResult.evidenceOrNull(): CommandEvidence? {
    if (!hasEvidence()) return null
    val evidence = evidence
    return CommandEvidence(
        evidence.clockId, evidence.attachedDeviceId, evidence.sessionGeneration,
        evidence.requestId.takeIf { evidence.hasRequestId() },
        evidence.startedMonotonicNs, evidence.finishedMonotonicNs,
        InputOutcome.entries.firstOrNull { "INPUT_OUTCOME_${it.name}" == evidence.inputOutcome.name } ?: InputOutcome.UNKNOWN,
        if (evidence.hasAfterEvidenceId()) evidence.afterEvidenceId else null,
        if (evidence.hasBeforeEvidenceId()) evidence.beforeEvidenceId else null,
    )
}
