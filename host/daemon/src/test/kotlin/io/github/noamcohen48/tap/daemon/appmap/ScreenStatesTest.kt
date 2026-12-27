package io.github.noamcohen48.tap.daemon.appmap

import io.github.noamcohen48.tap.api.v1.AppMap
import io.github.noamcohen48.tap.api.v1.Bounds
import io.github.noamcohen48.tap.api.v1.LoggedEvent
import io.github.noamcohen48.tap.api.v1.NodeFlag
import io.github.noamcohen48.tap.api.v1.ToastEvent
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.Selectors
import kotlin.test.Test
import kotlin.test.assertEquals

class ScreenStatesTest {
    private val enabled = listOf(NodeFlag.FLAG_ENABLED)
    private val button = bounds(0, 1800, 1000, 1900)
    private val password = bounds(0, 1500, 1000, 1600)

    private class Path(
        val lane: AppMapBuilder.Lane,
    ) {
        private var seq = 0L

        fun act(
            screen: StepScreen,
            call: (Long) -> LoggedEvent = ::tap,
        ) = lane.add(LaneStep(call(++seq), screen))

        fun between(screen: StepScreen) = lane.between(screen, seq)

        fun end(screen: StepScreen) = lane.add(LaneStep(null, screen))
    }

    private fun map(vararg paths: Path.() -> Unit): AppMap =
        AppMapBuilder(APP)
            .apply { paths.forEachIndexed { index, path -> Path(lane("d$index", "c$index", "emu", 0)).path() } }
            .build()

    /** `Log in: ERROR "Wrong" <- tap Log in [Password]`. */
    private fun AppMap.said(): List<String> {
        val names = screensList.associate { it.id to it.name }
        return screensList.flatMap { screen ->
            screen.statesList.map { state ->
                val signs = state.signsList.joinToString { "${it.kind.name.removePrefix("MAP_SIGN_KIND_")} ${it.text.ifEmpty { it.label }}" }
                val causes =
                    state.causesList.joinToString(" | ") { cause ->
                        val from = if (cause.fromScreenId == screen.id) "" else " on ${names[cause.fromScreenId] ?: "start"}"
                        "${cause.action.operation} ${cause.action.target}$from ${cause.filledList}x${cause.passagesCount}"
                    }
                "${screen.name}: $signs <- $causes"
            }
        }
    }

    private fun AppMap.summaries(): List<String> = screensList.flatMap { it.statesList }.map { state -> state.signsList.joinToString { it.summary } }

    private fun login(
        target: Bounds? = button,
        filled: Boolean = false,
        error: String = "",
        message: String = "",
        toasts: List<ToastEvent> = emptyList(),
    ) = page("Login", target, toasts) {
        node("EditText", "password", text = if (filled) "hunter2" else "", hint = "Password", bounds = password, error = error)
        if (message.isNotEmpty()) node("TextView", "problem", text = message)
        node("Button", "enter", text = "Log in", bounds = button, click = true, flags = enabled)
    }

    @Test fun `a wrong password leads to a state of its page, told with the field that held a value`() {
        val map =
            map({
                act(login(password), ::type)
                act(login(filled = true))
                end(login(filled = true, message = "Wrong password"))
            })
        assertEquals(1, map.screensCount)
        assertEquals(emptyList(), map.arrowsList)
        assertEquals(listOf("Login: SHOWS Wrong password <- tap Log in [Password]x1"), map.said())
        val state = map.screensList.single().statesList.single()
        assertEquals("s1/1", state.id)
        assertEquals(map.lanesList.single().visitsList.last().evidenceId, state.evidenceId)
        assertEquals(listOf(2L), state.causesList.single().passagesList.map { it.callSeq })
        assertEquals(emptyList(), Regex("hunter2").findAll(map.toString()).toList())
    }

    @Test fun `an error, a snackbar and a toast are said by what they say`() {
        val map =
            map(
                {
                    act(login())
                    act(login(error = "Fill in a password"))
                    end(login(error = "Fill in a password", toasts = listOf(toast("No connection", 1), toast("Copied", 2, packageName = "com.other"))))
                },
                {
                    act(login())
                    end(
                        page("Login") {
                            node("EditText", "password", hint = "Password", bounds = password)
                            node("Button", "enter", text = "Log in", click = true, flags = enabled)
                            node("TextView", "$APP:id/snackbar_text", text = "Try later")
                        },
                    )
                },
            )
        assertEquals(
            listOf(
                "Login: ERROR Fill in a password <- tap Log in []x1",
                "Login: MESSAGE No connection <- tap Log in []x1",
                "Login: MESSAGE Try later <- tap Log in []x1",
            ),
            map.said(),
        )
        assertEquals(listOf("“Password” says “Fill in a password”", "says “No connection”", "says “Try later”"), map.summaries())
    }

