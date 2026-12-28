package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.CreateTextMessageRequest
import io.github.noamcohen48.tap.api.v1.DeviceDataKind
import io.github.noamcohen48.tap.api.v1.ListTextMessagesRequest
import io.github.noamcohen48.tap.api.v1.UpdateTextMessageRequest
import java.time.Instant
import io.github.noamcohen48.tap.api.v1.TextMessage as TextMessageProto

/**
 * `device.data.messages`: the text messages (SMS) of all conversations and folders. They are in the
 * message store only: nothing is sent, no notification is shown, and an app that waits for a message
 * to arrive is not told. For that, use [EmulatorAction.SMS_INCOMING].
 */
class TextMessages internal constructor(
    private val calls: DeviceDataCalls,
) {
    /**
     * Creates a message from [address], or to it for [TextMessageFolder.SENT], and returns it as
     * Android kept it. [time] is the device's own by default.
     */
    suspend fun create(
        address: String,
        body: String,
        folder: TextMessageFolder = TextMessageFolder.INBOX,
        time: Instant? = null,
        read: Boolean = false,
    ): TextMessage {
        val message = message(body, time, read).setAddress(address).setFolder(folder.toProto())
        val request = CreateTextMessageRequest.newBuilder().setClientConnectionId(calls.connection).setAttachedDeviceId(calls.attachment).setMessage(message)
        return calls.call("create_text_message") { createTextMessage(request.build()) }.message.toModel()
    }

    /** The text messages of all conversations and folders. */
    suspend fun list(): List<TextMessage> {
        val request = ListTextMessagesRequest.newBuilder().setClientConnectionId(calls.connection).setAttachedDeviceId(calls.attachment)
        return calls.call("list_text_messages") { listTextMessages(request.build()) }.messagesList.map { it.toModel() }
    }

    /**
     * Changes [message], which this attachment created, and returns it as Android kept it.
     * What is not given stays as it is on the device now. It stays in its conversation and folder.
     */
    suspend fun update(
        message: TextMessage,
        body: String? = null,
        time: Instant? = null,
        read: Boolean? = null,
    ): TextMessage {
        val changes = message(body, time, read)
        val fields = given("body" to body, "time_ms" to time, "read" to read)
        val request =
            UpdateTextMessageRequest
                .newBuilder()
                .setClientConnectionId(calls.connection)
                .setAttachedDeviceId(calls.attachment)
                .setMessage(changes.setId(message.id))
                .addAllFields(fields)
        return calls.call("update_text_message") { updateTextMessage(request.build()) }.message.toModel()
    }

    /** Deletes [message], which this attachment must have created, before detach does. */
    suspend fun delete(message: TextMessage) = calls.delete(DeviceDataKind.DEVICE_DATA_KIND_TEXT_MESSAGE, message.id)

    private fun message(
        body: String?,
        time: Instant?,
        read: Boolean?,
    ): TextMessageProto.Builder = TextMessageProto.newBuilder().setBody(body.orEmpty()).setTimeMs(time?.toEpochMilli() ?: 0).setRead(read ?: false)
}
