package io.github.noamcohen48.tap.driver

import io.github.noamcohen48.tap.driver.WindowFrames.Box
import org.junit.Assert.assertEquals
import org.junit.Test

class WindowFramesTest {
    @Test
    fun aWindowReportedMovedByItsSurfaceInsetsTakesItsRootsFrame() {
        // SM-J810G (API 29): a dialog with 56 px surface insets, frame [18,545][701,893].
        val reported = Box(-38, 489, 645, 837)
        val root = Box(18, 545, 701, 893)
        assertEquals(root, WindowFrames.correctedFrame(reported, root))
    }

    @Test
    fun aWindowReportedWhereItsRootIsKeepsItsBounds() {
        val bounds = Box(28, 943, 1052, 1456)
        assertEquals(bounds, WindowFrames.correctedFrame(bounds, bounds))
    }

    @Test
    fun aRootLargerThanTheReportedBoundsDoesNotReplaceThem() {
        // The keyboard and the shade take touches on part of their surface: the bounds say which.
        val keyboard = Box(0, 1517, 1080, 2400)
        val surface = Box(0, 63, 1080, 2400)
        assertEquals(keyboard, WindowFrames.correctedFrame(keyboard, surface))
    }

    @Test
    fun anEmptyRootDoesNotReplaceTheReportedBounds() {
        val reported = Box(10, 10, 20, 20)
        assertEquals(reported, WindowFrames.correctedFrame(reported, Box(30, 30, 30, 30)))
    }

    @Test
    fun onlyAWindowThatIsOutsideTheDisplayWithItsRootIsPastIt() {
        val display = Box(0, 0, 1080, 2400)
        // Pages of Settings (API 35) as they slide in and as they are uncovered again.
        for (page in listOf(Box(184, 0, 1264, 2400), Box(-251, 0, 829, 2400))) {
            assertEquals(page, WindowFrames.pastDisplay(page, page, display))
        }
        val dialog = Box(120, 629, 960, 1770)
        assertEquals(null, WindowFrames.pastDisplay(display, display, display))
        assertEquals(null, WindowFrames.pastDisplay(dialog, dialog, display))
        // Moved up for the keyboard: the root only. Surface insets: the window only.
        assertEquals(null, WindowFrames.pastDisplay(display, Box(0, -400, 1080, 2000), display))
        assertEquals(null, WindowFrames.pastDisplay(Box(-38, 489, 645, 837), Box(18, 545, 701, 893), display))
        // A window of another display has no area in a paired screenshot.
        assertEquals(null, WindowFrames.pastDisplay(dialog, dialog, Box(0, 0, 0, 0)))
    }
}
