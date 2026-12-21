package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.protocol.ErrorDetail
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import io.github.noamcohen48.tap.api.v1.Error as CommandError

/** The longest the installed check may delay a failure that is already decided. */
private const val INSTALLED_CHECK_MS = 2_000L

/** `WAIT_TIMEOUT` details that mean the thing waited for never showed up. */
private val NEVER_SHOWED =
    setOf(ErrorDetail.NO_MATCH, ErrorDetail.APP_NOT_VISIBLE, ErrorDetail.NO_TOAST, ErrorDetail.NO_NOTIFICATION)

/** Whether [this] says that nothing was there, which an app that is not installed would explain. */
private val CommandError.nothingThere: Boolean
    get() =
        code == ErrorCode.ERR_NOT_FOUND ||
            (code == ErrorCode.ERR_WAIT_TIMEOUT && (detail in NEVER_SHOWED || (hasMatchCount() && matchCount == 0)))

/** [packagesNamed], plus the package a toast or notification command filters by. */
private fun Command.packagesExpected(): Set<String> =
    packagesNamed() +
        listOfNotNull(
            when (opCase) {
                Command.OpCase.AWAIT_TOAST -> awaitToast.packageName
                Command.OpCase.AWAIT_NOTIFICATION -> awaitNotification.match.packageName
                Command.OpCase.OPEN_NOTIFICATION -> openNotification.match.packageName
                Command.OpCase.DISMISS_NOTIFICATION -> dismissNotification.match.packageName
                else -> null
            }?.takeIf { it.isNotEmpty() },
        )

/**
 * [result], or `AUT_NOT_INSTALLED` when [command] found nothing and a package it names is not
 * installed. The device is asked only after such a failure, so a command that succeeds, or names
 * no package, costs nothing. The host asks, not the driver: since Android 11 the driver cannot
 * see most packages, and would take an installed app for a missing one. When the question itself
 * fails or takes too long, the original failure stands.
 */
internal suspend fun explainMissingApp(
    command: Command,
    result: CommandResult,
    isInstalled: suspend (String) -> Boolean,
): CommandResult {
    if (!result.hasError() || !result.error.nothingThere) return result
    val packages = command.packagesExpected()
    if (packages.isEmpty()) return result
    val missing =
        try {
            withTimeoutOrNull(INSTALLED_CHECK_MS) { packages.firstOrNull { !isInstalled(it) } }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return result
    val replaced =
        result.error.code.name
            .removePrefix("ERR_")
    val original =
        listOfNotNull(replaced, result.error.takeIf { it.hasDetail() }?.detail, result.error.takeIf { it.hasMessage() }?.message)
    return result
        .toBuilder()
        .setError(
            result.error
                .toBuilder()
                .setCode(ErrorCode.ERR_AUT_NOT_INSTALLED)
                .setDetail(replaced)
                .setMessage("$missing is not installed; the command reported ${original.joinToString(": ")}")
                .setPackageName(missing)
                // Which part of the selector ruled the nodes out no longer matters.
                .clearNarrowing(),
        ).build()
}
