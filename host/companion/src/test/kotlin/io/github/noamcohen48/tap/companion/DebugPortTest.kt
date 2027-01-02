package io.github.noamcohen48.tap.companion

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket

class DebugPortTest {
    private val closed = listen().use { it.localPort }

    @Test
    fun waitsForALivePortAfterAStaleOne() = runBlocking<Unit> {
        listen().use { server ->
            val announced = Channel<Int>(Channel.UNLIMITED)
            announced.send(closed)
            launch { delay(200); announced.send(server.localPort) }
            assertEquals(server.localPort, firstOpenPort(announced, 5_000))
        }
    }

    @Test
    fun givesUpWhenOnlyAStalePortIsAnnounced() = runBlocking<Unit> {
        val announced = Channel<Int>(Channel.UNLIMITED)
        announced.send(closed)
        assertNull(firstOpenPort(announced, 300))
    }

    private fun listen() = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
}
