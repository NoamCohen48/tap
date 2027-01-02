package io.github.noamcohen48.tap.companion.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.widget.TextView
import io.github.noamcohen48.tap.companion.R
import io.github.noamcohen48.tap.companion.TapLog
import io.github.noamcohen48.tap.companion.model.TapTools
import io.github.noamcohen48.tap.companion.model.TaskAgent
import io.github.noamcohen48.tap.companion.phoneReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** What Ask Tap did last, to copy into a bug report, and a test of the provider without the phone part. */
class LogActivity : TapScreen() {
    private lateinit var message: TextView
    private lateinit var entries: TextView
    private lateinit var test: Row
    private var report = ""
    private val provider by lazy { runtime.providers.current }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        message = message()
        entries = ui.text(size = 12, color = ui.muted).apply {
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            background = ui.shape(ui.surface, 16, ui.outline)
            setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12))
        }
        val page = page()
        page.put(ui.text(getString(R.string.logs_explain), color = ui.muted).apply { setPadding(ui.dp(4), 0, ui.dp(4), 0) }, ui.dp(8))
        page.put(Group(ui).apply {
            test = row(getString(R.string.logs_test, provider.brand.name), provider.brand.logo) { testProvider() }
            test.detail = getString(R.string.logs_test_help)
            row(getString(R.string.logs_clear), R.drawable.ic_close, Row.End.NONE) { TapLog.clear(); refresh() }
        }.view, ui.dp(18))
        page.put(message)
        page.put(section(R.string.logs_latest))
        page.put(entries)
        show(page, toolbar(R.string.logs_title), ui.row().apply {
            setPadding(ui.dp(20), ui.dp(10), ui.dp(20), ui.dp(14))
            put(ui.button(getString(R.string.logs_share), filled = false) { share() }, width = 0, weight = 1f, end = ui.dp(10))
            put(ui.button(getString(R.string.logs_copy)) { copy() }, width = 0, weight = 1f)
        })
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() = attempt(message) { read() }

    private suspend fun read() {
        val (head, log) = withContext(Dispatchers.IO) { phoneReport(runtime) to TapLog.text() }
        report = "$head\n\n$log"
        // The newest first here, and in the order it happened in the copy.
        val newest = log.trimEnd().split(Regex("\n(?! )")).asReversed().joinToString("\n").take(SHOWN)
        entries.text = getString(R.string.logs_page, newest.ifBlank { getString(R.string.logs_empty) }, head)
    }

    private fun copy() = attempt(message) {
        read()
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(getString(R.string.logs_title), report))
        message.say(getString(R.string.logs_copied))
    }

    private fun share() = attempt(message) {
        read()
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report), null))
    }

    private fun testProvider() {
        test.enabled = false
        message.say(getString(R.string.logs_testing, provider.brand.name))
        attempt(message, done = { test.enabled = true; refresh() }) {
            val model = provider.model()
            val started = SystemClock.elapsedRealtime()
            TaskAgent(provider.converse(TaskAgent.INSTRUCTIONS, TapTools.all)).answer("This is a connection test. Answer OK and use no tools.") { _, _ ->
                JSONObject().put("error", "This is a connection test.")
            }
            message.say(getString(R.string.logs_test_passed, provider.brand.name, model.name, (SystemClock.elapsedRealtime() - started) / 1_000f))
        }
    }

    private companion object {
        const val SHOWN = 30_000
    }
}
