package io.github.noamcohen48.tap.driver

import android.graphics.Point
import io.github.noamcohen48.tap.api.v1.ClearText
import io.github.noamcohen48.tap.api.v1.Count
import io.github.noamcohen48.tap.api.v1.DoubleTap
import io.github.noamcohen48.tap.api.v1.Drag
import io.github.noamcohen48.tap.api.v1.DumpHierarchy
import io.github.noamcohen48.tap.api.v1.ElementSnapshot
import io.github.noamcohen48.tap.api.v1.ElementSnapshotList
import io.github.noamcohen48.tap.api.v1.Exists
import io.github.noamcohen48.tap.api.v1.Fling
import io.github.noamcohen48.tap.api.v1.LongTap
import io.github.noamcohen48.tap.api.v1.MultiTap
import io.github.noamcohen48.tap.api.v1.OpenSystemPanel
import io.github.noamcohen48.tap.api.v1.OutsideTouch
import io.github.noamcohen48.tap.api.v1.PerformAccessibilityAction
import io.github.noamcohen48.tap.api.v1.PerformImeAction
import io.github.noamcohen48.tap.api.v1.Pinch
import io.github.noamcohen48.tap.api.v1.Reachable
import io.github.noamcohen48.tap.api.v1.Scroll
import io.github.noamcohen48.tap.api.v1.Selector
import io.github.noamcohen48.tap.api.v1.SetProgress
import io.github.noamcohen48.tap.api.v1.SetText
import io.github.noamcohen48.tap.api.v1.Snapshot
import io.github.noamcohen48.tap.api.v1.Snapshots
import io.github.noamcohen48.tap.api.v1.Swipe
import io.github.noamcohen48.tap.api.v1.Tap
import io.github.noamcohen48.tap.api.v1.TapOutsidePanel
import io.github.noamcohen48.tap.api.v1.TimedPress
import io.github.noamcohen48.tap.api.v1.WaitAppVisible
import io.github.noamcohen48.tap.api.v1.WaitCount
import io.github.noamcohen48.tap.api.v1.WaitGone
import io.github.noamcohen48.tap.api.v1.WaitReachable
import io.github.noamcohen48.tap.api.v1.WaitStable
import io.github.noamcohen48.tap.api.v1.WaitState
import io.github.noamcohen48.tap.api.v1.WaitVisible
import io.github.noamcohen48.tap.protocol.CommandHandler
import io.github.noamcohen48.tap.protocol.selectors

/**
 * The [CommandHandler] operations that every [Screen] can do. What is left abstract needs more than that, so
 * each kind of driver says for itself how it does those or that it cannot.
 */
