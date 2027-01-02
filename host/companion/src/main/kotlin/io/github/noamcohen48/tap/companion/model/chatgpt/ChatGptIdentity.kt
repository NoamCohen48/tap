package io.github.noamcohen48.tap.companion.model.chatgpt

import io.github.noamcohen48.tap.companion.model.smallText
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.time.Instant
import java.util.Base64

internal const val OPENAI_ISSUER = "https://auth.openai.com"
internal const val OPENAI_RESOURCE = "https://api.openai.com/v1"

internal data class VerifiedIdentity(val subject: String, val email: String?)

internal suspend fun verifyIdToken(token: String, client: String, nonce: String?): VerifiedIdentity {
    val parts = token.split('.')
    check(parts.size == 3 && token.length <= 32_768) { "OpenAI returned an invalid identity token." }
    val decoder = Base64.getUrlDecoder()
    val header = JSONObject(decoder.decode(parts[0]).decodeToString())
    check(header.optString("alg") == "RS256") { "OpenAI returned an unexpected identity signature." }
    val keys = chatGptHttp.request(Request.Builder().url("$OPENAI_ISSUER/.well-known/jwks.json").build()) { response ->
        check(response.isSuccessful) { "Could not verify the ChatGPT account." }
        JSONObject(requireNotNull(response.body).smallText()).getJSONArray("keys")
    }
    val key = (0 until keys.length()).map(keys::getJSONObject).singleOrNull {
        it.optString("kid") == header.getString("kid") && it.optString("kty") == "RSA" &&
            (it.optString("use", "sig") == "sig")
    } ?: error("OpenAI’s identity key is unavailable.")
    val publicKey = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(
        BigInteger(1, decoder.decode(key.getString("n"))),
        BigInteger(1, decoder.decode(key.getString("e"))),
    ))
    val verified = Signature.getInstance("SHA256withRSA").run {
        initVerify(publicKey)
        update("${parts[0]}.${parts[1]}".encodeToByteArray())
        verify(decoder.decode(parts[2]))
    }
    check(verified) { "OpenAI’s identity signature could not be verified." }
    val claims = JSONObject(decoder.decode(parts[1]).decodeToString())
    val audience = when (val value = claims.get("aud")) {
        is String -> listOf(value)
        is JSONArray -> (0 until value.length()).map(value::getString)
        else -> emptyList()
    }
    check(claims.optString("iss") == OPENAI_ISSUER && client in audience && claims.optLong("exp") > Instant.now().epochSecond &&
        (audience.size == 1 || claims.optString("azp") == client)
    ) { "OpenAI returned identity claims for a different or expired session." }
    if (nonce != null) check(MessageDigest.isEqual(nonce.encodeToByteArray(), claims.optString("nonce").encodeToByteArray())) {
        "The ChatGPT sign-in could not be matched to this attempt."
    }
    val subject = claims.getString("sub").also { check(it.isNotBlank()) }
    return VerifiedIdentity(subject, claims.optString("email").takeIf { it.isNotBlank() && claims.optBoolean("email_verified") })
}
