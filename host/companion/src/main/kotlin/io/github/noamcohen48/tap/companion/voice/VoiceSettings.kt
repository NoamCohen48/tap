package io.github.noamcohen48.tap.companion.voice

import android.content.Context
import android.os.Build
import android.speech.SpeechRecognizer

/** Who turns the request into text. The wake phrase always uses the bundled model. */
internal enum class Listener { ON_DEVICE, PHONE_SERVICE, BUILT_IN }

internal class VoiceSettings(private val context: Context) {
    private val preferences = context.getSharedPreferences("voice", Context.MODE_PRIVATE)

    fun available(): List<Listener> = Listener.entries.filter {
        when (it) {
            Listener.ON_DEVICE -> Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
            Listener.PHONE_SERVICE -> SpeechRecognizer.isRecognitionAvailable(context)
            Listener.BUILT_IN -> true
        }
    }

    /** The saved choice while the phone still offers it. The phone's online service is never a default. */
    var listener: Listener
        get() {
            val offered = available()
            return offered.firstOrNull { it.name == preferences.getString("listener", null) }
                ?: offered.first { it != Listener.PHONE_SERVICE }
        }
        set(value) { preferences.edit().putString("listener", value.name).apply() }

    var speaks: Boolean
        get() = preferences.getBoolean("speaks", true)
        set(value) { preferences.edit().putBoolean("speaks", value).apply() }
}
