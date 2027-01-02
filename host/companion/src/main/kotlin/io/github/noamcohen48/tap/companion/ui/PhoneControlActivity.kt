package io.github.noamcohen48.tap.companion.ui

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import io.github.noamcohen48.tap.companion.PairingReply
import io.github.noamcohen48.tap.companion.R
import io.github.noamcohen48.tap.companion.runSettingsCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The pairing that lets Tap act in other apps, and what to try when it stops working. */
class PhoneControlActivity : TapScreen() {
    private val guide by lazy { PairingGuide(this) { status.fail(getString(it)) } }
    private lateinit var status: TextView
    private lateinit var overlay: Row
    private lateinit var port: Row
    private lateinit var driver: Row
    private var pairing = false
    private var checking = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        pairing = state?.getBoolean("pairing") ?: !runtime.wirelessHost.paired
        draw()
        scope.launch {
            PairingReply.status.collect { text ->
                if (pairing && text == getString(R.string.paired)) {
                    pairing = false
                    draw()
                }
                if (text != null) status.say(text)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onSaveInstanceState(state: Bundle) {
        state.putBoolean("pairing", pairing)
        super.onSaveInstanceState(state)
    }

    @Deprecated("Called by Android to deliver the permission result.")
    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grants)
        guide.onPermissionResult(code)
    }

    private fun draw() {
        status = message()
        val page = page()
        if (!runtime.wirelessHost.supported) {
            status.say(getString(R.string.phone_controls_unsupported))
            page.put(status)
            return show(page, toolbar(R.string.phone_title))
        }
        if (pairing) {
            (guide.view.parent as? LinearLayout)?.removeView(guide.view)
            (guide.button.parent as? LinearLayout)?.removeView(guide.button)
            page.put(guide.view, ui.dp(16))
            page.put(status)
            return show(page, toolbar(R.string.phone_title), footer(guide.button))
        }
        page.put(Group(ui).apply {
            row(getString(R.string.phone_pairing), R.drawable.ic_phone, Row.End.NONE).value = getString(R.string.phone_connected)
            overlay = row(getString(R.string.phone_overlay), R.drawable.ic_apps) {
                if (Settings.canDrawOverlays(this@PhoneControlActivity)) openOverlaySettings() else allowOverlay(status, ::refresh)
            }
            driver = row(getString(R.string.driver_title), R.drawable.ic_model) {
                startActivity(Intent(this@PhoneControlActivity, DriverActivity::class.java))
            }
        }.view, ui.dp(8))
        page.put(section(R.string.phone_trouble))
        page.put(Group(ui).apply {
            row(getString(R.string.run_check)) { check() }.detail = getString(R.string.run_check_help)
            port = row(getString(R.string.set_debugging_port)) { editPort() }
            row(getString(R.string.pair_again)) { pairing = true; draw(); refresh() }
        }.view)
        page.put(status)
        show(page, toolbar(R.string.phone_title))
        refresh()
    }

    private fun refresh() {
        if (!runtime.wirelessHost.supported) return
        if (pairing) return guide.refresh()
        overlay.value = getString(if (Settings.canDrawOverlays(this)) R.string.phone_overlay_on else R.string.phone_overlay_off)
        attempt(status) { driver.value = getString(withContext(Dispatchers.IO) { runtime.wirelessHost.driver.status() }.state.label) }
        port.value = runtime.wirelessHost.manualPort.takeIf { it != 0 }?.toString() ?: getString(R.string.port_automatic)
    }

    private fun check() {
        if (checking) return
        checking = true
        status.say(getString(R.string.running))
        attempt(status, done = { checking = false }) {
            withContext(Dispatchers.IO) { runSettingsCheck(runtime.wirelessHost) }
            status.say(getString(R.string.passed))
        }
    }

    private fun editPort() {
        val wireless = runtime.wirelessHost
        val sheet = Sheet(this, getString(R.string.set_debugging_port))
        val problem = message()
        val field = ui.field(getString(R.string.port_automatic)).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            contentDescription = getString(R.string.set_debugging_port)
            imeOptions = EditorInfo.IME_ACTION_DONE
            if (wireless.manualPort != 0) setText(wireless.manualPort.toString())
            setSelection(text.length)
        }
        val save = {
            val value = field.text.toString().trim()
            val chosen = if (value.isEmpty()) 0 else value.toIntOrNull()
            if (chosen == null || (value.isNotEmpty() && chosen !in 1..65535)) {
                problem.fail(getString(R.string.invalid_debugging_port))
            } else {
                wireless.manualPort = chosen
                sheet.close()
                refresh()
            }
        }
        field.setOnEditorActionListener { _, action, _ -> (action == EditorInfo.IME_ACTION_DONE).also { if (it) save() } }
        sheet.note(getString(R.string.debugging_port_help))
        sheet.content.put(ui.column().apply {
            setPadding(ui.dp(16), ui.dp(4), ui.dp(16), ui.dp(8))
            put(field)
            put(problem)
            put(ui.button(getString(R.string.save_settings)) { save() }, ui.dp(16))
        })
        field.requestFocus()
        sheet.showTyping()
    }
}
