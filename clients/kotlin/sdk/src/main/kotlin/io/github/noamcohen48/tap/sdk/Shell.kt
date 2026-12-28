package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.ShellArguments
import io.github.noamcohen48.tap.api.v1.ShellRequest
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** How a shell command ended, and what it wrote ([Device.shell]). */
class ShellResult internal constructor(
    /** The command's own exit code; 128 + the signal's number when a signal ended it. */
    val exitCode: Int,
    /** Exactly what it wrote, for binary output such as `screencap -p`. */
    val stdoutBytes: ByteArray,
    val stderrBytes: ByteArray,
) {
    /** Whether [exitCode] is 0. */
    val ok: Boolean get() = exitCode == 0

    /** The output as text, line breaks included; bytes that are not UTF-8 become `\uFFFD`. */
    val stdout: String get() = stdoutBytes.decodeToString()

    /** The error output as text, as [stdout]. */
    val stderr: String get() = stderrBytes.decodeToString()

    override fun toString(): String = "ShellResult(exitCode=$exitCode, stdout=$stdout, stderr=$stderr)"
}

internal val SHELL_TIMEOUT = 30.seconds

internal suspend fun Device.runShell(
    timeout: Duration,
    command: ShellRequest.Builder.() -> Unit,
): ShellResult {
    val operation = "Device.shell"
    ensureTapBound(operation)
    val request =
        ShellRequest
            .newBuilder()
            .setClientConnectionId(ownerConnection.id)
            .setAttachedDeviceId(attachedDeviceId)
            .setTimeoutMs(timeout.inWholeMilliseconds)
            .apply(command)
            .build()
    val response =
        admitted(operation) {
            mapped(serial) {
                ownerConnection.client.devices
                    .withDeadlineAfter(timeout.inWholeMilliseconds + RPC_DEADLINE_SLACK_MS, TimeUnit.MILLISECONDS)
                    .shell(request)
            }
        }
    return ShellResult(response.exitCode, response.stdout.toByteArray(), response.stderr.toByteArray())
}

internal fun shellArguments(values: List<String>): ShellArguments = ShellArguments.newBuilder().addAllValues(values).build()
