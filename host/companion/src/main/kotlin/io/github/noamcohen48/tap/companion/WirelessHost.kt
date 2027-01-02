package io.github.noamcohen48.tap.companion

import android.content.Context
import android.os.Build
import android.provider.Settings
import com.trinadhthatakula.wadb.Wadb
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/** Owns the phone's ADB enrollment and the shell channel for this app process. */
internal class WirelessHost(private val context: Context) {
    private val preferences = context.getSharedPreferences("phone_controls", Context.MODE_PRIVATE)
    private val lock = Mutex()
    private var bridge: ShellBridge? = null
    val driver = DriverStore(context)

    /** Why Tap could not reach the phone the last time it tried, or null when it could. */
    val problem = MutableStateFlow<String?>(null)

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

    /** A running shell helper and the driver of this APK. */
    suspend fun <T> withBridge(wait: Boolean = false, block: suspend (ShellBridge) -> T): T = withShell(wait) { shell ->
        driver.install(shell)
        block(shell)
    }

    /** Installs the driver again, over one that is running or was signed with another key. */
    suspend fun replaceDriver() = withShell { shell ->
        shell.stopAnyDriver()
        driver.install(shell, force = true)
    }

    suspend fun removeDriver() = withShell { it.removeDriver() }

    /** Lets Ask Tap show over other apps through the pairing. Check [Settings.canDrawOverlays] afterwards. */
    suspend fun allowOverlay() = withShell { }

    /** With [wait], after whoever is using the phone; otherwise a conversation in progress is an error. */
    private suspend fun <T> withShell(wait: Boolean = false, block: suspend (ShellBridge) -> T): T {
        if (wait) lock.lock() else {
            val deadline = System.nanoTime() + 4_000_000_000
            while (!lock.tryLock()) {
                check(System.nanoTime() < deadline) { "Tap is using the phone. Say “Bye Tap” first, or try again in a moment." }
                delay(100)
            }
        }
        try {
            return useShell(block)
        } finally {
            lock.unlock()
        }
    }

    private suspend fun <T> useShell(block: suspend (ShellBridge) -> T): T {
        val active = try {
            bridge?.takeIf { runCatching { it.ping() }.isSuccess } ?: startBridge()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            problem.value = (failure as? IllegalStateException)?.message ?: context.getString(R.string.task_failed)
            throw failure
        }
        bridge = active
        problem.value = null
        // Before anything that can fail, or the failure could not be shown. Without it the notification tells.
        if (!Settings.canDrawOverlays(context)) {
            runCatching { active.allowOverlay() }.onFailure { TapLog.fail("phone", "Showing over other apps", it) }
        }
        return block(active)
    }

    private suspend fun startBridge(): ShellBridge {
        bridge?.close()
        bridge = null
        check(paired) { "Pair Tap with this phone first." }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) error("Phone control requires Android 12 or later.")
        // The phone keeps announcing Wireless debugging for a while after it is turned off.
        val off = debuggingOn() == false
        val port = (if (off) null else discover(pairing = false)) ?: manualPort.takeIf { it in 1..65535 && answers(it) }
            ?: error(if (off) wirelessOff()
                else "Wireless debugging doesn’t answer. Turn it off and on again in Developer options, then try again.")
        TapLog.add("phone", "Starting the helper through port $port")
        return try {
            Wadb.connect(port, IDENTITY).use { adb -> ShellBridge.start(adb, context.applicationInfo.sourceDir) }
        } catch (failure: IOException) {
            throw IllegalStateException("The phone didn’t let Ask Tap connect. Try again, or use Pair again in Phone control.", failure)
        }
    }

    /** With only Wireless debugging on, Android ends the helper together with it, at every change of Wi-Fi. */
    private fun wirelessOff() = "Wireless debugging is off. Android turns it off when the Wi-Fi changes. Turn it on in Developer options, then try again." +
        if (debuggingOn(USB_DEBUGGING) == false) " Turn on USB debugging there too, so Tap can stay connected next time." else ""

    /** Null when Android does not tell. */
    fun debuggingOn(setting: String = WIRELESS_DEBUGGING): Boolean? = try {
        Settings.Global.getInt(context.contentResolver, setting, -1).takeIf { it >= 0 }?.let { it == 1 }
    } catch (_: SecurityException) {
        null
    }

    private suspend fun discover(pairing: Boolean): Int? = withContext(Dispatchers.Main.immediate) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return@withContext null
        val announced = Channel<Int>(Channel.UNLIMITED)
        val onPort: (Int?) -> Unit = { if (it != null) announced.trySend(it) }
        val onError: (IOException) -> Unit = {
            TapLog.fail("phone", "Looking for Wireless debugging", it)
            announced.close()
        }
        val discovery = if (pairing) {
            Wadb.discoverPairingPort(context, onPort, onError)
        } else {
            Wadb.discoverConnectionPort(context, onPort, onError)
        }
        discovery.use { firstOpenPort(announced, 5_000) }
    }

    companion object {
        const val WIRELESS_DEBUGGING = "adb_wifi_enabled"
        const val USB_DEBUGGING = Settings.Global.ADB_ENABLED
        private const val IDENTITY = "tap-companion-adb"
    }
}
