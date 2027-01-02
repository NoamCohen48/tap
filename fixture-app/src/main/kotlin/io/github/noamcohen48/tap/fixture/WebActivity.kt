package io.github.noamcohen48.tap.fixture

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity

/**
 * A WebView under a native log line, showing `assets/web/<page>.html`; the extra `page` names it. No network is used.
 *
 * The page writes to the log line through `tapLog.say(…)`, so a test learns what a touch did in the page
 * without reading the page again.
 * - `controls`: the controls a form has, and markup that says little or nothing to accessibility.
 * - `long`: a list longer than the screen, under a bar that stays at the top.
 * - `changes`: content that comes late, changes, goes, or is covered.
 */
class WebActivity : ComponentActivity() {
    private val log by lazy {
        TextView(this).apply {
            id = R.id.web_log
            text = "Log: nothing"
            textSize = 20f
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val web =
            WebView(this).apply {
                id = R.id.web_view
                settings.javaScriptEnabled = true
                addJavascriptInterface(Log(), "tapLog")
            }
        setContentView(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                fitsSystemWindows = true
                addView(log)
                addView(web, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            },
        )
        web.loadUrl("file:///android_asset/web/${intent.getStringExtra("page") ?: "controls"}.html")
    }

    private inner class Log {
        /** Called on a thread of the WebView. */
        @JavascriptInterface
        fun say(what: String) = runOnUiThread { log.text = "Log: $what" }
    }
}