    @Test fun `what only showed between two inputs counts, and is the picture of the state`() {
        val passing = login(error = "Wrong password")
        val map =
            map({
                act(login())
                between(passing)
                end(login())
            })
        assertEquals(listOf("Login: ERROR Wrong password <- tap Log in []x1"), map.said())
        assertEquals(passing.evidenceId, map.screensList.single().statesList.single().evidenceId)
        assertEquals(2, map.lanesList.single().visitsCount)
    }

    @Test fun `an error that changed the screen for a moment before another one came is a state of its own screen`() {
        val broken = page("Home", toasts = listOf(toast("No connection", 1))) { node("View", "error_banner") }
        val map =
            map({
                act(page("Home"))
                between(broken)
                end(page("Help"))
            })
        assertEquals(listOf("Home: MESSAGE No connection <- tap id=\"com.example.shop:id/any\" []x1"), map.said())
        assertEquals(broken.evidenceId, map.screensList.first().statesList.single().evidenceId)
        assertEquals(listOf(1, 1), map.screensList.map { it.looksCount }, "it is no look of a step")
        assertEquals(listOf("Home", "Help"), map.lanesList.single().visitsList.map { visit -> map.screensList.first { it.id == visit.screenId }.name })
    }

    @Test fun `a toast is shown by the screen kept right after the action, an error by the next one`() {
        val after = login(error = "Wrong password")
        val next = login(error = "Wrong password")
        val toasted = login(toasts = listOf(toast("Saved", 1)))
        val map =
            map({
                act(login())
                between(after)
                act(next)
                between(toasted)
                end(login(toasts = listOf(toast("Saved", 1))))
            })
        assertEquals(setOf(next.evidenceId, toasted.evidenceId), map.screensList.single().statesList.mapTo(HashSet()) { it.evidenceId })
    }

    @Test fun `a message about another screen is a state of the one that shows it`() {
        val map =
            map({
                act(page("Note", button) { node("Button", "delete", text = "Delete", bounds = button, click = true) })
                end(page("Notes", toasts = listOf(toast("Note deleted", 1))))
            })
        assertEquals(listOf("Notes: MESSAGE Note deleted <- tap Delete on Note []x1"), map.said())
    }

    @Test fun `a toast that waited for the one before it is not said of a later action`() {
        val map =
            map({
                act(login())
                act(login(password, toasts = listOf(toast("Saved", 1, 10))), ::type)
                act(login())
                act(login(toasts = listOf(toast("Saved", 2, 13))))
                end(login(toasts = listOf(toast("Saved", 3, 60))))
            })
        assertEquals(listOf("Login: MESSAGE Saved <- tap Log in []x2"), map.said())
    }

    private fun settings(
        saved: Int = 0,
        checked: Boolean = false,
        enabled: Boolean = false,
        rows: List<String> = emptyList(),
    ) = page("Settings") {
        node("TextView", "count", text = "Saved $saved times")
        node("CheckBox", "news", text = "News", click = true, flags = listOfNotNull(NodeFlag.FLAG_CHECKABLE, NodeFlag.FLAG_CHECKED.takeIf { checked }))
        node("Button", "save", text = "Save", click = true, flags = if (enabled) this@ScreenStatesTest.enabled else emptyList())
        node("RecyclerView", "rows") { rows.forEach { node("TextView", "row", text = it) } }
    }

    @Test fun `a control that changed is a state, and a count or a row is data`() {
        val map =
            map({
                act(settings())
                act(settings(saved = 1))
                act(settings(saved = 1, rows = listOf("Milk")))
                act(settings(saved = 1, checked = true, rows = listOf("Milk")))
                act(settings(saved = 1, checked = true, enabled = true))
                end(settings(saved = 1, enabled = true))
            })
        assertEquals(listOf("CHECKED News", "ENABLED Save", "UNCHECKED News"), map.said().map { it.substringAfter("Settings: ").substringBefore(" <-") })
        assertEquals(listOf("“News” is checked", "“Save” is enabled", "“News” is unchecked"), map.summaries())
    }

