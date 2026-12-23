package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.VideoTap
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

class RecordingTapOverlayTest {
    @TempDir lateinit var temp: Path

    private fun ffmpeg(vararg arguments: String): Boolean =
        runCatching {
            val process = ProcessBuilder("ffmpeg", "-nostdin", "-v", "error", *arguments).directory(temp.toFile()).redirectErrorStream(true).start()
            process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0
        }.getOrDefault(false)

    /** One second of plain video per size, muxed as one recording. */
    private fun recording(vararg sizes: Pair<Int, Int>): Path {
        val writer = Mp4Writer(temp.resolve("recording.mp4"))
        var index = 0
        for ((width, height) in sizes) {
            val source = "$width.h264"
            assumeTrue(
                ffmpeg(
                    "-f", "lavfi", "-i", "color=red:size=${width}x$height:rate=15", "-t", "1", "-c:v", "libx264", "-pix_fmt", "yuv420p",
                    "-bf", "0", "-x264-params", "aud=1", "-f", "h264", source,
                ),
                "ffmpeg cannot encode H.264 here",
            )
            val accessUnits = ArrayList<MutableList<ByteArray>>()
            for (unit in Mp4Writer.nalUnits(Files.readAllBytes(temp.resolve(source)))) {
                if ((unit[0].toInt() and 0x1f) == 9) accessUnits += ArrayList<ByteArray>()
                accessUnits.last() += unit
            }
            val config = accessUnits.first().filter { (it[0].toInt() and 0x1f) in setOf(7, 8) }
            writer.configureVideo(annexB(config), width, height)
            for (unit in accessUnits) {
                writer.writeVideo(annexB(unit), unit.any { (it[0].toInt() and 0x1f) == 5 }, index++ * 1_000_000L / 15)
            }
        }
        writer.finish(index * 1_000_000L / 15)
        return temp.resolve("recording.mp4")
    }

    private fun annexB(units: List<ByteArray>): ByteArray = units.fold(ByteArray(0)) { all, unit -> all + byteArrayOf(0, 0, 0, 1) + unit }

    private val tap =
        VideoTap
            .newBuilder()
            .setXFraction(0.5f)
            .setYFraction(0.5f)
            .setDisplayWidth(1080)
            .setDisplayHeight(1920)
            .setMonotonicNs(300_000_000)
            .build()

    private fun annotate(file: Path) = annotateRecording(file, listOf(tap), 0, 5_000_000_000, annotationByteLimit(file))

    @Test fun `rings are drawn on a recording of one size`() {
        val file = recording(180 to 320)
        assumeTrue(ffmpeg("-h", "filter=ass"), "ffmpeg has no libass here")
        assertEquals(temp.resolve("annotated.mp4"), annotate(file))
        assertTrue(ffmpeg("-xerror", "-i", "annotated.mp4", "-f", "null", "-"))
    }

    @Test fun `a recording that rotates is kept as it was`() {
        val file = recording(180 to 320, 320 to 180)
        val before = Files.readAllBytes(file)
        assertNull(annotate(file))
        assertArrayEquals(before, Files.readAllBytes(file))
        // Because of its sizes, not because FFmpeg could not read it.
        val widths = Files.readAllLines(temp.resolve("ffprobe.log")).filter { it.startsWith("width=") }.toSet()
        assertEquals(setOf("width=180", "width=320"), widths)
    }

    @Test fun `the render limit follows the length of the video`() {
        assertEquals(90, renderLimitSeconds(2.0))
        assertEquals(180, renderLimitSeconds(60.0))
        assertEquals(300, renderLimitSeconds(3_600.0))
    }
}
