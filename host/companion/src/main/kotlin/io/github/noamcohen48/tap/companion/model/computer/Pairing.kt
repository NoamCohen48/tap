package io.github.noamcohen48.tap.companion.model.computer

import io.github.noamcohen48.tap.companion.model.base64Url
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient

/**
 * Proves that a side knows the code from the computer's terminal and means this [certificate]. Somebody in
 * between shows another certificate, so the proof does not fit there. Slow, so the code cannot be found from it.
 */
internal fun proof(code: String, side: String, certificate: String, nonce: String, rounds: Int = 600_000): String {
    val plain = code.uppercase().filter { it in "ABCDEFGHJKMNPQRSTUVWXYZ23456789" }
    check(plain.isNotEmpty()) { "Enter the code the computer shows." }
    val spec = PBEKeySpec(plain.toCharArray(), "ask-tap $side $certificate $nonce".encodeToByteArray(), rounds, 256)
    return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded.base64Url()
}

/**
 * The computer's certificate has no authority behind it, so it is known by its hash: the [expected] one, or
 * while pairing any, which [seen] then tells and the proof confirms before anything private is sent.
 */
internal class OneCertificate(private val expected: String?) : X509TrustManager {
    @Volatile var seen: String? = null
        private set

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        val hash = MessageDigest.getInstance("SHA-256").digest(chain.first().encoded).base64Url()
        seen = hash
        if (expected != null && hash != expected) throw CertificateException("This is not the computer that was paired.")
    }

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException("Not a server.")
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    fun use(client: OkHttpClient.Builder) {
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(this@OneCertificate), null) }
        // The hash says which computer it is. Its address can change, and is not in the certificate.
        client.sslSocketFactory(tls.socketFactory, this).hostnameVerifier { _, _ -> true }
    }
}