    @Test fun `a place that says something else nearly every time says data`() {
        fun clock(vararg said: String): Path.() -> Unit =
            {
                said.forEach { act(login(message = it)) }
                end(login(message = "Done"))
            }
        assertEquals(emptyList(), map(clock("One", "Two", "Three", "Four", "Five")).said())
        // It comes and goes again: that is the text once, not twice.
        val finds = listOf("One", "Two", "Three", "Four").flatMap { listOf(it, "") }.toTypedArray()
        assertEquals(emptyList(), map(clock(*finds)).said().filter { "SHOWS" in it && "Done" !in it })
        assertEquals(1, map(clock("One", "Two", "Two")).screensList.single().statesList.count { it.signsList.single().text == "Two" })
    }

    @Test fun `another part of a list that was scrolled is no state`() {
        fun form(from: Int) =
            page("Form") {
                node("ScrollView", "form", bounds = FULL, flags = listOf(NodeFlag.FLAG_SCROLLABLE)) {
                    (from..from + 5).forEach { node("TextView", text = "Part ${'A' + it}", bounds = bounds(0, 200 * (it - from), 1000, 200 * (it - from) + 100)) }
                }
            }
        assertEquals(
            emptyList(),
            map({
                act(form(0))
                end(form(2))
            }).said(),
        )
    }

    @Test fun `the same error is one state whatever led to it, and what changed with it only once is left out`() {
        val map =
            map(
                {
                    act(login())
                    end(login(error = "Wrong password", message = "Attempt one"))
                },
                {
                    act(login(password), ::type)
                    act(login(filled = true))
                    end(login(filled = true, error = "Wrong password"))
                },
            )
        assertEquals(listOf("Login: ERROR Wrong password <- tap Log in []x1 | tap Log in [Password]x1"), map.said())
    }

    @Test fun `a screen is not named after its error`() {
        fun page(error: String = "") =
            screen {
                window {
                    if (error.isNotEmpty()) node("TextView", "problem", text = error)
                    repeat(9) { node("View", "part$it") }
                    node("Button", "enter", text = "Log in", click = true)
                }
            }
        val map =
            map({
                act(page())
                act(page("Wrong password"))
                act(page("Wrong password"))
                end(page("Wrong password"))
            })
        assertEquals(listOf("Log in"), map.screensList.map { it.name })
    }

    @Test fun `an error in a dialog leaves it the same dialog`() {
        fun name(error: String = "") =
            screen {
                window(DIALOG) {
                    node("TextView", "title", text = "New folder")
                    node("EditText", "name", hint = "Name")
                    if (error.isNotEmpty()) node("TextView", "error", text = error)
                    node("Button", "cancel", text = "Cancel", click = true)
                    node("Button", "ok", text = "OK", click = true)
                }
            }
        val map =
            map({
                act(name())
                end(name("Enter a name"))
            })
        assertEquals(listOf("New folder: SHOWS Enter a name"), map.said().map { it.substringBefore(" <-") })
        assertEquals(1, map.screensCount)
    }

    /** A field of Compose: its label, its value and its error are texts in it. */
    private fun compose(
        value: String,
        placeholder: String = "",
        error: String = "",
        shown: String = value,
        echo: String = "",
        icon: String = "",
        secret: Boolean = false,
    ) = page("Topic", bounds(0, 400, 1000, 500)) {
        node("EditText", text = value, password = secret, bounds = bounds(0, 400, 1000, if (error.isEmpty()) 500 else 560)) {
            if (shown.isNotEmpty()) node("TextView", text = shown, bounds = bounds(20, 430, 300, 470))
            if (placeholder.isNotEmpty()) node("TextView", text = placeholder, bounds = bounds(20, 430, 300, 470))
            if (error.isNotEmpty()) node("TextView", text = error, bounds = bounds(20, 510, 300, 550))
            if (icon.isNotEmpty()) node("View", description = icon, bounds = bounds(900, 430, 960, 470))
        }
        if (echo.isNotEmpty()) node("TextView", "preview", text = echo)
    }

    /** Types into the field that holds [value] now, found by it. */
    private fun typed(
        seq: Long,
        value: String,
    ): LoggedEvent = type(seq).toBuilder().setCommand(Commands.setText(Selectors.text(value), "next")).build()

    @Test fun `what a field holds is never told, nor by the text that shows it, by one that repeats it or by the action`() {
        val map =
            map({
                act(compose("hunter2")) { typed(it, "hunter2") }
                act(compose("open sesame", echo = "open sesame")) { typed(it, "open sesame") }
                act(compose("<redacted>", shown = "••••")) { typed(it, "<redacted>") }
                act(compose("5550199", shown = "(555) 0199")) { typed(it, "5550199") }
                end(compose("last"))
            })
        assertEquals(emptyList(), map.said())
        assertEquals(emptyList(), Regex("hunter2|sesame|0199|last|•").findAll(map.toString()).map { it.value }.toList())
    }

