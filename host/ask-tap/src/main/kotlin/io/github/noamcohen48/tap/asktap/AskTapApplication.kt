package io.github.noamcohen48.tap.asktap

import android.app.Application
import io.github.noamcohen48.tap.asktap.control.PhoneControl
import io.github.noamcohen48.tap.asktap.model.ModelProviders
import io.github.noamcohen48.tap.asktap.model.chatgpt.ChatGpt
import io.github.noamcohen48.tap.asktap.model.computer.Computer
import io.github.noamcohen48.tap.asktap.model.custom.Custom
import io.github.noamcohen48.tap.asktap.voice.MicWatch
import io.github.noamcohen48.tap.asktap.voice.VoiceSettings
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

/** Activity recreation keeps the same phone pairing and shell connection. */
class AskTapApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        TapLog.open(File(filesDir, "log.txt"))
        val android = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, failure ->
            TapLog.fail("app", "Crash in ${thread.name}", failure)
            android?.uncaughtException(thread, failure)
        }
    }

    internal val wakeState = MutableStateFlow(WakeState.OFF)
    internal val wirelessHost by lazy { WirelessHost(this) }
    internal val phone by lazy { PhoneControl(this, wirelessHost) }
    internal val providers by lazy { ModelProviders(listOf(ChatGpt(this), Computer(this), Custom(this)), getSharedPreferences("providers", MODE_PRIVATE)) }
    internal val access by lazy { AppAccessSettings(this) }
    internal val mic by lazy { MicWatch(this) }
    internal val voice by lazy { VoiceSettings(this) }
}
