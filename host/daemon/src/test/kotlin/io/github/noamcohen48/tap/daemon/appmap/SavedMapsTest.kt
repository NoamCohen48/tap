package io.github.noamcohen48.tap.daemon.appmap

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.AppCall
import io.github.noamcohen48.tap.api.v1.AppMap
import io.github.noamcohen48.tap.api.v1.AppVersion
import io.github.noamcohen48.tap.api.v1.CrawlReport
import io.github.noamcohen48.tap.api.v1.EditMapRequest
import io.github.noamcohen48.tap.api.v1.EvidenceMoment
import io.github.noamcohen48.tap.api.v1.EvidencePart
import io.github.noamcohen48.tap.api.v1.EvidenceScreen
import io.github.noamcohen48.tap.api.v1.EvidenceStatus
import io.github.noamcohen48.tap.api.v1.HideScreen
import io.github.noamcohen48.tap.api.v1.HistoryEntry
import io.github.noamcohen48.tap.api.v1.HistorySelection
import io.github.noamcohen48.tap.api.v1.LoggedEvent
import io.github.noamcohen48.tap.api.v1.MergeScreens
import io.github.noamcohen48.tap.api.v1.ReadHistoryResponse
import io.github.noamcohen48.tap.api.v1.RenameScreen
import io.github.noamcohen48.tap.api.v1.ScreenEvidence
import io.github.noamcohen48.tap.api.v1.SeparateLook
import io.github.noamcohen48.tap.api.v1.UnopenedControl
import io.github.noamcohen48.tap.api.v1.UnopenedReason
import io.github.noamcohen48.tap.daemon.core.EvidenceStore
import io.github.noamcohen48.tap.daemon.storage.ExportedMapHeader
import io.github.noamcohen48.tap.daemon.storage.ExportedMapPart
import io.github.noamcohen48.tap.daemon.storage.StoredMap
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.Selectors
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPInputStream
import kotlin.io.path.createTempDirectory
import kotlin.io.path.name
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What people keep of a map: its steps, pictures and corrections, on disk. */
class SavedMapsTest {
    private val root = createTempDirectory("maps")
    private val content = HashMap<String, EvidenceScreen>()
    private val pictures = HashMap<String, ByteString>()
    private val sessions = LinkedHashMap<String, MutableList<HistoryEntry>>()

    @AfterTest
    fun delete() {
        root.toFile().deleteRecursively()
    }

    /** One connection with one device, kept as the daemon keeps it: a call, then the screen before it. */
    private inner class Session(
        val id: String,
        val device: String = "$id-device",
        val locales: String = "en-US",
    ) {
        val entries = sessions.getOrPut(id, ::mutableListOf)

        private fun entry(set: HistoryEntry.Builder.() -> Unit) {
            entries +=
                HistoryEntry
                    .newBuilder()
                    .setSourceId(id)
                    .setSequence(entries.size + 1L)
                    .setReceivedAtMs(1000L + entries.size)
                    .apply(set)
                    .build()
        }

        fun call(event: LoggedEvent) = entry { call = event.toBuilder().setAttachedDeviceId(device).setSerial("$device-serial").build() }

        fun step(
            event: LoggedEvent?,
            screen: StepScreen,
        ) {
            event?.let(::call)
            val evidenceId = "$id-${entries.size}"
            content[evidenceId] =
                EvidenceScreen
                    .newBuilder()
                    .addAllNodes(screen.nodes)
                    .setDisplayWidth(screen.displayWidth)
                    .setDisplayHeight(screen.displayHeight)
                    .setLocales(locales)
                    .build()
            val jpeg = ByteString.copyFromUtf8("picture of $evidenceId")
            pictures[evidenceId] = jpeg
            entry {
                evidence =
                    ScreenEvidence
                        .newBuilder()
                        .setEvidenceId(evidenceId)
                        .setAttachedDeviceId(device)
                        .setSerial("$device-serial")
                        .setPackageName(ScreenLook.frontPackage(screen))
                        .setAppVersion(AppVersion.newBuilder().setName("1.2").setCode(12))
                        .setImage(EvidencePart.newBuilder().setStatus(EvidenceStatus.EVIDENCE_STATUS_CAPTURED))
                        .setImageSha256(EvidenceStore.sha256(jpeg.toByteArray()))
                        .setMoment(EvidenceMoment.EVIDENCE_MOMENT_CLOSING)
                        .apply { event?.let { setCallSeq(it.seq).setMoment(EvidenceMoment.EVIDENCE_MOMENT_BEFORE_INPUT) } }
                        .build()
            }
        }
    }

