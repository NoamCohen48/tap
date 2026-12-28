package io.github.noamcohen48.tap.host

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/** How a shell command ended, and what it wrote. */
class ShellResult(
    val exitCode: Int,
    val stdout: ByteArray,
    val stderr: ByteArray,
)

/** What [DeviceShell] needs of the session it runs in; a test can stand in for one. */
interface ShellHost {
    val adb: Adb
    val serial: String

    /** [DeviceSession.guardAdb]. */
    suspend fun <T> guard(block: suspend () -> T): T

    /** [DeviceSession.noteReapUncertain]. */
    fun noteReapUncertain(error: AdbReapUncertainException)
}

/** Runs a caller's own shell commands on one attached device. See `.docs/shell-commands.md`. */
class DeviceShell(
    private val session: ShellHost,
) {
    /** [run] of one program: each of [arguments] is quoted, so the device's shell changes none. */
    suspend fun run(
        arguments: List<String>,
        timeoutMs: Long,
    ): ShellResult {
        require(arguments.isNotEmpty() && arguments.first().isNotEmpty()) { "Name the program to run" }
        return run(arguments.joinToString(" ", transform = ::shellQuote), timeoutMs)
    }

    /**
     * Sends [script] once and waits for its exit code. Whatever else ends the call (a timeout, too
     * much output, a cancellation, the session's close, a lost device) kills the command and what it
     * started, as far as the device can still be reached.
     */
    suspend fun run(
        script: String,
        timeoutMs: Long,
        outputLimit: Int = SHELL_OUTPUT_LIMIT,
    ): ShellResult {
        require(script.isNotBlank()) { "The shell command is empty" }
        require('\u0000' !in script) { "The shell command has a NUL character" }
        require(script.toByteArray().size <= SHELL_COMMAND_LIMIT) {
            "The shell command is longer than $SHELL_COMMAND_LIMIT bytes; push it as a file and run that"
        }
        require(timeoutMs in 1..SHELL_MAX_TIMEOUT_MS) { "The shell timeout must be 1 to $SHELL_MAX_TIMEOUT_MS ms, not $timeoutMs" }
        return session.guard { execute(script, timeoutMs, outputLimit) }
    }

    private suspend fun execute(
        script: String,
        timeoutMs: Long,
        outputLimit: Int,
    ): ShellResult {
        val serial = session.serial
        val marker = "TAP-SHELL-${UUID.randomUUID()}:"
        val caller = currentCoroutineContext()
        val effect = caller[DeviceEffect]
        var started: ShellOutput? = null
        var ended = false
        try {
            // Assigned inside: withContext throws, without its result, when the caller was cancelled meanwhile.
            withContext(NonCancellable + Dispatchers.IO) {
                caller.ensureActive()
                val process = session.adb.shell.start(serial, script, marker)
                effect?.sent()
                started = ShellOutput(process, marker, outputLimit)
            }
            val output = checkNotNull(started)
            val end = withTimeoutOrNull(timeoutMs) { output.end.await() }
            if (end == ShellOutput.End.CLOSED) {
                output.result()?.let {
                    ended = true
                    effect?.answered()
                    return it
                }
            }
            val stopped = stop(output)
            ended = true
            throw when (end) {
                null -> AdbTimeoutException(serial, listOf("shell"), "The shell command did not end within $timeoutMs ms. $stopped")
                ShellOutput.End.OVERFLOW -> ShellOutputLimitException(serial, "The shell command wrote more than $outputLimit bytes; write to a file and pull it. $stopped")
                ShellOutput.End.CLOSED -> ShellIndeterminateException(serial, output.adbError(), stopped)
            }
        } finally {
            started?.let {
                if (!ended) stop(it)
                it.close()
            }
        }
    }

    /** Kills the command, and says whether that is certain. */
    private suspend fun stop(output: ShellOutput): String =
        withContext(NonCancellable + Dispatchers.IO) {
            // A command stopped as it starts has not said its group yet; without it nothing could be killed.
            val group = withTimeoutOrNull(GROUP_WAIT_MS) { output.group.await() }
            output.close()
            val killed =
                try {
                    group != null && session.adb.shell.killGroup(session.serial, group)
                } catch (error: AdbReapUncertainException) {
                    session.noteReapUncertain(error)
                    false
                } catch (_: TapHostException) {
                    false
                }
            if (killed) "Tap killed it; what it changed before is unknown" else "Tap could not make sure that it stopped: it may still be running"
        }

    private companion object {
        const val GROUP_WAIT_MS = 2_000L
    }
}

/** The most a command may write, stdout and stderr together. */
const val SHELL_OUTPUT_LIMIT = 16 * 1024 * 1024

/** The longest command. Quoted twice it must still fit the 128 KiB Linux allows one argument. */
const val SHELL_COMMAND_LIMIT = 16 * 1024

const val SHELL_DEFAULT_TIMEOUT_MS = 30_000L
const val SHELL_MAX_TIMEOUT_MS = 600_000L

/** The command was killed because it wrote more than Tap keeps. */
class ShellOutputLimitException(
    val serial: String,
    message: String,
) : TapHostException(message)

/** The command was sent and its exit code never came back: the device went away, or adb ended. */
class ShellIndeterminateException(
    val serial: String,
    adbError: String?,
    stopped: String,
) : TapHostException(
        "The connection to $serial was lost before the shell command's exit code arrived" +
            "${adbError?.let { " (adb: $it)" }.orEmpty()}. It was sent once and may have run. $stopped",
    )
