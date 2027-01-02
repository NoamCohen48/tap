package io.github.noamcohen48.tap.driver

import android.graphics.Point
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2

/** A [ScreenElement] found by UiAutomator, which refreshes the node, after its idle wait, each time it is read. */
internal data class UiElement(
    val ui: UiObject2,
) : ScreenElement {
    override val accessibilityNodeInfo: AccessibilityNodeInfo get() = staleAware { ui.accessibilityNodeInfo }
    override val parent: ScreenElement? get() = staleAware { ui.parent }?.let(::UiElement)
    override val children: List<ScreenElement> get() = staleAware { ui.children }.map(::UiElement)
    override val visibleBounds: Rect get() = staleAware { ui.visibleBounds }
    override val visibleCenter: Point get() = staleAware { ui.visibleCenter }
    override val displayId: Int get() = ui.displayId

    override fun recycle() = ui.recycle()
}

/** Runs [block] with UiAutomator's word for a node that is gone turned into the driver's. */
internal inline fun <T> staleAware(block: () -> T): T =
    try {
        block()
    } catch (_: StaleObjectException) {
        throw StaleElementException()
    }

/** Finds elements with UiAutomator: what [NativeSelectorCompiler] could express natively, the rest by walking. */
internal class UiObjectAccess(
    private val device: UiDevice,
) : ElementAccess() {
    override fun isPresent(
        target: CompiledSelector,
        needed: Int,
    ): Boolean {
        if (needed == 1 && target is NativeSelector) {
            val first = staleAware { device.findObject(target.by) } ?: return false
            if (!WebNodes.scrolledOut(UiElement(first)).also { first.recycle() }) return true
        }
        return super.isPresent(target, needed)
    }

    override fun matches(
        target: CompiledSelector,
        limit: Int,
    ): List<ScreenElement> =
        when (target) {
            is NativeSelector -> {
                val found = staleAware { device.findObjects(target.by) }.map(::UiElement)
                try {
                    val all = if (target.mayRepeat) distinct(found) else found
                    keepShown(all, limit, WebNodes::scrolledOut, UiElement::recycle)
                } catch (error: Throwable) {
                    // Equality refreshes nodes during de-duplication and can itself go stale.
                    found.forEach(::recycleQuietly)
                    throw error
                }
            }

            // Depth 0 is each window's root.
            is CompiledSelector.Traversal -> walk(staleAware { device.findObjects(By.depth(0)) }.map(::UiElement), target, limit)

            else -> error("A selector of another compiler")
        }

    /**
     * [found] without repeats, first occurrence kept, the repeats recycled. `ByMatcher` searches
     * an ancestor relation from the ancestor down, so a node under two nested matching ancestors
     * (a `Button` under `LinearLayout`s) comes back once per ancestor. `UiObject2.equals` compares
     * the node identity, refreshing each node: only paid when a selector looks up.
     */
    private fun distinct(found: List<UiElement>): List<UiElement> {
        val seen = LinkedHashSet<UiElement>()
        found.forEach { if (!seen.add(it)) it.recycle() }
        return seen.toList()
    }
}
