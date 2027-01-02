package io.github.noamcohen48.tap.companion

import android.app.Instrumentation
import android.app.UiAutomation
import android.content.ComponentName
import androidx.test.platform.app.InstrumentationRegistry
import io.github.noamcohen48.tap.companion.control.PhoneControlService
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import java.io.FileInputStream

/** Switches phone control on and off as Android's Accessibility settings do. */
internal object PhoneControlSwitch {
    private val instrumentation: Instrumentation = InstrumentationRegistry.getInstrumentation()

    suspend fun on() {
        val name = ComponentName(instrumentation.targetContext, PhoneControlService::class.java).flattenToString()
        // Ending the last run stopped the app, and Android starts the service again only after a change.
        if (PhoneControlService.running.value == null) shell("settings delete secure enabled_accessibility_services")
        shell("settings put secure enabled_accessibility_services $name")
        shell("settings put secure accessibility_enabled 1")
        withTimeout(10_000) { PhoneControlService.running.first { it != null } }
    }

    suspend fun off() {
        shell("settings delete secure enabled_accessibility_services")
        withTimeout(10_000) { PhoneControlService.running.first { it == null } }
    }

    /** A test run normally switches every accessibility service off. */
    fun shell(command: String): String =
        instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES).executeShellCommand(command)
            .use { FileInputStream(it.fileDescriptor).readBytes().decodeToString() }
}
