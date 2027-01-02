package io.github.noamcohen48.tap.driver

import android.app.UiAutomation
import android.view.InputEvent
import java.lang.reflect.Method

/**
 * `injectInputEvent(event, sync)` waits for the window animations before an event that goes down and after
 * one that goes up. Without [awaitAnimations] it goes through the form of the call that leaves that out
 * (a test API, as `syncInputTransactions`), where Android has it.
 */
internal fun UiAutomation.inject(
    event: InputEvent,
    sync: Boolean,
    awaitAnimations: Boolean,
): Boolean {
    val quick = if (awaitAnimations) null else quickInjection
    return if (quick == null) injectInputEvent(event, sync) else quick.invoke(this, event, sync, false) as Boolean
}

/** `injectInputEvent(event, sync, waitForAnimations)`; null where Android does not have it. */
private val quickInjection: Method? by lazy {
    val flag = Boolean::class.javaPrimitiveType
    runCatching { UiAutomation::class.java.getMethod("injectInputEvent", InputEvent::class.java, flag, flag) }.getOrNull()
}
