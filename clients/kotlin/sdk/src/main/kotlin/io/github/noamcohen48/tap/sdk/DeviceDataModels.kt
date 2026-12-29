package io.github.noamcohen48.tap.sdk

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import io.github.noamcohen48.tap.api.v1.CalendarEvent as CalendarEventProto
import io.github.noamcohen48.tap.api.v1.Contact as ContactProto
import io.github.noamcohen48.tap.api.v1.ContactEmail as ContactEmailProto
import io.github.noamcohen48.tap.api.v1.ContactPhone as ContactPhoneProto
import io.github.noamcohen48.tap.api.v1.ContactPointType as ContactPointTypeProto
import io.github.noamcohen48.tap.api.v1.PhoneCall as PhoneCallProto
import io.github.noamcohen48.tap.api.v1.PhoneCallType as PhoneCallTypeProto
import io.github.noamcohen48.tap.api.v1.TextMessage as TextMessageProto
import io.github.noamcohen48.tap.api.v1.TextMessageFolder as TextMessageFolderProto

/** One record of [DeviceData]. */
sealed interface DeviceRecord {
    /** The id of its row on the device. */
    val id: Long

    /** Whether this attachment created it. */
    val addedByTap: Boolean
}

/** What a contact's phone number or email address is for. [OTHER] is also every type Tap has no name for. */
enum class ContactPointType { MOBILE, HOME, WORK, OTHER }

/** One phone number of a contact. */
data class ContactPhone(
    val number: String,
    val type: ContactPointType = ContactPointType.MOBILE,
) {
    internal fun toProto(): ContactPhoneProto = ContactPhoneProto.newBuilder().setNumber(number).setType(type.toProto()).build()
}

/** One email address of a contact. */
data class ContactEmail(
    val address: String,
    val type: ContactPointType = ContactPointType.HOME,
) {
    internal fun toProto(): ContactEmailProto = ContactEmailProto.newBuilder().setAddress(address).setType(type.toProto()).build()
}

/**
 * A contact of the device; [id] is its raw contact, and [contactId] the contact that apps show, as in
 * `content://com.android.contacts/contacts/ID`. One person merged from several accounts is listed
 * once for each, with the same [contactId].
 */
data class Contact(
    override val id: Long,
    val contactId: Long,
    val name: String,
    val phones: List<ContactPhone> = emptyList(),
    val emails: List<ContactEmail> = emptyList(),
    val organization: String = "",
    val jobTitle: String = "",
    val postalAddress: String = "",
    val note: String = "",
    val starred: Boolean = false,
    override val addedByTap: Boolean = false,
) : DeviceRecord

/**
 * A calendar event. A recurring one is listed once, with the times of its first occurrence. [end] is
 * exclusive. An [allDay] event is from midnight to midnight in UTC, whatever the zone of the device:
 * read [startDate] and [endDate], the day after the last one.
 */
data class CalendarEvent(
    override val id: Long,
    /** The name of its calendar. */
    val calendar: String,
    val title: String,
    val start: Instant,
    val end: Instant,
    val allDay: Boolean = false,
    /** An IANA name; `UTC` for an all-day event. */
    val timeZone: String = "",
    val location: String = "",
    val description: String = "",
    /** As in RFC 5545, such as `FREQ=WEEKLY;COUNT=3`; empty when it happens once. */
    val recurrenceRule: String = "",
    /** Minutes before the start. */
    val reminderMinutes: List<Int> = emptyList(),
    override val addedByTap: Boolean = false,
) : DeviceRecord {
    /** The day it starts, in its own time zone (UTC when this computer does not know that one). */
    val startDate: LocalDate get() = start.atZone(zone).toLocalDate()

    /** The day it ends, in its own time zone; for an [allDay] event the day after the last one. */
    val endDate: LocalDate get() = end.atZone(zone).toLocalDate()

    private val zone get() = if (allDay) ZoneOffset.UTC else runCatching { ZoneId.of(timeZone) }.getOrDefault(ZoneOffset.UTC)
}