    private var reads = 0
    private val reader =
        AppMapReader({ request ->
            val entries = sessions.filterKeys { it in request.selection.connectionIdsList }.values.flatten().filter { it.receivedAtMs >= request.fromTimeMs }
            reads += entries.size
            ReadHistoryResponse.newBuilder().addAllEntries(entries).build()
        }, content::get)

    private fun store(
        maxBytes: Long = SavedMaps.MAX_BYTES,
        free: Long = Long.MAX_VALUE,
    ) = SavedMaps(root, reader, content::get, pictures::get, maxBytes, freeBytes = { free })

    private fun of(vararg sessions: String) = HistorySelection.newBuilder().addAllConnectionIds(sessions.toList()).build()

    private fun AppMap.names() = screensList.filterNot { it.hidden }.map { it.name }

    private fun AppMap.id(name: String) = screensList.first { it.name == name }.id

    private suspend fun SavedMaps.edit(set: EditMapRequest.Builder.() -> Unit) = edit(EditMapRequest.newBuilder().setMapName("shop").apply(set).build())

    private suspend fun SavedMaps.merge(vararg ids: String) = edit { setMerge(MergeScreens.newBuilder().addAllScreenIds(ids.toList())) }

    private suspend fun SavedMaps.rename(
        id: String,
        name: String,
    ) = edit { setRename(RenameScreen.newBuilder().setScreenId(id).setName(name)) }

    private fun shopping(id: String = "one") =
        Session(id).apply {
            call(app(1, "launch"))
            step(tap(2), page("Home"))
            step(tap(3), page("Cart"))
            step(null, page("Paid"))
        }

    @Test
    fun `a saved map is the map of its session, also after history let it go and a restart`() =
        runBlocking {
            shopping()
            val live = reader.map(of("one"), "")
            val (saved, added) = store().add("shop", of("one"), "")
            assertEquals(3, added)
            assertEquals(listOf(APP, "shop", 1, 3), listOf(saved.packageName, saved.name, saved.lanes, saved.visits))
            val before = pictures.toMap()
            sessions.clear()
            content.clear()
            pictures.clear()
            val after = store()
            assertEquals(live.toBuilder().setName("shop").build(), after.map("shop"))
            assertEquals(12, live.lanesList.single().appVersion.code)
            live.lanesList.single().visitsList.forEach { assertEquals(before[it.evidenceId], after.picture("shop", it.evidenceId)) }
            assertEquals(listOf(saved), after.list())
        }

    @Test
    fun `a session added again, or while it runs, adds only what is new`() =
        runBlocking {
            val session = shopping()
            val all = session.entries.toList()
            val store = store()
            // A recording kept the middle; the rest, before and after it, comes later.
            session.entries.apply {
                clear()
                addAll(all.subList(3, 5))
            }
            assertEquals(1, store.add("shop", of("one"), "").second)
            session.entries.apply {
                clear()
                addAll(all)
            }
            assertEquals(2, store.add("shop", of("one"), "").second)
            val map = store.map("shop")
            assertEquals(reader.map(of("one"), "").toBuilder().setName("shop").build(), map)
            assertEquals(0, store.add("shop", of("one"), "").second)
            assertEquals(map, store.map("shop"))
        }

    @Test
    fun `a path is saved with its first screen of the app`() =
        runBlocking {
            shopping()
            val late = Session("late").apply { call(app(1, "launch")) }
            val store = store()
            assertEquals(1, store.add("shop", of("one", "late"), "").first.lanes)
            late.step(tap(2), page("Home"))
            val (saved, added) = store.add("shop", of("late"), "")
            assertEquals(listOf(2, 1), listOf(saved.lanes, added))
            assertEquals(reader.map(of("one", "late"), "").toBuilder().setName("shop").build(), store.map("shop"))
        }

