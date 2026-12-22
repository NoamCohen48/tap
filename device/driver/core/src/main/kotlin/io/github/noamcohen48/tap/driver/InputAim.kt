package io.github.noamcohen48.tap.driver

import android.graphics.Point
import android.graphics.Rect
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.uiautomator.UiObject2
import io.github.noamcohen48.tap.api.v1.Bounds
import io.github.noamcohen48.tap.api.v1.InputTarget

/**
 * What the running command aimed at (`CommandResult.input_target`): the bounds of the element it
 * resolved, from a node it had already read, and where the finger went down. Only a record: it
 * never fails the command. Used on the command executor alone; [take] starts the next command.
 */
internal class InputAim {
    private var target = InputTarget.newBuilder()

    fun at(
        element: UiObject2,
        bounds: () -> Rect,
    ) {
        runCatching {
            if (element.displayId != Display.DEFAULT_DISPLAY) return
            val rect = bounds()
            target.addBounds(Bounds.newBuilder().setLeft(rect.left).setTop(rect.top).setRight(rect.right).setBottom(rect.bottom))
        }
    }

    fun at(
        element: UiObject2,
        node: AccessibilityNodeInfo,
    ) = at(element) { Rect().also(node::getBoundsInScreen) }

    fun ambiguous(elements: List<UiObject2>) = elements.take(MAX_AMBIGUOUS).forEach { element -> at(element) { element.visibleBounds } }

    /** After the touch was injected: a refused command has no touch point. */
    fun touched(
        element: UiObject2,
        point: Point,
    ) {
        if (element.displayId == Display.DEFAULT_DISPLAY) target.setTouchX(point.x).setTouchY(point.y)
    }

    fun take(): InputTarget? {
        val taken = target.build()
        target = InputTarget.newBuilder()
        return taken.takeIf { it.boundsCount > 0 || it.hasTouchX() }
    }

    private companion object {
        const val MAX_AMBIGUOUS = 20
    }
}
