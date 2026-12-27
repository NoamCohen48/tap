package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.NodeFlag
import io.github.noamcohen48.tap.api.v1.SavedWifiNetwork
import io.github.noamcohen48.tap.api.v1.Selector
import io.github.noamcohen48.tap.api.v1.SetText
import io.github.noamcohen48.tap.api.v1.WaitVisible
import io.github.noamcohen48.tap.api.v1.WifiAccessPoint
import io.github.noamcohen48.tap.api.v1.WifiSecurity
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.Nodes
import io.github.noamcohen48.tap.protocol.Selectors
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.TimeSource

/** Wi-Fi inventory, scans and connection changes routed through the attachment's ADB runner. */
class DeviceWifi internal constructor(private val session: DeviceSession) {
    private val adb get() = session.adb
    private val serial get() = session.serial
    private val switches = Mutex()

    /** Android's latest scan results, which can be old. */
    suspend fun accessPoints(): List<WifiAccessPoint> = session.guardAdb {
        session.requireApi(WIFI_API, "Wi-Fi networks")
        readAccessPoints(ADB_TIMEOUT_MS)
    }

    suspend fun savedNetworks(): List<SavedWifiNetwork> = session.guardAdb {
        session.requireApi(WIFI_API, "Wi-Fi networks")
        readSavedNetworks()
    }

    private suspend fun readAccessPoints(timeoutMs: Long): List<WifiAccessPoint> =
        WifiTables.accessPoints(adb.wifi.networks(serial, saved = false, timeoutMs = timeoutMs)) ?: throw unreadable()

    private suspend fun readSavedNetworks(): List<SavedWifiNetwork> =
        WifiTables.savedNetworks(adb.wifi.networks(serial, saved = true, timeoutMs = ADB_TIMEOUT_MS)) ?: throw unreadable()

    private fun unreadable() = DeviceSettingException(serial, "Android did not return a recognized Wi-Fi network list")

    /** Those heard since the request, or null without a wait. */
    suspend fun scan(waitTimeoutMs: Long?): List<WifiAccessPoint>? = session.guardAdb {
        require(waitTimeoutMs == null || waitTimeoutMs in 1..MAX_WAIT_MS) { "Wi-Fi scan wait must be 1 to $MAX_WAIT_MS milliseconds" }
        session.requireApi(WIFI_API, "Wi-Fi scans")
        val requestedAt = TimeSource.Monotonic.markNow()
        adb.wifi.startScan(serial)
        if (waitTimeoutMs == null) return@guardAdb null

        awaitWifi(waitTimeoutMs, "Android did not report fresh Wi-Fi scan results within ${waitTimeoutMs / 1000.0}s") { timeoutMs ->
            // Before the read is a conservative lower bound for when Android calculated the ages.
            val maxAgeMs = requestedAt.elapsedNow().inWholeMilliseconds - 2
            readAccessPoints(timeoutMs).filter { it.hasAgeMs() && it.ageMs < maxAgeMs }.ifEmpty { null }
        }
    }

    /** Select a saved SSID in Settings, or give Android credentials for an open/Personal network. */
    suspend fun connect(ssid: String, security: WifiSecurity?, password: String?, verificationTimeoutMs: Long) {
        require(ssid.encodeToByteArray().size in 1..32 && ssid.none { it.isISOControl() || it == '\u2028' || it == '\u2029' }) {
            "SSID must be printable text between 1 and 32 UTF-8 bytes"
        }
        val shellName = security?.let { requireNotNull(JOINABLE[it]) { "security must be OPEN, OWE, WPA2_PERSONAL or WPA3_PERSONAL" } }
        if (security == WifiSecurity.WIFI_SECURITY_WPA2_PERSONAL || security == WifiSecurity.WIFI_SECURITY_WPA3_PERSONAL) {
            require(!password.isNullOrEmpty() && password.encodeToByteArray().size <= 64 && '\u0000' !in password) {
                "a valid Wi-Fi password is required for WPA2 or WPA3 Personal"
            }
        } else {
            require(password == null) { "a Wi-Fi password applies only to WPA2 or WPA3 Personal" }
        }
        require(verificationTimeoutMs in 1..MAX_WAIT_MS) { "Wi-Fi verification wait must be 1 to $MAX_WAIT_MS milliseconds" }

        switches.withLock {
            session.guardAdb {
                session.requireApi(WIFI_API, "Wi-Fi switching")
                if (overNetwork(serial)) {
                    throw DeviceSettingException(serial, "Wi-Fi switching can disconnect network ADB; use USB ADB or a local emulator")
                }
                val currentStatus = status(ADB_TIMEOUT_MS)
                if (connectedWifiSsid(currentStatus) == ssid) return@guardAdb
                if (WIFI_DISABLED in currentStatus.lineSequence()) {
                    session.conditions.setNetwork(airplaneMode = null, wifi = true, mobileData = null)
                    awaitWifi(ADB_TIMEOUT_MS, "Android did not enable Wi-Fi within 10s") { timeoutMs ->
                        if (WIFI_ENABLED in status(timeoutMs).lineSequence()) Unit else null
                    }
                }
                if (shellName == null) {
                    selectSaved(ssid)
                } else if (!adb.wifi.requestConnection(serial, ssid, shellName, password)) {
                    if (!serial.startsWith("emulator-")) {
                        throw DeviceSettingException(serial, "Android did not permit the Wi-Fi shell join command")
                    }
                    joinInSettings(ssid, password)
                }
                awaitWifi(verificationTimeoutMs, "Android did not verify a connection to the requested Wi-Fi network within ${verificationTimeoutMs / 1000.0}s") { timeoutMs ->
                    if (connectedWifiSsid(status(timeoutMs)) == ssid) Unit else null
                }
            }
        }
    }

