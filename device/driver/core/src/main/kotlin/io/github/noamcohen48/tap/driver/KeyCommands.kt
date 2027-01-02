package io.github.noamcohen48.tap.driver

import android.app.Instrumentation
import android.os.SystemClock
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.ViewConfiguration
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.PressKey
import io.github.noamcohen48.tap.api.v1.TypeText
import io.github.noamcohen48.tap.driver.engine.CommandContext
import io.github.noamcohen48.tap.protocol.CommandFailure
import io.github.noamcohen48.tap.protocol.ErrorDetail
import io.github.noamcohen48.tap.protocol.keyPressPlan
import io.github.noamcohen48.tap.protocol.keyPressesDurationMs

/**
 * `press_key` and `type_text`: key events into whatever has the input focus. They report only whether the
 * events were injected; what the app does with them is for the test to assert.
 */
internal class KeyCommands(
    private val instrumentation: Instrumentation,
) {
    private val keys = KeyPresses { instrumentation.uiAutomation }

    /**
     * Key injection is a mutation: it passes the gate and is never replayed. Every key, BACK and
     * HOME included, is a plain key code press: `UiDevice.pressBack`/`pressHome` wait for idle
     * first and report false when no window-content event follows within a second, which is
     * effect verification (a slow device got `ACTION_REJECTED` for a Back that happened). The
     * result is only whether the key events were injected; the test waits for the effect.
     *
     * Every press is a [keyPressPlan] that [KeyPresses] injects in real time, a long or held one
     * timed by this device's long-press timeout and key repeat delay. It must fit the remaining
     * deadline before any input, like a timed touch.
     */
    fun pressKey(
        context: CommandContext,
        command: PressKey,
        pace: Pace,
    ) {
        val keyCode = command.keyCode
        context.checkpoint()
        val longPressMs = ViewConfiguration.getLongPressTimeout().toLong()
        if (keyPressesDurationMs(command, longPressMs) > context.remainingMs()) {
            throw CommandFailure(
                ErrorCode.ERR_DEADLINE_EXCEEDED,
                message = "The key sequence does not fit in the remaining command deadline; no input was sent",
            )
        }
        context.markMutationStarted()
        keys.press(keyCode, keyPressPlan(command, longPressMs, ViewConfiguration.getKeyRepeatDelay().toLong()), pace)
    }

    /**
     * Injects [TypeText.getText] as key events wherever input focus is: no target, no click, no
     * settling. Reports whether every event was accepted; where the characters landed is for
     * the test to assert.
     */
    fun typeText(
        context: CommandContext,
        command: TypeText,
        pace: Pace,
    ) {
        context.checkpoint()
        val events =
            KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(command.text.toCharArray())
                ?: throw CommandFailure(
                    ErrorCode.ERR_INVALID_REQUEST,
                    detail = ErrorDetail.UNSUPPORTED_CHARACTERS,
                    message = "Text cannot be represented as Android key events",
                )
        // The first key event is the first input; everything after it is definitive.
        context.markMutationStarted()
        injectKeys(context, events, pace)
    }

    /**
     * Injects [events] in order until the deadline or a rejection, then releases every key
     * still down. A key that cannot be released is `INDETERMINATE`: the device may be left
     * with a stuck key.
     */
    private fun injectKeys(
        context: CommandContext,
        events: Array<KeyEvent>,
        pace: Pace,
    ) {
        val pressedKeys = PressedKeys()
        var rejected = false
        var deadlineExpired = false
        var released: Boolean
        try {
            for (event in events) {
                if (context.isExpired()) {
                    deadlineExpired = true
                    break
                }
                val now = SystemClock.uptimeMillis()
                val downTime = pressedKeys.downTimeFor(event.action, event.keyCode, now)
                val injected = instrumentation.uiAutomation.inject(event.at(downTime, now), sync = false, pace.awaitsAnimations)
                pressedKeys.record(event.action, event.keyCode, downTime, injected)
                if (!injected) {
                    rejected = true
                    break
                }
            }
        } finally {
            released =
                pressedKeys.releaseAll { keyCode, downTime ->
                    val release = KeyEvent(downTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, keyCode, 0)
                    instrumentation.uiAutomation.injectInputEvent(release, false)
                }
        }
        if (!released) throw CommandFailure(ErrorCode.ERR_INDETERMINATE, detail = ErrorDetail.KEY_RELEASE_FAILED)
        if (deadlineExpired) throw CommandFailure(ErrorCode.ERR_ACTION_REJECTED, detail = ErrorDetail.PARTIAL_INPUT)
        if (rejected) throw CommandFailure(ErrorCode.ERR_ACTION_REJECTED, detail = ErrorDetail.PARTIAL_INPUT.takeIf { pressedKeys.anyInjected })
    }

    /** This event re-stamped for injection now: [downTime] of its press, [eventTime] now. */
    private fun KeyEvent.at(
        downTime: Long,
        eventTime: Long,
    ): KeyEvent = KeyEvent(downTime, eventTime, action, keyCode, repeatCount, metaState, deviceId, scanCode, flags, source)
}
