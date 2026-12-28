package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.CreateCallRequest
import io.github.noamcohen48.tap.api.v1.DeviceDataKind
import io.github.noamcohen48.tap.api.v1.ListCallsRequest
import io.github.noamcohen48.tap.api.v1.UpdateCallRequest
import java.time.Instant
import kotlin.time.Duration
import io.github.noamcohen48.tap.api.v1.PhoneCall as PhoneCallProto

/** `device.data.calls`: the call log. Nothing rings or dials. */
class PhoneCalls internal constructor(
    private val calls: DeviceDataCalls,
) {
    /**
     * Creates a call in the call log and returns it as Android kept it. [time] is the device's own by
     * default, and [name] is saved with the call.
     */
    suspend fun create(
        number: String,
        type: PhoneCallType = PhoneCallType.INCOMING,
        time: Instant? = null,
        duration: Duration = Duration.ZERO,
        name: String = "",
    ): PhoneCall {
        val call = message(number, type, time, duration, name)
        val request = CreateCallRequest.newBuilder().setClientConnectionId(calls.connection).setAttachedDeviceId(calls.attachment).setCall(call)
        return calls.call("create_call") { createCall(request.build()) }.call.toModel()
    }

    /** The call log. */
    suspend fun list(): List<PhoneCall> {
        val request = ListCallsRequest.newBuilder().setClientConnectionId(calls.connection).setAttachedDeviceId(calls.attachment)
        return calls.call("list_calls") { listCalls(request.build()) }.callsList.map { it.toModel() }
    }

    /**
     * Changes [call], which this attachment created, and returns it as Android kept it. What is not given stays as it is on the device now;
     * an empty [name] clears it.
     */
    suspend fun update(
        call: PhoneCall,
        number: String? = null,
        type: PhoneCallType? = null,
        time: Instant? = null,
        duration: Duration? = null,
        name: String? = null,
    ): PhoneCall {
        val changes = message(number, type, time, duration, name)
        val fields = given("number" to number, "type" to type, "time_ms" to time, "duration_s" to duration, "name" to name)
        val request =
            UpdateCallRequest
                .newBuilder()
                .setClientConnectionId(calls.connection)
                .setAttachedDeviceId(calls.attachment)
                .setCall(changes.setId(call.id))
                .addAllFields(fields)
        return calls.call("update_call") { updateCall(request.build()) }.call.toModel()
    }

    /** Deletes [call], which this attachment must have created, before detach does. */
    suspend fun delete(call: PhoneCall) = calls.delete(DeviceDataKind.DEVICE_DATA_KIND_CALL, call.id)

    private fun message(
        number: String?,
        type: PhoneCallType?,
        time: Instant?,
        duration: Duration?,
        name: String?,
    ): PhoneCallProto.Builder =
        PhoneCallProto
            .newBuilder()
            .setNumber(number.orEmpty())
            .setTimeMs(time?.toEpochMilli() ?: 0)
            .setDurationS(duration?.inWholeSeconds ?: 0)
            .setName(name.orEmpty())
            .apply { if (type != null) setType(type.toProto()) }
}
