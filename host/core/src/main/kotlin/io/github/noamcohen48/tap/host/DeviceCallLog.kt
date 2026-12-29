package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.PhoneCall
import io.github.noamcohen48.tap.api.v1.PhoneCallType

/** Entries of the call log. No call is made. */
class DeviceCallLog internal constructor(
    private val access: DeviceDataAccess,
) {
    /** Creates [call] and returns it as read back. */
    suspend fun create(call: PhoneCall): PhoneCall {
        val values = values(call, FIELDS)
        return access.create(STORE, PhoneCall::getId) { content ->
            val marker = access.nextMarker()
            val more =
                mapOf(
                    "date" to access.timeOrNow(call.timeMs),
                    "presentation" to PRESENTATION_ALLOWED,
                    // Or Android copies it to the device's other users, where nothing would remove it.
                    "add_for_all_users" to false,
                    STORE.marker to marker,
                )
            val insert = content.insertion("a call", STORE.uri, values + more)
            read(content.run(listOf(insert, content.reading("a call", STORE.uri, COLUMNS, "${STORE.marker} = '$marker'"))).single()).singleOrNull()
                ?: throw DeviceDataException(access.serial, "Android did not keep the call added on ${access.serial}")
        }
    }

    /** Changes the [fields] of the call with [changes]' id to its values, and returns it as read back. */
    suspend fun update(
        changes: PhoneCall,
        fields: Collection<String>,
    ): PhoneCall {
        val names = updatedFields(fields, FIELDS)
        val values = values(changes, names)
        return access.update(STORE, "call", changes.id) { content, own ->
            val written = if ("time_ms" in names) values + ("date" to access.timeOrNow(changes.timeMs)) else values
            val kept = content.run(listOf(content.change("a call", STORE.uri, written, own), content.reading("a call", STORE.uri, COLUMNS, own))).single()
            if (kept.singleOrNull()?.has(written) != true) throw access.notUpdated("call", changes.id, gone = kept.isEmpty())
            read(kept).single()
        }
    }

    /** The last calls added to the log, by anyone, the last one first. */
    suspend fun list(): List<PhoneCall> =
        access.read(STORE) { content ->
            val last = content.last(DeviceData.MAX_LISTED, STORE.label, STORE.uri) ?: return@read emptyList()
            read(content.query(STORE.label, STORE.uri, COLUMNS, last))
        }

    suspend fun delete(id: Long) = access.delete(STORE, "call", id)

    private fun read(rows: List<ContentCommands.Row>): List<PhoneCall> =
        rows.map { row ->
            PhoneCall
                .newBuilder()
                .setId(row.id)
                .setNumber(row["number"].orEmpty())
                .setType(TYPES.entries.firstOrNull { it.value.toLong() == row.long("type") }?.key ?: PhoneCallType.PHONE_CALL_TYPE_UNSPECIFIED)
                .setTimeMs(row.long("date") ?: 0)
                .setDurationS(row.long("duration") ?: 0)
                .setName(row["name"].orEmpty())
                .setAddedByTap(access.isOwn(row[STORE.marker]))
                .build()
        }

    /** The columns of [fields], without the time, which can be the device's. */
    private fun values(
        call: PhoneCall,
        fields: Set<String>,
    ): Map<String, Any?> =
        buildMap {
            if ("number" in fields) put("number", required("number", call.number))
            if ("type" in fields) {
                put("type", requireNotNull(TYPES[call.type]?.takeIf { it != VOICEMAIL }) { "type must be incoming, outgoing, missed, rejected or blocked" })
                // As Android writes them: only a missed call waits to be seen.
                val missed = call.type == PhoneCallType.PHONE_CALL_TYPE_MISSED
                put("new", missed)
                put("is_read", !missed)
            }
            if ("time_ms" in fields) require(call.timeMs >= 0) { "time_ms must not be negative" }
            if ("duration_s" in fields) {
                require(call.durationS >= 0) { "duration_s must not be negative" }
                put("duration", call.durationS)
            }
            if ("name" in fields) put("name", storable("name", call.name).ifEmpty { null })
        }

    private companion object {
        val FIELDS = setOf("number", "type", "time_ms", "duration_s", "name")
        val STORE = DeviceDataStore.CALLS
        val COLUMNS = listOf("type", "date", "duration", STORE.marker, "number", "name")
        const val PRESENTATION_ALLOWED = 1
        const val VOICEMAIL = 4

        /** `CallLog.Calls.TYPE`. */
        val TYPES =
            mapOf(
                PhoneCallType.PHONE_CALL_TYPE_INCOMING to 1,
                PhoneCallType.PHONE_CALL_TYPE_OUTGOING to 2,
                PhoneCallType.PHONE_CALL_TYPE_MISSED to 3,
                PhoneCallType.PHONE_CALL_TYPE_VOICEMAIL to VOICEMAIL,
                PhoneCallType.PHONE_CALL_TYPE_REJECTED to 5,
                PhoneCallType.PHONE_CALL_TYPE_BLOCKED to 6,
            )
    }
}
