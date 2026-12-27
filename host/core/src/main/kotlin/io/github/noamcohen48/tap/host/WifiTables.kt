package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.SavedWifiNetwork
import io.github.noamcohen48.tap.api.v1.WifiAccessPoint
import io.github.noamcohen48.tap.api.v1.WifiSecurity

/**
 * Reads the two tables `cmd wifi` prints (Android 11 to 16 print the same columns). An SSID can hold spaces and
 * brackets, so it is taken by its column and never by the words around it. Null when the output is no such table.
 */
internal object WifiTables {
    /** `list-scan-results`: `"  %17s  %9d  %18s   %7s    %-32s  %s"`, from ScanResultUtil.dumpScanResults. */
    fun accessPoints(output: String): List<WifiAccessPoint>? =
        rows(output, "No scan results", "BSSID") { line ->
            accessPoint.matchEntire(line)?.destructured?.let { (bssid, frequency, signal, age, rest) ->
                val (ssid, flags) = ssidAndRest(rest, gap = 2)
                WifiAccessPoint
                    .newBuilder()
                    .setSsid(ssid)
                    .setBssid(bssid)
                    .setFrequencyMhz(frequency.toInt())
                    .setSignalDbm(signal.toInt())
                    .addAllSecurity(offered(flags))
                    .setCapabilities(flags)
                    .apply { age.replace(',', '.').toDoubleOrNull()?.let { ageMs = Math.round(it * 1000) } }
                    .build()
            }
        }

    /** `list-networks`: `"%-12d %-32s %-4s"`, from WifiShellCommand. */
    fun savedNetworks(output: String): List<SavedWifiNetwork>? =
        rows(output, "No networks", "Network Id") { line ->
            val id = line.take(ID_WIDTH).trim().toIntOrNull() ?: return@rows null
            val (ssid, security) = ssidAndRest(line.drop(ID_WIDTH + 1), gap = 1)
            SavedWifiNetwork.newBuilder().setNetworkId(id).setSsid(ssid).addAllSecurity(configured(security)).build()
        }

    private fun <T> rows(output: String, none: String, header: String, row: (String) -> T?): List<T>? {
        val lines = output.lines().filter { it.isNotBlank() }
        if (lines.firstOrNull()?.trim() == none) return emptyList()
        val start = lines.indexOfFirst { it.trimStart().startsWith(header) }
        if (start < 0) return null
        val rows = lines.drop(start + 1)
        return rows.mapNotNull(row).takeIf { it.isNotEmpty() || rows.isEmpty() }
    }

    /** The SSID, padded to 32 columns, and what follows it. One that is not text is printed longer, without spaces. */
    private fun ssidAndRest(text: String, gap: Int): Pair<String, String> {
        val end = if (text.length <= SSID_WIDTH) text.length else text.indexOf(' ', SSID_WIDTH).let { if (it < 0) text.length else it }
        return text.take(end).trimEnd(' ') to text.drop(end + gap).trim()
    }

    /** From an access point's capabilities, such as `[WPA2-PSK-CCMP][RSN-PSK+SAE-CCMP][ESS][MFPC]`. */
    private fun offered(capabilities: String): Set<WifiSecurity> {
        val flags = capabilities.split('[', ']').filter { it.isNotBlank() }
        val found =
            sortedSetOf<WifiSecurity>().apply {
                for (flag in flags) {
                    // Android's own name for an open network that also offers Enhanced Open.
                    if ("OWE_TRANSITION" in flag) add(WifiSecurity.WIFI_SECURITY_OPEN)
                    if ("OWE" in flag) add(WifiSecurity.WIFI_SECURITY_OWE)
                    if ("WEP" in flag) add(WifiSecurity.WIFI_SECURITY_WEP)
                    if ("PSK" in flag && "WAPI" !in flag) add(WifiSecurity.WIFI_SECURITY_WPA2_PERSONAL)
                    if ("SAE" in flag) add(WifiSecurity.WIFI_SECURITY_WPA3_PERSONAL)
                    if ("EAP" in flag) add(WifiSecurity.WIFI_SECURITY_ENTERPRISE)
                }
            }
        val protected = flags.any { flag -> listOf("WPA", "RSN", "WAPI", "DPP").any { it in flag } }
        return found.ifEmpty { setOf(if (protected) WifiSecurity.WIFI_SECURITY_OTHER else WifiSecurity.WIFI_SECURITY_OPEN) }
    }

    /** From WifiConfiguration.getSecurityTypeName, joined by `/`; `^` marks one Android added by itself. Android 11 has its own words. */
    private fun configured(names: String): Set<WifiSecurity> =
        names.replace("r1/r2", "r1").split('/').filter { it.isNotBlank() }.map { configuredName(it.trim().removeSuffix("^").lowercase()) }.toSortedSet()

    private fun configuredName(name: String): WifiSecurity =
        when {
            name == "open" -> WifiSecurity.WIFI_SECURITY_OPEN
            name == "owe" -> WifiSecurity.WIFI_SECURITY_OWE
            name == "wep" -> WifiSecurity.WIFI_SECURITY_WEP
            name == "wpa2" || name == "wpa2-psk" -> WifiSecurity.WIFI_SECURITY_WPA2_PERSONAL
            name == "wpa3" || name == "wpa3-sae" -> WifiSecurity.WIFI_SECURITY_WPA3_PERSONAL
            name == "eap" || "enterprise" in name || name.startsWith("passpoint") -> WifiSecurity.WIFI_SECURITY_ENTERPRISE
            else -> WifiSecurity.WIFI_SECURITY_OTHER
        }

    private const val ID_WIDTH = 12
    private const val SSID_WIDTH = 32

    /** The signal can be followed by that of each radio chain, `-50(0:-51/1:-52)`, and the age can be unknown, `___?___`. */
    private val accessPoint =
        Regex("""^\s*((?:[0-9a-fA-F]{2}:){5}[0-9a-fA-F]{2})\s+(\d+)\s+(-?\d+)(?:\([^)]*\))?\s+(\d+[.,]\d+|>\d+[.,]\d+|_+\?_+) {4}(.*)$""")
}
