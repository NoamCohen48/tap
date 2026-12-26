package io.github.noamcohen48.tap.host

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The console of a local SDK emulator (`adb emu …`): which AVD and process it is, its network,
 * battery, sensors, calls and camera images, and the local ADB server that finds it.
 */
open class EmulatorConsole(
    adb: Adb,
) : AdbCommands(adb) {
    internal suspend fun command(serial: String, mutation: Boolean, vararg arguments: String): String {
        require(arguments.all { part -> part.none { it == '\n' || it == '\r' || it == '\u0000' } })
        if (!localEmulatorSerial(serial)) throw EmulatorUnavailableException("$serial is not a local SDK emulator")
        val result =
            try {
                if (mutation) {
                    val process = currentCoroutineContext()[EmulatorProcess]?.takeIf { it.serial == serial }
                    val (exit, output) =
                        adb.runner.run(
                            listOf(executable, "-s", serial, "emu") + arguments,
                            timeoutMs = 5_000,
                            completeAfterDispatch = true,
                            beforeProcessStart = { process?.verifyLive() },
                        ) { "Emulator console command timed out for $serial" }
                    Adb.Result(exit, output.trim())
                } else {
                    execResult(serial, "emu", *arguments, timeoutMs = 5_000)
                }
            } catch (error: AdbTimeoutException) {
                if (mutation) throw EmulatorEffectUnknownException(serial, error)
                throw error
            }
        return try {
            emulatorReply(serial, result)
        } catch (error: EmulatorUnavailableException) {
            if (mutation) throw EmulatorEffectUnknownException(serial, error)
            throw error
        }
    }

    internal open suspend fun avdName(serial: String): String {
        requireLocalAdb()
        if (!localEmulatorSerial(serial)) throw EmulatorUnavailableException("$serial is not a local SDK emulator")
        val guest = exec(serial, "shell", "getprop", "ro.boot.qemu.avd_name", timeoutMs = 5_000)
        if (!emulatorName.matches(guest) || command(serial, false, "avd", "name") != guest) {
            throw EmulatorUnavailableException("Cannot match $serial to a local SDK emulator console")
        }
        return guest
    }

    /** The host identity changes when a Quick Boot snapshot is loaded in another process. */
    internal open suspend fun instance(serial: String): String {
        avdName(serial)
        val discovery = command(serial, false, "avd", "discoverypath")
        val fileName = Path.of(discovery).fileName?.toString().orEmpty()
        val pid = Regex("pid_([0-9]+)\\.ini").matchEntire(fileName)?.groupValues?.get(1)?.toLongOrNull()
            ?: throw EmulatorUnavailableException("Cannot identify the emulator process on $serial")
        return hostEmulatorInstance(pid) ?: throw EmulatorUnavailableException("Cannot verify the emulator process on $serial")
    }

    internal suspend fun hardware(serial: String): Path {
        val directory = Path.of(command(serial, false, "avd", "path"))
        if (!directory.isAbsolute) throw EmulatorUnavailableException("Cannot determine the running AVD directory on $serial")
        return directory.resolve("hardware-qemu.ini")
    }

    internal open suspend fun ready(serial: String, avd: String): Boolean {
        if (serial !in adb.devices(3_000)) return false
        if (exec(serial, "shell", "getprop", "sys.boot_completed", timeoutMs = 3_000) != "1") return false
        if (avdName(serial) != avd) throw EmulatorUnavailableException("Unexpected AVD at $serial")
        val manager = execResult(serial, "shell", "cmd", "package", "path", "android", timeoutMs = 3_000)
        return manager.exitCode == 0 && manager.output.startsWith("package:")
    }

    internal suspend fun network(serial: String): EmulatorNetworkState =
        EmulatorNetworkState.parse(serial, command(serial, false, "network", "status"))

    internal suspend fun readState(serial: String, control: String): String? =
        when {
            control == "speed" -> {
                val radio = exec(serial, "shell", "getprop", "gsm.network.type", timeoutMs = 5_000)
                "${network(serial).speed}|$radio"
            }
            control == "latency" -> network(serial).latency
            control == "capacity" ->
                command(serial, false, "power", "display").lineSequence()
                    .firstOrNull { it.startsWith("capacity: ") }?.substringAfter(": ")?.toIntOrNull()?.toString()
                    ?: throw EmulatorUnavailableException("Unreadable emulator battery capacity on $serial")
            control == "ac" ->
                when (command(serial, false, "power", "display").lineSequence().firstOrNull { it.startsWith("AC: ") }) {
                    "AC: online" -> "on"
                    "AC: offline" -> "off"
                    else -> throw EmulatorUnavailableException("Unreadable emulator AC state on $serial")
                }
            control.startsWith("sensor/") -> {
                val name = control.substringAfter('/')
                val reading = command(serial, false, "sensor", "get", name)
                val value = reading.removePrefix("$name = ")
                if (reading == value || value.split(':').any { it.toDoubleOrNull()?.isFinite() != true }) {
                    throw EmulatorUnavailableException("Unreadable emulator sensor $name on $serial")
                }
                value
            }
            control.startsWith("call/") -> {
                val number = control.substringAfter('/')
                val pattern = Regex("(?m)^(inbound from|outbound to)\\s+${Regex.escape(number)}\\s*:")
                val listed = pattern.containsMatchIn(command(serial, false, "gsm", "list"))
                // The newer modem can deliver a call to Android while the console list stays empty.
                val active = listed || guestHasEmulatorCall(
                    exec(serial, "shell", "dumpsys", "telephony.registry", timeoutMs = 3_000),
                    number,
                )
                if (active) "present" else null
            }
            control.startsWith("poster/") ->
                emulatorPosterDirectory(java.util.UUID.fromString(control.substringAfterLast('/')))
                    .let { if (Files.exists(it)) "present" else null }
            control == "finger" -> null // The console provides only a terminal acknowledgement for removal.
            else -> error("Unknown emulator control")
        }

    internal suspend fun writeState(serial: String, control: String, value: String?, restoring: Boolean = false) {
        when {
            control == "speed" -> {
                val baseline = checkNotNull(value)
                val rates = baseline.substringBefore('|').split(':').map(String::toLong)
                val preset =
                    if (restoring && baseline.substringAfter('|', "").isNotEmpty()) {
                        emulatorSpeedRestorePreset(baseline) ?: throw EmulatorUnavailableException(
                            "The saved modem radio type on $serial has no matching emulator network preset",
                        )
                    } else {
                        null
                    }
                val speed =
                    if (preset != null) {
                        preset
                    } else if (rates.all { it == 0L }) {
                        "full"
                    } else {
                        rates.joinToString(":") { rate ->
                            val kbps = rate / 1_000.0
                            // The console multiplies a floating-point kbit/s value, then truncates bits/s.
                            val exact = if (kbps * 1_000 < rate) Math.nextUp(kbps) else kbps
                            java.math.BigDecimal.valueOf(exact).stripTrailingZeros().toPlainString()
                        }
                    }
                command(serial, true, "network", "speed", speed)
            }
            control == "latency" -> command(serial, true, "network", "delay", checkNotNull(value))
            control == "capacity" -> command(serial, true, "power", "capacity", checkNotNull(value))
            control == "ac" -> command(serial, true, "power", "ac", checkNotNull(value))
            control.startsWith("sensor/") -> command(serial, true, "sensor", "set", control.substringAfter('/'), checkNotNull(value))
            control.startsWith("poster/") -> {
                val (_, slot, id) = control.split('/')
                check(value == null)
                val directory = emulatorPosterDirectory(java.util.UUID.fromString(id))
                command(serial, true, "virtualscene-image", slot)
                if (Files.exists(directory)) {
                    withContext(Dispatchers.IO) {
                        Files.newDirectoryStream(directory).use { files -> files.forEach { Files.deleteIfExists(it) } }
                        Files.deleteIfExists(directory)
                    }
                }
            }
            control.startsWith("call/") -> {
                check(value == null)
                if (readState(serial, control) != null) {
                    command(serial, true, "gsm", "cancel", control.substringAfter('/'))
                    withTimeoutOrNull(2_000) {
                        while (readState(serial, control) != null) delay(125)
                    }
                }
            }
            control == "finger" -> command(serial, true, "finger", "remove")
            else -> error("Unknown emulator control")
        }
    }

    internal suspend fun startAdbServer(port: Int) {
        // An explicit local port lets adb start the server even when ADB_SERVER_SOCKET uses
        // a loopback address that adb treats as a remote (non-startable) endpoint.
        val args = listOf("-P", port.toString(), "start-server")
        val (exit, output) = adb.runner.run(listOf(executable) + args, 5_000) { "Starting local ADB timed out" }
        if (exit != 0) throw AdbCommandException(null, args, exit, output)
        adb.deviceStates(5_000)
    }
}
