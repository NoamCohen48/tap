package io.github.noamcohen48.tap.host

import kotlinx.coroutines.withContext

/**
 * Marks the raw `adb -s <serial> ...` escape hatch. Product code goes through [Adb]'s typed
 * operations so every command line, its timeout and its output parsing live in one place;
 * only validation and fault-injection tooling (`:host:validation`) opt in to run arbitrary
 * ADB commands.
 */
@RequiresOptIn(
    level = RequiresOptIn.Level.ERROR,
    message = "Raw ADB is for validation tooling; add a typed operation to Adb instead.",
)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.FUNCTION)
annotation class RawAdb

/**
 * Every ADB interaction of the host, one typed method per command: devices, processes and forwards
 * here, the rest in one [AdbCommands] class per family. All device commands are
 * serial-specific (`-s`), bounded by a timeout, and return captured output; the parsing of
 * that output lives with the command, so a device-family quirk is fixed once. `open` so tests can
 * substitute a fake; [processStarter] starts each ADB child (tests pass a [FakeProcess] starter so
 * cancellation and reap are deterministic without real subprocesses).
 */
open class Adb internal constructor(
    val executable: String,
    internal val processStarter: ProcessStarter,
    hooks: AdbHooks,
) {
    constructor(
        executable: String = "adb",
        processStarter: ProcessStarter = DefaultProcessStarter,
    ) : this(executable, processStarter, AdbHooks.None)

    internal val runner = AdbProcessRunner(processStarter, hooks)

    open val emulator: EmulatorConsole = EmulatorConsole(this)
    open val state: DeviceStateCommands = DeviceStateCommands(this)
    open val packages: AdbPackages = AdbPackages(this)
    open val activities: AdbActivities = AdbActivities(this)
    open val files: AdbFiles = AdbFiles(this)
    open val privateData: AdbPrivateData = AdbPrivateData(this)
    open val log: AdbLogcat = AdbLogcat(this)
    open val profiling: AdbProfiling = AdbProfiling(this)
    open val wifi: AdbWifi = AdbWifi(this)
    open val microphone: AdbMicrophone = AdbMicrophone(this)
    open val video: AdbVideo = AdbVideo(this)
    open val shell: AdbShell = AdbShell(this)

    data class Result(
        val exitCode: Int,
        val output: String,
    )

    /** What `/proc/<pid>/stat` says about a process: alive with its start token, or gone. */
    sealed class ProcessStat {
        data class Live(
            val startToken: String,
        ) : ProcessStat()

        object Gone : ProcessStat()
    }

    @RawAdb
    suspend fun run(
        serial: String,
        vararg arguments: String,
        timeoutMs: Long = 30_000,
    ): String = exec(serial, *arguments, timeoutMs = timeoutMs)

    @RawAdb
    suspend fun runResult(
        serial: String,
        vararg arguments: String,
        timeoutMs: Long = 30_000,
    ): Result = execResult(serial, *arguments, timeoutMs = timeoutMs)

    /** Runs the command and returns its output; a non-zero exit is an [AdbCommandException]. */
    protected suspend fun exec(
        serial: String,
        vararg arguments: String,
        timeoutMs: Long = 30_000,
    ): String {
        val result = execResult(serial, *arguments, timeoutMs = timeoutMs)
        if (result.exitCode != 0) throw AdbCommandException(serial, arguments.toList(), result.exitCode, result.output)
        return result.output
    }

    protected open suspend fun execResult(
        serial: String,
        vararg arguments: String,
        timeoutMs: Long = 30_000,
    ): Result {
        val (exitCode, output) =
            runner.run(
                listOf(executable, "-s", serial) + arguments,
                timeoutMs,
            ) { "ADB command timed out for $serial: ${arguments.joinToString(" ")}" }
        return Result(exitCode, output.trim())
    }

    internal suspend fun admittedTokenCount(): Int = runner.admittedTokenCount()

    /** [execResult] for the [AdbCommands] families. */
    internal suspend fun familyResult(
        serial: String,
        arguments: Array<out String>,
        timeoutMs: Long,
    ): Result = execResult(serial, *arguments, timeoutMs = timeoutMs)

    /** [exec] for the [AdbCommands] families. */
    internal suspend fun familyOutput(
        serial: String,
        arguments: Array<out String>,
        timeoutMs: Long,
    ): String = exec(serial, *arguments, timeoutMs = timeoutMs)

    /** Fixed system command with a capped drain and no command arguments in its public diagnostics. */
    internal open suspend fun systemShell(serial: String, arguments: List<String>, mutation: Boolean): Result {
        val command = listOf(executable, "-s", serial, "shell")
        val invocation = arguments.joinToString(" ", transform = ::shellQuote)
        val marker = "TAP-ANDROID-" + java.util.UUID.randomUUID() + ":"
        // Capture the remote status separately from adb's transport status. The marker is
        // unpredictable and may only be the last line, even when Android echoes an intent.
        val script = if (mutation) "$invocation; printf '\\n${marker}%s\\n' \"\$?\"" else invocation
        val diagnostic = command + "<Android system command>"
        val (code, output) = try {
            runner.run(
                command + script,
                timeoutMs = if (mutation) 10_000 else 30_000,
                completeAfterDispatch = mutation,
                outputLimit = 4 * 1024 * 1024,
                diagnosticCommand = diagnostic,
            ) { "Android system command timed out" }
        } catch (error: AdbTimeoutException) {
            if (mutation) throw AndroidSystemIndeterminateException(serial)
            throw error
        } catch (error: AndroidSystemException) {
            if (mutation) throw AndroidSystemIndeterminateException(serial)
            throw error
        }
        if (!mutation) return Result(code, output.trim())
        val body = output.trimEnd()
        val status = body.substringAfterLast('\n').takeIf { it.startsWith(marker) }
            ?.removePrefix(marker)?.toIntOrNull()
        if (code != 0 || status == null) throw AndroidSystemIndeterminateException(serial)
        return Result(status, body.substringBeforeLast('\n', "").trim())
    }

    /** Serials of devices currently in the `device` state (not offline/unauthorized). */
    open suspend fun devices(timeoutMs: Long = 10_000): List<String> =
        deviceStates(timeoutMs).filter { it.state == AdbDeviceState.ONLINE }.map { it.serial }

    /** Every device `adb devices` lists, whatever its state, so a caller can tell an unplugged
     * device from one that waits for USB authorization or has gone offline. */
    open suspend fun deviceStates(timeoutMs: Long = 10_000): List<AdbDevice> {
        val (exitCode, text) =
            runner.run(listOf(executable, "devices"), timeoutMs) { "adb devices timed out" }
        if (exitCode != 0) throw AdbCommandException(null, listOf("devices"), exitCode, text)
        return parseAdbDevices(text)
    }

    /**
     * Best-effort screen preparation: wakes the display unless power state positively reports
     * it already awake, then dismisses an insecure keyguard. Unknown/OEM power output keeps the
     * wake path. A secure lock is not bypassed; the app-visible wait then reports the lock screen
     * package as the last observation. Power is checked afresh on every attachment, never cached.
     */
    open suspend fun wakeAndDismissKeyguard(serial: String) {
        val power = withContext(AttachmentRead) {
            execResult(serial, "shell", "dumpsys", "-t", "1", "power", timeoutMs = 10_000)
        }
        if (power.exitCode != 0 || !powerStateDefinitelyAwake(power.output)) {
            execResult(serial, "shell", "input", "keyevent", "KEYCODE_WAKEUP", timeoutMs = 10_000)
        }
        execResult(serial, "shell", "wm", "dismiss-keyguard", timeoutMs = 10_000)
    }

    // ---- device identity and kernel state ----------------------------------------------------

    /** The kernel's boot identity; changes exactly when the device reboots. */
    open suspend fun bootId(serial: String): String = exec(serial, "shell", "cat", "/proc/sys/kernel/random/boot_id")

    /** Which device is at [serial], in one shell; null when the boot identity is missing from the answer. */
    internal open suspend fun deviceIdentity(serial: String): DeviceIdentity? =
        parseDeviceIdentity(exec(serial, "shell", DEVICE_IDENTITY_COMMAND, timeoutMs = 10_000))

    /** The device clock in whole seconds since the epoch (`date +%s`), for [AdbLogcat.dump]'s `since`. */
    open suspend fun deviceEpochSeconds(serial: String): Long {
        val output = exec(serial, "shell", "date", "+%s", timeoutMs = 10_000).trim()
        return output.toLongOrNull()
            ?: throw AdbCommandException(
                serial,
                listOf("shell", "date", "+%s"),
                null,
                output,
                "Unreadable device clock on $serial: $output",
            )
    }

    /** Sends [signal] (`TERM`, `KILL`) to the shell user's process [pid]; false when there is none. */
    open suspend fun signal(
        serial: String,
        pid: Int,
        signal: String,
    ): Boolean {
        require(pid > 0 && signal in setOf("TERM", "KILL", "INT")) { "Bad signal $signal to $pid" }
        return execResult(serial, "shell", "kill", "-$signal", pid.toString()).exitCode == 0
    }

    /** Whether a process named [name] runs (`pidof`). */
    open suspend fun processRunning(
        serial: String,
        name: String,
    ): Boolean {
        require(Regex("[A-Za-z0-9_.:-]+").matches(name)) { "Bad process name $name" }
        return execResult(serial, "shell", "pidof", name).exitCode == 0
    }

    /** `dumpsys` [arguments] (e.g. `activity activities`, `window windows`). */
    open suspend fun dumpsys(
        serial: String,
        vararg arguments: String,
    ): String = exec(serial, "shell", "dumpsys", *arguments, timeoutMs = 30_000)

    /**
     * What the device is: API level, manufacturer, model and whether it is an emulator, from one
     * `getprop` dump. Throws [AdbCommandException] when the API level is unreadable.
     */
    open suspend fun deviceProperties(serial: String): DeviceProperties {
        val output = exec(serial, "shell", "getprop", timeoutMs = 10_000)
        return parseDeviceProperties(serial, output)
    }

    /** The device's API level (`ro.build.version.sdk`). */
    open suspend fun apiLevel(serial: String): Int {
        val output = exec(serial, "shell", "getprop", "ro.build.version.sdk").trim()
        return output.toIntOrNull()
            ?: throw AdbCommandException(
                serial,
                listOf("shell", "getprop", "ro.build.version.sdk"),
                null,
                output,
                "Unreadable API level on $serial: $output",
            )
    }

    /** Whether a TCP socket is listening on [port] (IPv4 or IPv6), from `/proc/net/tcp*`. */
    open suspend fun isPortListening(
        serial: String,
        port: Int,
    ): Boolean {
        val expectedPort = port.toString(16).uppercase().padStart(4, '0')
        val command = listOf("shell", "cat", "/proc/net/tcp", "/proc/net/tcp6")
        val result = execResult(serial, *command.toTypedArray())
        val tables = result.output.lineSequence().map(String::trim)
        // A kernel without IPv6 has no tcp6: `cat` still prints tcp and exits non-zero. Only
        // output with no socket table at all is a failure.
        if (result.exitCode != 0 && tables.none { it.startsWith("sl ") }) {
            throw AdbCommandException(serial, command, result.exitCode, result.output)
        }
        return tables
            .map { it.split(WHITESPACE) }
            .any { fields -> fields.size > 3 && fields[1].endsWith(":$expectedPort") && fields[3] == "0A" }
    }

    /**
     * Reads `/proc/[pid]/stat`. [ProcessStat.Gone] when the kernel says the process no longer
     * exists; anything else unreadable or malformed is an [AdbCommandException], because a
     * process whose identity cannot be read must never be mistaken for a dead one.
     */
    open suspend fun processStat(
        serial: String,
        pid: Int,
        timeoutMs: Long = 30_000,
    ): ProcessStat {
        val command = listOf("shell", "cat", "/proc/$pid/stat")
        val result = execResult(serial, *command.toTypedArray(), timeoutMs = timeoutMs)
        return parseProcessStat(serial, pid, result, command)
    }

    /** Adjacent parked-runtime reads, with independent statuses, under the caller's serial lock. */
    internal open suspend fun runtimeObservation(
        serial: String,
        pid: Int,
        rotationKeys: List<String>,
    ): RuntimeObservation {
        require(pid > 0)
        val settings = rotationKeys.map { StateKey.parse(it) as? StateKey.Setting ?: error("Not a setting: $it") }
        val commands = settings.map { listOf("settings", "get", it.namespace, it.name) } + listOf(listOf("cat", "/proc/$pid/stat"))
        val results = withContext(AttachmentRead) { attachmentProbeResults(serial, commands) }
        val rotation =
            rotationKeys.mapIndexed { index, key ->
                val result = results[index]
                if (result.exitCode !=
                    0
                ) {
                    throw AdbCommandException(serial, listOf("shell") + commands[index], result.exitCode, result.output)
                }
                SavedState(key, result.output.trim().takeUnless { it == "null" })
            }
        return RuntimeObservation(rotation, parseProcessStat(serial, pid, results.last(), listOf("shell") + commands.last()))
    }

    /** Fresh unique-package PID and the expected process's token, still checked again before authentication. */
    internal open suspend fun processObservation(
        serial: String,
        packageName: String,
        expectedPid: Int,
    ): AttachmentProcessObservation {
        require(expectedPid > 0)
        val commands = listOf(listOf("pidof", packageName), listOf("cat", "/proc/$expectedPid/stat"), listOf("date", "+%s"))
        val results = attachmentProbeResults(serial, commands)
        return AttachmentProcessObservation(
            parseProcessIds(serial, results[0], listOf("shell", "pidof", shellQuote(packageName))),
            parseProcessStat(serial, expectedPid, results[1], listOf("shell") + commands[1]),
            results[2].takeIf { it.exitCode == 0 }?.output?.trim()?.toLongOrNull()?.takeIf { it > 0 },
        )
    }

    internal suspend fun attachmentProbeResults(
        serial: String,
        commands: List<List<String>>,
    ): List<Result> = readAttachmentProbeResults(serial, commands) { command -> execResult(serial, *command.toTypedArray()) }

    /** Whether `adb shell` runs as root on [serial] (`adb root`), which injection needs below Android 13. */
    suspend fun shellIsRoot(serial: String): Boolean {
        val result = execResult(serial, "shell", "id -u")
        if (result.exitCode != 0) throw AdbCommandException(serial, listOf("shell", "id -u"), result.exitCode, result.output)
        return result.output.trim() == "0"
    }

    // ---- forwards ----------------------------------------------------------------------------

    open suspend fun forward(
        serial: String,
        devicePort: Int,
    ): Int {
        val output = exec(serial, "forward", "tcp:0", "tcp:$devicePort")
        return output.toIntOrNull()
            ?: throw AdbCommandException(
                serial,
                listOf("forward", "tcp:0", "tcp:$devicePort"),
                null,
                output,
                "adb forward on $serial did not report a host port: $output",
            )
    }

    /**
     * Removes the forward from [hostPort]. One that is already gone counts as removed: the ADB server
     * drops a device's forwards when its connection ends, as when adbd restarts.
     */
    open suspend fun removeForward(
        serial: String,
        hostPort: Int,
    ) {
        try {
            exec(serial, "forward", "--remove", "tcp:$hostPort")
        } catch (failure: AdbCommandException) {
            val left =
                try {
                    forwards(serial)
                } catch (unlisted: AdbCommandException) {
                    failure.addSuppressed(unlisted)
                    throw failure
                }
            if (left.any { it.hostPort == hostPort }) throw failure
        }
    }

    open suspend fun forwards(serial: String): List<Forwarding> =
        withContext(AttachmentRead) { exec(serial, "forward", "--list") }
            .lineSequence()
            .filter(String::isNotBlank)
            .mapNotNull { line ->
                val fields = line.trim().split(WHITESPACE)
                if (fields.size != 3 || fields[0] != serial) return@mapNotNull null
                val hostPort = fields[1].removePrefix("tcp:").toIntOrNull() ?: return@mapNotNull null
                val devicePort = fields[2].removePrefix("tcp:").toIntOrNull() ?: return@mapNotNull null
                Forwarding(serial, hostPort, devicePort)
            }.toList()

    open suspend fun processIds(
        serial: String,
        packageName: String,
    ): List<Int> {
        val command = listOf("shell", "pidof", shellQuote(packageName))
        val result = execResult(serial, *command.toTypedArray())
        return parseProcessIds(serial, result, command)
    }

    data class Forwarding(
        val serial: String,
        val hostPort: Int,
        val devicePort: Int,
    )
}

private val WHITESPACE = Regex("\\s+")
