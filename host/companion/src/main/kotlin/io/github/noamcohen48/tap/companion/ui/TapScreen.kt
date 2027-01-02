package io.github.noamcohen48.tap.companion.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.noamcohen48.tap.companion.CompanionApplication
import io.github.noamcohen48.tap.companion.R
import io.github.noamcohen48.tap.companion.TapLog
import io.github.noamcohen48.tap.companion.model.ModelProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A scrolling page with an optional part that stays at the bottom. */
abstract class TapScreen : Activity() {
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val runtime get() = application as CompanionApplication
    internal val ui by lazy { TapUi(this) }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    internal fun page() = ui.column().apply { setPadding(ui.dp(20), 0, ui.dp(20), ui.dp(28)) }

    internal fun show(page: View, header: View? = null, footer: View? = null, scrolls: Boolean = true) {
        val column = ui.column()
        header?.let { column.put(it) }
        val content = if (!scrolls) page else ScrollView(this).apply {
            isFillViewport = true
            addView(page, FrameLayout.LayoutParams(-1, -2))
        }
        column.put(content, height = 0, weight = 1f)
        footer?.let { column.put(it) }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(ui.background)
            addView(column, FrameLayout.LayoutParams(-1, -1))
            setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
        })
    }

    internal fun toolbar(title: Int): View = ui.row().apply {
        setPadding(ui.dp(8), ui.dp(4), ui.dp(20), ui.dp(4))
        put(ui.iconButton(R.drawable.ic_back, R.string.go_back, ::finish), width = ui.dp(48), height = ui.dp(48), end = ui.dp(4))
        put(ui.title(getString(title), 18), width = 0, weight = 1f)
    }

    internal fun section(title: Int): TextView = ui.text(getString(title), 14, ui.muted, 500).apply {
        setPadding(ui.dp(4), ui.dp(24), ui.dp(4), ui.dp(9))
        isAccessibilityHeading = true
    }

    /** A line for progress and failures, read out as it changes. */
    internal fun message(): TextView = ui.text(size = 15, color = ui.muted).apply {
        setPadding(ui.dp(4), ui.dp(14), ui.dp(4), 0)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        visibility = View.GONE
    }

    /** Runs [action] and puts what went wrong in [message], in words the user can act on. */
    internal fun attempt(message: TextView, done: () -> Unit = {}, action: suspend () -> Unit) = scope.launch {
        try {
            action()
        } catch (_: TimeoutCancellationException) {
            TapLog.add("app", "${this@TapScreen.javaClass.simpleName} ran out of time")
            message.fail(getString(R.string.timed_out))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            TapLog.fail("app", this@TapScreen.javaClass.simpleName, failure)
            message.fail((failure as? IllegalStateException)?.message ?: getString(R.string.task_failed))
        } finally {
            done()
        }
    }

    internal fun TextView.say(text: CharSequence?) {
        setTextColor(ui.muted)
        show(text)
    }

    internal fun TextView.fail(text: CharSequence) {
        setTextColor(ui.error)
        show(text)
    }

    /** Opens the browser for the provider's approval and returns once the account is saved and in use. */
    internal suspend fun signIn(provider: ModelProvider, account: ModelProvider.Account?, message: TextView) {
        message.say(getString(R.string.provider_connecting))
        provider.signIn(account) { url: Uri -> startActivity(Intent(Intent.ACTION_VIEW, url)) }
        runtime.providers.use(provider)
        message.say(null)
    }

    /** Through the pairing when that works, else on Android's own page. */
    internal fun allowOverlay(message: TextView, done: () -> Unit) {
        message.say(getString(R.string.overlay_allowing))
        scope.launch {
            try {
                withContext(Dispatchers.IO) { runtime.wirelessHost.allowOverlay() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                TapLog.fail("app", "Showing over other apps", failure)
                // Android's page is next.
            }
            message.say(null)
            if (!Settings.canDrawOverlays(this@TapScreen)) openOverlaySettings()
            done()
        }
    }

    internal fun openOverlaySettings() = openFirst(
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")),
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION),
    )

    /** The first of these Android screens that the phone has. */
    internal fun openFirst(vararg intents: Intent) {
        for (intent in intents) {
            try {
                return startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                continue
            }
        }
    }
}

internal fun LinearLayout.space() = put(View(context), height = 0, weight = 1f)
