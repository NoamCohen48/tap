package io.github.noamcohen48.tap.sdk

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.CallOutcome as CallOutcomeProto
import io.github.noamcohen48.tap.api.v1.Failure
import io.github.noamcohen48.tap.api.v1.FailureReason as FailureReasonProto
import io.github.noamcohen48.tap.api.v1.ShellRequest
import io.github.noamcohen48.tap.api.v1.ShellResponse
import io.grpc.Metadata
import io.grpc.Status
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.time.Duration.Companion.milliseconds
import org.junit.jupiter.api.Test

class ShellTest : TapClientFixture() {
    @Test
    fun `a string is sent as a script and a list as arguments`() =
        onDevice { device ->
            device.shell("ls /sdcard | wc -l")
            device.shell(listOf("rm", "-f", "/sdcard/it's here"), timeout = 2_500.milliseconds)
            val (script, arguments) = fakeDevices.shells
            assertEquals(ShellRequest.CommandCase.SCRIPT, script.commandCase)
            assertEquals("ls /sdcard | wc -l", script.script)
            assertEquals(30_000, script.timeoutMs)
            assertEquals(listOf("rm", "-f", "/sdcard/it's here"), arguments.arguments.valuesList)
            assertEquals(2_500, arguments.timeoutMs)
            assertEquals(device.attachedDeviceId, arguments.attachedDeviceId)
        }

    @Test
    fun `a result has text, bytes and an exit code that does not throw`() =
        onDevice { device ->
            val bytes = byteArrayOf('o'.code.toByte(), 13, 10, -1)
            fakeDevices.shellAnswer = {
                ShellResponse
                    .newBuilder()
                    .setExitCode(1)
                    .setStdout(ByteString.copyFrom(bytes))
                    .setStderr(ByteString.copyFromUtf8("no\n"))
                    .build()
            }
            val result = device.shell("grep x y")
            assertEquals(1, result.exitCode)
            assertFalse(result.ok)
            assertContentEquals(bytes, result.stdoutBytes)
            assertEquals("o\r\n\uFFFD", result.stdout)
            assertEquals("no\n", result.stderr)
        }

    @Test
    fun `a lost connection is unknown and the command is not sent again`() =
        onDevice { device ->
            fakeDevices.shellAnswer = {
                val failure =
                    Failure
                        .newBuilder()
                        .setReason(FailureReasonProto.FAILURE_REASON_ADB_FAILED)
                        .setOutcome(CallOutcomeProto.CALL_OUTCOME_UNKNOWN)
                        .build()
                throw Status.UNAVAILABLE.withDescription("lost").asRuntimeException(Metadata().apply { put(FAILURE_TRAILER, failure) })
            }
            assertEquals(CallOutcome.UNKNOWN, assertFailsWith<ServerException> { device.shell("reboot") }.outcome)
            assertEquals(1, fakeDevices.shells.size)
        }
}
