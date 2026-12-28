package io.github.noamcohen48.tap.daemon.cli

import io.github.noamcohen48.tap.api.v1.ConnectionEntry
import io.github.noamcohen48.tap.daemon.grpc.DAEMON_VERSION
import io.grpc.Status
import io.grpc.StatusRuntimeException

private val VERSION = Regex("""^(\d+)\.(\d+)\.(\d+)""")

/** Whether [version] is an older release than [than]; false when either is not `major.minor.patch`. */
internal fun isOlder(
    version: String,
    than: String = DAEMON_VERSION,
): Boolean {
    val (left, right) = listOf(version, than).map { VERSION.find(it)?.groupValues?.drop(1)?.map(String::toInt) ?: return false }
    return left.zip(right).firstOrNull { (a, b) -> a != b }?.let { (a, b) -> a < b } ?: false
}

/**
 * Asks the older daemon of [descriptor] to stop, which it does only when no client is connected,
 * and waits until it ended. Returns the options it ran with, for the daemon that replaces it.
 * Fails, with nothing changed, when it is in use.
 */
internal fun takeOver(descriptor: DaemonDescriptor): Map<String, String> {
    val process = ProcessHandle.of(descriptor.pid).orElse(null)
    val options =
        Administration(descriptor).use { admin ->
            val running = admin.info().startupOptionsMap.filterKeys { it in START_OPTIONS && it != "--state-dir" }
            val answer =
                try {
                    admin.stopIfIdle()
                } catch (error: StatusRuntimeException) {
                    // Another `tap start` got there first.
                    if (error.status.code != Status.Code.UNAVAILABLE) throw error
                    null
                }
            check(answer == null || answer.stopping) {
                "tap ${descriptor.daemonVersion} (pid ${descriptor.pid}) is running here and in use, so tap $DAEMON_VERSION did not replace it:\n" +
                    answer!!.connectionsList.joinToString("\n") { "  ${describeUser(it)}" } +
                    "\nRun `tap start` again when they are done, or `tap restart --force` to interrupt them"
            }
            running
        }
    check(process == null || awaitExit(process)) { "tap ${descriptor.daemonVersion} (pid ${descriptor.pid}) is still shutting down; run `tap start` again" }
    return options
}

private fun describeUser(connection: ConnectionEntry): String =
    connection.name + connection.attachedDevicesList.joinToString(", ") { it.serial }.let { if (it.isEmpty()) "" else " on $it" }
