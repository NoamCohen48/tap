package io.github.noamcohen48.tap.driver

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Where a scroll container's content is, for telling whether it is still moving: how many
 * children [node] has and where its first and last are. Each is read from the app, not from the
 * accessibility cache, which a list that sends no events never invalidates.
 */
internal class ScrolledContent(
    private val node: AccessibilityNodeInfo,
) {
    private var readable = true

    /** A comparable reading, or null from the first time [node] is gone or cannot be read. */
    fun read(): Any? {
        if (!readable) return null
        val place =
            try {
                if (node.refresh()) {
                    val count = node.childCount
                    listOf(count, bounds(0, count), bounds(count - 1, count))
                } else {
                    null
                }
            } catch (_: RuntimeException) {
                null
            }
        // Not tried again: an app that does not answer would block every reading for seconds.
        readable = place != null
        return place
    }

    private fun bounds(
        index: Int,
        count: Int,
    ): Rect? {
        val child = (if (index in 0 until count) node.getChild(index) else null) ?: return null
        return try {
            if (child.refresh()) Rect().also(child::getBoundsInScreen) else null
        } finally {
            @Suppress("DEPRECATION")
            child.recycle()
        }
    }
}
