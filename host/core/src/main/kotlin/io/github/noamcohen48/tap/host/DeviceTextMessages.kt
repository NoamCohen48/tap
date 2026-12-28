package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.TextMessage
import io.github.noamcohen48.tap.api.v1.TextMessageFolder

/** Text messages (SMS) in the device's message store. Nothing is sent or received. */
class DeviceTextMessages internal constructor(
    private val access: DeviceDataAccess,
) {
    /** Creates [message] and returns it as read back. */
    suspend fun create(message: TextMessage): TextMessage {
        val inbox = message.folder == TextMessageFolder.TEXT_MESSAGE_FOLDER_INBOX
        require(inbox || message.folder == TextMessageFolder.TEXT_MESSAGE_FOLDER_SENT) { "folder must be inbox or sent" }
        val address = required("address", message.address)
        val values = values(message, FIELDS)
        return access.create(STORE, TextMessage::getId) { content ->
            val marker = access.nextMarker()
            val insert =
                content.insertion(
                    "a message",
                    STORE.uri,
                    values +
                    mapOf(
                        "type" to FOLDERS.getValue(message.folder),
                        "address" to address,
                        "date" to access.timeOrNow(message.timeMs),
                        "read" to (message.read || !inbox),
                        // Told about already: the messages app must not announce it as a new one.
                        "seen" to true,
                        STORE.marker to marker,
                    ),
                )
            read(content.run(listOf(insert, content.reading("a message", STORE.uri, COLUMNS, "${STORE.marker} = '$marker'"))).single()).singleOrNull()
                ?: throw DeviceDataException(access.serial, "Android did not keep the message added on ${access.serial}")
        }
    }

    /** The last messages stored on the device, by anyone, the last one first. */
    suspend fun list(): List<TextMessage> =
        access.read(STORE) { content ->
            val last = content.last(DeviceData.MAX_LISTED, STORE.label, STORE.uri) ?: return@read emptyList()
            read(content.query(STORE.label, STORE.uri, COLUMNS, last))
        }

    /**
     * Changes the [fields] of the message with [changes]' id to its values, and returns it as read
     * back. Its folder and the other side stay: Android would leave it in the wrong conversation.
     */
    suspend fun update(
        changes: TextMessage,
        fields: Collection<String>,
    ): TextMessage {
        val names = updatedFields(fields, FIELDS)
        val values = values(changes, names)
        return access.update(STORE, "text message", changes.id) { content, own ->
            val written = if ("time_ms" in names) values + ("date" to access.timeOrNow(changes.timeMs)) else values
            val kept = content.run(listOf(content.change("a message", STORE.uri, written, own), content.reading("a message", STORE.uri, COLUMNS, own))).single()
            if (kept.singleOrNull()?.has(written) != true) throw access.notUpdated("text message", changes.id, gone = kept.isEmpty())
            read(kept).single()
        }
    }

    suspend fun delete(id: Long) = access.delete(STORE, "text message", id)

    /** The columns of [fields], without the time, which can be the device's. */
    private fun values(
        message: TextMessage,
        fields: Set<String>,
    ): Map<String, Any?> =
        buildMap {
            if ("body" in fields) put("body", required("body", message.body, DeviceData.MAX_LONG_TEXT))
            if ("time_ms" in fields) require(message.timeMs >= 0) { "time_ms must not be negative" }
            if ("read" in fields) put("read", message.read)
        }

    private fun read(rows: List<ContentCommands.Row>): List<TextMessage> =
        rows.map { row ->
            TextMessage
                .newBuilder()
                .setId(row.id)
                .setThreadId(row.long("thread_id") ?: 0)
                .setAddress(row["address"].orEmpty())
                .setBody(row["body"].orEmpty())
                .setFolder(FOLDERS.entries.firstOrNull { it.value.toLong() == row.long("type") }?.key ?: TextMessageFolder.TEXT_MESSAGE_FOLDER_UNSPECIFIED)
                .setTimeMs(row.long("date") ?: 0)
                .setRead(row.flag("read"))
                .setAddedByTap(access.isOwn(row[STORE.marker]))
                .build()
        }

    private companion object {
        val FIELDS = setOf("body", "time_ms", "read")
        val STORE = DeviceDataStore.MESSAGES
        val COLUMNS = listOf("thread_id", "type", "date", "read", STORE.marker, "address", "body")

        /** `Telephony.TextBasedSmsColumns.TYPE`. */
        val FOLDERS =
            mapOf(
                TextMessageFolder.TEXT_MESSAGE_FOLDER_INBOX to 1,
                TextMessageFolder.TEXT_MESSAGE_FOLDER_SENT to 2,
                TextMessageFolder.TEXT_MESSAGE_FOLDER_DRAFT to 3,
                TextMessageFolder.TEXT_MESSAGE_FOLDER_OUTBOX to 4,
                TextMessageFolder.TEXT_MESSAGE_FOLDER_FAILED to 5,
                TextMessageFolder.TEXT_MESSAGE_FOLDER_QUEUED to 6,
            )
    }
}