    private suspend fun selectSaved(ssid: String) {
        if (readSavedNetworks().none { it.ssid == ssid.trimEnd(' ') }) throw DeviceSettingException(serial, "The requested SSID is absent from Android's saved Wi-Fi networks")
        tapWifiRow(ssid)
    }

    private suspend fun joinInSettings(ssid: String, password: String?) {
        val settingsPackage = tapWifiRow(ssid)
        if (password == null) return // Android joins an open access point when its row is selected.
        val field = Selectors.of(Nodes.allOf(Nodes.androidResource(settingsPackage, "password"), Nodes.flag(NodeFlag.FLAG_EDITABLE)))
        waitForOne(field)
        val text = SetText.newBuilder().setSelector(field).setText(password).setSensitive(true)
        session.client.execute(Command.newBuilder().setSetText(text).build(), timeoutMs = ADB_TIMEOUT_MS)
        val connect = Selectors.of(Nodes.allOf(Nodes.androidResource("android", "button1"), Nodes.packageName(settingsPackage)))
        session.client.execute(Commands.waitState(connect, Nodes.flag(NodeFlag.FLAG_ENABLED)), timeoutMs = ADB_TIMEOUT_MS)
        session.client.execute(Commands.tap(connect), timeoutMs = ADB_TIMEOUT_MS)
    }

    private suspend fun tapWifiRow(ssid: String): String {
        val settingsPackage = adb.wifi.openSettings(serial)
        val selector = Selectors.of(Nodes.allOf(Nodes.text(ssid), Nodes.packageName(settingsPackage)))
        waitForOne(selector)
        session.client.execute(Commands.tap(selector), timeoutMs = ADB_TIMEOUT_MS)
        return settingsPackage
    }

    private suspend fun waitForOne(selector: Selector) {
        val wait = Command.newBuilder().setWaitVisible(WaitVisible.newBuilder().setSelector(selector).setExactlyOne(true)).build()
        session.client.execute(wait, timeoutMs = ADB_TIMEOUT_MS)
    }

    private suspend fun status(timeoutMs: Long): String {
        val output = adb.wifi.status(serial, timeoutMs)
        if (output.lineSequence().none { it == WIFI_ENABLED || it == WIFI_DISABLED }) {
            throw DeviceSettingException(serial, "Android did not return a recognized Wi-Fi status")
        }
        return output
    }

    private suspend fun <T : Any> awaitWifi(timeoutMs: Long, failure: String, poll: suspend (Long) -> T?): T {
        val started = TimeSource.Monotonic.markNow()
        while (true) {
            val remaining = timeoutMs - started.elapsedNow().inWholeMilliseconds
            if (remaining <= 0) throw DeviceSettingException(serial, failure)
            poll(minOf(remaining, ADB_TIMEOUT_MS))?.let { return it }
            delay(minOf(500, (timeoutMs - started.elapsedNow().inWholeMilliseconds).coerceAtLeast(0)))
        }
    }

    companion object {
        const val MAX_WAIT_MS = 120_000L
        internal const val WIFI_API = 30
        private const val ADB_TIMEOUT_MS = 10_000L
        private const val WIFI_ENABLED = "Wifi is enabled"
        private const val WIFI_DISABLED = "Wifi is disabled"

        /** What `cmd wifi connect-network` calls each security type it can join with. */
        private val JOINABLE =
            mapOf(
                WifiSecurity.WIFI_SECURITY_OPEN to "open",
                WifiSecurity.WIFI_SECURITY_OWE to "owe",
                WifiSecurity.WIFI_SECURITY_WPA2_PERSONAL to "wpa2",
                WifiSecurity.WIFI_SECURITY_WPA3_PERSONAL to "wpa3",
            )
    }
}

private val connectedSsid = Regex("""^Wifi is connected to "(.*)"$""")
// Match the surrounding WifiInfo fields as well. An SSID can contain a literal "IsPrimary: 1".
private val primaryFlag = Regex(""", IsPrimary: ([01]), Trusted: (?:true|false), Restricted: (?:true|false)\b""")

internal fun connectedWifiSsid(status: String): String? {
    val lines = status.lines()
    val connections = lines.mapIndexedNotNull { index, line ->
        val ssid = connectedSsid.matchEntire(line)?.groupValues?.get(1) ?: return@mapIndexedNotNull null
        val info = lines.getOrNull(index + 1)?.takeIf { it.startsWith("WifiInfo:") }.orEmpty()
        ssid to primaryFlag.find(info)?.groupValues?.get(1)
    }
    return connections.singleOrNull { it.second == "1" }?.first
        ?: connections.singleOrNull()?.takeIf { it.second == null }?.first
}
