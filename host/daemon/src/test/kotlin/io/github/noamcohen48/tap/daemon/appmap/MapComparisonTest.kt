package io.github.noamcohen48.tap.daemon.appmap

import io.github.noamcohen48.tap.api.v1.CompareMapsResponse
import io.github.noamcohen48.tap.api.v1.MapControl
import io.github.noamcohen48.tap.api.v1.ScreenChangeKind
import io.github.noamcohen48.tap.daemon.storage.StoredMap
import io.github.noamcohen48.tap.daemon.storage.StoredMapEdit
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class MapComparisonTest : KeptSessions() {
    private fun session(
        id: String,
        vararg screens: StepScreen,
        locales: String = "en-US",
        version: String = "1.2",
    ) = Session(id, locales = locales, version = version).apply { screens.forEachIndexed { index, screen -> step(tap(index + 1L), screen) } }

    private fun compare(
        before: List<String>,
        after: List<String>,
        versions: Pair<String, String> = "" to "",
        edits: List<StoredMapEdit> = emptyList(),
    ): CompareMapsResponse =
        runBlocking {
            MapComparison.of(APP) { comparison ->
                comparison.before.correct(StoredMap.newBuilder().addAllEdits(edits).build())
                reader.replay(of(*before.toTypedArray()), APP, versions.first, comparison.before)
                reader.replay(of(*after.toTypedArray()), APP, versions.second, comparison.after)
            }
        }

    /** `Home: changed +save "Save" -undo`. */
    private fun CompareMapsResponse.said(): List<String> =
        changesList.map { change ->
            val name = map.screensList.first { it.id == change.screenId }.name
            val kind = change.kind.name.removePrefix("SCREEN_CHANGE_KIND_").lowercase()

            fun MapControl.said() = listOf(resourceName, text).filter { it.isNotEmpty() }.joinToString("/")
            (listOf("$name: $kind") + change.addedList.map { "+${it.said()}" } + change.removedList.map { "-${it.said()}" }).joinToString(" ")
        }

    private fun button(
        id: String,
        text: String,
    ): ScreenBuilder.() -> Unit = { node("Button", id, text = text, click = true) }

    @Test fun `the same app twice differs in nothing, also with other data and by another way`() {
        fun list(rows: Int) = page("List") { node("RecyclerView", "rows") { repeat(rows) { node("Button", text = "Note $rows$it", click = true) } } }
        session("old", page("Home"), list(2), dialog("Delete it?", "Delete"))
        session("new", page("Home"), dialog("Delete it?", "Delete"), page("Home"), list(5))
        val same = compare(listOf("old"), listOf("new"))
        assertEquals(emptyList(), same.said())
        assertEquals(3, same.map.screensCount)
        assertEquals(listOf("old-device") to listOf("new-device"), same.beforeLaneIdsList to same.afterLaneIdsList)
    }

    @Test fun `a step made while a running session is compared with its saved copy is left out`() {
        val running = session("run", page("Home"), page("Help"))
        val saved = running.entries.toList()
        var replays = 0
        val changes =
            runBlocking {
                MapComparison.of(APP) { comparison ->
                    if (++replays == 2) running.step(tap(3), page("Account"))
                    reader.replay(of("run"), APP, "", comparison.before)
                    saved.forEach { entry -> comparison.after.take(entry) { content[entry.evidence.evidenceId] } }
                }
            }
        assertEquals(2, replays)
        assertEquals(emptyList(), changes.said())
        assertEquals(listOf("Home", "Help"), changes.map.screensList.map { it.name })
    }

    @Test fun `new, not reached and changed screens are told with their controls`() {
        session("old", page("Home", extra = button("sync", "Sync")), page("Help"))
        session("new", page("Home", extra = button("share", "Share 3")), page("Account"))
        val changes = compare(listOf("old"), listOf("new"))
        assertEquals(listOf("Home: changed +share/Share # -sync/Sync", "Help: not_reached", "Account: new"), changes.said())
        val (home, help, account) = changes.changesList
        assertTrue(home.beforeEvidenceId in content && home.afterEvidenceId in content)
        assertEquals("" to "", help.afterEvidenceId to account.beforeEvidenceId)
    }

    @Test fun `a control that comes and goes is not a change`() {
        session("old", page("Home", extra = button("undo", "Undo")), page("Home"))
        session("new", page("Home"))
        assertEquals(emptyList(), compare(listOf("old"), listOf("new")).said())
    }

    @Test fun `a small screen that grew is one changed screen and not two`() {
        fun login(vararg more: String) =
            screen {
                window {
                    node("TextView", "title", text = "Log in")
                    (listOf("name", "password", "enter", "help", "logo") + more).forEach { node("Button", it, click = true) }
                }
            }
        session("old", login(), page("Home"))
        session("new", login("passkey"), page("Home"))
        val changes = compare(listOf("old"), listOf("new"))
        assertEquals(listOf("Log in: changed +passkey"), changes.said())
        assertEquals(2, changes.map.screensCount)
    }

    @Test fun `a form with more fields and a page with one button less are changed screens`() {
        fun form(vararg fields: String) =
            screen {
                window {
                    node("LinearLayout", "form") {
                        fields.forEach { node("EditText", it) }
                        node("Button", "enter", text = "Log in", click = true)
                    }
                }
            }

        fun basket(
            products: Int,
            vararg buttons: String,
        ) = screen {
            window {
                node("LinearLayout", "basket") {
                    node("TextView", "count", text = "$products products")
                    buttons.forEach { node("Button", it, text = it, click = true) }
                }
            }
        }
        session("old", form("name", "password"), basket(1, "deliver", "empty"))
        session("new", form("name", "password", "phone", "city", "birthday"), basket(3, "deliver"))
        assertEquals(
            listOf("Log in: changed +phone +city +birthday", "1 products: changed -empty/empty"),
            compare(listOf("old"), listOf("new")).said(),
        )
    }

    private fun login(
        said: String = "",
        filled: Boolean = false,
    ) = page("Login", if (filled) null else bounds(0, 1500, 1000, 1600)) {
        node("EditText", "password", text = if (filled) "x" else "", hint = "Password", bounds = bounds(0, 1500, 1000, 1600))
        if (said.isNotEmpty()) node("TextView", "problem", text = said)
    }

    /** `Login -Wrong password`. */
    private fun CompareMapsResponse.states(): List<String> {
        val said = map.screensList.flatMap { it.statesList }.associate { it.id to it.signsList.joinToString { sign -> sign.text } }
        return changesList.flatMap { change ->
            val name = map.screensList.first { it.id == change.screenId }.name
            change.newStateIdsList.map { "$name +${said[it]}" } + change.notSeenStateIdsList.map { "$name -${said[it]}" }
        }
    }

    @Test fun `a state that the same action led to on one side only is told`() {
        session("old", login(), login("Wrong password"))
        session("new", login(), login())
        val changes = compare(listOf("old"), listOf("new"))
        assertEquals(listOf("Login: changed"), changes.said())
        assertEquals(listOf("Login -Wrong password"), changes.states())
        assertEquals(listOf("Login +Wrong password"), compare(listOf("new"), listOf("old")).states())
        session("other", login(), login("Too many tries"))
        assertEquals(listOf("Login +Too many tries", "Login -Wrong password"), compare(listOf("old"), listOf("other")).states())
        assertEquals(emptyList(), compare(listOf("old"), listOf("old")).changesList)
    }

    @Test fun `a state is no change when the other side did something else, or it did not always show`() {
        session("old", login(), login("Wrong password"))
        Session("typed").apply {
            step(type(1), login())
            step(tap(2), login(filled = true))
            step(null, login(filled = true))
        }
        assertEquals(emptyList(), compare(listOf("old"), listOf("typed")).states())
        session("sometimes", login(), login("Wrong password"), page("Home"), login(), login())
        session("never", login(), login())
        assertEquals(emptyList(), compare(listOf("sometimes"), listOf("never")).states())
    }

    @Test fun `in another language only the names of controls are compared`() {
        fun page(
            text: String,
            id: String,
        ) = page("Home") {
            node("Button", text = text, click = true)
            node("Button", id, text = text, click = true)
        }
        session("old", page("Send", "send"))
        session("new", page("Senden", "submit"), locales = "de-DE")
        assertEquals(listOf("Home: changed +submit/Senden -send/Send"), compare(listOf("old"), listOf("new")).said())
    }

    @Test fun `two versions in one set of paths are compared by name or code`() {
        session("a", page("Home"), page("Help"), version = "1.0")
        session("b", page("Home"), page("Account"), version = "2.0")
        assertEquals(listOf("Help: not_reached", "Account: new"), compare(listOf("a", "b"), listOf("a", "b"), "1.0" to "20").said())
        assertEquals(emptyList(), compare(listOf("a", "b"), listOf("a", "b")).said())
        val unknown = assertFailsWith<SavedMapException> { compare(listOf("a", "b"), listOf("a", "b"), "1.0" to "3.0") }
        assertTrue("1.0 (10), 2.0 (20)" in unknown.message!!, unknown.message)
        assertFailsWith<SavedMapException> { compare(listOf("a"), listOf("nobody")) }
    }

    @Test fun `corrections of a map hold and a hidden screen is left out`() {
        session("old", page("Home"), page("Help"))
        session("new", page("Home"))
        val hide = StoredMapEdit.newBuilder().setHideEvidenceId("old-3").build()
        val changes = compare(listOf("old"), listOf("new"), edits = listOf(hide))
        assertEquals(emptyList(), changes.said())
        assertEquals(listOf("Help"), changes.map.screensList.filter { it.hidden }.map { it.name })
    }
}
