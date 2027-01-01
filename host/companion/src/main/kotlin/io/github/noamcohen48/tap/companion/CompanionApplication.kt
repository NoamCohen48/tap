package io.github.noamcohen48.tap.companion

import android.app.Application
import io.github.noamcohen48.tap.companion.model.ChatGptAccount

/** Activity recreation keeps the same phone pairing and shell connection. */
class CompanionApplication : Application() {
    internal val wirelessHost by lazy { WirelessHost(this) }
    internal val chatGpt by lazy { ChatGptAccount(this) }
}
