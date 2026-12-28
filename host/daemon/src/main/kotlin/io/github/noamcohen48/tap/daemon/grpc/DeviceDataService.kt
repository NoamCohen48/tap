package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.CreateCalendarEventRequest
import io.github.noamcohen48.tap.api.v1.CreateCalendarEventResponse
import io.github.noamcohen48.tap.api.v1.CreateCallRequest
import io.github.noamcohen48.tap.api.v1.CreateCallResponse
import io.github.noamcohen48.tap.api.v1.CreateContactRequest
import io.github.noamcohen48.tap.api.v1.CreateContactResponse
import io.github.noamcohen48.tap.api.v1.CreateTextMessageRequest
import io.github.noamcohen48.tap.api.v1.CreateTextMessageResponse
import io.github.noamcohen48.tap.api.v1.DeleteDeviceDataRequest
import io.github.noamcohen48.tap.api.v1.DeleteDeviceDataResponse
import io.github.noamcohen48.tap.api.v1.DeviceCall
import io.github.noamcohen48.tap.api.v1.DeviceDataServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.ListCalendarEventsRequest
import io.github.noamcohen48.tap.api.v1.ListCalendarEventsResponse
import io.github.noamcohen48.tap.api.v1.ListCallsRequest
import io.github.noamcohen48.tap.api.v1.ListCallsResponse
import io.github.noamcohen48.tap.api.v1.ListContactsRequest
import io.github.noamcohen48.tap.api.v1.ListContactsResponse
import io.github.noamcohen48.tap.api.v1.ListTextMessagesRequest
import io.github.noamcohen48.tap.api.v1.ListTextMessagesResponse
import io.github.noamcohen48.tap.api.v1.UpdateCalendarEventRequest
import io.github.noamcohen48.tap.api.v1.UpdateCalendarEventResponse
import io.github.noamcohen48.tap.api.v1.UpdateCallRequest
import io.github.noamcohen48.tap.api.v1.UpdateCallResponse
import io.github.noamcohen48.tap.api.v1.UpdateContactRequest
import io.github.noamcohen48.tap.api.v1.UpdateContactResponse
import io.github.noamcohen48.tap.api.v1.UpdateTextMessageRequest
import io.github.noamcohen48.tap.api.v1.UpdateTextMessageResponse
import io.github.noamcohen48.tap.daemon.core.TapDaemon
import io.github.noamcohen48.tap.host.DeviceData

/** Contacts, calendar, call log and text messages. The event log gets the operation only, never the data. */
class DeviceDataService(
    private val daemon: TapDaemon,
) : DeviceDataServiceGrpcKt.DeviceDataServiceCoroutineImplBase() {
    private suspend fun <T> onDevice(
        attachment: String,
        connection: String,
        operation: String,
        action: suspend (DeviceData) -> T,
    ): T =
        reply {
            val device = daemon.attachedDevice(attachment, connection)
            val event = DeviceCall.newBuilder().setOperation(operation).build()
            device.recorded({ setDevice(event) }) {
                try {
                    action(device.deviceSession.data)
                } catch (error: IllegalArgumentException) {
                    throw InvalidArgumentException(error.message ?: "Invalid device data")
                }
            }
        }

    override suspend fun createContact(request: CreateContactRequest): CreateContactResponse =
        onDevice(request.attachedDeviceId, request.clientConnectionId, "create_contact") {
            CreateContactResponse.newBuilder().setContact(it.contacts.create(request.contact)).build()
        }

    override suspend fun listContacts(request: ListContactsRequest): ListContactsResponse =
        onDevice(request.attachedDeviceId, request.clientConnectionId, "list_contacts") {
            ListContactsResponse.newBuilder().addAllContacts(it.contacts.list()).build()
        }

    override suspend fun updateContact(request: UpdateContactRequest): UpdateContactResponse =
        onDevice(request.attachedDeviceId, request.clientConnectionId, "update_contact") {
            UpdateContactResponse.newBuilder().setContact(it.contacts.update(request.contact, request.fieldsList)).build()
        }

    override suspend fun createCalendarEvent(request: CreateCalendarEventRequest): CreateCalendarEventResponse =
        onDevice(request.attachedDeviceId, request.clientConnectionId, "create_calendar_event") {
            CreateCalendarEventResponse.newBuilder().setEvent(it.calendar.create(request.event)).build()
        }

    override suspend fun listCalendarEvents(request: ListCalendarEventsRequest): ListCalendarEventsResponse =
        onDevice(request.attachedDeviceId, request.clientConnectionId, "list_calendar_events") {
            ListCalendarEventsResponse.newBuilder().addAllEvents(it.calendar.list()).build()
        }

    override suspend fun updateCalendarEvent(request: UpdateCalendarEventRequest): UpdateCalendarEventResponse =
        onDevice(request.attachedDeviceId, request.clientConnectionId, "update_calendar_event") {
            UpdateCalendarEventResponse.newBuilder().setEvent(it.calendar.update(request.event, request.fieldsList)).build()
        }

    override suspend fun createCall(request: CreateCallRequest): CreateCallResponse =
        onDevice(request.attachedDeviceId, request.clientConnectionId, "create_call") {
            CreateCallResponse.newBuilder().setCall(it.calls.create(request.call)).build()
        }

    override suspend fun listCalls(request: ListCallsRequest): ListCallsResponse =
        onDevice(request.attachedDeviceId, request.clientConnectionId, "list_calls") {
            ListCallsResponse.newBuilder().addAllCalls(it.calls.list()).build()
        }

    override suspend fun updateCall(request: UpdateCallRequest): UpdateCallResponse =
        onDevice(request.attachedDeviceId, request.clientConnectionId, "update_call") {
            UpdateCallResponse.newBuilder().setCall(it.calls.update(request.call, request.fieldsList)).build()
        }

    override suspend fun createTextMessage(request: CreateTextMessageRequest): CreateTextMessageResponse =
        onDevice(request.attachedDeviceId, request.clientConnectionId, "create_text_message") {
            CreateTextMessageResponse.newBuilder().setMessage(it.messages.create(request.message)).build()
        }

    override suspend fun listTextMessages(request: ListTextMessagesRequest): ListTextMessagesResponse =
        onDevice(request.attachedDeviceId, request.clientConnectionId, "list_text_messages") {
            ListTextMessagesResponse.newBuilder().addAllMessages(it.messages.list()).build()
        }

    override suspend fun updateTextMessage(request: UpdateTextMessageRequest): UpdateTextMessageResponse =
        onDevice(request.attachedDeviceId, request.clientConnectionId, "update_text_message") {
            UpdateTextMessageResponse.newBuilder().setMessage(it.messages.update(request.message, request.fieldsList)).build()
        }

    override suspend fun deleteDeviceData(request: DeleteDeviceDataRequest): DeleteDeviceDataResponse =
        onDevice(request.attachedDeviceId, request.clientConnectionId, "delete_device_data") {
            it.delete(request.kind, request.id)
            DeleteDeviceDataResponse.getDefaultInstance()
        }
}