/** How a call went. Tap does not create a [VOICEMAIL]; [UNKNOWN] is a type this client has no name for. */
enum class PhoneCallType { INCOMING, OUTGOING, MISSED, REJECTED, BLOCKED, VOICEMAIL, UNKNOWN }

/** A call in the call log. [name] was saved with it; a dialer may show it instead of the contact's. */
data class PhoneCall(
    override val id: Long,
    val number: String,
    val type: PhoneCallType,
    val time: Instant,
    val duration: Duration = Duration.ZERO,
    val name: String = "",
    override val addedByTap: Boolean = false,
) : DeviceRecord

/**
 * Where a text message is. Tap creates in [INBOX] and [SENT]; the others are only listed, and [UNKNOWN]
 * is a folder this client has no name for.
 */
enum class TextMessageFolder { INBOX, SENT, DRAFT, OUTBOX, FAILED, QUEUED, UNKNOWN }

/** A text message (SMS). [address] is the other side: a number, or a sender name such as `BANK`. */
data class TextMessage(
    override val id: Long,
    /** The conversation it is in. */
    val threadId: Long,
    val address: String,
    val body: String,
    val folder: TextMessageFolder,
    val time: Instant,
    val read: Boolean = false,
    override val addedByTap: Boolean = false,
) : DeviceRecord

private inline fun <reified E : Enum<E>> named(
    proto: Enum<*>,
    prefix: String,
    otherwise: E,
): E = enumValues<E>().firstOrNull { prefix + it.name == proto.name } ?: otherwise

private fun ContactPointType.toProto() = ContactPointTypeProto.valueOf("CONTACT_POINT_TYPE_$name")

private fun ContactPointTypeProto.toModel() = named(this, "CONTACT_POINT_TYPE_", ContactPointType.OTHER)

internal fun PhoneCallType.toProto(): PhoneCallTypeProto {
    require(this != PhoneCallType.UNKNOWN) { "A call needs a known type" }
    return PhoneCallTypeProto.valueOf("PHONE_CALL_TYPE_$name")
}

internal fun TextMessageFolder.toProto(): TextMessageFolderProto {
    require(this != TextMessageFolder.UNKNOWN) { "A text message needs a known folder" }
    return TextMessageFolderProto.valueOf("TEXT_MESSAGE_FOLDER_$name")
}

internal fun ContactProto.toModel() =
    Contact(
        id = id,
        contactId = contactId,
        name = name,
        phones = phonesList.map { ContactPhone(it.number, it.type.toModel()) },
        emails = emailsList.map { ContactEmail(it.address, it.type.toModel()) },
        organization = organization,
        jobTitle = jobTitle,
        postalAddress = postalAddress,
        note = note,
        starred = starred,
        addedByTap = addedByTap,
    )

internal fun CalendarEventProto.toModel() =
    CalendarEvent(
        id = id,
        calendar = calendar,
        title = title,
        start = Instant.ofEpochMilli(startMs),
        end = Instant.ofEpochMilli(endMs),
        allDay = allDay,
        timeZone = timeZone,
        location = location,
        description = description,
        recurrenceRule = recurrenceRule,
        reminderMinutes = reminderMinutesList.toList(),
        addedByTap = addedByTap,
    )

internal fun PhoneCallProto.toModel() =
    PhoneCall(
        id = id,
        number = number,
        type = named(type, "PHONE_CALL_TYPE_", PhoneCallType.UNKNOWN),
        time = Instant.ofEpochMilli(timeMs),
        duration = durationS.seconds,
        name = name,
        addedByTap = addedByTap,
    )

internal fun TextMessageProto.toModel() =
    TextMessage(
        id = id,
        threadId = threadId,
        address = address,
        body = body,
        folder = named(folder, "TEXT_MESSAGE_FOLDER_", TextMessageFolder.UNKNOWN),
        time = Instant.ofEpochMilli(timeMs),
        read = read,
        addedByTap = addedByTap,
    )
