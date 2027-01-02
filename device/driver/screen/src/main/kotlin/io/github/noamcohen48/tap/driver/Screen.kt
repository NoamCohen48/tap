package io.github.noamcohen48.tap.driver

import android.content.Context
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/**
 * What the commands need from Android to see the screen. UiAutomation gives it to the test driver and an
 * accessibility service to Ask Tap; neither type can stand in for the other, and everything above is shared.
 */
interface Screen {
    val context: Context

    /** The windows of the default display. */
    val windows: List<AccessibilityWindowInfo>

    /** Empty where Android does not list the windows of [displayId]. */
    fun windowsOn(displayId: Int): List<AccessibilityWindowInfo>

    /** The root of every window, the active one first, once the screen is quiet enough to read. */
    fun roots(): List<AccessibilityNodeInfo>

    fun hasFocusedWindow(packageName: String): Boolean

    /** Drops the accessibility nodes cached in this process: the next read asks the apps again. */
    fun forgetCachedNodes()

    /** `AccessibilityService.performGlobalAction`: whether the system accepted [action]. */
    fun performGlobalAction(action: Int): Boolean
}

/** One node on the screen, good for the command that found it and no longer. Equal when the node is the same. */
interface ScreenElement {
    /** Up to date. Throws [StaleElementException] when the node is gone. */
    val accessibilityNodeInfo: AccessibilityNodeInfo
    val parent: ScreenElement?
    val children: List<ScreenElement>
    val visibleBounds: Rect
    val visibleCenter: Point get() = visibleBounds.let { Point(it.centerX(), it.centerY()) }
    val displayId: Int

    fun recycle()
}

/** The node behind a [ScreenElement] was detached or replaced. */
class StaleElementException : RuntimeException()

/** The default display as it is rotated now. */
data class DisplayGeometry(val width: Int, val height: Int, val rotation: Int) {
    val region get() = Rect(0, 0, width, height)

    companion object {
        /** Null when Android does not have a default display, as while it restarts its window manager. */
        fun of(context: Context): DisplayGeometry? {
            val displays = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            val display = displays.getDisplay(Display.DEFAULT_DISPLAY) ?: return null
            val size = Point()
            @Suppress("DEPRECATION")
            display.getRealSize(size)
            return DisplayGeometry(size.x, size.y, display.rotation)
        }
    }
}
