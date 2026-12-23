package io.github.noamcohen48.tap.daemon.appmap

import io.github.noamcohen48.tap.api.v1.AppMap
import io.github.noamcohen48.tap.api.v1.EvidenceMoment
import io.github.noamcohen48.tap.api.v1.EvidenceScreen
import io.github.noamcohen48.tap.api.v1.HistoryEntry
import io.github.noamcohen48.tap.api.v1.HistoryPageInfo
import io.github.noamcohen48.tap.api.v1.HistorySelection
import io.github.noamcohen48.tap.api.v1.LoggedEvent
import io.github.noamcohen48.tap.api.v1.ReadHistoryRequest
import io.github.noamcohen48.tap.api.v1.ReadHistoryResponse
import io.github.noamcohen48.tap.api.v1.ScreenEvidence
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.Selectors
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** How history entries become the steps of a map. */
class AppMapReaderTest {
    private class Kept(
        val before: Long?,
        val screen: StepScreen?,
        val packageName: String = APP,
        val device: String = "phone",
        val moment: EvidenceMoment =
            if (before == null) EvidenceMoment.EVIDENCE_MOMENT_CLOSING else EvidenceMoment.EVIDENCE_MOMENT_BEFORE_INPUT,
    )

    private val content = HashMap<String, EvidenceScreen>()
    private var ids = 0

    private fun call(
        value: LoggedEvent,
        device: String = "phone",
    ): HistoryEntry =
        HistoryEntry
            .newBuilder()
            .setSourceId("session")
            .setCall(value.toBuilder().setAttachedDeviceId(device).setSerial("$device-serial"))
            .build()

    private fun screen(value: Kept): HistoryEntry {
        val id = "k${ids++}"
        value.screen?.let {
            content[id] =
                EvidenceScreen
                    .newBuilder()
                    .addAllNodes(it.nodes)
                    .setDisplayWidth(it.displayWidth)
                    .setDisplayHeight(it.displayHeight)
                    .build()
        }
        val evidence =
            ScreenEvidence
                .newBuilder()
                .setEvidenceId(id)
                .setAttachedDeviceId(value.device)
                .setSerial("${value.device}-serial")
                .setPackageName(value.packageName)
                .setMoment(value.moment)
                .apply { value.before?.let(::setCallSeq) }
        return HistoryEntry
            .newBuilder()
            .setSourceId("session")
            .setEvidence(evidence)
            .build()
    }

    private fun map(
        vararg entries: HistoryEntry,
        packageName: String = "",
        maxVisits: Int = 100,
        pageSize: Int = 2,
    ): AppMap =
        runBlocking {
            val pages = entries.toList().chunked(pageSize)
            val history: suspend (ReadHistoryRequest) -> ReadHistoryResponse = { request ->
                val page = if (request.cursor.isEmpty()) 0 else request.cursor.toInt()
                val next = if (page + 1 < pages.size) "${page + 1}" else ""
                ReadHistoryResponse
                    .newBuilder()
                    .addAllEntries(pages.getOrElse(page) { emptyList() })
                    .setPage(HistoryPageInfo.newBuilder().setNextCursor(next))
                    .build()
            }
            AppMapReader(history, content::get, maxVisits).map(HistorySelection.getDefaultInstance(), packageName)
        }

    private fun AppMap.path() = lanesList.map { lane -> lane.visitsList.map { visit -> screensList.first { it.id == visit.screenId }.name } }

    @Test
    fun `a screen belongs to its call whichever was written first`() {
        val map =
            map(
                screen(Kept(1, page("Home"))),
                call(tap(1)),
                call(tap(2)),
                screen(Kept(2, page("Cart"))),
                screen(Kept(null, page("Paid"))),
            )
        assertEquals(listOf(listOf("Home", "Cart", "Paid")), map.path())
        assertEquals(listOf(1L, 2L, 0L), map.lanesList.single().visitsList.map { it.callSeq })
        assertEquals(2, map.arrowsCount)
        assertEquals(APP, map.packageName)
        assertEquals("phone-serial", map.lanesList.single().serial)
        assertTrue(map.issuesList.isEmpty())
    }

    @Test
    fun `screens kept after an input, a failure or a wait are not steps`() {
        val after = EvidenceMoment.EVIDENCE_MOMENT_AFTER_INPUT
        val failure = EvidenceMoment.EVIDENCE_MOMENT_AFTER_FAILURE
        val wait = EvidenceMoment.EVIDENCE_MOMENT_AFTER_WAIT
        val map =
            map(
                call(tap(1)),
                screen(Kept(1, page("Home"))),
                screen(Kept(1, page("Ripple"), moment = after)),
                screen(Kept(1, page("Toast"), moment = failure)),
                call(tap(2).toBuilder().setCommand(Commands.waitVisible(Selectors.text("Cart"))).build()),
                screen(Kept(2, page("Loading"), moment = wait)),
                call(tap(3)),
                screen(Kept(3, page("Cart"))),
            )
        assertEquals(listOf(listOf("Home", "Cart")), map.path())
        assertEquals(1L, map.arrowsList.single().passagesList.single().callSeq)
        assertTrue(map.issuesList.isEmpty())
    }

    @Test
    fun `two devices of one session keep their own paths`() {
        val map =
            map(
                call(tap(1)),
                call(tap(2), device = "tablet"),
                screen(Kept(2, page("Cart"), device = "tablet")),
                screen(Kept(1, page("Home"))),
                screen(Kept(null, page("Paid"))),
            )
        assertEquals(listOf(listOf("Home", "Paid"), listOf("Cart")), map.path())
        assertEquals(1, map.arrowsCount)
    }

    @Test
    fun `an input whose screen is not kept breaks the path and is reported`() {
        val map =
            map(
                call(tap(1)),
                screen(Kept(1, page("Home"))),
                call(tap(2)),
                screen(Kept(2, null)),
                call(tap(3)),
                screen(Kept(3, page("Paid"))),
            )
        assertEquals(listOf(listOf("Home", "Paid")), map.path())
        assertEquals(0, map.arrowsCount)
        assertTrue(map.issuesList.single().message.contains("steps without a screen (1)"))
    }

    @Test
    fun `the screen of another app is not kept but shows as an exit`() {
        val map =
            map(
                call(tap(1)),
                screen(Kept(1, page("Home"))),
                call(tap(2)),
                screen(Kept(2, null, packageName = "com.android.chrome")),
                call(tap(3)),
                screen(Kept(3, page("Welcome back"))),
                packageName = APP,
            )
        val home = map.screensList.first { it.name == "Home" }
        assertEquals(listOf("com.android.chrome"), home.exitsList.map { it.packageName })
        assertEquals("com.android.chrome", map.arrowsList.single().throughPackage)
        assertTrue(map.issuesList.isEmpty())
    }

    @Test
    fun `without a package the most launched app is drawn`() {
        val map = map(call(app(1, "launch", APP)), screen(Kept(2, null, packageName = "com.android.chrome")), call(tap(2)))
        assertEquals(APP, map.packageName)
    }

    @Test
    fun `a map stops at its limit and says so`() {
        val steps = (1L..6L).flatMap { listOf(call(tap(it)), screen(Kept(it, page("Home")))) }
        val map = map(*steps.toTypedArray(), maxVisits = 3)
        assertEquals(3, map.lanesList.single().visitsCount)
        assertTrue(map.issuesList.single().message.contains("stops after 3 steps"))
    }
}
