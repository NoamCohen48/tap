package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.DeleteHistoryRecordingRequest
import io.github.noamcohen48.tap.api.v1.HistoryEntry as EntryProto
import io.github.noamcohen48.tap.api.v1.HistoryEntryId
import io.github.noamcohen48.tap.api.v1.HistoryIssue as IssueProto
import io.github.noamcohen48.tap.api.v1.HistoryLogFilter as FilterProto
import io.github.noamcohen48.tap.api.v1.HistoryRecording as RecordingProto
import io.github.noamcohen48.tap.api.v1.HistorySelection as SelectionProto
import io.github.noamcohen48.tap.api.v1.HistorySource as SourceProto
import io.github.noamcohen48.tap.api.v1.ListHistoryRecordingsRequest
import io.github.noamcohen48.tap.api.v1.ListHistorySourcesRequest
import io.github.noamcohen48.tap.api.v1.LogPriority as PriorityProto
import io.github.noamcohen48.tap.api.v1.ReadHistoryRequest
import io.github.noamcohen48.tap.api.v1.StartHistoryRecordingRequest
import io.github.noamcohen48.tap.api.v1.StopHistoryRecordingRequest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Each nonempty filter must match. IDs remain usable after an attachment ends. */
data class HistorySelection(
    val connectionIds: List<String> = emptyList(),
    val sourceIds: List<String> = emptyList(),
    val serials: List<String> = emptyList(),
    val recordingId: String? = null,
)

sealed interface HistoryBound {
    data class Time(val at: Instant) : HistoryBound

    /** The newest matching marker on each selected device. */
    data class Marker(val name: String) : HistoryBound

    /** Exactly this marker, included ([DeviceLog.mark]). A name with a secret in it is kept redacted, and only this finds it. */
    data class Entry(val marker: LogMarker) : HistoryBound
}

data class HistoryLogFilter(
    val packages: List<String> = emptyList(),
    val minPriority: LogPriority? = null,
    val tags: List<String> = emptyList(),
    val messageRegex: String? = null,
    val includeActions: Boolean = true,
    val includeDriverLines: Boolean = false,
)

data class HistoryQuery(
    val selection: HistorySelection = HistorySelection(),
    val from: HistoryBound? = null,
    val until: HistoryBound? = null,
    val step: String? = null,
    val includeLogs: Boolean = false,
    val logFilter: HistoryLogFilter? = null,
    val newestFirst: Boolean = false,
    val limit: Int = 200,
)

data class HistoryIssue(val sourceId: String?, val kind: String, val message: String, val missingEntries: ULong)

data class HistorySource(
    val id: String,
    val connectionId: String?,
    val attachedDeviceId: String?,
    val serial: String?,
    val clockId: String,
    val closed: Boolean,
    val lastSequence: ULong,
    val retainedBytes: ULong,
    val issues: List<HistoryIssue>,
)

sealed interface HistoryPayload {
    data class Line(val value: LogLine) : HistoryPayload
    data class Action(val value: LogAction) : HistoryPayload
    data class Marker(val name: String) : HistoryPayload
    data class Death(val value: AppDeath) : HistoryPayload
    data class Gap(val reason: String) : HistoryPayload

    /** The daemon's redacted event in proto3 JSON, using the original proto field names. */
    data class Call(val operation: String?, val ok: Boolean, val indeterminate: Boolean, val json: String) : HistoryPayload

    /**
     * A screen kept around a call ([EvidencePolicy.beforeInput]): [EvidenceInfo.callSeq] names the
     * call and [EvidenceInfo.moment] its side of it. Read it with [TapClient.evidence] and its id.
     */
    data class Evidence(val value: EvidenceInfo) : HistoryPayload

    /** An entry kind this SDK does not recognize. */
    data object Unknown : HistoryPayload
}

data class HistoryEntry(
    val sourceId: String,
    val sequence: ULong,
    val receivedAt: Instant,
    val receivedMonotonicNs: Long,
    val serial: String?,
    val attachedDeviceId: String?,
    val payload: HistoryPayload,
)

data class HistoryPage(
    val entries: List<HistoryEntry>,
    val sources: List<HistorySource>,
    val issues: List<HistoryIssue>,
    val nextCursor: String?,
    val through: Instant,
)

data class HistorySpan(val sourceId: String, val afterSequence: ULong, val throughSequence: ULong?)

data class HistoryRecording(
    val id: String,
    val connectionId: String,
    val name: String,
    val startedAt: Instant,
    val stoppedAt: Instant?,
    val spans: List<HistorySpan>,
    val issues: List<HistoryIssue>,
    val retainedBytes: ULong,
)

private fun HistoryBound.Entry.toProto(): HistoryEntryId =
    HistoryEntryId.newBuilder().setSourceId(marker.sourceId).setSequence(marker.cursor).build()

