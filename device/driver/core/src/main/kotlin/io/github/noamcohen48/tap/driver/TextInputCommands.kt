package io.github.noamcohen48.tap.driver

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.SetText
import io.github.noamcohen48.tap.api.v1.TypeText
import io.github.noamcohen48.tap.driver.engine.CommandContext
import io.github.noamcohen48.tap.protocol.CommandFailure
import io.github.noamcohen48.tap.protocol.ErrorDetail

/**
 * `set_text`, `clear_text` and `type_text`. The driver assumes nothing about how the app reacts
 * to input: `set_text`/`clear_text` resolve exactly one node and act on it, `type_text` injects
 * key events into the current focus, and each reports only what Android returned for the
 * action or key events. It never reads the field back or resolves the
 * selector again, because what the app does with the text (reformat, truncate, reject, copy
 * it elsewhere) is for the test to assert.
 */
internal class TextInputCommands(
    private val instrumentation: Instrumentation,
    private val objects: UiObjectAccess,
    private val aim: InputAim,
) {
    fun setText(
        context: CommandContext,
        command: SetText,
        target: CompiledSelector,
    ) = performSetText(context, target, command.text)

    fun clearText(
        context: CommandContext,
        target: CompiledSelector,
    ) = performSetText(context, target, "")

    /**
     * Accessibility `ACTION_SET_TEXT` on the resolved node. `ACTION_REJECTED` when the node
     * refuses the action (not editable, disabled, a view that does not implement it).
     */
    private fun performSetText(
        context: CommandContext,
        target: CompiledSelector,
        text: String,
    ) {
        context.checkpoint()
        val element = objects.resolveTarget(target, aim)
        val accepted =
            try {
                val node = element.accessibilityNodeInfo
                aim.at(element, node)
                val arguments = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
                context.markMutationStarted()
                node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
            } finally {
                element.recycle()
            }
        if (!accepted) throw CommandFailure(ErrorCode.ERR_ACTION_REJECTED, message = "The node refused ACTION_SET_TEXT")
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
