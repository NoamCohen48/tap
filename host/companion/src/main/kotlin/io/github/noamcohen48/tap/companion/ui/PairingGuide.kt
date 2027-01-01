package io.github.noamcohen48.tap.companion.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import io.github.noamcohen48.tap.companion.PairingReply
import io.github.noamcohen48.tap.companion.R

/** What to do in Android's own screens to let Tap control this phone. */
internal class PairingGuide(private val screen: TapScreen, private val blocked: (Int) -> Unit) {
    private val ui = screen.ui
    private val developer = Row(ui, ui.image(R.drawable.ic_check, ui.muted), "", Row.End.NONE)
    val button: Button = ui.button("") { open() }

    val view: LinearLayout = ui.column().apply {
        put(ui.title(screen.getString(R.string.setup_title)))
        put(ui.text(screen.getString(R.string.setup_intro), color = ui.muted), ui.dp(12))
        put(Group(ui).apply {
            add(developer)
            row(screen.getString(R.string.setup_wireless), R.drawable.ic_phone, Row.End.NONE).detail =
                screen.getString(R.string.setup_wireless_help)
            row(screen.getString(R.string.setup_code), R.drawable.ic_keyboard, Row.End.NONE).detail =
                screen.getString(R.string.setup_code_help)
        }.view, ui.dp(24))
        put(ui.text(screen.getString(R.string.setup_code_example), 14, ui.muted, 500), ui.dp(24))
        put(ui.row().apply {
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            EXAMPLE.forEachIndexed { index, digit ->
                put(ui.text(digit.toString(), 22, weight = 500).apply {
                    gravity = Gravity.CENTER
                    background = ui.shape(ui.surface, 12, ui.outline)
                }, width = 0, height = ui.dp(54), weight = 1f, end = if (index < EXAMPLE.lastIndex) ui.dp(8) else 0)
            }
        }, ui.dp(9))
    }

    private val developerOn: Boolean
        get() = Settings.Global.getInt(screen.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1

    /** Call when the screen comes back: Developer options may have been turned on meanwhile. */
    fun refresh() {
        developer.title = screen.getString(if (developerOn) R.string.setup_developer_on else R.string.setup_developer_off)
        developer.detail = if (developerOn) "" else screen.getString(R.string.setup_developer_help)
        developer.icon?.setImageResource(if (developerOn) R.drawable.ic_check else R.drawable.ic_model)
        button.setText(if (developerOn) R.string.setup_open_wireless else R.string.setup_open_about)
    }

    private fun open() {
        if (!developerOn) return screen.openFirst(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS), Intent(Settings.ACTION_SETTINGS))
        if (Build.VERSION.SDK_INT >= 33 &&
            screen.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return screen.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST)
        if (!screen.getSystemService(NotificationManager::class.java).areNotificationsEnabled()) return blocked(R.string.setup_notifications)
        PairingReply.prepare(screen)
        // Settings scrolls to the row with this key and highlights it. Phones that ignore it open the same page.
        val key = "toggle_adb_wireless"
        screen.openFirst(
            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).putExtra(":settings:fragment_args_key", key)
                .putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", key) }),
            Intent(Settings.ACTION_SETTINGS),
        )
    }

    fun onPermissionResult(code: Int) {
        if (code != REQUEST) return
        if (screen.getSystemService(NotificationManager::class.java).areNotificationsEnabled()) open()
        else blocked(R.string.setup_notifications)
    }

    private companion object {
        const val REQUEST = 22
        const val EXAMPLE = "418207"
    }
}
