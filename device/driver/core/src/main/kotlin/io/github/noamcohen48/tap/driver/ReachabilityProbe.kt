package io.github.noamcohen48.tap.driver

import androidx.test.uiautomator.StaleObjectException
import io.github.noamcohen48.tap.api.v1.ErrorCode

/** Whether a touch on the node a selector picks would land on it, at one moment. */
internal sealed interface Reach {
    /** One node, and nothing the driver can see would take the touch instead. */
    data object Reachable : Reach

    /** One node, but [cover] (a sentence naming what is on top) would take the touch. */
    data class Covered(val cover: String) : Reach

    /** No node to touch: absent, or covered completely (Android then reports it not visible). */
    data object Missing : Reach

    /** Several nodes and no pick: there is no one node to touch. */
    data object Ambiguous : Reach
}

/**
 * One read of [Reach] over nodes of type [T] (`UiObject2` on a device), for `reachable` and every
 * poll of `wait_reachable`. The lookup and the check are passed in, so the rules are tested
 * without a device. [coverOf] is the check gestures make ([TouchReachability]), so the answer is
 * what a tap would meet. The resolved node is always [recycle]d.
 */
internal class ReachabilityProbe<T : Any>(
    private val resolve: () -> Pair<T?, ErrorCode?>,
    private val coverOf: (T) -> String?,
    private val recycle: (T) -> Unit,
) {
    /** Null when the tree changed under the read: the answer is unknown, so callers read again. */
    fun read(): Reach? =
        try {
            val (node, error) = resolve()
            if (node == null) {
                if (error == ErrorCode.ERR_AMBIGUOUS) Reach.Ambiguous else Reach.Missing
            } else {
                try {
                    coverOf(node)?.let(Reach::Covered) ?: Reach.Reachable
                } finally {
                    recycle(node)
                }
            }
        } catch (_: StaleObjectException) {
            null
        }
}
