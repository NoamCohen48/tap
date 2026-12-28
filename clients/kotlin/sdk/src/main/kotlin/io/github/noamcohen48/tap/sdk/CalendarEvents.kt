package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.CreateCalendarEventRequest
import io.github.noamcohen48.tap.api.v1.DeviceDataKind
import io.github.noamcohen48.tap.api.v1.ListCalendarEventsRequest
import io.github.noamcohen48.tap.api.v1.UpdateCalendarEventRequest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import io.github.noamcohen48.tap.api.v1.CalendarEvent as CalendarEventProto

/** `device.data.calendarEvents`: the events of all calendars of the device. */
class CalendarEvents internal constructor(
    private val calls: DeviceDataCalls,
) {
    /**
     * Creates an event from [start] to [end], one hour by default, in a calendar that Tap makes, named
     * [calendar], and returns it as Android kept it. [timeZone] is the event's own, the device's by
     * default. [recurrenceRule] is as in RFC 5545, such as `FREQ=WEEKLY;COUNT=3`. A reminder, in
     * minutes before the start, shows a real notification when it is due.
     */
    suspend fun create(
        title: String,
        start: Instant,
        end: Instant = start.plusSeconds(3600),
        calendar: String = "Tap",
        location: String = "",
        description: String = "",
        timeZone: ZoneId? = null,
        recurrenceRule: String = "",
        reminderMinutes: List<Int> = emptyList(),
    ): CalendarEvent =
        create(message(title, start, end, location, description, recurrenceRule, reminderMinutes).setCalendar(calendar).setTimeZone(timeZone?.id.orEmpty()))

    /** Creates an all-day event from [start] until [end], the day after the last one. The rest is as for one with times. */
    suspend fun create(
        title: String,
        start: LocalDate,
        end: LocalDate = start.plusDays(1),
        calendar: String = "Tap",
        location: String = "",
        description: String = "",
        recurrenceRule: String = "",
        reminderMinutes: List<Int> = emptyList(),
    ): CalendarEvent =
        create(message(title, midnight(start), midnight(end), location, description, recurrenceRule, reminderMinutes).setCalendar(calendar).setAllDay(true))

    /** The events of all calendars on the device. */
    suspend fun list(): List<CalendarEvent> {
        val request = ListCalendarEventsRequest.newBuilder().setClientConnectionId(calls.connection).setAttachedDeviceId(calls.attachment)
        return calls.call("list_calendar_events") { listCalendarEvents(request.build()) }.eventsList.map { it.toModel() }
    }

    /**
     * Changes [event], which this attachment created, and returns it as Android kept it. What is not given stays as it is on the device now;
     * an empty value clears it. It stays in its calendar.
     *
     * A new [start] without [end] moves the event and keeps its length. An all-day event becomes one
     * with times, lasting an hour without [end], in the device's zone without [timeZone].
     */
    suspend fun update(
        event: CalendarEvent,
        title: String? = null,
        start: Instant? = null,
        end: Instant? = null,
        location: String? = null,
        description: String? = null,
        timeZone: ZoneId? = null,
        recurrenceRule: String? = null,
        reminderMinutes: List<Int>? = null,
    ): CalendarEvent {
        val times = start ?: end
        val changes = message(title, start, end, location, description, recurrenceRule, reminderMinutes).setTimeZone(timeZone?.id.orEmpty())
        return update(event, changes, given("all_day" to times, "time_zone" to timeZone) + fields(title, start, end, location, description, recurrenceRule, reminderMinutes))
    }

    /**
     * Changes [event] to an all-day one from [start], or moves one to there. Without [end], the day
     * after the last one, it keeps its length, or lasts one day if it had times. The rest is as for
     * one with times.
     */
    suspend fun update(
        event: CalendarEvent,
        start: LocalDate,
        end: LocalDate? = null,
        title: String? = null,
        location: String? = null,
        description: String? = null,
        recurrenceRule: String? = null,
        reminderMinutes: List<Int>? = null,
    ): CalendarEvent {
        val changes = message(title, midnight(start), end?.let(::midnight), location, description, recurrenceRule, reminderMinutes).setAllDay(true)
        return update(event, changes, listOf("all_day") + fields(title, start, end, location, description, recurrenceRule, reminderMinutes))
    }

    /** Deletes [event], which this attachment must have created, before detach does. */
    suspend fun delete(event: CalendarEvent) = calls.delete(DeviceDataKind.DEVICE_DATA_KIND_CALENDAR_EVENT, event.id)

    private suspend fun create(event: CalendarEventProto.Builder): CalendarEvent {
        val request = CreateCalendarEventRequest.newBuilder().setClientConnectionId(calls.connection).setAttachedDeviceId(calls.attachment).setEvent(event)
        return calls.call("create_calendar_event") { createCalendarEvent(request.build()) }.event.toModel()
    }

    private suspend fun update(
        event: CalendarEvent,
        changes: CalendarEventProto.Builder,
        fields: List<String>,
    ): CalendarEvent {
        val request =
            UpdateCalendarEventRequest
                .newBuilder()
                .setClientConnectionId(calls.connection)
                .setAttachedDeviceId(calls.attachment)
                .setEvent(changes.setId(event.id))
                .addAllFields(fields)
        return calls.call("update_calendar_event") { updateCalendarEvent(request.build()) }.event.toModel()
    }

    private fun midnight(day: LocalDate): Instant = day.atStartOfDay(ZoneOffset.UTC).toInstant()

    private fun fields(
        title: String?,
        start: Any?,
        end: Any?,
        location: String?,
        description: String?,
        recurrenceRule: String?,
        reminderMinutes: List<Int>?,
    ) = given(
        "title" to title,
        "start_ms" to start,
        "end_ms" to end,
        "location" to location,
        "description" to description,
        "recurrence_rule" to recurrenceRule,
        "reminder_minutes" to reminderMinutes,
    )

    private fun message(
        title: String?,
        start: Instant?,
        end: Instant?,
        location: String?,
        description: String?,
        recurrenceRule: String?,
        reminderMinutes: List<Int>?,
    ): CalendarEventProto.Builder =
        CalendarEventProto
            .newBuilder()
            .setTitle(title.orEmpty())
            .setStartMs(start?.toEpochMilli() ?: 0)
            .setEndMs(end?.toEpochMilli() ?: 0)
            .setLocation(location.orEmpty())
            .setDescription(description.orEmpty())
            .setRecurrenceRule(recurrenceRule.orEmpty())
            .addAllReminderMinutes(reminderMinutes.orEmpty())
}
