package io.github.noamcohen48.tap.fixture

import android.content.pm.ActivityInfo
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.annotation.IdRes

/**
 * "Go" on the first page leads to the second one, in the same window, in the ways that can make a test
 * act too early: the extra `case` names one and `delay` is its time in ms. Both pages have the title
 * and a "Next" button; the log line, which stays, says on which page Next was pressed.
 *
 * Before the second page shows, for `delay`:
 * - `plain`: nothing happens.
 * - `spinner`: Go is disabled and a spinner pushes the page down.
 * - `redraw`: the first page is built anew, under a spinner. `recount`: also without ids, and with another number in Next.
 * - `clock`: a clock on the page ticks.
 * - `offer`: "Confirm", which the second page has too, was added to the first page 30 ms after a touch on Go began.
 *
 * The second page shows at once, or after the extra `arrive` in ms, but for `delay`:
 * - `disabled`: Next and Confirm are disabled. `deaf`: they ignore clicks. `debounce`: the app ignores clicks everywhere.
 * - `filled`: then the app fills the field, over what was typed. `status`: the status says "Saving…" before "Saved".
 * - `pushed`: then a banner pushes the page down, so that another button is where Next was.
 *
 * `flash`: the second page shows for `delay`, then the first again. `kept`: as `plain`, with a second page built at the start.
 * The extra `landscape` asks for that orientation, whatever the device's rotation lock says.
 */
class PageChangeActivity : ComponentActivity() {
    private val main = Handler(Looper.getMainLooper())
    private val case by lazy { intent.getStringExtra("case") ?: "plain" }
    private val delay by lazy { intent.getIntExtra("delay", 0).toLong() }
    private val holder by lazy { FrameLayout(this) }
    private val log by lazy { text("Log: nothing", R.id.pages_log) }
    private val kept by lazy { second() }
    private var arrivedAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.getBooleanExtra("landscape", false)) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        if (case == "kept") kept
        val page =
            column(log, holder).apply {
                fitsSystemWindows = true
            }
        setContentView(page)
        show(first())
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun first(
        go: Boolean = true,
        number: Int = 1,
    ): LinearLayout {
        val named = case != "recount"
        val page =
            column(
                text("Checkout", if (named) R.id.pages_title else View.NO_ID),
                text("First page", R.id.pages_first),
                button("Go", R.id.pages_go) { go() }.apply { isEnabled = go },
                button(if (named) "Next" else "Next ($number)", if (named) R.id.pages_next else View.NO_ID) { said("next on the first page") },
            )
        if (case == "offer") {
            page.findViewById<View>(R.id.pages_go).setOnTouchListener { _, _ ->
                if (page.findViewById<View>(R.id.pages_confirm) == null && page.tag == null) {
                    page.tag = "offered"
                    main.postDelayed({ page.addView(confirm("first")) }, OFFER_MS)
                }
                false
            }
        }
        return page
    }

    private fun second(): LinearLayout {
        val page =
            column(
                text("Checkout", if (case == "recount") View.NO_ID else R.id.pages_title),
                text("Second page", R.id.pages_second),
                button(if (case == "recount") "Next (2)" else "Next", if (case == "recount") View.NO_ID else R.id.pages_next) { pressed("next") },
                confirm("second"),
                text("Status: ready", R.id.pages_status),
                EditText(this).apply { id = R.id.pages_field },
            )
        return page
    }

    private fun confirm(page: String) = button("Confirm", R.id.pages_confirm) { if (page == "second") pressed("confirm") else said("confirm on the first page") }

    private fun pressed(what: String) {
        val early = SystemClock.uptimeMillis() - arrivedAt < delay
        if (early && (case == "deaf" || case == "debounce")) return said("$what ignored")
        said("$what on the second page")
    }

    private fun go() {
        val old = holder.getChildAt(0) as LinearLayout
        when (case) {
            "spinner" -> {
                old.findViewById<View>(R.id.pages_go).isEnabled = false
                old.addView(loading(), 0)
            }

            "redraw", "recount" -> show(first(go = false, number = 2).apply { addView(loading(), 0) })

            "clock" -> old.addView(text("0", View.NO_ID).also { tick(it, 0) })

            "disabled", "deaf", "debounce", "filled", "status", "pushed", "flash" -> {
                val arrival = intent.getIntExtra("arrive", 0).toLong()
                if (arrival == 0L) arrive() else main.postDelayed(::arrive, arrival)
                return
            }
        }
        if (delay == 0L) arrive() else main.postDelayed(::arrive, delay)
    }

    private fun arrive() {
        arrivedAt = SystemClock.uptimeMillis()
        val page = if (case == "kept") kept else second()
        val buttons = listOf(R.id.pages_next, R.id.pages_confirm).map { page.findViewById<View?>(it) }
        val status = page.findViewById<TextView>(R.id.pages_status)
        val later: () -> Unit =
            when (case) {
                "disabled" -> {
                    buttons.forEach { it?.isEnabled = false }
                    ({ buttons.forEach { it?.isEnabled = true } })
                }

                "filled" -> ({ page.findViewById<EditText>(R.id.pages_field).setText("from the server") })

                "status" -> {
                    status.text = "Status: Saving…"
                    ({ status.text = "Status: Saved" })
                }

                "pushed" -> ({ page.addView(button("Cancel", View.NO_ID) { said("cancel") }, 0) })

                "flash" -> ({ show(first()) })

                else -> ({})
            }
        show(page)
        main.postDelayed(later, delay)
    }

    private fun tick(
        clock: TextView,
        ticks: Int,
    ) {
        clock.text = "$ticks"
        main.postDelayed({ if (clock.isAttachedToWindow) tick(clock, ticks + 1) }, TICK_MS)
    }

    private fun show(page: View) {
        holder.removeAllViews()
        holder.addView(page)
    }

    private fun said(what: String) {
        log.text = "Log: $what"
    }

    private fun loading() =
        column(ProgressBar(this), text("Loading", R.id.pages_loading))

    private fun column(vararg views: View) =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            views.forEach(::addView)
        }

    private fun text(
        value: String,
        @IdRes name: Int,
    ) = TextView(this).apply {
        id = name
        text = value
        textSize = 20f
    }

    private fun button(
        value: String,
        @IdRes name: Int,
        pressed: () -> Unit,
    ) = Button(this).apply {
        id = name
        text = value
        isAllCaps = false
        setOnClickListener { pressed() }
    }

    private companion object {
        const val OFFER_MS = 30L
        const val TICK_MS = 50L
    }
}
