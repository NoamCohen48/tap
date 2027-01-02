package io.github.noamcohen48.tap.companion

import io.github.noamcohen48.tap.companion.model.computer.ComputerLink
import io.github.noamcohen48.tap.companion.model.computer.proof
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ComputerPairingTest {
    /** The value is from `tap_companion.identity.proof`, whose test has the same one. */
    @Test
    fun theProofIsTheOneTheComputerExpects() {
        assertEquals("NjDMGuRx06-mW7k6b7zi-saJjGjxl3djuMXw7lNKd5Y", proof("k7qf 9m2x", "phone", "certificate", "nonce", rounds = 1_000))
    }

    @Test
    fun theUsualPortNeedsNoTyping() {
        assertEquals("https://192.168.1.5:8765/", ComputerLink.address(" 192.168.1.5 ").toString())
        assertEquals("https://my-pc.local:9000/", ComputerLink.address("https://my-pc.local:9000/").toString())
        assertEquals("https://[fd00::1]:8765/", ComputerLink.address("[fd00::1]").toString())
        assertTrue(runCatching { ComputerLink.address("") }.isFailure)
    }
}
