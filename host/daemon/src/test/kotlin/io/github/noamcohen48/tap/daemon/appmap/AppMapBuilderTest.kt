package io.github.noamcohen48.tap.daemon.appmap

import io.github.noamcohen48.tap.api.v1.AppMap
import io.github.noamcohen48.tap.api.v1.DeviceCall
import io.github.noamcohen48.tap.api.v1.HistoryIssueKind
import io.github.noamcohen48.tap.api.v1.InputOutcome
import io.github.noamcohen48.tap.api.v1.LoggedEvent
import io.github.noamcohen48.tap.api.v1.WindowKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppMapBuilderTest {
    private fun map(vararg lanes: List<LaneStep>): AppMap =
        AppMapBuilder(APP)
            .apply { lanes.forEachIndexed { index, steps -> lane("d$index", "c$index", "emu", 0).apply { steps.forEach(::add) } } }
            .build()

    private fun step(
        call: LoggedEvent?,
        screen: StepScreen? = null,
    ) = LaneStep(call, screen)

    private fun AppMap.name(id: String) = screensList.firstOrNull { it.id == id }?.name ?: "start"

    /** `start -launch-> Home`. */
    private fun AppMap.ways(): List<String> =
        arrowsList.map { arrow ->
            val action = if (arrow.hasAction()) arrow.action.operation else "by itself"
            val through = if (arrow.throughPackage.isEmpty()) "" else " through ${arrow.throughPackage}"
            "${name(arrow.fromScreenId)} -$action-> ${name(arrow.toScreenId)}$through" + if (arrow.passagesList.all { it.uncertain }) "?" else ""
        }

    @Test fun `the screen before a step is what the step before it led to`() {
        val map =
            map(
                listOf(
                    step(app(1, "launch")),
                    step(tap(2), page("Home")),
                    step(tap(3), page("Cart")),
                    step(tap(4), page("Cart")),
                    step(null, page("Home")),
                ),
            )
        assertEquals(listOf("start -launch-> Home", "Home -tap-> Cart", "Cart -tap-> Home"), map.ways())
        assertEquals(listOf("Home", "Cart"), map.screensList.map { it.name })
        assertEquals(listOf(2L, 3L, 4L, 0L), map.lanesList.single().visitsList.map { it.callSeq })
        assertEquals(4, map.arrowsList.last().passagesList.single().callSeq)
        assertEquals(emptyList(), map.issuesList)
    }

    @Test fun `the same way taken in two sessions is one arrow with two passages`() {
        val lane = { listOf(step(app(1, "launch")), step(tap(2), page("Home")), step(null, page("Cart"))) }
        val map = map(lane(), lane())
        assertEquals(listOf("start -launch-> Home", "Home -tap-> Cart"), map.ways())
        assertEquals(listOf("d0", "d1"), map.arrowsList.last().passagesList.map { it.laneId })
    }

    @Test fun `an input that was not sent draws nothing and an unknown one is uncertain`() {
        val unsent = map(listOf(step(tap(1, InputOutcome.INPUT_OUTCOME_NOT_SENT), page("Home")), step(null, page("Home"))))
        assertEquals(emptyList(), unsent.ways())
        val unknown = map(listOf(step(tap(1, InputOutcome.INPUT_OUTCOME_UNKNOWN), page("Home")), step(null, page("Cart"))))
        assertEquals(listOf("Home -tap-> Cart?"), unknown.ways())
        val splash = map(listOf(step(tap(1, InputOutcome.INPUT_OUTCOME_NOT_SENT), page("Splash")), step(null, page("Home"))))
        assertEquals(listOf("Splash -by itself-> Home"), splash.ways())
    }

    @Test fun `a step without its screen breaks the path and is reported`() {
        val map = map(listOf(step(tap(1), page("Home")), step(tap(2)), step(tap(3), page("Cart")), step(null, page("Paid"))))
        assertEquals(listOf("Cart -tap-> Paid"), map.ways())
        assertEquals(HistoryIssueKind.HISTORY_ISSUE_KIND_INCOMPLETE, map.issuesList.single().kind)
        assertTrue("steps without a screen (1)" in map.issuesList.single().message)
    }

    @Test fun `an activity that has drawn nothing yet is not a screen`() {
        val blank = {
            screen {
                window {
                    node("LinearLayout") { node("FrameLayout", "android:id/content") }
                    node("View", "android:id/navigationBarBackground")
                }
            }
        }
        val waited = map(listOf(step(app(1, "launch")), step(tap(2, InputOutcome.INPUT_OUTCOME_NOT_SENT), blank()), step(null, page("Home"))))
        assertEquals(listOf("start -launch-> Home"), waited.ways())
        // It may have reached Home, so nothing says what opened Cart.
        val hasty = map(listOf(step(app(1, "launch")), step(tap(2), blank()), step(tap(3), page("Cart")), step(null, page("Paid"))))
        assertEquals(listOf("Cart -tap-> Paid"), hasty.ways())
        assertEquals(listOf("Cart", "Paid"), hasty.screensList.map { it.name })
        assertEquals(emptyList(), hasty.issuesList)
        // With a title it says which screen it is.
        val titled = screen { window { node("TextView", "title", text = "Orders") { node("FrameLayout", "android:id/content") } } }
        assertEquals(listOf("Orders"), map(listOf(step(null, titled))).screensList.map { it.name })
    }

    @Test fun `clearing data or stopping the app starts a new path`() {
        for (operation in listOf("clear_data", "force_stop")) {
            val map =
                map(
                    listOf(
                        step(tap(1), page("Cart")),
                        step(app(2, operation), page("Paid")),
                        step(app(3, "launch")),
                        step(null, page("Home")),
                    ),
                )
            assertEquals(listOf("Cart -tap-> Paid", "start -launch-> Home"), map.ways())
        }
    }

    @Test fun `what a shell command led to is not drawn as the way of the step before it`() {
        val shell = LoggedEvent.newBuilder().setSeq(2).setDevice(DeviceCall.newBuilder().setOperation("shell")).build()
        val map = map(listOf(step(tap(1), page("Cart")), step(shell, page("Paid")), step(tap(3), page("Home")), step(null, page("Cart"))))
        assertEquals(listOf("Cart -tap-> Paid", "Home -tap-> Cart"), map.ways())
    }

    @Test fun `another app is an exit, and the way back names it`() {
        val browser = screen { window(packageName = "com.browser") { node("View", "page") } }
        val map = map(listOf(step(tap(1), page("Login")), step(tap(2), browser), step(tap(3), browser), step(null, page("Home"))))
        assertEquals(listOf("Login -tap-> Home through com.browser"), map.ways())
        assertEquals(listOf("com.browser" to 1), map.screensList.first().exitsList.map { it.packageName to it.times })
        assertEquals(1, map.arrowsList.single().passagesList.single().callSeq)
        assertEquals(2, map.screensCount)
    }

    @Test fun `a dialog belongs to the screen that opened it, through another dialog`() {
        val map =
            map(
                listOf(
                    step(tap(1), page("Cart")),
                    step(tap(2), dialog("Remove everything?", "Yes", "No")),
                    step(tap(3), dialog("Really?", "Sure", "Cancel")),
                    step(null, page("Home")),
                ),
            )
        val (cart, first, second, home) = map.screensList
        assertEquals(listOf(cart.id, cart.id), listOf(first.overScreenId, second.overScreenId))
        assertEquals(listOf("Remove everything?", "Really?"), listOf(first.name, second.name))
        assertEquals("", home.overScreenId)
        assertTrue(second.smallWindow && !home.smallWindow)
    }

    @Test fun `dialogs of one shape join only when they say the same`() {
        val steps = listOf("Delete the note?", "Delete the note?", "Name is empty").map { step(tap(1), dialog(it, "OK $it", "Back")) }
        assertEquals(2, map(steps).screensCount)
    }

    @Test fun `in another language the same control must have opened the dialog`() {
        val button = bounds(1, 2, 3, 4)
        val home = { page("Home", button) { node("Button", "delete", text = "x", bounds = button, click = true) } }
        val russian = dialog("Удалить?", "Да", "Нет")
        val english = listOf(step(tap(1), home()), step(tap(2), dialog("Delete?", "Yes", "No")))
        val joined = map(english, listOf(step(app(1, "set_locales", APP, "ru")), step(tap(2), home()), step(null, russian)))
        assertEquals(2, joined.screensCount)
        val sameLanguage = map(english, listOf(step(tap(2), home()), step(null, russian)))
        assertEquals(3, sameLanguage.screensCount)
        val otherControl = map(english, listOf(step(app(1, "set_locales", APP, "ru")), step(tap(2), page("Home", FULL)), step(null, russian)))
        assertEquals(3, otherControl.screensCount)
        // The device's own language is read with each screen.
        val device = listOf(step(tap(2), home().speaking("ru-RU")), step(null, russian.speaking("ru-RU")))
        assertEquals(2, map(english, device).screensCount)
    }

    private fun StepScreen.speaking(locales: String) =
        StepScreen(evidenceId, nodes, displayWidth, displayHeight, hasPicture, target, locales = locales)

    @Test fun `an action is named after what a person sees, and never after what was typed`() {
        val target = bounds(5, 5, 50, 50)

        fun named(content: ScreenBuilder.() -> Unit) = AppMapBuilder.action(tap(1), screen(target) { window(content = content) }).target
        assertEquals("Pay", named { node("Button", "pay", text = "Pay", bounds = target, click = true) })
        assertEquals("Card", named { node("LinearLayout", "row", bounds = target, click = true) { node("TextView", text = "Card") } })
        assertEquals("fab", named { node("ImageButton", "fab", bounds = target, click = true) })
        val typed =
            LoggedEvent
                .newBuilder()
                .setCommand(
                    io.github.noamcohen48.tap.protocol.Commands.setText(
                        io.github.noamcohen48.tap.protocol.Selectors
                            .resource("$APP:id/name"),
                        "Ada",
                    ),
                ).build()
        val field = screen(target) { window { node("EditText", "name", text = "Grace", bounds = target) } }
        assertEquals("name", AppMapBuilder.action(typed, field).target)
    }

    @Test fun `a session without screens says so and draws nothing`() {
        val map = map(listOf(step(app(1, "launch")), step(tap(2)), step(tap(3))))
        assertEquals(0, map.screensCount)
        assertTrue("without keeping screens" in map.issuesList.single().message)
    }

    @Test fun `the look ignores text, rows, bars, the keyboard and tiny windows`() {
        fun look(
            rows: Int,
            text: String,
            extra: ScreenBuilder.() -> Unit = {},
        ) = ScreenLook.of(
            screen {
                window {
                    node("TextView", "title", text = text)
                    node("RecyclerView", "list") { repeat(rows) { node("TextView", "row", text = "$text $it") } }
                }
                extra()
            },
            APP,
        )!!
        val plain = look(1, "Notes")
        val busy =
            look(5, "Заметки") {
                window(bounds(0, 1200, 1000, 2000), "com.keyboard", WindowKind.WINDOW_KIND_INPUT_METHOD)
                window(bounds(0, 0, 1000, 60), "com.android.systemui", WindowKind.WINDOW_KIND_STATUS_BAR)
                window(bounds(100, 100, 200, 200)) { node("TextView", "tooltip", text = "Sort") }
            }
        assertEquals(plain.hash, busy.hash)
        val popup = look(1, "Notes") { window(DIALOG) { node("TextView", text = "A") } }
        assertNotEquals(plain.hash, popup.hash)
        assertTrue(popup.smallWindow && !plain.smallWindow)
        assertNull(ScreenLook.of(screen { window(packageName = "other") }, APP))
        // Compose: an open menu can be the only window of the dump.
        assertTrue(ScreenLook.of(screen { window(bounds(100, 100, 200, 200)) { node("TextView", text = "Sort") } }, APP)!!.smallWindow)
    }

    @Test fun `the pages of a pager are screens and not rows of its list`() {
        fun tab(name: String) =
            screen {
                window {
                    repeat(8) { node("View", "frame_$it") }
                    node("ViewPager", "pager") {
                        node("RecyclerView") { node("FrameLayout") { repeat(4) { node("View", "${name}_$it") } } }
                    }
                }
            }
        val looks = listOf("records", "settings").map { ScreenLook.of(tab(it), APP)!! }

        assertTrue("records_0" in looks[0].elements)
        val cards = ScreenCards()
        assertEquals(listOf(0, 1), looks.map { cards.place(it, null, "en", page("Any")).index })
    }

    @Test fun `screens that name nothing join only when they say the same`() {
        fun bare(text: String) = screen { window { repeat(3) { node("View", text = "$text $it", click = true) } } }
        assertEquals(2, map(listOf(step(tap(1), bare("Receive")), step(tap(2), bare("Settings")), step(null, bare("Receive")))).screensCount)
    }

    @Test fun `a screen that names nothing is the same one whatever its list holds`() {
        fun library(
            tab: String,
            header: String,
            vararg songs: String,
        ) = screen {
            window {
                node("View", text = header)
                node("View", text = "$header options", click = true)
                node("View") { songs.forEach { song -> node("View", click = true) { listOf(song, "By $song").forEach { node("TextView", text = it) } } } }
                node("View") {
                    listOf("Songs", "Albums", "Queue").forEach { name ->
                        node("View", click = name != tab) { repeat(2) { node("TextView", text = name) } }
                    }
                }
            }
        }

        fun screens(vararg screens: StepScreen) = map(screens.mapIndexed { index, screen -> step(tap(index + 1L), screen) }).screensCount
        val two = library("Songs", "All songs 2", "Ada", "Bea")
        assertEquals(1, screens(two, library("Songs", "All songs 3", "Cleo", "Dora", "Emil"), two))
        assertEquals(2, screens(two, library("Albums", "All albums 2", "Ada", "Bea"), two))
    }

    @Test fun `a list scrolled to other rows is the same screen when its parts have names`() {
        fun products(
            first: Int,
            list: String = "products",
        ) = screen {
            window { node("RecyclerView", list) { (first..first + 5).forEach { node("TextView", "row", text = "Product $it") } } }
        }

        fun screens(vararg screens: StepScreen) = map(screens.mapIndexed { index, screen -> step(tap(index + 1L), screen) }).screensCount
        assertEquals(1, screens(products(1), products(12), products(23)))
        assertEquals(2, screens(products(1), products(1, "members")))
        assertEquals(2, screens(products(1, ""), products(12, "")))
    }
}
