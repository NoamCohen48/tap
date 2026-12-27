package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.HistoryEntry as EntryProto
import io.github.noamcohen48.tap.api.v1.HistoryPageInfo
import io.github.noamcohen48.tap.api.v1.HistoryServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.LogPriority as PriorityProto
import io.github.noamcohen48.tap.api.v1.ReadHistoryRequest
import io.github.noamcohen48.tap.api.v1.ReadHistoryResponse
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class HistoryTest {
    @Test
    fun `history reads retained pages and resumes with just the cursor and limit`() = runBlocking<Unit> {
        val requests = mutableListOf<ReadHistoryRequest>()
        val service = object : HistoryServiceGrpcKt.HistoryServiceCoroutineImplBase() {
            override suspend fun readHistory(request: ReadHistoryRequest): ReadHistoryResponse {
                requests += request
                return ReadHistoryResponse.newBuilder()
                    .addEntries(EntryProto.newBuilder().setMarker(if (request.hasCursor()) "end" else "start"))
                    .setPage(HistoryPageInfo.newBuilder().setNextCursor(if (request.hasCursor()) "" else "next"))
                    .build()
            }
        }
        val name = InProcessServerBuilder.generateName()
        val server = InProcessServerBuilder.forName(name).directExecutor().addService(service).build().start()
        val channel = InProcessChannelBuilder.forName(name).directExecutor().build()
        try {
            val pages = TapClient(name, channel).history.pages(
                HistoryQuery(
                    selection = HistorySelection(serials = listOf("phone"), recordingId = "retained"),
                    from = HistoryBound.Marker("checkout"),
                    until = HistoryBound.Entry(LogMarker("paid", 7, "log", "phone", Instant.EPOCH)),
                    includeLogs = true,
                    logFilter = HistoryLogFilter(minPriority = LogPriority.WARN, messageRegex = "network"),
                    limit = 1,
                ),
            ).toList()
            assertEquals(listOf(HistoryPayload.Marker("start"), HistoryPayload.Marker("end")), pages.flatMap { it.entries }.map { it.payload })
            val (first, next) = requests
            assertEquals(listOf("phone"), first.selection.serialsList)
            assertEquals("retained", first.selection.recordingId)
            assertEquals("checkout", first.fromMarker)
            assertEquals("log" to 7L, first.untilEntry.sourceId to first.untilEntry.sequence)
            assertEquals(PriorityProto.LOG_PRIORITY_WARN, first.logFilter.minPriority)
            assertEquals("network", first.logFilter.messageRegex)
            assertEquals("next", next.cursor)
            assertEquals(1, next.limit)
            assertFalse(next.hasSelection())
        } finally {
            channel.shutdownNow()
            server.shutdownNow()
        }
    }
}