    @Test
    fun `one picture is kept per look and path`() =
        runBlocking {
            Session("one").apply { (1L..5L).forEach { step(tap(it), page("Home")) } }
            val store = store()
            store.add("shop", of("one"), "")
            val visits = store.map("shop").lanesList.single().visitsList
            assertEquals(1, visits.count { runCatching { store.picture("shop", it.evidenceId) }.isSuccess })
            assertEquals(1, Files.list(root.resolve("shop/pictures")).use { it.count() })
            assertEquals(
                SavedMapException.Problem.NOT_FOUND,
                assertFailsWith<SavedMapException> { store.picture("shop", visits.last().evidenceId) }.problem,
            )
        }

    @Test
    fun `screens that only their words tell apart each keep a picture`() =
        runBlocking {
            Session("one").apply {
                listOf("Delete" to "the note?", "Leave" to "without saving?", "Delete" to "the note?").forEachIndexed { index, (action, what) ->
                    step(tap(index + 1L), dialog("$action $what", action))
                }
            }
            val store = store()
            store.add("shop", of("one"), "")
            val map = store.map("shop")
            assertEquals(2, map.screensCount)
            assertEquals(1, map.screensList.flatMap { it.looksList }.map { it.look }.toSet().size)
            map.screensList.forEach { store.picture("shop", it.looksList.single().evidenceId) }
            assertEquals(2, Files.list(root.resolve("shop/pictures")).use { it.count() })
        }

    @Test
    fun `typed text, links and other apps' screens are not saved`() =
        runBlocking {
            Session("one").apply {
                val link = AppCall.newBuilder().setOperation("open_link").setPackageName(APP).setUri("shop://secret-link")
                call(LoggedEvent.newBuilder().setSeq(1).setApp(link).build())
                val type = tap(2).toBuilder().setCommand(Commands.setText(Selectors.resource("$APP:id/field"), "secret-command")).build()
                step(type, page("Login") { node("EditText", "field", text = "secret-field") })
                step(tap(3), screen { window(packageName = "com.browser") { node("TextView", text = "secret-page") } })
                step(null, page("Home"))
            }
            val store = store()
            store.add("shop", of("one"), APP)
            val kept = GZIPInputStream(Files.newInputStream(root.resolve("shop/lane-1.pb.gz"))).readBytes().decodeToString()
            assertTrue("Login" in kept)
            assertFalse("secret" in kept, kept)
            assertEquals(1, reader.map(of("one"), APP).screensList.first().exitsCount)
            assertEquals(reader.map(of("one"), APP).toBuilder().setName("shop").build(), store.map("shop"))
            assertEquals(2, Files.list(root.resolve("shop/pictures")).use { it.count() }, "no picture of the browser")
        }

    @Test
    fun `corrections also hold for a session added later`() =
        runBlocking {
            shopping()
            val store = store()
            store.add("shop", of("one"), "")
            val map = store.map("shop")
            store.merge(map.id("Paid"), map.id("Cart"))
            val merged = store.rename(map.id("Cart"), "Basket")
            assertEquals(listOf("Home", "Basket"), merged.names())
            assertEquals(1, merged.arrowsList.count { it.fromScreenId == map.id("Home") })
            assertEquals(2, merged.arrowsCount, "no arrow from Cart to Paid any more")
            assertEquals(listOf("Merged “Paid” into “Cart”", "Renamed “Cart” to “Basket”"), merged.editsList.map { it.summary })
            shopping("two").step(tap(9), page("Help"))
            store.add("shop", of("two"), "")
            val both = store().map("shop")
            assertEquals(listOf("Home", "Basket", "Help"), both.names())
            assertEquals(4, both.lanesList.sumOf { lane -> lane.visitsList.count { it.screenId == both.id("Basket") } })
            // Taken back in any order.
            assertEquals(listOf("Home", "Basket", "Paid", "Help"), store.edit { undoEditId = "e1" }.names())
            assertEquals(listOf("Home", "Cart", "Paid", "Help"), store.edit { undoEditId = "e2" }.names())
        }

