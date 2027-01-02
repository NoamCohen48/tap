package io.github.noamcohen48.tap.companion.ui

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import io.github.noamcohen48.tap.companion.R
import io.github.noamcohen48.tap.companion.control.PhoneControlService

/** The switch that lets Tap control the phone. Only the person can change it, in Android's own screen. */
internal class AccessibilityGuide(private val screen: TapScreen) {
    private val switch: Row
    private val restricted: Row

    val view: View = Group(screen.ui).apply {
        switch = row(screen.getString(R.string.control_row), R.drawable.ic_phone, Row.End.SWITCH) { open() }
        restricted = row(screen.getString(R.string.control_restricted), R.drawable.ic_apps) { openAppInfo() }
        restricted.detail = screen.getString(R.string.control_restricted_help)
    }.view

    var on: Boolean = false
        set(value) {
            field = value
            switch.checked = value
            switch.detail = screen.getString(if (value) R.string.control_on else R.string.control_switch_help)
            // Android 13 and later refuse the switch to an app from outside a store until the person allows it.
            restricted.view.visibility = if (value || Build.VERSION.SDK_INT < 33) View.GONE else View.VISIBLE
        }

    init { on = PhoneControlService.running.value != null }

    fun open() {
        // Settings scrolls to the service with this key and highlights it. Phones that ignore it open the same page.
        val key = ComponentName(screen, PhoneControlService::class.java).flattenToString()
        screen.openFirst(
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).putExtra(":settings:fragment_args_key", key)
                .putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", key) }),
            Intent(Settings.ACTION_SETTINGS),
        )
    }

    private fun openAppInfo() = screen.openFirst(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${screen.packageName}")),
        Intent(Settings.ACTION_SETTINGS),
    )
}
