package io.github.noamcohen48.tap.driver

import android.content.Context
import android.hardware.display.DisplayManager
import android.util.DisplayMetrics
import android.view.Display
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.protocol.CommandFailure

/**
 * Which display a touch on an element goes to. An injected touch lands on the default display
 * unless its event names another one, so every gesture asks [of] before any input: it refuses
 * rather than let a touch reach whatever the default display shows at those coordinates.
 */
class TouchDisplays(
    private val context: Context,
    private val canTouch: (Int) -> Boolean,
) {
    private val manager by lazy { context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager }
    private val defaultDensity = context.resources.displayMetrics.density

    /** The display [element] is on, when a touch can reach it; else `UNSUPPORTED`. */
    fun of(element: ScreenElement): Int =
        touchDisplay(
            element.displayId,
            // ScreenElement says "default display" for a node without a window too. That only
            // matters, and costs a read, when there is another display it could be on.
            isKnown = { manager.displays.size <= 1 || element.accessibilityNodeInfo.window != null },
            canTouch = canTouch,
        )

    fun density(displayId: Int): Float {
        if (displayId == Display.DEFAULT_DISPLAY) return defaultDensity
        val display = manager.getDisplay(displayId) ?: return defaultDensity
        @Suppress("DEPRECATION")
        return DisplayMetrics().also(display::getMetrics).density
    }
}

/** The rule of [TouchDisplays.of], on plain values. */
fun touchDisplay(
    displayId: Int,
    isKnown: () -> Boolean,
    canTouch: (Int) -> Boolean,
): Int {
    if (displayId == Display.DEFAULT_DISPLAY) {
        if (!isKnown()) {
            throw CommandFailure(
                ErrorCode.ERR_UNSUPPORTED,
                message = "The device has several displays and Android does not say which one the element is on; no input was sent",
            )
        }
    } else if (!canTouch(displayId)) {
        throw CommandFailure(ErrorCode.ERR_UNSUPPORTED, message = "This device does not let Tap touch display $displayId; no input was sent")
    }
    return displayId
}

/** One finger cannot move from one display to another. */
fun requireSameDisplay(
    source: Int,
    destination: Int,
) {
    if (source != destination) {
        throw CommandFailure(
            ErrorCode.ERR_UNSUPPORTED,
            message = "A drag cannot cross displays: the source is on display $source and the destination on display $destination; no input was sent",
        )
    }
}
