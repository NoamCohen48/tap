package io.github.noamcohen48.tap.samples

import io.github.noamcohen48.tap.junit5.TapTest
import io.github.noamcohen48.tap.junit5.tapTest
import io.github.noamcohen48.tap.sdk.Capability
import io.github.noamcohen48.tap.sdk.ContactPhone
import io.github.noamcohen48.tap.sdk.Device
import io.github.noamcohen48.tap.sdk.PhoneCallType
import io.github.noamcohen48.tap.sdk.text
import java.time.Instant
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.jupiter.api.Test

@TapTest
class DeviceDataTest {
    /** An app reads the added contact, event, call and message through its own content resolver. */
    @Test
    fun anAppSeesTheAddedData(device: Device): Unit = tapTest {
        val data = device.data
        val calls = device.supports(Capability.CALL_LOG)
        val messages = device.supports(Capability.TEXT_MESSAGES)
        val contact = data.contacts.create("Ann Tap", phones = listOf(ContactPhone("+15550100")))
        data.calendarEvents.create("Stand-up", Instant.now().plusSeconds(86_400), calendar = "Work")
        if (calls) data.calls.create("+15550100", PhoneCallType.OUTGOING, duration = 65.seconds)
        if (messages) data.messages.create("BANK", "Code 1234")

        val app = Fixture.launch(device)
        listOf("READ_CONTACTS", "READ_CALENDAR", "READ_CALL_LOG", "READ_SMS").forEach { app.grantPermission("android.permission.$it") }
        app.coldLaunch(".DeviceDataActivity")
        app.await(text("Contact: Ann Tap, +15550100")).visible()
        app.await(text("Event: Stand-up in Work")).visible()
        if (calls) app.await(text("Call: +15550100, type 2, 65 s")).visible()
        if (messages) app.await(text("Message: BANK: Code 1234")).visible()

        assertTrue(contact in data.contacts.list())
        assertEquals(contact.copy(name = "Ann Lee", phones = emptyList()), data.contacts.update(contact, name = "Ann Lee", phones = emptyList()))
        data.contacts.delete(contact)
        assertFalse(data.contacts.list().any { it.id == contact.id })
    }

    @Test
    fun anAllDayEventKeepsItsDays(device: Device): Unit = tapTest {
        val trip = device.data.calendarEvents.create("Trip", LocalDate.of(2026, 5, 4), LocalDate.of(2026, 5, 7))
        assertEquals(LocalDate.of(2026, 5, 4) to LocalDate.of(2026, 5, 7), trip.startDate to trip.endDate)
        assertTrue(trip in device.data.calendarEvents.list())
        val moved = device.data.calendarEvents.update(trip, LocalDate.of(2026, 6, 1))
        assertEquals(LocalDate.of(2026, 6, 1) to LocalDate.of(2026, 6, 4), moved.startDate to moved.endDate)
    }
}
