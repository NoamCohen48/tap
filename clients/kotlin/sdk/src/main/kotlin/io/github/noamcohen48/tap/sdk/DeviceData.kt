package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.DeleteDeviceDataRequest
import io.github.noamcohen48.tap.api.v1.DeviceDataKind
import io.github.noamcohen48.tap.api.v1.DeviceDataServiceGrpcKt.DeviceDataServiceCoroutineStub
import java.util.concurrent.TimeUnit

/**
 * Contacts, calendar events, calls and text messages for the apps under test to read:
 *
 * ```kotlin
 * val ann = device.data.contacts.create("Ann Lee", phones = listOf(ContactPhone("+15550100")))
 * app.element(res("pick_contact")).tap()
 * device.data.contacts.update(ann, name = "Ann Cohen")
 * ```
 *
 * Each kind has `create`, `list`, `update` and `delete`. `list` has the last 1000 records, the last
 * created first, whoever made them. `update` and `delete` take only what this attachment created:
 * what the device had is never changed. Detach deletes everything created here, and the next attach
 * does when the client or server crashed. The data is that of the Android user on screen.
 */
class DeviceData internal constructor(
    device: Device,
) {
    /** The contacts. Android 8 (API 26). */
    val contacts = Contacts(DeviceDataCalls(device))

    /** The events of all calendars. Android 8 (API 26). */
    val calendarEvents = CalendarEvents(DeviceDataCalls(device))

    /** The call log. Android 12 (API 31). */
    val calls = PhoneCalls(DeviceDataCalls(device))

    /** The text messages (SMS). Android 10 (API 29). */
    val messages = TextMessages(DeviceDataCalls(device))
}

/** What the kinds of [DeviceData] share: whose request it is, and its deadline. */
internal class DeviceDataCalls(
    private val device: Device,
) {
    val connection get() = device.ownerConnection.id
    val attachment get() = device.attachedDeviceId

    suspend fun <T> call(
        operation: String,
        block: suspend DeviceDataServiceCoroutineStub.() -> T,
    ): T = device.dataCall(operation) { withDeadlineAfter(TIMEOUT_SECONDS, TimeUnit.SECONDS).block() }

    suspend fun delete(
        kind: DeviceDataKind,
        id: Long,
    ) {
        val request = DeleteDeviceDataRequest.newBuilder().setClientConnectionId(connection).setAttachedDeviceId(attachment).setKind(kind).setId(id)
        call("delete_device_data") { deleteDeviceData(request.build()) }
    }

    private companion object {
        // Well under a second as a rule; a long contact on a slow device can take many seconds.
        const val TIMEOUT_SECONDS = 90L
    }
}

/** The names of the fields that have a value: what an update changes. */
internal fun given(vararg fields: Pair<String, Any?>): List<String> = fields.filter { it.second != null }.map { it.first }
