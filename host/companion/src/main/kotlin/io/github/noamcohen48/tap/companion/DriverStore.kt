package io.github.noamcohen48.tap.companion

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import io.github.noamcohen48.tap.host.DRIVER_PACKAGE
import io.github.noamcohen48.tap.host.DRIVER_TEST_PACKAGE
import java.io.File
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest

internal enum class DriverState { MISSING, OUTDATED, CURRENT }

/** [version] and [installedAt] are of the driver on the phone, and null when there is none. */
internal data class DriverStatus(val state: DriverState, val version: String?, val installedAt: Long?)

/** Keeps the driver on the phone the same as the one inside this APK. */
internal class DriverStore(private val context: Context) {
    private enum class Part(val asset: String, val packageName: String) {
        DRIVER("driver.apk", DRIVER_PACKAGE),
        RUNNER("driver-test.apk", DRIVER_TEST_PACKAGE),
    }

    private val preferences = context.getSharedPreferences("phone_controls", Context.MODE_PRIVATE)

    /** Compares the files themselves: two builds can carry the same version. Reads both, so not for the main thread. */
    fun status(): DriverStatus {
        val driver = installed(Part.DRIVER)
        val state = when {
            Part.entries.any { installed(it) == null } -> DriverState.MISSING
            Part.entries.all(::matches) -> DriverState.CURRENT
            else -> DriverState.OUTDATED
        }
        return DriverStatus(state, driver?.versionName, driver?.lastUpdateTime)
    }

    /** Installs what differs, or both parts again with [force]. */
    fun install(shell: ShellBridge, force: Boolean = false) {
        if (!force && preferences.getString("driver_checked", null) == stamp()) return
        val staging = File(context.cacheDir, "bundled-driver").apply { mkdirs() }
        try {
            for (part in Part.entries) {
                if (!force && installed(part) != null && matches(part)) continue
                val apk = File(staging, part.asset)
                context.assets.open(part.asset).use { input -> apk.outputStream().use { input.copyTo(it) } }
                val started = System.nanoTime()
                shell.install(apk, instrumentation = part == Part.RUNNER)
                TapLog.add("phone", "Installed ${part.asset} in ${(System.nanoTime() - started) / 1_000_000} ms")
            }
            preferences.edit().putString("driver_checked", stamp()).apply()
        } finally {
            staging.deleteRecursively()
        }
    }

    /** Changes with every install of this app or of either part, so an unchanged phone is not read again. */
    private fun stamp(): String = (listOf(context.packageName) + Part.entries.map { it.packageName })
        .joinToString { info(it)?.lastUpdateTime?.toString() ?: "none" }

    private fun matches(part: Part): Boolean {
        val apk = installed(part)?.applicationInfo?.sourceDir ?: return false
        return digest(File(apk).inputStream()).contentEquals(digest(context.assets.open(part.asset)))
    }

    private fun digest(source: InputStream): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(source, digest).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (input.read(buffer) >= 0) Unit
        }
        return digest.digest()
    }

    private fun installed(part: Part) = info(part.packageName)

    @Suppress("DEPRECATION")
    private fun info(name: String): PackageInfo? = try {
        context.packageManager.getPackageInfo(name, 0)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }
}
