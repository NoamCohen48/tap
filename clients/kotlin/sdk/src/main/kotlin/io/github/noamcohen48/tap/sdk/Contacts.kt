package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.CreateContactRequest
import io.github.noamcohen48.tap.api.v1.DeviceDataKind
import io.github.noamcohen48.tap.api.v1.ListContactsRequest
import io.github.noamcohen48.tap.api.v1.UpdateContactRequest
import io.github.noamcohen48.tap.api.v1.Contact as ContactProto

/** `device.data.contacts`: the contacts of the device. */
class Contacts internal constructor(
    private val calls: DeviceDataCalls,
) {
    /**
     * Creates a contact with at least a name, a phone or an email, and returns it as Android kept
     * it. It is on the device only, in no account, and Android is told not to merge it with one the
     * device has.
     */
    suspend fun create(
        name: String = "",
        phones: List<ContactPhone> = emptyList(),
        emails: List<ContactEmail> = emptyList(),
        organization: String = "",
        jobTitle: String = "",
        postalAddress: String = "",
        note: String = "",
        starred: Boolean = false,
    ): Contact {
        val contact = message(name, phones, emails, organization, jobTitle, postalAddress, note, starred)
        val request = CreateContactRequest.newBuilder().setClientConnectionId(calls.connection).setAttachedDeviceId(calls.attachment).setContact(contact)
        return calls.call("create_contact") { createContact(request.build()) }.contact.toModel()
    }

    /** The device's contacts. */
    suspend fun list(): List<Contact> {
        val request = ListContactsRequest.newBuilder().setClientConnectionId(calls.connection).setAttachedDeviceId(calls.attachment)
        return calls.call("list_contacts") { listContacts(request.build()) }.contactsList.map { it.toModel() }
    }

    /**
     * Changes [contact], which this attachment created, and returns it as Android kept it. What is not given stays as it is on the device now;
     * an empty value clears it. [phones] and [emails] replace all of them.
     */
    suspend fun update(
        contact: Contact,
        name: String? = null,
        phones: List<ContactPhone>? = null,
        emails: List<ContactEmail>? = null,
        organization: String? = null,
        jobTitle: String? = null,
        postalAddress: String? = null,
        note: String? = null,
        starred: Boolean? = null,
    ): Contact {
        val changes = message(name, phones, emails, organization, jobTitle, postalAddress, note, starred)
        val fields =
            given(
                "name" to name,
                "phones" to phones,
                "emails" to emails,
                "organization" to organization,
                "job_title" to jobTitle,
                "postal_address" to postalAddress,
                "note" to note,
                "starred" to starred,
            )
        val request =
            UpdateContactRequest
                .newBuilder()
                .setClientConnectionId(calls.connection)
                .setAttachedDeviceId(calls.attachment)
                .setContact(changes.setId(contact.id))
                .addAllFields(fields)
        return calls.call("update_contact") { updateContact(request.build()) }.contact.toModel()
    }

    /** Deletes [contact], which this attachment must have created, before detach does. */
    suspend fun delete(contact: Contact) = calls.delete(DeviceDataKind.DEVICE_DATA_KIND_CONTACT, contact.id)

    private fun message(
        name: String?,
        phones: List<ContactPhone>?,
        emails: List<ContactEmail>?,
        organization: String?,
        jobTitle: String?,
        postalAddress: String?,
        note: String?,
        starred: Boolean?,
    ): ContactProto.Builder =
        ContactProto
            .newBuilder()
            .setName(name.orEmpty())
            .addAllPhones(phones.orEmpty().map { it.toProto() })
            .addAllEmails(emails.orEmpty().map { it.toProto() })
            .setOrganization(organization.orEmpty())
            .setJobTitle(jobTitle.orEmpty())
            .setPostalAddress(postalAddress.orEmpty())
            .setNote(note.orEmpty())
            .setStarred(starred ?: false)
}
