package io.github.noamcohen48.tap.daemon.core

import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

/** A redaction pattern the caller gave that cannot be used: why. */
class InvalidRedactionException(
    message: String,
) : IllegalArgumentException(message)

/**
 * Replaces secrets in log text with [REDACTED], on the way out of the daemon: the buffer keeps
 * the device's lines as they were, so a pattern added later covers lines captured earlier.
 *
 * Three sources: the exact text of every `sensitive` value typed in the attachment ([literal]),
 * the caller's patterns ([add]), and the built-in shapes of common secrets ([BUILT_IN]). Each is
 * looked for in the text as it came, never in what another has already replaced, which could hide
 * the name that marks a secret. A pattern with a capturing group has only its first group
 * replaced, so the name of a header or parameter stays readable.
 */
internal class LogRedactor {
    private val lock = Any()
    private var literals = emptyList<String>()
    private var patterns = emptyList<Pattern>()

    /** Re-redact durable copies after registering a new rule. Never persist the rule's secret. */
    var changed: () -> Unit = {}

    /**
     * Redacts [value] wherever it appears; ignored when shorter than [MIN_LITERAL_CHARS]. Refused
     * when there is no room to remember it: the caller must not use a secret nothing would hide.
     */
    fun literal(value: String) {
        if (value.length < MIN_LITERAL_CHARS) return
        synchronized(lock) {
            if (value in literals) return
            if (literals.size >= MAX_LITERALS) {
                throw InvalidRedactionException(
                    "an attachment hides at most $MAX_LITERALS different sensitive texts, and this one would be readable in its logs; attach the device again",
                )
            }
            literals = literals + value
        }
        changed()
    }

    /** Adds caller patterns; all or none. */
    fun add(expressions: List<String>) {
        val compiled =
            expressions.map { expression ->
                if (expression.isEmpty() || expression.length > MAX_PATTERN_CHARS) {
                    throw InvalidRedactionException("a redaction pattern must be 1 to $MAX_PATTERN_CHARS characters")
                }
                try {
                    Pattern.compile(expression).also {
                        if (it
                                .matcher(
                                    "",
                                ).matches()
                        ) {
                            throw InvalidRedactionException("redaction pattern '$expression' matches the empty string")
                        }
                    }
                } catch (error: PatternSyntaxException) {
                    throw InvalidRedactionException("redaction pattern '$expression' is not a regular expression: ${error.description}")
                }
            }
        synchronized(lock) {
            val known = patterns.map { it.pattern() }.toSet()
            val added = compiled.filter { it.pattern() !in known }.distinctBy { it.pattern() }
            if (patterns.size + added.size > MAX_PATTERNS) {
                throw InvalidRedactionException("an attachment takes at most $MAX_PATTERNS redaction patterns")
            }
            patterns = patterns + added
        }
        changed()
    }

    /** What it knows now, on its own: without [changed], and so without the log it belongs to. */
    fun copy(): LogRedactor =
        LogRedactor().also { copy ->
            synchronized(lock) {
                copy.literals = literals
                copy.patterns = patterns
            }
        }

    /** [text] with every secret replaced. */
    fun redact(text: String): String = redact(text, listOf(this))

    /** Where [text] has a secret of this attachment. */
    private fun find(
        text: String,
        secrets: MutableList<IntRange>,
    ) {
        val (literals, patterns) = synchronized(lock) { literals to patterns }
        for (literal in literals) {
            var at = text.indexOf(literal)
            while (at >= 0) {
                secrets += at until at + literal.length
                at = text.indexOf(literal, at + 1)
            }
        }
        for (pattern in patterns) find(pattern, text, group = 1, secrets)
    }

    companion object {
        /**
         * [text] with every secret replaced that any of [redactors] knows. They look at it together: one
         * after the other, a secret that is part of another's would leave the rest of that one readable.
         */
        fun redact(
            text: String,
            redactors: List<LogRedactor>,
        ): String {
            if (text.isEmpty()) return text
            val secrets = mutableListOf<IntRange>()
            for (redactor in redactors) redactor.find(text, secrets)
            for ((pattern, group) in BUILT_IN) find(pattern, text, group, secrets)
            if (secrets.isEmpty()) return text
            secrets.sortBy { it.first }
            val result = StringBuilder(text.length)
            var copied = 0
            for (secret in secrets) {
                // One that starts inside the last only makes it longer.
                if (copied == 0 || secret.first > copied) result.append(text, copied, secret.first).append(REDACTED)
                copied = maxOf(copied, secret.last + 1)
            }
            return result.append(text, copied, text.length).toString()
        }

        private fun find(
            pattern: Pattern,
            text: String,
            group: Int,
            into: MutableList<IntRange>,
        ) {
            val matcher = pattern.matcher(text)
            while (matcher.find()) {
                val grouped = matcher.groupCount() >= group && matcher.start(group) >= 0
                val start = if (grouped) matcher.start(group) else matcher.start()
                val end = if (grouped) matcher.end(group) else matcher.end()
                if (end > start) into += start until end
            }
        }

        const val REDACTED = "<redacted>"
        const val MIN_LITERAL_CHARS = 4
        const val MAX_LITERALS = 4_096
        const val MAX_PATTERNS = 64
        const val MAX_PATTERN_CHARS = 512

        /** What the name of a secret ends in: `password`, and so `newPassword`, `user_password`. */
        private const val SECRET_NAMES = "password|passwd|pwd|passcode|secret|token|api[_-]?key|session[_-]?id"

        /** After a name, which may be quoted, also inside a JSON string (`\\"password\\":`). */
        private const val IS = """\b\\*["']?\s*[:=]\s*"""

        /** The secret shapes redacted in every attachment, each with the group that is the secret. */
        private val BUILT_IN: List<Pair<Pattern, Int>> =
            listOf(
                // `Authorization: Bearer abc`, `Cookie: a=b; c=d`: the rest of the line.
                """(?i)\b(?:proxy-)?(?:authorization|cookie|set-cookie|x-api-key|x-auth-token|x-csrf-token)$IS"?(.+)""" to 1,
                // `"password": "a b"`: all between the quotes, or to the end when the text was cut before the
                // second one. In a JSON string that holds JSON the quotes are `\"`, and one in the value `\\\"`.
                """(?is)(?:$SECRET_NAMES)$IS(\\*["'])(.*?)(?:(?<!\\)\1|\z)""" to 2,
                // `password=abc`, `&api_key=abc`: the value, up to a separator.
                """(?i)(?:$SECRET_NAMES)$IS(?!\\*["'])([^\s"&,;}]+)""" to 1,
                """(?i)\bbearer\s+([A-Za-z0-9._~+/=-]{8,})""" to 1,
                // A JSON web token: three base64url parts, the first two starting as `{"`.
                """\beyJ[A-Za-z0-9_-]{5,}\.eyJ[A-Za-z0-9_-]{5,}\.[A-Za-z0-9_-]*""" to 0,
            ).map { (expression, group) -> Pattern.compile(expression) to group }
    }
}
