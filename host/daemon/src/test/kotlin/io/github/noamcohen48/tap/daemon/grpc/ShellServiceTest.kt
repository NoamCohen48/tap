package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.CallOutcome
import io.github.noamcohen48.tap.api.v1.CapabilityId
import io.github.noamcohen48.tap.api.v1.CapabilityStatus
import io.github.noamcohen48.tap.api.v1.DeviceCapability
import io.github.noamcohen48.tap.api.v1.FailureReason
import io.github.noamcohen48.tap.api.v1.GetDeviceCapabilitiesRequest
import io.github.noamcohen48.tap.api.v1.ShellArguments
import io.github.noamcohen48.tap.api.v1.ShellRequest
import io.github.noamcohen48.tap.host.Adb
import io.github.noamcohen48.tap.host.LocalShell
import io.grpc.Status
import io.grpc.StatusException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShellServiceTest {
    @TempDir
    lateinit var directory: Path

    private fun AttachedHarness.request(script: String? = null): ShellRequest.Builder =
        ShellRequest
            .newBuilder()
            .setClientConnectionId(connectionId)
            .setAttachedDeviceId(attached.id)
            .apply { script?.let(::setScript) }

    private fun StatusException.failure() = checkNotNull(trailers?.get(FAILURE_TRAILER))

    private suspend fun AttachedHarness.capability(): DeviceCapability =
        devices
            .getDeviceCapabilities(
                GetDeviceCapabilitiesRequest.newBuilder().setClientConnectionId(connectionId).setAttachedDeviceId(attached.id).build(),
            ).capabilitiesList
            .single { it.id == CapabilityId.CAPABILITY_SHELL }

    @Test
    fun `a command answers its output and exit code, and the log keeps only the exit code`() =
        runBlocking<Unit> {
            assumeTrue(LocalShell.available)
            AttachedHarness.with(Adb(LocalShell(directory).executable)) {
                val answer = devices.shell(request("echo hunter2; echo oops >&2; exit 3").build())
                assertEquals("hunter2\n", answer.stdout.toStringUtf8())
                assertEquals("oops\n", answer.stderr.toStringUtf8())
                assertEquals(3, answer.exitCode)
                val quoted = request().setArguments(ShellArguments.newBuilder().addAllValues(listOf("echo", "a  b"))).build()
                assertEquals("a  b\n", devices.shell(quoted).stdout.toStringUtf8())
                assertEquals(CapabilityStatus.CAPABILITY_STATUS_SUPPORTED, capability().status)

                val logged = attached.events.after(0).first
                assertEquals(listOf("shell", "shell"), logged.map { it.device.operation })
                assertTrue("exit code 3" in logged.first().toString(), logged.first().toString())
                assertFalse("hunter2" in logged.toString() || "oops" in logged.toString() || "echo" in logged.toString(), logged.toString())
            }
        }

    @Test
    fun `failures say what became of the command and not what it was`() =
        runBlocking<Unit> {
            assumeTrue(LocalShell.available)
            AttachedHarness.with(Adb(LocalShell(directory).executable)) {
                val late = assertFailsWith<StatusException> { devices.shell(request("echo hunter2; sleep 30").setTimeoutMs(300).build()) }
                assertEquals(Status.Code.DEADLINE_EXCEEDED, late.status.code)
                assertEquals(FailureReason.FAILURE_REASON_ADB_TIMEOUT, late.failure().reason)
                assertEquals(CallOutcome.CALL_OUTCOME_UNKNOWN, late.failure().outcome)
                val lost = assertFailsWith<StatusException> { devices.shell(request("echo hunter2; kill -KILL \$PPID; sleep 0.2").build()) }
                assertEquals(Status.Code.UNAVAILABLE, lost.status.code)
                assertEquals(FailureReason.FAILURE_REASON_ADB_FAILED, lost.failure().reason)
                assertEquals(CallOutcome.CALL_OUTCOME_UNKNOWN, lost.failure().outcome)
                val logged = attached.events.after(0).first.toString()
                assertFalse("hunter2" in "${late.status.description}${lost.status.description}$logged", logged)

                for (bad in listOf(request(), request(" "), request("true").setTimeoutMs(0), request().setArguments(ShellArguments.getDefaultInstance()))) {
                    val refused = assertFailsWith<StatusException> { devices.shell(bad.build()) }
                    assertEquals(Status.Code.INVALID_ARGUMENT, refused.status.code)
                    assertEquals(CallOutcome.CALL_OUTCOME_NOT_STARTED, refused.failure().outcome)
                }
            }
        }

    @Test
    fun `another client's device is refused`() =
        runBlocking<Unit> {
            val local = LocalShell(directory)
            AttachedHarness.with(Adb(local.executable)) {
                val other = daemon.connectClient("foreign")
                val error = assertFailsWith<StatusException> { devices.shell(request("true").setClientConnectionId(other.id).build()) }
                assertEquals(Status.Code.PERMISSION_DENIED, error.status.code)
                assertEquals(emptyList(), local.started)
            }
        }
}
