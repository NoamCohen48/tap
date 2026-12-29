package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.CalendarEvent
import java.time.DateTimeException
import java.time.ZoneId

/**
 * Events in calendars of Tap's own: one per name and session, on the device only. Removing the
 * calendar at the end takes every event with it, also one an app put there.
 */
class DeviceCalendar internal constructor(
    private val access: DeviceDataAccess,
) {
    /** The calendars this session made, by Android user and name. */
    private val calendars = mutableMapOf<Pair<Int, String>, Long>()

    /** Creates [event] in Tap's calendar of its name and returns it as read back. */
    suspend fun create(event: CalendarEvent): CalendarEvent {
        val name = storable("calendar", event.calendar.ifBlank { CALENDAR_ACCOUNT })
        val values = values(event)
        return access.create(STORE, CalendarEvent::getId) { content ->
            val zone = zone(event)
            val calendar = calendar(content, name)
            val marker = access.nextMarker()
            val own = "$MARKER = '$marker'"
            try {
                val insert = content.insertion("an event", EVENTS_AS_OWNER, values + mapOf("calendar_id" to calendar, "eventTimezone" to zone, MARKER to marker))
                val row =
                    content.run(listOf(insert, content.reading("an event", EVENTS, COLUMNS, own))).single().singleOrNull()
                        ?: throw DeviceDataException(access.serial, "Android did not keep the event added on ${access.serial}")
                val reminders = event.reminderMinutesList.sorted()
                if (reminders.isNotEmpty()) {
                    val inserts = reminders.map { reminder(content, row.id, it) }
                    val kept = reminders(content.run(inserts + readingReminders(content, "event_id = ${row.id}")).single())
                    if (kept[row.id] != reminders) {
                        throw DeviceDataException(access.serial, "The event added on ${access.serial} did not read back")
                    }
                }
                event(row, reminders)
            } catch (failed: DeviceDataException) {
                calendars -= content.user to name // Another app may have removed it.
                runCatching { content.run(listOf(content.deletion("an event", EVENTS_AS_OWNER, own))) }.exceptionOrNull()?.let(failed::addSuppressed)
                throw failed
            }
        }
    }

    /** The last events added to the device, by anyone, the last one first. */
    suspend fun list(): List<CalendarEvent> =
        access.read(STORE) { content ->
            val last = content.last(DeviceData.MAX_LISTED, STORE.label, EVENTS, "deleted = 0") ?: return@read emptyList()
            val sameEvents = last.substringAfterLast(" AND ").replace("_id", "event_id")
            val (events, reminderRows) = content.run(listOf(content.reading(STORE.label, EVENTS, COLUMNS, last), readingReminders(content, sameEvents)))
            val reminders = reminders(reminderRows)
            events.map { event(it, reminders[it.id].orEmpty()) }
        }

    /**
     * Changes the [fields] of the event with [changes]' id to its values, and returns it as read
     * back. It stays in its calendar. See [moved] for the times that are not named.
     */
    suspend fun update(
        changes: CalendarEvent,
        fields: Collection<String>,
    ): CalendarEvent {
        val names = updatedFields(fields, FIELDS.keys)
        val id = changes.id
        return access.update(STORE, "calendar event", id, MARKER) { content, own ->
            val (rows, reminderRows) = content.run(listOf(content.reading("an event", EVENTS, COLUMNS, own), readingReminders(content, "event_id = $id")))
            val row = rows.singleOrNull() ?: throw access.notUpdated("calendar event", id, gone = true)
            val event = moved(event(row, reminders(reminderRows)[id].orEmpty()), changes, names)
            val columns = names.flatMap { FIELDS.getValue(it) }.toSet()
            val values = (values(event) + ("eventTimezone" to zone(event))).filterKeys(columns::contains)
            // Android tells a repeating event by which of its columns are NULL.
            if (access.apiLevel() < ContentCommands.NULL_BINDINGS_API && "rrule" in columns && row["rrule"].isNullOrEmpty() != event.recurrenceRule.isEmpty()) {
                throw DeviceDataException(access.serial, "Before Android 10 an update cannot make an event repeat, or stop it: create another one")
            }
            val commands =
                buildList {
                    if (values.isNotEmpty()) add(content.change("an event", EVENTS_AS_OWNER, values, own))
                    if ("reminder_minutes" in names) {
                        add(content.deletion("a reminder", REMINDERS_AS_OWNER, "event_id = $id"))
                        event.reminderMinutesList.forEach { add(reminder(content, id, it)) }
                    }
                }
            val read = listOf(content.reading("an event", EVENTS, COLUMNS, own), readingReminders(content, "event_id = $id"))
            val (after, remindersAfter) = content.run(commands + read)
            val kept = after.singleOrNull() ?: throw access.notUpdated("calendar event", id, gone = true)
            val minutes = reminders(remindersAfter)[id].orEmpty()
            if (!kept.has(values) || ("reminder_minutes" in names && minutes != event.reminderMinutesList.sorted())) {
                throw access.notUpdated("calendar event", id, gone = false)
            }
            event(kept, minutes)
        }
    }

    suspend fun delete(id: Long) = access.delete(STORE, "calendar event", id, EVENTS, EVENTS_AS_OWNER, MARKER)

    private suspend fun reminder(
        content: ContentCommands,
        event: Long,
        minutes: Int,
    ) = content.insertion("a reminder", REMINDERS_AS_OWNER, mapOf("event_id" to event, "minutes" to minutes, "method" to METHOD_ALERT))

    private suspend fun zone(event: CalendarEvent): String = if (event.allDay) "UTC" else event.timeZone.ifEmpty { deviceTimeZone() }

    /** The id of this session's calendar [name], made when there is none. */
    private suspend fun calendar(
        content: ContentCommands,
        name: String,
    ): Long {
        val key = content.user to name
        calendars[key]?.let { return it }
        val marker = access.nextMarker()
        val insert =
            content.insertion(
                "a calendar",
                STORE.removeUri,
                mapOf(
                    "account_name" to CALENDAR_ACCOUNT,
                    "account_type" to "LOCAL",
                    "ownerAccount" to CALENDAR_ACCOUNT,
                    "name" to name,
                    CALENDAR_NAME to name,
                    "calendar_color" to COLOR,
                    "calendar_access_level" to ACCESS_OWNER,
                    "visible" to true,
                    "sync_events" to true,
                    STORE.marker to marker,
                ),
            )
        val id =
            content
                .run(listOf(insert, content.reading("a calendar", STORE.uri, emptyList(), "${STORE.marker} = '$marker'")))
                .single()
                .singleOrNull()
                ?.id
                ?: throw DeviceDataException(access.serial, "Android did not keep the calendar added on ${access.serial}")
        calendars[key] = id
        return id
    }

    private fun readingReminders(
        content: ContentCommands,
        where: String,
    ) = content.reading(STORE.label, REMINDERS, listOf("event_id", "minutes"), where)

    /** The minutes of [rows] by event, in ascending order. -1 is the calendar's own default, whatever that is, and left out. */
    private fun reminders(rows: List<ContentCommands.Row>): Map<Long?, List<Int>> =
        rows
            .groupBy({ it.long("event_id") }, { it.long("minutes")?.toInt() ?: -1 })
            .mapValues { (_, minutes) -> minutes.filter { it >= 0 }.sorted() }

    private fun event(
        row: ContentCommands.Row,
        reminders: List<Int>,
    ): CalendarEvent {
        val start = row.long("dtstart") ?: 0
        return CalendarEvent
            .newBuilder()
            .setId(row.id)
            .setCalendar(row[CALENDAR_NAME].orEmpty())
            .setTitle(row["title"].orEmpty())
            .setStartMs(start)
            .setEndMs(row.long("dtend") ?: (start + durationMs(row["duration"].orEmpty())))
            .setAllDay(row.flag("allDay"))
            .setTimeZone(row["eventTimezone"].orEmpty())
            .setLocation(row["eventLocation"].orEmpty())
            .setDescription(row["description"].orEmpty())
            .setRecurrenceRule(row["rrule"].orEmpty())
            .addAllReminderMinutes(reminders)
            .setAddedByTap(access.isOwn(row[MARKER]))
            .build()
    }

    private suspend fun deviceTimeZone(): String =
        access.adb.androidRead(access.serial, "getprop", "persist.sys.timezone").ifEmpty { "GMT" }

    companion object {
        private val STORE = DeviceDataStore.CALENDARS
        private const val EVENTS = "content://com.android.calendar/events"
        private const val EVENTS_AS_OWNER = "$EVENTS?$CALENDAR_AS_OWNER"
        private const val REMINDERS = "content://com.android.calendar/reminders"
        private const val REMINDERS_AS_OWNER = "$REMINDERS?$CALENDAR_AS_OWNER"
        private const val CALENDAR_NAME = "calendar_displayName"

        /** Free for a calendar's owner, and only the owner may write it. */
        private const val MARKER = "sync_data1"
        private const val METHOD_ALERT = 1
        private const val ACCESS_OWNER = 700
        private const val COLOR = 0xFF1E88E5.toInt()
        private const val HOUR_MS = 3_600_000L
        private const val DAY_MS = 86_400_000L
        private const val MAX_REMINDER_MINUTES = 40_320
        private val COLUMNS =
            listOf("dtstart", "dtend", "duration", "allDay", "eventTimezone", "rrule", MARKER, CALENDAR_NAME, "title", "eventLocation", "description")
        private val TIMES = listOf("dtstart", "dtend", "duration", "allDay", "eventTimezone", "rrule")

        /** The columns that hold each field an update can name. When an event is takes all of [TIMES] together. */
        private val FIELDS =
            mapOf(
                "title" to listOf("title"),
                "start_ms" to TIMES,
                "end_ms" to TIMES,
                "all_day" to TIMES,
                "time_zone" to TIMES,
                "location" to listOf("eventLocation"),
                "description" to listOf("description"),
                "recurrence_rule" to TIMES,
                "reminder_minutes" to emptyList(),
            )
        private val RULE = Regex("FREQ=(DAILY|WEEKLY|MONTHLY|YEARLY)(;[A-Z]+=[A-Za-z0-9,+-]+)*")
        private val DURATION = Regex("P(?:(\\d+)W)?(?:(\\d+)D)?T?(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+)S)?")

        /** An RFC 5545 duration, or Android's own `P3600S`; 0 when it is neither. */
        internal fun durationMs(text: String): Long {
            val parts = DURATION.matchEntire(text)?.groupValues?.drop(1)?.map { it.toLongOrNull() ?: 0 } ?: return 0
            val (weeks, days, hours, minutes, seconds) = parts
            return ((((weeks * 7 + days) * 24 + hours) * 60 + minutes) * 60 + seconds) * 1000
        }

        /**
         * [event] with the [names] of [changes]. A new start without an end keeps the length, or takes
         * the usual one when the event becomes an all-day one or stops being one; its zone is then the
         * device's unless named.
         */
        private fun moved(
            event: CalendarEvent,
            changes: CalendarEvent,
            names: Set<String>,
        ): CalendarEvent {
            val switched = "all_day" in names && changes.allDay != event.allDay
            require(!switched || "start_ms" in names) { "a changed all_day needs start_ms" }
            val length =
                when {
                    !switched -> event.endMs - event.startMs
                    changes.allDay -> DAY_MS
                    else -> HOUR_MS
                }
            return event
                .toBuilder()
                .apply {
                    if ("title" in names) title = changes.title
                    if ("start_ms" in names) setStartMs(changes.startMs).setEndMs(changes.startMs + length)
                    if ("end_ms" in names) endMs = changes.endMs
                    if (switched) setAllDay(changes.allDay).clearTimeZone()
                    if ("time_zone" in names) timeZone = changes.timeZone
                    if ("location" in names) location = changes.location
                    if ("description" in names) description = changes.description
                    if ("recurrence_rule" in names) recurrenceRule = changes.recurrenceRule
                    if ("reminder_minutes" in names) clearReminderMinutes().addAllReminderMinutes(changes.reminderMinutesList)
                }.build()
        }

        /** The columns [event] sets itself; an [IllegalArgumentException] for one that cannot be stored. */
        private fun values(event: CalendarEvent): Map<String, Any?> {
            val length = event.endMs - event.startMs
            if (event.allDay) {
                require(event.startMs % DAY_MS == 0L && event.endMs % DAY_MS == 0L) { "an all-day event starts and ends at midnight UTC" }
                require(length > 0) { "an all-day event ends at least a day after it starts" }
            } else {
                require(length >= 0) { "an event cannot end before it starts" }
                if (event.timeZone.isNotEmpty()) {
                    try {
                        ZoneId.of(event.timeZone)
                    } catch (_: DateTimeException) {
                        throw IllegalArgumentException("time_zone is not an IANA time zone")
                    }
                }
            }
            require(event.reminderMinutesCount <= DeviceData.MAX_REMINDERS) { "an event takes at most ${DeviceData.MAX_REMINDERS} reminders" }
            require(event.reminderMinutesList.all { it in 0..MAX_REMINDER_MINUTES }) { "a reminder is 0 to $MAX_REMINDER_MINUTES minutes before the start" }
            require(event.reminderMinutesList.distinct().size == event.reminderMinutesCount) { "two reminders have the same time" }
            val rule = storable("recurrence_rule", event.recurrenceRule)
            require(rule.isEmpty() || RULE.matches(rule)) { "recurrence_rule must be like FREQ=WEEKLY;COUNT=3" }
            // Android wants a duration for a repeating event and an end for any other.
            val duration = if (event.allDay) "P${length / DAY_MS}D" else "P${length / 1000}S"
            return mapOf(
                "title" to required("title", event.title),
                "eventLocation" to storable("location", event.location).ifEmpty { null },
                "description" to storable("description", event.description, DeviceData.MAX_LONG_TEXT).ifEmpty { null },
                "dtstart" to event.startMs,
                "dtend" to event.endMs.takeIf { rule.isEmpty() },
                "duration" to duration.takeIf { rule.isNotEmpty() },
                "rrule" to rule.ifEmpty { null },
                "allDay" to event.allDay,
            )
        }
    }
}
