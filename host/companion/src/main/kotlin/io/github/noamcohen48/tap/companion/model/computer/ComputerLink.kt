package io.github.noamcohen48.tap.companion.model.computer

import io.github.noamcohen48.tap.companion.model.ModelHttp
import io.github.noamcohen48.tap.companion.model.ProviderFailure
import io.github.noamcohen48.tap.companion.model.base64Url
import io.github.noamcohen48.tap.companion.model.smallText
import io.github.noamcohen48.tap.companion.randomBytes
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject

/** The computer no longer has the conversation. */
internal class ConversationLost : IllegalStateException("Your computer lost the conversation. Say it again.")

/** Requests to one computer that runs `tap-companion`. */
internal class ComputerLink(private val address: HttpUrl, private val key: String, trust: OneCertificate) {
    constructor(address: String, key: String, certificate: String) : this(address.toHttpUrl(), key, OneCertificate(certificate))

    private val http = ModelHttp("computer", UNREACHABLE) { trust.use(this) }

    suspend fun offer() = ComputerOffer(send("GET", "v1/models"))

    /** The computer removes this phone, whose key then no longer works. */
    suspend fun leave() = send("DELETE", "v1/phone")

    suspend fun send(method: String, path: String, body: JSONObject? = null): JSONObject {
        val request = Request.Builder().url(address.newBuilder().addPathSegments(path).build())
            .method(method, body?.toString()?.toRequestBody(JSON))
        if (key.isNotEmpty()) request.header("Authorization", "Bearer $key")
        return http.request(request.build()) { response ->
            val answer = try {
                JSONObject(requireNotNull(response.body).smallText(1024 * 1024))
            } catch (failure: JSONException) {
                throw ProviderFailure(STRANGER, failure)
            }
            when (response.code) {
                200 -> answer
                401 -> throw ProviderFailure("Your computer does not know this phone. Add it again.")
                403 -> throw ProviderFailure("The code is not right. Use the one your computer shows now.")
                410 -> throw ConversationLost()
                else -> throw ProviderFailure(answer.optString("error").ifBlank { STRANGER })
            }
        }
    }

    companion object {
        private val JSON = "application/json".toMediaType()
        private const val UNREACHABLE = "I couldn’t reach your computer. Check that it is on, runs tap-companion, and is in the same network."
        private const val STRANGER = "Something else answered at that address. Check it on your computer."
        const val PORT = 8765

        fun address(typed: String): HttpUrl {
            val place = typed.trim().substringAfter("://").trimEnd('/')
            val address = "https://$place".toHttpUrlOrNull()
            check(address != null && place.isNotEmpty()) { "Enter the address your computer shows, such as 192.168.1.5." }
            return if (Regex(":\\d+$").containsMatchIn(place.substringAfterLast(']'))) address else address.newBuilder().port(PORT).build()
        }

        /** The key for this phone, which the computer lists as [name], and the certificate's hash, after each side proved that it knows the [code]. */
        suspend fun pair(address: HttpUrl, code: String, name: String): Pair<String, String> {
            val any = OneCertificate(null)
            try {
                ComputerLink(address, "", any).offer()
            } catch (failure: ProviderFailure) {
                if (any.seen == null) throw failure // Else it only said that it does not know this phone.
            }
            val certificate = checkNotNull(any.seen)
            val nonce = randomBytes().base64Url()
            val answer = ComputerLink(address, "", OneCertificate(certificate)).send("POST", "v1/pair",
                JSONObject().put("name", name).put("nonce", nonce).put("proof", proof(code, "phone", certificate, nonce)))
            check(answer.optString("proof") == proof(code, "computer", certificate, nonce)) { STRANGER }
            return answer.getString("key") to certificate
        }
    }
}
