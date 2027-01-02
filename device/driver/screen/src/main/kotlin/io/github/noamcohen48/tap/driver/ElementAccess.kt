package io.github.noamcohen48.tap.driver

import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.protocol.MAX_MATCH_COUNT

/**
 * Selector evaluation against all visible windows. Selectors arrive compiled (once per
 * request); elements are resolved per call and recycled by the caller, so
 * nothing here outlives one command. An element of a web page that is scrolled out of its container
 * is no match ([WebNodes]).
 */
abstract class ElementAccess {
    /** Exactly one of [element] and [errorCode] is set. */
    data class Resolution(val element: ScreenElement?, val errorCode: ErrorCode?)

    /** Resolves an action target according to the selector's [SelectorPick]. */
    fun resolve(
        target: CompiledSelector,
        onAmbiguous: ((List<ScreenElement>) -> Unit)? = null,
    ): Resolution {
        val elements = matches(target, target.pick.wanted)
        val outcome = target.pick.choose(elements.size)
        val chosenIndex = (outcome as? SelectorPick.Outcome.Chosen)?.index ?: -1
        try {
            if (outcome is SelectorPick.Outcome.Failed && outcome.code == ErrorCode.ERR_AMBIGUOUS) {
                onAmbiguous?.invoke(elements)
            }
        } finally {
            elements.forEachIndexed { i, element -> if (i != chosenIndex) element.recycle() }
        }
        return when (outcome) {
            is SelectorPick.Outcome.Chosen -> Resolution(elements[chosenIndex], null)
            is SelectorPick.Outcome.Failed -> Resolution(null, outcome.code)
        }
    }

    /**
     * Presence query: whether the node the selector's pick asks for is there, so `at(2)` needs three
     * matches; without a pick, one or more. Null
     * when the tree changed under the search (a stale element): the answer is unknown, never
     * "absent", so callers poll again instead of reporting a re-render as gone.
     */
    fun presence(target: CompiledSelector): Boolean? =
        try {
            isPresent(target, target.pick.present)
        } catch (_: StaleElementException) {
            null
        }

    /** Whether there are [needed] matches. */
    protected open fun isPresent(
        target: CompiledSelector,
        needed: Int,
    ): Boolean = matches(target, needed).onEach(ScreenElement::recycle).size == needed

    /** Number of matches in the searched windows whatever the pick, capped at [MAX_MATCH_COUNT]; null when stale (see [presence]). */
    fun count(target: CompiledSelector, limit: Int = MAX_MATCH_COUNT): Int? =
        try {
            matches(target, limit).onEach(ScreenElement::recycle).size
        } catch (_: StaleElementException) {
            null
        }

    /**
     * Up to [limit] matches, each window in order, and within a window in post-order (a match after the
     * matches inside it), so `first` / `at n` pick the same node however a selector was compiled. The
     * caller recycles them. A stale tree throws [StaleElementException].
     */
    abstract fun matches(
        target: CompiledSelector,
        limit: Int,
    ): List<ScreenElement>

    /** [matches] by walking the trees under [roots], in the order the accessibility service reports windows. */
    protected fun walk(
        roots: List<ScreenElement>,
        target: CompiledSelector.Traversal,
        limit: Int,
    ): List<ScreenElement> =
        postOrderMatches(roots, ScreenElement::children, { target.predicate.matches(it) && !WebNodes.scrolledOut(it) }, ::recycleQuietly, limit)
}

/**
 * Up to [limit] of the nodes under [roots] (the roots included) that [matches] accepts, in
 * depth-first post-order: a node comes after every match inside it, as `ByMatcher` returns
 * them. Every node that is not returned is [recycle]d, as is everything when the walk throws
 * (the error itself propagates unchanged).
 */
fun <T> postOrderMatches(
    roots: List<T>,
    children: (T) -> List<T>,
    matches: (T) -> Boolean,
    recycle: (T) -> Unit,
    limit: Int,
): List<T> {
    val found = mutableListOf<T>()

    // Its children's matches first, then the node itself while there is room.
    fun visit(node: T) {
        var kept = false
        try {
            if (found.size < limit) {
                children(node).let { kids ->
                    kids.forEachIndexed { i, child ->
                        try {
                            if (found.size < limit) visit(child) else recycle(child)
                        } catch (error: Throwable) {
                            kids.drop(i + 1).forEach(recycle)
                            throw error
                        }
                    }
                }
            }
            if (found.size < limit && matches(node)) {
                found += node
                kept = true
            }
        } finally {
            if (!kept) recycle(node)
        }
    }
    roots.forEachIndexed { i, root ->
        try {
            if (found.size < limit) visit(root) else recycle(root)
        } catch (error: Throwable) {
            roots.drop(i + 1).forEach(recycle)
            found.forEach(recycle)
            throw error
        }
    }
    return found
}
