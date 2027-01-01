package io.github.noamcohen48.tap.companion.ui

import android.os.Bundle
import android.text.format.DateUtils
import android.widget.Button
import android.widget.TextView
import io.github.noamcohen48.tap.companion.DriverState
import io.github.noamcohen48.tap.companion.DriverStatus
import io.github.noamcohen48.tap.companion.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val DriverState.label: Int get() = when (this) {
    DriverState.MISSING -> R.string.driver_missing
    DriverState.OUTDATED -> R.string.driver_outdated
    DriverState.CURRENT -> R.string.driver_current
}

/** The separate package that presses buttons in other apps: what is installed, and how to replace it. */
class DriverActivity : TapScreen() {
    private lateinit var state: Row
    private lateinit var installed: Row
    private lateinit var remove: Row
    private lateinit var install: Button
    private lateinit var message: TextView
    private var busy = false
    private var driver: DriverStatus? = null

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        message = message()
        install = ui.button("") { change(R.string.driver_installing, R.string.driver_installed) { runtime.wirelessHost.replaceDriver() } }
        val page = page()
        page.put(ui.text(getString(R.string.driver_explain), color = ui.muted).apply { setPadding(ui.dp(4), 0, ui.dp(4), 0) }, ui.dp(8))
        page.put(Group(ui).apply {
            state = row(getString(R.string.driver_state), R.drawable.ic_model, Row.End.NONE)
            installed = row(getString(R.string.driver_on_phone), R.drawable.ic_phone, Row.End.NONE)
        }.view, ui.dp(18))
        page.put(install, ui.dp(14))
        page.put(message)
        page.put(section(R.string.phone_trouble))
        page.put(Group(ui).apply {
            remove = row(getString(R.string.driver_remove), end = Row.End.NONE) {
                change(R.string.driver_removing, R.string.driver_removed) { runtime.wirelessHost.removeDriver() }
            }
            remove.detail = getString(R.string.driver_remove_help)
        }.view)
        show(page, toolbar(R.string.driver_title))
        draw()
        attempt(message) { read() }
    }

    private suspend fun read() {
        driver = withContext(Dispatchers.IO) { runtime.wirelessHost.driver.status() }
        draw()
    }

    private fun draw() {
        val current = driver
        state.value = getString(current?.state?.label ?: R.string.driver_checking)
        installed.value = current?.version ?: getString(if (current == null) R.string.driver_checking else R.string.apps_none)
        installed.detail = current?.installedAt?.let {
            getString(R.string.driver_installed_at, DateUtils.formatDateTime(this, it, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME))
        }.orEmpty()
        install.setText(when (current?.state) {
            DriverState.MISSING -> R.string.driver_install
            DriverState.CURRENT -> R.string.driver_reinstall
            else -> R.string.driver_update
        })
        ui.enable(install, !busy && current != null)
        remove.enabled = !busy && current?.version != null
    }

    private fun change(working: Int, done: Int, action: suspend () -> Unit) {
        busy = true
        draw()
        message.say(getString(working))
        attempt(message, done = { busy = false; draw() }) {
            try {
                withContext(Dispatchers.IO) { action() }
                message.say(getString(done))
            } finally {
                read()
            }
        }
    }
}
