package io.github.noamcohen48.tap.companion.model.custom

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * The base address from what the person typed, such as `https://example.com/v1`.
 * Without encryption only within the person's own network, since the key and the screen text go there.
 */
internal fun serverAddress(typed: String): HttpUrl {
    val text = typed.trim()
    val guess = (if ("://" in text) text else "https://$text").toHttpUrlOrNull()
    val address = checkNotNull(guess) { "That is not a web address. Use one like https://example.com/v1." }
    val near = isOwnNetwork(address.host)
    check(address.isHttps || near) { "Use an address that starts with https. Without it, others could read your key and your requests." }
    val path = address.encodedPath.trimEnd('/').removeSuffix("/chat/completions").trimEnd('/')
    return address.newBuilder()
        .scheme(if ("://" !in text && near) "http" else address.scheme)
        .apply { if ("://" !in text && near && address.port == 443 && ":443" !in text) port(80) }
        .encodedPath(path.ifEmpty { "/v1" }).query(null).fragment(null).build()
}

/** This phone, the home network, or a private network such as Tailscale. */
internal fun isOwnNetwork(host: String): Boolean {
    if (':' in host) return host == "::1" || Regex("f[cd][0-9a-f]{2}:.*|fe[89ab][0-9a-f]:.*").matches(host)
    val parts = host.split('.').map { it.toIntOrNull() }
    if (parts.size == 4 && parts.all { it != null }) {
        val (first, second) = parts.map { it!! }
        return when (first) {
            10, 127 -> true
            172 -> second in 16..31
            192 -> second == 168
            169 -> second == 254
            100 -> second in 64..127
            else -> false
        }
    }
    return '.' !in host || listOf(".local", ".lan", ".home.arpa", ".ts.net").any(host::endsWith)
}
