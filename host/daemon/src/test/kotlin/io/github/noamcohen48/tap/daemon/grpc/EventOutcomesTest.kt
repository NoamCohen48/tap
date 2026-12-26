package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.Done
import io.github.noamcohen48.tap.api.v1.ElementSnapshot
import io.github.noamcohen48.tap.api.v1.Error as CommandError
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.InputOutcome
import io.github.noamcohen48.tap.api.v1.Snapshot
import io.github.noamcohen48.tap.protocol.Commands
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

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

    @Test fun `a secret the line would cut in two is replaced first`() {
        val text = "x".repeat(195) + "hunter2-secret"
        val command = Command.newBuilder().setSnapshot(Snapshot.getDefaultInstance()).build()
        val read = CommandResult.newBuilder().setSnapshot(ElementSnapshot.newBuilder().setText(text)).build()

        assertFalse("hunt" in read.readInWords(command) { it.replace("hunter2-secret", "<redacted>") }!!)
    }
}
