package io.github.noamcohen48.tap.asktap

import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.asktap.control.PhoneControl
import io.github.noamcohen48.tap.asktap.control.PhoneDriver
import io.github.noamcohen48.tap.host.DriverClient
import io.github.noamcohen48.tap.host.RemoteCommandException
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.Nodes
import io.github.noamcohen48.tap.protocol.Selectors
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal suspend fun runSettingsCheck(phone: PhoneControl) = phone.use { driver ->
    driver.openSettings()
    driver.execute(Commands.waitAppVisible(SETTINGS_PACKAGE), 5_000)
    val texts = withTimeoutOrNull(8_000) {
        var found = textsInSettings(driver)
        while (found == 0) {
            delay(250)
            found = textsInSettings(driver)
        }
        found
    } ?: 0
    TapLog.add("phone", "Read $texts texts in Settings")
    check(texts > 0) { "Tap opened Settings but could not read the screen." }
}

/** Any text will do: each maker names and orders its settings differently. None while the page is still loading. */
private suspend fun textsInSettings(driver: PhoneDriver): Int = try {
    driver.execute(Commands.snapshots(Selectors.of(Nodes.packageName(SETTINGS_PACKAGE))), 3_000)
        .snapshots.elementsList.count { it.text.isNotBlank() }
} catch (changed: RemoteCommandException) {
    if (changed.code != ErrorCode.ERR_STALE_BEFORE_INPUT) throw changed
    0
}

internal suspend fun <T> WirelessHost.withDriver(wait: Boolean = false, block: suspend (PhoneDriver) -> T): T =
    withBridge(wait) { bridge ->
        val launch = DriverLaunch()
        try {
            bridge.startDriver(launch)
            val driver = DriverClient.connect(ASK_TAP_DRIVER_PORT, launch.id, 1, launch.secret)
            try {
                block(WirelessDriver(bridge, driver))
            } finally {
                driver.close()
            }
        } finally {
            launch.secret.fill(0)
            withContext(NonCancellable) {
                runCatching { bridge.stopDriver() }.onFailure { bridge.close() }
            }
        }
    }

/** The driver of this APK, started through [bridge]. */
private class WirelessDriver(private val bridge: ShellBridge, private val client: DriverClient) : PhoneDriver {
    override suspend fun execute(command: Command, timeoutMs: Long) = client.execute(command, timeoutMs)
    override fun openApp(launcher: String) = bridge.openApp(launcher)
    override fun openSettings() = bridge.openSettings()
}

internal const val SETTINGS_PACKAGE = "com.android.settings"
