@file:JvmName("Selectors")

package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.AllOf
import io.github.noamcohen48.tap.api.v1.AnyOf
import io.github.noamcohen48.tap.api.v1.At
import io.github.noamcohen48.tap.api.v1.First
import io.github.noamcohen48.tap.api.v1.Flag
import io.github.noamcohen48.tap.api.v1.Match
import io.github.noamcohen48.tap.api.v1.Node
import io.github.noamcohen48.tap.api.v1.NodeFlag
import io.github.noamcohen48.tap.api.v1.Related
import io.github.noamcohen48.tap.api.v1.Relation
import io.github.noamcohen48.tap.api.v1.ResourceId
import io.github.noamcohen48.tap.api.v1.TextProperty
import io.github.noamcohen48.tap.api.v1.MatchMode as ProtoMatchMode
import io.github.noamcohen48.tap.api.v1.Selector as SelectorProto

/**
 * An immutable description of one accessibility node.
 *
 * Build one with the top-level functions ([text], [res], [desc], ...), narrow it with the
 * methods below and combine selectors with [and] / [or]; each call returns a new selector. Bind
 * it with [App.element] for package ownership or [Screen.element] for whatever is visible.
 * Mutations require exactly one match.
 *
 * A [Selector] builds the server API's `tap.v1.Selector`, a small expression tree that the
 * server forwards to the driver unchanged, so anything built here is validated identically by
 * the server and the driver; [render] shows that tree, and exceptions quote it. Building a selector performs no
 * I/O; each terminal action resolves it again.
 */