/** Read the daemon's retained activity, including after detach, without opening a session. */
class History internal constructor(private val client: TapClient) {
    suspend fun read(query: HistoryQuery = HistoryQuery(), timeout: Duration = 30.seconds): HistoryPage {
        require(query.logFilter == null || query.includeLogs) { "log filters require includeLogs" }
        val request = ReadHistoryRequest.newBuilder().apply {
            selection = query.selection.toProto()
            when (val from = query.from) {
                is HistoryBound.Time -> fromTimeMs = from.at.toEpochMilli()
                is HistoryBound.Marker -> fromMarker = from.name
                is HistoryBound.Entry -> fromEntry = from.toProto()
                null -> Unit
            }
            when (val end = query.until) {
                is HistoryBound.Time -> untilTimeMs = end.at.toEpochMilli()
                is HistoryBound.Marker -> untilMarker = end.name
                is HistoryBound.Entry -> untilEntry = end.toProto()
                null -> Unit
            }
            query.step?.let(::setStep)
            includeLogs = query.includeLogs
            query.logFilter?.let { logFilter = it.toProto() }
            newestFirst = query.newestFirst
            limit = checkedLimit(query.limit)
        }.build()
        return readPage(request, timeout)
    }

    suspend fun resume(cursor: String, limit: Int = 200, timeout: Duration = 30.seconds): HistoryPage =
        readPage(ReadHistoryRequest.newBuilder().setCursor(cursor).setLimit(checkedLimit(limit)).build(), timeout)

    /** A cold flow over the first page and its cursors. The timeout applies to each RPC. */
    fun pages(query: HistoryQuery = HistoryQuery(), timeout: Duration = 30.seconds): Flow<HistoryPage> = flow {
        var page = read(query, timeout)
        while (true) {
            emit(page)
            val cursor = page.nextCursor ?: break
            page = resume(cursor, query.limit, timeout)
        }
    }

    /**
     * Writes the screens [page] has entries for ([HistoryPayload.Evidence]) to [dir], as
     * [ScreenEvidence.saveTo] does, and returns the paths. The names sort in the order it happened.
     * A screen retention removed since the page was read is left out. For a whole step, time range
     * or recording, save each of [pages].
     */
    suspend fun saveEvidence(page: HistoryPage, dir: Path): List<Path> =
        page.entries.flatMap { entry ->
            val info = (entry.payload as? HistoryPayload.Evidence)?.value ?: return@flatMap emptyList()
            val evidence =
                try {
                    client.evidence(info.evidenceId)
                } catch (failure: ServerException) {
                    if (failure.reason == FailureReason.UNKNOWN_EVIDENCE) return@flatMap emptyList()
                    throw failure
                }
            val at = SAVED_AT.format(entry.receivedAt)
            val name = "$at-${entry.sequence.toString().padStart(6, '0')}-${info.serial.replace(Regex("[^\\w.-]"), "_")}-${info.moment.name.lowercase()}"
            evidence.saveTo(dir, name)
        }

    suspend fun sources(selection: HistorySelection = HistorySelection(), timeout: Duration = 30.seconds): List<HistorySource> =
        mapped {
            stub(timeout).listHistorySources(ListHistorySourcesRequest.newBuilder().setSelection(selection.toProto()).build())
                .sourcesList.map { it.toModel() }
        }

    suspend fun startRecording(connectionId: String, name: String, timeout: Duration = 30.seconds): HistoryRecording =
        mapped {
            stub(timeout).startHistoryRecording(
                StartHistoryRecordingRequest.newBuilder().setConnectionId(connectionId).setName(name).build(),
            ).recording.toModel()
        }

    suspend fun stopRecording(recordingId: String, timeout: Duration = 30.seconds): HistoryRecording =
        mapped {
            stub(timeout).stopHistoryRecording(StopHistoryRecordingRequest.newBuilder().setRecordingId(recordingId).build())
                .recording.toModel()
        }

    suspend fun recordings(connectionIds: List<String> = emptyList(), timeout: Duration = 30.seconds): List<HistoryRecording> =
        mapped {
            stub(timeout).listHistoryRecordings(ListHistoryRecordingsRequest.newBuilder().addAllConnectionIds(connectionIds).build())
                .recordingsList.map { it.toModel() }
        }

    suspend fun deleteRecording(recordingId: String, timeout: Duration = 30.seconds) {
        mapped {
            stub(timeout).deleteHistoryRecording(DeleteHistoryRecordingRequest.newBuilder().setRecordingId(recordingId).build())
        }
    }

