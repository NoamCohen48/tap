package io.github.noamcohen48.tap.driver

import android.app.UiAutomation
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.protocol.ErrorDetail
import io.github.noamcohen48.tap.protocol.CommandFailure
import io.github.noamcohen48.tap.protocol.KeyStep

/** Injects one key event; false when the platform refused it. */
internal fun interface KeyInjector {
    fun inject(
        down: Boolean,
        keyCode: Int,
        pressedAt: Long,
        now: Long,
        repeat: Int,
        longPress: Boolean,
        quick: Boolean,
    ): Boolean
}

/**
 * Injects a [KeyStep] plan as a virtual keyboard would, sleeping until each step is due. A
 * repeat keeps its press's down time and carries `FLAG_LONG_PRESS` when marked, as Android's own
 * key repeat does (Appium's long key press sends the same repeat). A failure after the first
 * down releases the key still down; a release that fails is `INDETERMINATE` (the key may be stuck).
 */
internal class KeyPresses(
    private val now: () -> Long = SystemClock::uptimeMillis,
    private val sleep: (Long) -> Unit = SystemClock::sleep,
    private val injector: KeyInjector,
) {
    constructor(uiAutomation: () -> UiAutomation) : this(
        injector = { down, keyCode, pressedAt, now, repeat, longPress, quick ->
            val event =
                KeyEvent(
                    pressedAt,
                    now,
                    if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP,
                    keyCode,
                    repeat,
                    0,
                    KeyCharacterMap.VIRTUAL_KEYBOARD,
                    0,
                    if (longPress) KeyEvent.FLAG_LONG_PRESS else 0,
                    InputDevice.SOURCE_KEYBOARD,
                )
            uiAutomation().inject(event, sync = !quick, awaitAnimations = !quick)
        },
    )

    /** One plain press. */
    fun press(
        keyCode: Int,
        pace: Pace = Pace.NORMAL,
    ) = press(keyCode, listOf(KeyStep(0, down = true), KeyStep(0, down = false)), pace)

    fun press(
        keyCode: Int,
        plan: List<KeyStep>,
        pace: Pace = Pace.NORMAL,
    ) {
        val quick = !pace.awaitsAnimations
        val start = now()
        var downTime: Long? = null
        var sent = false
        try {
            for (step in plan) {
                val wait = start + step.atMs - now()
                if (wait > 0) sleep(wait)
                val at = now()
                val pressedAt = if (step.down && step.repeat == 0) at else downTime ?: at
                if (!injector.inject(step.down, keyCode, pressedAt, at, step.repeat, step.longPress, quick)) {
                    throw CommandFailure(
                        ErrorCode.ERR_ACTION_REJECTED,
                        if (sent) ErrorDetail.PARTIAL_INPUT else null,
                        "Key $keyCode was not injected",
                    )
                }
                sent = true
                downTime = if (step.down) pressedAt else null
            }
        } finally {
            val held = downTime
            if (held != null && !injector.inject(false, keyCode, held, now(), 0, false, quick)) {
                @Suppress("ThrowFromFinallyBlock")
                throw CommandFailure(ErrorCode.ERR_INDETERMINATE, detail = ErrorDetail.KEY_RELEASE_FAILED)
            }
        }
    }
}
