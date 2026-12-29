package io.github.noamcohen48.tap.driver

import android.accessibilityservice.AccessibilityService
import android.app.Instrumentation
import android.graphics.Point
import android.view.Display
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.Fling
import io.github.noamcohen48.tap.api.v1.MultiTap
import io.github.noamcohen48.tap.api.v1.OpenSystemPanel
import io.github.noamcohen48.tap.api.v1.Pinch
import io.github.noamcohen48.tap.api.v1.PinchDirection
import io.github.noamcohen48.tap.api.v1.PressKey
import io.github.noamcohen48.tap.api.v1.Scroll
import io.github.noamcohen48.tap.api.v1.Swipe
import io.github.noamcohen48.tap.api.v1.SystemPanel
import io.github.noamcohen48.tap.api.v1.Tap
import io.github.noamcohen48.tap.api.v1.TimedPress
import io.github.noamcohen48.tap.driver.engine.CommandContext
import io.github.noamcohen48.tap.protocol.CommandFailure
import io.github.noamcohen48.tap.protocol.DEFAULT_GESTURE_PERCENT
import io.github.noamcohen48.tap.protocol.DEFAULT_TAP_INTERVAL_MS
import io.github.noamcohen48.tap.protocol.multiTapDurationMs

/**
 * Element gestures (`tap`, `long_tap`, `double_tap`, `drag`, `swipe`, `scroll`, `fling`,
 * `pinch`), `press_key` and `open_system_panel`. Every gesture resolves each element it uses
 * to exactly one match before any input, and reports only whether the input was injected: what
 * the app did with it is for the test to observe.
 */
