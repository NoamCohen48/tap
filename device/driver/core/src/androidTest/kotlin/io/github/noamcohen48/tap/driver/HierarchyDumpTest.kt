package io.github.noamcohen48.tap.driver

import android.util.Xml
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayOutputStream
import java.io.StringReader

/** Runs in the CI device lane, with the fixture installed and no Tap session attached. */
@RunWith(AndroidJUnit4::class)
class HierarchyDumpTest {
    @Test
    fun diagnosticDumpMatchesUiAutomatorApartFromFieldState() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        device.executeShellCommand("am force-stop $PACKAGE")
        try {
            device.executeShellCommand("am start -W -n $PACKAGE/.FieldStateActivity")
            assertTrue(device.wait(Until.hasObject(By.res(PACKAGE, "validate_field")), 10_000))
            // The window can still change between two dumps (its system-bar background views
            // come and go right after the activity starts), so Tap's dump is compared only when
            // UiAutomator's dumps on either side of it agree: the window held still meanwhile.
            repeat(STILL_ATTEMPTS) {
                device.waitForIdle()
                val before = fixtureTree(upstreamDump(device))
                val tap = fixtureTree(ByteArrayOutputStream().also { HierarchyDump.write(UiScreen(instrumentation, device), it, 420) }.toString("UTF-8"), tapDump = true)
                if (before != fixtureTree(upstreamDump(device))) return@repeat
                assertFalse("Fixture must be present, not two empty trees", before.isEmpty())
                assertEquals(before, tap)
                return
            }
            fail("The fixture window kept changing between dumps in $STILL_ATTEMPTS attempts")
        } finally {
            device.executeShellCommand("am force-stop $PACKAGE")
        }
    }

    private fun upstreamDump(device: UiDevice): String = ByteArrayOutputStream().also { device.dumpWindowHierarchy(it) }.toString("UTF-8")

    /** Compare structure and every attribute, not serializer whitespace. Ignore unrelated system
     * windows (the clock can change between dumps); omit only Tap's extra diagnostic attributes. */
    private fun fixtureTree(
        xml: String,
        tapDump: Boolean = false,
    ): List<Pair<Int, Map<String, String>>> {
        val parser = Xml.newPullParser().apply { setInput(StringReader(xml)) }
        val nodes = mutableListOf<Pair<Int, Map<String, String>>>()
        var fixtureWindow = false
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG || parser.name != "node") continue
            val attributes = (0 until parser.attributeCount).associate { parser.getAttributeName(it) to parser.getAttributeValue(it) }
            if (parser.depth == 2) fixtureWindow = attributes["package"] == PACKAGE
            if (fixtureWindow) {
                // Upstream has no type attribute; Tap's fixture window must be application type.
                if (tapDump) assertEquals("1", attributes["window-type"])
                // The field reports itself editable from the node, not from its class name.
                if (tapDump && attributes["resource-id"] == "$PACKAGE:id/field_state_input") assertEquals("true", attributes["editable"])
                if (tapDump && attributes["resource-id"] == "$PACKAGE:id/validate_field") assertEquals("false", attributes["editable"])
                nodes += parser.depth to attributes.filterKeys { it !in EXTRA_ATTRIBUTES }
            }
        }
        return nodes
    }

    private companion object {
        const val PACKAGE = "io.github.noamcohen48.tap.fixture"
        val EXTRA_ATTRIBUTES = setOf("showing-hint", "content-invalid", "error", "window-type", "editable", "web", "actions", "custom-actions", "full-bounds")
        const val STILL_ATTEMPTS = 5
    }
}
