package io.github.noamcohen48.tap.daemon.appmap

/** What opened a screen: the control, on the screen it was on. */
internal data class Opener(
    val fromCard: Int,
    val operation: String,
    val control: String,
)

/** One look on one card. What a person merges, separates and names is made of these. */
internal data class Place(
    val card: Int,
    val look: String,
)

/** One screen as the rule sees it: the looks that were joined, the founder first. */
internal class Card(
    val index: Int,
    val smallWindow: Boolean,
    private val founder: ScreenLook,
) {
    class LookSeen(
        val hash: String,
    ) {
        var visits = 0
        var evidenceId = ""
        var hasPicture = false
        val titles = LinkedHashMap<String, Int>()
    }

    val looks = LinkedHashMap<String, LookSeen>()
    val elements: Set<String> get() = founder.elements

    /** The frame of the first screen of each look, per language. */
    private val frames = LinkedHashMap<Pair<String, String>, Set<String>>()

    /** The founder's words, and the words of the first join in each other language. */
    private val wordings = mutableListOf<Set<String>>()
    private val languages = LinkedHashSet<String>()
    private val openers = HashSet<Opener>()

    fun add(
        look: ScreenLook,
        opener: Opener?,
        language: String,
        screen: StepScreen,
    ) {
        if (languages.add(language)) wordings += look.words
        opener?.let(openers::add)
        frames.putIfAbsent(language to look.hash, look.frame)
        val seen = looks.getOrPut(look.hash) { LookSeen(look.hash) }
        look.title?.let { seen.titles.merge(it, 1, Int::plus) }
        seen.visits++
        if (seen.evidenceId.isEmpty() || (screen.hasPicture && !seen.hasPicture)) {
            seen.evidenceId = screen.evidenceId
            seen.hasPicture = screen.hasPicture
        }
    }

    fun sameWording(words: Set<String>): Boolean =
        wordings.any { it.isEmpty() || words.isEmpty() || it.intersect(words).size >= SHARED_WORDS * minOf(it.size, words.size) }

    /**
     * How much of its frame [look] shares with this screen, 0 to 1. Two screens without any frame are a
     * bare list each: names of elements tell that it is the same one, and without names its rows must.
     */
    fun sharedFrame(look: ScreenLook): Double =
        frames.values.maxOf { frame ->
            when {
                frame.isNotEmpty() || look.frame.isNotEmpty() -> shared(frame, look.frame)
                look.hash in looks && (namesItsParts(look) || sameWording(look.words)) -> 1.0
                else -> 0.0
            }
        }

    private fun namesItsParts(look: ScreenLook) = look.elements.any { !it.startsWith("android:") }

    /** In another language no word is shared; then only the control that opened both can tell. */
    fun sameControlInAnotherLanguage(
        opener: Opener?,
        language: String,
    ): Boolean = opener != null && opener in openers && language !in languages

    private companion object {
        const val SHARED_WORDS = 0.5
    }
}

/**
 * Joins looks into screens, in the order they are seen. A wrong split is one extra card, a wrong
 * join hides a screen, so whatever is not certain stays apart:
 *
 * - two whole screens join when both name at least [MIN_ELEMENTS] elements and share
 *   [SHARED_ELEMENTS] of them, or have the same look;
 * - a whole screen that names almost nothing (Compose without test tags, Flutter) joins by its frame,
 *   the texts that are not list items: much of it with the same look, nearly all of it with another;
 * - a small window joins only with the same look and mostly the same words;
 * - between languages, where no word is shared, the same control must have opened both;
 * - what no screen joins, and differs only a little from the screen a step before it, is still that one.
 *
 * The numbers were chosen on recorded runs of five apps and tried on two more (`AppMapCorpusTest`).
 */
internal class ScreenCards {
    val cards = ArrayList<Card>()

    fun place(
        look: ScreenLook,
        opener: Opener?,
        language: String,
        screen: StepScreen,
        previous: Previous? = null,
    ): Card {
        val card =
            find(look, opener, language)
                ?: previous?.takeIf { stays(it.look, look) }?.card
                ?: Card(cards.size, look.smallWindow, look).also(cards::add)
        card.add(look, opener, language, screen)
        return card
    }

    /** The card [look] belongs to, without adding it. */
    fun find(
        look: ScreenLook,
        opener: Opener?,
        language: String,
    ): Card? {
        val alike = cards.filter { it.smallWindow == look.smallWindow }
        val same = alike.filter { look.hash in it.looks }
        if (look.smallWindow || look.elements.size < FEW_ELEMENTS) {
            val card = if (look.smallWindow) same.firstOrNull { it.sameWording(look.words) } else sameFrame(look, alike)
            return card ?: same.firstOrNull { it.sameControlInAnotherLanguage(opener, language) }
        }
        same.firstOrNull()?.let { return it }
        if (look.elements.size < MIN_ELEMENTS) return null
        return alike
            .filter { it.elements.size >= MIN_ELEMENTS }
            .maxByOrNull { shared(it.elements, look.elements) }
            ?.takeIf { shared(it.elements, look.elements) >= SHARED_ELEMENTS }
    }

    /** The screen a step was made on. */
    class Previous(
        val card: Card,
        val look: ScreenLook,
    )

    private fun sameFrame(
        look: ScreenLook,
        alike: List<Card>,
    ): Card? =
        alike
            .filter { it.elements == look.elements }
            .map { it to it.sharedFrame(look) }
            .filter { (card, shared) -> shared >= if (look.hash in card.looks) SAME_LOOK_FRAME else OTHER_LOOK_FRAME }
            .maxByOrNull { it.second }
            ?.first

    companion object {
        const val FEW_ELEMENTS = 4
        const val STAYS = 0.9
        const val MIN_ELEMENTS = 8
        const val SHARED_ELEMENTS = 0.8
        const val SAME_LOOK_FRAME = 0.4
        const val OTHER_LOOK_FRAME = 0.75

        /**
         * Whether [now], which no card has, is the screen of the step before it with a little more or less on
         * it: an error in a dialog, "No results" in place of a list.
         */
        fun stays(
            before: ScreenLook,
            now: ScreenLook,
        ): Boolean {
            if (before.smallWindow != now.smallWindow) return false
            val was = before.elements + before.frame
            val parts = now.elements + now.frame
            val least = minOf(was.size, parts.size)
            val common = was.count { it in parts }
            return least >= FEW_ELEMENTS && common >= STAYS * least && was.size + parts.size - 2 * common <= maxOf(FEW_ELEMENTS, least / 4)
        }
    }
}

/** The part of all members that both sets have. */
internal fun shared(
    a: Set<String>,
    b: Set<String>,
): Double {
    val common = a.count { it in b }
    return common.toDouble() / (a.size + b.size - common)
}
