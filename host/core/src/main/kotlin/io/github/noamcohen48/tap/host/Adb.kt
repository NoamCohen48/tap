package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.IntentExtra
import io.github.noamcohen48.tap.protocol.BlobFrames
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlin.io.path.absolutePathString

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
 * An ADB child or its output drain survived the bounded reap, so cleanup is unproven. The
 * device may have mutated; the caller must quarantine, never trust or retry blindly. Carries
 * the command and serial for the journal reason and diagnostics.
 */
class AdbReapUncertainException(
    message: String,
    val command: List<String>,
    val serial: String?,
    cause: Throwable? = null,
) : TapHostException(message, cause)

/**
 * A command that never started because its serial's lane (or, when every global slot is held
 * by unresolved residuals, the whole runner) is gated by an unreaped residual. Temporary and
 * non-poisoning: the caller did not mutate (no process was started), so it must neither
 * quarantine nor poison its session — it retries later.
 * Carries the attempted serial plus the blocking residual's serial/command for diagnostics.
 * Distinct from [AdbReapUncertainException], which means THIS command started and left an
 * uncertain residual and must poison/quarantine.
 */
class AdbRunnerGatedException(
    message: String,
    val attemptSerial: String?,
    val blockingSerial: String?,
    val blockingCommand: List<String>,
) : TapHostException(message)

/**
 * Every ADB interaction of the host, one typed method per command. All device commands are
 * serial-specific (`-s`), bounded by a timeout, and return captured output; the parsing of
 * that output lives here too, so a device-family quirk is fixed once. `open` so tests can
 * substitute a fake; [processStarter] starts each ADB child (tests pass a [FakeProcess] starter so
 * cancellation and reap are deterministic without real subprocesses).
 */
