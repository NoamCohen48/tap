package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.CreateContactRequest
import io.github.noamcohen48.tap.api.v1.CreateTextMessageRequest
import io.github.noamcohen48.tap.api.v1.DeviceDataKind
import io.github.noamcohen48.tap.api.v1.ListContactsRequest
import io.github.noamcohen48.tap.api.v1.DeleteDeviceDataRequest
import io.github.noamcohen48.tap.api.v1.UpdateContactRequest
import io.github.noamcohen48.tap.host.FakeAdb
import io.grpc.Status
import io.grpc.StatusException
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DeviceDataServiceTest {
    @Test fun `another connection's device is refused before any data is read or changed`() =
        runBlocking<Unit> {
            AttachedHarness.with(FakeAdb()) {
                val other = daemon.connectClient("foreign").id
                val calls: List<suspend () -> Any> =
                    listOf(
                        { data.createContact(CreateContactRequest.newBuilder().setClientConnectionId(other).setAttachedDeviceId(attached.id).build()) },
                        { data.updateContact(UpdateContactRequest.newBuilder().setClientConnectionId(other).setAttachedDeviceId(attached.id).build()) },
                        { data.listContacts(ListContactsRequest.newBuilder().setClientConnectionId(other).setAttachedDeviceId(attached.id).build()) },
                        { data.createTextMessage(CreateTextMessageRequest.newBuilder().setClientConnectionId(other).setAttachedDeviceId(attached.id).build()) },
                        {
                            data.deleteDeviceData(
                                DeleteDeviceDataRequest
                                    .newBuilder()
                                    .setClientConnectionId(other)
                                    .setAttachedDeviceId(attached.id)
                                    .setKind(DeviceDataKind.DEVICE_DATA_KIND_CONTACT)
                                    .setId(1)
                                    .build(),
                            )
                        },
                    )
                for (call in calls) assertEquals(Status.Code.PERMISSION_DENIED, assertFailsWith<StatusException> { call() }.status.code)
            }
        }
}
