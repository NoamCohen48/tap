package io.github.noamcohen48.tap.companion

import io.github.noamcohen48.tap.host.DriverClient
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.Nodes
import io.github.noamcohen48.tap.protocol.Selectors
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal suspend fun runSettingsCheck(host: WirelessHost) = host.withDriver { bridge, driver ->
    bridge.openSettings()
    driver.execute(Commands.waitAppVisible(SETTINGS_PACKAGE), 5_000)
    // Any text will do: each maker names and orders its settings differently.
    val texts = driver.execute(Commands.snapshots(Selectors.of(Nodes.packageName(SETTINGS_PACKAGE))), 3_000)
        .snapshots.elementsList.count { it.text.isNotBlank() }
    TapLog.add("phone", "Read $texts texts in Settings")
    check(texts > 0) { "Tap opened Settings but could not read the screen." }
}

internal suspend fun <T> WirelessHost.withDriver(wait: Boolean = false, block: suspend (ShellBridge, DriverClient) -> T): T =
    withBridge(wait) { bridge ->
        val launch = DriverLaunch()
        try {
            bridge.startDriver(launch)
            val driver = DriverClient.connect(COMPANION_DRIVER_PORT, launch.id, 1, launch.secret)
            try {
                block(bridge, driver)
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

internal const val SETTINGS_PACKAGE = "com.android.settings"
