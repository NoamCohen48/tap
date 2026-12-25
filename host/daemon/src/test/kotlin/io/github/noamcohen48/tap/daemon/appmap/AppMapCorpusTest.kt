package io.github.noamcohen48.tap.daemon.appmap

import io.github.noamcohen48.tap.api.v1.Bounds
import io.github.noamcohen48.tap.api.v1.NodeFlag
import io.github.noamcohen48.tap.api.v1.ScreenNode
import io.github.noamcohen48.tap.api.v1.WindowKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.zip.GZIPInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The rule for "the same screen" against recorded screens a person named (`resources/appmap`). The
 * numbers of the rule were chosen on most of these apps, so this guards against a regression. Only
 * `habits` and `tracker` say something about other apps: their screens were named before the rule
 * was tried on them, and it was not changed after.
 */
class AppMapCorpusTest {
    private class Result(
        val cardsOfScreen: Map<String, Set<Int>>,
        val cards: Int,
    ) {
        val named get() = cardsOfScreen.values.flatten().toSet().size
        val mixed: List<Set<String>> get() =
            cardsOfScreen.entries
                .flatMap { (screen, cards) -> cards.map { it to screen } }
                .groupBy({ it.first }, { it.second })
                .values
                .map { it.toSet() }
                .filter { it.size > 1 }
    }

    private fun run(app: String): Result {
        val text = GZIPInputStream(checkNotNull(javaClass.getResourceAsStream("/appmap/$app.json.gz"))).reader().readText()
        val corpus = Json.parseToJsonElement(text).jsonObject
        val strings = corpus.getValue("strings").jsonArray.map { it.jsonPrimitive.content }
        val packageName = corpus.getValue("package").jsonPrimitive.content
        val cards = ScreenCards()
        val found = HashMap<String, MutableSet<Int>>()
        corpus.getValue("states").jsonArray.forEach { state ->
            val nodes = state.jsonObject.getValue("nodes").jsonArray.map { node(it.jsonArray, strings, packageName) }
            val screen =
                StepScreen("", nodes, corpus.getValue("width").jsonPrimitive.int, corpus.getValue("height").jsonPrimitive.int)
            val look = checkNotNull(ScreenLook.of(screen, packageName))
            val front = checkNotNull(ScreenLook.front(screen))
            assertEquals(packageName to look.smallWindow, front.packageName to front.popup)
            if (front.popup) assertEquals(look.title.orEmpty(), front.title)
            val card = cards.place(look, null, "", screen)
            val name = state.jsonObject.getValue("screen").jsonPrimitive.content
            if (name != "?") found.getOrPut(name, ::HashSet) += card.index
        }
        return Result(found, cards.cards.size)
    }

    private fun node(
        value: JsonArray,
        strings: List<String>,
        packageName: String,
    ): ScreenNode {
        fun at(index: Int) = value[index].jsonPrimitive

        fun string(index: Int) = strings.getOrElse(at(index).int) { "" }
        return ScreenNode
            .newBuilder()
            .setWindowIndex(at(0).int)
            .setWindowKind(WindowKind.WINDOW_KIND_APPLICATION)
            .setWindowPackage(packageName)
            .setDepth(at(1).int)
            .setClassName(string(2))
            .setResourceName(string(3))
            .addAllFlags(at(4).content.map(FLAGS::getValue))
            .setText(at(5).content)
            .setContentDescription(at(6).content)
            .apply {
                if (value.size > 7) {
                    setBounds(Bounds.newBuilder().setLeft(at(7).int).setTop(at(8).int).setRight(at(9).int).setBottom(at(10).int))
                }
            }.build()
    }

    @Test fun `recorded screens are hardly joined wrongly and are split at most this much`() {
        // Screens a person named to cards of those screens. Catima's extra cards are menus and date pickers
        // open over a screen, which the person's list counts as that screen.
        val expected =
            mapOf("wizard" to (7 to 7), "loop" to (8 to 9), "notes" to (9 to 16), "catima" to (14 to 31), "player" to (16 to 18), "habits" to (14 to 17), "tracker" to (16 to 23))
        // The same form, which says "Created" and has a back arrow in one of them.
        val mixed = mapOf("tracker" to listOf(setOf("NewHabit", "EditHabit")))
        expected.forEach { (app, counts) ->
            val result = run(app)
            assertEquals(mixed[app].orEmpty(), result.mixed, "$app: cards that hold different screens")
            assertEquals(counts.first, result.cardsOfScreen.size, "$app: screens")
            assertTrue(result.named <= counts.second, "$app: ${result.named} cards for ${counts.first} screens, was ${counts.second}")
            println("$app: ${result.named} cards for ${result.cardsOfScreen.size} named screens, ${result.cards} cards in all")
        }
    }

    private companion object {
        val FLAGS =
            mapOf(
                'c' to NodeFlag.FLAG_CLICKABLE,
                'l' to NodeFlag.FLAG_LONG_CLICKABLE,
                'k' to NodeFlag.FLAG_CHECKABLE,
                's' to NodeFlag.FLAG_SCROLLABLE,
                'e' to NodeFlag.FLAG_EDITABLE,
            )
    }
}
