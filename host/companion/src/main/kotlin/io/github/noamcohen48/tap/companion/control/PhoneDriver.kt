package io.github.noamcohen48.tap.companion.control

import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.CommandResult

/** Tap's hands and eyes on this phone, whichever way it got them. */
internal interface PhoneDriver {
    /** Runs one command. Fails with a `CommandException`, which says whether something may have been sent. */
    suspend fun execute(command: Command, timeoutMs: Long): CommandResult

    /** Opens the app with this launcher component. */
    fun openApp(launcher: String)

    fun openSettings()
}
