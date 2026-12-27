package io.github.noamcohen48.tap.daemon.appmap

import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.EvidenceMoment
import io.github.noamcohen48.tap.api.v1.EvidenceScreen
import io.github.noamcohen48.tap.api.v1.EvidenceStatus
import io.github.noamcohen48.tap.api.v1.HistoryEntry
import io.github.noamcohen48.tap.api.v1.HistoryIssueKind
import io.github.noamcohen48.tap.api.v1.LoggedEvent
import io.github.noamcohen48.tap.api.v1.ScreenEvidence
import io.github.noamcohen48.tap.daemon.core.historyIssue

/**
 * Turns history entries, from kept history or from a saved map, into the steps of an
 * [AppMapBuilder]: one lane per attached device, in the order the devices are first met. [laneId] names
 * the lane of a device.
 */
internal class MapFeed(
    private val builder: AppMapBuilder,
    private val packageName: String,
    private val maxVisits: Int = MAX_VISITS,
    private val laneId: (device: String) -> String = { it },
) {
    private val lanes = LinkedHashMap<String, Pairing>()
    private var visits = 0

    /**
     * Adds [entry], reading its [content] only when it is a step's screen; false when the map is full.
     * [cut]: steps just before it were left out of a saved map.
     */
    fun take(
        entry: HistoryEntry,
        cut: Boolean = false,
        content: () -> EvidenceScreen?,
    ): Boolean {
        val kept = kept(entry)
        if (kept == null && !entry.hasCall()) return true
        if (visits >= maxVisits) {
            val message = "the map stops after $maxVisits steps; use fewer sessions"
            builder.issue(historyIssue("", HistoryIssueKind.HISTORY_ISSUE_KIND_INCOMPLETE, message))
            return false
        }
        val device = kept?.attachedDeviceId ?: entry.call.attachedDeviceId
        val lane =
            lanes.getOrPut(device) {
                val serial = kept?.serial ?: entry.call.serial
                val startedAtMs = if (entry.hasCall()) entry.call.atEpochMs else entry.receivedAtMs
                Pairing(builder.lane(laneId(device), entry.sourceId, serial, startedAtMs, device))
            }
        if (cut) lane.cut()
        if (kept == null) {
            lane.call(entry.call)
        } else if (kept.moment in BETWEEN) {
            screen(kept, lane.typed, content(), packageName)?.let { lane.between(kept, it) }
        } else {
            if (kept.packageName == packageName && kept.hasAppVersion()) lane.steps.version(kept.appVersion)
            lane.screen(kept.callSeq.takeIf { kept.hasCallSeq() }, screen(kept, lane.typed, content(), packageName))
            visits++
        }
        return true
    }

    fun end() = lanes.values.forEach { it.flush() }

    /**
     * Joins calls with the screens read before them. A screen's entry is written once its capture and
     * its call have both ended, so either can come first; both come before the next input's.
     */
    private class Pairing(
        val steps: AppMapBuilder.Lane,
    ) {
        val typed = TypedValues()
        private var call: LoggedEvent? = null
        private val early = LinkedHashMap<Long, StepScreen?>()
        private val earlyBetween = HashMap<Long, Pair<ScreenEvidence, StepScreen>>()

        fun call(next: LoggedEvent) {
            flush()
            if (next.seq in early) steps.add(LaneStep(next, early.remove(next.seq))) else call = next
            earlyBetween.remove(next.seq)?.let { (kept, screen) -> between(kept, screen) }
        }

        /** The [screen] kept after a call, which comes after the one before it, but maybe not after the call. */
        fun between(
            kept: ScreenEvidence,
            screen: StepScreen,
        ) {
            if (kept.callSeq in early) {
                earlyBetween[kept.callSeq] = kept to screen
                return
            }
            // No screen was kept before the call that waits: it would have come first.
            if (call.let { it != null && it.seq <= kept.callSeq }) flush()
            steps.between(screen, kept.callSeq.takeIf { kept.moment == EvidenceMoment.EVIDENCE_MOMENT_AFTER_INPUT })
        }

        fun screen(
            callSeq: Long?,
            screen: StepScreen?,
        ) {
            val waiting = call
            when {
                callSeq == null -> {
                    flush()
                    steps.add(LaneStep(null, screen))
                }

                waiting?.seq == callSeq -> {
                    call = null
                    steps.add(LaneStep(waiting, screen))
                }

                else -> early[callSeq] = screen
            }
        }

        fun flush() {
            call?.let { steps.add(LaneStep(it, null)) }
            call = null
        }

        fun cut() {
            flush()
            early.clear()
            earlyBetween.clear()
            steps.cut()
        }
    }

    companion object {
        /** Keeps a map well under one gRPC message, and its reader's time bounded. */
        const val MAX_VISITS = 10_000

        private val STEPS = setOf(EvidenceMoment.EVIDENCE_MOMENT_BEFORE_INPUT, EvidenceMoment.EVIDENCE_MOMENT_CLOSING)

        /** The moments that are no step of a path, and show what may be gone by the next one. */
        val BETWEEN = setOf(EvidenceMoment.EVIDENCE_MOMENT_AFTER_INPUT, EvidenceMoment.EVIDENCE_MOMENT_AFTER_WAIT)

        /** The screen [entry] keeps, when a map is drawn from it; else null. */
        fun kept(entry: HistoryEntry): ScreenEvidence? = entry.evidence.takeIf { entry.hasEvidence() && (it.moment in STEPS || it.moment in BETWEEN) }

        /** Whether an input was made on the screen, or it is the last one. */
        fun step(kept: ScreenEvidence): Boolean = kept.moment in STEPS

        /** The next screen of a path as a map shows it, without what was [typed]. */
        private fun screen(
            kept: ScreenEvidence,
            typed: TypedValues,
            content: EvidenceScreen?,
            packageName: String,
        ): StepScreen? {
            val read = content?.let { typed.read(it, step(kept)) } ?: return screen(kept, null, packageName)
            return screen(kept, read.screen, packageName, read::hide)
        }

        fun screen(
            kept: ScreenEvidence,
            content: EvidenceScreen?,
            packageName: String,
            hide: (Command) -> Command = { it },
        ): StepScreen? {
            if (content == null) {
                return kept.packageName.takeIf { it.isNotEmpty() && it != packageName }?.let { StepScreen.otherApp(kept.evidenceId, it) }
            }
            return StepScreen(
                evidenceId = kept.evidenceId,
                nodes = content.nodesList,
                displayWidth = content.displayWidth,
                displayHeight = content.displayHeight,
                hasPicture = kept.image.status == EvidenceStatus.EVIDENCE_STATUS_CAPTURED,
                target = kept.target.boundsList.singleOrNull(),
                touchX = kept.target.touchX.takeIf { kept.target.hasTouchX() },
                touchY = kept.target.touchY.takeIf { kept.target.hasTouchY() },
                locales = content.locales,
                nightMode = content.nightMode,
                fontScale = content.fontScale,
                toasts = content.toastsList,
                hide = hide,
            )
        }
    }
}
