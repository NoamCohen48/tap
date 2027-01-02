package io.github.noamcohen48.tap.driver

import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.SetText
import io.github.noamcohen48.tap.driver.engine.CommandContext
import io.github.noamcohen48.tap.protocol.CommandFailure
import io.github.noamcohen48.tap.protocol.ErrorDetail
import io.github.noamcohen48.tap.protocol.OperationRequirements

/**
 * `set_text`, `clear_text` and `perform_ime_action`: each resolves exactly one field and asks it, through
 * accessibility. The driver assumes nothing about how the app reacts: each reports only what Android
 * returned for the action. It never reads the field back or resolves the
 * selector again, because what the app does with the text (reformat, truncate, reject, copy
 * it elsewhere) is for the test to assert.
 */
class FieldCommands(
    private val objects: ElementAccess,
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
     * Accessibility `ACTION_IME_ENTER` on the one matching node: the field runs its configured
     * editor action (Search, Go, Send, Done, …) exactly as the keyboard's action key does. A node
     * that does not offer the action (not an editable field, or one without input focus) is
     * refused before input with `ACTION_REJECTED`. Pressing
     * Enter is not equivalent (`TextView` reports `IME_NULL`), so below API 30, where the action
     * does not exist, the command is refused before input rather than falling back to it.
     */
    fun performImeAction(
        context: CommandContext,
        target: CompiledSelector,
    ) {
        context.checkpoint()
        if (Build.VERSION.SDK_INT < OperationRequirements.IME_ACTION_API) {
            throw CommandFailure(
                ErrorCode.ERR_UNSUPPORTED,
                ErrorDetail.REQUIRES_API_30,
                "The keyboard action needs API 30 (this device is API ${Build.VERSION.SDK_INT})",
            )
        }
        val element = objects.resolveTarget(target, aim)
        val accepted =
            try {
                val node = element.accessibilityNodeInfo
                aim.at(element, node)
                val imeEnter = AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER
                // TextView answers true to the action whatever the view, so what the node offers is
                // the signal: an editable field offers it only while it has input focus.
                if (node.actionList.none { it.id == imeEnter.id }) {
                    throw CommandFailure(
                        ErrorCode.ERR_ACTION_REJECTED,
                        message = "The node does not offer the keyboard action (only an editable field with input focus does)",
                    )
                }
                context.markMutationStarted()
                node.performAction(imeEnter.id)
            } finally {
                element.recycle()
            }
        if (!accepted) throw CommandFailure(ErrorCode.ERR_ACTION_REJECTED, message = "The node refused ACTION_IME_ENTER")
    }
}
