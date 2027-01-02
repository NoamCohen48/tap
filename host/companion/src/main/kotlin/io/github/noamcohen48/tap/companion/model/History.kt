package io.github.noamcohen48.tap.companion.model

private const val SCREENS = 3
private const val MAX_ITEMS = 160

/** A tool result longer than this is a screen. */
internal const val LONG_RESULT = 600
internal const val OLD_RESULT = "{\"note\":\"Left out because it is old. Call the tool again if you need it.\"}"

/** Keeps a long conversation quick: only the last screens in full, and only the last requests. */
internal fun <T> MutableList<T>.shorten(isRequest: (T) -> Boolean, isLong: (T) -> Boolean, emptied: (T) -> T) {
    if (size > MAX_ITEMS) {
        // From a request on, so no result is left without its call.
        val start = (size - MAX_ITEMS until size).firstOrNull { isRequest(this[it]) }
        if (start != null) subList(0, start).clear()
    }
    indices.filter { isLong(this[it]) }.dropLast(SCREENS).forEach { this[it] = emptied(this[it]) }
}
