package io.github.noamcohen48.tap.driver

import android.app.Instrumentation
import android.app.UiAutomation
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.uiautomator.Configurator
import java.lang.reflect.Method
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Whether the screen has come to rest, without UiAutomator's idle wait (500 ms without any
 * accessibility event). Used after a wait's condition came true, see [ConditionWait].
 *
 * Two signals, because each one alone passes in the middle of a transition (traced on API 35):
 *
 * - **The window manager's animations.** An activity's text is in the tree while its window still
 *   slides, and the window's reported bounds do not show it: they stay at one stale position for up
 *   to 300 ms and are corrected up to 100 ms after the end. `UiAutomation.syncInputTransactions`
 *   (a test API from API 30) returns once window animations are over; `injectInputEvent` makes the
 *   same call before a touch goes down.
 * - **The places of the controls** ([Standstill]), for what moves inside a window. A Compose drawer
 *   sends no event while it slides, so every look drops the nodes cached in this process first.
 *
 * Where the first signal is missing (below API 30, or refused) [available] is false and callers keep
 * the idle wait.
 */
internal class ScreenSettling(
    private val instrumentation: Instrumentation,
    private val visibleBounds: VisibleBounds,
) : Settling {
    private val waitForAnimations: Method? = animationWait()
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "tap-animations").apply { isDaemon = true } }
    private var pending: Future<*>? = null

    @Volatile private var refused = false

    /** Counts the window changes the accessibility listener reported. */
    private val changes = AtomicInteger()
    private var changesAtLook = 0
    private var settledAt: Long? = null

    @Volatile private var lastChangeAt = 0L
    private var inputWindow: Int? = null
    private var readUnsettled = false
    private var forgottenAt = 0L

    /** Also false for a command that waits for no idle anyway (`Command.responsive_ui`): it stays as it is. */
    override val available: Boolean
        get() = waitForAnimations != null && !refused && Configurator.getInstance().waitForIdleTimeout > 0

    /**
     * The screen was seen at rest less than [FRESH_MS] ago, and neither an input nor a window change
     * came since. Later than that UiAutomator's own idle wait is normally over at once.
     */
    override val isSettled: Boolean get() = changes.get() == changesAtLook && settledAt?.let { SystemClock.uptimeMillis() - it < FRESH_MS } == true

    override val isNewScreen: Boolean
        get() {
            val before = inputWindow ?: return false
            val now = frontWindow() ?: return false
            return now.id != before
        }

    /**
     * Before an input: remembers the window it goes to, for [isNewScreen]. Only one as large as the
     * display counts. A menu, a dialog or a keyboard that closes says nothing about the screen the
     * input leads to, and while windows still come and go nobody knows where the input will land.
     */
    fun beforeInput() {
        val quiet = isSettled || SystemClock.uptimeMillis() - lastChangeAt >= QUIET_WINDOWS_MS
        inputWindow = if (available && quiet) frontWindow()?.takeIf(::fillsDisplay)?.id else null
    }

    /**
     * Before a command that waits for nothing else ([Pace.FAST]). It shares cached nodes only with those
     * shortly before, as the looks of a wait do: what slides without an event is cached where it was. An input is looked up once the window
     * animations are over, not injected with a wait for them: its place would be from before, and its
     * events would reach the app with the time they were made at, a late press as a long press.
     */
    fun beforeFast(
        budget: WaitBudget,
        input: Boolean,
    ) {
        if (input && waitForAnimations != null && !refused) animationsOver(minOf(budget.remainingMs(), FAST_ANIMATION_LIMIT_MS))
        readUnsettled = true
        if (SystemClock.uptimeMillis() - forgottenAt >= REREAD_MS) forgetUnsettled()
    }

    /** After an input: what was seen before it says nothing about the screen after it. */
    fun afterInput() {
        settledAt = null
    }

    private fun frontWindow(): AccessibilityWindowInfo? =
        try {
            instrumentation.uiAutomation.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused }
        } catch (_: RuntimeException) {
            null
        }

    private fun fillsDisplay(window: AccessibilityWindowInfo): Boolean {
        val display = visibleBounds.display(Display.DEFAULT_DISPLAY)
        val bounds = Rect().also(window::getBoundsInScreen)
        return !display.isEmpty && bounds.width() >= display.width() && bounds.height() >= display.height()
    }

    /** From the accessibility listener: a window that came, went, moved or took the focus ends [isSettled]. */
    fun onEvent(event: AccessibilityEvent) {
        // Below, there is no animation wait and nothing asks.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val windowChanged =
            when (event.eventType) {
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> true
                AccessibilityEvent.TYPE_WINDOWS_CHANGED -> event.windowChanges and WINDOW_CHANGES != 0
                else -> false
            }
        if (!windowChanged) return
        lastChangeAt = SystemClock.uptimeMillis()
        changes.incrementAndGet()
    }

    /** Waits until the screen is at rest, for a bounded time: a screen that never is does not fail the caller. */
    override fun settle(budget: WaitBudget) {
        if (isSettled) return
        val still = Standstill(budget, ::animationsOver, ::places).await()
        settledAt = if (still) SystemClock.uptimeMillis() else null
        // Its last look, which read everything anew, is of the screen at rest.
        readUnsettled = !still
    }

    /** Runs [block] with UiAutomator lookups that do not wait for idle. */
    override fun <T> withoutIdleWait(block: () -> T): T {
        // What slides without an event would look the same for the whole wait.
        if (SystemClock.uptimeMillis() - forgottenAt >= REREAD_MS) forgetUnsettled()
        val configurator = Configurator.getInstance()
        val idleTimeout = configurator.waitForIdleTimeout
        configurator.waitForIdleTimeout = 0
        try {
            return block()
        } finally {
            configurator.waitForIdleTimeout = idleTimeout
            if (!isSettled) readUnsettled = true
        }
    }

    override fun forgetUnsettled() {
        if (!readUnsettled) return
        try {
            forgetCachedNodes(instrumentation.uiAutomation)
            readUnsettled = false
            forgottenAt = SystemClock.uptimeMillis()
        } catch (_: RuntimeException) {
            // Without a connection there is nothing cached to be wrong either; the next lookup reports it.
        }
    }

    /**
     * Whether window animations ended within [maxMs]. The platform call blocks for up to 5 s and
     * cannot be interrupted, so it runs on its own thread; one still blocked is waited for again.
     */
    private fun animationsOver(maxMs: Long): Boolean {
        val call =
            pending ?: worker
                .submit {
                    val method = requireNotNull(waitForAnimations)
                    if (method.parameterCount == 0) method.invoke(instrumentation.uiAutomation) else method.invoke(instrumentation.uiAutomation, true)
                }.also { pending = it }
        return try {
            call.get(maxMs.coerceAtLeast(0), TimeUnit.MILLISECONDS)
            pending = null
            true
        } catch (_: TimeoutException) {
            false
        } catch (_: ExecutionException) {
            pending = null
            refused = true
            false
        }
    }

    /** The places of all nodes in app and keyboard windows of every display; null while there is no app window to read. */
    private fun places(): Long? =
        try {
            changesAtLook = changes.get()
            forgetCachedNodes(instrumentation.uiAutomation)
            val hash = TreeFingerprint()
            var nodes = 0
            var windows = 0
            val bounds = Rect()

            fun visit(
                node: AccessibilityNodeInfo,
                depth: Int,
            ) {
                if (depth > MAX_DEPTH || ++nodes > MAX_NODES) return
                node.getBoundsInScreen(bounds)
                hash.mix(node.className)
                hash.mix(node.viewIdResourceName)
                hash.mix(bounds)
                hash.mix(node.isVisibleToUser)
                for (i in 0 until node.childCount) {
                    val child = node.getChild(i) ?: continue
                    visit(child, depth + 1)
                    recycleQuietly(child)
                }
            }
            for (window in allWindows()) {
                if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION && window.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue
                val root = window.root ?: continue
                if (window.type == AccessibilityWindowInfo.TYPE_APPLICATION) windows++
                window.getBoundsInScreen(bounds)
                hash.mix(window.id)
                hash.mix(bounds)
                visit(root, 0)
                recycleQuietly(root)
            }
            if (windows == 0) null else hash.value
        } catch (_: RuntimeException) {
            // The tree went away under the walk.
            null
        }

    private fun allWindows(): List<AccessibilityWindowInfo> {
        val automation = instrumentation.uiAutomation
        // Never the case here: without the animation wait of API 30 nobody asks.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return automation.windows
        val displays = automation.windowsOnAllDisplays
        return (0 until displays.size()).flatMap(displays::valueAt)
    }

    private companion object {
        const val FRESH_MS = 1_000L

        /** As long as the idle wait that a fast input leaves out. */
        const val FAST_ANIMATION_LIMIT_MS = 1_000L

        /** How long the looks of a wait may share cached nodes: reading them all anew costs the app time. */
        const val REREAD_MS = 200L

        /** UiAutomator's idle time. */
        const val QUIET_WINDOWS_MS = 500L
        const val MAX_NODES = 4_000
        const val MAX_DEPTH = 64
        const val WINDOW_CHANGES =
            AccessibilityEvent.WINDOWS_CHANGE_ADDED or AccessibilityEvent.WINDOWS_CHANGE_REMOVED or
                AccessibilityEvent.WINDOWS_CHANGE_BOUNDS or AccessibilityEvent.WINDOWS_CHANGE_ACTIVE or
                AccessibilityEvent.WINDOWS_CHANGE_FOCUSED

        /** `syncInputTransactions(boolean waitForAnimations)`, or the older form that always waits for them. */
        fun animationWait(): Method? {
            val type = UiAutomation::class.java
            return runCatching { type.getMethod("syncInputTransactions", Boolean::class.javaPrimitiveType) }
                .recoverCatching { type.getMethod("syncInputTransactions") }
                .getOrNull()
        }
    }
}

