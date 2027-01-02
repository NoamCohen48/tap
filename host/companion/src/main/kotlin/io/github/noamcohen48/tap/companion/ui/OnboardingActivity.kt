package io.github.noamcohen48.tap.companion.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import io.github.noamcohen48.tap.companion.AppAccess
import io.github.noamcohen48.tap.companion.MainActivity
import io.github.noamcohen48.tap.companion.PairingReply
import io.github.noamcohen48.tap.companion.R
import kotlinx.coroutines.launch

/** First run: what Tap is, then the three things it needs. */
class OnboardingActivity : TapScreen() {
    private enum class Step { WELCOME, PHONE, ACCOUNT, APPS }

    private val guide by lazy { PairingGuide(this) { status.fail(getString(it)) } }
    private val wake by lazy { WakeStarter(this, blocked = { status.fail(getString(it)) }, started = ::finishSetup) }
    private val back by lazy { if (Build.VERSION.SDK_INT >= 33) OnBackInvokedCallback(::previous) else null }
    private lateinit var status: TextView
    private var step = Step.WELCOME
    private var all: Row? = null
    private var choosing = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        step = Step.entries[state?.getInt("step") ?: 0]
        go(step)
        scope.launch {
            PairingReply.status.collect { text ->
                if (step != Step.PHONE) return@collect
                if (runtime.wirelessHost.paired && text == getString(R.string.paired)) go(Step.ACCOUNT)
                else text?.let { status.say(it) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (step == Step.PHONE) guide.refresh()
        if (step == Step.APPS) refreshApps()
        if (choosing) {
            choosing = false
            go(Step.ACCOUNT)
        }
    }

    override fun onSaveInstanceState(state: Bundle) {
        state.putInt("step", step.ordinal)
        super.onSaveInstanceState(state)
    }

    @Deprecated("Called by Android to deliver the permission result.")
    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grants)
        guide.onPermissionResult(code)
        wake.onPermissionResult(code)
    }

    @SuppressLint("GestureBackNavigation") // Android 13 and later use the callback registered in go().
    @Deprecated("Used below Android 13.")
    override fun onBackPressed() {
        @Suppress("DEPRECATION")
        if (step == Step.WELCOME) super.onBackPressed() else previous()
    }

    private fun previous() = go(Step.entries[(step.ordinal - 1).coerceAtLeast(0)])

    private fun go(next: Step) {
        step = next
        status = message()
        if (Build.VERSION.SDK_INT >= 33) back?.let {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it)
            if (step != Step.WELCOME) onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, it)
        }
        when (step) {
            Step.WELCOME -> welcome()
            Step.PHONE -> phone()
            Step.ACCOUNT -> account()
            Step.APPS -> apps()
        }
    }

    private fun welcome() {
        val page = page()
        page.space()
        page.put(ui.row().apply {
            gravity = android.view.Gravity.CENTER
            put(ui.image(R.drawable.ic_tap_mark), width = ui.dp(150), height = ui.dp(150))
        })
        page.space()
        page.put(ui.title(getString(R.string.welcome_title), 36))
        page.put(ui.text(getString(R.string.welcome_text), 17, ui.muted), ui.dp(14))
        show(page, footer = footer(ui.button(getString(R.string.welcome_start)) { go(Step.PHONE) }))
    }

    private fun phone() {
        if (!runtime.wirelessHost.supported) return step(R.string.phone_title, R.string.phone_controls_unsupported)
        if (runtime.wirelessHost.paired) {
            return step(R.string.setup_done_title, R.string.setup_done_text, ui.button(getString(R.string.next)) { go(Step.ACCOUNT) })
        }
        listOf(guide.view, guide.button).forEach { (it.parent as? LinearLayout)?.removeView(it) }
        guide.refresh()
        val page = page()
        page.put(guide.view, ui.dp(30))
        page.put(status)
        show(page, progress(), footer(guide.button))
    }

    private fun account() {
        val provider = runtime.providers.current
        val (name, company) = provider.brand
        val button = ui.button(getString(R.string.provider_continue, name)) {}
        step(getString(R.string.account_title, name), getString(R.string.account_text, company), button,
            ui.button(getString(R.string.provider_other), filled = false) {
                choosing = true
                startActivity(Intent(this, ProviderActivity::class.java))
            })
        button.setOnClickListener {
            ui.enable(button, false)
            attempt(status, done = { ui.enable(button, true) }) {
                signIn(provider, null, status)
                go(Step.APPS)
            }
        }
        attempt(status) {
            val active = provider.account() ?: return@attempt
            status.say(getString(R.string.account_ready, active.email))
            button.setText(R.string.next)
            button.setOnClickListener { go(Step.APPS) }
        }
    }

    private fun apps() {
        val access = runtime.access
        if (!access.read().granted) access.save(AppAccess.ALL)
        val group = Group(ui)
        all = group.row(getString(R.string.apps_all), end = Row.End.SWITCH) {
            access.save(if (access.read().allApps) AppAccess.NONE else AppAccess.ALL)
            refreshApps()
        }
        group.row(getString(R.string.apps_choose)) { startActivity(Intent(this, AllowedAppsActivity::class.java)) }
        val start = ui.button(getString(R.string.wake_start)) {
            if (access.read().granted) wake.start() else status.fail(getString(R.string.task_choose_app))
        }
        val later = ui.button(getString(R.string.wake_later), filled = false) { finishSetup() }
        step(R.string.apps_step_title, R.string.apps_step_text, start, later, content = group.view)
        refreshApps()
    }

    private fun refreshApps() {
        val access = runtime.access.read()
        all?.checked = access.allApps
        all?.detail = if (access.allApps && access.excluded.isNotEmpty()) getString(R.string.apps_all_except, access.excluded.size)
            else getString(R.string.apps_all_help)
    }

    private fun step(title: Int, text: Int, vararg buttons: View, content: View? = null) =
        step(getString(title), getString(text), *buttons, content = content)

    private fun step(title: String, text: String, vararg buttons: View, content: View? = null) {
        val page = page()
        page.put(ui.title(title), ui.dp(30))
        page.put(ui.text(text, color = ui.muted), ui.dp(12))
        content?.let { page.put(it, ui.dp(24)) }
        page.put(status)
        show(page, progress(), footer(*buttons))
    }

    private fun progress() = ui.row().apply {
        setPadding(ui.dp(20), ui.dp(14), ui.dp(20), 0)
        contentDescription = getString(R.string.setup_progress, step.ordinal + 1, Step.entries.size)
        Step.entries.forEach {
            put(View(context).apply { background = ui.shape(if (it <= step) ui.accent else ui.control, 2) },
                width = 0, height = ui.dp(3), weight = 1f, end = if (it == Step.APPS) 0 else ui.dp(6))
        }
    }

    private fun finishSetup() {
        onboarded = true
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}

internal fun TapScreen.footer(vararg buttons: View) = ui.column().apply {
    setPadding(ui.dp(20), ui.dp(10), ui.dp(20), ui.dp(20))
    buttons.forEachIndexed { index, button -> put(button, if (index == 0) 0 else ui.dp(8)) }
}

/** Also true for a phone that was paired and given apps before there was an onboarding. */
internal var TapScreen.onboarded: Boolean
    get() = getSharedPreferences("onboarding", Context.MODE_PRIVATE).getBoolean("done", false) ||
        (runtime.wirelessHost.paired && runtime.access.read().granted)
    set(value) { getSharedPreferences("onboarding", Context.MODE_PRIVATE).edit().putBoolean("done", value).apply() }
