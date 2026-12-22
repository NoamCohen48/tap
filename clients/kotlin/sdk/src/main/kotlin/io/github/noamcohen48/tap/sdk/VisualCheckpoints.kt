package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.CommandResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Capture policy for integrations that supply their own checkpoint indices or limits.
 * Returning null from [reserve] skips capture for that command.
 */
class VisualCheckpoints(
    internal val reserve: () -> Int?,
    internal val record: (VisualStep) -> Unit,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<VisualCheckpoints>
}

/**
 * Delivers tap and element-wait replies to [onCheckpoint] within [block]. Use inside [tapScope]
 * or the runner's test scope. The SDK writes no files and retains no frames.
 *
 * The sink runs inline after a command result is received, including command errors. An
 * exception from the sink propagates after the command has run. Concurrent child coroutines
 * can call the sink concurrently. Indices start at one and describe dispatch order within
 * this scope. A nested capture uses its own sink for its commands.
 */
suspend fun <T> captureVisualCheckpoints(
    onCheckpoint: (VisualStep) -> Unit,
    block: suspend CoroutineScope.() -> T,
): T {
    val index = AtomicInteger()
    return withContext(VisualCheckpoints(index::incrementAndGet, onCheckpoint), block)
}

/** What Tap knows about dispatch. Completion says nothing about the app's reaction. */
enum class InputOutcome { NOT_SENT, COMPLETED, UNKNOWN, NOT_APPLICABLE }

enum class CheckpointStatus { NOT_REQUESTED, CAPTURED, UNAVAILABLE, INTERRUPTED, SKIPPED }

/** A daemon-clock interval and request identity shared with the command event and logs. */
data class CommandEvidence(
    val clockId: String,
    val attachedDeviceId: String,
    val generation: Long,
    val requestId: Long?,
    val startedMonotonicNs: Long,
    val finishedMonotonicNs: Long,
    val inputOutcome: InputOutcome,
    val checkpointStatus: CheckpointStatus?,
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
        CheckpointStatus.entries.firstOrNull { "CHECKPOINT_STATUS_${it.name}" == evidence.checkpointStatus.name },
        if (evidence.hasAfterEvidenceId()) evidence.afterEvidenceId else null,
        if (evidence.hasBeforeEvidenceId()) evidence.beforeEvidenceId else null,
    )
}

/** Coordinates in default-display pixels, before scaling to the report image. */
data class VisualTouch(val x: Int, val y: Int)

/** Original driver JPEG and geometry in unscaled default-display pixels. */
class VisualFrame(
    val jpeg: ByteArray,
    val screenWidth: Int,
    val screenHeight: Int,
    val targets: List<Bounds>,
    val touch: VisualTouch?,
)

/**
 * One command reply. The monotonic start and finish mark the client RPC, in nanoseconds on
 * this JVM's clock. A reply can contain a command error, a frame, or both.
 */
data class VisualStep(
    val index: Int,
    val serial: String,
    val generation: Long,
    val description: String,
    val tap: Boolean,
    val durationMs: Long,
    val error: ErrorCode? = null,
    val matchCount: Int? = null,
    val observedText: String? = null,
    val frame: VisualFrame? = null,
    val operation: String = if (tap) "tap" else "wait",
    val requestId: Long = 0L,
    val startedMonotonicNs: Long = 0L,
    val finishedMonotonicNs: Long = 0L,
    val errorDetail: String? = null,
    val evidence: CommandEvidence? = null,
)

internal fun CommandResult.visualStep(
    index: Int,
    serial: String,
    generation: Long,
    description: String,
    op: Command.OpCase,
    startedNs: Long,
    finishedNs: Long,
): VisualStep {
    val visual = visualCheckpoint
    val frame =
        if (!visual.jpeg.isEmpty && visual.screenWidth > 0 && visual.screenHeight > 0) {
            VisualFrame(
                visual.jpeg.toByteArray(),
                visual.screenWidth,
                visual.screenHeight,
                visual.targetsList.map { Bounds(it.left, it.top, it.right, it.bottom) },
                if (visual.hasTouchX() && visual.hasTouchY()) VisualTouch(visual.touchX, visual.touchY) else null,
            )
        } else {
            null
        }
    return VisualStep(
        index, serial, generation, description, op == Command.OpCase.TAP, durationMs,
        error = error.takeIf { hasError() }?.code?.toModel(),
        matchCount = error.takeIf { it.hasMatchCount() }?.matchCount,
        observedText = visual.observedText.takeIf { visual.hasObservedText() },
        frame = frame,
        operation = op.name.lowercase(),
        requestId = requestId,
        startedMonotonicNs = startedNs,
        finishedMonotonicNs = finishedNs,
        errorDetail = error.takeIf { it.hasDetail() }?.detail,
        evidence = evidenceOrNull(),
    )
}

internal fun Command.visualDescription(): String? =
    when (opCase) {
        Command.OpCase.TAP -> "Tap ${describe(tap.selector)}"
        Command.OpCase.WAIT_VISIBLE ->
            if (waitVisible.exactlyOne) "Exactly one match for ${describe(waitVisible.selector)}"
            else "${describe(waitVisible.selector)} is visible"
        Command.OpCase.WAIT_GONE -> "${describe(waitGone.selector)} is gone"
        Command.OpCase.WAIT_STATE -> "${describe(waitState.selector)} satisfies ${describe(waitState.condition)}"
        else -> null
    }
