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
 * - a small window, and a screen that names almost nothing (Compose without test tags, Flutter),
 *   joins only with the same look and mostly the same words. Between languages, where no word is
 *   shared, the same control must have opened both.
 *
 * The numbers were chosen on recorded runs of four apps (`AppMapCorpusTest`), not proven in general.
 */
internal class ScreenCards {
    val cards = ArrayList<Card>()

    fun place(
        look: ScreenLook,
        opener: Opener?,
        language: String,
        screen: StepScreen,
    ): Card {
        val card = find(look, opener, language) ?: Card(cards.size, look.smallWindow, look).also(cards::add)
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
            return same.firstOrNull { it.sameWording(look.words) } ?: same.firstOrNull { it.sameControlInAnotherLanguage(opener, language) }
        }
        same.firstOrNull()?.let { return it }
        if (look.elements.size < MIN_ELEMENTS) return null
        return alike
            .filter { it.elements.size >= MIN_ELEMENTS }
            .maxByOrNull { shared(it.elements, look.elements) }
            ?.takeIf { shared(it.elements, look.elements) >= SHARED_ELEMENTS }
    }

    private fun shared(
        a: Set<String>,
        b: Set<String>,
    ): Double {
        val common = a.count { it in b }
        return common.toDouble() / (a.size + b.size - common)
    }

    companion object {
        const val FEW_ELEMENTS = 4
        const val MIN_ELEMENTS = 8
        const val SHARED_ELEMENTS = 0.8
    }
}