    @Test
    fun `a look can be a screen of its own, and a hidden screen comes back`() =
        runBlocking {
            Session("one").apply {
                step(tap(1), page("Home"))
                step(tap(2), page("Home") { node("View", "banner") })
                step(null, page("Cart"))
            }
            val store = store()
            store.add("shop", of("one"), "")
            val home = store.map("shop").screensList.first()
            assertEquals(2, home.looksCount)
            val banner = home.looksList.last().evidenceId
            val split = store.edit { setSeparate(SeparateLook.newBuilder().setScreenId(home.id).setEvidenceId(banner)) }
            assertEquals(listOf("s1", "s1.2", "s2"), split.screensList.map { it.id })
            assertEquals(listOf("Home", "Home (2)", "Cart"), split.names())
            assertEquals(2, split.arrowsCount)
            val only = assertFailsWith<SavedMapException> { store.edit { setSeparate(SeparateLook.newBuilder().setScreenId("s1.2").setEvidenceId(banner)) } }
            assertEquals(SavedMapException.Problem.NOT_APPLICABLE, only.problem)
            assertEquals(listOf("Home"), store.merge("s1.2", "s2", "s1").names())
            assertEquals(listOf("Home"), store.edit { undoEditId = "e1" }.names())
            store.edit { undoEditId = "e2" }

            val hidden = store.edit { setHide(HideScreen.newBuilder().setScreenId("s2")) }
            assertEquals(listOf("Home"), hidden.names())
            assertEquals(2, hidden.screensCount)
            assertEquals(listOf("Home", "Cart"), store.edit { undoEditId = "e3" }.names())
        }

    @Test
    fun `two devices and two languages are paths of one map`() =
        runBlocking {
            Session("one", locales = "en-US").apply {
                step(tap(1), page("Home"))
                step(tap(2), dialog("Delete everything?", "Yes", "No"))
                step(null, page("Home"))
            }
            val german =
                screen {
                    window {
                        node("TextView", "title", text = "Startseite")
                        repeat(9) { node("View", "home_$it") }
                    }
                }
            Session("two", locales = "de-DE").apply {
                step(tap(1), german)
                step(tap(2), dialog("Alles löschen?", "Ja", "Nein"))
                step(null, german)
            }
            val store = store()
            store.add("shop", of("one"), "")
            store.add("shop", of("two"), "")
            val map = store.map("shop")
            assertEquals(listOf("en-US", "de-DE"), map.lanesList.map { it.visitsList.first().locales })
            assertEquals(listOf("one-device-serial", "two-device-serial"), map.lanesList.map { it.serial })
            assertEquals(2, map.screensCount, map.toString())
            assertEquals(listOf(2, 2), map.arrowsList.map { it.passagesCount })
        }

    @Test
    fun `a running session is followed step by step without reading it again`() =
        runBlocking {
            val session = Session("one").apply { call(app(1, "launch")) }
            val following = reader.Following(of("one"), APP)

            suspend fun locate(screen: StepScreen) = following.update().let { map -> map.locate(screen)!!.screenId to map.nextScreenId }
            assertEquals(null to "s1", locate(page("Home")))
            session.step(tap(2), page("Home"))
            assertEquals("s1" to "s2", locate(page("Home")))
            assertEquals(null to "s2", locate(page("Cart")))
            session.step(tap(3), page("Cart"))
            session.step(tap(4), page("Home"))
            reads = 0
            assertEquals("s2" to "s3", locate(page("Cart")))
            assertEquals(5, reads, "the newest entry again, and the four after it")
            assertEquals(null, following.update().locate(screen { window(packageName = "com.browser") { node("TextView", text = "x") } }))
            assertEquals(reader.map(of("one"), APP), following.update().build())
        }

