package io.github.noamcohen48.tap.driver

import android.accessibilityservice.AccessibilityService
import android.app.Instrumentation
import android.app.UiAutomation
import android.graphics.Point
import android.os.Build
import android.os.SystemClock
import android.view.Display
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.uiautomator.UiObject2
import io.github.noamcohen48.tap.api.v1.Direction
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.Fling
import io.github.noamcohen48.tap.api.v1.MultiTap
import io.github.noamcohen48.tap.api.v1.OpenSystemPanel
import io.github.noamcohen48.tap.api.v1.OutsideTouch
import io.github.noamcohen48.tap.api.v1.Pinch
import io.github.noamcohen48.tap.api.v1.PinchDirection
import io.github.noamcohen48.tap.api.v1.PressKey
import io.github.noamcohen48.tap.api.v1.Scroll
import io.github.noamcohen48.tap.api.v1.ScrollObservation
import io.github.noamcohen48.tap.api.v1.Swipe
import io.github.noamcohen48.tap.api.v1.SystemPanel
import io.github.noamcohen48.tap.api.v1.Tap
import io.github.noamcohen48.tap.api.v1.TapOutsidePanel
import io.github.noamcohen48.tap.api.v1.TimedPress
import io.github.noamcohen48.tap.driver.engine.CommandContext
import io.github.noamcohen48.tap.protocol.CommandFailure
import io.github.noamcohen48.tap.protocol.DEFAULT_GESTURE_PERCENT
import io.github.noamcohen48.tap.protocol.DEFAULT_TAP_INTERVAL_MS
import io.github.noamcohen48.tap.protocol.ScrollEvidence
import io.github.noamcohen48.tap.protocol.keyPressPlan
import io.github.noamcohen48.tap.protocol.keyPressesDurationMs
import io.github.noamcohen48.tap.protocol.multiTapDurationMs
import io.github.noamcohen48.tap.wire.v1.TapContact

internal data class ObservedTap(val timeNs: Long, val contact: TapContact)

/**
 * Element gestures (`tap`, `long_tap`, `double_tap`, `drag`, `swipe`, `scroll`, `fling`,
 * `pinch`, `tap_outside_panel`), `press_key` and `open_system_panel`. Every gesture resolves each element it uses
 * to exactly one match before any input, and reports only whether the input was injected (a
 * scroll or fling also says what the element itself reported about its scrolling): what the app
 * did with it is for the test to observe.
 */
