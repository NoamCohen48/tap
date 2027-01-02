package io.github.noamcohen48.tap.companion.voice

/** What ends the conversation or the current work without asking the model, as recognizers write it. */
internal object Phrases {
    private const val THANKS = "((ok|okay|thanks|thank you|great|that s all|that s it) )*"
    private const val NAME = "(hey )?(tap|tab|top|tapp|taps|app)"
    // Recognizers often write "by" or "buy", and on its own neither asks for anything.
    private val goodbye = Regex("$THANKS(good ?bye|bye bye|bye by|bye buy|bye|by|buy)( $NAME)?( now| then)?")
    private const val SHORT = 10
    private val stop = Regex("($NAME )?((wait|no) )?(stop|cancel|never ?mind)( (it|that|this|now))?( $NAME)?")

    private val byeSomeone = Regex("bye \\p{L}+")

    /** [said] in Latin letters. Also true for what only sounds like it: "bite up", "pie tab", "by top". */
    fun isGoodbye(said: String): Boolean {
        val words = plain(said)
        return goodbye.matches(words) || byeSomeone.matches(words) ||
            words.length <= SHORT && words.count { it == ' ' } <= 2 && sound(words) == "ptp"
    }

    /** Consonants only, with the pairs that recognizers mix up made one. */
    private fun sound(words: String) = words.filter { it in 'a'..'z' && it !in "aeiouyhw" }
        .map { when (it) { 'b' -> 'p'; 'd' -> 't'; else -> it } }.joinToString("")
        .replace(Regex("(.)\\1+"), "$1")

    fun isStop(said: String) = stop.matches(plain(said))

    private fun plain(said: String) = said.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
}
