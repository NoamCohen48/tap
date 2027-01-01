package io.github.noamcohen48.tap.companion

import android.content.Context
import android.os.Build
import android.provider.Settings
import com.trinadhthatakula.wadb.Wadb
import io.github.noamcohen48.tap.host.DRIVER_PACKAGE
import io.github.noamcohen48.tap.host.DRIVER_TEST_PACKAGE
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** Owns the phone's ADB enrollment and the shell channel for this app process. */
internal class WirelessHost(private val context: Context) {
    private val preferences = context.getSharedPreferences("phone_controls", Context.MODE_PRIVATE)
    private val lock = Mutex()
    private var bridge: ShellBridge? = null

    val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val paired: Boolean get() = preferences.getBoolean("paired", false)
    var manualPort: Int
        get() = preferences.getInt("debug_port", 0)
        set(value) { preferences.edit().putInt("debug_port", value).apply() }

    suspend fun pair(code: String, port: Int?) = lock.withLock {
        require(code.matches(Regex("[0-9]{6}"))) { "Enter Android’s six-digit pairing code." }
        val endpoint = port ?: discover(pairing = true)
            ?: error("Tap could not discover the pairing port. Reply with the port followed by the code.")
        check(endpoint in 1..65535) { "Enter the port shown in Android’s pairing dialog." }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) error("Phone control requires Android 12 or later.")
        Wadb.pair(endpoint, code, IDENTITY, displayName = "Ask Tap", timeoutMillis = 5_000)
        check(preferences.edit().putBoolean("paired", true).commit()) { "Tap could not save the pairing." }
    }

    suspend fun <T> withBridge(block: suspend (ShellBridge) -> T): T = lock.withLock {
        val active = bridge?.takeIf { runCatching { it.ping() }.isSuccess } ?: startBridge()
        bridge = active
        installDriver(active)
        // Without it Ask Tap still works and answers in its notification.
        if (!Settings.canDrawOverlays(context)) runCatching { active.allowOverlay() }
        block(active)
    }

    private suspend fun startBridge(): ShellBridge {
        bridge?.close()
        bridge = null
        check(paired) { "Pair Tap with this phone first." }
        val port = discover(pairing = false) ?: manualPort.takeIf { it in 1..65535 }
            ?: error("Turn on Wireless debugging or set the connection port shown on its main screen.")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) error("Phone control requires Android 12 or later.")
        return Wadb.connect(port, IDENTITY).use { adb ->
            ShellBridge.start(adb, context.applicationInfo.sourceDir)
        }
    }

    private fun installDriver(shell: ShellBridge) {
        val appUpdated = packageTimestamp(context.packageName)
        val driverUpdated = packageTimestamp(DRIVER_PACKAGE)
        val runnerUpdated = packageTimestamp(DRIVER_TEST_PACKAGE)
        if (driverUpdated != 0L && runnerUpdated != 0L &&
            preferences.getLong("app_stamp", 0) == appUpdated &&
            preferences.getLong("driver_stamp", 0) == driverUpdated &&
            preferences.getLong("runner_stamp", 0) == runnerUpdated
        ) return

        val staging = File(context.cacheDir, "bundled-driver").apply { mkdirs() }
        try {
            for (asset in listOf("driver.apk", "driver-test.apk")) {
                val apk = File(staging, asset)
                context.assets.open(asset).use { input -> apk.outputStream().use { input.copyTo(it) } }
                shell.install(apk, instrumentation = asset == "driver-test.apk")
            }
            preferences.edit()
                .putLong("app_stamp", appUpdated)
                .putLong("driver_stamp", packageTimestamp(DRIVER_PACKAGE))
                .putLong("runner_stamp", packageTimestamp(DRIVER_TEST_PACKAGE))
                .apply()
        } finally {
            staging.deleteRecursively()
        }
    }

    @Suppress("DEPRECATION")
    private fun packageTimestamp(name: String): Long =
        try {
            context.packageManager.getPackageInfo(name, 0).lastUpdateTime
        } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
            0L
        }

    private suspend fun discover(pairing: Boolean): Int? = withContext(Dispatchers.Main.immediate) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return@withContext null
        val port = CompletableDeferred<Int?>()
        val onPort: (Int?) -> Unit = { if (it != null) port.complete(it) }
        val onError: (java.io.IOException) -> Unit = { port.complete(null) }
        val discovery = if (pairing) {
            Wadb.discoverPairingPort(context, onPort, onError)
        } else {
            Wadb.discoverConnectionPort(context, onPort, onError)
        }
        discovery.use { withTimeoutOrNull(3_000) { port.await() } }
    }

    companion object {
        private const val IDENTITY = "tap-companion-adb"
    }
}