    @Test
    fun `what the last crawl did not open is on its screens`() =
        runBlocking {
            fun report(
                evidenceId: String,
                control: String,
            ) = CrawlReport
                .newBuilder()
                .addUnopened(
                    UnopenedControl
                        .newBuilder()
                        .setEvidenceId(evidenceId)
                        .setControl(control)
                        .setReason(UnopenedReason.UNOPENED_REASON_HELD),
                ).build()

            fun AppMap.unopened() = screensList.associate { it.name to it.unopenedList.map(UnopenedControl::getControl) }.filterValues { it.isNotEmpty() }
            shopping("person")
            shopping("robot")
            val store = store()
            store.add("shop", of("person"), "")
            val cart = reader.map(of("robot"), "").lanesList.single().visitsList[1].evidenceId
            assertEquals(3, store.add("shop", of("robot"), "", report(cart, "Pay now")).second)
            val map = store.map("shop")
            assertEquals(mapOf("Cart" to listOf("Pay now")), map.unopened())
            assertEquals(listOf(false, true), map.lanesList.map { it.crawled })
            assertEquals("s2", store.locate("shop", page("Cart"))?.screenId)
            assertEquals(null, store.locate("shop", page("Help"))?.screenId)

            // A later crawl that only came to Home says nothing of Cart; one that came there does.
            Session("short").step(null, page("Home"))
            store.add("shop", of("short"), "", CrawlReport.getDefaultInstance())
            assertEquals(mapOf("Cart" to listOf("Pay now")), store.map("shop").unopened())
            shopping("again")
            val home = reader.map(of("again"), "").lanesList.single().visitsList[0].evidenceId
            store.add("shop", of("again"), "", report(home, "Sign out"))
            assertEquals(mapOf("Home" to listOf("Sign out")), store.map("shop").unopened())
            // The same crawl again replaces its report, also without new steps, and a file keeps it.
            assertEquals(0, store.add("shop", of("again"), "", report(home, "Delete all")).second)
            assertEquals(mapOf("Home" to listOf("Delete all")), store.map("shop").unopened())
            val file = root.resolveSibling("${root.name}.tapmap")
            store.export("shop") { Files.copy(it, file) }
            store.import("copy", file)
            Files.delete(file)
            assertEquals(store.map("shop").screensList, store.map("copy").screensList)
            assertEquals(listOf(false, true, true, true), store.map("copy").lanesList.map { it.crawled })
            assertFailsWith<IllegalArgumentException> { store.add("shop", of("again"), "", report(cart, "of another session")) }
            Unit
        }

    @Test
    fun `a map that does not fit is not changed`() =
        runBlocking {
            shopping()
            store().add("shop", of("one"), "")
            val map = store().map("shop")
            shopping("two")
            for (full in listOf(store(maxBytes = 100), store(free = 0))) {
                assertEquals(SavedMapException.Problem.STORAGE, assertFailsWith<SavedMapException> { full.add("shop", of("two"), "") }.problem)
                assertEquals(SavedMapException.Problem.STORAGE, assertFailsWith<SavedMapException> { full.add("new", of("two"), "") }.problem)
            }
            assertEquals(map, store().map("shop"))
            assertEquals(listOf("shop"), Files.list(root).use { paths -> paths.map { it.name }.toList() })
        }

    @Test
    fun `what a stopped daemon left half-written is dropped`() =
        runBlocking {
            shopping()
            store().add("shop", of("one"), "")
            Files.createDirectories(root.resolve(".pending-1/pictures"))
            Files.createDirectories(root.resolve("half/pictures"))
            assertEquals(listOf("shop"), store().list().map { it.name })
            assertEquals(listOf("shop"), Files.list(root).use { paths -> paths.map { it.name }.toList() })
        }

