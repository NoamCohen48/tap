package io.github.noamcohen48.tap.driver

import android.app.Instrumentation
import android.view.KeyEvent
import android.view.accessibility.AccessibilityWindowInfo
import io.github.noamcohen48.tap.driver.engine.CommandContext

/**
 * The soft keyboard: whether one is showing (`device_info`) and `hide_keyboard`. "Showing" is an input-method window on screen, whatever the IME, rather
 * than a known keyboard's resource ids (Maestro) or a `dumpsys input_method` parse (Appium).
 */
internal class KeyboardCommands(
    private val instrumentation: Instrumentation,
) {
    private val keys = KeyPresses { instrumentation.uiAutomation }

    val shown: Boolean
        get() {
            val windows = instrumentation.uiAutomation.windows ?: return false
            try {
                return windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            } finally {
                @Suppress("DEPRECATION")
                windows.forEach(AccessibilityWindowInfo::recycle)
            }
        }

    /**
     * One Back key, which the IME consumes to hide itself; nothing is sent when no keyboard is
     * showing, so Back never reaches the app (Maestro presses it unconditionally). A keyboard
     * closing on its own between the check and the key still lets Back through. The
     * result is only that the key was injected: `UiDevice.pressBack` also waits a second for a
     * window change and reports false without one, which would call a sent key rejected.
     */
    fun hide(
        context: CommandContext,
        pace: Pace,
    ) {
        context.checkpoint()
        if (!shown) return
        context.markMutationStarted()
        keys.press(KeyEvent.KEYCODE_BACK, pace)
    }
}