internal class GestureCommands(
    private val instrumentation: Instrumentation,
    private val objects: UiObjectAccess,
    private val reachability: TouchReachability,
    private val visibleBounds: VisibleBounds,
    private val outsidePanel: OutsidePanel,
    private val faults: FaultHooks,
    private val events: ToastWatcher,
    private val aim: InputAim,
    private val displays: TouchDisplays,
) {
    private val keys = KeyPresses { instrumentation.uiAutomation }
    private val pointer = PointerGestures(FingerInjector { instrumentation.uiAutomation }, displays::density)

    /**
     * Taps the one matching node's visible centre, whatever its state: what the app does with it
     * is for the test. On the default display the touch goes to the point the occlusion check
     * passed, not through `UiObject2.click`, which would refresh the node again after the
     * mutation gate; a node on another display keeps it, which touches that display.
     */
    fun tap(
        context: CommandContext,
        command: Tap,
        target: CompiledSelector,
        pace: Pace,
        observe: (ObservedTap) -> Unit,
    ) = gesture(context, target, ::center) { element, point ->
        faults.beforeTapClick(command, context.requestId)
        if (element.displayId == Display.DEFAULT_DISPLAY) pointer.tap(point, element.displayId, pace, onContact(element, point, observe)) else element.click()
        faults.afterTapClick(command, context.requestId)
    }

    /** Long-presses the one matching node's visible centre, as for [tap]. */
    fun longTap(
        context: CommandContext,
        target: CompiledSelector,
        pace: Pace,
        observe: (ObservedTap) -> Unit,
    ) = gesture(context, target, ::center) { element, point ->
        if (element.displayId == Display.DEFAULT_DISPLAY) pointer.longTap(point, element.displayId, pace, onContact(element, point, observe)) else element.longClick()
    }

    fun multiTap(context: CommandContext, command: MultiTap, target: CompiledSelector, pace: Pace, observe: (ObservedTap) -> Unit) {
        val interval = if (command.hasIntervalMs()) command.intervalMs else DEFAULT_TAP_INTERVAL_MS
        gesture(context, target, ::center, multiTapDurationMs(command.count, interval)) { element, point ->
            pointer.multiTap(point, element.displayId, pace, command.count, interval, onContact(element, point, observe))
        }
    }

    fun hold(
        context: CommandContext,
        command: TimedPress,
        target: CompiledSelector,
        pace: Pace,
        observe: (ObservedTap) -> Unit,
    ) = gesture(context, target, ::center, command.durationMs) { element, point ->
        pointer.hold(point, element.displayId, pace, command.durationMs, onContact(element, point, observe))
    }

    /**
     * One tap outside the panel that holds the one matching node ([OutsidePanel]). The node only
     * names the panel: it need not be touchable itself. Every refusal comes before input.
     */
    fun tapOutsidePanel(
        context: CommandContext,
        command: TapOutsidePanel,
        target: CompiledSelector,
        pace: Pace,
        observe: (ObservedTap) -> Unit,
    ): OutsideTouch {
        context.checkpoint()
        val element = objects.resolveTarget(target, aim)
        try {
            aim.at(element) { element.visibleBounds }
            if (displays.of(element) != Display.DEFAULT_DISPLAY) {
                throw CommandFailure(ErrorCode.ERR_UNSUPPORTED, message = "A tap outside a panel requires the default display")
            }
            val placement = outsidePanel.place(element.accessibilityNodeInfo, command.allowReachBelow)
            context.markMutationStarted()
            pointer.tap(placement.point, element.displayId, pace, onContact(element, placement.point, observe))
            aim.touched(element, placement.point)
            return OutsideTouch
                .newBuilder()
                .setX(placement.point.x)
                .setY(placement.point.y)
                .setPanel(placement.description)
                .build()
        } finally {
            element.recycle()
        }
    }

    /** Two taps on the element's visible centre as one gesture (Android's double-tap timing). */
    fun doubleTap(
        context: CommandContext,
        target: CompiledSelector,
        pace: Pace,
        observe: (ObservedTap) -> Unit,
    ) = gesture(context, target, ::center) { element, point ->
        pointer.doubleTap(point, element.displayId, pace, onContact(element, point, observe))
    }

    /** Reports the contact for recordings, which show the default display: a touch elsewhere has no place in them. */
    private fun onContact(element: UiObject2, point: Point, observe: (ObservedTap) -> Unit): (Long) -> Unit {
        if (element.displayId != Display.DEFAULT_DISPLAY) return {}
        val display = try {
            visibleBounds.display(Display.DEFAULT_DISPLAY)
        } catch (_: RuntimeException) {
            return {}
        }
        if (!display.contains(point.x, point.y)) return {}
        val contact = TapContact.newBuilder()
            .setXFraction((point.x + 0.5f) / display.width())
            .setYFraction((point.y + 0.5f) / display.height())
            .setDisplayWidth(display.width())
            .setDisplayHeight(display.height())
            .build()
        return { timeNs -> observe(ObservedTap(timeNs, contact)) }
    }

    /**
     * Long-presses the source element's centre, moves to the destination element's centre, holds
     * and releases. Both elements resolve to exactly one match before any input; the destination
     * is only needed for its centre and display, so it is released before the gesture starts. The
     * two must be on the same display.
     */
    fun drag(
        context: CommandContext,
        source: CompiledSelector,
        destination: CompiledSelector,
        pace: Pace,
    ) {
        context.checkpoint()
        val (to, toDisplay) =
            objects.resolveTarget(destination).let { element ->
                try {
                    visibleBounds.center(element.accessibilityNodeInfo) to displays.of(element)
                } finally {
                    element.recycle()
                }
            }
        gesture(context, source, { element ->
            requireSameDisplay(element.displayId, toDisplay)
            center(element)
        }) { element, from -> pointer.drag(from, to, element.displayId, pace) }
    }

    /**
     * Two fingers apart ([PinchDirection.PINCH_OPEN]) or together across the element. The
     * occlusion check uses the element's centre, where the fingers start or end.
     */
    fun pinch(
        context: CommandContext,
        command: Pinch,
        target: CompiledSelector,
    ) = gesture(context, target, { aimed(it, TouchPoints.center(it)) }) { element, _ ->
        val percent = fraction(if (command.hasPercent()) command.percent else DEFAULT_GESTURE_PERCENT)
        when (command.direction) {
            PinchDirection.PINCH_OPEN -> element.pinchOpen(percent)
            PinchDirection.PINCH_CLOSE -> element.pinchClose(percent)
            else -> throw CommandFailure(ErrorCode.ERR_INVALID_REQUEST, message = "A pinch direction is required")
        }
    }

    /**
     * A fast swipe across the whole element towards the content edge [Fling.getDirection] names
     * (as `scroll`: DOWN reveals content below, so the finger moves up). The content keeps moving
     * after the finger lifts, so the edge is only known once it stops: this waits, bounded, until
     * the element sends no more scroll events and its rows stay in place (a Compose list sends no
     * events at all), and content still moving then has no known edge.
     * At the fast pace nothing is waited for, and the edge is unknown.
     * `UiObject2.fling`'s Boolean is not used: it is also false when no scroll event came at all.
     */
    fun fling(
        context: CommandContext,
        command: Fling,
        target: CompiledSelector,
        pace: Pace,
    ): ScrollObservation {
        val evidence = ScrollEvidence(command.direction)
        var settled = false
        gesture(context, target, { aimed(it, TouchPoints.scrollStart(it, uiDirection(command.direction))) }) { element, _ ->
            val finger =
                when (uiDirection(command.direction)) {
                    androidx.test.uiautomator.Direction.UP -> androidx.test.uiautomator.Direction.DOWN
                    androidx.test.uiautomator.Direction.DOWN -> androidx.test.uiautomator.Direction.UP
                    androidx.test.uiautomator.Direction.LEFT -> androidx.test.uiautomator.Direction.RIGHT
                    androidx.test.uiautomator.Direction.RIGHT -> androidx.test.uiautomator.Direction.LEFT
                }
            val density = instrumentation.context.resources.displayMetrics.density
            val node = element.accessibilityNodeInfo
            val content = ScrolledContent(node)
            val before = content.read()
            observed(node, command.direction, evidence) {
                element.swipe(finger, 1f, (FLING_SPEED_DP_PER_S * density).toInt())
                // The input is sent: running out of time or a cancel only leaves the edge unknown.
                if (!pace.awaitsMomentum) return@observed
                settled =
                    evidence.awaitQuiet(
                        FLING_QUIET_MS,
                        minOf(FLING_SETTLE_MS, context.remainingMs() - REPLY_MARGIN_MS),
                        context::nowMs,
                        before,
                        content::read,
                    ) { ms ->
                        context.sleep(ms)
                        !context.isCancelRequested
                    }
            }
            if (settled) readOffered(context, node, command.direction, evidence)
            forgetCachedNodes()
        }
        return evidence.snapshot(settled)
    }

    /** Finger gesture across the element. */
    fun swipe(
        context: CommandContext,
        command: Swipe,
        target: CompiledSelector,
    ) = gesture(context, target, { aimed(it, TouchPoints.swipeStart(it, uiDirection(command.direction))) }) { element, _ ->
        val distance = if (command.hasDistancePercent()) command.distancePercent else DEFAULT_GESTURE_PERCENT
        element.swipe(uiDirection(command.direction), fraction(distance))
    }

    /** One scroll segment; only what the element itself reports contributes scroll evidence. */
    fun scroll(
        context: CommandContext,
        command: Scroll,
        target: CompiledSelector,
        pace: Pace,
    ): ScrollObservation {
        val evidence = ScrollEvidence(command.direction)
        val direction = uiDirection(command.direction)
        val distance = fraction(if (command.hasDistancePercent()) command.distancePercent else DEFAULT_GESTURE_PERCENT)
        lateinit var end: Point
        gesture(context, target, { element ->
            val path = TouchPoints.scrollPath(element, direction, distance)
            end = path.second
            aimed(element, path.first)
        }) { element, start ->
            val node = element.accessibilityNodeInfo
            observed(node, command.direction, evidence) {
                // UiObject2.scroll waits up to a second for an edge result we discard.
                // Tap already observes this target. Other displays keep the AndroidX path.
                if (element.displayId == Display.DEFAULT_DISPLAY) {
                    pointer.scroll(start, end, element.displayId, pace)
                } else {
                    element.scroll(direction, distance)
                }
            }
            readOffered(context, node, command.direction, evidence)
            forgetCachedNodes()
        }
        return evidence.snapshot()
    }

    /**
     * Adds the directional scroll actions [node] offers now to [evidence]. The input is already
     * sent, so a node that is gone or cannot be read only adds nothing.
     */
    private fun readOffered(
        context: CommandContext,
        node: AccessibilityNodeInfo,
        direction: Direction,
        evidence: ScrollEvidence,
    ) {
        if (context.remainingMs() <= REPLY_MARGIN_MS) return
        val up = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP
        val down = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN
        val left = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT
        val right = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT
        val (further, back) =
            when (uiDirection(direction)) {
                androidx.test.uiautomator.Direction.UP -> up to down
                androidx.test.uiautomator.Direction.DOWN -> down to up
                androidx.test.uiautomator.Direction.LEFT -> left to right
                androidx.test.uiautomator.Direction.RIGHT -> right to left
            }
        try {
            if (!node.refresh()) return
            val actions = node.actionList
            evidence.offers(further = further in actions, back = back in actions)
        } catch (_: RuntimeException) {
            // No evidence.
        }
    }

    /**
     * Drops the accessibility nodes cached in this process, so that the next lookup sees the rows
     * now on screen. Normally the app's events do that, but a Compose list sends none when it
     * scrolls: right after a fling to its end, a lookup did not find the last row (API 34).
     */
    private fun forgetCachedNodes() {
        try {
            forgetCachedNodes(instrumentation.uiAutomation)
        } catch (_: RuntimeException) {
            // The input is already sent: its result stands.
        }
    }

    /** Runs [action] while [evidence] collects the scroll events whose source is [node]. */
    private inline fun observed(
        node: AccessibilityNodeInfo,
        direction: Direction,
        evidence: ScrollEvidence,
        crossinline action: () -> Unit,
    ) {
        val since = SystemClock.uptimeMillis()
        val vertical = direction == Direction.DIR_UP || direction == Direction.DIR_DOWN
        events.observeScroll({ event ->
            if (event.eventTime >= since) {
                // Evidence failure must not crash the shared accessibility callback thread.
                val source =
                    try {
                        event.source
                    } catch (_: RuntimeException) {
                        null
                    }
                try {
                    if (source != null && source == node) {
                        val delta =
                            if (Build.VERSION.SDK_INT >= 28) {
                                if (vertical) event.scrollDeltaY else event.scrollDeltaX
                            } else {
                                0
                            }
                        evidence.observe(
                            if (vertical) event.scrollY else event.scrollX,
                            if (vertical) event.maxScrollY else event.maxScrollX,
                            delta,
                        )
                    }
                } finally {
                    source?.recycle()
                }
            }
        }) { action() }
    }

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
     * a touch can reach its display ([TouchDisplays]) and would land in its window ([touchDown],
     * [TouchReachability]), pass the mutation gate, act, recycle. Everything before the gate
     * promises no input; everything after it is definitive. [action] gets the checked touch point.
     * [PointerGestures] injects there, on the element's display, without reading the node again;
     * tap, long tap and scroll on another display use `UiObject2`. The `UiObject2` gestures (swipe,
     * scroll, fling, pinch) refresh the node once more, so a node that goes stale in between is
     * `STALE_DURING_COMMAND`.
     */

    /**
     * Where [PointerGestures] puts the finger down: the node's visible centre, as `UiObject2`
     * computes it but clipped to its window's real frame ([VisibleBounds]). The gestures that
     * `UiObject2` injects itself (swipe, scroll, fling, pinch) keep [TouchPoints], so the
     * occlusion check tests the point that is touched.
     */
    private fun center(element: UiObject2): Point {
        val bounds = visibleBounds.of(element.accessibilityNodeInfo)
        aim.at(element) { bounds }
        return Point(bounds.centerX(), bounds.centerY())
    }

    private fun aimed(
        element: UiObject2,
        point: Point,
    ): Point {
        aim.at(element) { element.visibleBounds }
        return point
    }

    private inline fun gesture(
        context: CommandContext,
        target: CompiledSelector,
        touchDown: (UiObject2) -> Point,
        minimumDurationMs: Long = 0,
        action: (UiObject2, Point) -> Unit,
    ) {
        context.checkpoint()
        val resolved = objects.resolve(target, aim::ambiguous)
        val element = resolved.element ?: throw CommandFailure(requireNotNull(resolved.errorCode))
        try {
            displays.of(element)
            val point = touchDown(element)
            reachability.requireReachable(element, point)
            if (minimumDurationMs > context.remainingMs()) {
                throw CommandFailure(
                    ErrorCode.ERR_DEADLINE_EXCEEDED,
                    message = "The touch sequence does not fit in the remaining command deadline; no input was sent",
                )
            }
            // Atomically refuses on cancel, deadline, or a poisoned session; otherwise
            // cancellation is ignored from here on and the gesture result is definitive.
            context.markMutationStarted()
            action(element, point)
            aim.touched(element, point)
        } finally {
            element.recycle()
        }
    }

    private companion object {
        /** AndroidX `UiObject2` default fling speed. */
        const val FLING_SPEED_DP_PER_S = 7_500

        /** Views throttle scroll events to one per 100 ms and always send the last position. */
        const val FLING_QUIET_MS = 300L

        /** Longest wait for a fling's momentum. */
        const val FLING_SETTLE_MS = 5_000L

        /** Left of the command's deadline to answer in. */
        const val REPLY_MARGIN_MS = 250L
    }
}

/** Drops the accessibility nodes cached in this process: the next read asks the apps again. */
internal fun forgetCachedNodes(automation: UiAutomation) {
    if (Build.VERSION.SDK_INT >= 34) {
        automation.clearCache()
    } else {
        // Setting the service info, unchanged, clears the cache too.
        automation.serviceInfo?.let { automation.serviceInfo = it }
    }
}
