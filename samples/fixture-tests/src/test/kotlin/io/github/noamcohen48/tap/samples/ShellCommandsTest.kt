package io.github.noamcohen48.tap.samples

import io.github.noamcohen48.tap.junit5.TapTest
import io.github.noamcohen48.tap.junit5.tapTest
import io.github.noamcohen48.tap.sdk.CallOutcome
import io.github.noamcohen48.tap.sdk.Device
import io.github.noamcohen48.tap.sdk.FailureReason
import io.github.noamcohen48.tap.sdk.ServerException
import org.junit.jupiter.api.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

@TapTest
class ShellCommandsTest {
    @Test
    fun outputAndExitCodeAreTheCommandsOwn(device: Device): Unit =
        tapTest {
            assertEquals(device.info().apiLevel, device.shell("getprop ro.build.version.sdk").stdout.trim().toInt())
            val failed = device.shell("echo out; echo err >&2; exit 3")
            assertEquals(Triple(3, "out\n", "err\n"), Triple(failed.exitCode, failed.stdout, failed.stderr))
            assertEquals("it's  \$HOME *\n", device.shell(listOf("echo", "it's  \$HOME", "*")).stdout)
            assertContentEquals(byteArrayOf(0, 13, 10, -1), device.shell("printf '\\000\\r\\n\\377'").stdoutBytes)
        }

    @Test
    fun aTimeoutSaysThatTheCommandMayHaveRun(device: Device): Unit =
        tapTest {
            val late = assertFailsSuspend<ServerException> { device.shell("sleep 30", timeout = 1.seconds) }
            assertEquals(FailureReason.ADB_TIMEOUT to CallOutcome.UNKNOWN, late.reason to late.outcome)
        }
}
