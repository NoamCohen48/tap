package io.github.noamcohen48.tap.driver

import io.github.noamcohen48.tap.protocol.TAP_DURATION_MS

/** How long an input takes, and what it waits for once it was sent: [FAST] for `Command.fast`. */
enum class Pace(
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
