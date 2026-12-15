package io.github.noamcohen48.tap.junit5

import io.github.noamcohen48.tap.sdk.Bounds
import io.github.noamcohen48.tap.sdk.ErrorCode
import io.github.noamcohen48.tap.sdk.VisualFrame
import io.github.noamcohen48.tap.sdk.VisualStep
import io.github.noamcohen48.tap.sdk.VisualTouch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.zip.ZipInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertContentEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class VisualReportTest {
    @Test
    fun usesDriverGeometryAndDoesNotDrawATouchForAmbiguity() {
        val report = VisualReport()
        val target = Bounds(20, 40, 60, 80)
        val jpeg = "test image bytes".encodeToByteArray()
        val first = assertNotNull(report.reserve())
        val second = assertNotNull(report.reserve())
        val succeeded = VisualFrame(jpeg, 100, 200, listOf(target), VisualTouch(40, 60))
        val ambiguous = VisualFrame(jpeg, 100, 200, listOf(target, Bounds(61, 40, 92, 80)), null)
        report.record(VisualStep(second, "device", 1, "Tap <button>", true, 12, ErrorCode.AMBIGUOUS, frame = ambiguous))
        report.record(VisualStep(first, "device", 1, "Tap Compose", true, 76, frame = succeeded))

        val entries = unzip(assertNotNull(report.archive("<test>", "passed")))
        val timeline = Json.parseToJsonElement(entries.getValue("timeline.json").decodeToString()).jsonObject
        assertEquals("tap-visual/1", timeline.getValue("schema").jsonPrimitive.content)
        assertEquals("<test>", timeline.getValue("identity").jsonPrimitive.content)
        val steps = timeline.getValue("steps").jsonArray.map { it.jsonObject }
        val firstFrame = steps[0].getValue("frame").jsonObject
        val secondFrame = steps[1].getValue("frame").jsonObject
        assertContentEquals(jpeg, entries.getValue(firstFrame.getValue("path").jsonPrimitive.content))
        assertContentEquals(jpeg, entries.getValue(secondFrame.getValue("path").jsonPrimitive.content))
        assertEquals(40, firstFrame.getValue("touch").jsonObject.getValue("x").jsonPrimitive.int)
        assertEquals(JsonNull, secondFrame.getValue("touch"))
        assertEquals(2, secondFrame.getValue("targets").jsonArray.size)
        assertEquals("AMBIGUOUS", steps[1].getValue("error").jsonPrimitive.content)
    }

    @Test
    fun showsMissingCapturesAndBoundsCaptureWork() {
        val report = VisualReport()
        assertNull(report.archive("test", "passed"))
        val first = assertNotNull(report.reserve())
        report.record(VisualStep(first, "device", 1, "Tap", true, 10))
        repeat(39) { assertNotNull(report.reserve()) }
        assertNull(report.reserve())
        val entries = unzip(assertNotNull(report.archive("test", "failed")))
        assertEquals(setOf("timeline.json"), entries.keys)
        val timeline = Json.parseToJsonElement(entries.getValue("timeline.json").decodeToString()).jsonObject
        assertEquals(1, timeline.getValue("omitted_steps").jsonPrimitive.int)
        val steps = timeline.getValue("steps").jsonArray.map { it.jsonObject }
        assertEquals(40, steps.size)
        assertEquals(JsonNull, steps.first().getValue("frame"))
        assertEquals("false", steps.last().getValue("result_received").jsonPrimitive.content)
    }

    private fun unzip(bytes: ByteArray): Map<String, ByteArray> =
        ZipInputStream(bytes.inputStream()).use { zip ->
            buildMap {
                while (true) {
                    val entry = zip.nextEntry ?: break
                    assertEquals(0, entry.method)
                    put(entry.name, zip.readBytes())
                }
            }
        }
}