    private suspend fun readPage(request: ReadHistoryRequest, timeout: Duration): HistoryPage = mapped {
        val response = stub(timeout).readHistory(request)
        val sources = response.sourcesList.map { it.toModel() }
        val byId = sources.associateBy(HistorySource::id)
        HistoryPage(
            response.entriesList.map { it.toModel(byId[it.sourceId]) },
            sources,
            response.issuesList.map { it.toModel() },
            response.page.nextCursor.ifEmpty { null },
            Instant.ofEpochMilli(response.page.throughTimeMs),
        )
    }

    private fun stub(timeout: Duration) = client.historyStub.withDeadlineAfter(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)

    private fun checkedLimit(limit: Int): Int {
        require(limit in 1..5000) { "limit must be in 1..5000" }
        return limit
    }
}

private val SAVED_AT = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmssSSS'Z'").withZone(ZoneOffset.UTC)

private fun HistorySelection.toProto(): SelectionProto = SelectionProto.newBuilder().apply {
    addAllConnectionIds(connectionIds)
    addAllSourceIds(sourceIds)
    addAllSerials(serials)
    this@toProto.recordingId?.let(::setRecordingId)
}.build()

private fun HistoryLogFilter.toProto(): FilterProto = FilterProto.newBuilder().apply {
    addAllPackages(packages)
    addAllTags(tags)
    this@toProto.minPriority?.let { setMinPriority(PriorityProto.forNumber(it.ordinal + 1)) }
    this@toProto.messageRegex?.let(::setMessageRegex)
    excludeActions = !includeActions
    setIncludeDriverLines(this@toProto.includeDriverLines)
}.build()

private fun IssueProto.toModel() =
    HistoryIssue(sourceId.ifEmpty { null }, kind.name.removePrefix("HISTORY_ISSUE_KIND_"), message, missingEntries.toULong())

private fun SourceProto.toModel() = HistorySource(
    id,
    when {
        hasDeviceLog() -> deviceLog.connectionId
        hasConnection() -> connection.connectionId
        else -> null
    },
    deviceLog.attachedDeviceId.ifEmpty { null },
    deviceLog.serial.ifEmpty { null },
    clockId,
    closed,
    lastSequence.toULong(),
    retainedBytes.toULong(),
    issuesList.map { it.toModel() },
)

private fun EntryProto.toModel(source: HistorySource?): HistoryEntry {
    val payload = when (kindCase) {
        EntryProto.KindCase.LINE -> HistoryPayload.Line(line.toModel())
        EntryProto.KindCase.ACTION -> HistoryPayload.Action(action.toModel())
        EntryProto.KindCase.MARKER -> HistoryPayload.Marker(marker)
        EntryProto.KindCase.CALL -> HistoryPayload.Call(
            when {
                call.hasCommand() -> call.command.opCase.name.lowercase()
                call.hasApp() -> call.app.operation
                call.hasDevice() -> call.device.operation
                else -> null
            },
            !call.hasError() && !call.hasFailure() && !call.indeterminate,
            call.indeterminate,
            eventJson(call).toString(),
        )
        EntryProto.KindCase.DEATH -> HistoryPayload.Death(death.death.toModel(death.serial))
        EntryProto.KindCase.EVIDENCE -> HistoryPayload.Evidence(EvidenceInfo(evidence))
        EntryProto.KindCase.GAP -> HistoryPayload.Gap(gap)
        else -> HistoryPayload.Unknown
    }
    return HistoryEntry(
        sourceId,
        sequence.toULong(),
        Instant.ofEpochMilli(receivedAtMs),
        receivedMonotonicNs,
        when (kindCase) {
            EntryProto.KindCase.CALL -> call.serial.ifEmpty { null }
            EntryProto.KindCase.DEATH -> death.serial.ifEmpty { null }
            EntryProto.KindCase.EVIDENCE -> evidence.serial.ifEmpty { null }
            else -> source?.serial
        },
        when (kindCase) {
            EntryProto.KindCase.CALL -> call.attachedDeviceId.ifEmpty { null }
            EntryProto.KindCase.DEATH -> death.attachedDeviceId.ifEmpty { null }
            EntryProto.KindCase.EVIDENCE -> evidence.attachedDeviceId.ifEmpty { null }
            else -> source?.attachedDeviceId
        },
        payload,
    )
}

private fun RecordingProto.toModel() = HistoryRecording(
    id,
    connectionId,
    name,
    Instant.ofEpochMilli(startedAtMs),
    stoppedAtMs.takeIf { hasStoppedAtMs() }?.let(Instant::ofEpochMilli),
    spansList.map {
        HistorySpan(it.sourceId, it.afterSequence.toULong(), if (it.hasThroughSequence()) it.throughSequence.toULong() else null)
    },
    issuesList.map { it.toModel() },
    retainedBytes.toULong(),
)
