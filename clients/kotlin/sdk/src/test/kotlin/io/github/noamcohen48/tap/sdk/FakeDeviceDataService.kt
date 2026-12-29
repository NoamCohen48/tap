package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.CreateCalendarEventRequest
import io.github.noamcohen48.tap.api.v1.CreateCalendarEventResponse
import io.github.noamcohen48.tap.api.v1.CreateCallRequest
import io.github.noamcohen48.tap.api.v1.CreateCallResponse
import io.github.noamcohen48.tap.api.v1.CreateContactRequest
import io.github.noamcohen48.tap.api.v1.CreateContactResponse
import io.github.noamcohen48.tap.api.v1.CreateTextMessageRequest
import io.github.noamcohen48.tap.api.v1.CreateTextMessageResponse
import io.github.noamcohen48.tap.api.v1.DeviceDataServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.ListCallsRequest
import io.github.noamcohen48.tap.api.v1.ListCallsResponse
import io.github.noamcohen48.tap.api.v1.PhoneCall
import io.github.noamcohen48.tap.api.v1.DeleteDeviceDataRequest
import io.github.noamcohen48.tap.api.v1.DeleteDeviceDataResponse
import io.github.noamcohen48.tap.api.v1.UpdateCalendarEventRequest
import io.github.noamcohen48.tap.api.v1.UpdateCalendarEventResponse
import io.github.noamcohen48.tap.api.v1.UpdateContactRequest
import io.github.noamcohen48.tap.api.v1.UpdateContactResponse

/** Gives each record it is sent an id and sends it back. */
internal class FakeDeviceDataService : DeviceDataServiceGrpcKt.DeviceDataServiceCoroutineImplBase() {
    val contacts = mutableListOf<CreateContactRequest>()
    val events = mutableListOf<CreateCalendarEventRequest>()
    val deleted = mutableListOf<DeleteDeviceDataRequest>()
    val updates = mutableListOf<Pair<Any, List<String>>>()
    var failure: Throwable? = null

    override suspend fun createContact(request: CreateContactRequest): CreateContactResponse {
        failure?.let { throw it }
        contacts += request
        return CreateContactResponse.newBuilder().setContact(request.contact.toBuilder().setId(7).setContactId(9).setAddedByTap(true)).build()
    }

    override suspend fun createCalendarEvent(request: CreateCalendarEventRequest): CreateCalendarEventResponse {
        events += request
        return CreateCalendarEventResponse.newBuilder().setEvent(request.event.toBuilder().setId(8).setAddedByTap(true)).build()
    }

    override suspend fun createCall(request: CreateCallRequest): CreateCallResponse =
        CreateCallResponse.newBuilder().setCall(request.call.toBuilder().setId(5).setAddedByTap(true)).build()

    override suspend fun listCalls(request: ListCallsRequest): ListCallsResponse =
        ListCallsResponse.newBuilder().addCalls(PhoneCall.newBuilder().setId(1).setNumber("1").setTypeValue(99).setTimeMs(1500)).build()

    override suspend fun createTextMessage(request: CreateTextMessageRequest): CreateTextMessageResponse =
        CreateTextMessageResponse.newBuilder().setMessage(request.message.toBuilder().setId(6).setThreadId(3).setAddedByTap(true)).build()

    override suspend fun deleteDeviceData(request: DeleteDeviceDataRequest): DeleteDeviceDataResponse {
        deleted += request
        return DeleteDeviceDataResponse.getDefaultInstance()
    }

    override suspend fun updateContact(request: UpdateContactRequest): UpdateContactResponse {
        updates += request.contact to request.fieldsList.toList()
        return UpdateContactResponse.newBuilder().setContact(request.contact).build()
    }

    override suspend fun updateCalendarEvent(request: UpdateCalendarEventRequest): UpdateCalendarEventResponse {
        updates += request.event to request.fieldsList.toList()
        return UpdateCalendarEventResponse.newBuilder().setEvent(request.event).build()
    }
}