    @Test fun `a shown password that lags behind its field is never told`() {
        val said =
            map({
                act(compose("<redacted>", shown = "<redacted>", secret = true)) { typed(it, "<redacted>") }
                act(compose("<redacted>", shown = "Milk", secret = true)) { typed(it, "<redacted>") }
                end(compose("<redacted>", shown = "<redacted>", error = "Too weak", secret = true))
            }).said().map { it.substringAfter(": ").substringBefore(" <-") }
        assertEquals(listOf("SHOWS Too weak"), said)
    }

    @Test fun `a sentence that repeats a value is told without it`() {
        fun searched(value: String) =
            map({
                act(compose(value, echo = "Ready")) { typed(it, value) }
                end(compose(value, echo = "No results for “$value” in 12abcd"))
            }).said().map { it.substringAfter(": ").substringBefore(" <-") }
        assertEquals(listOf("SHOWS No results for “…” in 12abcd"), searched("abc"))
        assertEquals(listOf("SHOWS No results for “…” in 12abcd"), searched("a (b"))
    }

    @Test fun `a button that shows in an emptied field is a state`() {
        val said =
            map({
                act(compose("Milk", icon = "Clear")) { typed(it, "Milk") }
                end(compose("", icon = "Paste"))
            }).said()
        assertEquals(listOf("SHOWS Paste"), said.map { it.substringAfter(": ").substringBefore(" <-").substringBefore(",") })
    }

    @Test fun `a placeholder that comes back is no state, and the error of the emptied field is one`() {
        val placeholder =
            map({
                act(compose("Milk")) { typed(it, "Milk") }
                act(compose("", placeholder = "Name")) { typed(it, "") }
                end(compose("Tea"))
            })
        assertEquals(emptyList(), placeholder.said())
        val error =
            map({
                act(compose("Milk")) { typed(it, "Milk") }
                end(compose("", placeholder = "Name", error = "Name cannot be empty"))
            })
        assertEquals(listOf("SHOWS Name cannot be empty"), error.said().map { it.substringAfter(": ").substringBefore(" <-") })
    }

    @Test fun `the day chosen in a calendar is data, and one of a few choices is a state`() {
        fun choices(
            chosen: Int,
            vararg labels: String,
        ) = page("Pick") { labels.forEachIndexed { index, label -> node("View", description = label, click = true, flags = enabled + if (index == chosen) listOf(NodeFlag.FLAG_SELECTED) else emptyList()) } }

        fun signs(vararg labels: String) =
            map({
                act(choices(0, *labels))
                end(choices(1, *labels))
            }).said().map { it.substringAfter(": ").substringBefore(" <-") }
        assertEquals(emptyList(), signs("Monday, January 4", "Monday, January 11", "Monday, January 18", "Monday, January 25"))
        assertEquals(listOf("SELECTED 30 days"), signs("7 days", "30 days", "90 days"))
    }

    @Test fun `a time, a number and different dates are data`() {
        fun signs(vararg said: String) =
            map({
                act(login())
                said.forEach { act(login(message = it)) }
            }).said()
        assertEquals(emptyList(), signs("05:00"))
        assertEquals(emptyList(), signs("11:41 PM"))
        assertEquals(emptyList(), signs("Jan 5, 2027", "Dec 3, 2026", "Jan 12, 2027", "Dec 8, 2026"))
        assertEquals(1, signs("3 attempts left").size)
    }

    @Test fun `something that only went away is no state`() {
        val map =
            map({
                act(login(message = "Wrong password"))
                end(login())
            })
        assertEquals(emptyList(), map.said())
    }

    @Test fun `a toolbar button that changed is a state, though it takes a long press to show its name`() {
        fun note(
            pin: String,
            row: String,
        ) = page("Note") {
            val held = enabled + NodeFlag.FLAG_LONG_CLICKABLE
            node("Button", description = pin, click = true, flags = held)
            node("LinearLayout", click = true, flags = held) { node("TextView", text = row) }
        }
        val map =
            map({
                act(note("Pin", "Milk"))
                end(note("Unpin", "Bread"))
            })
        assertEquals(listOf("SHOWS Unpin"), map.said().map { it.substringAfter(": ").substringBefore(" <-") })
    }
}
