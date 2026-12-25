package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.ElementSnapshot
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.Failure
import io.github.noamcohen48.tap.api.v1.FailureReason

/** A typed transport failure is still not a terminal device result. Never infer success. */
internal fun Failure.isIndeterminateOutcome(): Boolean =
    errorCode == ErrorCode.ERR_INDETERMINATE ||
        reason == FailureReason.FAILURE_REASON_DRIVER_TRANSPORT ||
        reason == FailureReason.FAILURE_REASON_ADB_TIMEOUT ||
        reason == FailureReason.FAILURE_REASON_INTERNAL

/**
 * What [command] read, in one short line for the event log; null for an input, a wait or a failure. Android
 * itself reports the text of a password field as dots.
 */
internal fun CommandResult.readInWords(command: Command): String? =
    when {
        hasBool() -> bool.toString()
        hasCount() -> count.toString()
        hasSnapshot() && command.hasSnapshot() -> snapshot.inWords()
        hasSnapshots() -> snapshots.elementsCount.let { if (it == 1) "1 element" else "$it elements" }
        else -> null
    }

private fun ElementSnapshot.inWords(): String =
    when {
        text.isNotEmpty() -> quoted(text)
        contentDescription.isNotEmpty() -> quoted(contentDescription)
        else -> className.substringAfterLast('.')
    }

private fun quoted(text: String): String = "\"" + (if (text.length > MAX_READ_CHARS) text.take(MAX_READ_CHARS - 1) + "…" else text) + "\""

private const val MAX_READ_CHARS = 200