open class Adb internal constructor(
    val executable: String,
    private val processStarter: ProcessStarter,
    private val hooks: AdbHooks,
) {
    constructor(
        executable: String = "adb",
        processStarter: ProcessStarter = DefaultProcessStarter,
    ) : this(executable, processStarter, AdbHooks.None)

    private val admissionMutex = Mutex()

    private data class ReapResidual(
        val token: Long,
        val serial: String?,
        val command: List<String>,
        val process: Process,
        val drain: Deferred<String>,
        val executor: java.util.concurrent.ExecutorService,
        val scope: CoroutineScope,
    )

    // Admission state, guarded by [admissionMutex]. `inFlight` holds one token per admitted
    // operation (with its serial lane; null for serial-less commands such as `adb devices`) from
    // before process start through proven reap; a reap-uncertain operation keeps its token by
    // moving it to `residuals` until its drain completes and its process is dead. Every token is
    // a monotonic id released exactly once by its owner, so a stale completion can never free a
    // newer holder (no ABA): prune/remove match by token, never by emptiness or index.
    private var nextAdmissionId = 0L
    private data class Admission(val serial: String?, val probe: Boolean)

    // Only specific, read-only attachment commands opt in, never their enclosing operation
    // (which may also wake the device, install packages or recover a stale session).
    private object AttachmentRead : CoroutineContext.Element, CoroutineContext.Key<AttachmentRead> {
        override val key: CoroutineContext.Key<*> get() = this
    }

    private val inFlight = HashMap<Long, Admission>()
    private val reapResiduals = LinkedHashMap<Long, ReapResidual>()

    /** Completed and replaced (under [admissionMutex]) whenever an in-flight token is released
     * or becomes a residual, so a waiter that saw a full lane suspends instead of polling. A
     * waiter captures it in the same critical section that saw the lane full: no lost wake-up. */
    private var admissionChanged = CompletableDeferred<Unit>()

    private fun signalAdmissionChanged() {
        admissionChanged.complete(Unit)
        admissionChanged = CompletableDeferred()
    }

    /** Admitted-but-unproven operations plus unresolved residuals; zero means no lane is
     * gated. A read-only snapshot for diagnostics and tests. */
    internal suspend fun admittedTokenCount(): Int =
        admissionMutex.withLock {
            pruneCompletedResiduals()
            inFlight.size + reapResiduals.size
        }

    private fun serialOf(command: List<String>): String? = if (command.size >= 3 && command[1] == "-s") command[2] else null

    /** Removes only the residuals whose own drain completed and whose own process is dead. */
    private fun pruneCompletedResiduals() {
        val it = reapResiduals.iterator()
        while (it.hasNext()) {
            val residual = it.next().value
            if (residual.drain.isCompleted && !residual.process.isAlive) {
                runCatching { residual.scope.cancel() }
                residual.executor.shutdownNow()
                it.remove()
            }
        }
    }

    /**
     * Linearized admission: the gate check and the token reservation are one mutex step, so
     * concurrent callers can never both observe a free slot and both start. Capacity is per
     * serial lane (exclusive except for two independent attachment reads) under a global cap ([ADB_GLOBAL_PERMITS]) that
     * counts in-flight and residual tokens alike, so abandoned processes/drains stay bounded.
     *
     * A residual in the caller's own lane rejects immediately with [AdbRunnerGatedException]
     * (temporary, non-poisoning: the residual may live long, so waiting would hang), as does a
     * global cap held entirely by residuals. A slot held by a live in-flight operation waits
     * cancellably for its release or conversion and re-checks, so a queued caller cancelled
     * before admission never starts a process; once the holder's reap leaves a residual,
     * waiters in that lane observe it and reject rather than pile on.
     */
    private suspend fun admit(attemptSerial: String?): Long {
        val probe = attemptSerial != null && currentCoroutineContext()[AttachmentRead] != null
        while (true) {
            val changed =
                admissionMutex.withLock {
                    pruneCompletedResiduals()
                    reapResiduals.values.firstOrNull { it.serial == attemptSerial }?.let { throw gated(attemptSerial, it) }
                    val lane = inFlight.values.filter { it.serial == attemptSerial }
                    val capacity = if (probe && lane.all { it.probe }) 2 else ADB_PERMITS_PER_SERIAL
                    val laneBusy = lane.size >= capacity
                    val globalBusy = inFlight.size + reapResiduals.size >= ADB_GLOBAL_PERMITS
                    if (!laneBusy && !globalBusy) {
                        val token = nextAdmissionId++
                        inFlight[token] = Admission(attemptSerial, probe)
                        return token
                    }
                    if (!laneBusy && inFlight.isEmpty()) throw gated(attemptSerial, reapResiduals.values.first())
                    admissionChanged
                }
            // A slot is held by a live in-flight operation, not a residual: suspend until some
            // holder releases or converts, then re-check. Cancellation propagates before start.
            currentCoroutineContext().ensureActive()
            hooks.onAdmissionWait()
            changed.await()
        }
    }

    private fun gated(
        attemptSerial: String?,
        blocking: ReapResidual,
    ) = AdbRunnerGatedException(
        "ADB runner gated by unreaped drain (${blocking.command.joinToString(" ")}" +
            " on ${blocking.serial ?: "no serial"}); refusing start for ${attemptSerial ?: "no serial"}",
        attemptSerial,
        blocking.serial,
        blocking.command,
    )

    /**
     * Releases one exact admission token. Runs NonCancellable: the caller is typically already
     * cancelled (local timeout or enclosing deadline) when reap finishes, and a cancellable lock
     * here would skip the decrement, leak the token, and mask the original failure with a
     * bookkeeping [CancellationException]. Never throws, so the primary failure propagates intact.
     */
    private suspend fun releaseAdmission(token: Long) {
        withContext(NonCancellable) {
            hooks.beforeAdmissionBookkeeping()
            admissionMutex.withLock {
                inFlight.remove(token)
                signalAdmissionChanged()
            }
        }
    }

    /**
     * Atomically moves one exact token from admitted to residual. Runs NonCancellable for the
     * same reason as [releaseAdmission]: the transfer must land before any release, even under
     * an already-cancelled caller, so the uncertain operation gates the runner until its own
     * process/drain resolves instead of leaking its permit or masking the reap exception.
     */
    private suspend fun transferToResidual(
        token: Long,
        serial: String?,
        command: List<String>,
        process: Process,
        drain: Deferred<String>,
        executor: java.util.concurrent.ExecutorService,
        scope: CoroutineScope,
    ) {
        withContext(NonCancellable) {
            hooks.beforeAdmissionBookkeeping()
            admissionMutex.withLock {
                inFlight.remove(token)
                reapResiduals[token] = ReapResidual(token, serial, command, process, drain, executor, scope)
                signalAdmissionChanged()
            }
        }
    }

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
            runAdbProcess(
                listOf(executable, "-s", serial) + arguments,
                timeoutMs,
            ) { "ADB command timed out for $serial: ${arguments.joinToString(" ")}" }
        return Result(exitCode, output.trim())
    }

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
            runAdbProcess(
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

    internal suspend fun emulatorCommand(serial: String, mutation: Boolean, vararg arguments: String): String {
        require(arguments.all { part -> part.none { it == '\n' || it == '\r' || it == '\u0000' } })
        if (!localEmulatorSerial(serial)) throw EmulatorUnavailableException("$serial is not a local SDK emulator")
        val result =
            try {
                if (mutation) {
                    val process = currentCoroutineContext()[EmulatorProcess]?.takeIf { it.serial == serial }
                    val (exit, output) =
                        runAdbProcess(
                            listOf(executable, "-s", serial, "emu") + arguments,
                            timeoutMs = 5_000,
                            completeAfterDispatch = true,
                            beforeProcessStart = { process?.verifyLive() },
                        ) { "Emulator console command timed out for $serial" }
                    Result(exit, output.trim())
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

    internal open suspend fun emulatorAvdName(serial: String): String {
        requireLocalAdb()
        if (!localEmulatorSerial(serial)) throw EmulatorUnavailableException("$serial is not a local SDK emulator")
        val guest = exec(serial, "shell", "getprop", "ro.boot.qemu.avd_name", timeoutMs = 5_000)
        if (!emulatorName.matches(guest) || emulatorCommand(serial, false, "avd", "name") != guest) {
            throw EmulatorUnavailableException("Cannot match $serial to a local SDK emulator console")
        }
        return guest
    }

    /** The host identity changes when a Quick Boot snapshot is loaded in another process. */
    internal open suspend fun emulatorInstance(serial: String): String {
        emulatorAvdName(serial)
        val discovery = emulatorCommand(serial, false, "avd", "discoverypath")
        val fileName = Path.of(discovery).fileName?.toString().orEmpty()
        val pid = Regex("pid_([0-9]+)\\.ini").matchEntire(fileName)?.groupValues?.get(1)?.toLongOrNull()
            ?: throw EmulatorUnavailableException("Cannot identify the emulator process on $serial")
        return hostEmulatorInstance(pid) ?: throw EmulatorUnavailableException("Cannot verify the emulator process on $serial")
    }

    internal suspend fun emulatorHardware(serial: String): Path {
        val directory = Path.of(emulatorCommand(serial, false, "avd", "path"))
        if (!directory.isAbsolute) throw EmulatorUnavailableException("Cannot determine the running AVD directory on $serial")
        return directory.resolve("hardware-qemu.ini")
    }

    internal open suspend fun emulatorReady(serial: String, avd: String): Boolean {
        if (serial !in devices(3_000)) return false
        if (exec(serial, "shell", "getprop", "sys.boot_completed", timeoutMs = 3_000) != "1") return false
        if (emulatorAvdName(serial) != avd) throw EmulatorUnavailableException("Unexpected AVD at $serial")
        val manager = execResult(serial, "shell", "cmd", "package", "path", "android", timeoutMs = 3_000)
        return manager.exitCode == 0 && manager.output.startsWith("package:")
    }

    internal suspend fun emulatorNetwork(serial: String): EmulatorNetworkState =
        EmulatorNetworkState.parse(serial, emulatorCommand(serial, false, "network", "status"))

    private suspend fun readEmulatorState(serial: String, control: String): String? =
        when {
            control == "speed" -> {
                val radio = exec(serial, "shell", "getprop", "gsm.network.type", timeoutMs = 5_000)
                "${emulatorNetwork(serial).speed}|$radio"
            }
            control == "latency" -> emulatorNetwork(serial).latency
            control == "capacity" ->
                emulatorCommand(serial, false, "power", "display").lineSequence()
                    .firstOrNull { it.startsWith("capacity: ") }?.substringAfter(": ")?.toIntOrNull()?.toString()
                    ?: throw EmulatorUnavailableException("Unreadable emulator battery capacity on $serial")
            control == "ac" ->
                when (emulatorCommand(serial, false, "power", "display").lineSequence().firstOrNull { it.startsWith("AC: ") }) {
                    "AC: online" -> "on"
                    "AC: offline" -> "off"
                    else -> throw EmulatorUnavailableException("Unreadable emulator AC state on $serial")
                }
            control.startsWith("sensor/") -> {
                val name = control.substringAfter('/')
                val reading = emulatorCommand(serial, false, "sensor", "get", name)
                val value = reading.removePrefix("$name = ")
                if (reading == value || value.split(':').any { it.toDoubleOrNull()?.isFinite() != true }) {
                    throw EmulatorUnavailableException("Unreadable emulator sensor $name on $serial")
                }
                value
            }
            control.startsWith("call/") -> {
                val number = control.substringAfter('/')
                val pattern = Regex("(?m)^(inbound from|outbound to)\\s+${Regex.escape(number)}\\s*:")
                val listed = pattern.containsMatchIn(emulatorCommand(serial, false, "gsm", "list"))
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

    private suspend fun writeEmulatorState(serial: String, control: String, value: String?, restoring: Boolean = false) {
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
                emulatorCommand(serial, true, "network", "speed", speed)
            }
            control == "latency" -> emulatorCommand(serial, true, "network", "delay", checkNotNull(value))
            control == "capacity" -> emulatorCommand(serial, true, "power", "capacity", checkNotNull(value))
            control == "ac" -> emulatorCommand(serial, true, "power", "ac", checkNotNull(value))
            control.startsWith("sensor/") -> emulatorCommand(serial, true, "sensor", "set", control.substringAfter('/'), checkNotNull(value))
            control.startsWith("poster/") -> {
                val (_, slot, id) = control.split('/')
                check(value == null)
                val directory = emulatorPosterDirectory(java.util.UUID.fromString(id))
                emulatorCommand(serial, true, "virtualscene-image", slot)
                if (Files.exists(directory)) {
                    withContext(Dispatchers.IO) {
                        Files.newDirectoryStream(directory).use { files -> files.forEach { Files.deleteIfExists(it) } }
                        Files.deleteIfExists(directory)
                    }
                }
            }
            control.startsWith("call/") -> {
                check(value == null)
                if (readEmulatorState(serial, control) != null) {
                    emulatorCommand(serial, true, "gsm", "cancel", control.substringAfter('/'))
                    withTimeoutOrNull(2_000) {
                        while (readEmulatorState(serial, control) != null) delay(125)
                    }
                }
            }
            control == "finger" -> emulatorCommand(serial, true, "finger", "remove")
            else -> error("Unknown emulator control")
        }
    }

    internal suspend fun startEmulatorAdbServer(port: Int) {
        // An explicit local port lets adb start the server even when ADB_SERVER_SOCKET uses
        // a loopback address that adb treats as a remote (non-startable) endpoint.
        val args = listOf("-P", port.toString(), "start-server")
        val (exit, output) = runAdbProcess(listOf(executable) + args, 5_000) { "Starting local ADB timed out" }
        if (exit != 0) throw AdbCommandException(null, args, exit, output)
        deviceStates(5_000)
    }

    /** Serials of devices currently in the `device` state (not offline/unauthorized). */
    open suspend fun devices(timeoutMs: Long = 10_000): List<String> =
        deviceStates(timeoutMs).filter { it.state == AdbDeviceState.ONLINE }.map { it.serial }

    /** Every device `adb devices` lists, whatever its state, so a caller can tell an unplugged
     * device from one that waits for USB authorization or has gone offline. */
    open suspend fun deviceStates(timeoutMs: Long = 10_000): List<AdbDevice> {
        val (exitCode, text) =
            runAdbProcess(listOf(executable, "devices"), timeoutMs) { "adb devices timed out" }
        if (exitCode != 0) throw AdbCommandException(null, listOf("devices"), exitCode, text)
        return parseAdbDevices(text)
    }

    /**
     * Runs one process with a locally owned deadline and reaps it in all outcomes. The local
     * timeout is a null, never an exception: an outer cancellation propagates as cancellation
     * instead of being converted into the timeout's [AdbTimeoutException].
     *
     * Admission holds one token of its serial lane ([ADB_PERMITS_PER_SERIAL], within
     * [ADB_GLOBAL_PERMITS]) from before process start through proven reap. The empty-gate check and the reservation are one mutex step, so concurrent starters
     * can never both observe an empty gate; a caller rejected here never started a process and
     * gets the temporary [AdbRunnerGatedException], never the uncertain [AdbReapUncertainException].
     * The output drain lives in a locally owned scope on a dedicated daemon thread, never as a
     * child of the caller's scope: a drain that ignores cancellation and stream closure (a
     * blocking read) therefore cannot structurally block return after [ADB_REAP_TIMEOUT_MS].
     * When process or drain death cannot be proven within the bound, this throws
     * [AdbReapUncertainException] (with any in-flight failure suppressed into it) so the caller
     * quarantines instead of trusting unproven cleanup. The uncertain operation keeps its token as
     * a residual until its own drain completes and its own process is dead, so sequential calls cannot pile up
     * abandoned drains; the executor is shut down on every path and its thread is a daemon, so
     * even the one gated drain cannot hold the JVM open.
     */
    private suspend fun runAdbProcess(
        command: List<String>,
        timeoutMs: Long,
        input: ByteArray? = null,
        completeAfterDispatch: Boolean = false,
        beforeProcessStart: (() -> Unit)? = null,
        outputLimit: Int? = null,
        diagnosticCommand: List<String> = command,
        timeoutMessage: () -> String,
    ): Pair<Int, String> {
        val attemptSerial = serialOf(command)
        val token = admit(attemptSerial)
        var transferred = false
        lateinit var process: Process
        // Install cleanup ownership before returning to the caller's cancellable context. A
        // cancellation while start() is returning cannot discard an already-created child.
        try {
            val caller = currentCoroutineContext()
            withContext(NonCancellable) {
                process = withContext(Dispatchers.IO) {
                    beforeProcessStart?.invoke()
                    caller.ensureActive()
                    processStarter.start(command)
                }
            }
        } catch (error: Throwable) {
            releaseAdmission(token)
            throw error
        }
        val drainExecutor =
            Executors.newSingleThreadExecutor { task ->
                Thread(task, "adb-output-drain").apply { isDaemon = true }
            }
        val drainScope = CoroutineScope(SupervisorJob() + drainExecutor.asCoroutineDispatcher())
        val drain =
            drainScope.async {
                if (input != null) process.outputStream.use { it.write(input) }
                process.inputStream.bufferedReader().use { reader ->
                    if (outputLimit == null) {
                        reader.readText()
                    } else {
                        val output = StringBuilder()
                        val buffer = CharArray(8192)
                        var overflow = false
                        while (true) {
                            val count = reader.read(buffer)
                            if (count < 0) break
                            if (!overflow && output.length + count <= outputLimit) {
                                output.append(buffer, 0, count)
                            } else {
                                overflow = true
                            }
                        }
                        if (overflow) throw AndroidSystemException("Android system command exceeded the output limit")
                        output.toString()
                    }
                }
            }
        try {
            var primary: Throwable? = null
            var outcome: Pair<Int, String>? = null
            suspend fun awaitResult() {
                currentCoroutineContext().ensureActive()
                // `Process.waitFor` is not cancellable, so the deadline is a polling loop.
                val exited =
                    withTimeoutOrNull(timeoutMs) {
                        while (process.isAlive) delay(10)
                        true
                    }
                if (exited != true) throw AdbTimeoutException(serialOf(command), diagnosticCommand, timeoutMessage())
                withContext(Dispatchers.IO) { process.waitFor(5, TimeUnit.SECONDS) }
                val text =
                    try {
                        withTimeoutOrNull(5_000) { drain.await() }
                            ?: throw AdbTimeoutException(serialOf(command), diagnosticCommand, "ADB output drain timed out: ${diagnosticCommand.joinToString(" ")}")
                    } catch (error: java.io.IOException) {
                        if (outputLimit != null) throw AndroidSystemException("Android system command output was lost")
                        throw error
                    }
                outcome = process.exitValue() to text
            }
            try {
                if (completeAfterDispatch) {
                    withContext(NonCancellable) { awaitResult() }
                } else {
                    awaitResult()
                }
            } catch (error: Throwable) {
                primary = error
            }
            try {
                reap(diagnosticCommand, process, drain, primary)
            } catch (reapError: AdbReapUncertainException) {
                primary?.let(reapError::addSuppressed)
                transferToResidual(token, serialOf(command), diagnosticCommand, process, drain, drainExecutor, drainScope)
                transferred = true
                throw reapError
            } catch (reapError: Throwable) {
                primary?.let(reapError::addSuppressed)
                throw reapError
            }
            primary?.let { throw it }
            currentCoroutineContext().ensureActive()
            check(outcome != null) { "ADB process produced neither output nor failure" }
            return checkNotNull(outcome)
        } finally {
            drainScope.cancel()
            drainExecutor.shutdownNow()
            if (!transferred) releaseAdmission(token)
        }
    }

    /** Destroys a child that may still be alive (local timeout or caller cancellation), closes
     * its streams to unblock the drain, and reaps both within one aggregate [ADB_REAP_TIMEOUT_MS]
     * deadline shared by the drain join and the process wait/destroy. Never waits beyond the bound:
     * when process or drain death cannot be proven, throws [AdbReapUncertainException] so the
     * caller quarantines instead of trusting unproven cleanup. The in-flight failure rides in the
     * message (cancellation machinery may drop the suppressed chain on delivery) as well as
     * suppressed. */
    private suspend fun reap(
        command: List<String>,
        process: Process,
        drain: Deferred<String>,
        primary: Throwable?,
    ) {
        runCatching { if (process.isAlive) process.destroy() }
        closeProcessStreams(process)
        drain.cancel()
        val deadlineNanos = System.nanoTime() + ADB_REAP_TIMEOUT_MS * 1_000_000L

        fun remainingMs(): Long = ((deadlineNanos - System.nanoTime()) / 1_000_000L).coerceAtLeast(0L)
        withContext(NonCancellable) {
            withTimeoutOrNull(remainingMs()) { drain.join() }
            if (process.isAlive) {
                runCatching { process.destroyForcibly() }
                val remaining = remainingMs()
                if (remaining > 0) {
                    withContext(Dispatchers.IO) {
                        runCatching { process.waitFor(remaining, TimeUnit.MILLISECONDS) }
                    }
                }
            }
        }
        if (drain.isCompleted && !process.isAlive) return
        val inFlight = primary?.let { "; in-flight failure: $it" } ?: ""
        throw AdbReapUncertainException(
            "ADB process or output drain survived bounded reap " +
                "(${ADB_REAP_TIMEOUT_MS}ms): ${command.joinToString(" ")} " +
                "(processAlive=${process.isAlive}, drainDone=${drain.isCompleted})$inFlight",
            command,
            serialOf(command),
            primary,
        )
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

    /**
     * Captures the two system settings Android uses for default-display sensor rotation. A
     * setting the device has never written reads as `null` and is captured as absent.
     */
    open suspend fun rotationState(serial: String): RotationState {
        suspend fun read(
            name: String,
            range: IntRange,
        ): Int? {
            val output = exec(serial, "shell", "settings", "get", "system", name).trim()
            if (output == "null") return null
            return output.toIntOrNull()?.takeIf { it in range }
                ?: throw AdbCommandException(
                    serial,
                    listOf("shell", "settings", "get", "system", name),
                    null,
                    output,
                    "Invalid $name value on $serial: $output",
                )
        }
        return RotationState(
            accelerometerRotation = read("accelerometer_rotation", 0..1),
            userRotation = read("user_rotation", 0..3),
        )
    }

    /**
     * Restores a captured rotation state and reads it back. The numeric rotation is written while
     * the sensor is locked, then the original lock; an absent setting is deleted again.
     */
    open suspend fun restoreRotationState(
        serial: String,
        state: RotationState,
    ) {
        suspend fun write(
            name: String,
            value: Int?,
        ) {
            if (value == null) {
                exec(serial, "shell", "settings", "delete", "system", name)
            } else {
                exec(serial, "shell", "settings", "put", "system", name, value.toString())
            }
        }
        exec(serial, "shell", "settings", "put", "system", "accelerometer_rotation", "0")
        write("user_rotation", state.userRotation)
        write("accelerometer_rotation", state.accelerometerRotation)
        val observed = rotationState(serial)
        if (observed != state) {
            throw AdbCommandException(
                serial,
                listOf("shell", "settings", "put", "system", "accelerometer_rotation/user_rotation"),
                null,
                "observed=$observed expected=$state",
                "Rotation state restoration did not take effect on $serial",
            )
        }
    }

    /** The device clock in whole seconds since the epoch (`date +%s`), for [logcat]'s `since`. */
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

    /**
     * `logcat -d -v threadtime` of [buffers] (`main`, `system`, `crash`, `events`, …), from
     * [sinceEpochSeconds] on the device clock (the whole buffers when null), limited to [tags]
     * when given. The buffers are ring buffers: what scrolled out before the call is gone.
     */
    open suspend fun logcat(
        serial: String,
        buffers: List<String>,
        sinceEpochSeconds: Long?,
        tags: List<String> = emptyList(),
    ): String {
        val arguments =
            buildList {
                add("logcat")
                add("-d")
                addAll(listOf("-v", "threadtime"))
                buffers.forEach { addAll(listOf("-b", it)) }
                sinceEpochSeconds?.let { addAll(listOf("-T", "$it.000")) }
                if (tags.isNotEmpty()) {
                    add("-s")
                    addAll(tags)
                }
            }
        return exec(serial, *arguments.toTypedArray(), timeoutMs = 30_000)
    }

    /**
     * A long-lived `logcat` of the main, system and crash buffers that prints new lines as the
     * device logs them, each with its epoch time and uid (see [parseLogcatLine]). It starts at
     * [since] on the device clock (`seconds.millis`), or at the next line when null. The caller
     * reads its output and destroys it; it takes no slot of the serial's command lane.
     */
    open fun startLogcat(
        serial: String,
        since: String?,
    ): Process =
        processStarter.start(
            listOf(executable, "-s", serial, "logcat") +
                LOGCAT_STREAM_FORMAT +
                listOf("-b", "main", "-b", "system", "-b", "crash", "-T", since ?: "1"),
        )

    /**
     * A long-lived `adb shell` loop that reads one performance [source] of [packageName]'s main
     * process [iterations] times, sleeping [intervalMs] after each read, and prints each read
     * between `@@TAP <n> [pid]` and `@@TAP-END <n>` lines ([PerformanceSampler]). Outside ADB
     * admission, like logcat: it runs for a whole capture. The loop only reads (dumpsys, /proc) and
     * ends by itself after its iterations; the caller reads its output and destroys it.
     */
    open fun startPerformanceLoop(
        serial: String,
        packageName: String,
        source: PerformanceLoop,
        intervalMs: Long,
        iterations: Long,
    ): Process {
        require(ANDROID_PACKAGE_NAME.matches(packageName)) { "Not a package name: $packageName" }
        require(intervalMs > 0 && iterations > 0) { "intervalMs and iterations must be positive" }
        val read =
            when (source) {
                PerformanceLoop.FRAMES -> "echo \"@@TAP \$i\"; dumpsys gfxinfo $packageName framestats 2>&1"
                PerformanceLoop.MEMORY ->
                    "set -- \$(pidof $packageName); echo \"@@TAP \$i \$1\"; if [ -n \"\$1\" ]; then dumpsys meminfo \$1 2>&1; fi"
                PerformanceLoop.PROCESS ->
                    "set -- \$(pidof $packageName); echo \"@@TAP \$i \$1\"; " +
                        "if [ -n \"\$1\" ]; then cat /proc/\$1/stat /proc/\$1/status 2>&1; fi"
            }
        val seconds = "%d.%03d".format(intervalMs / 1_000, intervalMs % 1_000)
        // The process loop first reports the kernel's USER_HZ (the unit of /proc/<pid>/stat CPU times).
        val prefix = if (source == PerformanceLoop.PROCESS) "echo \"@@TAP-HZ \$(getconf CLK_TCK 2>/dev/null)\"; " else ""
        val script = prefix + "i=0; while [ \$i -lt $iterations ]; do $read; echo \"@@TAP-END \$i\"; i=\$((i+1)); sleep $seconds; done"
        return processStarter.start(listOf(executable, "-s", serial, "shell", script))
    }

    /**
     * A long-lived `adb shell` running `perfetto --txt -c - -o -` with [configText] as its config:
     * the trace comes on the process's stdout (no PTY, so the bytes arrive unchanged) and
     * perfetto's log on its stderr, after the shell's `@@TAP-PID <pid>` (exec keeps the pid, so
     * it is perfetto's). The config is written to the `adb shell`'s stdin, which then closes, as
     * Perfetto documents: a here-document would not do, because the shell keeps it in a temporary
     * file that SELinux does not let perfetto read (it reports an empty config). Outside ADB
     * admission: it runs for the whole trace. Perfetto ends by itself at the config's
     * `duration_ms`, or on SIGTERM ([signal]), writing the trace either way.
     */
    open fun startPerfetto(
        serial: String,
        configText: String,
    ): Process {
        val script = "echo \"@@TAP-PID $$\" >&2; exec perfetto --txt -c - -o -"
        val process = processStarter.startSeparated(listOf(executable, "-s", serial, "shell", script))
        try {
            process.outputStream.use { it.write(configText.toByteArray(Charsets.UTF_8)) }
        } catch (_: IOException) {
            // adb exited before reading the config: perfetto never starts, and the caller reports
            // the process's output and exit instead.
        }
        return process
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

    /** One `dumpsys gfxinfo <package> framestats`, through the serial's command lane. */
    open suspend fun gfxinfoFramestats(
        serial: String,
        packageName: String,
    ): String = exec(serial, "shell", "dumpsys", "gfxinfo", shellQuote(packageName), "framestats", timeoutMs = 10_000)

    /**
     * The display's refresh period in nanoseconds: the first line of `dumpsys SurfaceFlinger
     * --latency` (without a layer it prints only that). Null when it prints no number.
     */
    open suspend fun refreshPeriodNs(serial: String): Long? =
        exec(serial, "shell", "dumpsys", "SurfaceFlinger", "--latency", timeoutMs = 10_000)
            .lineSequence()
            .firstOrNull()
            ?.trim()
            ?.toLongOrNull()
            ?.takeIf { it > 0 }

    /**
     * The activity manager's lines from the system and main buffers, timed on the device's
     * CLOCK_MONOTONIC (`logcat -d -v monotonic`), for [LaunchReportParser].
     */
    open suspend fun launchLog(serial: String): String =
        exec(
            serial, "shell", "logcat", "-d", "-b", "system,main", "-v", "monotonic",
            "-s", "ActivityTaskManager:I", "ActivityManager:I",
            timeoutMs = 10_000,
        )

    /**
     * `am dumpheap [-g] <pid> <path>`: the activity manager opens [path] and the app writes its
     * Java heap into it; from Android 10 the command returns once the dump is written. The output
     * (an exception such as "Process not debuggable" included) is returned whatever the exit code.
     */
    open suspend fun dumpHeap(
        serial: String,
        pid: Int,
        path: String,
        collectGarbage: Boolean,
    ): Result {
        require(HEAP_DUMP_OUTPUT.matches(path)) { "Not a Tap heap dump path: $path" }
        require(pid > 0) { "Bad pid $pid" }
        val gc = if (collectGarbage) listOf("-g") else emptyList()
        return execResult(serial, "shell", "am", "dumpheap", *gc.toTypedArray(), pid.toString(), path, timeoutMs = 180_000)
    }

    /**
     * A long-lived `adb shell` running `simpleperf record --app [packageName]` into [path]:
     * simpleperf's log on stderr after the shell's `@@TAP-PID <pid>` (exec keeps the pid, so a
     * SIGINT to it ends the recording and writes the file), and `STARTED` on stdout once it records
     * (`--start_profiling_fd 1`). It ends by itself after [maxSeconds] or at 512 MiB of samples.
     * Outside ADB admission: it runs for the whole profile.
     */
    open fun startSimpleperf(
        serial: String,
        packageName: String,
        path: String,
        event: String,
        frequencyHz: Int,
        callGraph: List<String>,
        maxSeconds: Int,
    ): Process {
        require(APP_PROFILE_OUTPUT.matches(path)) { "Not a Tap app profile path: $path" }
        require(ANDROID_PACKAGE_NAME.matches(packageName)) { "Bad package $packageName" }
        require(Regex("[a-z][a-z0-9_:.-]*").matches(event)) { "Bad perf event $event" }
        require(callGraph.all { it in setOf("--call-graph", "dwarf", "fp") }) { "Bad call graph $callGraph" }
        val record =
            listOf("simpleperf", "record", "--app", packageName, "-e", event, "-f", frequencyHz.toString()) + callGraph +
                listOf("--duration", maxSeconds.toString(), "--size-limit", "512M", "--start_profiling_fd", "1", "-o", path)
        val script = "echo \"@@TAP-PID $$\" >&2; exec " + record.joinToString(" ")
        return processStarter.startSeparated(listOf(executable, "-s", serial, "shell", script))
    }

    /**
     * `am profile start [--sampling <us> | --streaming] <pid> <path>`: ART's method tracer in
     * the app, sampling every [samplingIntervalUs], or with null every method call, streamed to
     * the file. The activity manager opens [path] as the shell. Output returned whatever the exit.
     */
    open suspend fun startMethodTrace(
        serial: String,
        pid: Int,
        path: String,
        samplingIntervalUs: Int?,
    ): Result {
        require(APP_PROFILE_OUTPUT.matches(path)) { "Not a Tap app profile path: $path" }
        require(pid > 0) { "Bad pid $pid" }
        val mode = samplingIntervalUs?.let { listOf("--sampling", it.toString()) } ?: listOf("--streaming")
        return execResult(serial, "shell", "am", "profile", "start", *mode.toTypedArray(), pid.toString(), path, timeoutMs = 30_000)
    }

    /** `am profile stop <pid>`; ART writes the trace after it returns. */
    open suspend fun stopMethodTrace(
        serial: String,
        pid: Int,
    ): Result {
        require(pid > 0) { "Bad pid $pid" }
        return execResult(serial, "shell", "am", "profile", "stop", pid.toString(), timeoutMs = 30_000)
    }

    /** Logs [message] under [tag] at info priority on the device's main buffer (`log -t`). */
    open suspend fun logLine(
        serial: String,
        tag: String,
        message: String,
    ) {
        exec(serial, "shell", "log", "-t", shellQuote(tag), shellQuote(message), timeoutMs = 10_000)
    }

    /** The Linux uid of every installed package (`pm list packages -U`). */
    open suspend fun packageUids(serial: String): Map<String, Int> =
        exec(serial, "shell", "pm", "list", "packages", "-U", timeoutMs = 20_000)
            .lineSequence()
            .mapNotNull { PACKAGE_UID.matchEntire(it.trim()) }
            .associate { it.groupValues[1] to it.groupValues[2].toInt() }

    /**
     * `logcat -d -v epoch` of [buffers] limited to [tags], from [sinceEpochMs] on the device clock
     * (the whole buffers when null). Lines start with the device time in seconds and milliseconds.
     */
    open suspend fun logcatEpoch(
        serial: String,
        buffers: List<String>,
        sinceEpochMs: Long?,
        tags: List<String>,
    ): String = exec(serial, *epochLogcatArguments(buffers, sinceEpochMs, tags, dump = true).toTypedArray(), timeoutMs = 30_000)

    /**
     * A long-lived `logcat -v epoch` child following [buffers] limited to [tags] from [sinceEpochMs]
     * (the whole buffers when null), stderr merged. Outside ADB admission, like the video server:
     * it runs for an attachment's lifetime. The caller reads its output and destroys it.
     */
    open fun startLogcatEpoch(
        serial: String,
        buffers: List<String>,
        sinceEpochMs: Long?,
        tags: List<String>,
    ): Process = processStarter.start(listOf(executable, "-s", serial) + epochLogcatArguments(buffers, sinceEpochMs, tags, dump = false))

    private fun epochLogcatArguments(
        buffers: List<String>,
        sinceEpochMs: Long?,
        tags: List<String>,
        dump: Boolean,
    ): List<String> =
        buildList {
            add("logcat")
            if (dump) add("-d")
            addAll(listOf("-v", "epoch"))
            buffers.forEach { addAll(listOf("-b", it)) }
            sinceEpochMs?.let { addAll(listOf("-T", "%d.%03d".format(it / 1000, it % 1000))) }
            add("-s")
            addAll(tags)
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

    /**
     * Reads one piece of device state by its [StateKey] id: a `settings` value (null when the
     * device never wrote it), the night mode, the display density override (null = none) or an
     * app's own locales (comma-separated BCP-47 tags, empty = it follows the system), the
     * device's locales (comma-separated BCP-47 tags), or a
     * radio switch as `1`/`0` (null when the device has no such setting, e.g. no telephony).
     */
    open suspend fun readState(
        serial: String,
        key: String,
    ): String? =
        when (val parsed = StateKey.parse(key)) {
            is StateKey.Emulator -> readEmulatorState(serial, parsed.control)
            StateKey.AndroidBattery ->
                if (AndroidBatteryState.parse(androidRead(serial, "dumpsys", "battery")).simulated) "simulated" else "live"
            StateKey.ForcedDoze ->
                when (androidRead(serial, "cmd", "deviceidle", "get", "force")) {
                    "false" -> "automatic"
                    "true" -> when (androidRead(serial, "cmd", "deviceidle", "get", "deep")) {
                        "IDLE", "IDLE_MAINTENANCE" -> "deep"
                        else -> "other"
                    }
                    else -> throw AndroidSystemException("Android did not report its Doze force state")
                }
            is StateKey.AppStandby -> androidRead(
                serial, "am", "get-standby-bucket", "--user", parsed.user.toString(), parsed.packageName,
            ).toIntOrNull()?.takeIf { it in 0..50 }?.toString()
                ?: throw AndroidSystemException("Android did not report a standby bucket")

            is StateKey.Setting -> {
                exec(serial, "shell", "settings", "get", parsed.namespace, parsed.name).trim().takeUnless { it == "null" }
            }

            StateKey.NightMode -> {
                val output = exec(serial, "shell", "cmd", "uimode", "night").trim()
                output.removePrefix("Night mode: ").takeIf { it != output && it.isNotBlank() }
                    ?: throw AdbCommandException(
                        serial,
                        listOf("shell", "cmd", "uimode", "night"),
                        null,
                        output,
                        "Unreadable night mode on $serial: $output",
                    )
            }

            StateKey.Density -> {
                val output = exec(serial, "shell", "wm", "density")
                if (!output.contains("Physical density:")) {
                    throw AdbCommandException(
                        serial,
                        listOf("shell", "wm", "density"),
                        null,
                        output,
                        "Unreadable density on $serial: $output",
                    )
                }
                output.lineSequence().firstNotNullOfOrNull { line ->
                    line
                        .trim()
                        .removePrefix("Override density:")
                        .takeIf { it != line.trim() }
                        ?.trim()
                }
            }

            is StateKey.Network -> {
                val raw = exec(serial, "shell", "settings", "get", "global", parsed.setting).trim().takeUnless { it == "null" }
                when (parsed) {
                    // wifi_on: 1 on, 2 on while airplane mode is on, 3 off by airplane mode (back on with it), 0 off.
                    StateKey.Network.WIFI -> raw?.let { if (it == "1" || it == "2") "1" else "0" } ?: "0"

                    StateKey.Network.AIRPLANE -> if (raw == "1") "1" else "0"

                    StateKey.Network.MOBILE_DATA -> raw
                }
            }

            StateKey.SystemLocales -> {
                // A device whose locale was never changed has no system_locales: the property
                // the system persists, then the build's default.
                exec(serial, "shell", "settings", "get", "system", "system_locales").trim().takeUnless { it == "null" || it.isEmpty() }
                    ?: exec(serial, "shell", "getprop", "persist.sys.locale").trim().takeUnless { it.isEmpty() }
                    ?: exec(serial, "shell", "getprop", "ro.product.locale").trim().takeUnless { it.isEmpty() }
                    ?: throw AdbCommandException(
                        serial,
                        listOf("shell", "getprop", "ro.product.locale"),
                        null,
                        "",
                        "No readable locale on $serial",
                    )
            }

            is StateKey.DeviceFile -> {
                fileInfo(serial, parsed.path)?.let { "present" }
            }

            is StateKey.Property -> {
                exec(serial, "shell", "getprop", parsed.name).trim().takeUnless { it.isEmpty() }
            }

            StateKey.MockLocationProviders -> {
                mockLocationProviders(serial).sorted().joinToString(",")
            }

            StateKey.DriverNotificationListener -> {
                if (DRIVER_NOTIFICATION_LISTENER in
                    approvedNotificationListeners(serial)
                ) {
                    "allowed"
                } else {
                    "disallowed"
                }
            }

            is StateKey.AppOp -> {
                val command = listOf("shell", "appops", "get", shellQuote(parsed.packageName), shellQuote(parsed.op))
                val output = exec(serial, *command.toTypedArray()).trim()
                // "MOCK_LOCATION: allow; time=…", or "No operations." when the op is at its default.
                if (output.startsWith("No operations")) {
                    "default"
                } else {
                    output.lineSequence().firstNotNullOfOrNull { line ->
                        Regex("^[A-Za-z_:]+: (\\w+)").find(line.trim())?.groupValues?.get(1)
                    }
                        ?: throw AdbCommandException(
                            serial,
                            command,
                            null,
                            output,
                            "Unreadable app-op ${parsed.op} of ${parsed.packageName} on $serial: $output",
                        )
                }
            }

            is StateKey.AppLocales -> {
                val command = listOf("shell", "cmd", "locale", "get-app-locales", shellQuote(parsed.packageName), "--user", "current")
                val output = exec(serial, *command.toTypedArray()).trim()
                // "Locales for <pkg> for user -2 are [fr-FR,en-US]"; an unknown package prints another line.
                val list = output.substringAfterLast(" are [", "").takeIf { output.endsWith("]") }?.removeSuffix("]")
                list
                    ?: throw AdbCommandException(
                        serial,
                        command,
                        null,
                        output,
                        "Unreadable locales of ${parsed.packageName} on $serial: $output",
                    )
            }
        }

    /**
     * Whether the device locks the day/night mode (`dumpsys uimode`: `mNightModeLocked=true`,
     * as Samsung's One UI does): `cmd uimode night` is then accepted and ignored.
     */
    open suspend fun nightModeLocked(serial: String): Boolean = "mNightModeLocked=true" in exec(serial, "shell", "dumpsys", "uimode")

    /**
     * Writes one piece of device state read by [readState]; null removes it (`settings delete`,
     * `wm density reset`). Radio switches are flipped through their services, never by writing
     * the setting, which would not move the radio.
     */
    open suspend fun writeState(
        serial: String,
        key: String,
        value: String?,
    ) {
        when (val parsed = StateKey.parse(key)) {
            is StateKey.Emulator -> writeEmulatorState(serial, parsed.control, value)
            StateKey.AndroidBattery -> {
                require(value == "live")
                androidMutation(serial, "battery reset", listOf("cmd", "battery", "reset"))
            }
            StateKey.ForcedDoze -> {
                val action = when (value) {
                    "automatic" -> listOf("unforce")
                    "deep" -> listOf("force-idle", "deep")
                    else -> throw AndroidSystemException("Unsupported saved Doze force mode")
                }
                val output = androidMutation(serial, "Doze", listOf("cmd", "deviceidle") + action)
                if (value == "deep" && output != "Now forced in to deep idle mode") {
                    throw AndroidSystemException("Android refused to force deep Doze")
                }
            }
            is StateKey.AppStandby -> {
                require(value?.toIntOrNull() in 0..50)
                androidMutation(
                    serial, "standby bucket",
                    listOf("am", "set-standby-bucket", "--user", parsed.user.toString(), parsed.packageName, checkNotNull(value)),
                )
            }

            is StateKey.Setting -> {
                if (value == null) {
                    StateKey.NEUTRAL_BEFORE_DELETE[key]?.let {
                        exec(
                            serial,
                            "shell",
                            "settings",
                            "put",
                            parsed.namespace,
                            parsed.name,
                            shellQuote(it),
                        )
                    }
                    exec(serial, "shell", "settings", "delete", parsed.namespace, parsed.name)
                } else {
                    exec(serial, "shell", "settings", "put", parsed.namespace, parsed.name, shellQuote(value))
                }
            }

            StateKey.NightMode -> {
                exec(serial, "shell", "cmd", "uimode", "night", shellQuote(requireNotNull(value) { "night mode needs a value" }))
            }

            StateKey.Density -> {
                exec(serial, "shell", "wm", "density", value?.let(::shellQuote) ?: "reset")
            }

            // Null: the device had no such switch to put back.
            is StateKey.Network -> {
                if (value != null) {
                    val verb = if (value == "1") "enable" else "disable"
                    when (parsed) {
                        StateKey.Network.AIRPLANE -> exec(serial, "shell", "cmd", "connectivity", "airplane-mode", verb)
                        StateKey.Network.WIFI -> exec(serial, "shell", "svc", "wifi", verb)
                        StateKey.Network.MOBILE_DATA -> exec(serial, "shell", "svc", "data", verb)
                    }
                }
            }

            StateKey.MockLocationProviders -> {
                val keep =
                    value
                        .orEmpty()
                        .split(',')
                        .filter(String::isNotEmpty)
                        .toSet()
                val remove = mockLocationProviders(serial) - keep
                if (remove.isNotEmpty()) removeTestProviders(serial, remove.sorted())
            }

            is StateKey.DeviceFile -> {
                // Only ever captured as absent: restoring removes what the session created.
                check(value == null) { "a device file can only be restored as absent, not $value" }
                exec(serial, "shell", "rm", "-f", shellQuote(parsed.path))
                if (parsed.media) {
                    scanMedia(serial, parsed.path)
                    // The Tap folder the media went into, when nothing else is left in it.
                    execResult(serial, "shell", "rmdir", shellQuote(parsed.path.substringBeforeLast('/')))
                }
            }

            is StateKey.Property -> {
                // An empty value is how getprop reports a property that was never set.
                exec(serial, "shell", "setprop", parsed.name, shellQuote(value ?: ""))
            }

            StateKey.DriverNotificationListener -> {
                val allow = value == "allowed"
                exec(
                    serial,
                    "shell",
                    "cmd",
                    "notification",
                    if (allow) "allow_listener" else "disallow_listener",
                    DRIVER_NOTIFICATION_LISTENER,
                )
                if (!allow) awaitDriverListenerUnbound(serial)
            }

            is StateKey.AppOp -> {
                exec(
                    serial,
                    "shell",
                    "appops",
                    "set",
                    shellQuote(parsed.packageName),
                    shellQuote(parsed.op),
                    shellQuote(value ?: "default"),
                )
            }

            StateKey.SystemLocales -> {
                writeSystemLocales(serial, requireNotNull(value) { "system locales need a value" })
            }

            is StateKey.AppLocales -> {
                val locales = if (value.isNullOrEmpty()) emptyList() else listOf("--locales", shellQuote(value))
                exec(
                    serial,
                    "shell",
                    "cmd",
                    "locale",
                    "set-app-locales",
                    shellQuote(parsed.packageName),
                    "--user",
                    "current",
                    *locales.toTypedArray(),
                )
            }
        }
    }

    /** A device file's type and size (`stat`), or null when nothing is at [path]. */
    open suspend fun fileInfo(
        serial: String,
        path: String,
    ): DeviceFileInfo? {
        val command = listOf("shell", "stat", "-c", "'%F|%s'", shellQuote(path))
        val result = execResult(serial, *command.toTypedArray())
        if (result.exitCode != 0) {
            if ("No such file" in result.output) return null
            throw AdbCommandException(serial, command, result.exitCode, result.output, "Unable to stat $path on $serial: ${result.output}")
        }
        val (type, size) =
            result.output
                .trim()
                .split('|')
                .takeIf { it.size == 2 }
                ?: throw AdbCommandException(serial, command, null, result.output, "Unreadable stat of $path on $serial: ${result.output}")
        return DeviceFileInfo(regular = type == "regular file" || type == "regular empty file", sizeBytes = size.toLongOrNull() ?: -1)
    }

    /** `mkdir -p` [path] on the device. */
    open suspend fun makeDirectories(
        serial: String,
        path: String,
    ) {
        exec(serial, "shell", "mkdir", "-p", shellQuote(path))
    }

    /** Whether [path] is a directory on the device. */
    open suspend fun isDirectory(
        serial: String,
        path: String,
    ): Boolean = execResult(serial, "shell", "test", "-d", shellQuote(path)).exitCode == 0

    /** Whether the shell user may read [path] (system files often are not, on OEM builds). */
    open suspend fun isReadable(
        serial: String,
        path: String,
    ): Boolean = execResult(serial, "shell", "test", "-r", shellQuote(path)).exitCode == 0

    /** `adb push`: an adb client command with a real argv, so neither path is shell-quoted. */
    open suspend fun push(
        serial: String,
        local: Path,
        devicePath: String,
        timeoutMs: Long = 300_000,
    ) {
        exec(serial, "push", local.absolutePathString(), devicePath, timeoutMs = timeoutMs)
    }

    /** `adb pull` of [devicePath] into [local]. */
    open suspend fun pull(
        serial: String,
        devicePath: String,
        local: Path,
        timeoutMs: Long = 300_000,
    ) {
        exec(serial, "pull", devicePath, local.absolutePathString(), timeoutMs = timeoutMs)
    }

    /** Current Android user for run-as; never silently substitute user zero on a failed read. */
    open suspend fun appDataUser(serial: String): Int =
        exec(serial, "shell", "am", "get-current-user").trim().toIntOrNull()?.takeIf { it >= 0 }
            ?: throw AppDataException("Android did not report a usable current user", serial = serial)

    /** Processes under this app UID, including secondary/native and shared-UID processes. */
    open suspend fun appDataProcesses(
        serial: String,
        uid: Int,
    ): List<Int> {
        val lines = exec(serial, "shell", "ps", "-A", "-n", "-o", "UID,PID").trim().lines()
        if (lines.firstOrNull()?.trim()?.split(Regex("\\s+")) != listOf("UID", "PID")) {
            throw AppDataException("Android cannot verify stopped app UID", "UNSUPPORTED_PROCESS_SCAN", serial)
        }
        return lines.drop(1).filter { it.isNotBlank() }.mapNotNull { line ->
            val fields = line.trim().split(Regex("\\s+"))
            val owner = fields.getOrNull(0)?.toIntOrNull()
            val pid = fields.getOrNull(1)?.toIntOrNull()
            if (fields.size != 2 || owner == null || pid == null || pid <= 0) {
                throw AppDataException("Android returned an unreadable process table", "UNSUPPORTED_PROCESS_SCAN", serial)
            }
            pid.takeIf { owner == uid }
        }
    }

    /**
     * Runs a host-owned private-data script as this app, not as shell/root. Binary bytes go
     * through shell-only staging files, never through the text output collector or argv.
     * Scripts and redirects are framework-controlled; no RPC exposes arbitrary shell.
     */
    open suspend fun runAs(
        serial: String,
        packageName: String,
        userId: Int,
        script: String,
        arguments: List<String> = emptyList(),
        inputFile: String? = null,
        outputFile: String? = null,
    ): Result {
        require(userId >= 0)
        inputFile?.let(::checkAppDataTransfer)
        outputFile?.let(::checkAppDataTransfer)
        val command = listOf("run-as", packageName, "--user", userId.toString(), "sh", "-c", script, "tap-private-data") + arguments
        val shell =
            buildString {
                append("umask 077; set -C; exec ")
                append(command.joinToString(" ", transform = ::shellQuote))
                inputFile?.let { append(" < ").append(shellQuote(it)) }
                outputFile?.let { append(" > ").append(shellQuote(it)) }
            }
        return execResult(serial, "shell", "sh", "-c", shellQuote(shell))
    }

    /** Exclusively creates a mode-0600 shell staging file before adb push opens it. */
    open suspend fun createAppDataTransfer(
        serial: String,
        path: String,
    ) {
        checkAppDataTransfer(path)
        exec(serial, "shell", "sh", "-c", shellQuote("umask 077; set -C; : > ${shellQuote(path)}"))
    }

    /** Deletes only a framework-named private-data staging file. */
    open suspend fun removeAppDataTransfer(
        serial: String,
        path: String,
    ) {
        checkAppDataTransfer(path)
        exec(serial, "shell", "rm", "-f", shellQuote(path))
    }

    private fun checkAppDataTransfer(path: String) {
        require(Regex("/data/local/tmp/tap-private-[0-9a-f-]{36}\\.bin").matches(path)) { "Invalid private-data staging path" }
    }

    /**
     * Asks the media scanner to (re)index [path]: MediaProvider's synchronous `scan_file` call on
     * API 30+, the asynchronous `MEDIA_SCANNER_SCAN_FILE` broadcast otherwise, and when the call
     * fails (API 29's MediaProvider wants a Uri extra `content call` cannot send, and throws). A
     * path that is gone leaves the index. The broadcast returns before the scan: poll [mediaIndexed].
     * `scan_file` gets the canonical path: MediaProvider picks the volume by it, and one outside
     * `/storage` (such as `/sdcard/…`) is scanned as the internal volume, which fails in the
     * provider's log only.
     */
    open suspend fun scanMedia(
        serial: String,
        path: String,
    ) {
        if (apiLevel(serial) >= 30) {
            val canonical = exec(serial, "shell", "readlink", "-f", shellQuote(path)).trim().ifEmpty { path }
            val output =
                exec(
                    serial,
                    "shell",
                    "content",
                    "call",
                    "--uri",
                    "content://media/",
                    "--method",
                    "scan_file",
                    "--arg",
                    shellQuote(canonical),
                )
            if ("Exception" !in output) return
        }
        exec(serial, "shell", "am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE", "-d", shellQuote("file://$path"))
    }

    /**
     * Whether the media index lists the file [name] in the folder [folder] (e.g. `Pictures/Tap`)
     * where a gallery app looks: the images collection, or the video one under `Movies/`. Writing
     * the file through shared storage already adds a bare row to the files table, which is
     * no proof that the media scanner indexed it as a photo or a video.
     */
    open suspend fun mediaIndexed(
        serial: String,
        folder: String,
        name: String,
    ): Boolean {
        val collection = if (folder.startsWith("Movies/")) "video" else "images"
        val where = "_display_name='$name' AND _data LIKE '%/$folder/$name'"
        val command =
            listOf(
                "shell",
                "content",
                "query",
                "--uri",
                "content://media/external/$collection/media",
                "--projection",
                "_id",
                "--where",
                shellQuote(where),
            )
        val output = exec(serial, *command.toTypedArray())
        return output.lineSequence().any { it.trim().startsWith("Row:") }
    }

    /**
     * The resumed activity on top as package and fully qualified class name, from `dumpsys
     * activity activities`: `topResumedActivity=` on API 29+ (several can be resumed in
     * multi-window; this is the focused one), `mResumedActivity:` before. Null when none is resumed.
     */
    open suspend fun foregroundActivity(serial: String): Pair<String, String>? {
        val output = exec(serial, "shell", "dumpsys", "activity", "activities")
        val match = TOP_RESUMED.find(output) ?: RESUMED.find(output) ?: return null
        val (packageName, activity) = match.destructured
        return packageName to if (activity.startsWith(".")) packageName + activity else activity
    }

    /**
     * The location providers that are test providers, from `dumpsys location`: `gps provider
     * [mock]:` on API 29+, and on API 26-28 the "Mock Providers" section, where each provider's
     * name is followed by its `mHasLocation=` line.
     */
    private suspend fun mockLocationProviders(serial: String): Set<String> {
        val lines = exec(serial, "shell", "dumpsys", "location").lines().map(String::trim)
        val current = lines.mapNotNull { MOCK_PROVIDER.matchEntire(it)?.groupValues?.get(1) }
        val legacy =
            lines
                .zipWithNext()
                .filter { (name, next) ->
                    next.startsWith("mHasLocation=") && PROVIDER_NAME.matches(name)
                }.map { it.first }
        return (current + legacy).toSet()
    }

    /**
     * Unbinds the driver's notification listener when Android holds it bound, so the driver's
     * process can end for good: before the driver instrumentation finishes (Android force-stops
     * the package then) and before a force-stop. Android 10 (seen on the SM-J810G) binds a
     * listener whose process was killed while bound again about 10 s later without checking its
     * access, so a driver killed with its listener bound comes back as a bare listener process,
     * and again after every later kill. Taking the access back while the listener is connected
     * unbinds it; when the access is already gone (a listener bound that way), it is given and
     * taken back. Leaves the access taken back: a session's saved value is restored after this.
     */
    open suspend fun releaseDriverNotificationListener(serial: String) {
        if (!driverListenerBound(serial)) return
        val key = StateKey.DriverNotificationListener.id
        if (readState(serial, key) != "allowed") writeState(serial, key, "allowed")
        writeState(serial, key, "disallowed")
    }

    /** Waits up to 5 s for Android to unbind the driver's listener after its access was taken back. */
    private suspend fun awaitDriverListenerUnbound(serial: String) {
        val deadline = System.nanoTime() + LISTENER_UNBIND_TIMEOUT_MS * 1_000_000
        while (driverListenerBound(serial)) {
            if (System.nanoTime() >=
                deadline
            ) {
                throw DeviceSettingException(
                    serial,
                    "The driver's notification listener on $serial stayed bound after its access was taken back",
                )
            }
            delay(LISTENER_UNBIND_POLL_MS)
        }
    }

    /** Whether the driver's listener is among `dumpsys notification`'s "Live notification listeners". */
    private suspend fun driverListenerBound(serial: String): Boolean {
        val lines = exec(serial, "shell", "dumpsys", "notification").lines()
        val header = lines.indexOfFirst { it.trim().startsWith("Live notification listeners") }
        if (header < 0) return false
        val indent = lines[header].indexOfFirst { !it.isWhitespace() }
        return lines
            .drop(header + 1)
            .takeWhile { line -> line.isNotBlank() && line.indexOfFirst { !it.isWhitespace() } > indent }
            .any { "ComponentInfo{$DRIVER_NOTIFICATION_LISTENER}" in it }
    }

    /**
     * The components with notification access, from `dumpsys notification`'s "Allowed notification
     * listeners:" section (colon-separated per user, `pkg/.Name` short forms expanded).
     */
    private suspend fun approvedNotificationListeners(serial: String): Set<String> {
        val output = exec(serial, "shell", "dumpsys", "notification")
        val lines = output.lines()
        val header = lines.indexOfFirst { it.trim() == "Allowed notification listeners:" }
        if (header < 0) {
            throw AdbCommandException(
                serial,
                listOf("shell", "dumpsys", "notification"),
                null,
                output.take(2_000),
                "No notification listener list in dumpsys notification on $serial",
            )
        }
        val indent = lines[header].indexOfFirst { !it.isWhitespace() }
        return lines
            .drop(header + 1)
            .takeWhile { line -> line.isNotBlank() && line.indexOfFirst { !it.isWhitespace() } > indent }
            .flatMap { line -> line.trim().substringBefore(" (").split(':') }
            .filter { '/' in it }
            .map { component ->
                val (pkg, cls) = component.split('/', limit = 2)
                if (cls.startsWith(".")) "$pkg/$pkg$cls" else component
            }.toSet()
    }

    /**
     * Removes the test providers [names] through the driver app's `MockLocationReceiver`, which
     * needs the mock-location app-op (LocationManager ignores the call silently without it): the
     * op is allowed first, and restoring goes newest first, so the op's own saved mode is
     * written back after this.
     */
    private suspend fun removeTestProviders(
        serial: String,
        names: List<String>,
    ) {
        exec(serial, "shell", "appops", "set", DRIVER_PACKAGE, "android:mock_location", "allow")
        driverBroadcast(serial, "MockLocationReceiver", "remove", names.joinToString(","), "Removing the mock location providers")
    }

    /**
     * Sets the device's locale list through the driver app's `SystemLocaleReceiver` (Android
     * has no shell command for it), after granting the driver the two permissions Android checks
     * for it. The broadcast's result is the receiver's: anything but `result=1` is its failure.
     */
    private suspend fun writeSystemLocales(
        serial: String,
        tags: String,
    ) {
        exec(serial, "shell", "pm", "grant", DRIVER_PACKAGE, "android.permission.CHANGE_CONFIGURATION")
        exec(serial, "shell", "appops", "set", DRIVER_PACKAGE, "WRITE_SETTINGS", "allow")
        driverBroadcast(serial, "SystemLocaleReceiver", "locales", tags, "Setting the device locale")
    }

    /**
     * Sends one of the driver app's receivers [extra]=[value] and requires its `result=1`.
     *
     * The driver's receivers always answer 1 (done) or 2 (failed, with the reason as data), so a
     * `result=0` is `am broadcast`'s own initial code: the broadcast reached no live receiver,
     * because the driver process it started was being killed (Android force-stops the package as
     * an instrumentation ends, and the detach that restores state follows one). The receivers'
     * work is idempotent, so that answer is sent again, up to [DRIVER_BROADCAST_ATTEMPTS] times;
     * a receiver's own failure is not.
     */
    private suspend fun driverBroadcast(
        serial: String,
        receiver: String,
        extra: String,
        value: String,
        what: String,
    ) {
        // -f 0x20 (FLAG_INCLUDE_STOPPED_PACKAGES): the driver app may never have run on its own.
        val command = listOf("shell", "am", "broadcast", "-f", "32", "-n", "$DRIVER_PACKAGE/.$receiver", "--es", extra, shellQuote(value))
        var attempt = 1
        while (true) {
            val output = exec(serial, *command.toTypedArray())
            if (output.contains("Broadcast completed: result=1")) return
            val reason = output.lineSequence().firstOrNull { "Broadcast completed" in it }?.trim() ?: output.trim()
            if (!output.contains("Broadcast completed: result=0") || attempt >= DRIVER_BROADCAST_ATTEMPTS) {
                val tries = if (attempt > 1) " (after $attempt attempts)" else ""
                throw AdbCommandException(serial, command, null, output, "$what on $serial failed: $reason$tries")
            }
            delay(DRIVER_BROADCAST_RETRY_MS * attempt)
            attempt++
        }
    }

    /**
     * Writes [entries] back, newest first, and reads every one back; a value that did not take is
     * a [DeviceSettingException].
     *
     * Rotation entries ([StateKey.ROTATION]) have more than one writer: Android's UiAutomation
     * puts back its own snapshot when the driver's instrumentation ends, and SystemUI mirrors the
     * lock into [StateKey.DEVICE_STATE_ROTATION_LOCK] and back, late, on its main thread. So when
     * the lock is restored *locked*, it is locked first, so the numeric rotation is written while
     * the sensor cannot move it; restoring it *unlocked* never writes a transient lock, which
     * SystemUI would mirror and could re-apply after the restore. Then the rotation entries must
     * hold for [ROTATION_SETTLE_STABLE_MS] in a row; one that another writer changes back is
     * written again (settings writes are idempotent; no input is replayed), until
     * [ROTATION_SETTLE_TIMEOUT_MS]. What still does not hold fails the restore.
     */
    open suspend fun restoreState(
        serial: String,
        entries: List<SavedState>,
    ) {
        val rotation = entries.filter { it.key in StateKey.ROTATION }
        if (rotation.any { it.key == StateKey.ACCELEROMETER_ROTATION && it.value == "0" }) {
            writeState(serial, StateKey.ACCELEROMETER_ROTATION, "0")
        }
        if (entries.any { it.key.startsWith("emulator:") }) emulatorAvdName(serial)
        for (entry in entries.asReversed()) {
            if (entry.key == "emulator:speed") {
                writeEmulatorState(serial, "speed", entry.value, restoring = true)
            } else {
                writeState(serial, entry.key, entry.value)
            }
        }
        if (rotation.isNotEmpty()) settleRotation(serial, rotation)
        // Final verification is fresh, not the last settle observation. Non-rotation reads stay typed.
        val restoredRotation = readRotationSettings(serial, rotation.map { it.key })
        val wrong =
            entries.mapNotNull { entry ->
                (if (entry.key in StateKey.ROTATION) restoredRotation.getValue(entry.key) else readState(serial, entry.key)).let { actual ->
                    "${entry.key}=$actual (expected ${entry.value})".takeUnless { StateKey.holds(entry.key, entry.value, actual) }
                }
            }
        if (wrong.isNotEmpty()) {
            throw DeviceSettingException(
                serial,
                "Restoring device state on $serial did not take effect: ${wrong.joinToString()}",
            )
        }
    }

    /**
     * Waits until every [rotation] entry has held for [ROTATION_SETTLE_STABLE_MS] in a row, writing
     * all of them again (newest first) whenever one reads back changed. Returns at
     * [ROTATION_SETTLE_TIMEOUT_MS] either way; [restoreState]'s read-back then decides.
     */
    private suspend fun settleRotation(
        serial: String,
        rotation: List<SavedState>,
    ) {
        val deadline = System.nanoTime() + ROTATION_SETTLE_TIMEOUT_MS * 1_000_000
        var stableSince = System.nanoTime()
        while (System.nanoTime() < deadline) {
            delay(ROTATION_SETTLE_POLL_MS)
            val holds = rotationSettingsHold(serial, rotation)
            if (!holds) {
                for (entry in rotation.asReversed()) writeState(serial, entry.key, entry.value)
                stableSince = System.nanoTime()
            } else if (System.nanoTime() - stableSince >= ROTATION_SETTLE_STABLE_MS * 1_000_000) {
                return
            }
        }
    }

    /** One fresh shell observation of rotation settings; no writes, cached values or shortened settle window. */
    internal open suspend fun readRotationSettings(
        serial: String,
        keys: List<String>,
    ): Map<String, String?> {
        require(keys.distinct().size == keys.size && keys.all { it in StateKey.ROTATION })
        if (keys.isEmpty()) return emptyMap()
        val commands =
            keys.map { key ->
                val setting = StateKey.parse(key) as StateKey.Setting
                listOf("settings", "get", setting.namespace, setting.name)
            }
        val results = attachmentProbeResults(serial, commands)
        return keys
            .mapIndexed { index, key ->
                val result = results[index]
                if (result.exitCode !=
                    0
                ) {
                    throw AdbCommandException(serial, listOf("shell") + commands[index], result.exitCode, result.output)
                }
                key to result.output.trim().takeUnless { it == "null" }
            }.toMap()
    }

    internal suspend fun rotationSettingsHold(
        serial: String,
        entries: List<SavedState>,
    ): Boolean {
        val observed = readRotationSettings(serial, entries.map { it.key })
        return entries.all { StateKey.holds(it.key, it.value, observed.getValue(it.key)) }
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

    private suspend fun attachmentProbeResults(
        serial: String,
        commands: List<List<String>>,
    ): List<Result> = readAttachmentProbeResults(serial, commands) { command -> execResult(serial, *command.toTypedArray()) }

    // ---- packages and processes --------------------------------------------------------------
    //
    // `adb shell` joins its arguments into one command line that the device `sh` re-parses, so
    // every caller-supplied value (package, component, permission) goes through [shellQuote].
    // `install`/`uninstall` are adb client commands with a real argv and need no quoting.

    open suspend fun install(
        serial: String,
        apk: Path,
        timeoutMs: Long = 120_000,
    ) {
        exec(serial, "install", "-r", "-t", apk.absolutePathString(), timeoutMs = timeoutMs)
    }

    /** `adb uninstall`; returns the tool's output for the caller's diagnostics. */
    open suspend fun uninstall(
        serial: String,
        packageName: String,
    ): String = exec(serial, "uninstall", packageName)

    /** `pm path` lists at least one APK for the package. */
    open suspend fun isInstalled(
        serial: String,
        packageName: String,
    ): Boolean {
        val arguments = listOf("shell", "pm", "path", shellQuote(packageName))
        val result = execResult(serial, *arguments.toTypedArray())
        return packagePaths(serial, arguments, result).isNotEmpty()
    }

    /** Shared `pm path` rule: only exit 1 with blank output is a non-successful absence. */
    private fun packagePaths(
        serial: String,
        arguments: List<String>,
        result: Result,
    ): List<String> {
        if (result.exitCode == 1 && result.output.isBlank()) return emptyList()
        if (result.exitCode != 0) throw AdbCommandException(serial, arguments, result.exitCode, result.output)
        return result.output
            .lineSequence()
            .map(
                String::trim,
            ).filter { it.startsWith("package:") }
            .map { it.removePrefix("package:") }
            .toList()
    }

    /**
     * The SHA-256 of each APK `pm path` lists for [packageName] (one for a plain install, one per
     * split otherwise); empty when the package is not installed. `adb install` keeps the APK byte
     * for byte as `base.apk`, so a digest equal to a host file's means that file is what is
     * installed, whatever its version says. The device hashes with `sha256sum`; where that is
     * missing or fails (an older toybox), the APKs are pulled and hashed here. A failing `pm path`
     * (device offline, package service not up) is an [AdbCommandException], never "not installed".
     * Listing and hashing share one shell round trip per package; the listing's status is framed
     * separately so a failed hash can fall back to a pull without hiding a failed listing.
     */
    open suspend fun installedApkSha256(
        serial: String,
        packageName: String,
        timeoutMs: Long = 15_000,
    ): List<String> {
        val command = listOf("shell", apkDigestScript(packageName))
        val result = execResult(serial, *command.toTypedArray(), timeoutMs = timeoutMs)
        return installedApkDigests(serial, command, result)
    }

    /** Both APKs in one serial-specific shell call, retaining independent status and hash fallback. */
    open suspend fun installedApksSha256(
        serial: String,
        packages: List<String>,
        timeoutMs: Long = 15_000,
    ): Map<String, List<String>> {
        require(packages.isNotEmpty() && packages.distinct().size == packages.size)
        val script =
            buildString {
                packages.forEachIndexed { index, name ->
                    appendLine("echo 'tap-apk-start:$index'")
                    appendLine("(")
                    appendLine(apkDigestScript(name))
                    appendLine(")")
                    appendLine("status=${'$'}?")
                    appendLine("echo \"tap-apk-end:$index:${'$'}status\"")
                }
            }
        val command = listOf("shell", script)
        val result = withContext(AttachmentRead) { execResult(serial, *command.toTypedArray(), timeoutMs = timeoutMs) }
        val lines = result.output.lines()
        return packages
            .mapIndexed { index, name ->
                val start = lines.indexOf("tap-apk-start:$index")
                val end = lines.indexOfFirst { it.startsWith("tap-apk-end:$index:") }
                val status = lines.getOrNull(end)?.substringAfterLast(':')?.toIntOrNull()
                if (start < 0 || end <= start ||
                    status == null
                ) {
                    throw AdbCommandException(serial, command, result.exitCode, result.output, "APK check was incomplete on $serial")
                }
                name to installedApkDigests(serial, command, Result(status, lines.subList(start + 1, end).joinToString("\n")))
            }.toMap()
    }

    // A normal driver install has one plain absolute path. Avoid two external printf
    // processes and a pipeline there. Keep arbitrary paths, errors and splits lossless.
    private fun apkDigestScript(packageName: String): String =
        """
        paths=${'$'}(pm path ${shellQuote(packageName)} 2>&1); status=${'$'}?
        case "${'$'}paths" in
            *[!a-zA-Z0-9_./:~=+-]*) ;;
            package:/*)
                echo "${'$'}paths"
                echo "tap-pm-status:${'$'}status"
                if [ "${'$'}status" -eq 0 ]; then sha256sum "${'$'}{paths#package:}"; fi
                exit ${'$'}? ;;
        esac
        printf '%s\n' "${'$'}paths"
        echo "tap-pm-status:${'$'}status"
        if [ "${'$'}status" -eq 0 ]; then
            printf '%s\n' "${'$'}paths" | while IFS= read -r line; do
                case "${'$'}line" in
                    package:*) sha256sum "${'$'}{line#package:}" || exit ${'$'}? ;;
                esac
            done
        fi
        """.trimIndent()

    private suspend fun installedApkDigests(
        serial: String,
        command: List<String>,
        result: Result,
    ): List<String> {
        val lines = result.output.lines()
        val marker = lines.indexOfFirst { it.startsWith("tap-pm-status:") }
        val status =
            lines
                .getOrNull(marker)
                ?.removePrefix("tap-pm-status:")
                ?.trim()
                ?.toIntOrNull()
                ?: throw AdbCommandException(serial, command, result.exitCode, result.output, "APK listing status missing on $serial")
        val paths = packagePaths(serial, command, Result(status, lines.take(marker).joinToString("\n")))
        if (paths.isEmpty()) return emptyList()
        val digests = lines.drop(marker + 1).mapNotNull { SHA256SUM_LINE.matchEntire(it.trim())?.groupValues?.get(1) }
        if (result.exitCode == 0 && digests.size == paths.size) return digests
        return paths.map { path -> pulledSha256(serial, path) }
    }

    private suspend fun pulledSha256(
        serial: String,
        devicePath: String,
    ): String =
        withTempFile("tap-apk", ".apk") { local ->
            pull(serial, devicePath, local)
            withContext(Dispatchers.IO) { BlobFrames.sha256Hex(Files.readAllBytes(local)) }
        }

    /** `pm clear`; returns the output, which says `Success` when it worked. */
    open suspend fun clearData(
        serial: String,
        packageName: String,
    ): String = exec(serial, "shell", "pm", "clear", shellQuote(packageName))

    open suspend fun grantPermission(
        serial: String,
        packageName: String,
        permission: String,
    ) {
        exec(serial, "shell", "pm", "grant", shellQuote(packageName), shellQuote(permission))
    }

    open suspend fun revokePermission(
        serial: String,
        packageName: String,
        permission: String,
    ) {
        exec(serial, "shell", "pm", "revoke", shellQuote(packageName), shellQuote(permission))
    }

    /**
     * The installed version of [packageName], `versionName` (empty when the app names none) and
     * `versionCode`, or null when it is not installed. An updated system app is listed again under
     * "Hidden system packages" with the version it came with, which is not the one that runs.
     */
    open suspend fun appVersion(
        serial: String,
        packageName: String,
    ): Pair<String, Long>? {
        val lines =
            exec(serial, "shell", "dumpsys", "package", shellQuote(packageName))
                .lineSequence()
                .dropWhile { it.trim() != "Packages:" }
                .takeWhile { it.trim() != "Hidden system packages:" }
                .map(String::trim)
                .toList()

        fun value(name: String) = lines.firstOrNull { it.startsWith("$name=") }?.substringAfter('=')
        val code = value("versionCode")?.substringBefore(' ')?.toLongOrNull() ?: return null
        return value("versionName").orEmpty().let { if (it == "null") "" else it } to code
    }

    /** Whether `dumpsys package` lists [permission] as `granted=true` for [packageName]. */
    open suspend fun isPermissionGranted(
        serial: String,
        packageName: String,
        permission: String,
    ): Boolean =
        exec(serial, "shell", "dumpsys", "package", shellQuote(packageName))
            .lineSequence()
            .any { it.trim().startsWith("$permission: granted=true") }

    /**
     * `am wait-for-broadcast-barrier` (API 34+): returns once every broadcast Android had queued
     * before this call is delivered, or after [seconds] on the device, whichever comes first. Best
     * effort: giving up is not a failure, so the exit code is not read.
     */
    open suspend fun awaitBroadcastBarrier(
        serial: String,
        seconds: Long,
    ) {
        execResult(serial, "shell", "timeout", "$seconds", "am", "wait-for-broadcast-barrier", timeoutMs = (seconds + 10) * 1_000)
    }

    /** `am force-stop`; proves nothing by itself — callers poll [processIds]. */
    open suspend fun forceStop(
        serial: String,
        packageName: String,
    ) {
        exec(serial, "shell", "am", "force-stop", shellQuote(packageName))
    }

    /**
     * Whether a task or an activity of [packageName] is still in the activity manager's hierarchy
     * (`dumpsys activity activities`): a `* Hist #n: ActivityRecord{… u0 <package>/…}` line,
     * including one that is only exiting, or a `* Task{… A=<uid>:<package> …}` header (`TaskRecord`,
     * `A=<package>` before API 29; `I=<package>/…` without an affinity). The process can be gone
     * while either still is. A task under a custom `taskAffinity` is not recognised by its header.
     * A task of the package that holds only other packages' records is not counted: force-stop
     * never finishes those (a runtime permission dialog the app opened stays in the app's task
     * after the app is gone), so waiting on it would never end. An empty answer does not mean
     * Android is done with the app: `pm clear` on a running app leaves a deferred kill of its
     * processes that outlives the task's entry here, which is why [AppLifecycle.clearData]
     * force-stops first.
     */
    open suspend fun hasTaskOrActivity(
        serial: String,
        packageName: String,
    ): Boolean {
        val name = Regex.escape(packageName)
        val record = Regex("""^\s*\* Hist\s+#\d+: ActivityRecord\{\S+ u\d+ $name/""")
        val task = Regex("""^\s*\* (?:Task|TaskRecord)\{\S+ #\d+ .*?\b(?:A=(?:\d+:)?$name(?=[\s}])|I=$name/)""")
        val taskId = Regex("""#(\d+)""")
        // Other packages' records (this one's returned above) name their task (`t192`). A task
        // is listed more than once (with its records, then in the hierarchy without them), so
        // tasks are told apart by id.
        val foreignRecord = Regex("""^\s*\* Hist\s+#\d+: ActivityRecord\{\S+ u\d+ \S+/\S+ t(\d+)\b""")
        val ownTasks = mutableSetOf<String>()
        val foreignTasks = mutableSetOf<String>()
        for (line in exec(serial, "shell", "dumpsys", "activity", "activities").lineSequence()) {
            if (record.containsMatchIn(line)) return true
            if (task.containsMatchIn(line)) {
                taskId.find(line)?.let { ownTasks += it.groupValues[1] }
            } else {
                foreignRecord.find(line)?.let { foreignTasks += it.groupValues[1] }
            }
        }
        return (ownTasks - foreignTasks).isNotEmpty()
    }

    /**
     * `am start -W -n component`, with [extras] as `--es/--ez/--ei/--el/--ef` arguments; returns
     * the raw output (`AmStartOutput` reads its `Status:`/`Error:` lines). [clearTask] finishes
     * whatever the app's task still holds first: a force-stopped app's task survives, on top, when
     * another package's activity is in it.
     */
    open suspend fun startActivity(
        serial: String,
        component: String,
        timeoutMs: Long,
        extras: List<IntentExtra> = emptyList(),
        clearTask: Boolean = false,
    ): String {
        val clear = if (clearTask) listOf("--activity-clear-task") else emptyList()
        val args = listOf("shell", "am", "start", "-W") + clear + extras.flatMap(::extraArguments).map(::shellQuote) + listOf("-n", shellQuote(component))
        return amStart(serial, *args.toTypedArray(), timeoutMs = timeoutMs)
    }

    /**
     * Runs an `am start` and returns its output, also when it says the start failed: from Android 15 on
     * `am` exits with 1 then, before it with 0. The caller reads both with [AmStartOutput.failure].
     */
    private suspend fun amStart(
        serial: String,
        vararg arguments: String,
        timeoutMs: Long,
    ): String {
        val result = execResult(serial, *arguments, timeoutMs = timeoutMs)
        if (result.exitCode != 0 && AmStartOutput.failure(result.output) == null) {
            throw AdbCommandException(serial, arguments.toList(), result.exitCode, result.output)
        }
        return result.output
    }

    /**
     * `am start -W` of [component]'s launcher intent (MAIN/LAUNCHER, `NEW_TASK |
     * RESET_TASK_IF_NEEDED`), exactly what a home screen sends; returns the raw output.
     */
    open suspend fun startLauncherIntent(
        serial: String,
        component: String,
        timeoutMs: Long,
    ): String =
        amStart(
            serial,
            "shell",
            "am",
            "start",
            "-W",
            "-a",
            "android.intent.action.MAIN",
            "-c",
            "android.intent.category.LAUNCHER",
            "-f",
            "0x10200000",
            "-n",
            shellQuote(component),
            timeoutMs = timeoutMs,
        )

    /** `am start -W` of a VIEW intent for [uri], limited to [packageName] when given; returns the raw output. */
    open suspend fun startView(
        serial: String,
        uri: String,
        packageName: String?,
        timeoutMs: Long,
    ): String {
        val target = packageName?.let { listOf("-p", shellQuote(it)) } ?: emptyList()
        val args = listOf("shell", "am", "start", "-W", "-a", "android.intent.action.VIEW", "-d", shellQuote(uri)) + target
        return amStart(serial, *args.toTypedArray(), timeoutMs = timeoutMs)
    }

    /** The package's MAIN/LAUNCHER activity as `package/activity`, or null when it has none. */
    open suspend fun launcherActivity(
        serial: String,
        packageName: String,
    ): String? =
        exec(
            serial,
            "shell",
            "cmd",
            "package",
            "resolve-activity",
            "--brief",
            "-a",
            "android.intent.action.MAIN",
            "-c",
            "android.intent.category.LAUNCHER",
            shellQuote(packageName),
        ).lineSequence().map(String::trim).lastOrNull { it.startsWith("$packageName/") }

    internal suspend fun wifiNetworks(serial: String, saved: Boolean, timeoutMs: Long): String =
        exec(serial, "shell", "cmd", "wifi", if (saved) "list-networks" else "list-scan-results", timeoutMs = timeoutMs)

    internal suspend fun wifiStatus(serial: String, timeoutMs: Long): String =
        exec(serial, "shell", "cmd", "wifi", "status", timeoutMs = timeoutMs)

    internal suspend fun startWifiScan(serial: String) {
        exec(serial, "shell", "cmd", "wifi", "start-scan", timeoutMs = 10_000)
    }

    /** Starts the resolved Wi-Fi settings activity and returns its package for selector scoping. */
    internal suspend fun openWifiSettings(serial: String): String {
        val action = "android.settings.WIFI_SETTINGS"
        val component =
            exec(serial, "shell", "cmd", "package", "resolve-activity", "--brief", "-a", action, timeoutMs = 10_000)
                .lineSequence().map(String::trim).lastOrNull { '/' in it }
                ?: throw DeviceSettingException(serial, "Android did not resolve a Wi-Fi settings activity")
        val output = amStart(serial, "shell", "am", "start", "-a", action, "-n", shellQuote(component), timeoutMs = 10_000)
        if (AmStartOutput.failure(output) != null) throw DeviceSettingException(serial, "Android did not open Wi-Fi settings")
        return component.substringBefore('/')
    }

    /** Returns false if Android explicitly refuses shell access. A passphrase is sent on stdin. */
    internal open suspend fun requestWifiConnection(serial: String, ssid: String, security: String, password: String?): Boolean {
        val arguments = listOfNotNull("cmd", "wifi", "connect-network", ssid, security, password)
        val input = (arguments.joinToString(" ", transform = ::shellQuote) + "\n").encodeToByteArray()
        val command = listOf(executable, "-s", serial, "shell", "-T", "sh -s")
        val (exitCode, output) =
            try {
                runAdbProcess(command, 10_000, input) { "ADB timed out requesting Wi-Fi on $serial" }
            } catch (_: AdbTimeoutException) {
                throw WifiConnectionIndeterminateException(serial)
            } catch (_: IOException) {
                throw WifiConnectionIndeterminateException(serial)
            }
        val lines = output.lineSequence().map(String::trim)
        if (lines.any { it == "Unknown command: connect-network" || WIFI_SHELL_DENIED.matches(it) }) return false
        if (lines.any { it == "Connection failed" }) {
            throw DeviceSettingException(serial, "Android declined the Wi-Fi connection request")
        }
        if (exitCode != 0) throw WifiConnectionIndeterminateException(serial)
        return true
    }

    // ---- microphone injection ---------------------------------------------------------------

    internal suspend fun installedDriverBaseApk(serial: String): String {
        val args = arrayOf("shell", "pm", "path", "io.github.noamcohen48.tap.driver")
        return packagePaths(serial, args.toList(), execResult(serial, *args)).singleOrNull { it.endsWith("/base.apk") }
            ?: throw MicrophoneInjectionException("The attached Tap driver has no installed base APK")
    }

    /** Whether `adb shell` runs as root on [serial] (`adb root`), which injection needs below Android 13. */
    suspend fun shellIsRoot(serial: String): Boolean {
        val result = execResult(serial, "shell", "id -u")
        if (result.exitCode != 0) throw AdbCommandException(serial, listOf("shell", "id -u"), result.exitCode, result.output)
        return result.output.trim() == "0"
    }

    internal fun startMicrophoneInjector(
        serial: String,
        apk: String,
        preset: MicrophonePreset,
        token: String,
    ): Process {
        val name = microphoneProcessName(token)
        val entry = "io.github.noamcohen48.tap.driver.MicrophoneInjectionMain"
        val command = "exec env CLASSPATH=${shellQuote(apk)} app_process /system/bin --nice-name=$name $entry ${preset.argument} $token"
        return processStarter.start(listOf(executable, "-s", serial, "shell", "-T", command))
    }

    /** Kill only this journaled helper, then prove the token is no longer running. */
    internal suspend fun stopMicrophoneInjector(
        serial: String,
        token: String,
    ) {
        val name = microphoneProcessName(token)
        val command =
            "pids=\$(pidof $name); result=\$?; " +
                "case \$result in 0) ;; 1) exit 0;; *) exit 42;; esac; " +
                "for pid in \$pids; do " +
                "if [ \"\$(tr '\\000' '\\n' </proc/\$pid/cmdline 2>/dev/null | head -n 1)\" = '$name' ]; then kill -KILL \$pid; fi; done; " +
                "for i in 1 2 3 4 5 6 7 8 9 10; do pidof $name >/dev/null; " +
                "case \$? in 1) exit 0;; 0) sleep 0.1;; *) exit 42;; esac; done; exit 42"
        val result = execResult(serial, "shell", command)
        if (result.exitCode != 0) throw MicrophoneInjectionException("Could not confirm that the microphone helper stopped on $serial")
    }

    private fun microphoneProcessName(token: String): String {
        require(MICROPHONE_TOKEN.matches(token))
        return "tap-mic-$token"
    }

    // ---- passive video capture ---------------------------------------------------------------

    /** Stage only this producer's server artifact; never the shared scrcpy-server.jar pathname. */
    open suspend fun pushVideoServer(
        serial: String,
        server: Path,
        scid: String,
    ) {
        exec(serial, "push", server.toAbsolutePath().toString(), videoServerPath(scid))
    }

    open suspend fun deleteVideoServer(
        serial: String,
        scid: String,
    ) {
        exec(serial, "shell", "rm", "-f", videoServerPath(scid))
    }

    /** Allocate a private serial-specific forward without ever replacing an existing one. */
    open suspend fun forwardVideoSocket(
        serial: String,
        scid: String,
    ): Int {
        videoServerArguments(scid)
        val output = exec(serial, "forward", "--no-rebind", "tcp:0", "localabstract:scrcpy_$scid")
        return output.toIntOrNull()?.takeIf { it in 1..65535 }
            ?: throw VideoException("ADB did not allocate a video port on $serial: $output")
    }

    /** Long-lived, one-stream (video or audio) shell child; its caller must drain and reap it before removing its forward. */
    open suspend fun startVideoServer(
        serial: String,
        scid: String,
        version: String = SCRCPY_SERVER_VERSION,
        capture: ScrcpyCapture = VideoSettings(),
    ): Process =
        withContext(NonCancellable + Dispatchers.IO) {
            val arguments = videoServerArguments(scid, version, capture)
            val command =
                "printf 'TAP_VIDEO_PID=%s\\n' \$\$; exec env CLASSPATH=${videoServerPath(scid)} " +
                    arguments.joinToString(" ") { shellQuote(it) }
            processStarter.start(listOf(executable, "-s", serial, "shell", command))
        }

    /**
     * Ends the server [startVideoServer] started for [scid] and proves it gone: SIGTERM, then
     * SIGKILL for one that ignores it. [pid] is what it reported; null (it never did) looks for it
     * by its private name. Only a process that carries that name is signalled, in any phase of its
     * start: the launching shell and `app_process` before its rename carry it as an argument.
     */
    open suspend fun stopVideoServer(
        serial: String,
        scid: String,
        pid: Int?,
    ) {
        videoServerArguments(scid)
        require(pid == null || pid > 0)
        // The name is split where this script mentions it, so that it never matches itself.
        val found = pid?.toString() ?: "\$(pgrep -f 'tapv[-]$scid')"
        val command =
            "ours() { case \"\$(cat /proc/\$1/cmdline 2>/dev/null)\" in *tapv-\"\"$scid*) return 0;; esac; return 1; }; " +
                "left() { for p in \$pids; do ours \$p && return 0; done; return 1; }; " +
                "pids=\"$found\"; " +
                "for signal in TERM KILL; do " +
                "for p in \$pids; do ours \$p && kill -\$signal \$p; done; " +
                "for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15; do left || exit 0; sleep 0.1; done; " +
                "done; exit 42"
        val result = execResult(serial, "shell", command)
        if (result.exitCode != 0) {
            throw VideoException("scrcpy server ${pid ?: scid} could not be stopped on $serial (exit ${result.exitCode}: ${result.output.trim()})")
        }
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

    open suspend fun removeForward(
        serial: String,
        hostPort: Int,
    ) {
        exec(serial, "forward", "--remove", "tcp:$hostPort")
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

internal fun closeProcessStreams(
    process: Process,
    recordFailure: (Throwable) -> Unit = {},
) {
    try {
        process.outputStream.close()
    } catch (error: Throwable) {
        recordFailure(error)
    }
    try {
        process.inputStream.close()
    } catch (error: Throwable) {
        recordFailure(error)
    }
    try {
        process.errorStream.close()
    } catch (error: Throwable) {
        recordFailure(error)
    }
}

/** The line format [Adb.startLogcat] asks for and [parseLogcatLine] reads. */
internal val LOGCAT_STREAM_FORMAT = listOf("-v", "threadtime", "-v", "epoch", "-v", "uid")

/** `package:com.shop uid:10123`; a shared uid lists its packages on one uid. */
private val PACKAGE_UID = Regex("""package:(\S+)\s+uid:(\d+).*""")

/** Starts an OS process; a `fun interface` so tests can substitute a [FakeProcess]. */
fun interface ProcessStarter {
    fun start(command: List<String>): Process

    /** The command with stderr apart from stdout, for output that must arrive unchanged. */
    fun startSeparated(command: List<String>): Process = ProcessBuilder(command).start()
}

/** The real process starter: the command with merged stderr, exactly as [ProcessBuilder] runs it. */
val DefaultProcessStarter =
    ProcessStarter { command ->
        ProcessBuilder(command).redirectErrorStream(true).start()
    }

/** Bound for reaping an ADB child and its output drain; never unbounded. */
const val ADB_REAP_TIMEOUT_MS = 2_000L

/**
 * Ordinary commands and serial-less calls are exclusive in their lane. Two designated
 * attachment reads may share it. Either residual blocks the entire lane until reaped.
 */
const val ADB_PERMITS_PER_SERIAL = 1

/**
 * Global cap on tokens (in flight plus residual) across all lanes of one runner: devices run
 * their ADB traffic in parallel up to this many, and abandoned processes/drains stay bounded
 * however many devices misbehave. A caller refused here never started, so it retries later;
 * only a started command that left uncertainty quarantines.
 */
const val ADB_GLOBAL_PERMITS = 4

/**
 * How long restored rotation settings must read back unchanged before the restore counts:
 * SystemUI syncs the rotation lock late, from its main thread, which a rotation keeps busy.
 */
const val ROTATION_SETTLE_STABLE_MS = 1_000L

/** Interval between rotation read-backs while settling. */
const val ROTATION_SETTLE_POLL_MS = 200L

/** Bound on settling restored rotation; past it the read-back fails the restore (quarantine). */
const val ROTATION_SETTLE_TIMEOUT_MS = 5_000L

/** Default-display rotation settings; null = the setting is absent on the device. */
data class RotationState(
    val accelerometerRotation: Int?,
    val userRotation: Int?,
)

/** One row of `adb devices`: [rawState] is the tool's own word (`device`, `offline`,
 * `unauthorized`, `recovery`, `no permissions (...)`, ...), [state] its classification. */
data class AdbDevice(
    val serial: String,
    val state: AdbDeviceState,
    val rawState: String,
)

/** What a device is ([Adb.deviceProperties]). */
data class DeviceProperties(
    val apiLevel: Int,
    val manufacturer: String,
    val model: String,
    val emulator: Boolean,
)

private val GETPROP_LINE = Regex("""^\[([^\]]+)]: \[(.*)]$""")

/** [DeviceProperties] from a `getprop` dump (`[key]: [value]` lines). */
internal fun parseDeviceProperties(
    serial: String,
    output: String,
): DeviceProperties {
    val properties =
        output
            .lineSequence()
            .mapNotNull { GETPROP_LINE.matchEntire(it.trim())?.destructured }
            .associate { (key, value) -> key to value }
    val api =
        properties["ro.build.version.sdk"]?.toIntOrNull()
            ?: throw AdbCommandException(serial, listOf("shell", "getprop"), null, output.take(200), "Unreadable API level on $serial")
    return DeviceProperties(
        apiLevel = api,
        manufacturer = properties["ro.product.manufacturer"].orEmpty(),
        model = properties["ro.product.model"].orEmpty(),
        emulator = properties["ro.kernel.qemu"] == "1" || properties["ro.boot.qemu"] == "1",
    )
}

enum class AdbDeviceState {
    /** `device`: connected, authorized and usable. */
    ONLINE,

    /** `offline`: known to adb but not responding (booting, cable, adbd restart). */
    OFFLINE,

    /** `unauthorized`: the device has not accepted this host's USB debugging key. */
    UNAUTHORIZED,

    /** Anything else (`recovery`, `sideload`, `bootloader`, `authorizing`, `no permissions`, ...). */
    OTHER,
}

/** Parses `adb devices` output. Status lines from a starting adb server (`* daemon ...`) and the
 * header are skipped; the state is everything after the serial, since some (`no permissions
 * (...)`) contain spaces. */
internal fun parseAdbDevices(text: String): List<AdbDevice> =
    text
        .lineSequence()
        .map(String::trim)
        .filter { it.isNotEmpty() && !it.startsWith("*") && !it.startsWith("List of devices") }
        .mapNotNull { line ->
            val fields = line.split(WHITESPACE, limit = 2)
            if (fields.size < 2) return@mapNotNull null
            val raw = fields[1].trim()
            val state =
                when (raw) {
                    "device" -> AdbDeviceState.ONLINE
                    "offline" -> AdbDeviceState.OFFLINE
                    "unauthorized" -> AdbDeviceState.UNAUTHORIZED
                    else -> AdbDeviceState.OTHER
                }
            AdbDevice(fields[0], state, raw)
        }.toList()

private val WHITESPACE = Regex("\\s+")
private const val LISTENER_UNBIND_TIMEOUT_MS = 5_000L
private const val LISTENER_UNBIND_POLL_MS = 100L

/** How many times a driver receiver broadcast that reached no receiver (`result=0`) is sent. */
private const val DRIVER_BROADCAST_ATTEMPTS = 3

/** The pause before a resent receiver broadcast, times the attempt number. */
private const val DRIVER_BROADCAST_RETRY_MS = 500L
private val TOP_RESUMED = Regex("topResumedActivity=ActivityRecord\\{\\S+ u\\d+ ([^/\\s]+)/([^\\s}]+)")
private val RESUMED = Regex("mResumedActivity: ActivityRecord\\{\\S+ u\\d+ ([^/\\s]+)/([^\\s}]+)")
private val MOCK_PROVIDER = Regex("([A-Za-z0-9_]+) provider \\[mock\\]:")
private val PROVIDER_NAME = Regex("[A-Za-z0-9_]+")

/** `sha256sum` output: the lowercase hex digest, two spaces, the path. */
private val SHA256SUM_LINE = Regex("""^([0-9a-f]{64})\s+\S.*$""")

/** One `am start` extra: the flag of its type, its key and its value, as separate, unquoted tokens. */
internal fun extraArguments(extra: IntentExtra): List<String> {
    val (flag, value) =
        when (extra.valueCase) {
            IntentExtra.ValueCase.STRING_VALUE -> "--es" to extra.stringValue
            IntentExtra.ValueCase.BOOL_VALUE -> "--ez" to extra.boolValue.toString()
            IntentExtra.ValueCase.INT_VALUE -> "--ei" to extra.intValue.toString()
            IntentExtra.ValueCase.LONG_VALUE -> "--el" to extra.longValue.toString()
            IntentExtra.ValueCase.FLOAT_VALUE -> "--ef" to extra.floatValue.toString()
            IntentExtra.ValueCase.URI_VALUE -> "--eu" to extra.uriValue
            else -> throw IllegalArgumentException("Intent extra ${extra.key} has no value")
        }
    return listOf(flag, extra.key, value)
}

private val SHELL_SAFE = Regex("[A-Za-z0-9_@%+=:,./-]+")

/** Where Tap has Android write a heap dump: shell may create and remove files there. */
internal val HEAP_DUMP_OUTPUT = Regex("/data/local/tmp/tap-[0-9a-f]{32}\\.hprof")

/** Where Tap has simpleperf or ART write an app profile. */
internal val APP_PROFILE_OUTPUT = Regex("/data/local/tmp/tap-[0-9a-f]{32}\\.(perf\\.data|trace)")

/** An Android package name: dot-separated Java identifiers, safe to put in a shell script as is. */
val ANDROID_PACKAGE_NAME = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

/** What one [Adb.startPerformanceLoop] reads. */
enum class PerformanceLoop {
    /** `dumpsys gfxinfo <package> framestats`. */
    FRAMES,

    /** `dumpsys meminfo <pid>` of the package's main process. */
    MEMORY,

    /** `/proc/<pid>/stat` and `/proc/<pid>/status` of the package's main process. */
    PROCESS,
}
private val WIFI_SHELL_DENIED = Regex("""java\.lang\.SecurityException: Uid \d+ does not have access to connect-network wifi command(?: \(or such command doesn't exist\))?""")

/**
 * Quotes one argument for the device shell that `adb shell` hands its joined command line to
 * (POSIX `sh`, like Python's `shlex.quote`): tokens made only of safe characters pass through
 * unchanged, anything else is single-quoted with embedded `'` spelled `'\''`.
 */
fun shellQuote(token: String): String = if (SHELL_SAFE.matches(token)) token else "'" + token.replace("'", "'\\''") + "'"

/** A device file as `stat` reports it; [sizeBytes] is -1 when unreadable. */
data class DeviceFileInfo(
    val regular: Boolean,
    val sizeBytes: Long,
)
