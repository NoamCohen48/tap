package io.github.noamcohen48.tap.daemon.appmap

import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.EvidenceScreen
import io.github.noamcohen48.tap.api.v1.Match
import io.github.noamcohen48.tap.api.v1.Node
import io.github.noamcohen48.tap.api.v1.ScreenNode
import io.github.noamcohen48.tap.api.v1.TextProperty
import io.github.noamcohen48.tap.daemon.core.LogRedactor
import io.github.noamcohen48.tap.protocol.mapInputSelectors

/**
 * Takes what somebody typed out of the screens of one device's path, before a map is drawn from them or
 * keeps them: the values of the fields, the texts in a field that show its value, and the texts that
 * repeat a value of this screen or of the one before it ("No results for …").
 *
 * A text that showed before the field held the value is the app's own ("Add a note" with "a" typed) and
 * stays as it is. So a text says the same on two screens in a row, and typing alone changes none. So is a
 * text that is the value and nothing else once the field is gone: the title of a page that was opened from
 * its own search. Without it that page had no name, and every page found by search was the same one.
 *
 * This is a best effort for what people type while they record. A real secret is typed as `sensitive`, and
 * [LogRedactor] takes that out before anything is kept.
 */
internal class TypedValues {
    /** What the fields held on the last step's screen and those kept since. */
    private var held = emptySet<String>()

    /** What is told for each text of those screens. */
    private var told = emptyMap<String, String>()

    /** A [screen] without what was typed. */
    inner class Read(
        val screen: EvidenceScreen,
        private val values: Set<String>,
        private val texts: (String) -> String,
    ) {
        /** [command] as a map may tell it: its selectors can look for a typed text. */
        fun hide(command: Command): Command = command.withTexts { if (it in values) HIDDEN else texts(it).let { text -> if (text == FILLED) HIDDEN else text } }
    }

    /** The next [screen] of the path; [step] says that an input was made on it. */
    fun read(
        screen: EvidenceScreen,
        step: Boolean,
    ): Read {
        val typed = screen.nodesList.filter { ScreenLook.editable(it) && !it.showingHint && it.text.isNotBlank() }.mapTo(HashSet()) { it.text }
        val own = typed.mapTo(HashSet(), ScreenLook::line)
        val hide = hider(own + held)
        val names = held - own
        val before = told
        val now = HashMap<String, String>()

        fun text(text: String) =
            if (text.isBlank()) text else now.getOrPut(text) { if (ScreenLook.line(text) in names) text else before[text] ?: hide(text) }
        val nodes = nodes(screen.nodesList, ::text)
        val toasts = screen.toastsList.map { it.toBuilder().setToast(it.toast.toBuilder().setText(text(it.toast.text))).build() }
        held = if (step) own else held + own
        told = if (step) now.toMap() else before + now
        return Read(
            screen
                .toBuilder()
                .clearNodes()
                .addAllNodes(nodes)
                .clearToasts()
                .addAllToasts(toasts)
                .build(),
            typed,
        ) { now[it] ?: before[it] ?: hide(it) }
    }

    private fun nodes(
        nodes: List<ScreenNode>,
        text: (String) -> String,
    ): List<ScreenNode> {
        // The nodes around the one that comes now, each with the letters and digits of the field it is in.
        val open = ArrayDeque<Pair<Int, String>>()
        return nodes.map { node ->
            while (open.isNotEmpty() && open.last().first >= node.depth) open.removeLast()
            val field = ScreenLook.editable(node)
            val inside = if (field) signs(if (node.showingHint) "" else node.text) else open.lastOrNull()?.second.orEmpty()

            fun said(own: String) = if (inside.isNotEmpty() && signs(own) == inside) FILLED else text(own)
            val shown = if (field && !node.showingHint && node.text.isNotEmpty()) FILLED else said(node.text)
            open.addLast(node.depth to inside)
            node
                .toBuilder()
                .setText(shown)
                .setContentDescription(said(node.contentDescription))
                .setError(text(node.error))
                .build()
                // An absent text and an empty one are the same to a map; most nodes stay as they are.
                .let { if (it.text == node.text && it.contentDescription == node.contentDescription && it.error == node.error) node else it }
        }
    }

    companion object {
        /** In place of what a field holds: that it holds something can be the reason for what a step led to. */
        const val FILLED = LogRedactor.REDACTED

        /** In place of a value in a sentence or a selector. */
        const val HIDDEN = "…"

        /** A shorter number says nothing about anybody, and a counter would be another text for each value. */
        private const val MIN_DIGITS = 4

        private fun signs(text: String) = text.filter(Char::isLetterOrDigit)

        private fun hider(values: Set<String>): (String) -> String {
            val told = values.filter { value -> value != FILLED && (value.any(Char::isLetter) || value.count(Char::isDigit) >= MIN_DIGITS) }.sortedByDescending { it.length }
            if (told.isEmpty()) return { it }
            val each = told.joinToString("|") { value -> value.split(' ').joinToString("\\s+", transform = Regex::escape) }
            val value = Regex("(?<![\\p{L}\\p{N}])($each)(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
            val whole = told.toHashSet()
            return { if (ScreenLook.line(it) in whole) FILLED else it.replace(value, HIDDEN) }
        }

        /** [command] without any text its selectors look for, when nothing says which of them was typed. */
        fun hideAll(command: Command): Command = command.withTexts { HIDDEN }

        private fun Command.withTexts(change: (String) -> String): Command = mapInputSelectors { it.toBuilder().setNode(it.node.withTexts(change)).build() }

        private fun Node.withTexts(change: (String) -> String): Node =
            when (kindCase) {
                Node.KindCase.MATCH -> if (match.property in TEXTS) toBuilder().setMatch(match.withText(change)).build() else this

                Node.KindCase.RELATED -> toBuilder().setRelated(related.toBuilder().setNode(related.node.withTexts(change))).build()

                Node.KindCase.ALL_OF -> toBuilder().setAllOf(allOf.toBuilder().clearNodes().addAllNodes(allOf.nodesList.map { it.withTexts(change) })).build()

                Node.KindCase.ANY_OF -> toBuilder().setAnyOf(anyOf.toBuilder().clearNodes().addAllNodes(anyOf.nodesList.map { it.withTexts(change) })).build()

                Node.KindCase.FLAG, Node.KindCase.RESOURCE, Node.KindCase.KIND_NOT_SET, null -> this
            }

        private fun Match.withText(change: (String) -> String): Match = toBuilder().setValue(change(value)).build()

        private val TEXTS = setOf(TextProperty.PROPERTY_TEXT, TextProperty.PROPERTY_CONTENT_DESCRIPTION, TextProperty.PROPERTY_HINT)
    }
}
