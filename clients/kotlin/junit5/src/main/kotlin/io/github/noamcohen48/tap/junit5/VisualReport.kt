package io.github.noamcohen48.tap.junit5

import io.github.noamcohen48.tap.sdk.VisualCheckpoints
import io.github.noamcohen48.tap.sdk.VisualStep
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Stores the driver JPEGs and their metadata together in one run artifact. */
internal class VisualReport {
    private val started = System.nanoTime()
    private var count = 0
    private val starts = mutableListOf<Long>()
    private val steps = mutableMapOf<Int, VisualStep>()

    val checkpoints = VisualCheckpoints(::reserve, ::record)

    @Synchronized
    fun reserve(): Int? {
        if (++count > MAX_STEPS) return null
        starts.add((System.nanoTime() - started) / 1_000)
        return count
    }

    @Synchronized
    fun record(step: VisualStep) {
        steps[step.index] = step
    }

    @Synchronized
    fun archive(identity: String, outcome: String): ByteArray? {
        if (count == 0) return null
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            val timeline = buildJsonObject {
                put("schema", "tap-visual/1")
                put("identity", identity)
                put("outcome", outcome)
                put("capture_limit", MAX_STEPS)
                put("omitted_steps", count - starts.size)
                put("steps", buildJsonArray {
                    starts.forEachIndexed { offset, startedUs ->
                        val index = offset + 1
                        val step = steps[index]
                        add(buildJsonObject {
                            put("index", index)
                            put("started_us", startedUs)
                            put("result_received", step != null)
                            if (step != null) {
                                put("operation", step.operation)
                                put("description", step.description.take(1024))
                                put("serial", step.serial)
                                put("generation", step.generation)
                                put("duration_ms", step.durationMs)
                                put("error", step.error?.name)
                                put("match_count", step.matchCount)
                                put("observed_text", step.observedText)
                                val frame = step.frame
                                if (frame == null) {
                                    put("frame", JsonNull)
                                } else {
                                    val path = "frames/$index.jpg"
                                    zip.store(path, frame.jpeg)
                                    put("frame", buildJsonObject {
                                        put("path", path)
                                        put("phase", if (step.tap) "before_action" else "after_check")
                                        put("screen_width", frame.screenWidth)
                                        put("screen_height", frame.screenHeight)
                                        put("targets", buildJsonArray {
                                            frame.targets.forEach {
                                                add(buildJsonObject {
                                                    put("left", it.left)
                                                    put("top", it.top)
                                                    put("right", it.right)
                                                    put("bottom", it.bottom)
                                                })
                                            }
                                        })
                                        val touch = frame.touch
                                        put("touch", if (touch == null) JsonNull else buildJsonObject {
                                            put("x", touch.x)
                                            put("y", touch.y)
                                        })
                                    })
                                }
                            }
                        })
                    }
                })
            }
            zip.store("timeline.json", (timeline.toString() + "\n").encodeToByteArray())
        }
        return bytes.toByteArray()
    }

    private fun ZipOutputStream.store(path: String, bytes: ByteArray) {
        val entry = ZipEntry(path).apply {
            method = ZipEntry.STORED
            size = bytes.size.toLong()
            crc = CRC32().apply { update(bytes) }.value
        }
        putNextEntry(entry)
        write(bytes)
        closeEntry()
    }

    private companion object {
        const val MAX_STEPS = 40
    }
}
