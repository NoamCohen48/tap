package io.github.noamcohen48.tap.host

import java.io.IOException

/**
 * Wi-Fi as `cmd wifi` offers it to the shell, and the Settings screen for what it refuses.
 */
open class AdbWifi(
    adb: Adb,
) : AdbCommands(adb) {
    internal suspend fun networks(serial: String, saved: Boolean, timeoutMs: Long): String =
        exec(serial, "shell", "cmd", "wifi", if (saved) "list-networks" else "list-scan-results", timeoutMs = timeoutMs)

    internal suspend fun status(serial: String, timeoutMs: Long): String =
        exec(serial, "shell", "cmd", "wifi", "status", timeoutMs = timeoutMs)

    internal suspend fun startScan(serial: String) {
        exec(serial, "shell", "cmd", "wifi", "start-scan", timeoutMs = 10_000)
    }

    /** Starts the resolved Wi-Fi settings activity and returns its package for selector scoping. */
    internal suspend fun openSettings(serial: String): String {
        val action = "android.settings.WIFI_SETTINGS"
        val component =
            exec(serial, "shell", "cmd", "package", "resolve-activity", "--brief", "-a", action, timeoutMs = 10_000)
                .lineSequence().map(String::trim).lastOrNull { '/' in it }
                ?: throw DeviceSettingException(serial, "Android did not resolve a Wi-Fi settings activity")
        val output = adb.activities.amStart(serial, "shell", "am", "start", "-a", action, "-n", shellQuote(component), timeoutMs = 10_000)
        if (AmStartOutput.failure(output) != null) throw DeviceSettingException(serial, "Android did not open Wi-Fi settings")
        return component.substringBefore('/')
    }

    /** Returns false if Android explicitly refuses shell access. A passphrase is sent on stdin. */
    internal open suspend fun requestConnection(serial: String, ssid: String, security: String, password: String?): Boolean {
        val arguments = listOfNotNull("cmd", "wifi", "connect-network", ssid, security, password)
        val input = (arguments.joinToString(" ", transform = ::shellQuote) + "\n").encodeToByteArray()
        val command = listOf(executable, "-s", serial, "shell", "-T", "sh -s")
        val (exitCode, output) =
            try {
                adb.runner.run(command, 10_000, input) { "ADB timed out requesting Wi-Fi on $serial" }
            } catch (_: AdbTimeoutException) {
                throw WifiConnectionIndeterminateException(serial)
            } catch (_: IOException) {
                throw WifiConnectionIndeterminateException(serial)
            }
        val lines = output.lineSequence().map(String::trim)
        if (lines.any { it == "Unknown command: connect-network" || WIFI_SHELL_DENIED.matches(it) }) return false
        if (lines.any { it == "Connection failed" }) {
            throw DeviceSettingException(serial, "Android declined the Wi-Fi connection request")
        }
        if (exitCode != 0) throw WifiConnectionIndeterminateException(serial)
        return true
    }
}

private val WIFI_SHELL_DENIED = Regex("""java\.lang\.SecurityException: Uid \d+ does not have access to connect-network wifi command(?: \(or such command doesn't exist\))?""")
