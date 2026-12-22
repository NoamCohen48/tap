package io.github.noamcohen48.tap.junit5

import io.github.noamcohen48.tap.sdk.Device
import io.github.noamcohen48.tap.sdk.EvidenceInfo
import io.github.noamcohen48.tap.sdk.EvidenceMoment
import io.github.noamcohen48.tap.sdk.EvidencePolicy
import io.github.noamcohen48.tap.sdk.HistoryEntry
import io.github.noamcohen48.tap.sdk.HistoryPayload
import io.github.noamcohen48.tap.sdk.HistoryQuery
import io.github.noamcohen48.tap.sdk.HistorySelection
import io.github.noamcohen48.tap.sdk.ServerException
import io.github.noamcohen48.tap.sdk.TapClient
import io.github.noamcohen48.tap.sdk.TapException
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * `visual-report.zip` of one test: its steps from the server's history and the screens kept around
 * them ([EvidencePolicy.beforeInput], [EvidencePolicy.afterWait]). The Python client writes the same format.
 */
internal class VisualReport(
    /** Steps in one report: the newest, which lead to the outcome. */
    private val limit: Int = 100,
) {
    private lateinit var client: TapClient
    private var source: String? = null
    private var after = 0uL

    /** Serial → the device's policy before [start]. */
    private val policies = mutableMapOf<String, EvidencePolicy>()
    private val pictures = linkedMapOf<String, ByteArray>()
    private var timeline: JsonObject? = null

    /** From here on the server keeps the screen around every input and after every wait of [devices]. */
    suspend fun start(devices: Collection<Device>) {
        val connection = devices.first().ownerConnection
        client = connection.client
        val history = client.history.sources(HistorySelection(connectionIds = listOf(connection.id))).single { it.attachedDeviceId == null }
        after = history.lastSequence
        source = history.id
        devices.forEach { device ->
            val policy = device.evidencePolicy ?: EvidencePolicy()
            policies[device.serial] = policy
            device.setEvidencePolicy(policy.copy(beforeInput = true, afterWait = true))
        }
    }

    /**
     * Ends the recording and reads what it kept. The devices must still be attached; one that
     * died has its steps in the report too, and its error is thrown at the end.
     */
    suspend fun collect(devices: Collection<Device>) {
        val source = source ?: return
        var failure: TapException? = null
        devices.filter { it.serial in policies }.forEach { device ->
            val policy = device.evidencePolicy ?: EvidencePolicy()
            try {
                // Switching it off keeps the last screen and lets the history catch up.
                device.setEvidencePolicy(policy.copy(beforeInput = false, afterWait = false))
                val old = policies.getValue(device.serial)
                if (old.beforeInput == true || old.afterWait == true) {
                    device.setEvidencePolicy(policy.copy(beforeInput = old.beforeInput, afterWait = old.afterWait))
                }
            } catch (error: TapException) {
                failure = failure ?: error
            }
        }
        val entries = entries(source).map { it.payload }
        val evidence = entries.filterIsInstance<HistoryPayload.Evidence>().map { it.value }
        val screens = evidence.filter { it.callSeq != null }.groupBy { it.callSeq }
        val steps =
            entries.filterIsInstance<HistoryPayload.Call>().map { it to Json.parseToJsonElement(it.json).jsonObject }.filter { (call, json) ->
                json.long("seq") in screens || !call.ok || call.operation.orEmpty().startsWith("wait")
            }
        val shown = steps.takeLast(limit).mapIndexed { index, (call, json) -> step(index + 1, call, json, screens[json.long("seq")].orEmpty()) }
        val closing = evidence.filter { it.callSeq == null && it.moment == EvidenceMoment.CLOSING }.map { frame(it) }
        timeline =
            buildJsonObject {
                put("step_limit", limit)
                put("omitted_steps", steps.size - shown.size)
                put("steps", JsonArray(shown))
                put("closing", JsonArray(closing))
            }
        failure?.let { throw it }
    }

    /** The ZIP; null when there is nothing to show. */
    fun archive(
        identity: String,
        outcome: String,
    ): ByteArray? {
        val recorded = timeline?.takeIf { it.array("steps").isNotEmpty() || it.array("closing").isNotEmpty() } ?: return null
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            pictures.forEach { (path, jpeg) -> zip.store(path, jpeg) }
            val document =
                buildJsonObject {
                    put("schema", "tap-visual/2")
                    put("identity", identity)
                    put("outcome", outcome)
                    recorded.forEach { (name, value) -> put(name, value) }
                }
            zip.store("timeline.json", "$document\n".encodeToByteArray())
        }
        timeline = null
        pictures.clear()
        return bytes.toByteArray()
    }

    /** What this test added to the connection's history, oldest first. */
    private suspend fun entries(source: String): List<HistoryEntry> =
        client.history
            .pages(HistoryQuery(HistorySelection(sourceIds = listOf(source), serials = policies.keys.toList()), newestFirst = true))
            .transformWhile { page ->
                val fresh = page.entries.filter { it.sequence > after }
                emit(fresh)
                fresh.size == page.entries.size
            }.toList()
            .flatten()
            .sortedBy { it.sequence }

    private suspend fun step(
        index: Int,
        call: HistoryPayload.Call,
        json: JsonObject,
        screens: List<EvidenceInfo>,
    ): JsonObject {
        val frames = screens.map { frame(it) }
        return buildJsonObject {
            put("index", index)
            put("seq", json.long("seq"))
            put("serial", json["serial"] ?: JsonNull)
            put("at_epoch_ms", json.long("at_epoch_ms"))
            put("duration_ms", json.long("duration_ms"))
            put("step", json["step"] ?: JsonNull)
            put("operation", call.operation.orEmpty())
            put("call", json["command"] ?: json["app"] ?: json["device"] ?: JsonNull)
            put("ok", call.ok)
            put("error", (json["error"] as? JsonObject)?.get("code") ?: (json["failure"] as? JsonObject)?.get("reason") ?: JsonNull)
            put("frames", JsonArray(frames))
        }
    }

    private suspend fun frame(info: EvidenceInfo): JsonObject {
        val evidence =
            try {
                client.evidence(info.evidenceId)
            } catch (_: ServerException) {
                null // retention removed it since the page was read
            }
        val path = evidence?.image?.let { "frames/${info.imageSha256 ?: info.evidenceId}.jpg".also { path -> pictures[path] = it.bytes } }
        val screen = evidence?.screen
        val touch = info.target?.touch
        return buildJsonObject {
            put("serial", info.serial)
            put("moment", info.moment.name.lowercase())
            put("path", path)
            put("missing", (evidence ?: info).imagePart.reason?.name?.lowercase())
            put("display", if (screen == null) JsonNull else pair("width", screen.displayWidth, "height", screen.displayHeight))
            put(
                "targets",
                JsonArray(
                    info.target?.bounds.orEmpty().map {
                        buildJsonObject {
                            put("left", it.left)
                            put("top", it.top)
                            put("right", it.right)
                            put("bottom", it.bottom)
                        }
                    },
                ),
            )
            put("touch", if (touch == null) JsonNull else pair("x", touch.x, "y", touch.y))
        }
    }

    private fun pair(
        first: String,
        one: Int,
        second: String,
        two: Int,
    ) = buildJsonObject {
        put(first, one)
        put(second, two)
    }

    /** proto3 JSON writes 64-bit numbers as strings and leaves zeros out. */
    private fun JsonObject.long(name: String): Long = get(name)?.jsonPrimitive?.long ?: 0

    private fun JsonObject.array(name: String) = getValue(name) as JsonArray

    private fun ZipOutputStream.store(
        path: String,
        bytes: ByteArray,
    ) {
        putNextEntry(
            ZipEntry(path).apply {
                method = ZipEntry.STORED
                size = bytes.size.toLong()
                crc = CRC32().apply { update(bytes) }.value
            },
        )
        write(bytes)
        closeEntry()
    }
}
