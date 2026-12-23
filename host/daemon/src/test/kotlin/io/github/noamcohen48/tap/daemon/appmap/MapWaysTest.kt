package io.github.noamcohen48.tap.daemon.appmap

import io.github.noamcohen48.tap.api.v1.AppMap
import io.github.noamcohen48.tap.api.v1.FindWayResponse
import io.github.noamcohen48.tap.api.v1.MapAction
import io.github.noamcohen48.tap.api.v1.MapArrow
import io.github.noamcohen48.tap.api.v1.MapLane
import io.github.noamcohen48.tap.api.v1.MapPassage
import io.github.noamcohen48.tap.api.v1.MapScreen
import io.github.noamcohen48.tap.api.v1.MapVisit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MapWaysTest {
    private val lanes = mutableListOf<MapLane.Builder>()
    private val arrows = LinkedHashMap<Triple<String, String, String>, MapArrow.Builder>()
    private var calls = 0L

    private fun action(target: String) = MapAction.newBuilder().setOperation("tap").setTarget(target)

    /**
     * One device's path, `home -> cart`: the screens, each with what was tapped on it. A tap that ends
     * in `?` may not have reached the device, and one that ends in `^` led through another app.
     */
    private fun path(vararg steps: Pair<String, String>) {
        val lane = MapLane.newBuilder().setId("lane${lanes.size}").setStartedAtMs(lanes.size.toLong())
        lanes += lane
        var from = ""
        var by = "launch"
        for ((screen, tapped) in steps) {
            if (screen != from) {
                val name = by.trimEnd('?', '^')
                val arrow =
                    arrows.getOrPut(Triple(from, screen, by)) {
                        MapArrow
                            .newBuilder()
                            .setFromScreenId(from)
                            .setToScreenId(screen)
                            .setAction(action(name))
                            .setThroughPackage(if (by.endsWith('^')) "com.browser" else "")
                    }
                arrow.addPassages(MapPassage.newBuilder().setLaneId(lane.id).setCallSeq(calls).setUncertain(by.endsWith('?')))
            }
            lane.addVisits(MapVisit.newBuilder().setScreenId(screen).setCallSeq(++calls).setAction(action(tapped.trimEnd('?', '^'))))
            from = screen
            by = tapped
        }
    }

    private fun way(
        to: String,
        from: String = "",
    ): FindWayResponse {
        val ids = lanes.flatMap { it.visitsList }.map { it.screenId }.distinct() + "island"
        val map =
            AppMap
                .newBuilder()
                .addAllScreens(ids.map { MapScreen.newBuilder().setId(it).build() })
                .addAllArrows(arrows.values.map { it.build() })
                .addAllLanes(lanes.map { it.build() })
        return MapWays(map.build()).find(from, to)
    }

    /** `launch > home: Menu > cart`: what was tapped, and on which screen it was. */
    private fun FindWayResponse.said() =
        stepsList.joinToString(" > ") { step ->
            val before = step.beforeList.joinToString("") { "${it.target}, " }
            listOf(step.arrow.fromScreenId, "$before${step.arrow.action.target}").filter { it.isNotEmpty() }.joinToString(": ")
        }

    @Test fun `the shortest way is told, from the launch or from another screen`() {
        path("home" to "Menu", "menu" to "Cart", "cart" to "Pay", "pay" to "")
        path("home" to "Cart icon", "cart" to "Back")
        assertEquals("launch > home: Cart icon > cart: Pay", way("pay").said())
        assertEquals("menu: Cart > cart: Pay", way("pay", from = "menu").said())
        assertTrue(way("home", from = "home").run { found && stepsCount == 0 })
        assertFalse(way("island").found)
        assertFalse(way("menu", from = "pay").found)
    }

    @Test fun `what was filled in first is told, of the time that needed least`() {
        path("login" to "Log in", "login" to "Email", "login" to "Password", "login" to "Help", "login" to "Log in", "home" to "")
        path("login" to "Email", "login" to "Password", "login" to "Log in", "home" to "")
        assertEquals("launch > login: Email, Password, Log in", way("home").said())
    }

    @Test fun `what an earlier visit of the screen did is not part of the way`() {
        path("home" to "Search", "list" to "Back", "home" to "Settings", "settings" to "")
        assertEquals("launch > home: Settings", way("settings").said())
    }

    @Test fun `a surer way may be somewhat longer`() {
        path("home" to "Quick?", "settings" to "")
        path("home" to "Web^", "settings" to "")
        path("home" to "More", "more" to "Settings", "settings" to "")
        assertEquals("launch > home: More > more: Settings", way("settings").said())
        path("home" to "Far?", "island" to "")
        assertEquals("launch > home: Far", way("island").said())
    }

    @Test fun `a screen the map does not have is refused`() {
        path("home" to "")
        for (wrong in listOf({ way("gone") }, { way("home", from = "gone") })) {
            val refused = assertFailsWith<SavedMapException> { wrong() }
            assertEquals(SavedMapException.Problem.NOT_FOUND, refused.problem)
        }
    }
}
