package io.github.noamcohen48.tap.companion

import io.github.noamcohen48.tap.companion.model.custom.serverAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerAddressTest {
    @Test
    fun whatPeopleTypeBecomesABaseAddress() {
        assertEquals("https://example.com/v1", serverAddress(" example.com ").toString())
        assertEquals("https://example.com/api/v1", serverAddress("https://example.com/api/v1/chat/completions").toString())
        assertEquals("http://192.168.1.5:11434/v1", serverAddress("192.168.1.5:11434").toString())
        assertEquals("http://my-pc/v1", serverAddress("my-pc").toString())
        assertEquals("http://[fd00::1]:8080/v1", serverAddress("http://[fd00::1]:8080/").toString())
    }

    @Test
    fun onlyTheOwnNetworkWorksWithoutEncryption() {
        for (near in listOf("localhost", "10.0.2.2", "172.20.0.1", "100.101.1.1", "pc.local", "pc.tail1.ts.net")) serverAddress("http://$near:1")
        for (far in listOf("example.com", "8.8.8.8", "172.32.0.1", "100.128.0.1", "192.169.1.1")) {
            assertTrue(far, "https" in runCatching { serverAddress("http://$far/v1") }.exceptionOrNull()?.message.orEmpty())
        }
        assertTrue(runCatching { serverAddress("not an address") }.isFailure)
    }
}
