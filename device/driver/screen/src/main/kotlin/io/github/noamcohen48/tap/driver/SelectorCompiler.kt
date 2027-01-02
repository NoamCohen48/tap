package io.github.noamcohen48.tap.driver

import io.github.noamcohen48.tap.api.v1.Selector
import io.github.noamcohen48.tap.protocol.CommandValidation

/**
 * A selector compiled for one command, once per request and reused by every poll of it.
 * [pick] says which match an action targets. Every selector searches the visible windows;
 * package ownership, when desired, is an ordinary node predicate.
 */
interface CompiledSelector {
    val pick: SelectorPick

    /** Evaluated by walking the searched windows' node trees. Any valid selector can be. */
    class Traversal(
        override val pick: SelectorPick,
        val predicate: NodePredicate,
    ) : CompiledSelector
}

/** Validates and compiles; an invalid selector is an `InvalidCommandException`. */
fun interface SelectorCompiler {
    fun compile(selector: Selector): CompiledSelector
}

/** Walks the tree for every selector. */
object TraversalCompiler : SelectorCompiler {
    override fun compile(selector: Selector): CompiledSelector {
        CommandValidation.validateSelector(selector)
        return CompiledSelector.Traversal(SelectorPick.of(selector), NodePredicate(selector.node))
    }
}