abstract class ScreenHandlers(
    private val engine: ScreenEngine,
    private val turn: CommandTurn,
) : CommandHandler {
    final override fun openSystemPanel(command: OpenSystemPanel) = engine.gestures.openSystemPanel(turn.context, command)

    final override fun performImeAction(command: PerformImeAction) = engine.fields.performImeAction(turn.context, turn.selectors[command.selector])

    final override fun performAccessibilityAction(command: PerformAccessibilityAction) =
        engine.accessibilityActions.perform(turn.context, turn.selectors[command.selector], command)

    final override fun setProgress(command: SetProgress) =
        engine.accessibilityActions.setProgress(turn.context, turn.selectors[command.selector], command.value)

    final override fun dumpHierarchy(command: DumpHierarchy): String = engine.dump.read()

    final override fun exists(command: Exists): Boolean = engine.queries.exists(turn.context, turn.selectors[command.selector])

    final override fun count(command: Count): Int = engine.queries.count(turn.context, turn.selectors[command.selector])

    final override fun snapshot(command: Snapshot): ElementSnapshot = engine.queries.snapshot(turn.selectors[command.selector])

    final override fun snapshots(command: Snapshots): ElementSnapshotList = engine.queries.snapshots(turn.context, turn.selectors[command.selector])

    final override fun reachable(command: Reachable): Boolean = engine.queries.reachable(turn.context, probe(command.selector))

    final override fun waitReachable(command: WaitReachable) =
        engine.waits.waitReachable(turn.context, turn.selectors[command.selector], probe(command.selector))

    /** The check a tap on [selector]'s node makes before input, at the point it would touch. */
    private fun probe(selector: Selector) =
        ReachabilityProbe(
            resolve = { engine.objects.resolve(turn.selectors[selector]).let { it.element to it.errorCode } },
            coverOf = { element ->
                val bounds = engine.visibleBounds.of(element.accessibilityNodeInfo)
                engine.reachability.coverOf(element, Point(bounds.centerX(), bounds.centerY()))
            },
            recycle = ScreenElement::recycle,
        )

    final override fun waitVisible(command: WaitVisible) =
        engine.waits.waitVisible(turn.context, turn.selectors[command.selector], exactlyOne = command.exactlyOne)

    final override fun waitGone(command: WaitGone) = engine.waits.waitGone(turn.context, turn.selectors[command.selector])

    final override fun waitCount(command: WaitCount) =
        engine.waits.waitCount(turn.context, turn.selectors[command.selector], command.expected)

    final override fun waitStable(command: WaitStable) {
        val stable = command.stableForMs
        when (command.predicateCase) {
            WaitStable.PredicateCase.VISIBLE -> engine.waits.waitVisible(turn.context, turn.selectors[command.visible.selector], command.visible.exactlyOne, stable)
            WaitStable.PredicateCase.GONE -> engine.waits.waitGone(turn.context, turn.selectors[command.gone.selector], stable)
            WaitStable.PredicateCase.COUNT -> engine.waits.waitCount(turn.context, turn.selectors[command.count.selector], command.count.expected, stable)
            WaitStable.PredicateCase.STATE -> engine.waits.waitState(turn.context, turn.selectors[command.state.selector], command.state, engine.queries::snapshotOf, stable)
            WaitStable.PredicateCase.REACHABLE ->
                engine.waits.waitReachable(turn.context, turn.selectors[command.reachable.selector], probe(command.reachable.selector), stable)
            else -> error("Validated stable wait has no predicate")
        }
    }

    final override fun waitState(command: WaitState) =
        engine.waits.waitState(turn.context, turn.selectors[command.selector], command, engine.queries::snapshotOf)

    final override fun waitAppVisible(command: WaitAppVisible) = engine.waits.waitAppVisible(turn.context, command)

    final override fun tap(command: Tap) = engine.gestures.tap(turn.context, command, turn.selectors[command.selector], turn.pace, turn.observeTap)

    final override fun longTap(command: LongTap) = engine.gestures.longTap(turn.context, turn.selectors[command.selector], turn.pace, turn.observeTap)

    final override fun multiTap(command: MultiTap) = engine.gestures.multiTap(turn.context, command, turn.selectors[command.selector], turn.pace, turn.observeTap)

    final override fun hold(command: TimedPress) = engine.gestures.hold(turn.context, command, turn.selectors[command.selector], turn.pace, turn.observeTap)

    final override fun tapOutsidePanel(command: TapOutsidePanel): OutsideTouch =
        engine.gestures.tapOutsidePanel(turn.context, command, turn.selectors[command.selector], turn.pace, turn.observeTap)

    final override fun setText(command: SetText) = engine.fields.setText(turn.context, command, turn.selectors[command.selector])

    final override fun clearText(command: ClearText) = engine.fields.clearText(turn.context, turn.selectors[command.selector])

    final override fun swipe(command: Swipe) = engine.gestures.swipe(turn.context, command, turn.selectors[command.selector])

    final override fun scroll(command: Scroll) {
        engine.gestures.scroll(turn.context, command, turn.selectors[command.selector], turn.pace)
    }

    final override fun scrollObserved(command: Scroll) = engine.gestures.scroll(turn.context, command, turn.selectors[command.selector], turn.pace)

    final override fun doubleTap(command: DoubleTap) = engine.gestures.doubleTap(turn.context, turn.selectors[command.selector], turn.pace, turn.observeTap)

    final override fun drag(command: Drag) = engine.gestures.drag(turn.context, turn.selectors[command.selector], turn.selectors[command.target], turn.pace)

    final override fun pinch(command: Pinch) = engine.gestures.pinch(turn.context, command, turn.selectors[command.selector])

    final override fun fling(command: Fling) = engine.gestures.fling(turn.context, command, turn.selectors[command.selector], turn.pace)
}
