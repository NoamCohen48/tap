package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.WifiSecurity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class WifiTablesTest {
    /** As ScanResultUtil.dumpScanResults formats a row. */
    private fun row(bssid: String, signal: String, age: String, ssid: String, flags: String) =
        String.format("  %17s  %9d  %18s   %7s    %-32s  %s", bssid, 2437, signal, age, ssid, flags)

    private fun scan(vararg rows: String) =
        WifiTables.accessPoints("    BSSID              Frequency      RSSI           Age(sec)     SSID                                 Flags\n" + rows.joinToString("\n") + "\n")

    /** As WifiShellCommand formats `list-networks`. */
    private fun saved(vararg rows: Triple<Int, String, String>) =
        WifiTables.savedNetworks("Network Id      SSID                         Security type\n" + rows.joinToString("\n") { String.format("%-12d %-32s %-4s", it.first, it.second, it.third) })

    @Test
    fun `an access point is read by its columns, whatever its name holds`() {
        val (lab, hidden, odd) =
            checkNotNull(
                scan(
                    row("02:15:b2:00:00:01", "-50(0:-51/1:-52)", "0,250", "Lab  Wi-Fi [ESS]", "[WPA2-PSK-CCMP][RSN-PSK+SAE-CCMP][ESS][MFPC]"),
                    row("02:15:b2:00:00:02", "-51      ", ">1000.0", "", "[ESS]"),
                    row("02:15:b2:00:00:03", "-52      ", "___?___", " " + "x".repeat(31), "[RSN-OWE_TRANSITION-CCMP][ESS]"),
                ),
            )
        assertEquals("Lab  Wi-Fi [ESS]", lab.ssid)
        assertEquals(listOf("02:15:b2:00:00:01", 2437, -50, 250L), listOf(lab.bssid, lab.frequencyMhz, lab.signalDbm, lab.ageMs))
        assertEquals(listOf(WifiSecurity.WIFI_SECURITY_WPA2_PERSONAL, WifiSecurity.WIFI_SECURITY_WPA3_PERSONAL), lab.securityList)
        assertEquals("[WPA2-PSK-CCMP][RSN-PSK+SAE-CCMP][ESS][MFPC]", lab.capabilities)
        assertEquals("" to listOf(WifiSecurity.WIFI_SECURITY_OPEN), hidden.ssid to hidden.securityList)
        assertFalse(hidden.hasAgeMs() || odd.hasAgeMs())
        assertEquals(" " + "x".repeat(31), odd.ssid)
        assertEquals(listOf(WifiSecurity.WIFI_SECURITY_OPEN, WifiSecurity.WIFI_SECURITY_OWE), odd.securityList)
    }

    @Test
    fun `other kinds of protection are never called open`() {
        val kinds = listOf("[WEP][ESS]", "[RSN-EAP-SHA256-CCMP][ESS]", "[WAPI-WAPI-PSK-SMS4][ESS]", "[RSN-?][ESS]")
        val read = kinds.map { checkNotNull(scan(row("02:15:b2:00:00:01", "-50", "0.250", "a", it))).single().securityList.single() }
        assertEquals(
            listOf(WifiSecurity.WIFI_SECURITY_WEP, WifiSecurity.WIFI_SECURITY_ENTERPRISE, WifiSecurity.WIFI_SECURITY_OTHER, WifiSecurity.WIFI_SECURITY_OTHER),
            read,
        )
    }

    @Test
    fun `saved networks keep names with spaces next to security types with spaces`() {
        val networks =
            checkNotNull(
                saved(
                    Triple(0, "Lab Wi-Fi", "wpa2-psk/wpa3-sae^"),
                    Triple(12, "Office", "wpa2-enterprise/wpa3 enterprise 192-bit"),
                    Triple(3, "Train", "passpoint r1/r2"),
                    Triple(4, "Cafe", "open/owe^"),
                    Triple(5, "Old", "null"),
                ),
            )
        assertEquals(listOf(0 to "Lab Wi-Fi", 12 to "Office", 3 to "Train", 4 to "Cafe", 5 to "Old"), networks.map { it.networkId to it.ssid })
        assertEquals(
            listOf(
                listOf(WifiSecurity.WIFI_SECURITY_WPA2_PERSONAL, WifiSecurity.WIFI_SECURITY_WPA3_PERSONAL),
                listOf(WifiSecurity.WIFI_SECURITY_ENTERPRISE),
                listOf(WifiSecurity.WIFI_SECURITY_ENTERPRISE),
                listOf(WifiSecurity.WIFI_SECURITY_OPEN, WifiSecurity.WIFI_SECURITY_OWE),
                listOf(WifiSecurity.WIFI_SECURITY_OTHER),
            ),
            networks.map { it.securityList },
        )
    }

    @Test
    fun `an empty list is empty and output that is no list is refused`() {
        assertEquals(emptyList(), WifiTables.accessPoints("No scan results\n"))
        assertEquals(emptyList(), WifiTables.savedNetworks("No networks\n"))
        assertNull(WifiTables.accessPoints("cmd: Can't find service: wifi"))
        assertNull(WifiTables.savedNetworks(""))
        assertNull(scan("a row of another shape"))
    }
}
