package io.github.noamcohen48.tap.companion.model

import io.github.noamcohen48.tap.companion.LOCALHOST
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.BufferedInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest

internal class LocalOAuthCallback : AutoCloseable {
    private val server = ServerSocket(0, 4, InetAddress.getByName(LOCALHOST)).apply { soTimeout = 750 }
    val redirectUri = "http://$LOCALHOST:${server.localPort}/auth/callback"

    suspend fun await(state: String): Map<String, String> {
        while (true) {
            currentCoroutineContext().ensureActive()
            val socket = try {
                server.accept()
            } catch (_: SocketTimeoutException) {
                continue
            }
            socket.use {
                it.soTimeout = 1_200
                val input = BufferedInputStream(it.getInputStream())
                val query = try {
                    readRequest(input)
                } catch (_: Exception) {
                    null
                }
                val returnedState = query?.get("state")?.encodeToByteArray() ?: byteArrayOf()
                val valid = query != null && MessageDigest.isEqual(state.encodeToByteArray(), returnedState)
                val message = when {
                    !valid -> "This sign-in request is invalid. Return to Tap Companion."
                    query.containsKey("error") -> "Sign-in did not complete. Return to Tap Companion."
                    else -> "Return to Tap Companion to finish signing in."
                }
                val status = if (valid) "200 OK" else "400 Bad Request"
                runCatching {
                    it.getOutputStream().write(
                        ("HTTP/1.1 $status\r\nContent-Type: text/plain; charset=utf-8\r\n" +
                            "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n" +
                            "Content-Length: ${message.encodeToByteArray().size}\r\n\r\n$message").encodeToByteArray(),
                    )
                }
                if (valid) return requireNotNull(query)
            }
        }
    }

    private fun readRequest(input: BufferedInputStream): Map<String, String>? {
        val request = line(input, 4_096).split(' ')
        if (request.size != 3 || request[0] != "GET" || !request[1].startsWith("/auth/callback?")) return null
        var remaining = 16_384
        while (true) {
            val header = line(input, remaining)
            if (header.isEmpty()) break
            remaining -= header.length + 2
        }
        val raw = URI.create(request[1]).rawQuery ?: return null
        val parameters = mutableMapOf<String, String>()
        for (entry in raw.split('&')) {
            val pair = entry.split('=', limit = 2)
            if (pair.size != 2) return null
            val name = URLDecoder.decode(pair[0], "UTF-8")
            if (parameters.put(name, URLDecoder.decode(pair[1], "UTF-8")) != null) return null
        }
        return parameters
    }

    private fun line(input: BufferedInputStream, limit: Int): String {
        val content = StringBuilder()
        repeat(limit.coerceAtLeast(0)) {
            val byte = input.read()
            if (byte == -1) throw IOException("Incomplete callback.")
            if (byte == 10) return content.toString().trimEnd('\r')
            content.append(byte.toChar())
        }
        throw IOException("Callback line too long.")
    }

    override fun close() = server.close()
}
