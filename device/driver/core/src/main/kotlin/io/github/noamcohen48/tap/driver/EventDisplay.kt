package io.github.noamcohen48.tap.driver

import android.os.SystemClock
import android.view.Display
import android.view.MotionEvent

/**
 * Names the display of a [MotionEvent] with `MotionEvent.setDisplayId`, the way AndroidX
 * `GestureController` (uiautomator 2.4.0) does. It is a test API (since API 29), not in the
 * public SDK, so it is looked up at run time; Android lets an instrumentation call it. AndroidX
 * only logs when it cannot, and then touches the default display.
 */
internal object EventDisplay {
    private val setter by lazy { runCatching { MotionEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType) }.getOrNull() }

    /** Tried on an event that is never injected. */
    fun canTarget(displayId: Int): Boolean {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 0f, 0f, 0)
        return try {
            set(event, displayId)
        } finally {
            event.recycle()
        }
    }

    /** False when [event] still targets the default display and must not be injected. */
    fun set(
        event: MotionEvent,
        displayId: Int,
    ): Boolean {
        if (displayId == Display.DEFAULT_DISPLAY) return true
        val method = setter ?: return false
        return runCatching { method.invoke(event, displayId) }.isSuccess
    }
}
