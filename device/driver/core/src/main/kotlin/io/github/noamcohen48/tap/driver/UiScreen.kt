package io.github.noamcohen48.tap.driver

import android.app.Instrumentation
import android.app.UiAutomation
import android.content.Context
import android.graphics.Point
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice

/** The screen through UiAutomation and, where it waits for idle, UiAutomator. */
internal class UiScreen(
    private val instrumentation: Instrumentation,
    private val device: UiDevice,
) : Screen {
    override val context: Context get() = instrumentation.context
    override val windows: List<AccessibilityWindowInfo> get() = instrumentation.uiAutomation.windows

    override fun windowsOn(displayId: Int): List<AccessibilityWindowInfo> =
        when {
            displayId == Display.DEFAULT_DISPLAY -> windows
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> instrumentation.uiAutomation.windowsOnAllDisplays[displayId].orEmpty()
            else -> emptyList()
        }

    override fun roots(): List<AccessibilityNodeInfo> = device.windowRoots

    override fun hasFocusedWindow(packageName: String): Boolean = device.findWindow(By.Window.pkg(packageName).focused(true)) != null

    override fun forgetCachedNodes() = forgetCachedNodes(instrumentation.uiAutomation)

    override fun performGlobalAction(action: Int): Boolean = instrumentation.uiAutomation.performGlobalAction(action)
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

/** UiAutomator's own swipes and pinches, and its touches on another display than the default one. */
internal class UiElementTouch(
    private val instrumentation: Instrumentation,
    pointer: PointerGestures,
) : ElementTouch(pointer) {
    override fun tap(element: ScreenElement, point: Point, pace: Pace, onDown: (Long) -> Unit) =
        if (element.displayId == Display.DEFAULT_DISPLAY) super.tap(element, point, pace, onDown) else staleAware { element.ui.click() }

    override fun longTap(element: ScreenElement, point: Point, pace: Pace, onDown: (Long) -> Unit) =
        if (element.displayId == Display.DEFAULT_DISPLAY) super.longTap(element, point, pace, onDown) else staleAware { element.ui.longClick() }

    override fun scroll(element: ScreenElement, start: Point, end: Point, direction: ScreenDirection, fraction: Float, pace: Pace) {
        // UiObject2.scroll waits up to a second for an edge result we discard.
        // Tap already observes this target. Other displays keep the AndroidX path.
        if (element.displayId == Display.DEFAULT_DISPLAY) {
            super.scroll(element, start, end, direction, fraction, pace)
        } else {
            staleAware { element.ui.scroll(direction.ui, fraction) }
        }
    }

    override fun swipe(element: ScreenElement, finger: ScreenDirection, fraction: Float) = staleAware { element.ui.swipe(finger.ui, fraction) }

    override fun fling(element: ScreenElement, finger: ScreenDirection) {
        val density = instrumentation.context.resources.displayMetrics.density
        staleAware { element.ui.swipe(finger.ui, 1f, (FLING_SPEED_DP_PER_S * density).toInt()) }
    }

    override fun pinch(element: ScreenElement, open: Boolean, fraction: Float) =
        staleAware { if (open) element.ui.pinchOpen(fraction) else element.ui.pinchClose(fraction) }

    private val ScreenElement.ui get() = (this as UiElement).ui

    private val ScreenDirection.ui
        get() =
            when (this) {
                ScreenDirection.UP -> Direction.UP
                ScreenDirection.DOWN -> Direction.DOWN
                ScreenDirection.LEFT -> Direction.LEFT
                ScreenDirection.RIGHT -> Direction.RIGHT
            }

    private companion object {
        /** AndroidX `UiObject2` default fling speed. */
        const val FLING_SPEED_DP_PER_S = 7_500
    }
}
