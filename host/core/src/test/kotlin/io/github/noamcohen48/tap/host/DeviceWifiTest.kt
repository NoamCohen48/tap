package io.github.noamcohen48.tap.host

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DeviceWifiTest {
    @Test
    fun `scan ages exclude cached and unknown rows and accept radio chain output`() {
        val header = "BSSID Frequency RSSI Age(sec) SSID Flags"
        val fresh = "02:15:b2:00:00:01 2437 -50(0:-51/1:-52) 0,250 Lab Wi-Fi [ESS]"
        val output = "$header\n02:15:b2:00:00:02 2437 -51 4.123 Cached [ESS]\n$fresh\n02:15:b2:00:00:03 2437 -52 ___?___ Unknown [ESS]"
        assertEquals("$header\n$fresh", freshWifiNetworks(output, 0.3))
        assertNull(freshWifiNetworks(output, 0.25))
        assertNull(freshWifiNetworks("No scan results", 10.0))
    }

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
