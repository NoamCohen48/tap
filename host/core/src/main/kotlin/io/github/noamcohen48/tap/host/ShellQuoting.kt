package io.github.noamcohen48.tap.host

/**
 * Quotes one argument for the device shell that `adb shell` hands its joined command line to
 * (POSIX `sh`, like Python's `shlex.quote`): tokens made only of safe characters pass through
 * unchanged, anything else is single-quoted with embedded `'` spelled `'\''`.
 */
fun shellQuote(token: String): String = if (SHELL_SAFE.matches(token)) token else "'" + token.replace("'", "'\\''") + "'"

private val SHELL_SAFE = Regex("[A-Za-z0-9_@%+=:,./-]+")
