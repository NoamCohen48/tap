package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.DeviceDataKind
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import io.github.noamcohen48.tap.api.v1.CalendarEvent as CalendarEventProto
import io.github.noamcohen48.tap.api.v1.Contact as ContactProto

class DeviceDataTest : TapClientFixture() {
    private suspend fun withData(block: suspend (DeviceData) -> Unit) {
        val connection = client().connect("device-data")
        try {
            tapScope {
                val device = connection.attachDevice("emulator-5554")
                try {
                    block(device.data)
                } finally {
                    device.detach()
                }
            }
        } finally {
            connection.close()
        }
    }

    @Test
    fun `a contact keeps its details and is deleted by its id`() =
        runBlocking<Unit> {
            withData { data ->
                val phones = listOf(ContactPhone("+15550100"), ContactPhone("+15550101", ContactPointType.WORK))
                val added = data.contacts.create("Ann", phones, listOf(ContactEmail("ann@example.com")), organization = "Example", starred = true)
                assertEquals(
                    Contact(7, 9, "Ann", phones, listOf(ContactEmail("ann@example.com", ContactPointType.HOME)), "Example", starred = true, addedByTap = true),
                    added,
                )
                assertEquals("conn-1", fakeData.contacts.single().clientConnectionId)
                data.contacts.delete(added)
                assertEquals(DeviceDataKind.DEVICE_DATA_KIND_CONTACT to 7L, fakeData.deleted.single().let { it.kind to it.id })
            }
        }

    @Test
    fun `a date makes an all-day event and an instant lasts an hour`() =
        runBlocking<Unit> {
            withData { data ->
                val trip = data.calendarEvents.create("Trip", LocalDate.of(2026, 5, 4), LocalDate.of(2026, 5, 7), calendar = "Travel")
                assertEquals(listOf(true, LocalDate.of(2026, 5, 4), LocalDate.of(2026, 5, 7), "Travel"), listOf(trip.allDay, trip.startDate, trip.endDate, trip.calendar))
                val start = Instant.parse("2026-05-04T22:30:00Z")
                val call = data.calendarEvents.create("Call", start, timeZone = ZoneId.of("Europe/Paris"), reminderMinutes = listOf(10))
                assertEquals(start.plusSeconds(3600), call.end)
                assertEquals(LocalDate.of(2026, 5, 5), call.startDate)
                assertEquals(listOf(10), call.reminderMinutes)
                assertEquals("Tap", fakeData.events.last().event.calendar)
            }
        }

    @Test
    fun `calls and messages keep their types, and an unknown one is not created`() =
        runBlocking<Unit> {
            withData { data ->
                val time = Instant.ofEpochMilli(5_000)
                assertEquals(PhoneCall(5, "1", PhoneCallType.OUTGOING, time, 2.minutes, "Ann", true), data.calls.create("1", PhoneCallType.OUTGOING, time, 2.minutes, "Ann"))
                assertEquals(PhoneCall(1, "1", PhoneCallType.UNKNOWN, Instant.ofEpochMilli(1500)), data.calls.list().single())
                assertEquals(TextMessage(6, 3, "BANK", "Hi", TextMessageFolder.INBOX, time, addedByTap = true), data.messages.create("BANK", "Hi", time = time))
                assertFailsWith<IllegalArgumentException> { data.calls.create("1", PhoneCallType.UNKNOWN) }
                assertFailsWith<IllegalArgumentException> { data.messages.create("1", "x", TextMessageFolder.UNKNOWN) }
            }
        }

    @Test
    fun `an update names what is given, also when it is empty`() =
        runBlocking<Unit> {
            withData { data ->
                val ann = data.contacts.create("Ann")
                data.contacts.update(ann, name = "Bob", emails = emptyList(), starred = false)
                val (contact, fields) = fakeData.updates.single()
                assertEquals(listOf("name", "emails", "starred"), fields)
                assertEquals(ContactProto.newBuilder().setId(ann.id).setName("Bob").build(), contact)

                val event = data.calendarEvents.create("Call", Instant.EPOCH)
                data.calendarEvents.update(event, title = "x")
                data.calendarEvents.update(event, start = Instant.EPOCH, timeZone = ZoneId.of("Europe/Paris"))
                data.calendarEvents.update(event, LocalDate.of(2026, 5, 4))
                val expected = listOf(listOf("title"), listOf("all_day", "time_zone", "start_ms"), listOf("all_day", "start_ms"))
                assertEquals(expected, fakeData.updates.drop(1).map { it.second })
                assertEquals(1_777_852_800_000, (fakeData.updates.last().first as CalendarEventProto).startMs)
            }
        }
}
