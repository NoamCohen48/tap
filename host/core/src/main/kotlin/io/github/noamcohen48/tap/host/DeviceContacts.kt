package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.Contact
import io.github.noamcohen48.tap.api.v1.ContactEmail
import io.github.noamcohen48.tap.api.v1.ContactPhone
import io.github.noamcohen48.tap.api.v1.ContactPointType
import io.github.noamcohen48.tap.api.v1.ContactPointType.CONTACT_POINT_TYPE_HOME
import io.github.noamcohen48.tap.api.v1.ContactPointType.CONTACT_POINT_TYPE_MOBILE
import io.github.noamcohen48.tap.api.v1.ContactPointType.CONTACT_POINT_TYPE_OTHER
import io.github.noamcohen48.tap.api.v1.ContactPointType.CONTACT_POINT_TYPE_UNSPECIFIED
import io.github.noamcohen48.tap.api.v1.ContactPointType.CONTACT_POINT_TYPE_WORK

/** Contacts kept on the device only: one raw contact each, with one `data` row per detail. */
class DeviceContacts internal constructor(
    private val access: DeviceDataAccess,
) {
    /**
     * Creates [contact] and returns it as read back. It is in no account, so nothing syncs it, and
     * Android is told not to merge it into a contact the device has.
     */
    suspend fun create(contact: Contact): Contact {
        val details = details(contact)
        return access.create(STORE, Contact::getId) { content ->
            val marker = access.nextMarker()
            // Without an account, Android 16 would pick the default one, which can be a cloud account.
            val local = if (access.apiLevel() >= ContentCommands.NULL_BINDINGS_API) ContentCommands.Null else null
            val raw =
                mapOf(
                    "account_name" to local,
                    "account_type" to local,
                    "aggregation_mode" to AGGREGATION_DISABLED,
                    "starred" to contact.starred,
                    STORE.marker to marker,
                )
            val own = "${STORE.marker} = '$marker'"
            val id =
                content
                    .run(listOf(content.insertion("a contact", STORE.uri, raw), content.reading("a contact", STORE.uri, emptyList(), own)))
                    .single()
                    .singleOrNull()
                    ?.id
                    ?: throw DeviceDataException(access.serial, "Android did not keep the contact added on ${access.serial}")
            try {
                val inserts = details.map { content.insertion("a contact", DATA, mapOf("raw_contact_id" to id) + it) }
                val added = contacts(content.run(inserts + reading(content, own)).single()).singleOrNull()
                if (added == null || added.phonesCount != contact.phonesCount || added.emailsCount != contact.emailsCount) {
                    throw DeviceDataException(access.serial, "The contact added on ${access.serial} did not read back")
                }
                added
            } catch (failed: DeviceDataException) {
                // Half a contact is of no use to the test; detach would remove it too.
                runCatching { content.run(listOf(content.deletion("a contact", STORE.removeUri, own))) }.exceptionOrNull()?.let(failed::addSuppressed)
                throw failed
            }
        }
    }

    /** The last contacts added to the device, by anyone, the last one first. */
    suspend fun list(): List<Contact> =
        access.read(STORE) { content ->
            val last = content.last(DeviceData.MAX_LISTED, STORE.label, STORE.uri, "deleted = 0") ?: return@read emptyList()
            contacts(content.run(listOf(reading(content, last))).single())
        }

    /**
     * Changes the [fields] of the contact with [changes]' id to its values, and returns it as read
     * back. The rows of its details are changed in place, so the contact and what is not named stay.
     */
    suspend fun update(
        changes: Contact,
        fields: Collection<String>,
    ): Contact {
        val names = updatedFields(fields, FIELDS.keys)
        val id = changes.id
        return access.update(STORE, "contact", id) { content, own ->
            val rows = content.run(listOf(reading(content, own))).single()
            val now = contacts(rows).singleOrNull() ?: throw access.notUpdated("contact", id, gone = true)
            val wanted = details(now.toBuilder().apply { names.forEach { FIELDS.getValue(it).set(this, changes) } }.build()).groupBy { it["mimetype"] }
            val commands =
                buildList {
                    if ("starred" in names) add(content.change("a contact", STORE.uri, mapOf("starred" to changes.starred), own))
                    for (type in names.mapNotNull { FIELDS.getValue(it).mimetype }.distinct()) {
                        val have = rows.filter { it["mimetype"] == type }.mapNotNull { it.long("data_id") }.sorted()
                        val want = wanted[type].orEmpty()
                        have.zip(want) { row, detail ->
                            val values = PARTS[type].orEmpty().associateWith { null } + (detail - "mimetype")
                            add(content.change("a contact", DATA, values, "_id = $row AND raw_contact_id = $id"))
                        }
                        have.drop(want.size).forEach { add(content.deletion("a contact", DATA, "_id = $it AND raw_contact_id = $id")) }
                        want.drop(have.size).forEach { add(content.insertion("a contact", DATA, mapOf("raw_contact_id" to id) + it)) }
                    }
                }
            val after = content.run(commands + reading(content, own)).single()
            val kept = contacts(after).singleOrNull() ?: throw access.notUpdated("contact", id, gone = true)
            val written =
                names.mapNotNull { FIELDS.getValue(it).mimetype }.all { type ->
                    val details = after.filter { it["mimetype"] == type }.sortedBy { it.long("data_id") }
                    val want = wanted[type].orEmpty()
                    details.size == want.size && details.zip(want).all { (row, detail) -> row.has(detail) }
                }
            if (!written || ("starred" in names && kept.starred != changes.starred)) throw access.notUpdated("contact", id, gone = false)
            kept
        }
    }

    suspend fun delete(id: Long) = access.delete(STORE, "contact", id)

    /** How an update sets a field, and the kind of detail that holds it; null: the contact itself. */
    private class Field(
        val mimetype: String?,
        val set: Contact.Builder.(Contact) -> Unit,
    )

    /** Reads the contacts that [where] matches: a row for each detail, or one without any. */
    private fun reading(
        content: ContentCommands,
        where: String,
    ) = content.reading(STORE.label, ENTITIES, listOf("contact_id", "starred", STORE.marker, "data_id", "mimetype", "data1", "data2", "data4"), where)

    /** The contacts of the rows of [reading], the last one first. */
    private fun contacts(rows: List<ContentCommands.Row>): List<Contact> =
        rows
            .groupBy { it.id }
            .values
            .map { details -> contact(details.first(), details.sortedBy { it.long("data_id") }) }

    private fun contact(
        raw: ContentCommands.Row,
        details: List<ContentCommands.Row>,
    ): Contact {
        val contact =
            Contact
                .newBuilder()
                .setId(raw.id)
                .setContactId(raw.long("contact_id") ?: 0)
                .setStarred(raw.flag("starred"))
                .setAddedByTap(access.isOwn(raw[STORE.marker]))
        for (row in details) {
            val value = row["data1"].orEmpty()
            when (row["mimetype"]) {
                NAME -> contact.name = value
                PHONE -> contact.addPhones(ContactPhone.newBuilder().setNumber(value).setType(type(PHONE_TYPES, row["data2"])))
                EMAIL -> contact.addEmails(ContactEmail.newBuilder().setAddress(value).setType(type(EMAIL_TYPES, row["data2"])))
                ORGANIZATION -> contact.setOrganization(value).setJobTitle(row["data4"].orEmpty())
                ADDRESS -> contact.postalAddress = value
                NOTE -> contact.note = value
            }
        }
        return contact.build()
    }

    companion object {
        private val STORE = DeviceDataStore.CONTACTS
        private const val DATA = "content://com.android.contacts/data"

        /** Raw contacts joined with their details, so one query reads both. */
        private const val ENTITIES = "content://com.android.contacts/raw_contact_entities"
        private const val AGGREGATION_DISABLED = 3

        private const val ITEM = "vnd.android.cursor.item"
        private const val NAME = "$ITEM/name"
        private const val PHONE = "$ITEM/phone_v2"
        private const val EMAIL = "$ITEM/email_v2"
        private const val ORGANIZATION = "$ITEM/organization"
        private const val ADDRESS = "$ITEM/postal-address_v2"
        private const val NOTE = "$ITEM/note"

        private val FIELDS =
            mapOf(
                "name" to Field(NAME) { name = it.name },
                "phones" to Field(PHONE) { clearPhones().addAllPhones(it.phonesList) },
                "emails" to Field(EMAIL) { clearEmails().addAllEmails(it.emailsList) },
                "organization" to Field(ORGANIZATION) { organization = it.organization },
                "job_title" to Field(ORGANIZATION) { jobTitle = it.jobTitle },
                "postal_address" to Field(ADDRESS) { postalAddress = it.postalAddress },
                "note" to Field(NOTE) { note = it.note },
                "starred" to Field(null) { starred = it.starred },
            )

        /**
         * The columns that Android splits a name or address into, when all are empty. It fills in only
         * the parts the new text has, so an old one that is left would still show: "Ann Cohen, Jr.".
         */
        private val PARTS = mapOf(NAME to (2..6).map { "data$it" }, ADDRESS to (4..10).map { "data$it" })

        private val PHONE_TYPES =
            mapOf(CONTACT_POINT_TYPE_HOME to 1, CONTACT_POINT_TYPE_MOBILE to 2, CONTACT_POINT_TYPE_WORK to 3, CONTACT_POINT_TYPE_OTHER to 7)
        private val EMAIL_TYPES =
            mapOf(CONTACT_POINT_TYPE_HOME to 1, CONTACT_POINT_TYPE_WORK to 2, CONTACT_POINT_TYPE_OTHER to 3, CONTACT_POINT_TYPE_MOBILE to 4)

        private fun type(
            types: Map<ContactPointType, Int>,
            value: String?,
        ): ContactPointType = types.entries.firstOrNull { it.value.toString() == value }?.key ?: CONTACT_POINT_TYPE_OTHER

        private fun code(
            types: Map<ContactPointType, Int>,
            type: ContactPointType,
            unset: ContactPointType,
        ): Int = requireNotNull(types[if (type == CONTACT_POINT_TYPE_UNSPECIFIED) unset else type]) { "unknown contact point type" }

        /** The `data` rows of [contact]; an [IllegalArgumentException] for one that cannot be stored. */
        private fun details(contact: Contact): List<Map<String, Any?>> {
            require(contact.name.isNotBlank() || contact.phonesCount > 0 || contact.emailsCount > 0) { "a contact needs a name, a phone or an email" }
            require(contact.phonesCount <= DeviceData.MAX_CONTACT_POINTS) { "a contact takes at most ${DeviceData.MAX_CONTACT_POINTS} phones" }
            require(contact.emailsCount <= DeviceData.MAX_CONTACT_POINTS) { "a contact takes at most ${DeviceData.MAX_CONTACT_POINTS} emails" }

            fun row(
                type: String,
                value: String,
                vararg more: Pair<String, Any?>,
            ) = mapOf("mimetype" to type, "data1" to value.ifEmpty { null }, *more)
            return buildList {
                if (contact.name.isNotBlank()) add(row(NAME, storable("name", contact.name)))
                contact.phonesList.forEach {
                    add(row(PHONE, required("phone number", it.number), "data2" to code(PHONE_TYPES, it.type, CONTACT_POINT_TYPE_MOBILE)))
                }
                contact.emailsList.forEach {
                    add(row(EMAIL, required("email address", it.address), "data2" to code(EMAIL_TYPES, it.type, CONTACT_POINT_TYPE_HOME)))
                }
                if (contact.organization.isNotEmpty() || contact.jobTitle.isNotEmpty()) {
                    val title = storable("job_title", contact.jobTitle).ifEmpty { null }
                    add(row(ORGANIZATION, storable("organization", contact.organization), "data2" to 1, "data4" to title))
                }
                if (contact.postalAddress.isNotEmpty()) add(row(ADDRESS, storable("postal_address", contact.postalAddress), "data2" to 1))
                if (contact.note.isNotEmpty()) add(row(NOTE, storable("note", contact.note, DeviceData.MAX_LONG_TEXT)))
            }
        }
    }
}