internal class GestureCommands(
    private val instrumentation: Instrumentation,
    private val device: UiDevice,
    private val objects: UiObjectAccess,
    private val reachability: TouchReachability,
    private val visibleBounds: VisibleBounds,
    private val faults: FaultHooks,
) {
    // The pipeline executes commands serially; reset by DriverCommandEngine before each call.
    var touchFeedback: io.github.noamcohen48.tap.api.v1.TouchFeedback? = null
        private set

    fun resetFeedback() {
        touchFeedback = null
    }

    private val pointer = PointerGestures({ instrumentation.uiAutomation }, instrumentation.context.resources.displayMetrics.density)

    /**
     * Taps the one matching node's visible centre, whatever its state: what the app does with it
     * is for the test. On the default display the touch goes to the point the occlusion check
     * passed, not through `UiObject2.click`, which would refresh the node again after the
     * mutation gate; [PointerGestures] cannot target another display, so a node there keeps it.
     */
    fun tap(
        context: CommandContext,
        command: Tap,
        target: CompiledSelector,
    ) = gesture(context, target, ::center) { element, point ->
        faults.beforeTapClick(command, context.requestId)
        if (element.displayId == Display.DEFAULT_DISPLAY) pointer.tap(point) else element.click()
        faults.afterTapClick(command, context.requestId)
    }

    /** Long-presses the one matching node's visible centre, as for [tap]. */
    fun longTap(
        context: CommandContext,
        target: CompiledSelector,
    ) = gesture(context, target, ::center) { element, point ->
        if (element.displayId == Display.DEFAULT_DISPLAY) pointer.longTap(point) else element.longClick()
    }

    fun multiTap(
        context: CommandContext,
        command: MultiTap,
        target: CompiledSelector,
    ) {
        val interval = if (command.hasIntervalMs()) command.intervalMs else DEFAULT_TAP_INTERVAL_MS
        gesture(context, target, ::center, multiTapDurationMs(command.count, interval), true) { _, point ->
            pointer.multiTap(point, command.count, interval)
        }
    }

    fun hold(
        context: CommandContext,
        command: TimedPress,
        target: CompiledSelector,
    ) = gesture(context, target, ::center, command.durationMs, true) { _, point ->
        pointer.hold(point, command.durationMs)
    }

    /** Two taps on the element's visible centre as one gesture (Android's double-tap timing). */
    fun doubleTap(
        context: CommandContext,
        target: CompiledSelector,
    ) = gesture(context, target, ::center) { _, point ->
        pointer.doubleTap(point)
    }

    /**
     * Long-presses the source element's centre, moves to the destination element's centre, holds
     * and releases. Both elements resolve to exactly one match before any input; the destination
     * is only needed for its centre, so it is released before the gesture starts.
     */
    fun drag(
        context: CommandContext,
        source: CompiledSelector,
        destination: CompiledSelector,
    ) {
        context.checkpoint()
        val to =
            objects.resolveTarget(destination).let { element ->
                try {
                    center(element)
                } finally {
                    element.recycle()
                }
            }
        gesture(context, source, ::center) { _, from ->
            touchFeedback =
                touchFeedback
                    ?.toBuilder()
                    ?.setEndX(to.x)
                    ?.setEndY(to.y)
                    ?.build()
            pointer.drag(from, to)
        }
    }

    /**
     * Two fingers apart ([PinchDirection.PINCH_OPEN]) or together across the element. The
     * occlusion check uses the element's centre, where the fingers start or end.
     */
    fun pinch(
        context: CommandContext,
        command: Pinch,
        target: CompiledSelector,
    ) = gesture(context, target, TouchPoints::center) { element, _ ->
        val percent = fraction(if (command.hasPercent()) command.percent else DEFAULT_GESTURE_PERCENT)
        when (command.direction) {
            PinchDirection.PINCH_OPEN -> element.pinchOpen(percent)
            PinchDirection.PINCH_CLOSE -> element.pinchClose(percent)
            else -> throw CommandFailure(ErrorCode.ERR_INVALID_REQUEST, message = "A pinch direction is required")
        }
    }

    /**
     * A fast swipe across the whole element towards the content edge [Fling.getDirection] names
     * (as `scroll`: DOWN reveals content below, so the finger moves up). Unlike
     * `UiObject2.fling`, it does not wait for scrolling to end or guess whether more content is
     * left: that is for the test to observe.
     */
    fun fling(
        context: CommandContext,
        command: Fling,
        target: CompiledSelector,
    ) = gesture(context, target, { TouchPoints.scrollStart(it, uiDirection(command.direction)) }) { element, _ ->
        val finger =
            when (uiDirection(command.direction)) {
                androidx.test.uiautomator.Direction.UP -> androidx.test.uiautomator.Direction.DOWN
                androidx.test.uiautomator.Direction.DOWN -> androidx.test.uiautomator.Direction.UP
                androidx.test.uiautomator.Direction.LEFT -> androidx.test.uiautomator.Direction.RIGHT
                androidx.test.uiautomator.Direction.RIGHT -> androidx.test.uiautomator.Direction.LEFT
            }
        val density = instrumentation.context.resources.displayMetrics.density
        element.swipe(finger, 1f, (FLING_SPEED_DP_PER_S * density).toInt())
    }

    /** Finger gesture across the element. */
    fun swipe(
        context: CommandContext,
        command: Swipe,
        target: CompiledSelector,
    ) = gesture(context, target, { TouchPoints.swipeStart(it, uiDirection(command.direction)) }) { element, _ ->
        val distance = if (command.hasDistancePercent()) command.distancePercent else DEFAULT_GESTURE_PERCENT
        element.swipe(uiDirection(command.direction), fraction(distance))
    }

    /**
     * One scroll gesture across the element, whatever its state. UiAutomator's own "can scroll
     * further" guess is not reported: whether content moved is for the test to observe.
     */
    fun scroll(
        context: CommandContext,
        command: Scroll,
        target: CompiledSelector,
    ) = gesture(context, target, { TouchPoints.scrollStart(it, uiDirection(command.direction)) }) { element, _ ->
        val distance = if (command.hasDistancePercent()) command.distancePercent else DEFAULT_GESTURE_PERCENT
        element.scroll(uiDirection(command.direction), fraction(distance))
        Unit
    }

    /**
     * Key injection is a mutation: it passes the gate and is never replayed. Every key, BACK and
     * HOME included, is a plain key code press: `UiDevice.pressBack`/`pressHome` wait for idle
     * first and report false when no window-content event follows within a second, which is
     * effect verification (a slow device got `ACTION_REJECTED` for a Back that happened). The
     * result is only whether the key events were injected; the test waits for the effect.
     */
    fun pressKey(
        context: CommandContext,
        command: PressKey,
    ) {
        val keyCode = command.keyCode
        context.checkpoint()
        context.markMutationStarted()
        val injected = device.pressKeyCode(keyCode)
        if (!injected) throw CommandFailure(ErrorCode.ERR_ACTION_REJECTED, message = "Key $keyCode was not injected")
    }

    /**
     * Opens the notification shade or quick settings with the accessibility global action, as
     * `UiDevice.openNotification`/`openQuickSettings` do but without their `waitForIdle` first.
     * The result is only whether the system accepted the action; the test waits for the panel.
     */
    fun openSystemPanel(
        context: CommandContext,
        command: OpenSystemPanel,
    ) {
        val action =
            when (command.panel) {
                SystemPanel.SYSTEM_PANEL_NOTIFICATIONS -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
                SystemPanel.SYSTEM_PANEL_QUICK_SETTINGS -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
                else -> throw CommandFailure(ErrorCode.ERR_INVALID_REQUEST, message = "A panel is required")
            }
        context.checkpoint()
        context.markMutationStarted()
        val performed = instrumentation.uiAutomation.performGlobalAction(action)
        if (!performed) throw CommandFailure(ErrorCode.ERR_ACTION_REJECTED, message = "The system refused to open ${command.panel}")
    }

    /**
     * Shared shape of every single-target gesture: checkpoint, resolve exactly one target, check
     * the finger would land in its window ([touchDown], [TouchReachability]), pass the mutation
     * gate, act, recycle. Everything before the gate promises no input; everything after it is
     * definitive. [action] gets the checked touch point. [PointerGestures] injects there without
     * reading the node again; it targets the default display only, so tap and long tap on another
     * display use `UiObject2` (double tap and drag do not check). The `UiObject2` gestures (swipe,
     * scroll, fling, pinch) refresh the node once more, so a node that goes stale in between is
     * `STALE_DURING_COMMAND`.
     */

    /**
     * Where [PointerGestures] puts the finger down: the node's visible centre, as `UiObject2`
     * computes it but clipped to its window's real frame ([VisibleBounds]). The gestures that
     * `UiObject2` injects itself (swipe, scroll, fling, pinch) keep [TouchPoints], so the
     * occlusion check tests the point that is touched.
     */
    private fun center(element: UiObject2): Point = visibleBounds.center(element.accessibilityNodeInfo)

    private inline fun gesture(
        context: CommandContext,
        target: CompiledSelector,
        touchDown: (UiObject2) -> Point,
        minimumDurationMs: Long = 0,
        defaultDisplayOnly: Boolean = false,
        action: (UiObject2, Point) -> Unit,
    ) {
        context.checkpoint()
        val element = objects.resolveTarget(target)
        try {
            val point = touchDown(element)
            reachability.requireReachable(element, point)
            if (defaultDisplayOnly && element.displayId != Display.DEFAULT_DISPLAY) {
                throw CommandFailure(ErrorCode.ERR_UNSUPPORTED, message = "Timed presses and counted taps require the default display")
            }
            if (minimumDurationMs > context.remainingMs()) {
                throw CommandFailure(
                    ErrorCode.ERR_DEADLINE_EXCEEDED,
                    message = "The touch sequence does not fit in the remaining command deadline; no input was sent",
                )
            }
            // Snapshot before the gate, while the node is still valid. Other displays are not
            // shown by the watcher's default-display video, so never publish their geometry.
            val feedback =
                if (element.displayId == Display.DEFAULT_DISPLAY) {
                    val bounds = element.visibleBounds
                    io.github.noamcohen48.tap.api.v1.TouchFeedback
                        .newBuilder()
                        .setDisplayWidth(device.displayWidth)
                        .setDisplayHeight(device.displayHeight)
                        .setX(point.x)
                        .setY(point.y)
                        .setBounds(
                            io.github.noamcohen48.tap.api.v1.Bounds
                                .newBuilder()
                                .setLeft(bounds.left)
                                .setTop(bounds.top)
                                .setRight(bounds.right)
                                .setBottom(bounds.bottom),
                        ).build()
                } else {
                    null
                }
            // Atomically refuses on cancel, deadline, or a poisoned session; otherwise
            // cancellation is ignored from here on and the gesture result is definitive.
            context.markMutationStarted()
            touchFeedback = feedback
            action(element, point)
        } finally {
            element.recycle()
        }
    }

    private companion object {
        /** AndroidX `UiObject2` default fling speed. */
        const val FLING_SPEED_DP_PER_S = 7_500
    }
}
