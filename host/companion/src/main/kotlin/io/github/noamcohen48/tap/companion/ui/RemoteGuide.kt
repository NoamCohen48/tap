package io.github.noamcohen48.tap.companion.ui

import android.content.Intent
import android.graphics.Typeface
import io.github.noamcohen48.tap.companion.R

private const val INSTALL = "pip install 'tap-companion[claude] @ git+https://github.com/NoamCohen48/tap#subdirectory=clients/companion'"
private const val START = "tap-companion start"

/** How to set up the computer. The commands are typed there, so they can be sent to it. */
internal fun TapScreen.remoteGuide() {
    Sheet(this, getString(R.string.remote_guide)).apply {
        fun step(title: Int, text: Int, command: String? = null) {
            heading(getString(title))
            note(getString(text))
            if (command != null) content.put(ui.column().apply {
                setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(6))
                put(ui.text(command, 13).apply {
                    typeface = Typeface.MONOSPACE
                    background = ui.shape(ui.background, 12, ui.outline)
                    setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
                    setTextIsSelectable(true)
                })
            })
        }
        step(R.string.remote_step_login, R.string.remote_step_login_text)
        step(R.string.remote_step_install, R.string.remote_step_install_text, INSTALL)
        step(R.string.remote_step_start, R.string.remote_step_start_text, START)
        step(R.string.remote_step_pair, R.string.remote_step_pair_text)
        content.put(ui.column().apply {
            setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(8))
            put(ui.button(getString(R.string.remote_send)) {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "$INSTALL\n$START"), null))
            })
        })
    }.show()
}
