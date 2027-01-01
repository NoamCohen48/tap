package io.github.noamcohen48.tap.companion.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import io.github.noamcohen48.tap.companion.R
import io.github.noamcohen48.tap.companion.WakeService
import io.github.noamcohen48.tap.companion.WakeState

/** Starts listening once Android's microphone and notification permissions are in place. */
internal class WakeStarter(private val screen: TapScreen, private val blocked: (Int) -> Unit, private val started: () -> Unit = {}) {
    fun start() {
        val missing = listOfNotNull(
            Manifest.permission.RECORD_AUDIO,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null,
        ).filter { screen.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) listen() else screen.requestPermissions(missing.toTypedArray(), REQUEST)
    }

    fun stop() {
        screen.stopService(Intent(screen, WakeService::class.java))
    }

    fun onPermissionResult(code: Int) {
        if (code != REQUEST) return
        when {
            screen.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
                blocked(R.string.wake_microphone)
            !screen.getSystemService(NotificationManager::class.java).areNotificationsEnabled() -> blocked(R.string.wake_notifications)
            else -> listen()
        }
    }

    private fun listen() {
        if (!screen.getSystemService(NotificationManager::class.java).areNotificationsEnabled()) return blocked(R.string.wake_notifications)
        try {
            screen.startForegroundService(WakeService.startIntent(screen))
            screen.runtime.wakeState.value = WakeState.PREPARING
            started()
        } catch (_: SecurityException) {
            blocked(R.string.wake_failed)
        } catch (_: IllegalStateException) {
            blocked(R.string.wake_failed)
        }
    }

    private companion object { const val REQUEST = 21 }
}
