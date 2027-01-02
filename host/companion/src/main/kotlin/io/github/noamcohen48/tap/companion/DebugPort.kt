package io.github.noamcohen48.tap.companion

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

/**
 * The first of the [announced] ports that something answers on, or null when none does in time. Android
 * can still announce the port Wireless debugging had before it was last turned off.
 */
internal suspend fun firstOpenPort(announced: ReceiveChannel<Int>, timeoutMs: Long): Int? = withTimeoutOrNull(timeoutMs) {
    for (port in announced) {
        if (answers(port)) return@withTimeoutOrNull port
        TapLog.add("phone", "Nothing answers on the announced port $port")
    }
    null
}

internal suspend fun answers(port: Int): Boolean = withContext(Dispatchers.IO) {
    try {
        Socket().use { it.connect(InetSocketAddress(LOCALHOST, port), 500) }
        true
    } catch (_: IOException) {
        false
    }
}
