package io.github.noamcohen48.tap.host

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DeviceWifiTest {
    @Test
    fun `status matches the primary wifi network only`() {
        val wifi = """
            Wifi is enabled
            Wifi is connected to "Secondary"
            WifiInfo: SSID: "Secondary", IsPrimary: 0, Trusted: true, Restricted: false
            Wifi is connected to "Lab Wi-Fi"
            WifiInfo: SSID: "Lab Wi-Fi", IsPrimary: 1, Trusted: true, Restricted: false
        """.trimIndent()
        assertEquals("Lab Wi-Fi", connectedWifiSsid(wifi))
        assertNull(connectedWifiSsid(wifi.substringBefore("\nWifi is connected to \"Lab Wi-Fi\"")))
        assertEquals("Lab Wi-Fi", connectedWifiSsid("Wifi is enabled\nWifi is connected to \"Lab Wi-Fi\""))
    }
}