class Selector internal constructor(
    internal val proto: SelectorProto,
) {
    private val node: Node get() = proto.node

    private fun withNode(node: Node): Selector = Selector(proto.toBuilder().setNode(node).build())

    /** This selector's node, further constrained by [other]. */
    private fun also(other: Node): Selector = withNode(conjunction(node, other))

    // --- Property refinements ---------------------------------------------------------------

    /** Also require this text ([mode]: exact, contains, starts with, ends with, RE2 regex), in any case with [ignoreCase]. */
    fun andText(
        value: String,
        mode: MatchMode = MatchMode.EXACT,
        ignoreCase: Boolean = false,
    ): Selector = also(match(TextProperty.PROPERTY_TEXT, value, mode, ignoreCase))

    /** Also require this content description; [mode] and [ignoreCase] as for [andText]. */
    fun andDesc(
        value: String,
        mode: MatchMode = MatchMode.EXACT,
        ignoreCase: Boolean = false,
    ): Selector = also(match(TextProperty.PROPERTY_CONTENT_DESCRIPTION, value, mode, ignoreCase))

    /** Also require this widget class name. */
    fun andClassName(
        value: String,
        mode: MatchMode = MatchMode.EXACT,
    ): Selector = also(match(TextProperty.PROPERTY_CLASS_NAME, value, mode))

    /** Also require this hint (empty text fields); [mode] and [ignoreCase] as for [andText]. */
    fun andHint(
        value: String,
        mode: MatchMode = MatchMode.EXACT,
        ignoreCase: Boolean = false,
    ): Selector = also(match(TextProperty.PROPERTY_HINT, value, mode, ignoreCase))

    /** Also require the resource id `packageName:id/name`. */
    fun andRes(
        packageName: String,
        name: String,
    ): Selector = also(resource(name, packageName))

    /** Also require the resource id `name` of any package (see [res]). */
    fun andRes(name: String): Selector = also(resource(name))

    /** Require `isCheckable == value`. */
    fun checkable(value: Boolean = true): Selector = also(flag(NodeFlag.FLAG_CHECKABLE, value))

    /** Require `isChecked == value`. */
    fun checked(value: Boolean = true): Selector = also(flag(NodeFlag.FLAG_CHECKED, value))

    /** Require `isClickable == value`. */
    fun clickable(value: Boolean = true): Selector = also(flag(NodeFlag.FLAG_CLICKABLE, value))

    /** Require `isEnabled == value`. */
    fun enabled(value: Boolean = true): Selector = also(flag(NodeFlag.FLAG_ENABLED, value))

    /** Require `isFocusable == value`. */
    fun focusable(value: Boolean = true): Selector = also(flag(NodeFlag.FLAG_FOCUSABLE, value))

    /** Require `isFocused == value`. */
    fun focused(value: Boolean = true): Selector = also(flag(NodeFlag.FLAG_FOCUSED, value))

    /** Require `isLongClickable == value`. */
    fun longClickable(value: Boolean = true): Selector = also(flag(NodeFlag.FLAG_LONG_CLICKABLE, value))

    /** Require `isScrollable == value`. */
    fun scrollable(value: Boolean = true): Selector = also(flag(NodeFlag.FLAG_SCROLLABLE, value))

    /** Require `isEditable == value`: editable text, whatever its class. */
    fun editable(value: Boolean = true): Selector = also(flag(NodeFlag.FLAG_EDITABLE, value))

    /** Require `isSelected == value`. */
    fun selected(value: Boolean = true): Selector = also(flag(NodeFlag.FLAG_SELECTED, value))

    // --- Combinators ------------------------------------------------------------------------

    /**
     * Both must hold on the same node: `text("Add") and clickable()`. The result keeps this
     * selector's scope and match choice; [other] must not carry its own match choice
     * ([first]/[at]) or a different scope, because a node predicate cannot express either and
     * silently dropping them would target a different element.
     *
     * @throws IllegalArgumentException when [other] has a match choice or a different scope.
     */
    infix fun and(other: Selector): Selector = also(operand("and", other))

    /**
     * Either may hold: `text("Allow") or text("Allow only while using the app")`. Same operand
     * rules as [and]. Disjunctions are evaluated by the driver's tree walk rather than a native
     * UiAutomator lookup, which is a little slower on big screens.
     *
     * @throws IllegalArgumentException when [other] has a match choice or a different scope.
     */
    infix fun or(other: Selector): Selector = withNode(disjunction(node, operand("or", other)))

    // --- Relations ----------------------------------------------------------------------------
    // A related node is a bare predicate (`tap.v1.Related.node`), so the operand of every
    // `has*` relation follows the same rules as [and].

    /**
     * This element must have a descendant matching [other]: `res("card").hasDescendant(text("Play"))`.
     *
     * @throws IllegalArgumentException when [other] has a match choice or a different scope.
     */
    fun hasDescendant(other: Selector): Selector = also(related(Relation.RELATION_DESCENDANT, operand("hasDescendant", other)))

    /**
     * Keep matching this node, but only when a direct child matches [other].
     *
     * @throws IllegalArgumentException when [other] has a match choice or a different scope.
     */
    fun hasChild(other: Selector): Selector = also(related(Relation.RELATION_CHILD, operand("hasChild", other)))

    /**
     * Keep matching this node, but only when its parent matches [other].
     *
     * @throws IllegalArgumentException when [other] has a match choice or a different scope.
     */
    fun hasParent(other: Selector): Selector = also(related(Relation.RELATION_PARENT, operand("hasParent", other)))

    /**
     * Keep matching this node, but only when an ancestor matches [other].
     *
     * @throws IllegalArgumentException when [other] has a match choice or a different scope.
     */
    fun hasAncestor(other: Selector): Selector = also(related(Relation.RELATION_ANCESTOR, operand("hasAncestor", other)))

    /**
     * An element matching [other] somewhere below this one. The result keeps [other]'s match
     * choice and this selector's scope. This selector must not carry a match choice itself:
     * the ancestor is a bare predicate, so `list.at(2).descendant(x)` would otherwise search
     * under every list. Narrow the ancestor with predicates instead, or pick among the results
     * (`list.descendant(x).at(2)`).
     *
     * @throws IllegalArgumentException when this selector has a match choice, or [other] has a
     *   scope different from this one.
     */
    fun descendant(other: Selector): Selector = relative("descendant", Relation.RELATION_ANCESTOR, other)

    /**
     * A direct child of this element matching [other]. Same rules as [descendant].
     *
     * @throws IllegalArgumentException when this selector has a match choice, or [other] has a
     *   scope different from this one.
     */
    fun child(other: Selector): Selector = relative("child", Relation.RELATION_PARENT, other)

    private fun relative(
        operation: String,
        relation: Relation,
        other: Selector,
    ): Selector {
        require(!hasPick) {
            "$operation: the receiver ${render()} has a match choice (first()/at()), which a relation cannot carry; " +
                "apply first()/at() to the result instead"
        }
        return Selector(
            other.proto.toBuilder().setNode(conjunction(other.node, related(relation, node))).build(),
        )
    }

    /** [other]'s node, after checking that composing it into this selector loses nothing. */
    private fun operand(
        operation: String,
        other: Selector,
    ): Node {
        require(!other.hasPick) {
            "$operation: the operand ${other.render()} has a match choice (first()/at()), which a node predicate cannot carry; " +
                "apply first()/at() to the combined selector instead"
        }
        return other.node
    }

    /** True when a non-default match choice (`first`/`at`) is set; `exactly_one` is the default. */
    internal val hasPick: Boolean
        get() = proto.pickCase == SelectorProto.PickCase.FIRST || proto.pickCase == SelectorProto.PickCase.AT

    /**
     * This selector restricted to nodes of [packageName]: one more predicate on the node, so
     * package ownership travels in the selector itself ([App.element]). An exact top-level
     * package predicate already naming this package is kept unchanged, including the pick.
     * Ownership only inside an OR branch or a relation still needs the predicate.
     */
    internal fun inPackage(packageName: String): Selector {
        val conjuncts = if (node.hasAllOf()) node.allOf.nodesList else listOf(node)
        val alreadyOwned = conjuncts.any {
            it.hasMatch() && it.match.property == TextProperty.PROPERTY_PACKAGE_NAME &&
                it.match.value == packageName &&
                (it.match.mode == ProtoMatchMode.MATCH_EXACT || it.match.mode == ProtoMatchMode.MATCH_UNSPECIFIED)
        }
        if (alreadyOwned) return this
        return withNode(conjunction(node, match(TextProperty.PROPERTY_PACKAGE_NAME, packageName, MatchMode.EXACT)))
    }

    /** Accept the first match in accessibility order instead of requiring exactly one. */
    fun first(): Selector = Selector(proto.toBuilder().setFirst(First.getDefaultInstance()).build())

    /** Accept the [index]-th match (0-based) in accessibility order instead of requiring exactly one. */
    fun at(index: Int): Selector {
        require(index in 0 until Int.MAX_VALUE) { "index must be in 0..${Int.MAX_VALUE - 1}" }
        return Selector(proto.toBuilder().setAt(At.newBuilder().setIndex(index)).build())
    }

    /**
     * The selector as one-line protobuf text, exactly the tree the device will see (for example
     * `node { match { property: PROPERTY_TEXT value: "OK" } }`); also used in exceptions.
     */
    fun render(): String = proto.renderText()

    override fun toString(): String = render()

    override fun equals(other: Any?): Boolean = other is Selector && other.proto == proto

    override fun hashCode(): Int = proto.hashCode()
}

