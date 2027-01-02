package io.github.noamcohen48.tap.driver

import android.view.accessibility.AccessibilityEvent

/** Hands scroll events to the one gesture that is running; the calls and the removal are serialized. */
class ScrollWatch {
    private val lock = Any()
    private var observer: ((AccessibilityEvent) -> Unit)? = null

    fun <T> observe(
        observer: (AccessibilityEvent) -> Unit,
        action: () -> T,
    ): T {
        synchronized(lock) {
            check(this.observer == null)
            this.observer = observer
        }
        try {
            return action()
        } finally {
            synchronized(lock) { this.observer = null }
        }
    }

    /** From the accessibility listener. */
    fun onEvent(event: AccessibilityEvent) {
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) synchronized(lock) { observer?.invoke(event) }
    }
}
