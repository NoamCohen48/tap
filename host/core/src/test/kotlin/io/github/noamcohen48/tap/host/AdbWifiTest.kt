package io.github.noamcohen48.tap.host

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class AdbWifiTest {
    private val serial = "emulator-5554"

    @Test
    fun `wifi connection sends credentials through stdin of the configured serial specific adb`() =
        runBlocking<Unit> {
            val password = "secret with 'quotes'"
            val child = FakeProcess(stdout = "Connection initiated\n")
            val adb = Adb("configured-adb", ProcessStarter { command ->
                assertEquals(listOf("configured-adb", "-s", "usb-device", "shell", "-T", "sh -s"), command)
                child
            })

            assertTrue(adb.wifi.requestConnection("usb-device", "Lab Wi-Fi", "wpa2", password))

            assertEquals("cmd wifi connect-network 'Lab Wi-Fi' wpa2 ${shellQuote(password)}\n", child.outputStream.toString())
            assertTrue(child.stdinClosed.get())
            val denied = scriptedAdb(
                stdout = "java.lang.SecurityException: Uid 2000 does not have access to connect-network wifi command (or such command doesn't exist)",
                exitCode = 1,
            )
            assertFalse(denied.wifi.requestConnection("emulator-5554", "Lab Wi-Fi", "wpa2", password))
            val failed = scriptedAdb(stdout = "shell error: $password", exitCode = 1)
            val error = assertFailsWith<WifiConnectionIndeterminateException> {
                failed.wifi.requestConnection("usb-device", "Lab Wi-Fi", "wpa2", password)
            }
            assertFalse(password in error.message.orEmpty())
        }
}
