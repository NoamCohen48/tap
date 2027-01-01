package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.ClearText
import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.Count
import io.github.noamcohen48.tap.api.v1.DoubleTap
import io.github.noamcohen48.tap.api.v1.Drag
import io.github.noamcohen48.tap.api.v1.Exists
import io.github.noamcohen48.tap.api.v1.Fling
import io.github.noamcohen48.tap.api.v1.LongTap
import io.github.noamcohen48.tap.api.v1.MultiTap
import io.github.noamcohen48.tap.api.v1.PerformAccessibilityAction
import io.github.noamcohen48.tap.api.v1.PerformImeAction
import io.github.noamcohen48.tap.api.v1.Pinch
import io.github.noamcohen48.tap.api.v1.PinchDirection
import io.github.noamcohen48.tap.api.v1.Reachable
import io.github.noamcohen48.tap.api.v1.Scroll
import io.github.noamcohen48.tap.api.v1.SetProgress
import io.github.noamcohen48.tap.api.v1.SetText
import io.github.noamcohen48.tap.api.v1.Snapshot
import io.github.noamcohen48.tap.api.v1.Swipe
import io.github.noamcohen48.tap.api.v1.Tap
import io.github.noamcohen48.tap.api.v1.TapOutsidePanel
import io.github.noamcohen48.tap.api.v1.TimedPress
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * A selector bound to a device. Every method resolves the selector again on the device, so
 * nothing goes stale between calls; mutations require exactly one match.
 *
 * All I/O methods are `suspend` and require an owning scope (`tapScope`/`tapTest`); derived
 * selectors ([descendant], [child], [first], [at], [await]) only build values, so they stay
 * non-suspend.
 *
 * `fast = true`, on any of them, leaves out what Tap otherwise waits for: the screen to be quiet
 * before the command, the page to stop moving after a wait, the animations an input starts, and the
 * content to stop after a fling (so its edge is unknown). Taps and scrolls are also made quicker.
 * The checks before an input stay: one match, and nothing over the touch point. The app gets no time
 * to react to the input before: on a screen that is about to change the input can land on the old one,
 * and it misses what still slides. Before the first input there, wait for something of the new screen
 * without `fast`, which also lets it come to rest.
 */
