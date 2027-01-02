package io.github.noamcohen48.tap.companion

import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * What Ask Tap did and what failed, for the person to read and send. It stays on the phone. Callers leave
 * out what was said, what a screen showed and who is signed in; [scrub] catches what an error repeats.
 */
internal object TapLog {
    private const val LIMIT = 200_000
    private const val FRAMES = 4
    private val time = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS")
    private val secrets = listOf(
        Regex("eyJ[\\w-]+(\\.[\\w-]+)*"),
        Regex("(?i)(?<=bearer )\\S+"),
        Regex("\\bsk-[\\w-]+"),
        Regex("(?<=API key provided: )\\S+"),
        Regex("(?i)(?<=(access|refresh|id)_token\"?[:=] ?\"?)[^\"&\\s]+"),
        Regex("[\\w.+-]+@[\\w-]+\\.[\\w.]+"),
    )
    private var file: File? = null

    @Synchronized
    fun open(target: File) { file = target }

    /** [area] is one word, such as `chatgpt` or `phone`. */
    fun add(area: String, text: String) = write("${LocalDateTime.now().format(time)} $area: ${scrub(text)}")

    fun fail(area: String, what: String, failure: Throwable) = add(area, "$what FAILED\n${describe(failure)}")

    @Synchronized
    fun text(): String = try {
        file?.takeIf { it.exists() }?.readText().orEmpty()
    } catch (_: IOException) {
        ""
    }

    @Synchronized
    fun clear() { file?.delete() }

    @Synchronized
    private fun write(entry: String) {
        val target = file ?: return
        try {
            // Lines after the first are indented, so an entry can be told from the next.
            target.appendText(entry.trimEnd().replace("\n", "\n    ") + "\n")
            if (target.length() > LIMIT) {
                target.writeText(target.readText().takeLast(LIMIT / 2).substringAfter('\n'))
            }
        } catch (_: IOException) {
            // A full disk must not end the request that is being logged.
        }
    }

    private fun describe(failure: Throwable): String = generateSequence(failure) { it.cause }.take(6).joinToString("\n") { cause ->
        val frames = cause.stackTrace.filter { "companion" in it.className }.ifEmpty { cause.stackTrace.toList() }.take(FRAMES)
        "${cause.javaClass.name}: ${cause.message.orEmpty().take(600)}" + frames.joinToString("") { "\n  at $it" }
    }

    private fun scrub(text: String) = secrets.fold(text) { kept, secret -> secret.replace(kept, "…") }
}
