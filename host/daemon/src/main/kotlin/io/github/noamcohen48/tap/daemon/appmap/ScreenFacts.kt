package io.github.noamcohen48.tap.daemon.appmap

import io.github.noamcohen48.tap.api.v1.Bounds
import io.github.noamcohen48.tap.api.v1.MapSignKind

/**
 * One thing a screen shows after a step and did not show before it. [control] is the resource name of the
 * element, [text] what it says now and [before] what it said.
 */
internal data class Sign(
    val kind: MapSignKind,
    val control: String = "",
    val label: String = "",
    val text: String = "",
    val before: String = "",
    /** The element among those of its screen, also when it has no name. */
    val slot: String = control,
)

/** One element as far as states need it. */
internal class Fact(
    val name: String,
    /** What a person would call it: its text, a text in it or next to it, a field's hint. */
    val label: String,
    /** What it says itself, in one line; empty for a field, which says what somebody typed. */
    val text: String,
    /** [text] with every number as the same one. */
    val plain: String,
    /** Whether [text] is written on the screen; else it describes a picture. */
    val written: Boolean,
    val error: String,
    val control: Boolean,
    val enabled: Boolean,
    /** Null when it cannot be checked. */
    val checked: Boolean?,
    val selected: Boolean,
    /** Where it is in the tree, from the root down. */
    val path: String,
    /** The path of the scrolling element it is in, or of the window. */
    val area: String,
    /** The path of the text field it is in; empty when it is in none. */
    val field: String,
    val bounds: Bounds,
) {
    /** It says no more than a number or a time: "05:00", "3 h", "11:41 PM". */
    val number: Boolean get() = text.any(Char::isDigit) && text.count(Char::isLetter) <= UNIT_LETTERS

    private companion object {
        const val UNIT_LETTERS = 2
    }
}

/** Tells the toasts of one device's path that an action caused from those that only waited for their turn. */
internal class Toasts(
    private val packageName: String,
) {
    private class Last(
        val sequence: Long,
        val atMs: Long,
        val new: Boolean,
    )

    private val last = HashMap<String, Last>()

    /** The new texts of [screen]. Android shows one toast after the other, so one that follows its equal may be of an older action. */
    fun new(screen: StepScreen): Set<String> =
        screen.toasts.filter { it.toast.packageName == packageName }.mapNotNullTo(LinkedHashSet()) { event ->
            val text = ScreenLook.line(event.toast.text).ifEmpty { return@mapNotNullTo null }
            val before = last[text]
            // Two screens can hold the same toast.
            val new = if (before?.sequence == event.sequence) before.new else before == null || event.atEpochMs - before.atMs !in 0..QUEUED_MS
            last[text] = Last(event.sequence, event.atEpochMs, new)
            text.takeIf { new }
        }

    private companion object {
        /** A little more than a long toast shows. */
        const val QUEUED_MS = 4_500L
    }
}

