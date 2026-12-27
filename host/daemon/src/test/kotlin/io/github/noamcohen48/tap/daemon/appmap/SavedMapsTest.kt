package io.github.noamcohen48.tap.daemon.appmap

import io.github.noamcohen48.tap.api.v1.AppCall
import io.github.noamcohen48.tap.api.v1.AppMap
import io.github.noamcohen48.tap.api.v1.CrawlReport
import io.github.noamcohen48.tap.api.v1.EditMapRequest
import io.github.noamcohen48.tap.api.v1.HideScreen
import io.github.noamcohen48.tap.api.v1.HideState
import io.github.noamcohen48.tap.api.v1.LoggedEvent
import io.github.noamcohen48.tap.api.v1.MergeScreens
import io.github.noamcohen48.tap.api.v1.MergeStates
import io.github.noamcohen48.tap.api.v1.RenameScreen
import io.github.noamcohen48.tap.api.v1.ScreenChangeKind
import io.github.noamcohen48.tap.api.v1.SeparateLook
import io.github.noamcohen48.tap.api.v1.ToastEvent
import io.github.noamcohen48.tap.api.v1.UnopenedControl
import io.github.noamcohen48.tap.api.v1.UnopenedReason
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
class SavedMapsTest : KeptSessions() {
    private val root = createTempDirectory("maps")

    @AfterTest
    fun delete() {
        root.toFile().deleteRecursively()
    }

