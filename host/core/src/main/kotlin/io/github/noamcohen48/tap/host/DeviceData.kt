package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.DeviceDataKind
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger

/**
 * The phone's own data that apps read: contacts, calendar, call log and text messages.
 *
 * Every row a session adds carries its marker (see [DeviceDataStore]), and the marker is journaled
 * before the first row is written. So detach, or the next attach after a crash, removes all of
 * them and nothing else, without knowing which rows there were.
 */
class DeviceData internal constructor(
    session: DeviceSession,
) {
    private val access = DeviceDataAccess(session)
    val contacts = DeviceContacts(access)
    val calendar = DeviceCalendar(access)
    val calls = DeviceCallLog(access)
    val messages = DeviceTextMessages(access)

    /** Deletes the record [id] of [kind], which this session must have created. */
    suspend fun delete(
        kind: DeviceDataKind,
        id: Long,
    ) = when (kind) {
        DeviceDataKind.DEVICE_DATA_KIND_CONTACT -> contacts.delete(id)
        DeviceDataKind.DEVICE_DATA_KIND_CALENDAR_EVENT -> calendar.delete(id)
        DeviceDataKind.DEVICE_DATA_KIND_CALL -> calls.delete(id)
        DeviceDataKind.DEVICE_DATA_KIND_TEXT_MESSAGE -> messages.delete(id)
        else -> throw IllegalArgumentException("kind is required")
    }

    companion object {
        /** The most records a list has. */
        const val MAX_LISTED = 1000
        const val MAX_CONTACT_POINTS = 10
        const val MAX_REMINDERS = 5

        /** The most characters of a message's body, a note or a description, and of any other text. */
        const val MAX_LONG_TEXT = 10_000
        const val MAX_TEXT = 1_000
    }
}

/** What the four kinds share: the session's marker, and reads and changes under its guards. */
internal class DeviceDataAccess(
    private val session: DeviceSession,
) {
    val serial get() = session.serial
    val adb get() = session.adb

    private val token = ByteArray(6).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
    private val count = AtomicInteger()

    /** The rows this session added and has not removed: the store, the Android user and the id. */
    private val added = mutableSetOf<Triple<DeviceDataStore, Int, Long>>()

    /** One change at a time: adding looks up what it wrote, and a calendar is made once. */
    private val changes = Mutex()

    suspend fun apiLevel(): Int = session.apiLevel()

    fun nextMarker(): String = DeviceDataStore.prefix(token) + count.incrementAndGet()

    fun isOwn(marker: String?): Boolean = marker?.startsWith(DeviceDataStore.prefix(token)) == true

    suspend fun <T> read(
        store: DeviceDataStore,
        block: suspend (ContentCommands) -> T,
    ): T {
        session.requireApi(store.api, "Access to ${store.label}")
        return session.guardAdb { block(content(currentUser())) }
    }

    /** Runs [block] once the removal of everything it adds is journaled; [id] is the row it added. */
    suspend fun <T> create(
        store: DeviceDataStore,
        id: (T) -> Long,
        block: suspend (ContentCommands) -> T,
    ): T {
        session.requireApi(store.api, "Access to ${store.label}")
        return changes.withLock {
            val key = key(store)
            val sms = store == DeviceDataStore.MESSAGES
            // Restored newest first: the messages while the shell may still change them, then its mode.
            session.captureBeforeChange(listOfNotNull(SHELL_WRITE_SMS.takeIf { sms }, key.id), absent = setOf(key.id))
            session.guardAdb {
                if (sms) adb.state.write(serial, SHELL_WRITE_SMS, "allow")
                block(content(key.user)).also { added += Triple(store, key.user, id(it)) }
            }
        }
    }

    /**
     * Runs [block] on the row [id] when this session added it, as [marker] tells. The second argument
     * is the condition that finds the row, and nothing once another app removed it.
     */
    suspend fun <T> update(
        store: DeviceDataStore,
        what: String,
        id: Long,
        marker: String = store.marker,
        block: suspend (ContentCommands, String) -> T,
    ): T {
        session.requireApi(store.api, "Access to ${store.label}")
        return changes.withLock {
            val key = key(store)
            if (Triple(store, key.user, id) !in added) throw DeviceDataException(serial, "$serial has no $what $id that this attachment added")
            session.guardAdb { block(content(key.user), "_id = $id AND $marker LIKE '${DeviceDataStore.prefix(token)}%'") }
        }
    }

    /** Deletes the row [id] at [uri] when this session added it, as [marker] tells. */
    suspend fun delete(
        store: DeviceDataStore,
        what: String,
        id: Long,
        uri: String = store.uri,
        removeUri: String = store.removeUri,
        marker: String = store.marker,
    ) = update(store, what, id, marker) { content, own ->
        val left = content.run(listOf(content.deletion(what, removeUri, own), content.reading(what, uri, emptyList(), own))).single()
        if (left.isNotEmpty()) throw DeviceDataException(serial, "Android did not delete $what $id on $serial")
        added -= Triple(store, content.user, id)
    }

    /** The failure of an update whose row is not there, or not as written. */
    fun notUpdated(
        what: String,
        id: Long,
        gone: Boolean,
    ) = DeviceDataException(serial, if (gone) "$what $id is no longer on $serial" else "$what $id on $serial did not read back as updated")

    private suspend fun key(store: DeviceDataStore) = StateKey.DeviceData(store, session.guardAdb { currentUser() }, token)

    private suspend fun currentUser(): Int = adb.privateData.currentUser(serial)

    private fun content(user: Int) = ContentCommands(adb, serial, user, session::apiLevel)
}

/** The [fields] an update names, which must be some of [known]. */
internal fun updatedFields(
    fields: Collection<String>,
    known: Set<String>,
): Set<String> {
    require(fields.isNotEmpty()) { "an update needs something to change" }
    require(known.containsAll(fields)) { "only ${known.joinToString()} can be updated" }
    return fields.toSet()
}

/** [value] if it can be stored; an [IllegalArgumentException] names [field], never the value. */
internal fun storable(
    field: String,
    value: String,
    max: Int = DeviceData.MAX_TEXT,
): String {
    require(value.length <= max) { "$field must be at most $max characters" }
    require('\u0000' !in value) { "$field has a NUL character" }
    return value
}

internal fun required(
    field: String,
    value: String,
    max: Int = DeviceData.MAX_TEXT,
): String {
    require(value.isNotBlank()) { "$field is required" }
    return storable(field, value, max)
}

/** [ms] as Unix time, or the device's own time for 0. */
internal suspend fun DeviceDataAccess.timeOrNow(ms: Long): Long {
    if (ms != 0L) return ms
    return adb.androidRead(serial, "date", "+%s").toLongOrNull()?.times(1000)
        ?: throw DeviceDataException(serial, "$serial did not report its time")
}
