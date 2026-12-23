package io.github.noamcohen48.tap.daemon.appmap

import io.github.noamcohen48.tap.api.v1.AppMap
import io.github.noamcohen48.tap.api.v1.EvidenceMoment
import io.github.noamcohen48.tap.api.v1.EvidenceScreen
import io.github.noamcohen48.tap.api.v1.EvidenceStatus
import io.github.noamcohen48.tap.api.v1.HistoryEntry
import io.github.noamcohen48.tap.api.v1.HistoryIssue
import io.github.noamcohen48.tap.api.v1.HistoryIssueKind
import io.github.noamcohen48.tap.api.v1.HistorySelection
import io.github.noamcohen48.tap.api.v1.LoggedEvent
import io.github.noamcohen48.tap.api.v1.ReadHistoryRequest
import io.github.noamcohen48.tap.api.v1.ReadHistoryResponse
import io.github.noamcohen48.tap.api.v1.ScreenEvidence
import io.github.noamcohen48.tap.daemon.core.historyIssue

/**
 * Reads a history selection page by page into an [AppMapBuilder]; holds one screen at a time.
 * [content] is the structured screen kept under an evidence id, null when it is not kept.
 */
internal class AppMapReader(
    private val history: suspend (ReadHistoryRequest) -> ReadHistoryResponse,
    private val content: (evidenceId: String) -> EvidenceScreen?,
    private val maxVisits: Int = MAX_VISITS,
) {
    suspend fun map(
        selection: HistorySelection,
        packageName: String,
    ): AppMap {
        val app = packageName.ifEmpty { mainPackage(selection) } ?: return AppMap.newBuilder().setLookRule(ScreenLook.RULE).build()
        val builder = AppMapBuilder(app)
        val lanes = LinkedHashMap<String, Pairing>()
        var visits = 0
        val (complete, issues) =
            read(selection) { entry ->
                val kept = kept(entry)
                val device = kept?.attachedDeviceId ?: entry.call.attachedDeviceId
                if (kept == null && !entry.hasCall()) return@read true
                val lane =
                    lanes.getOrPut(device) {
                        val serial = kept?.serial ?: entry.call.serial
                        val startedAtMs = if (entry.hasCall()) entry.call.atEpochMs else entry.receivedAtMs
                        Pairing(builder.lane(device, entry.sourceId, serial, startedAtMs))
                    }
                if (kept == null) {
                    lane.call(entry.call)
                } else {
                    lane.screen(kept.callSeq.takeIf { kept.hasCallSeq() }, screen(kept, app))
                    visits++
                }
                visits < maxVisits
            }
        lanes.values.forEach { it.flush() }
        if (!complete) {
            val message = "the map stops after $maxVisits steps; select fewer sessions"
            builder.issue(historyIssue("", HistoryIssueKind.HISTORY_ISSUE_KIND_INCOMPLETE, message))
        }
        issues.distinct().forEach(builder::issue)
        return builder.build()
    }

    private suspend fun mainPackage(selection: HistorySelection): String? {
        val launched = HashMap<String, Int>()
        val seen = HashMap<String, Int>()
        read(selection) { entry ->
            if (entry.hasCall()) AppMapBuilder.launched(entry.call)?.let { launched.merge(it, 1, Int::plus) }
            kept(entry)?.packageName?.takeIf { it.isNotEmpty() }?.let { seen.merge(it, 1, Int::plus) }
            true
        }
        return (launched.ifEmpty { seen }).maxByOrNull { it.value }?.key
    }

    /** The screen [entry] keeps, when it was read before an input or when capture ended; else null. */
    private fun kept(entry: HistoryEntry): ScreenEvidence? =
        entry.evidence.takeIf {
            entry.hasEvidence() &&
                (it.moment == EvidenceMoment.EVIDENCE_MOMENT_BEFORE_INPUT || it.moment == EvidenceMoment.EVIDENCE_MOMENT_CLOSING)
        }

    private fun screen(
        kept: ScreenEvidence,
        app: String,
    ): StepScreen? {
        val read = content(kept.evidenceId) ?: return kept.packageName.takeIf { it.isNotEmpty() && it != app }?.let { StepScreen.otherApp(kept.evidenceId, it) }
        return StepScreen(
            evidenceId = kept.evidenceId,
            nodes = read.nodesList,
            displayWidth = read.displayWidth,
            displayHeight = read.displayHeight,
            hasPicture = kept.image.status == EvidenceStatus.EVIDENCE_STATUS_CAPTURED,
            target = kept.target.boundsList.singleOrNull(),
            touchX = kept.target.touchX.takeIf { kept.target.hasTouchX() },
            touchY = kept.target.touchY.takeIf { kept.target.hasTouchY() },
            locales = read.locales,
        )
    }

    /**
     * Joins calls with the screens read before them. A screen's entry is written once its capture and
     * its call have both ended, so either can come first; both come before the next input's.
     */
    private class Pairing(
        private val lane: AppMapBuilder.Lane,
    ) {
        private var call: LoggedEvent? = null
        private val early = LinkedHashMap<Long, StepScreen?>()

        fun call(next: LoggedEvent) {
            flush()
            if (next.seq in early) lane.add(LaneStep(next, early.remove(next.seq))) else call = next
        }

        fun screen(
            callSeq: Long?,
            screen: StepScreen?,
        ) {
            val waiting = call
            when {
                callSeq == null -> {
                    flush()
                    lane.add(LaneStep(null, screen))
                }

                waiting?.seq == callSeq -> {
                    call = null
                    lane.add(LaneStep(waiting, screen))
                }

                else -> early[callSeq] = screen
            }
        }

        fun flush() {
            call?.let { lane.add(LaneStep(it, null)) }
            call = null
        }
    }

    /** Every entry in time order until [take] returns false; whether it read to the end, and what is missing. */
    private suspend fun read(
        selection: HistorySelection,
        take: suspend (HistoryEntry) -> Boolean,
    ): Pair<Boolean, List<HistoryIssue>> {
        val issues = mutableListOf<HistoryIssue>()
        var request =
            ReadHistoryRequest
                .newBuilder()
                .setSelection(selection)
                .setLimit(PAGE)
                .build()
        while (true) {
            val page = history(request)
            issues += page.issuesList
            for (entry in page.entriesList) if (!take(entry)) return false to issues
            if (page.page.nextCursor.isEmpty()) return true to issues
            request =
                ReadHistoryRequest
                    .newBuilder()
                    .setCursor(page.page.nextCursor)
                    .setLimit(PAGE)
                    .build()
        }
    }

    private companion object {
        const val PAGE = 1000

        /** Keeps a map well under one gRPC message, and its reader's time bounded. */
        const val MAX_VISITS = 10_000
    }
}
