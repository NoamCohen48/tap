package io.github.noamcohen48.tap.companion.ui

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import io.github.noamcohen48.tap.companion.R
import io.github.noamcohen48.tap.companion.voice.Listener
import io.github.noamcohen48.tap.companion.voice.Speaker

internal val Listener.label: Int get() = when (this) {
    Listener.ON_DEVICE -> R.string.voice_on_phone
    Listener.PHONE_SERVICE -> R.string.voice_phone_service
    Listener.BUILT_IN -> R.string.voice_built_in
}

/** How Tap hears and how it answers. */
class VoiceActivity : TapScreen() {
    private val speaker by lazy { Speaker(this) }
    private var speakerUsed = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val settings = runtime.voice
        val status = message()
        val page = page()
        page.put(section(R.string.home_listener))
        page.put(Group(ui).apply {
            val choices = settings.available().associateWith { option ->
                row(getString(option.label), end = Row.End.RADIO).apply { detail = getString(option.explanation) }
            }
            fun mark() = choices.forEach { (option, row) -> row.checked = option == settings.listener }
            choices.forEach { (option, row) -> row.onClick { settings.listener = option; mark() } }
            mark()
        }.view)
        page.put(section(R.string.home_speaker))
        page.put(Group(ui).apply {
            val speaks = row(getString(R.string.voice_speaks), end = Row.End.SWITCH)
            speaks.detail = getString(R.string.voice_speaks_help)
            speaks.checked = settings.speaks
            speaks.onClick { settings.speaks = !settings.speaks; speaks.checked = settings.speaks }
            row(getString(R.string.voice_sample), end = Row.End.NONE) {
                attempt(status) {
                    status.say(null)
                    speakerUsed = true
                    if (!speaker.speak(getString(R.string.voice_sample_text))) status.fail(getString(R.string.voice_no_speaker))
                }
            }
            row(getString(R.string.voice_android_settings)) {
                openFirst(Intent("com.android.settings.TTS_SETTINGS"), Intent(Settings.ACTION_SETTINGS))
            }
        }.view)
        page.put(status)
        show(page, toolbar(R.string.home_voice))
    }

    override fun onDestroy() {
        if (speakerUsed) speaker.close()
        super.onDestroy()
    }

    private val Listener.explanation: Int get() = when (this) {
        Listener.ON_DEVICE -> R.string.voice_on_phone_help
        Listener.PHONE_SERVICE -> R.string.voice_phone_service_help
        Listener.BUILT_IN -> R.string.voice_built_in_help
    }
}
