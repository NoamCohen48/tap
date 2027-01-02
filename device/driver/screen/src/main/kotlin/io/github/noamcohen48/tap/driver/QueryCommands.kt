package io.github.noamcohen48.tap.driver

import io.github.noamcohen48.tap.api.v1.Bounds
import io.github.noamcohen48.tap.api.v1.ElementSnapshot
import io.github.noamcohen48.tap.api.v1.ElementSnapshotList
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.protocol.CommandFailure
import io.github.noamcohen48.tap.protocol.MAX_SNAPSHOT_MATCHES
import io.github.noamcohen48.tap.driver.engine.CommandContext

/** Read-only element queries (`exists`, `count`, `reachable`, `snapshot`, `snapshots`). */
class QueryCommands(
    private val objects: ElementAccess,
    private val visibleBounds: VisibleBounds,
) {
    fun exists(
        context: CommandContext,
        target: CompiledSelector,
    ): Boolean = retryWhileStale(context) { objects.presence(target) }

    fun count(
        context: CommandContext,
        target: CompiledSelector,
    ): Int = retryWhileStale(context) { objects.count(target) }

    /** Whether a tap would land on [probe]'s node now; false when it is covered or absent. */
    fun reachable(
        context: CommandContext,
        probe: ReachabilityProbe<ScreenElement>,
    ): Boolean =
        when (retryWhileStale(context, probe::read)) {
            Reach.Reachable -> true
            is Reach.Covered, Reach.Missing -> false
            Reach.Ambiguous -> throw CommandFailure(ErrorCode.ERR_AMBIGUOUS)
        }

    /**
     * Reads one element's state at this instant; the element is recycled before returning.
     * `text` is the raw accessibility text (the hint, while one is shown on API 26+), with
     * `showing_hint` saying so, so the snapshot agrees with what text selectors match.
     */
    fun snapshot(target: CompiledSelector): ElementSnapshot {
        val element = objects.resolveTarget(target)
        return try {
            snapshotOf(element)
        } finally {
            element.recycle()
        }
    }

    /** One fresh match set; no stale retries or partial results. */
    fun snapshots(context: CommandContext, target: CompiledSelector): ElementSnapshotList {
        context.checkpoint()
        return bulkSnapshots(
            objects.matches(target, MAX_SNAPSHOT_MATCHES + 1),
            ::snapshotOf,
            ::recycleQuietly,
            context::checkpoint,
        )
    }

    /** [snapshot] of an element the caller already resolved and recycles. */
    fun snapshotOf(element: ScreenElement): ElementSnapshot =
        run {
            val node = element.accessibilityNodeInfo
            val bounds = visibleBounds.of(node)
            ElementSnapshot
                .newBuilder()
                .apply {
                    node.className?.toString()?.let(::setClassName)
                    node.packageName?.toString()?.let(::setPackageName)
                    node.viewIdResourceName?.let(::setResourceName)
                    node.text?.toString()?.let(::setText)
                    node.contentDescription?.toString()?.let(::setContentDescription)
                    node.hintText?.toString()?.let(::setHint)
                }.setBounds(
                    Bounds
                        .newBuilder()
                        .setLeft(bounds.left)
                        .setTop(bounds.top)
                        .setRight(bounds.right)
                        .setBottom(bounds.bottom),
                ).setCheckable(node.isCheckable)
                .setChecked(node.isChecked)
                .setClickable(node.isClickable)
                .setEnabled(node.isEnabled)
                .setFocusable(node.isFocusable)
                .setFocused(node.isFocused)
                .setLongClickable(node.isLongClickable)
                .setScrollable(node.isScrollable)
                .setSelected(node.isSelected)
                .setChildCount(node.childCount)
                .setShowingHint(node.isShowingHintText)
                .setEditable(node.isEditable)
                .setWeb(WebNodes.isWeb(node))
                .apply {
                    val (standard, custom) = AccessibilityActionCommands.offered(node)
                    addAllActions(standard)
                    addAllCustomActions(custom)
                    AccessibilityActionCommands.range(node)?.let(::setRange)
                }.build()
        }

    /**
     * A one-shot query whose read was stale (null) is read again rather than answered as
     * absent; the command's own deadline (or a cancel) bounds the retries.
     */
    private inline fun <T : Any> retryWhileStale(
        context: CommandContext,
        read: () -> T?,
    ): T {
        while (true) {
            context.checkpoint()
            read()?.let { return it }
            context.sleep(STALE_RETRY_MS)
        }
    }

    private companion object {
        const val STALE_RETRY_MS = 25L
    }
}