/** One screen as far as its states need it: what [ScreenLook] leaves out, without list rows and typed values. */
internal class ScreenFacts(
    val facts: List<Fact>,
    /** The snackbars that show. */
    val messages: Set<String>,
    /** The toasts that came since the screen before it. */
    val toasts: Set<String>,
    /** The bounds of each scrolling element and window, by its path. */
    val areas: Map<String, List<Int>>,
    val fields: List<Field>,
    val keyboard: Boolean,
    /** What changes everything on the screen: its size, the language, the font. */
    val conditions: List<Any>,
) {
    /** Where text is typed. */
    class Field(
        /** Where it is in the tree. */
        val path: String,
        /** Its resource name, else its place in the tree. */
        val slot: String,
        /** What a person would call it; empty when nothing says. */
        val label: String,
        /** What is in it. Never told: a text of the screen that says the same is left out. */
        val value: String,
        /** For a password, the paths of the texts in it that draw the value, also while they are empty. */
        val secret: Set<String>,
        val focused: Boolean,
        val bounds: Bounds,
    ) {
        val filled: Boolean get() = value.isNotEmpty()
    }

    /** The field at [target], or the one that has the focus. */
    fun field(target: Bounds?): Field? = fields.firstOrNull { it.bounds == target } ?: fields.firstOrNull { it.focused }

    /**
     * What this screen shows that [before], the same screen a step earlier, did not. [scrolled] says that the
     * step moved the content: then other parts of it show, which is no state.
     */
    fun signsSince(
        before: ScreenFacts,
        scrolled: Boolean,
    ): List<Sign> {
        val signs = messagesSince(before).toMutableList()
        // In another language, size or font everything differs.
        if (conditions != before.conditions) return signs
        val were = before.facts.associateUniqueBy(::key)
        val are = facts.associateUniqueBy(::key)
        for ((key, now) in are) {
            val was = were[key]?.error.orEmpty()
            if (now.error.isNotEmpty() && now.error != was) signs += now.sign(MapSignKind.MAP_SIGN_KIND_ERROR, now.error, was)
        }
        if (!scrolled) signs += textsSince(before)
        val numbered = numbered()
        val controls = are.mapNotNull { (key, now) -> were[key]?.takeIf { it.control && now.control && ScreenLook.plain(now.label) !in numbered }?.let { it to now } }
        for ((was, now) in controls) {
            when {
                now.enabled && !was.enabled -> signs += now.sign(MapSignKind.MAP_SIGN_KIND_ENABLED)
                !now.enabled && was.enabled -> signs += now.sign(MapSignKind.MAP_SIGN_KIND_DISABLED)
            }
            if (now.selected && !was.selected) signs += now.sign(MapSignKind.MAP_SIGN_KIND_SELECTED)
        }
        signs += controls.filter { (was, now) -> now.checked == true && was.checked == false }.map { it.second.sign(MapSignKind.MAP_SIGN_KIND_CHECKED) }
        // One choice of several takes the place of another.
        if (signs.none { it.kind == MapSignKind.MAP_SIGN_KIND_CHECKED }) {
            signs += controls.filter { (was, now) -> now.checked == false && was.checked == true }.map { it.second.sign(MapSignKind.MAP_SIGN_KIND_UNCHECKED) }
        }
        return hidden(signs, before).distinct()
    }

    /** The messages that did not show on [before] already: also for a screen that another one led to. */
    fun messagesSince(before: ScreenFacts?): List<Sign> =
        hidden((toasts + (messages - before?.messages.orEmpty()) - values(before)).map { Sign(MapSignKind.MAP_SIGN_KIND_MESSAGE, text = it) }, before).distinct()

    /** What the fields hold here and on [other]. */
    private fun values(other: ScreenFacts?): Set<String> = (fields + other?.fields.orEmpty()).mapNotNullTo(HashSet()) { it.value.ifEmpty { null } }

    /** [signs] without the values that a sentence repeats: "No results for abc" says "No results for …". */
    private fun hidden(
        signs: List<Sign>,
        other: ScreenFacts?,
    ): List<Sign> {
        val values = values(other).sortedByDescending { it.length }.ifEmpty { return signs }
        val value = Regex("(?<![\\p{L}\\p{N}])(${values.joinToString("|", transform = Regex::escape)})(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
        return signs.map { it.copy(label = it.label.replace(value, "…"), text = it.text.replace(value, "…"), before = it.before.replace(value, "…")) }
    }

    /** The labels of controls that many share but for a number, as the days of a calendar do: which one is chosen is data. */
    private fun numbered(): Set<String> =
        facts.filter { it.control && it.label.any(Char::isDigit) }.groupingBy { ScreenLook.plain(it.label) }.eachCount().filterValues { it >= MANY_ALIKE }.keys

    /** Whether [fact] stands where [other] shows what somebody typed. An error of the field is under that line. */
    private fun placeholder(
        fact: Fact,
        other: ScreenFacts,
    ): Boolean {
        if (fact.field.isEmpty() || !fact.written || fields.any { it.path == fact.field && it.filled }) return false
        val then = other.fields.firstOrNull { it.path == fact.field && it.filled } ?: return false
        return (fact.bounds.top + fact.bounds.bottom) / 2 in then.bounds.top until then.bounds.bottom
    }

    private fun textsSince(before: ScreenFacts): List<Sign> {
        // Material shows a field's error as a text of its own as well.
        val told = (facts + before.facts).mapNotNullTo(HashSet()) { it.error.ifEmpty { null } } + values(before)
        // With "show password" the drawn text can be of another moment than the field: then it equals no value.
        val secret = (fields + before.fields).flatMapTo(HashSet()) { it.secret }
        val movement = movement(before)
        val gone = before.facts.minus(facts).toMutableList()
        val signs = mutableListOf<Sign>()
        val appeared = facts.minus(before.facts)
        val kept = facts.count { it.plain.isNotEmpty() } - appeared.size
        if (kept < SAME_CONTENT * minOf(facts.count { it.plain.isNotEmpty() }, before.facts.count { it.plain.isNotEmpty() })) return emptyList()
        for (fact in appeared) {
            val was = gone.firstOrNull { it.name == fact.name && (it.path == fact.path || (fact.name in single && fact.name in before.single)) }
            if (was != null) gone -= was
            if (fact.text in told || fact.path in secret || fact.number || placeholder(fact, before)) continue
            if (was != null || movement[fact.area] != Movement.OTHER_PART || between(fact, before)) {
                signs += fact.sign(MapSignKind.MAP_SIGN_KIND_SHOWS, fact.text, was?.text.orEmpty())
            }
        }
        return signs +
            gone
                .filter { it.text !in told && it.path !in secret && !it.number && !before.placeholder(it, this) && ((movement[it.area] ?: Movement.NONE) == Movement.NONE || before.between(it, this)) }
                .map { it.sign(MapSignKind.MAP_SIGN_KIND_HIDES, it.text) }
    }

    private fun Fact.sign(
        kind: MapSignKind,
        text: String = "",
        before: String = "",
    ) = Sign(kind, name, label, text, before, name.ifEmpty { path })

    private val single by lazy { facts.filter { it.name.isNotEmpty() && it.plain.isNotEmpty() }.groupBy { it.name }.filterValues { it.size == 1 }.keys }

    /** The facts with a text that [other] has not, each as often as it is missing. */
    private fun List<Fact>.minus(other: List<Fact>): List<Fact> {
        val rest = other.groupingBy { it.name to it.plain }.eachCount().toMutableMap()
        return filter { fact ->
            if (fact.plain.isEmpty()) return@filter false
            val key = fact.name to fact.plain
            val count = rest[key] ?: 0
            if (count > 0) rest[key] = count - 1
            count == 0
        }
    }

    /** The areas that show another part of their content than on [other], and those whose content was pushed. */
    private fun movement(other: ScreenFacts): Map<String, Movement> {
        val there = other.facts.associateUniqueBy(::text)
        return areas.keys.associateWith { area ->
            val steps =
                facts.filter { it.area == area }.mapNotNull { now ->
                    val was = there[text(now)]?.takeIf { it.area == area } ?: return@mapNotNull null
                    val sameSize = was.bounds.right - was.bounds.left == now.bounds.right - now.bounds.left && was.bounds.bottom - was.bounds.top == now.bounds.bottom - now.bounds.top
                    if (sameSize) now.bounds.top - was.bounds.top else 0
                }
            when {
                keyboard != other.keyboard || areas[area] != other.areas[area] -> Movement.OTHER_PART
                steps.isEmpty() || steps.all { it == 0 } -> Movement.NONE
                steps.none { it == 0 } && steps.distinct().size == 1 -> Movement.OTHER_PART
                else -> Movement.PUSHED
            }
        }
    }

    private enum class Movement { NONE, PUSHED, OTHER_PART }

    /** Whether there is something of both screens on both sides of [fact] in its area: then it did not just scroll away. */
    private fun between(
        fact: Fact,
        other: ScreenFacts,
    ): Boolean {
        val here = facts.filter { it.area == fact.area }
        val there = other.facts.filter { it.area == fact.area }.mapTo(HashSet(), ::text)
        val at = here.indexOf(fact)
        return here.subList(0, at).any { text(it) in there } && here.subList(at + 1, here.size).any { text(it) in there }
    }

    companion object {
        /** With less than this of its texts left, a screen shows other content: a page turned, a form was sent. */
        private const val SAME_CONTENT = 0.3

        /** Every weekday is in a month at least this often. */
        private const val MANY_ALIKE = 4

        private fun text(fact: Fact) = fact.name to fact.plain

        /** What a control is known by on both screens. */
        private fun key(fact: Fact): Any = if (fact.name.isEmpty()) fact.label else fact.name to if (fact.control && fact.text.isEmpty()) fact.label else ""

        private fun <K> List<Fact>.associateUniqueBy(key: (Fact) -> K): Map<K, Fact> = groupBy(key).filterValues { it.size == 1 }.mapValues { it.value.single() }
    }
}
