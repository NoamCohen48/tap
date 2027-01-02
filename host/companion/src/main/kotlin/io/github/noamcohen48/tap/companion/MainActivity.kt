package io.github.noamcohen48.tap.companion

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import io.github.noamcohen48.tap.companion.model.ModelProvider.Account
import io.github.noamcohen48.tap.companion.ui.AllowedAppsActivity
import io.github.noamcohen48.tap.companion.ui.Group
import io.github.noamcohen48.tap.companion.ui.LogActivity
import io.github.noamcohen48.tap.companion.ui.OnboardingActivity
import io.github.noamcohen48.tap.companion.ui.PhoneControlActivity
import io.github.noamcohen48.tap.companion.ui.ProviderActivity
import io.github.noamcohen48.tap.companion.ui.Row
import io.github.noamcohen48.tap.companion.ui.SwitchMark
import io.github.noamcohen48.tap.companion.ui.TapScreen
import io.github.noamcohen48.tap.companion.ui.VoiceActivity
import io.github.noamcohen48.tap.companion.ui.WakeStarter
import io.github.noamcohen48.tap.companion.ui.label
import io.github.noamcohen48.tap.companion.ui.onboarded
import io.github.noamcohen48.tap.companion.ui.put
import kotlinx.coroutines.launch

/** Ask Tap works by voice over other apps, so opening it shows only what can be set. */
class MainActivity : TapScreen() {
    private val wake by lazy { WakeStarter(this, blocked = { problem.fail(getString(it)) }) }
    private val toggle by lazy { SwitchMark(ui) }
    private val heading by lazy { ui.title("", 24) }
    private val status by lazy { ui.text(size = 15, color = ui.muted) }
    private lateinit var problem: TextView
    private lateinit var overlay: View
    private lateinit var broken: View
    private lateinit var provider: Row
    private lateinit var model: Row
    private lateinit var listener: Row
    private lateinit var speaker: Row
    private lateinit var apps: Row
    private lateinit var phone: Row
    private var account: Account? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (!onboarded) {
            startActivity(Intent(this, OnboardingActivity::class.java))
            finish()
            return
        }
        problem = message()
        val page = page()
        page.put(ui.row().apply {
            setPadding(ui.dp(4), ui.dp(26), ui.dp(4), ui.dp(14))
            put(ui.image(R.drawable.ic_tap_mark), width = ui.dp(48), height = ui.dp(48), end = ui.dp(14))
            put(ui.column().apply { put(heading); put(status, ui.dp(2)) }, width = 0, weight = 1f, end = ui.dp(12))
            put(toggle, width = -2)
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = "android.widget.Switch"
                    info.isCheckable = true
                    info.isChecked = toggle.checked
                }
            }
            setOnClickListener { toggleWake() }
        })
        page.put(problem)
        overlay = Group(ui).apply {
            row(getString(R.string.overlay_needed), R.drawable.ic_apps) { allowOverlay(problem, ::refreshOverlay) }
                .detail = getString(R.string.overlay_needed_help)
        }.view
        page.put(overlay, ui.dp(8))
        val trouble = Group(ui)
        val reason = trouble.row(getString(R.string.phone_problem), R.drawable.ic_phone) { open<PhoneControlActivity>() }
        broken = trouble.view.apply { visibility = View.GONE }
        page.put(broken, ui.dp(8))
        page.put(section(R.string.home_assistant))
        page.put(Group(ui).apply {
            provider = row(getString(R.string.home_provider), runtime.providers.current.brand.logo) { open<ProviderActivity>() }
            model = row(getString(R.string.home_model), R.drawable.ic_model) { open<ProviderActivity>() }
        }.view)
        page.put(section(R.string.home_voice))
        page.put(Group(ui).apply {
            listener = row(getString(R.string.home_listener), R.drawable.ic_mic) { open<VoiceActivity>() }
            speaker = row(getString(R.string.home_speaker), R.drawable.ic_speaker) { open<VoiceActivity>() }
        }.view)
        page.put(section(R.string.home_phone))
        page.put(Group(ui).apply {
            apps = row(getString(R.string.apps_title), R.drawable.ic_apps) { open<AllowedAppsActivity>() }
            phone = row(getString(R.string.phone_title), R.drawable.ic_phone) { open<PhoneControlActivity>() }
        }.view)
        page.put(section(R.string.phone_trouble))
        page.put(Group(ui).apply { row(getString(R.string.logs_title), R.drawable.ic_logs) { open<LogActivity>() } }.view)
        show(page)
        scope.launch { runtime.wakeState.collect { refreshWake(it) } }
        scope.launch {
            runtime.phone.problem.collect {
                reason.detail = it.orEmpty()
                broken.visibility = if (it == null) View.GONE else View.VISIBLE
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing) return
        refreshOverlay()
        listener.value = getString(runtime.voice.listener.label)
        speaker.value = getString(if (runtime.voice.speaks) R.string.voice_on_phone else R.string.voice_off)
        apps.value = accessLabel(runtime.access.read())
        phone.value = getString(when {
            runtime.phone.serviceOn -> R.string.control_value_on
            runtime.phone.setUp -> R.string.wireless_title
            else -> R.string.control_value_off
        })
        attempt(problem) {
            val current = runtime.providers.current
            account = current.account()
            provider.value = if (account == null) getString(R.string.provider_signed_out) else current.model().group.ifEmpty { current.brand.name }
            model.enabled = account != null
            model.value = if (account == null) "" else current.model().name
        }
    }

    @Deprecated("Called by Android to deliver the permission result.")
    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grants)
        wake.onPermissionResult(code)
    }

    private fun refreshOverlay() {
        overlay.visibility = if (runtime.phone.serviceOn || Settings.canDrawOverlays(this)) View.GONE else View.VISIBLE
    }

    private fun toggleWake() {
        problem.say(null)
        if (runtime.wakeState.value.active) return wake.stop()
        val missing = when {
            !runtime.phone.setUp -> R.string.wake_needs_phone
            account == null -> R.string.wake_needs_account
            !runtime.access.read().granted -> R.string.task_choose_app
            else -> null
        }
        if (missing != null) problem.fail(getString(missing)) else wake.start()
    }

    private fun refreshWake(state: WakeState) {
        toggle.checked = state.active
        heading.setText(when {
            state == WakeState.MUTED -> R.string.home_muted
            state.active -> R.string.home_listening
            else -> R.string.home_off
        })
        status.setText(if (state == WakeState.LISTENING || state == WakeState.OFF) {
            if (state.active) R.string.home_listening_help else R.string.home_off_help
        } else state.label)
    }

    private fun accessLabel(access: AppAccess): String = when {
        access.allApps && access.excluded.isEmpty() -> getString(R.string.apps_all)
        access.allApps -> getString(R.string.apps_all_except, access.excluded.size)
        access.packages.isEmpty() -> getString(R.string.apps_none)
        else -> resources.getQuantityString(R.plurals.apps_selected, access.packages.size, access.packages.size)
    }

    private inline fun <reified T : TapScreen> open() = startActivity(Intent(this, T::class.java))
}
