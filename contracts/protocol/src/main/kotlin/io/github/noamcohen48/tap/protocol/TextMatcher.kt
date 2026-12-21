package io.github.noamcohen48.tap.protocol

import io.github.noamcohen48.tap.api.v1.Match
import io.github.noamcohen48.tap.api.v1.MatchMode
import java.util.regex.Pattern
import com.google.re2j.Pattern as Re2Pattern

/**
 * One string comparison under a [MatchMode], shared by the driver's traversal plan, its toast and
 * notification matchers and the host's dump matcher. `MATCH_UNSPECIFIED` is exact; `MATCH_REGEX`
 * is RE2 and must match the whole value. An absent property never matches. With [ignoreCase]
 * a literal compares through [literalPattern], the same pattern the native plan gives
 * `BySelector`, so both plans fold case identically on a device.
 */
class TextMatcher(
    private val mode: MatchMode,
    private val value: String,
    private val ignoreCase: Boolean = false,
) {
    constructor(match: Match) : this(match.mode, match.value, match.ignoreCase)

    private val regex: Re2Pattern? = if (mode == MatchMode.MATCH_REGEX) CommandValidation.compileRegex(value, ignoreCase) else null
    private val folded: Pattern? =
        if (ignoreCase && mode != MatchMode.MATCH_REGEX && mode != MatchMode.UNRECOGNIZED) literalPattern(mode, value, true) else null

    fun matches(actual: String?): Boolean {
        val text = actual ?: return false
        if (folded != null) return folded.matcher(text).matches()
        return when (mode) {
            MatchMode.MATCH_EXACT, MatchMode.MATCH_UNSPECIFIED -> text == value
            MatchMode.MATCH_CONTAINS -> text.contains(value)
            MatchMode.MATCH_STARTS_WITH -> text.startsWith(value)
            MatchMode.MATCH_ENDS_WITH -> text.endsWith(value)
            MatchMode.MATCH_REGEX -> requireNotNull(regex).matcher(text).matches()
            MatchMode.UNRECOGNIZED -> false
        }
    }
}

/**
 * [value] under a mode other than `REGEX` as a full-match `java.util.regex` pattern, the form
 * `BySelector` takes where it has no string overload. The value is quoted, never a pattern itself.
 */
fun literalPattern(
    mode: MatchMode,
    value: String,
    ignoreCase: Boolean = false,
): Pattern {
    val quoted = Pattern.quote(value)
    val flags = if (ignoreCase) Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE else 0
    return when (mode) {
        MatchMode.MATCH_EXACT, MatchMode.MATCH_UNSPECIFIED -> Pattern.compile(quoted, flags)
        MatchMode.MATCH_CONTAINS -> Pattern.compile(".*$quoted.*", flags or Pattern.DOTALL)
        MatchMode.MATCH_STARTS_WITH -> Pattern.compile("$quoted.*", flags or Pattern.DOTALL)
        MatchMode.MATCH_ENDS_WITH -> Pattern.compile(".*$quoted", flags or Pattern.DOTALL)
        MatchMode.MATCH_REGEX, MatchMode.UNRECOGNIZED -> error("$mode is not a literal match")
    }
}