/**
 * Waits until window animations are over and the controls stood in the same places for [STILL_MS],
 * the time `tap-agent` uses for the same question. Gives up after [LIMIT_MS], as long as the idle
 * wait it replaces would have held a screen that always moves; a transition that ran until then
 * still gets the time for one standstill.
 */
internal class Standstill(
    private val budget: WaitBudget,
    private val animationsOver: (maxMs: Long) -> Boolean,
    private val places: () -> Long?,
) {
    /** Whether the screen came to rest within the budget and the limits above. */
    fun await(): Boolean {
        val started = nowMs()
        val deadline = started + budget.remainingMs()
        if (!animationsOver(minOf(budget.remainingMs(), ANIMATION_LIMIT_MS))) return false
        val limit = minOf(deadline, maxOf(started + LIMIT_MS, nowMs() + AFTER_ANIMATION_MS))
        var last = places()
        var since = nowMs()
        while (true) {
            budget.checkCancelled()
            val now = nowMs()
            if (last != null && now - since >= STILL_MS) {
                // One that began meanwhile holds this up, and moves the controls after it.
                val animations = nowMs()
                if (!animationsOver(limit - animations)) return false
                if (nowMs() - animations < ANIMATED_MS) return true
                since = nowMs()
            }
            if (now >= limit) return false
            budget.sleep(LOOK_MS)
            val seen = places()
            if (seen == null || seen != last) since = nowMs()
            last = seen
        }
    }

    private fun nowMs() = budget.nowMs()

    companion object {
        const val STILL_MS = 150L
        const val LIMIT_MS = 1_000L
        const val ANIMATION_LIMIT_MS = 2_000L
        const val AFTER_ANIMATION_MS = 400L
        const val LOOK_MS = 40L

        /** The animation wait answers in a few milliseconds when nothing is animating. */
        const val ANIMATED_MS = 50L
    }
}