// --- Node constructors (the proto tree, normalised) ------------------------------------------

internal fun match(
    property: TextProperty,
    value: String,
    mode: MatchMode,
    ignoreCase: Boolean = false,
): Node =
    Node
        .newBuilder()
        .setMatch(
            Match
                .newBuilder()
                .setProperty(property)
                .setValue(value)
                .setMode(mode.toProto())
                .setIgnoreCase(ignoreCase),
        ).build()

internal fun flag(
    property: NodeFlag,
    value: Boolean,
): Node = Node.newBuilder().setFlag(Flag.newBuilder().setProperty(property).setValue(value)).build()

private fun resource(
    name: String,
    packageName: String? = null,
): Node = Node.newBuilder().setResource(ResourceId.newBuilder().setName(name).apply { packageName?.let(::setPackageName) }).build()

private fun related(
    relation: Relation,
    node: Node,
): Node = Node.newBuilder().setRelated(Related.newBuilder().setRelation(relation).setNode(node)).build()

/** A conjunction with nested `all_of`s flattened, so refinements chain into one flat node. */
private fun conjunction(vararg nodes: Node): Node {
    val flat = nodes.flatMap { if (it.hasAllOf()) it.allOf.nodesList else listOf(it) }
    return flat.singleOrNull() ?: Node.newBuilder().setAllOf(AllOf.newBuilder().addAllNodes(flat)).build()
}

/** A disjunction with nested `any_of`s flattened. */
private fun disjunction(vararg nodes: Node): Node {
    val flat = nodes.flatMap { if (it.hasAnyOf()) it.anyOf.nodesList else listOf(it) }
    return flat.singleOrNull() ?: Node.newBuilder().setAnyOf(AnyOf.newBuilder().addAllNodes(flat)).build()
}

private fun selector(node: Node): Selector = Selector(SelectorProto.newBuilder().setNode(node).build())

// --- Entry points -----------------------------------------------------------------------------

/**
 * Visible text. Compose `Text` and View `TextView`/`Button` both expose this. The comparison is
 * case-sensitive unless [ignoreCase], which works under every [mode]: a button with `textAllCaps`
 * (the Material default in Views) reports `SIGN IN`, so `text("Sign in")` misses it and
 * `text("Sign in", ignoreCase = true)` finds it. Whitespace always counts.
 */
fun text(
    value: String,
    mode: MatchMode = MatchMode.EXACT,
    ignoreCase: Boolean = false,
): Selector = selector(match(TextProperty.PROPERTY_TEXT, value, mode, ignoreCase))

