package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.CalendarEvent
import io.github.noamcohen48.tap.api.v1.Contact
import io.github.noamcohen48.tap.api.v1.ContactEmail
import io.github.noamcohen48.tap.api.v1.ContactPhone
import io.github.noamcohen48.tap.api.v1.ContactPointType
import io.github.noamcohen48.tap.api.v1.DeviceDataKind
import io.github.noamcohen48.tap.api.v1.PhoneCall
import io.github.noamcohen48.tap.api.v1.PhoneCallType
import io.github.noamcohen48.tap.api.v1.TextMessage
import io.github.noamcohen48.tap.api.v1.TextMessageFolder
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeviceDataTest : DeviceSessionFixture() {
    private val ann =
        Contact
            .newBuilder()
            .setName("Ann: \"Lee\" O'Neil")
            .addPhones(ContactPhone.newBuilder().setNumber("+1 555-0100"))
            .addPhones(ContactPhone.newBuilder().setNumber("555-0101").setType(ContactPointType.CONTACT_POINT_TYPE_WORK))
            .addEmails(ContactEmail.newBuilder().setAddress("ann@example.com"))
            .setOrganization("Example")
            .setJobTitle("Tester")
            .setPostalAddress("1 Main St\nSpringfield")
            .setNote("a, _id=1, b\\c")
            .setStarred(true)
            .build()

    @Test fun `a contact reads back whole, and only it leaves on detach`() = addsAndRemovesContact(35)

    @Test fun `a contact on Android 10, which has no escapes in values`() = addsAndRemovesContact(29)

    @Test fun `a contact on Android 9, which has no NULL values`() = addsAndRemovesContact(28)

    @Test fun `a contact without an installed driver, one command at a time`() = addsAndRemovesContact(35, "no-driver") { driverApk = null }

    @Test fun `a contact with a driver that lacks the program, one command at a time`() = addsAndRemovesContact(35, "old-driver") { hasProgram = false }

    private fun addsAndRemovesContact(
        api: Int,
        name: String = "$api",
        content: FakeContent.() -> Unit = {},
    ) =
        runBlocking<Unit> {
            val state = FakeDeviceState(apiLevel = api).apply { this.content.content() }
            val theirs = state.content.insert(RAW, "contact_id" to "900", "sourceid" to "google-1")
            state.content.insert(DATA, "raw_contact_id" to "$theirs", "mimetype" to "vnd.android.cursor.item/name", "data1" to "Bob")
            openWithState("contacts-$name", state) { session, _ ->
                val added = session.data.contacts.create(ann)
                assertTrue(added.addedByTap)
                val expected =
                    ann
                        .toBuilder()
                        .setPhones(0, ann.getPhones(0).toBuilder().setType(ContactPointType.CONTACT_POINT_TYPE_MOBILE))
                        .setEmails(0, ann.getEmails(0).toBuilder().setType(ContactPointType.CONTACT_POINT_TYPE_HOME))
                assertEquals(expected.build(), added.toBuilder().clearId().clearContactId().clearAddedByTap().build())

                val raw = state.content.rows(RAW).last()
                assertEquals("3", raw["aggregation_mode"])
                assertEquals(api >= 29, "account_name" in raw, "Android 16 needs the account named as none")
                assertEquals(listOf("Ann: \"Lee\" O'Neil" to true, "Bob" to false), session.data.contacts.list().map { it.name to it.addedByTap })

                session.close(timeoutMs = 5_000)
                assertEquals(listOf("$theirs"), state.content.rows(RAW).map { it["_id"] })
                assertEquals(1, state.content.rows(DATA).size)
                assertEquals(JournalState.CLOSED, journalStore().read()?.state)
            }
        }

    @Test fun `the removal is journaled before the first row, and the next attach does it after a crash`() =
        runBlocking<Unit> {
            val state = FakeDeviceState()
            val theirs = state.content.insert(RAW, "sourceid" to null)
            openWithState("contacts-crash", state) { session, adb ->
                session.data.contacts.create(ann)
                session.data.contacts.create(ann)
                val saved = journalStore().read()!!.savedState
                assertEquals(1, saved.size)
                assertTrue(saved.single().key.startsWith("data:contacts/0/"))
                assertNull(saved.single().value)
                assertEquals(3, state.content.rows(RAW).size)
                // What a new server does with the journal of one that died.
                val left = restorePriorState(adb, serial, journalStore(), journalStore().read()!!)
                assertEquals(emptyList(), left.savedState)
                assertEquals(listOf("$theirs"), state.content.rows(RAW).map { it["_id"] })
            }
        }

    @Test fun `a contact Android takes only in part is removed at once`() =
        runBlocking<Unit> {
            val state = FakeDeviceState()
            state.content.refusals["insert content://$DATA"] = "Error while accessing provider:x\njava.lang.IllegalStateException: no"
            openWithState("contacts-partial", state) { session, _ ->
                assertFailsWith<DeviceDataException> { session.data.contacts.create(ann) }
                assertEquals(emptyList(), state.content.rows(RAW))
                session.close(timeoutMs = 5_000)
            }
        }

    @Test fun `only a record of this session is updated or deleted`() =
        runBlocking<Unit> {
            val state = FakeDeviceState()
            val theirs = state.content.insert(RAW, "sourceid" to "tap-0123456789ab-1")
            openWithState("contacts-remove", state) { session, _ ->
                val kind = DeviceDataKind.DEVICE_DATA_KIND_CONTACT
                assertFailsWith<DeviceDataException> { session.data.delete(kind, theirs.toLong()) }
                assertEquals(emptyList(), journalStore().read()!!.savedState, "a refused removal changes nothing")
                val added = session.data.contacts.create(ann)
                assertFailsWith<DeviceDataException> { session.data.delete(kind, theirs.toLong()) }
                assertFailsWith<DeviceDataException> { session.data.contacts.update(ann.toBuilder().setId(theirs.toLong()).build(), listOf("name")) }
                session.data.delete(kind, added.id)
                assertFailsWith<DeviceDataException> { session.data.delete(kind, added.id) }
                assertFailsWith<IllegalArgumentException> { session.data.delete(DeviceDataKind.DEVICE_DATA_KIND_UNSPECIFIED, added.id) }
                assertEquals(1, state.content.rows(RAW).size)
                session.close(timeoutMs = 5_000)
            }
        }

    @Test fun `events go to a calendar of Tap's own, which takes them along`() =
        runBlocking<Unit> {
            val state = FakeDeviceState()
            val work = state.content.insert(CALENDARS, "calendar_displayName" to "Work")
            state.content.insert(EVENTS, "calendar_id" to "$work", "title" to "Theirs", "dtstart" to "0", "duration" to "PT1H30M", "allDay" to "0")
            openWithState("calendar", state) { session, _ ->
                val event = CalendarEvent.newBuilder().setCalendar("Work").setTitle("Stand-up").setStartMs(1_000_000).setEndMs(1_900_000).setTimeZone("Europe/Paris").addReminderMinutes(0).addReminderMinutes(10).build()
                val once = session.data.calendar.create(event)
                assertEquals(event, once.toBuilder().clearId().clearAddedByTap().build())
                val weekly = session.data.calendar.create(event.toBuilder().clearReminderMinutes().setRecurrenceRule("FREQ=WEEKLY;COUNT=3").build())
                assertEquals(1_900_000, weekly.endMs)
                assertEquals("P900S", state.content.rows(EVENTS).last()["duration"])
                assertNull(state.content.rows(EVENTS).last()["dtend"])
                val day = CalendarEvent.newBuilder().setTitle("Holiday").setAllDay(true).setStartMs(0).setEndMs(2 * DAY).build()
                assertEquals("UTC" to "Tap", session.data.calendar.create(day).let { it.timeZone to it.calendar })
                assertEquals(3, state.content.rows(CALENDARS).size, "one per name, beside the user's Work")

                val listed = session.data.calendar.list()
                assertEquals(listOf("Holiday", "Stand-up", "Stand-up", "Theirs"), listed.map { it.title })
                assertEquals(5_400_000, listed.last().endMs)
                assertFalse(listed.last().addedByTap)
                session.data.delete(DeviceDataKind.DEVICE_DATA_KIND_CALENDAR_EVENT, once.id)

                session.close(timeoutMs = 5_000)
                assertEquals(listOf("$work"), state.content.rows(CALENDARS).map { it["_id"] })
                assertEquals(listOf("Theirs"), state.content.rows(EVENTS).map { it["title"] })
                assertEquals(emptyList(), state.content.rows("com.android.calendar/reminders"))
            }
        }

    @Test fun `a message needs the shell's write mode, which detach restores after removing it`() =
        runBlocking<Unit> {
            val state = FakeDeviceState()
            state.values[SHELL_WRITE_SMS] = "ignore"
            state.content.insert("sms", "address" to "BANK", "body" to "Theirs", "service_center" to "+15550000", "type" to "9")
            openWithState("messages", state) { session, _ ->
                val message = TextMessage.newBuilder().setAddress("+15550100").setBody("Code: 1234\nBye").setFolder(TextMessageFolder.TEXT_MESSAGE_FOLDER_INBOX).setTimeMs(5_000).build()
                assertEquals(message, session.data.messages.create(message).toBuilder().clearId().clearAddedByTap().build())
                assertTrue(session.data.messages.create(message.toBuilder().setFolder(TextMessageFolder.TEXT_MESSAGE_FOLDER_SENT).build()).read)
                assertEquals(TextMessageFolder.TEXT_MESSAGE_FOLDER_UNSPECIFIED, session.data.messages.list().last().folder)
                assertEquals("allow", state.values[SHELL_WRITE_SMS])
                session.close(timeoutMs = 5_000)
                assertEquals(listOf("Theirs"), state.content.rows("sms").map { it["body"] })
                assertEquals("ignore", state.values[SHELL_WRITE_SMS])
            }
        }

    @Test fun `a call keeps to this user, and at the time of the device unless it has its own`() =
        runBlocking<Unit> {
            val state = FakeDeviceState()
            openWithState("calls", state) { session, adb ->
                val before = adb.responder
                adb.responder = { serial, command -> if (command == "shell date +%s") ok("77") else before?.invoke(serial, command) }
                val missed = PhoneCall.newBuilder().setNumber("+15550100").setType(PhoneCallType.PHONE_CALL_TYPE_MISSED).setName("Ann").build()
                val added = session.data.calls.create(missed)
                assertEquals(77_000, added.timeMs)
                assertEquals("Ann", added.name)
                assertEquals(listOf("0", "1", "0"), state.content.rows(CALLS).single().let { listOf(it["add_for_all_users"], it["new"], it["is_read"]) })
                session.close(timeoutMs = 5_000)
                assertEquals(emptyList(), state.content.rows(CALLS))
            }
        }

    @Test fun `an update changes the named details in place and keeps the rest`() = updatesContact(35)

    @Test fun `an update on Android 9, which has no NULL values`() = updatesContact(28)

    private fun updatesContact(api: Int) =
        runBlocking<Unit> {
            val state = FakeDeviceState(apiLevel = api)
            openWithState("contacts-update-$api", state) { session, _ ->
                val added = session.data.contacts.create(ann)
                val rows = state.content.rows(DATA).map { it["_id"] }
                // The app edits it meanwhile: an update that does not name the note must not undo that.
                state.content.tables.getValue(DATA).single { it["mimetype"] == "vnd.android.cursor.item/note" }["data1"] = "By the app"
                // Android split the name on its own.
                state.content.tables.getValue(DATA).single { it["mimetype"] == "vnd.android.cursor.item/name" }["data6"] = "Jr."
                val phone = ContactPhone.newBuilder().setNumber("1").setType(ContactPointType.CONTACT_POINT_TYPE_OTHER).build()
                val changes = Contact.newBuilder().setId(added.id).setName("Ann Cohen").addPhones(phone).build()
                val updated = session.data.contacts.update(changes, listOf("name", "phones", "job_title", "postal_address", "starred"))
                val expected = added.toBuilder().setName("Ann Cohen").clearPhones().addPhones(phone).clearJobTitle().clearPostalAddress().clearStarred().setNote("By the app")
                assertEquals(expected.build(), updated)
                assertTrue(rows.containsAll(state.content.rows(DATA).map { it["_id"] }), "changed in place")
                assertTrue(state.content.rows(DATA).none { it["data6"] == "Jr." }, "no part of the old name is left")
                assertEquals(3, session.data.contacts.update(added, listOf("phones", "note")).let { it.phonesCount + it.emailsCount })
                assertFailsWith<IllegalArgumentException> { session.data.contacts.update(changes, emptyList()) }
                assertFailsWith<IllegalArgumentException> { session.data.contacts.update(changes, listOf("contact_id")) }
                val nothing = Contact.newBuilder().setId(added.id).build()
                assertFailsWith<IllegalArgumentException> { session.data.contacts.update(nothing, listOf("name", "phones", "emails")) }

                state.content.tables.getValue(RAW).clear()
                assertTrue("no longer" in assertFailsWith<DeviceDataException> { session.data.contacts.update(changes, listOf("name")) }.message!!)
                session.close(timeoutMs = 5_000)
            }
        }

    @Test fun `an event moves with its length, and changes between times and days`() =
        runBlocking<Unit> {
            val state = FakeDeviceState()
            openWithState("calendar-update", state) { session, _ ->
                val calendar = session.data.calendar
                val event = calendar.create(CalendarEvent.newBuilder().setTitle("Stand-up").setStartMs(1_000_000).setEndMs(1_900_000).setTimeZone("Europe/Paris").addReminderMinutes(10).build())
                val at = CalendarEvent.newBuilder().setId(event.id).setStartMs(5_000_000)
                assertEquals(event.toBuilder().setStartMs(5_000_000).setEndMs(5_900_000).build(), calendar.update(at.build(), listOf("start_ms")))

                val weekly = calendar.update(at.setRecurrenceRule("FREQ=WEEKLY").addReminderMinutes(30).addReminderMinutes(5).build(), listOf("recurrence_rule", "reminder_minutes"))
                assertEquals(listOf(5, 30) to 5_900_000L, weekly.reminderMinutesList to weekly.endMs)
                assertEquals(null to "P900S", state.content.rows(EVENTS).single().let { it["dtend"] to it["duration"] })

                val days = calendar.update(at.setStartMs(DAY).setAllDay(true).build(), listOf("start_ms", "all_day"))
                assertEquals(listOf(true, 2 * DAY, "UTC", "FREQ=WEEKLY"), listOf(days.allDay, days.endMs, days.timeZone, days.recurrenceRule))
                val once = calendar.update(at.setStartMs(0).setAllDay(false).clearRecurrenceRule().setTimeZone("Asia/Tokyo").build(), listOf("start_ms", "all_day", "recurrence_rule", "time_zone"))
                assertEquals(listOf(3_600_000L, "Asia/Tokyo", ""), listOf(once.endMs, once.timeZone, once.recurrenceRule))
                assertNull(state.content.rows(EVENTS).single()["duration"])

                assertFailsWith<IllegalArgumentException> { calendar.update(at.setAllDay(true).build(), listOf("all_day")) }
                assertFailsWith<IllegalArgumentException> { calendar.update(at.setEndMs(-1).build(), listOf("end_ms")) }
                assertFailsWith<IllegalArgumentException> { calendar.update(at.setCalendar("Other").build(), listOf("calendar")) }
                session.close(timeoutMs = 5_000)
                assertEquals(emptyList(), state.content.rows(EVENTS))
            }
        }

    @Test fun `an event cannot start to repeat on Android 9`() =
        runBlocking<Unit> {
            openWithState("calendar-update-28", FakeDeviceState(apiLevel = 28)) { session, _ ->
                val event = session.data.calendar.create(CalendarEvent.newBuilder().setTitle("x").setEndMs(1_000).setTimeZone("UTC").build())
                assertEquals("y", session.data.calendar.update(event.toBuilder().setTitle("y").build(), listOf("title")).title)
                val weekly = event.toBuilder().setRecurrenceRule("FREQ=WEEKLY").build()
                assertFailsWith<DeviceDataException> { session.data.calendar.update(weekly, listOf("recurrence_rule")) }
                session.close(timeoutMs = 5_000)
            }
        }

    @Test fun `calls and messages are updated, and one that Android ignored is told`() =
        runBlocking<Unit> {
            val state = FakeDeviceState()
            openWithState("calls-update", state) { session, _ ->
                val call = session.data.calls.create(PhoneCall.newBuilder().setNumber("1").setType(PhoneCallType.PHONE_CALL_TYPE_INCOMING).setTimeMs(5_000).setName("Ann").build())
                val missed = call.toBuilder().setType(PhoneCallType.PHONE_CALL_TYPE_MISSED).clearName().setNumber("ignored").build()
                assertEquals(missed.toBuilder().setNumber("1").build(), session.data.calls.update(missed, listOf("type", "name")))
                assertEquals("1", state.content.rows(CALLS).single()["new"])

                val inbox = TextMessage.newBuilder().setAddress("BANK").setBody("Hi").setFolder(TextMessageFolder.TEXT_MESSAGE_FOLDER_INBOX).setTimeMs(5_000).build()
                val message = session.data.messages.create(inbox)
                val read = message.toBuilder().setRead(true).build()
                assertEquals(read, session.data.messages.update(read, listOf("read")))
                assertFailsWith<IllegalArgumentException> { session.data.messages.update(read, listOf("folder")) }
                state.values[SHELL_WRITE_SMS] = "ignore"
                assertFailsWith<DeviceDataException> { session.data.messages.update(message, listOf("read")) }
                session.close(timeoutMs = 5_000)
            }
        }

    @Test fun `the call log before Android 12 is refused`() =
        runBlocking<Unit> {
            openWithState("calls-api30", FakeDeviceState(apiLevel = 30)) { session, _ ->
                assertEquals(31, assertFailsWith<UnsupportedApiException> { session.data.calls.list() }.requiredApi)
                session.close(timeoutMs = 5_000)
            }
        }

    @Test fun `text messages before Android 10 are refused`() =
        runBlocking<Unit> {
            openWithState("messages-api28", FakeDeviceState(apiLevel = 28)) { session, _ ->
                assertEquals(29, assertFailsWith<UnsupportedApiException> { session.data.messages.list() }.requiredApi)
                session.close(timeoutMs = 5_000)
            }
        }

    @Test fun `a record that cannot be stored is refused before anything is changed`() =
        runBlocking<Unit> {
            openWithState("data-arguments", FakeDeviceState()) { session, _ ->
                val event = CalendarEvent.newBuilder().setTitle("x").setStartMs(0).setEndMs(1).build()
                val wrong: List<suspend () -> Unit> =
                    listOf(
                        { session.data.contacts.create(Contact.newBuilder().setNote("only").build()) },
                        { session.data.contacts.create(ann.toBuilder().addPhones(ContactPhone.getDefaultInstance()).build()) },
                        { session.data.contacts.create(ann.toBuilder().setName("a\u0000").build()) },
                        { session.data.calendar.create(event.toBuilder().setEndMs(-1).build()) },
                        { session.data.calendar.create(event.toBuilder().setAllDay(true).build()) },
                        { session.data.calendar.create(event.toBuilder().setTimeZone("Mars/Base").build()) },
                        { session.data.calendar.create(event.toBuilder().setRecurrenceRule("RRULE:FREQ=DAILY").build()) },
                        { session.data.calls.create(PhoneCall.newBuilder().setNumber("1").setType(PhoneCallType.PHONE_CALL_TYPE_VOICEMAIL).build()) },
                        { session.data.messages.create(TextMessage.newBuilder().setAddress("1").setBody("x").setFolder(TextMessageFolder.TEXT_MESSAGE_FOLDER_DRAFT).build()) },
                    )
                wrong.forEach { assertFailsWith<IllegalArgumentException> { it() } }
                assertEquals(emptyList(), journalStore().read()!!.savedState)
                session.close(timeoutMs = 5_000)
            }
        }

    @Test fun `a state key of added data survives the journal, and a bad one is refused`() {
        val key = StateKey.DeviceData(DeviceDataStore.CALLS, 10, "0123456789ab")
        assertEquals(key, StateKey.parse(key.id))
        for (bad in listOf("data:calls/0", "data:x/0/0123456789ab", "data:calls/-1/0123456789ab", "data:calls/0/' OR 1", "data:calls/0/0123456789ab/x")) {
            assertFailsWith<IllegalArgumentException>(bad) { StateKey.parse(bad) }
        }
    }

    private companion object {
        const val RAW = "com.android.contacts/raw_contacts"
        const val DATA = "com.android.contacts/data"
        const val CALENDARS = "com.android.calendar/calendars"
        const val EVENTS = "com.android.calendar/events"
        const val CALLS = "call_log/calls"
        const val DAY = 86_400_000L
    }
}