    private fun store(
        maxBytes: Long = SavedMaps.MAX_BYTES,
        free: Long = Long.MAX_VALUE,
    ) = SavedMaps(root, reader, content::get, pictures::get, maxBytes, freeBytes = { free })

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
        runBlocking<Unit> {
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
        runBlocking<Unit> {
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
    fun `a saved map and its session that went on are compared as two paths`() =
        runBlocking<Unit> {
            val session = Session("one")
            session.step(tap(1), page("Home"))
            session.step(tap(2), page("Cart"))
            val store = store()
            store.add("shop", of("one"), "")

            suspend fun compare(savedFirst: Boolean) =
                MapComparison.of(APP) { comparison ->
                    val (saved, live) = if (savedFirst) comparison.before to comparison.after else comparison.after to comparison.before
                    if (savedFirst) store.replay("shop", "", saved)
                    reader.replay(of("one"), APP, "", live)
                    if (!savedFirst) store.replay("shop", "", saved)
                }
            val same = compare(savedFirst = true)
            assertEquals(emptyList(), same.changesList)
            assertEquals(listOf(listOf("one-device"), listOf("one-device")), listOf(same.beforeLaneIdsList, same.afterLaneIdsList))
            assertEquals(1, same.map.lanesCount)

            session.step(tap(3), page("Paid"))
            for ((savedFirst, kind) in listOf(true to ScreenChangeKind.SCREEN_CHANGE_KIND_NEW, false to ScreenChangeKind.SCREEN_CHANGE_KIND_NOT_REACHED)) {
                val changed = compare(savedFirst)
                assertEquals(listOf(changed.map.id("Paid") to kind), changed.changesList.map { it.screenId to it.kind })
                assertEquals(listOf(listOf("one-device"), listOf("one-device/after")), listOf(changed.beforeLaneIdsList, changed.afterLaneIdsList))
                assertEquals(3, changed.map.screensCount)
            }
        }

    /** The files of the map, by name. */
    private fun files() = root.resolve("shop").toFile().walk().filter { it.isFile }.associate { it.name to it.readBytes().toList() }

    @Test
    fun `a save that fails half-way leaves the map as it was`() =
        runBlocking<Unit> {
            val one = shopping()
            val store = store()
            store.add("shop", of("one"), "")
            val map = store.map("shop")
            val before = files()
            one.step(tap(9), page("Help"))
            Session("two").step(tap(1), page("Account"))
            // The new file of the first path can be written, that of the second cannot.
            val obstacle = Files.createDirectories(root.resolve("shop/lane-2.pb.gz/full"))
            assertEquals(SavedMapException.Problem.STORAGE, assertFailsWith<SavedMapException> { store.add("shop", of("one", "two"), "") }.problem)
            for (reader in listOf(store, store())) {
                assertEquals(map, reader.map("shop"))
                assertEquals(before, files())
            }
            Files.delete(obstacle)
            Files.delete(obstacle.parent)
            assertEquals(2, store.add("shop", of("one", "two"), "").second)
            assertEquals(reader.map(of("one", "two"), "").toBuilder().setName("shop").build(), store.map("shop"))
            assertEquals(setOf("lane-1-1.pb.gz", "lane-2.pb.gz"), files().keys.filter { it.startsWith("lane") }.toSet())
        }

    @Test
    fun `what an interrupted save left is deleted at the next start and never exported`() =
        runBlocking<Unit> {
            shopping()
            store().add("shop", of("one"), "")
            val before = files()
            Files.copy(root.resolve("shop/lane-1.pb.gz"), root.resolve("shop/lane-1-1.pb.gz"))
            Files.writeString(root.resolve("shop/pictures/${"a".repeat(64)}.jpg"), "a picture of the step that was not saved")
            val store = store()
            assertEquals(3, store.map("shop").lanesList.single().visitsCount)
            assertEquals(before, files())
            Files.writeString(root.resolve("shop/pictures/${"b".repeat(64)}.jpg"), "a picture of no step")
            var parts = 0
            store.export("shop") { file -> MessageReader(file, ExportedMapPart.parser()).use { reader -> while (true) if ((reader.next() ?: break).hasPicture()) parts++ } }
            assertEquals(before.keys.count { it.endsWith(".jpg") }, parts)
        }

    @Test
    fun `a path is saved with its first screen of the app`() =
        runBlocking<Unit> {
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
        runBlocking<Unit> {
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
        runBlocking<Unit> {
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

    private fun login(
        error: String = "",
        filled: Boolean = false,
    ) = page("Login", bounds(0, 1500, 1000, 1600)) {
        node("EditText", "password", text = if (filled) "hunter2" else "", hint = "Password", bounds = bounds(0, 1500, 1000, 1600), error = error)
    }

    /** Three ways the login page can answer, one of them gone by the next step. */
    private fun loggingIn(id: String = "one") =
        Session(id).apply {
            step(type(1), login())
            step(tap(2), login(filled = true))
            after(2, login("Checking", filled = true))
            step(tap(3), login(filled = true))
            after(3, login(filled = true))
            step(tap(4), login("Wrong password", filled = true))
            step(null, login("Locked", filled = true))
        }

    private fun AppMap.said() = screensList.flatMap { it.statesList }.map { state -> state.signsList.joinToString { it.text } + if (state.hidden) " (hidden)" else "" }

    @Test
    fun `the states of a saved map are those of its session, each with its picture`() =
        runBlocking<Unit> {
            loggingIn()
            val live = reader.map(of("one"), "")
            assertEquals(listOf("Checking", "Wrong password", "Locked"), live.said())
            val store = store()
            store.add("shop", of("one"), "")
            val map = store().map("shop")
            assertEquals(live.toBuilder().setName("shop").build(), map)
            assertEquals(listOf("Password"), map.screensList.single().getStates(0).getCauses(0).filledList)
            map.screensList.single().statesList.forEach { store.picture("shop", it.evidenceId) }
            // The look, and each state; what was between two steps and said nothing is not kept.
            assertEquals(4, Files.list(root.resolve("shop/pictures")).use { it.count() })
            val steps = mutableListOf<Long>()
            MessageReader.steps(root.resolve("shop/lane-1.pb.gz")) { step -> steps.add(step.entry.sequence) }
            assertEquals((1L..11L).minus(8L), steps)
            assertEquals(0, store.add("shop", of("one"), "").second)
            assertEquals(map, store.map("shop"))
        }

    @Test
    fun `a state that was there right after the input and still on the next screen has its picture`() =
        runBlocking<Unit> {
            Session("one").apply {
                step(tap(1), login())
                after(1, login("Wrong password"))
                step(null, login("Wrong password"))
            }
            val store = store()
            store.add("shop", of("one"), "")
            val state = store.map("shop").screensList.single().statesList.single()
            assertEquals(pictures.getValue(state.evidenceId), store.picture("shop", state.evidenceId))
        }

    @Test
    fun `states are merged and hidden, also for a session added later`() =
        runBlocking<Unit> {
            loggingIn()
            val store = store()
            store.add("shop", of("one"), "")
            val ids = store.map("shop").screensList.single().statesList.map { it.id }
            val merged = store.edit { setMergeStates(MergeStates.newBuilder().addAllStateIds(ids.drop(1))) }
            assertEquals(listOf("Checking", "Wrong password"), merged.said())
            assertEquals("Merged states of “Login”: “Password” says “Wrong password”, “Password” says “Locked”", merged.editsList.single().summary)
            assertEquals(listOf(1, 2), merged.screensList.single().statesList.map { state -> state.causesList.sumOf { it.passagesCount } })
            store.edit { setHideState(HideState.newBuilder().setStateId(ids[0])) }
            loggingIn("two")
            store.add("shop", of("two"), "")
            assertEquals(listOf("Checking (hidden)", "Wrong password"), store.map("shop").said())
            assertEquals(listOf(2, 4), store.map("shop").screensList.single().statesList.map { state -> state.causesList.sumOf { it.passagesCount } })
            val back = store.edit { setUndoEditId("e1") }
            assertEquals(ids to listOf("Checking (hidden)", "Wrong password", "Locked"), back.screensList.single().statesList.map { it.id } to back.said())
            assertEquals(
                SavedMapException.Problem.NOT_FOUND,
                assertFailsWith<SavedMapException> { store.edit { setHideState(HideState.newBuilder().setStateId("s1/9")) } }.problem,
            )
            assertFailsWith<IllegalArgumentException> { store.edit { setMergeStates(MergeStates.newBuilder().addStateIds(ids[0])) } }
            assertEquals(3, back.screensList.single().statesCount)
        }

    @Test
    fun `typed text, links and other apps' screens are not saved`() =
        runBlocking<Unit> {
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

    /** A search page whose field holds [value], with the text that shows it as Compose has it. */
    private fun search(
        value: String,
        says: String,
        vararg rows: String,
        toasts: List<ToastEvent> = emptyList(),
    ) = screen(toasts = toasts) {
        window {
            node("TextView", "title", text = "Search")
            node("TextView", "help", text = "Add a note for alice")
            node("EditText", text = value) { if (value.isNotEmpty()) node("TextView", text = value) }
            node("TextView", "answer", text = says)
            rows.forEach { node("TextView", text = it) }
        }
    }

    private fun tapText(
        seq: Long,
        text: String,
    ): LoggedEvent = tap(seq).toBuilder().setCommand(Commands.tap(Selectors.text(text))).build()

    @Test
    fun `what a field held is saved nowhere that repeats it, and the saved map is the live one`() =
        runBlocking<Unit> {
            val session = Session("one")
            session.step(type(1), search("", "Ready"))
            session.step(tapText(2, "Liddell"), search("Liddell", "No results for “Liddell”", "Liddell", toasts = listOf(toast("Looked for Liddell", 1))))
            // The field is gone, and what it held still shows.
            session.step(tapText(3, "Results for Liddell"), page("Results") { node("TextView", "found", text = "Results for Liddell") })
            session.step(tapText(4, "Cart"), page("Results") { node("TextView", "found", text = "Results for Liddell") })
            val store = store()
            store.add("shop", of("one"), "")
            val live = reader.map(of("one"), "")
            assertEquals(live.toBuilder().setName("shop").build(), store.map("shop"))
            assertFalse("Liddell" in live.toString(), live.toString())

            fun kept(file: Path) = GZIPInputStream(Files.newInputStream(file)).readBytes().decodeToString()
            val kept = kept(root.resolve("shop/lane-1.pb.gz"))
            assertFalse("Liddell" in kept, kept)
            for (text in listOf("No results for “…”", "Looked for …", "Results for …", "Add a note for alice", "Cart")) assertTrue(text in kept, text)
            store.export("shop") { assertFalse("Liddell" in kept(it)) }

            // The next save goes on from the last screen.
            session.step(null, page("Results") { node("TextView", "found", text = "Results for Liddell") })
            store.add("shop", of("one"), "")
            assertFalse("Liddell" in kept(root.resolve("shop/lane-1-1.pb.gz")))
            assertEquals(reader.map(of("one"), "").toBuilder().setName("shop").build(), store.map("shop"))
        }

    @Test
    fun `a page opened from its own search keeps its title, and is the page the menu opens`() =
        runBlocking<Unit> {
            // Compose: nothing but its title tells one page from another.
            fun settings(title: String) = screen { window { node("TextView", text = title) } }

            fun menu() = page("Menu") { for (name in listOf("Display", "Sound")) node("Button", text = name, click = true) }
            Session("one").apply {
                step(type(1), search("", "Ready"))
                step(tapText(2, "Display"), search("Display", "Ready", "Display"))
                step(tapText(3, "Back"), settings("Display"))
                step(type(4), search("", "Ready"))
                step(tapText(5, "Sound"), search("Sound", "Ready", "Sound"))
                step(tapText(6, "Menu"), settings("Sound"))
                step(tapText(7, "Display"), menu())
                step(null, settings("Display"))
            }
            val store = store()
            store.add("settings", of("one"), "")
            val map = store.map("settings")
            assertEquals(1, map.screensList.count { it.name == "Display" }, map.screensList.map { it.name }.toString())
            assertEquals(1, map.screensList.count { it.name == "Sound" })
            assertTrue(map.screensList.none { "redacted" in it.name })
        }

    @Test
    fun `a text of the app that has the typed word in it stays, and typing is no state`() =
        runBlocking<Unit> {
            Session("one").apply {
                step(type(1), search("", "Ready"))
                step(type(2), search("a", "Ready"))
                step(type(3), search("alice", "Ready"))
                step(null, search("note", "Ready"))
            }
            val store = store()
            store.add("shop", of("one"), "")
            val map = store.map("shop")
            assertEquals(reader.map(of("one"), "").toBuilder().setName("shop").build(), map)
            assertEquals(0, map.screensList.single().statesCount)
            assertTrue("Add a note for alice" in GZIPInputStream(Files.newInputStream(root.resolve("shop/lane-1.pb.gz"))).readBytes().decodeToString())
        }

    @Test
    fun `corrections also hold for a session added later`() =
        runBlocking<Unit> {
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
        runBlocking<Unit> {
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
        runBlocking<Unit> {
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
        runBlocking<Unit> {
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
        runBlocking<Unit> {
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
    fun `what somebody opened after the crawl is no longer listed as not opened`() =
        runBlocking<Unit> {
            fun visit(
                id: String,
                atMs: Long,
            ) = Session(id).apply {
                call(app(1, "launch").toBuilder().setAtEpochMs(atMs).build())
                step(tap(2), page("Home"))
                step(tap(3), page("Cart"))
                // The value is given, and the app stays.
                step(null, page("Cart"))
            }

            val store = store()
            visit("robot", 1000)
            val (home, cart) = reader.map(of("robot"), "").lanesList.single().visitsList
            val tapped = home.action.target.uppercase()
            val report = CrawlReport.newBuilder()
            for (control in listOf(tapped, "Pay now")) report.addUnopened(UnopenedControl.newBuilder().setEvidenceId(home.evidenceId).setControl(control))
            for (reason in listOf(UnopenedReason.UNOPENED_REASON_NEEDS_INPUT, UnopenedReason.UNOPENED_REASON_FAILED)) {
                report.addUnopened(UnopenedControl.newBuilder().setEvidenceId(cart.evidenceId).setControl(tapped).setReason(reason))
            }
            // The crawl itself, and whoever came before it, opened something else of that name.
            visit("before", 500)
            store.add("shop", of("before"), "")
            store.add("shop", of("robot"), "", report.build())

            suspend fun left() = store.map("shop").screensList.flatMap { it.unopenedList }.map { it.control }
            assertEquals(listOf(tapped, "Pay now", tapped, tapped), left())
            visit("person", 2000)
            store.add("shop", of("person"), "")
            assertEquals(listOf("Pay now", tapped), left())
        }

    @Test
    fun `a map that does not fit is not changed`() =
        runBlocking<Unit> {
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
        runBlocking<Unit> {
            shopping()
            store().add("shop", of("one"), "")
            Files.createDirectories(root.resolve(".pending-1/pictures"))
            Files.createDirectories(root.resolve("half/pictures"))
            assertEquals(listOf("shop"), store().list().map { it.name })
            assertEquals(listOf("shop"), Files.list(root).use { paths -> paths.map { it.name }.toList() })
        }

    @Test
    fun `a selection without the app, a wrong name and an unknown map are refused`() =
        runBlocking<Unit> {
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
        runBlocking<Unit> {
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
        runBlocking<Unit> {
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