/** Text containing [value], in any case with [ignoreCase]. */
fun textContains(
    value: String,
    ignoreCase: Boolean = false,
): Selector = text(value, MatchMode.CONTAINS, ignoreCase)

/** Text starting with [value], in any case with [ignoreCase]. */
fun textStartsWith(
    value: String,
    ignoreCase: Boolean = false,
): Selector = text(value, MatchMode.STARTS_WITH, ignoreCase)

/** Text fully matching the RE2 regular expression [re2] (linear time; no backreferences or lookaround), in any case with [ignoreCase]. */
fun textMatches(
    re2: String,
    ignoreCase: Boolean = false,
): Selector = text(re2, MatchMode.REGEX, ignoreCase)

/** `contentDescription` (View) / `contentDescription` semantics (Compose); [mode] and [ignoreCase] as for [text]. */
fun desc(
    value: String,
    mode: MatchMode = MatchMode.EXACT,
    ignoreCase: Boolean = false,
): Selector = selector(match(TextProperty.PROPERTY_CONTENT_DESCRIPTION, value, mode, ignoreCase))

/** Exactly the Android View resource id `packageName:id/name`. */
fun resId(
    packageName: String,
    name: String,
): Selector = selector(resource(name, packageName))

/**
 * Resource id `name` in any package (`<package>:id/name`), or a Compose `testTag` `name` under
 * `testTagsAsResourceId`. Under [App.element] only that app's nodes match; under
 * [Screen.element] any visible package's. Use [resId] to name the id's package explicitly.
 */
fun res(name: String): Selector = selector(resource(name))

/** Widget class name, e.g. `android.widget.EditText`. */
fun className(
    value: String,
    mode: MatchMode = MatchMode.EXACT,
): Selector = selector(match(TextProperty.PROPERTY_CLASS_NAME, value, mode))

/** Hint of an empty text field (an empty `EditText` shows its hint as its text); [mode] and [ignoreCase] as for [text]. */
fun hint(
    value: String,
    mode: MatchMode = MatchMode.EXACT,
    ignoreCase: Boolean = false,
): Selector = selector(match(TextProperty.PROPERTY_HINT, value, mode, ignoreCase))

/** Any node with the given boolean property; combine with the `and*` builders. */
fun clickable(): Selector = selector(flag(NodeFlag.FLAG_CLICKABLE, true))

/** Any scrollable node; combine with the `and*` builders. */
fun scrollable(): Selector = selector(flag(NodeFlag.FLAG_SCROLLABLE, true))

/** A node that is enabled (or not). Mostly a condition: `app.await(res("pay")).until(enabled() and text("Pay"))`. */
fun enabled(value: Boolean = true): Selector = selector(flag(NodeFlag.FLAG_ENABLED, value))

/** A node that is checked (or not); a node that is not checkable reads unchecked. */
fun checked(value: Boolean = true): Selector = selector(flag(NodeFlag.FLAG_CHECKED, value))

/** A node that can be checked (or not). */
fun checkable(value: Boolean = true): Selector = selector(flag(NodeFlag.FLAG_CHECKABLE, value))

/** A node that has input focus (or not). */
fun focused(value: Boolean = true): Selector = selector(flag(NodeFlag.FLAG_FOCUSED, value))

/** A node that can take input focus (or not). */
fun focusable(value: Boolean = true): Selector = selector(flag(NodeFlag.FLAG_FOCUSABLE, value))

/** A node that takes a long click (or not). */
fun longClickable(value: Boolean = true): Selector = selector(flag(NodeFlag.FLAG_LONG_CLICKABLE, value))

/** A node that is selected (or not). */
fun selected(value: Boolean = true): Selector = selector(flag(NodeFlag.FLAG_SELECTED, value))

/** Editable text (or not), whatever its class: `EditText`, a Compose text field, a WebView input. */
fun editable(value: Boolean = true): Selector = selector(flag(NodeFlag.FLAG_EDITABLE, value))

/**
 * Any of the selectors may match: `anyOf(text("OK"), text("Allow"), desc("Accept"))`. Match
 * choice comes from [first]; the others follow the operand rules of [Selector.or].
 */
fun anyOf(
    first: Selector,
    vararg rest: Selector,
): Selector = rest.fold(first) { acc, next -> acc or next }

/**
 * All of the selectors must hold on one node. Match choice comes from [first]; the
 * others follow the operand rules of [Selector.and].
 */
fun allOf(
    first: Selector,
    vararg rest: Selector,
): Selector = rest.fold(first) { acc, next -> acc and next }
