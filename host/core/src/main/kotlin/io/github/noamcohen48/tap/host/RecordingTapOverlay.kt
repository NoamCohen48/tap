package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.VideoTap
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.logging.Logger
import kotlin.math.roundToInt

private const val PULSE_MS = 300
private val log = Logger.getLogger("io.github.noamcohen48.tap.host.RecordingTapOverlay")

/**
 * Burns tap rings into the video track and copies the audio track, if any. Null keeps the
 * original: no tap to draw, no FFmpeg, or a video whose frames change size (the device rotated),
 * which one encoded track could only show squashed. Blocks while FFmpeg runs, for at most
 * [renderLimitSeconds]; an interrupt ends it.
 */
fun annotateRecording(
    input: Path,
    taps: List<VideoTap>,
    originNs: Long,
    stoppedNs: Long,
    maxBytes: Long,
    videoTimeUs: (Long) -> Long = { (it - originNs) / 1_000 },
): Path? {
    val directory = input.parent
    val output = directory.resolve("annotated.${input.fileName.toString().substringAfterLast('.')}")
    val captureEndNs = stoppedNs
    val markers = taps.filter {
        it.monotonicNs in originNs..captureEndNs &&
            it.xFraction in 0f..1f && it.yFraction in 0f..1f &&
            it.displayWidth > 0 && it.displayHeight > 0
    }
    if (markers.isEmpty()) return null
    return try {
        // A stream changes size only at a key frame, so those are enough and quick to decode.
        mediaProcess(
            directory, "ffprobe.log", 30,
            "ffprobe", "-v", "error", "-select_streams", "v:0", "-skip_frame", "nokey",
            "-show_entries", "frame=width,height:format=duration", "-of", "default=noprint_wrappers=1", input.fileName.toString(),
        )
        val probed = Files.readAllLines(directory.resolve("ffprobe.log")).filter { '=' in it }.map { it.substringBefore('=') to it.substringAfter('=') }
        val duration = probed.lastOrNull { it.first == "duration" }?.second?.toDouble() ?: 0.0
        if (!duration.isFinite() || duration <= 0) throw IOException("invalid media duration")
        val width = probed.filter { it.first == "width" }.map { it.second.toInt() }.distinct().singleOrNull()
        val height = probed.filter { it.first == "height" }.map { it.second.toInt() }.distinct().singleOrNull()
        if (width == null || height == null) throw IOException("the frames change size, as when the device rotates")
        val lastTap = markers.maxOf { videoTimeUs(it.monotonicNs) } / 1e6
        val end = maxOf(duration, minOf(lastTap + PULSE_MS / 1000.0, videoTimeUs(captureEndNs) / 1e6))
        Files.writeString(directory.resolve("taps.ass"), tapSubtitles(width, height, markers, videoTimeUs))
        // Resample before drawing so static portions can still show and clear a pulse.
        val padding = String.format(Locale.ROOT, "%.6f", end - duration + 0.1)
        mediaProcess(
            directory, "ffmpeg.log", renderLimitSeconds(end),
            "ffmpeg", "-nostdin", "-v", "error", "-i", input.fileName.toString(),
            "-map", "0:v:0", "-map", "0:a?", "-c:v", "libx264", "-preset", "veryfast", "-crf", "22",
            "-pix_fmt", "yuv420p", "-c:a", "copy",
            "-vf", "fps=30,tpad=stop_mode=clone:stop_duration=$padding,ass=taps.ass",
            "-t", String.format(Locale.ROOT, "%.6f", end),
            "-fs", (maxBytes + 1024 * 1024).toString(), output.fileName.toString(),
        )
        if (Files.size(output) !in 1..maxBytes) throw IOException("annotated video exceeds the recording size limit")
        output
    } catch (failure: IOException) {
        log.warning("Saved original recording without tap rings: ${failure.message}")
        null
    } catch (failure: NumberFormatException) {
        log.warning("Saved original recording without tap rings: invalid media duration")
        null
    }
}

/** Three times the video's length, which leaves room for a slow host: 90 seconds to 5 minutes. */
internal fun renderLimitSeconds(videoSeconds: Double): Long = (videoSeconds * 3).toLong().coerceIn(90, 300)

private fun mediaProcess(directory: Path, logFile: String, timeoutSeconds: Long, vararg command: String) {
    val process = ProcessBuilder(*command)
        .directory(directory.toFile())
        .redirectErrorStream(true)
        .redirectOutput(directory.resolve(logFile).toFile())
        .start()
    try {
        if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) throw IOException("${command[0]} timed out")
        if (process.exitValue() != 0) {
            val detail = Files.readString(directory.resolve(logFile)).trim().takeLast(512)
            throw IOException("${command[0]} exited ${process.exitValue()}: $detail")
        }
    } finally {
        if (process.isAlive) {
            process.destroyForcibly()
            process.waitFor(2, TimeUnit.SECONDS)
        }
    }
}

private fun tapSubtitles(width: Int, height: Int, taps: List<VideoTap>, videoTimeUs: (Long) -> Long): String = buildString {
    appendLine("[Script Info]")
    appendLine("ScriptType: v4.00+")
    appendLine("PlayResX: $width")
    appendLine("PlayResY: $height")
    appendLine("ScaledBorderAndShadow: yes")
    appendLine("[V4+ Styles]")
    appendLine("Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding")
    appendLine("Style: Tap,sans-serif,20,&HFF000000,&HFF000000,&H00FCD34F,&HFF000000,0,0,0,0,100,100,0,0,1,0,0,5,0,0,0,1")
    appendLine("[Events]")
    appendLine("Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text")
    val radius = (minOf(width, height) * 0.023).roundToInt().coerceAtLeast(4)
    val handle = (radius * 0.5523).roundToInt()
    val diameter = 2 * radius
    val near = radius - handle
    val far = radius + handle
    val circle = "m $radius 0 b $far 0 $diameter $near $diameter $radius " +
        "$diameter $far $far $diameter $radius $diameter $near $diameter 0 $far 0 $radius " +
        "0 $near $near 0 $radius 0"
    for (tap in taps) {
        val ms = videoTimeUs(tap.monotonicNs).coerceAtLeast(0) / 1_000
        val x = (width * tap.xFraction).roundToInt()
        val y = (height * tap.yFraction).roundToInt()
        val border = (radius * 0.2).roundToInt().coerceAtLeast(1)
        appendLine(
            "Dialogue: 0,${assTime(ms)},${assTime(ms + PULSE_MS)},Tap,,0,0,0,," +
                "{\\an5\\pos($x,$y)\\bord$border\\t(0,$PULSE_MS,\\fscx155\\fscy155\\3a&HFF&)\\p1}$circle",
        )
    }
}

private fun assTime(ms: Long): String =
    String.format(Locale.ROOT, "%d:%02d:%02d.%02d", ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms / 10 % 100)

fun cleanTapOverlay(input: Path) {
    val dir = input.parent
    listOf("annotated." + input.fileName.toString().substringAfterLast('.'), "taps.ass", "ffmpeg.log", "ffprobe.log")
        .forEach { Files.deleteIfExists(dir.resolve(it)) }
}

private const val MIN_ANNOTATED_BYTES = 16L * 1024 * 1024

fun annotationByteLimit(input: Path): Long {
    val size = Files.size(input)
    return if (size <= MIN_ANNOTATED_BYTES) MIN_ANNOTATED_BYTES else size * 2
}
