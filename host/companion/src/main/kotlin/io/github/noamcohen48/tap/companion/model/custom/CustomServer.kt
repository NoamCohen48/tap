package io.github.noamcohen48.tap.companion.model.custom

import io.github.noamcohen48.tap.companion.model.ChatModel
import io.github.noamcohen48.tap.companion.model.ModelHttp
import io.github.noamcohen48.tap.companion.model.ProviderFailure
import io.github.noamcohen48.tap.companion.model.smallText
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject

/** One server that has OpenAI's chat completions, as most model servers and services do. */
internal class CustomServer(private val address: String, private val key: String) {
    suspend fun models(): List<ChatModel> = send("models", null) { response ->
        val data = JSONObject(text(response, 4L * 1024 * 1024)).optJSONArray("data")
        (0 until (data?.length() ?: 0)).mapNotNull { data!!.optJSONObject(it)?.optString("id")?.ifBlank { null } }
            .distinct().map { ChatModel(it, it.removePrefix("models/")) }
    }

    /** The assistant's message. */
    suspend fun complete(body: JSONObject): JSONObject = send("chat/completions", body) { response ->
        JSONObject(text(response, 1024 * 1024)).optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
            ?: throw ProviderFailure("The server sent something that is not a chat answer. Check its address.")
    }

    private suspend fun <T> send(path: String, body: JSONObject?, read: (Response) -> T): T {
        val request = Request.Builder().url(address.toHttpUrl().newBuilder().addPathSegments(path).build())
        if (key.isNotEmpty()) request.header("Authorization", "Bearer $key")
        body?.let { request.post(it.toString().toRequestBody(JSON)) }
        return http.request(request.build()) { response ->
            if (!response.isSuccessful) throw ProviderFailure(refusal(response.code))
            try {
                read(response)
            } catch (failure: org.json.JSONException) {
                throw ProviderFailure("The server sent something that is not a chat answer. Check its address.", failure)
            }
        }
    }

    private fun text(response: Response, limit: Long) = requireNotNull(response.body).smallText(limit)

    private companion object {
        val JSON = "application/json".toMediaType()

        /** A model on a home computer can take minutes for the first answer. */
        val http = ModelHttp("custom", "I couldn’t reach your server. Check its address, and that it is running.", seconds = 180)

        fun refusal(status: Int) = when (status) {
            401, 403 -> "The server did not accept the API key."
            402 -> "The server asks for payment before it answers."
            404 -> "The server does not know that address or model."
            429 -> "The server’s usage limit is reached for now."
            in 500..599 -> "The server is not available right now. Try again in a moment."
            else -> "The server did not accept the request (HTTP $status)."
        }
    }
}
