package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.ActivityStackRequest
import io.github.noamcohen48.tap.host.FakeAdb
import io.grpc.Status
import io.grpc.StatusException
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AndroidSystemServiceTest {
    @Test fun `Android system reads reject a foreign attachment before consulting ADB`() = runBlocking<Unit> {
        AttachedHarness.with(FakeAdb()) {
            val other = daemon.connectClient("foreign")
            val error = assertFailsWith<StatusException> {
                android.activityStack(ActivityStackRequest.newBuilder()
                    .setClientConnectionId(other.id)
                    .setAttachedDeviceId(attached.id).build())
            }
            assertEquals(Status.Code.PERMISSION_DENIED, error.status.code)
        }
    }
}