class Element internal constructor(
    val device: Device,
    val selector: Selector,
) {
    private val target get() = selector.proto

    private suspend fun run(
        timeout: Duration?,
        fast: Boolean,
        build: Command.Builder.() -> Unit,
    ) = device.executeOrThrow(timeout ?: device.timeouts.action, selector) {
        build.invoke(this) // not the builder's own build()
        this.fast = fast
    }

    // --- Queries ------------------------------------------------------------------------------

    /** True when at least one node matches right now (any number of matches is fine). */
    suspend fun exists(timeout: Duration? = null, fast: Boolean = false): Boolean = run(timeout, fast) { exists = Exists.newBuilder().setSelector(target).build() }.bool

    /** Matches in the selector's scope right now, ignoring its match limit. */
    suspend fun count(timeout: Duration? = null, fast: Boolean = false): Int = run(timeout, fast) { count = Count.newBuilder().setSelector(target).build() }.count

    /**
     * Whether a tap would land on the one matching node right now: it is on screen and nothing
     * covers its centre (a dialog, a sheet, a drawer, the keyboard, another control drawn over it).
     * The check `tap()` makes before input (`OBSCURED`), without the tap. False when the node is
     * covered or absent; several matches are `AMBIGUOUS`. Enabled or not makes no difference.
     *
     * [exists] is true for a screen that is still in the tree behind a sheet; this is not. See
     * [ElementWait.reachable] to wait for it.
     */
    suspend fun isReachable(timeout: Duration? = null, fast: Boolean = false): Boolean =
        run(timeout, fast) { reachable = Reachable.newBuilder().setSelector(target).build() }.bool

    /** State of the one matching node at this instant (`AMBIGUOUS`/`NOT_FOUND` otherwise). */
    suspend fun snapshot(timeout: Duration? = null, fast: Boolean = false): ElementSnapshot =
        run(timeout, fast) { snapshot = Snapshot.newBuilder().setSelector(target).build() }.snapshot.toModel()

    /**
     * Raw accessibility text of the one matching node, or null when it has none. On API 26+ an
     * empty field reports its hint here; `snapshot().showingHint` says so.
     */
    suspend fun text(timeout: Duration? = null, fast: Boolean = false): String? = snapshot(timeout, fast).text

    /** `snapshot().enabled` of the one matching node. */
    suspend fun isEnabled(timeout: Duration? = null, fast: Boolean = false): Boolean = snapshot(timeout, fast).enabled

    /** `snapshot().checked` of the one matching node. */
    suspend fun isChecked(timeout: Duration? = null, fast: Boolean = false): Boolean = snapshot(timeout, fast).checked

    // --- Actions (exactly one match required) -------------------------------------------------

    /** Click at the centre of the one matching node's visible bounds. */
    suspend fun tap(timeout: Duration? = null, fast: Boolean = false) {
        run(timeout, fast) { tap = Tap.newBuilder().setSelector(target).build() }
    }

    /**
     * [count] taps (1..100) at the initially resolved visible centre, with [interval] between
     * release and the next press (40..1000 ms; default 100 ms). The sequence, including each
     * 50 ms press, must fit in 30 seconds and the remaining [timeout]. Resolves once, never
     * retries; does not promise app-specific multi-click recognition. Single tap is unchanged.
     */
    suspend fun tap(
        count: Int,
        interval: Duration = 100.milliseconds,
        timeout: Duration? = null,
        fast: Boolean = false,
    ) {
        val gap = interval.inWholeMilliseconds
        require(count in 1..100) { "count must be in 1..100" }
        require(interval in 40.milliseconds..1000.milliseconds) { "interval must be in 40..1000 ms" }
        require(count * 50L + (count - 1L) * gap <= 30_000) { "The tap sequence must not exceed 30000 ms" }
        if (count == 1) {
            run(timeout, fast) { tap = Tap.newBuilder().setSelector(target).build() }
        } else {
            run(timeout, fast) {
                multiTap =
                    MultiTap
                        .newBuilder()
                        .setSelector(target)
                        .setCount(count)
                        .setIntervalMs(gap)
                        .build()
            }
        }
    }

    /** Three taps with [interval] between releases and presses; see [tap]. */
    suspend fun tripleTap(
        timeout: Duration? = null,
        interval: Duration = 100.milliseconds,
        fast: Boolean = false,
    ) {
        tap(count = 3, interval = interval, timeout = timeout, fast = fast)
    }

    /** Long click on the one matching node, using Android's default long-press timing. */
    suspend fun longTap(timeout: Duration? = null, fast: Boolean = false) {
        run(timeout, fast) { longTap = LongTap.newBuilder().setSelector(target).build() }
    }

    /**
     * Holds a physical finger for [duration] (1..30000 ms); short presses may not trigger a
     * long-click handler. Must fit the remaining [timeout], before any input.
     * Use the overload without [duration] for Android's default long press. The existing
     * positional [timeout] argument keeps its meaning.
     */
    suspend fun longTap(
        timeout: Duration? = null,
        duration: Duration,
        fast: Boolean = false,
    ) {
        require(duration in 1.milliseconds..30000.milliseconds) { "duration must be in 1..30000 ms" }
        run(timeout, fast) {
            hold =
                TimedPress
                    .newBuilder()
                    .setSelector(target)
                    .setDurationMs(duration.inWholeMilliseconds)
                    .build()
        }
    }

    /** Two taps at the centre of the one matching node's visible bounds, inside Android's double-tap window. */
    suspend fun doubleTap(timeout: Duration? = null, fast: Boolean = false) {
        run(timeout, fast) { doubleTap = DoubleTap.newBuilder().setSelector(target).build() }
    }

    /**
     * Taps outside the panel this element is in: a dialog, popup, menu, drawer or bottom sheet,
     * Views or Compose. Select any node inside the panel, such as its title; it need not be
     * tappable itself. This is how a test checks "a touch outside closes it".
     *
     * The panel is the nearest node from this one up that offers Android's dismiss action or has
     * a pane title (drawers and bottom sheets), and the touch goes beside it, where no control of
     * the app's own would take it; otherwise it is the element's window (dialogs, popups, menus),
     * and the touch goes just past its edge. Sides are tried below, above, right, left, skipping
     * the system bars and gesture area, the keyboard and windows above. Wait until the panel has
     * stopped moving first: the point is placed from its bounds at that moment.
     *
     * Fails before any input with `NOT_INTERACTABLE` and detail `NO_OUTSIDE_POINT` when no side
     * has room (a full-screen window that is not a panel, such as a plain screen), or
     * `TOUCH_REACHES_BELOW` when the only free points are on the screen under a panel that lets
     * touches through (an autocomplete dropdown, a non-focusable popup): set [allowReachBelow]
     * to send the touch there anyway. Whether the panel closes is the app's choice: assert it,
     * for example with `app.await(selector).gone()`. Default display only.
     */
    suspend fun tapOutsidePanel(
        timeout: Duration? = null,
        allowReachBelow: Boolean = false,
        fast: Boolean = false,
    ) {
        run(timeout, fast) {
            tapOutsidePanel =
                TapOutsidePanel
                    .newBuilder()
                    .setSelector(target)
                    .setAllowReachBelow(allowReachBelow)
                    .build()
        }
    }

    /**
     * Runs the one matching text field's keyboard action (Search, Go, Send, Done, … as the app
     * configured it) exactly as the keyboard's action key does, through accessibility
     * `ACTION_IME_ENTER`. API 30+: older devices fail with `UNSUPPORTED` / `REQUIRES_API_30`
     * before any input (pressing Enter is not equivalent). The field must have input focus (tap
     * it first): Android offers the action only then, and a node that does not offer it fails
     * with `ACTION_REJECTED` before any input.
     */
    suspend fun imeAction(timeout: Duration? = null, fast: Boolean = false) {
        run(timeout, fast) { performImeAction = PerformImeAction.newBuilder().setSelector(target).build() }
    }

    /**
     * Performs a standard accessibility [action] on the one matching node, as a screen reader
     * does: no touch, so a covered node is no obstacle. The node must offer it
     * ([ElementSnapshot.actions]); otherwise `ACTION_REJECTED` / `ACTION_NOT_OFFERED` before any
     * input. A node that refuses an offered action is `ACTION_REJECTED`. Only Android's answer is
     * reported: assert what the app did.
     */
    suspend fun performAction(
        action: StandardAction,
        timeout: Duration? = null,
        fast: Boolean = false,
    ) {
        run(timeout, fast) {
            performAccessibilityAction =
                PerformAccessibilityAction
                    .newBuilder()
                    .setSelector(target)
                    .setStandard(action.toProto())
                    .build()
        }
    }

    /**
     * Performs the custom accessibility action labelled [label] (exactly) on the one matching
     * node: the "Archive" or "Delete" a list item offers screen reader users instead of a swipe
     * ([ElementSnapshot.customActions]). Not offered, or offered twice under that label:
     * `ACTION_REJECTED` / `ACTION_NOT_OFFERED` before any input.
     */
    suspend fun performCustomAction(
        label: String,
        timeout: Duration? = null,
        fast: Boolean = false,
    ) {
        run(timeout, fast) {
            performAccessibilityAction =
                PerformAccessibilityAction
                    .newBuilder()
                    .setSelector(target)
                    .setCustom(label)
                    .build()
        }
    }

    /**
     * Sets the one matching range node (SeekBar, Slider, RatingBar) to [value] in its own units
     * ([ElementSnapshot.range]) through accessibility `ACTION_SET_PROGRESS`: exact, where a drag
     * would land on whatever pixel maps to. A node without the action, or a value outside its
     * min..max, is `ACTION_REJECTED` (`ACTION_NOT_OFFERED` / `OUT_OF_RANGE`) before any input;
     * the view is not left to clamp it.
     */
    suspend fun setProgress(
        value: Float,
        timeout: Duration? = null,
        fast: Boolean = false,
    ) {
        require(value.isFinite()) { "value must be finite, not $value" }
        run(timeout, fast) {
            setProgress =
                SetProgress
                    .newBuilder()
                    .setSelector(target)
                    .setValue(value)
                    .build()
        }
    }

    /**
     * Presses the one matching node until it is a long press, moves the finger to the centre of
     * the one node matching [destination] (resolved on the same screen, before any input), holds
     * there briefly and lifts. Both must be on the same display. Nothing is reported about
     * what the app did with the drop.
     */
    suspend fun dragTo(
        destination: Selector,
        timeout: Duration? = null,
        fast: Boolean = false,
    ) {
        run(timeout, fast) {
            drag =
                Drag
                    .newBuilder()
                    .setSelector(target)
                    .setTarget(destination.proto)
                    .build()
        }
    }

    /** Two fingers moving apart from the one matching node's centre, across [percent] of its size. */
    suspend fun pinchOpen(
        percent: Int = DEFAULT_GESTURE_PERCENT,
        timeout: Duration? = null,
        fast: Boolean = false,
    ) = pinch(PinchDirection.PINCH_OPEN, percent, timeout, fast)

    /** Two fingers moving together towards the one matching node's centre, across [percent] of its size. */
    suspend fun pinchClose(
        percent: Int = DEFAULT_GESTURE_PERCENT,
        timeout: Duration? = null,
        fast: Boolean = false,
    ) = pinch(PinchDirection.PINCH_CLOSE, percent, timeout, fast)

    private suspend fun pinch(
        direction: PinchDirection,
        percent: Int,
        timeout: Duration?,
        fast: Boolean,
    ) {
        run(timeout, fast) {
            pinch =
                Pinch
                    .newBuilder()
                    .setSelector(target)
                    .setDirection(direction)
                    .setPercent(percent)
                    .build()
        }
    }

    /**
     * One fast swipe across the one matching node towards [direction]'s content edge (as for
     * [scroll]: `DOWN` flings towards content below). Returns once the node stops reporting
     * scroll movement, at most 5 s later, with what it reported; content that moves for longer has
     * an unknown edge. A node that reports nothing may still be moving, so wait for what you need
     * next.
     */
    suspend fun fling(
        direction: Direction,
        timeout: Duration? = null,
        fast: Boolean = false,
    ): ScrollResult =
        run(timeout, fast) {
            fling =
                Fling
                    .newBuilder()
                    .setSelector(target)
                    .setDirection(direction.toProto())
                    .build()
        }.scrollResult()

    /**
     * Accessibility text replacement (`ACTION_SET_TEXT`) on the one matching node. Fails with
     * `ACTION_REJECTED` only when the node refuses the action; the field is not read back, so
     * assert the effect yourself with a selector that survives the edit:
     * `app.await(res("email")).textEquals("new")`.
     *
     * With [sensitive] (a password, a token) the server logs the call without [value], so the
     * connection's event log, `tap-watcher` and exports never hold it.
     */
    suspend fun setText(
        value: String,
        timeout: Duration? = null,
        sensitive: Boolean = false,
        fast: Boolean = false,
    ) {
        run(timeout, fast) {
            setText =
                SetText
                    .newBuilder()
                    .setSelector(target)
                    .setText(value)
                    .setSensitive(sensitive)
                    .build()
        }
    }

    /**
     * Taps the one matching node, waits until it reports focus (with [awaitFocus]), then types
     * [value] as real key events with [Device.typeText]. Three steps, so a failure says which one
     * failed. Once the tap was sent, [TapException.outcome] is never `NOT_STARTED`. [timeout] bounds the tap and the typing, each; [focusTimeout] the wait between them
     * (default: the device's wait timeout). Pass `awaitFocus = false` when focus goes
     * elsewhere (a child or a separate input view), and wait for what that app needs yourself.
     * The field is not read back: assert the effect yourself. [sensitive] as for [setText].
     */
    suspend fun typeText(
        value: String,
        timeout: Duration? = null,
        awaitFocus: Boolean = true,
        focusTimeout: Duration? = null,
        sensitive: Boolean = false,
        fast: Boolean = false,
    ) {
        require(focusTimeout == null || awaitFocus) { "focusTimeout needs awaitFocus" }
        tap(timeout, fast)
        afterChange {
            if (awaitFocus) await(focusTimeout ?: device.timeouts.wait, fast).focused()
            device.typeText(value, timeout, sensitive, fast)
        }
    }

    /** [setText] with an empty string: `ACTION_SET_TEXT` on the one matching node, not read back. */
    suspend fun clearText(timeout: Duration? = null, fast: Boolean = false) {
        run(timeout, fast) { clearText = ClearText.newBuilder().setSelector(target).build() }
    }

    /** Finger gesture across the element in [direction]. */
    suspend fun swipe(
        direction: Direction,
        distancePercent: Int = DEFAULT_GESTURE_PERCENT,
        timeout: Duration? = null,
        fast: Boolean = false,
    ) {
        run(timeout, fast) {
            swipe =
                Swipe
                    .newBuilder()
                    .setSelector(target)
                    .setDirection(direction.toProto())
                    .setDistancePercent(distancePercent)
                    .build()
        }
    }

    /**
     * One scroll gesture on the one matching node towards [direction]'s content edge
     * (UiAutomator semantics: `DOWN` reveals content below). Returns the movement and edge
     * the element itself reported ([ScrollResult.canScrollMore] for whether there is more in that
     * direction). Unknown is neither unchanged nor at end.
     */
    suspend fun scroll(
        direction: Direction,
        distancePercent: Int = DEFAULT_GESTURE_PERCENT,
        timeout: Duration? = null,
        fast: Boolean = false,
    ): ScrollResult =
        run(timeout, fast) {
            scroll =
                Scroll
                    .newBuilder()
                    .setSelector(target)
                    .setDirection(direction.toProto())
                    .setDistancePercent(distancePercent)
                    .build()
        }.scrollResult()

    /**
     * Collect descendant observations from the current position, never claiming completeness.
     * Explicit stable keys merge overlap; same-read collisions fail. Bad keys across reads can
     * merge distinct rows. Does not rewind or wait for loading. Budgets are mandatory. Failures
     * retain their type/code and expose [scanPartial]; cancellation stays cancellation.
     */
    suspend fun <K : Any> scan(
        items: Selector,
        key: (ElementSnapshot) -> K,
        maxScrolls: Int,
        maxItems: Int,
        timeout: Duration,
        direction: Direction = Direction.DOWN,
        distancePercent: Int = 60,
        noProgressLimit: Int = 2,
        fast: Boolean = false,
    ): ScanResult<K> = boundedScan(this, items, key, direction, maxScrolls, maxItems, timeout, distancePercent, noProgressLimit, fast)

    /**
     * Client-side loop: checks whether [target] exists inside this container ([descendant]) and,
     * while it does not, [scroll]s once, up to [maxScrolls] scrolls within [timeout] (default
     * the device's wait timeout). Returns the target as a lazy element scoped to this container,
     * so a later action cannot hit a duplicate elsewhere on screen. A container with
     * `first()`/`at()` cannot be carried into a relation, so it is refused with
     * [IllegalArgumentException] before anything is sent: select it by what it is or contains.
     *
     * Throws [WaitTimeoutException] at the time or scroll limit. An observed edge is diagnostic
     * because the app may load another page. The time limit bounds reads and admission of new
     * gestures. A gesture already in flight still reports its own outcome or failure.
     */
    suspend fun scrollUntil(
        target: Selector,
        direction: Direction = Direction.DOWN,
        maxScrolls: Int = 20,
        distancePercent: Int = DEFAULT_GESTURE_PERCENT,
        timeout: Duration? = null,
        fast: Boolean = false,
    ): Element {
        require(maxScrolls >= 0) { "maxScrolls must not be negative" }
        require(!selector.hasPick) {
            "scrollUntil: the container ${selector.render()} is picked by position (first()/at()), and " +
                "the target could then be found outside it; select the container by what it is or contains"
        }
        val found = descendant(target)
        val started = TimeSource.Monotonic.markNow()
        val budget = timeout ?: device.timeouts.wait
        var scrolls = 0
        var lastScroll: ScrollResult? = null
        var reason: String
        while (true) {
            val queryBudget = budget - started.elapsedNow()
            if (queryBudget < 1.milliseconds) {
                reason = "time limit reached"
                break
            }
            val exists = afterChange(scrolls > 0) {
                withTimeoutOrNull(queryBudget) { found.exists(minOf(queryBudget, device.timeouts.action, 120.seconds), fast) }
            }
            if (exists == null || started.elapsedNow() >= budget) {
                reason = "time limit reached"
                break
            }
            if (exists) return found
            if (scrolls == maxScrolls) {
                reason = "scroll limit reached"
                break
            }
            val scrollBudget = budget - started.elapsedNow()
            if (scrollBudget < 1.milliseconds) {
                reason = "time limit reached"
                break
            }
            lastScroll = afterChange(scrolls > 0) { scroll(direction, distancePercent, minOf(scrollBudget, device.timeouts.action, 120.seconds), fast) }
            scrolls++
        }
        val elapsed = started.elapsedNow()
        val asked = device.askForEvidence()
        val observation = "$reason after $scrolls scrolls" +
            if (lastScroll?.edge == ScrollEdge.REACHED) "; last scroll observed the edge" else ""
        throw WaitTimeoutException(
            "${target.render()} to scroll into view in ${selector.render()}",
            device.serial,
            elapsed.inWholeMilliseconds,
            polls = scrolls,
            lastObservation = observation,
            evidenceId = asked.id,
            evidenceMissing = asked.missing,
        ).also { it.outcome = if (scrolls > 0) CallOutcome.FAILED_AFTER_START else CallOutcome.NOT_STARTED }
    }

    // --- Derived elements ---------------------------------------------------------------------

    /** An [ElementWait] on this selector. Builds a value; no I/O, so not suspend. */
    fun await(
        timeout: Duration = device.timeouts.wait,
        fast: Boolean = false,
    ): ElementWait = ElementWait(device, selector, timeout, fast = fast)

    /** The node matching [other] somewhere below this one. Builds a value; no I/O. */
    fun descendant(other: Selector): Element = Element(device, selector.descendant(other))

    /** The direct child of this node matching [other]. Builds a value; no I/O. */
    fun child(other: Selector): Element = Element(device, selector.child(other))

    /** Accept the first match in accessibility order instead of requiring exactly one. Builds a value; no I/O. */
    fun first(): Element = Element(device, selector.first())

    /** Accept the [index]-th match (0-based) in accessibility order. Builds a value; no I/O. */
    fun at(index: Int): Element = Element(device, selector.at(index))

    override fun toString(): String = "Element(${selector.render()} on ${device.serial})"
}
