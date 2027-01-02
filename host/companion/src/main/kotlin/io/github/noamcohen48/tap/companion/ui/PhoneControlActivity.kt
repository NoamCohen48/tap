package io.github.noamcohen48.tap.companion.ui

import android.content.Intent
import android.os.Bundle
import android.widget.TextView
import io.github.noamcohen48.tap.companion.R
import io.github.noamcohen48.tap.companion.control.PhoneControlService
import io.github.noamcohen48.tap.companion.runSettingsCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Whether Tap may act in other apps, a test of it, and Wireless debugging as the other way. */
class PhoneControlActivity : TapScreen() {
    private lateinit var status: TextView
    private lateinit var wireless: Row
    private var checking = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        status = message()
        val guide = AccessibilityGuide(this)
        val page = page()
        page.put(ui.text(getString(R.string.control_text), color = ui.muted).apply { setPadding(ui.dp(4), 0, ui.dp(4), 0) }, ui.dp(8))
        page.put(guide.view, ui.dp(18))
        page.put(section(R.string.phone_trouble))
        page.put(Group(ui).apply {
            row(getString(R.string.run_check)) { check() }.detail = getString(R.string.run_check_help)
            wireless = row(getString(R.string.wireless_title)) { startActivity(Intent(this@PhoneControlActivity, WirelessActivity::class.java)) }
            wireless.detail = getString(R.string.wireless_help)
        }.view)
        page.put(status)
        show(page, toolbar(R.string.phone_title))
        scope.launch { PhoneControlService.running.collect { guide.on = it != null } }
    }

    override fun onResume() {
        super.onResume()
        wireless.value = getString(if (runtime.wirelessHost.paired) R.string.wireless_paired else R.string.wireless_not_set_up)
    }

    private fun check() {
        if (checking) return
        checking = true
        status.say(getString(R.string.running))
        attempt(status, done = { checking = false }) {
            withContext(Dispatchers.IO) { runSettingsCheck(runtime.phone) }
            status.say(getString(R.string.passed))
        }
    }
}
