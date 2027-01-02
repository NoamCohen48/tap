package io.github.noamcohen48.tap.asktap.control

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import io.github.noamcohen48.tap.driver.CompiledSelector
import io.github.noamcohen48.tap.driver.ElementAccess
import io.github.noamcohen48.tap.driver.Screen
import io.github.noamcohen48.tap.driver.ScreenElement
import io.github.noamcohen48.tap.driver.StaleElementException
import io.github.noamcohen48.tap.driver.VisibleBounds

/** The screen as an accessibility service sees it. */
internal class ServiceScreen(private val service: AccessibilityService) : Screen {
    /** What happened before this screen was first used is unknown, so that counts as a change. */
    @Volatile private var lastEventAt = SystemClock.uptimeMillis()

    /** How long [roots] waits at most for a screen that is changing; 0 to read it as it is. */
    @Volatile var idleTimeoutMs = 0L

    override val context: Context get() = service
    override val windows: List<AccessibilityWindowInfo> get() = service.windows

    override fun windowsOn(displayId: Int): List<AccessibilityWindowInfo> = service.windowsOnAllDisplays[displayId].orEmpty()

    /** Everything is read anew: some lists send no event when they scroll, so what was cached could be wrong. */
    override fun roots(): List<AccessibilityNodeInfo> {
        awaitQuiet()
        forgetCachedNodes()
        val roots = LinkedHashSet<AccessibilityNodeInfo>()
        service.rootInActiveWindow?.let(roots::add)
        allWindows().mapNotNullTo(roots) { it.root }
        return roots.toList()
    }

    /** Read anew too: a wait asks this until it is true, and a window list from before would never change. */
    override fun hasFocusedWindow(packageName: String): Boolean {
        forgetCachedNodes()
        return allWindows().any { it.isFocused && it.root?.packageName?.toString() == packageName }
    }

    private fun allWindows(): List<AccessibilityWindowInfo> {
        val displays = service.windowsOnAllDisplays
        return (0 until displays.size()).flatMap(displays::valueAt)
    }

    override fun forgetCachedNodes() {
        if (Build.VERSION.SDK_INT >= 33) {
            service.clearCache()
        } else {
            // Setting the service info, unchanged, clears the cache too.
            service.serviceInfo?.let { service.serviceInfo = it }
        }
    }

    override fun performGlobalAction(action: Int): Boolean = service.performGlobalAction(action)

    /** Tap's own card and bubble change all the time and say nothing about the app. */
    fun onEvent(event: AccessibilityEvent) {
        if (event.packageName?.toString() != service.packageName) lastEventAt = SystemClock.uptimeMillis()
    }

    private fun awaitQuiet() {
        val deadline = SystemClock.uptimeMillis() + idleTimeoutMs
        while (true) {
            val now = SystemClock.uptimeMillis()
            val wait = minOf(lastEventAt + QUIET_MS, deadline) - now
            if (wait <= 0) return
            SystemClock.sleep(wait)
        }
    }

    private companion object {
        /** UiAutomator's idle time. */
        const val QUIET_MS = 500L
    }
}

/** A node that was just read, so its first use needs no second read; every later one does. */
internal class ServiceElement(private val node: AccessibilityNodeInfo, private val bounds: VisibleBounds) : ScreenElement {
    private var fresh = true

    override val accessibilityNodeInfo: AccessibilityNodeInfo
        get() {
            if (!fresh && !node.refresh()) throw StaleElementException()
            fresh = false
            return node
        }
    override val parent: ScreenElement? get() = node.parent?.let { ServiceElement(it, bounds) }
    override val children: List<ScreenElement>
        get() = (0 until node.childCount).mapNotNull(node::getChild).shown(bounds)
    override val visibleBounds: Rect get() = bounds.of(accessibilityNodeInfo)
    override val displayId: Int get() = node.window?.displayId ?: Display.DEFAULT_DISPLAY

    @Suppress("DEPRECATION")
    override fun recycle() = node.recycle()

    override fun equals(other: Any?) = other is ServiceElement && node == other.node
    override fun hashCode() = node.hashCode()
}

/** What the person can't see is no match, and neither is anything inside it. */
private fun List<AccessibilityNodeInfo>.shown(bounds: VisibleBounds): List<ScreenElement> =
    filter { it.isVisibleToUser }.map { ServiceElement(it, bounds) }

internal class ServiceElements(private val screen: ServiceScreen) : ElementAccess() {
    private val bounds = VisibleBounds(screen.context)

    override fun matches(target: CompiledSelector, limit: Int): List<ScreenElement> =
        walk(screen.roots().shown(bounds), target as CompiledSelector.Traversal, limit)
}
