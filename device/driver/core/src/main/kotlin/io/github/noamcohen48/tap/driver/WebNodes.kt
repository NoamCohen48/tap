package io.github.noamcohen48.tap.driver

import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiObject2

/**
 * What Chromium says about the nodes of a WebView that Android's own properties do not.
 *
 * A View that is scrolled out of its container is not visible to the user, so UiAutomator never returns it.
 * Chromium reports such an element (a row further down a scrolling `<div>`) as visible, with the bounds it
 * would have if nothing clipped it: a tap there would reach whatever the page shows at that place. It marks
 * the node with an extra instead, and Tap treats a marked node as it treats the View: not there. An element
 * outside the page's own viewport needs no mark, as Chromium reports that one as not visible.
 *
 * Nothing here can tell which of two overlapping elements is on top: Chromium reports no drawing order, and
 * the order in the document is not the order in which a page is drawn (a bar that stays at the top often comes first).
 */
internal object WebNodes {
    /** `AccessibilityNodeInfoBuilder.EXTRAS_KEY_OFFSCREEN` in Chromium: set only on a node that is scrolled out of sight. */
    private const val OFFSCREEN = "AccessibilityNodeInfo.offscreen"

    /** `EXTRAS_KEY_CHROME_ROLE`: set on every node of a page, and on none of a native view. */
    private const val CHROME_ROLE = "AccessibilityNodeInfo.chromeRole"

    /** Whether [node] is part of a page. The `WebView` around the page is a native view and is not. */
    fun isWeb(node: AccessibilityNodeInfo): Boolean = node.extras.containsKey(CHROME_ROLE)

    fun scrolledOut(node: AccessibilityNodeInfo): Boolean = node.extras.getBoolean(OFFSCREEN)

    /** A node that is gone is not called scrolled out: what reads it next reports it as stale. */
    fun scrolledOut(element: UiObject2): Boolean =
        try {
            scrolledOut(element.accessibilityNodeInfo)
        } catch (_: StaleObjectException) {
            false
        }
}

/**
 * The first [limit] of [found] that are not [hidden]; every other one is [recycle]d. Nothing past the last one
 * kept is asked about, as asking costs a call to the app.
 */
internal fun <T> keepShown(
    found: List<T>,
    limit: Int,
    hidden: (T) -> Boolean,
    recycle: (T) -> Unit,
): List<T> {
    val kept = mutableListOf<T>()
    found.forEach { if (kept.size < limit && !hidden(it)) kept += it else recycle(it) }
    return kept
}
