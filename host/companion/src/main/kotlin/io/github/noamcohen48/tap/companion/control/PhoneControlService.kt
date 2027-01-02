package io.github.noamcohen48.tap.companion.control

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import io.github.noamcohen48.tap.companion.TapLog
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Controls this phone for Tap. The person switches it on once in Android's Accessibility settings; Android
 * then starts it again by itself, also after a restart, and it needs neither a network nor debugging.
 * It acts only on commands from a conversation.
 */
internal class PhoneControlService : AccessibilityService() {
    @Volatile private var current: ServiceDriver? = null

    /** A new one after the last got stuck, so that phone control needs no switching off and on. */
    val driver: ServiceDriver
        @Synchronized get() {
            current?.let { if (it.stuck) it.close() else return it }
            return ServiceDriver(this).also { current = it }
        }

    override fun onServiceConnected() {
        TapLog.add("phone", "Phone control is on")
        running.value = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        current?.onEvent(event)
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        stop()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        stop()
        super.onDestroy()
    }

    private fun stop() {
        if (!running.compareAndSet(this, null)) return
        TapLog.add("phone", "Phone control is off")
        current?.close()
    }

    companion object {
        /** The service while it is switched on. */
        val running = MutableStateFlow<PhoneControlService?>(null)
    }
}