    @Test
    fun `a selection without the app, a wrong name and an unknown map are refused`() =
        runBlocking {
            shopping()
            Session("calls").call(app(1, "launch"))
            val store = store()

            suspend fun problem(block: suspend () -> Unit) = assertFailsWith<SavedMapException> { block() }.problem
            assertEquals(SavedMapException.Problem.NOT_APPLICABLE, problem { store.add("shop", of("calls"), "") })
            assertEquals(SavedMapException.Problem.NOT_APPLICABLE, problem { store.add("shop", of("nobody"), "") })
            assertEquals(SavedMapException.Problem.NOT_FOUND, problem { store.map("shop") })
            assertEquals(SavedMapException.Problem.NOT_FOUND, problem { store.delete("shop") })
            for (name in listOf("", "..", ".hidden", "a/b", "a".repeat(81))) {
                assertFailsWith<IllegalArgumentException>(name) { store.add(name, of("one"), "") }
            }
            store.add("shop", of("one"), "")
            assertFailsWith<IllegalArgumentException> { store.add("shop", of("one"), "com.other") }
            assertEquals(SavedMapException.Problem.NOT_FOUND, problem { store.rename("s9", "Nine") })
            assertEquals(SavedMapException.Problem.NOT_FOUND, problem { store.edit { undoEditId = "e1" } })
            assertFailsWith<IllegalArgumentException> { store.rename("s1", " ") }
            assertFailsWith<IllegalArgumentException> { store.merge("s1", "s1") }
            assertFailsWith<IllegalArgumentException> { store.edit {} }
            store.delete("shop")
            assertEquals(emptyList(), store.list())
        }

    private suspend fun SavedMaps.exported(name: String): Path {
        val copy = root.resolveSibling("${root.name}.tapmap")
        export(name) { Files.copy(it, copy, java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
        return copy
    }

    @Test
    fun `an exported map is the same map elsewhere, with its pictures and corrections`() =
        runBlocking {
            shopping()
            shopping("two")
            val store = store()
            store.add("shop", of("one"), "")
            store.add("shop", of("two"), "")
            store.rename("s1", "Start")
            val file = store.exported("shop")
            try {
                assertEquals(
                    SavedMapException.Problem.NAME_TAKEN,
                    assertFailsWith<SavedMapException> { store.import("shop", file) }.problem,
                )
                val saved = store.import("copy", file)
                assertEquals(listOf(2, 6), listOf(saved.lanes, saved.visits))
                val copy = store.map("copy")
                assertEquals(store.map("shop"), copy.toBuilder().setName("shop").build())
                copy.lanesList.flatMap { it.visitsList }.forEach { store.picture("copy", it.evidenceId) }
                assertEquals(listOf("Start", "Cart", "Paid"), copy.names())

                val whole = Files.readAllBytes(file)
                for (bad in listOf(whole.copyOf(whole.size / 2), "not a map".toByteArray(), ByteArray(0))) {
                    Files.write(file, bad)
                    assertFailsWith<IllegalArgumentException> { store.import("bad", file) }
                }
                assertEquals(listOf("copy", "shop"), store.list().map { it.name })
            } finally {
                Files.deleteIfExists(file)
            }
        }

    @Test
    fun `an exported map from elsewhere is trimmed and cannot name a file`() =
        runBlocking {
            Session("one").step(tap(1), page("Home") { node("EditText", "field", text = "secret") })
            val (call, kept) = sessions.getValue("one")
            val file = Files.createTempFile("evil", ".tapmap")
            Files.delete(file)

            fun part(set: ExportedMapPart.Builder.() -> Unit) = ExportedMapPart.newBuilder().apply(set).build()
            MessageWriter(file).use { out ->
                out.write(part { header = ExportedMapHeader.newBuilder().setFormat(1).setMap(StoredMap.newBuilder().setName("../up").setPackageName(APP)).build() })
                val evil = kept.toBuilder().setEvidence(kept.evidence.toBuilder().setImageSha256("../../map")).build()
                for (entry in listOf(call, evil)) {
                    val step = MapSteps.trim(entry, null, APP).toBuilder().setEntry(entry)
                    if (entry.hasEvidence()) step.screen = content.getValue(entry.evidence.evidenceId)
                    out.write(part { this.step = step.build() })
                }
            }
            val store = store()
            store.import("shop", file)
            Files.delete(file)
            assertFailsWith<SavedMapException> { store.picture("shop", kept.evidence.evidenceId) }
            assertFalse("secret" in GZIPInputStream(Files.newInputStream(root.resolve("shop/lane-1.pb.gz"))).readBytes().decodeToString())
            assertEquals(listOf("shop"), Files.list(root).use { paths -> paths.map { it.name }.toList() })
        }
}
