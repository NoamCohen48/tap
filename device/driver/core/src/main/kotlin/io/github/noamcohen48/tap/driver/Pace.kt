package io.github.noamcohen48.tap.driver

import android.app.UiAutomation
import android.view.InputEvent
import io.github.noamcohen48.tap.protocol.TAP_DURATION_MS
import java.lang.reflect.Method

/** How long an input takes, and what it waits for once it was sent: [FAST] for `Command.fast`. */
internal enum class Pace(
    /** How long the finger of a tap stays down. */
    val tapMs: Long,
    val scrollDpPerS: Double,
    /** How long a scroll keeps the finger still before it lifts: too short, and the content flies on. */
    val scrollHoldMs: Long,
    /** A fling reports once the content stopped. */
    val awaitsMomentum: Boolean,
    /**
     * Every press and release waits for the window animations. Otherwise the command waited for them before
     * it looked the element up ([ScreenSettling.beforeFast]), and for the ones it starts nobody does.
     */
    val awaitsAnimations: Boolean,
) {
    /** The scroll is UiAutomator's (2.4.0). */
    NORMAL(TAP_DURATION_MS, scrollDpPerS = 1_500.0, scrollHoldMs = 250, awaitsMomentum = true, awaitsAnimations = true),

    /** One frame for a tap, so that the press and the release are not handled in the same one. */
    FAST(tapMs = 16, scrollDpPerS = 4_000.0, scrollHoldMs = 100, awaitsMomentum = false, awaitsAnimations = false),
}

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
