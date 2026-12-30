package io.github.noamcohen48.tap.host

import kotlinx.coroutines.CompletableDeferred
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/** Reads both streams of a command [AdbShell.start] started, on threads of its own: a blocking read cannot be cancelled. */
internal class ShellOutput(
    private val process: Process,
    private val marker: String,
    private val limit: Int,
) {
    enum class End { CLOSED, OVERFLOW }

    /** Completed when both streams closed, or at once when they carried more than [limit] bytes. */
    val end = CompletableDeferred<End>()

    /** The command's process group; null when stderr closed without naming it. */
    val group = CompletableDeferred<Int?>()

    private val stdout = ByteArrayOutputStream()
    private val stderr = ByteArrayOutputStream()
    private val budget = AtomicLong(limit.toLong() + 2L * MARKER_BYTES)
    private val open = AtomicInteger(2)

    init {
        runCatching { process.outputStream.close() }
        read(process.inputStream, stdout) {}
        read(process.errorStream, stderr) { if (!group.isCompleted) leader()?.let { group.complete(it.first) } }
    }

    private fun read(
        source: InputStream,
        target: ByteArrayOutputStream,
        received: () -> Unit,
    ) {
        thread(isDaemon = true, name = "adb-shell-output") {
            val buffer = ByteArray(64 * 1024)
            try {
                while (true) {
                    val count = source.read(buffer)
                    if (count < 0) break
                    if (budget.addAndGet(-count.toLong()) < 0) {
                        end.complete(End.OVERFLOW)
                        break
                    }
                    target.write(buffer, 0, count)
                    received()
                }
            } catch (_: IOException) {
                // Closed under the read: by close(), or by adb as it ended.
            }
            if (target === stderr) group.complete(null)
            if (open.decrementAndGet() == 0) end.complete(End.CLOSED)
        }
    }

    // ISO-8859-1 maps bytes to characters one to one, so an index in the text is one in the bytes.
    private fun errors(): String = stderr.toByteArray().toString(Charsets.ISO_8859_1)

    /** The process group and where the command's own stderr starts. */
    private fun leader(): Pair<Int, Int>? {
        val text = errors()
        val start = text.indexOf(marker)
        val line = if (start < 0) -1 else text.indexOf('\n', start)
        if (line < 0) return null
        return text.substring(start + marker.length, line).toIntOrNull()?.let { it to line + 1 }
    }

    /** What the command did, once [end] is [End.CLOSED]; null when its exit code never arrived. */
    fun result(): ShellResult? {
        val (_, start) = leader() ?: return null
        val text = errors()
        val exit = text.lastIndexOf("${marker}exit:")
        if (exit < start) return null
        val digits = text.substring(exit + marker.length + "exit:".length).takeWhile(Char::isDigit)
        val code = digits.toIntOrNull() ?: return null
        // A process the command left behind may still write between the exit code and the end.
        val own = text.substring(start, exit) + text.substring(exit + marker.length + "exit:".length + digits.length)
        return ShellResult(code, stdout.toByteArray(), own.toByteArray(Charsets.ISO_8859_1))
    }

    /** What adb itself said when the command never started: nothing of the command is in it. */
    fun adbError(): String? = if (marker in errors()) null else errors().trim().take(200).ifEmpty { null }

    /** Ends the adb client and with it the reads; safe to call again. */
    fun close() {
        process.destroyForcibly()
        runCatching { process.waitFor(1, TimeUnit.SECONDS) }
        closeProcessStreams(process)
    }

    private companion object {
        /** Room for one marker line, so that the limit is the command's own. */
        const val MARKER_BYTES = 64
    }
}
