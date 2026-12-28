package io.github.noamcohen48.tap.daemon.grpc

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.DeviceCall
import io.github.noamcohen48.tap.api.v1.ShellRequest
import io.github.noamcohen48.tap.api.v1.ShellResponse
import io.github.noamcohen48.tap.daemon.core.TapDaemon
import io.github.noamcohen48.tap.host.SHELL_DEFAULT_TIMEOUT_MS

/** [DeviceService]'s `Shell`: a shell command on the caller's attached device. */
internal class ShellHandlers(
    private val daemon: TapDaemon,
) {
    suspend fun shell(request: ShellRequest): ShellResponse =
        reply {
            val device = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId)
            val timeoutMs = if (request.hasTimeoutMs()) request.timeoutMs else SHELL_DEFAULT_TIMEOUT_MS
            // The command and its output can hold secrets no redaction rule knows: only the exit code is kept.
            val logged = DeviceCall.newBuilder().setOperation("shell").build()
            val result =
                device.recorded({ setDevice(logged) }, resultOf = { "exit code ${it.exitCode}" }) {
                    try {
                        val shell = device.deviceSession.shell
                        when (request.commandCase) {
                            ShellRequest.CommandCase.SCRIPT -> shell.run(request.script, timeoutMs)
                            ShellRequest.CommandCase.ARGUMENTS -> shell.run(request.arguments.valuesList, timeoutMs)
                            else -> throw InvalidArgumentException("set script or arguments")
                        }
                    } catch (error: IllegalArgumentException) {
                        throw InvalidArgumentException(error.message ?: "invalid shell command")
                    } finally {
                        device.appsMayHaveChanged()
                        device.appDeaths.inputSent()
                    }
                }
            ShellResponse
                .newBuilder()
                .setExitCode(result.exitCode)
                .setStdout(ByteString.copyFrom(result.stdout))
                .setStderr(ByteString.copyFrom(result.stderr))
                .build()
        }
}
