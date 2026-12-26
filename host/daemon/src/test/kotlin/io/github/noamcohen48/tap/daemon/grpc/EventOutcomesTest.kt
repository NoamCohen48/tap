package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.Done
import io.github.noamcohen48.tap.api.v1.ElementSnapshot
import io.github.noamcohen48.tap.api.v1.Error as CommandError
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.Failure
import io.github.noamcohen48.tap.api.v1.FailureReason
import io.github.noamcohen48.tap.api.v1.InputOutcome
import io.github.noamcohen48.tap.api.v1.Snapshot
import io.github.noamcohen48.tap.protocol.Commands
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EventOutcomesTest {
    @Test fun `partial or indeterminate input is never reported as unsent`() {
        val press = Commands.pressKey(4)
        val partial = CommandResult.newBuilder()
            .setError(CommandError.newBuilder().setCode(ErrorCode.ERR_ACTION_REJECTED).setDetail("PARTIAL_INPUT"))
            .build()
        val lost = CommandResult.newBuilder()
            .setError(CommandError.newBuilder().setCode(ErrorCode.ERR_INDETERMINATE))
            .build()
        assertEquals(InputOutcome.INPUT_OUTCOME_UNKNOWN, inputOutcome(press, partial))
        assertEquals(InputOutcome.INPUT_OUTCOME_UNKNOWN, inputOutcome(press, lost))
        assertEquals(InputOutcome.INPUT_OUTCOME_NOT_APPLICABLE, inputOutcome(Commands.deviceInfo(), lost))
        val done = CommandResult.newBuilder().setDone(Done.getDefaultInstance())
        assertEquals(InputOutcome.INPUT_OUTCOME_UNKNOWN, inputOutcome(press, done.build()))
        assertEquals(InputOutcome.INPUT_OUTCOME_NOT_SENT, inputOutcome(press, done.setMutationStarted(false).build()))
        assertEquals(InputOutcome.INPUT_OUTCOME_COMPLETED, inputOutcome(press, done.setMutationStarted(true).build()))
    }

    @Test fun `typed transport loss and timeout remain unknown outcomes`() {
        for (reason in listOf(
            FailureReason.FAILURE_REASON_DRIVER_TRANSPORT,
            FailureReason.FAILURE_REASON_ADB_TIMEOUT,
            FailureReason.FAILURE_REASON_INTERNAL,
        )) {
            assertTrue(
                Failure
                    .newBuilder()
                    .setReason(reason)
                    .build()
                    .isIndeterminateOutcome(),
                reason.name,
            )
        }
        assertTrue(
            Failure
                .newBuilder()
                .setReason(FailureReason.FAILURE_REASON_DRIVER_COMMAND)
                .setErrorCode(ErrorCode.ERR_INDETERMINATE)
                .build()
                .isIndeterminateOutcome(),
        )
    }

    @Test fun `known validation and terminal driver errors are not transport uncertainty`() {
        assertFalse(
            Failure
                .newBuilder()
                .setReason(FailureReason.FAILURE_REASON_INVALID_ARGUMENT)
                .build()
                .isIndeterminateOutcome(),
        )
        assertFalse(
            Failure
                .newBuilder()
                .setReason(FailureReason.FAILURE_REASON_DRIVER_COMMAND)
                .setErrorCode(ErrorCode.ERR_NOT_FOUND)
                .build()
                .isIndeterminateOutcome(),
        )
    }

    @Test fun `a secret the line would cut in two is replaced first`() {
        val text = "x".repeat(195) + "hunter2-secret"
        val command = Command.newBuilder().setSnapshot(Snapshot.getDefaultInstance()).build()
        val read = CommandResult.newBuilder().setSnapshot(ElementSnapshot.newBuilder().setText(text)).build()

        assertFalse("hunt" in read.readInWords(command) { it.replace("hunter2-secret", "<redacted>") }!!)
    }
}
