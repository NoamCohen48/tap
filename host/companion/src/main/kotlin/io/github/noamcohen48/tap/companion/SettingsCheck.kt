package io.github.noamcohen48.tap.companion

import io.github.noamcohen48.tap.host.DriverClient
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.Nodes
import io.github.noamcohen48.tap.protocol.Selectors
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal suspend fun runSettingsCheck(host: WirelessHost) = host.withDriver { bridge, driver ->
    bridge.openSettings()
    val network = settingsText("Network & internet")
    driver.execute(Commands.waitVisible(network))
    driver.execute(Commands.tap(network))
    driver.execute(Commands.waitVisible(settingsText("Airplane mode")))
}

internal suspend fun <T> WirelessHost.withDriver(block: suspend (ShellBridge, DriverClient) -> T): T =
    withBridge { bridge ->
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

private fun settingsText(text: String) =
    Selectors.of(Nodes.allOf(Nodes.packageName("com.android.settings"), Nodes.text(text)))
