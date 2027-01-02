package io.github.noamcohen48.tap.host

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

/** The driver's application package (a shell APK: `versionName` = the engine version). */
const val DRIVER_PACKAGE = "io.github.noamcohen48.tap.driver"

/** The driver's instrumentation package, which carries the driver code. AGP stamps no version
 * on it (`versionName=null`, `versionCode=0`); its build is what the handshake reports. */
const val DRIVER_TEST_PACKAGE = "$DRIVER_PACKAGE.test"

/** The driver app's notification listener (the notification commands), as a flattened component. */
const val DRIVER_NOTIFICATION_LISTENER = "$DRIVER_PACKAGE/$DRIVER_PACKAGE.TapNotificationListener"

/**
 * Whether [packageName] is one of Tap's own driver packages. They are never an app under test or
 * a lifecycle target: stopping, clearing or uninstalling them would kill the device session.
 */
fun isDriverPackage(packageName: String): Boolean = packageName == DRIVER_PACKAGE || packageName == DRIVER_TEST_PACKAGE

const val DRIVER_TEST_RUNNER = "$DRIVER_TEST_PACKAGE/androidx.test.runner.AndroidJUnitRunner"
const val DEVICE_PORT = 27183
val DEVICE_PORT_RANGE = 27183..27187

/** How long one driver start attempt waits for the instrumentation's `TAP_READY` marker. */
const val DRIVER_READINESS_TIMEOUT_MS = 10_000L

const val LATE_MUTATION_QUARANTINE = "UNINTERRUPTIBLE_MUTATION_RESET_REQUIRED"

/**
 * Cleanup-step equivalent of `runCatching(block).onFailure(record)`, except coroutine
 * cancellation always rethrows instead of being recorded. `runCatching` catches
 * `CancellationException` — including a `withTimeoutOrNull` bound firing — which would convert
 * "cleanup exceeded its bound" into a misleading recorded failure and defeat the bound.
 * Non-cancellation failures are passed to [record] (usually `firstFailure = firstFailure ?: it`).
 */
internal suspend inline fun cleanupStep(
    record: (Throwable) -> Unit,
    block: () -> Unit,
) {
    try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        record(error)
    }
}

/** One AUT process identity: PID plus its `/proc` start token. PID alone is never identity. */
data class ProcessObservation(
    val pid: Int,
    val startToken: String,
)

/** The `am instrument` child that hosts a running driver, plus its captured output. */
data class RunningInstrumentation(
    val process: Process,
    val output: StringBuilder,
    val outputDrain: Job,
    val devicePort: Int,
    val driverInstanceId: String,
    internal val drainScope: CoroutineScope,
    internal val logSink: java.util.concurrent.atomic.AtomicReference<(String) -> Unit> =
        java.util.concurrent.atomic
            .AtomicReference({}),
)

suspend fun isPortListening(
    adb: Adb,
    serial: String,
    port: Int,
): Boolean = adb.isPortListening(serial, port)

enum class ResetRecoveryAction {
    REBOOT,
    COMPLETE,
}

fun resetRecoveryAction(
    record: SessionJournal,
    currentBootId: String,
): ResetRecoveryAction {
    require(record.state == JournalState.QUARANTINED && record.resetRequired) {
        "Journal does not require reset recovery"
    }
    val startedBootId = record.resetStartedBootId
    if (startedBootId == null) {
        require(record.bootId == currentBootId) {
            "Reset was not durably started before boot identity changed"
        }
        return ResetRecoveryAction.REBOOT
    }
    require(record.bootId == startedBootId) { "Reset origin does not match quarantined boot identity" }
    return if (currentBootId == startedBootId) ResetRecoveryAction.REBOOT else ResetRecoveryAction.COMPLETE
}

/**
 * Starts the driver instrumentation and waits up to [readinessTimeoutMs] for its `TAP_READY`
 * marker, walking the reserved port range when a port is occupied. [onStarting] runs before each
 * attempt so the caller can journal the port.
 *
 * An attempt that ends unready for any other reason (the instrumentation exited, or printed no
 * marker in time) is tried once more on the same port before it fails the start: starting the
 * instrumentation changes nothing on the device the cleanup does not undo, and a driver package
 * that was being replaced or killed as the attempt began (another tool's install, Android
 * force-stopping it after the previous instrumentation) leaves exactly that. The failure says
 * which of the two it was, with what the instrumentation printed. Extra instrumentation arguments (fault points, heartbeat overrides) go in
 * [driverArguments]; the driver logs [logSink] line by line.
 *
 * Each attempt owns its process and drain until it hands them to the returned
 * [RunningInstrumentation]: cancellation or failure before the handoff force-stops, kills,
 * reaps and drains boundedly in NonCancellable cleanup, so no attempt can leak a child.
 */
suspend fun startDriverWithRetry(
    adb: Adb,
    serial: String,
    sessionId: String,
    generation: Long,
    encodedSecret: String,
    overallDeadlineNanos: Long? = null,
    driverArguments: Map<String, String> = emptyMap(),
    logSink: (String) -> Unit = ::println,
    processStarter: ProcessStarter = DefaultProcessStarter,
    readinessTimeoutMs: Long = DRIVER_READINESS_TIMEOUT_MS,
    onStarting: (Int) -> Unit,
): RunningInstrumentation {
    var lastOutput = ""
    var devicePort = DEVICE_PORT_RANGE.first
    var unreadyRetried = false
    while (true) {
        if (overallDeadlineNanos != null && System.nanoTime() >= overallDeadlineNanos) {
            throw DriverStartException("Driver startup on $serial exceeded its containing deadline")
        }
        onStarting(devicePort)
        lateinit var process: Process
        // Creation and ownership installation are one non-cancellable step. If cancellation
        // arrives after the OS child exists but before start() returns, the returned Process
        // cannot be discarded before the attempt's finally owns it.
        withContext(NonCancellable) {
            process =
                withContext(Dispatchers.IO) {
                    processStarter.start(
                        listOf(adb.executable, "-s", serial, "shell") +
                            // `adb shell` joins its arguments and the device `sh` re-parses them,
                            // so every token is shell-quoted: a value holding `;`, `$` or a space
                            // stays one argument instead of becoming a command.
                            listOf(
                                "am",
                                "instrument",
                                "-w",
                                "-r",
                                "-e",
                                "class",
                                "io.github.noamcohen48.tap.driver.TapDriverServerTest",
                                "-e",
                                "tapSession",
                                sessionId,
                                "-e",
                                "tapGeneration",
                                generation.toString(),
                                "-e",
                                "tapSecret",
                                encodedSecret,
                                "-e",
                                "tapPort",
                                devicePort.toString(),
                                *driverArguments.flatMap { (key, value) -> listOf("-e", key, value) }.toTypedArray(),
                                DRIVER_TEST_RUNNER,
                            ).map(::shellQuote),
                    )
                }
        }
        val output = StringBuilder()
        val activeLog =
            java.util.concurrent.atomic
                .AtomicReference(logSink)
        val markerPrefix = "TAP_READY session=$sessionId generation=$generation port=$devicePort instance="
        // The drain looks at each line once; it completes with the instance ID, or null when the
        // output ends (the instrumentation exited) without the marker.
        val ready = CompletableDeferred<String?>()
        val drainScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val outputDrain =
            drainScope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        process.inputStream.bufferedReader().forEachLine { line ->
                            synchronized(output) {
                                output.appendLine(line)
                                if (output.length > 65_536) output.delete(0, output.length - 65_536)
                            }
                            activeLog.get().invoke(line)
                            if (!ready.isCompleted && markerPrefix in line) {
                                ready.complete(line.substringAfter(markerPrefix).trim())
                            }
                        }
                    }
                } finally {
                    ready.complete(null)
                }
            }
        var handedOff = false
        var attemptCleanupError: Throwable? = null
        val attemptStartNanos = System.nanoTime()
        var exited = false
        try {
            currentCoroutineContext().ensureActive()
            val deadline =
                minOf(
                    attemptStartNanos + readinessTimeoutMs * 1_000_000L,
                    overallDeadlineNanos ?: Long.MAX_VALUE,
                )
            val remainingMs = (deadline - System.nanoTime()) / 1_000_000L
            val instanceId = if (remainingMs > 0) withTimeoutOrNull(remainingMs) { ready.await() } else null
            if (!instanceId.isNullOrEmpty()) {
                handedOff = true
                return RunningInstrumentation(process, output, outputDrain, devicePort, instanceId, drainScope, activeLog)
            }
            // Completed without an instance: the output ended, so the instrumentation exited.
            exited = ready.isCompleted
        } finally {
            if (!handedOff) {
                attemptCleanupError = cleanupAttempt(adb, serial, process, outputDrain, drainScope)
            }
        }
        // A cancelled waiter propagated through the finally above; only a genuinely unready
        // driver reaches the port-occupancy diagnosis.
        attemptCleanupError?.let { throw it }
        lastOutput = synchronized(output) { output.toString() }
        if ("already registered" in lastOutput) {
            throw DriverStartException("Another UiAutomation instrumentation session is active on $serial")
        }
        if ("BindException" !in lastOutput || "EADDRINUSE" !in lastOutput) {
            val seconds = (System.nanoTime() - attemptStartNanos) / 1_000_000_000.0
            val how =
                if (exited) {
                    "exited after %.1f s without becoming ready".format(seconds)
                } else {
                    "was not ready after %.1f s".format(seconds)
                }
            val printed = lastOutput.trim().ifEmpty { "(no output)" }
            if (!unreadyRetried && (overallDeadlineNanos == null || System.nanoTime() < overallDeadlineNanos)) {
                unreadyRetried = true
                logSink("Driver instrumentation on $serial $how; starting it once more: $printed")
                continue
            }
            throw DriverStartException("Driver instrumentation on $serial $how, twice; it printed: $printed")
        }
        if (!isPortListening(adb, serial, devicePort)) {
            throw DriverStartException("Driver on $serial reported EADDRINUSE but the port was free after verified driver death")
        }
        if (devicePort == DEVICE_PORT_RANGE.last) break
        devicePort++
    }
    throw DriverStartException("Driver on $serial failed to bind any reserved port: $lastOutput")
}

/**
 * Best-effort cleanup of one instrumentation attempt that never reached handoff: force-stop
 * and verify, kill and reap the child, close its stream, join the drain boundedly. Runs in
 * NonCancellable cleanup (a cancelled waiter is already propagating) and never throws: the
 * first failure is returned so the caller can abort the retry loop after diagnosing the output.
 */
private suspend fun cleanupAttempt(
    adb: Adb,
    serial: String,
    process: Process,
    outputDrain: Job,
    drainScope: CoroutineScope,
): Throwable? =
    withContext(NonCancellable) {
        var failure: Throwable? = null
        cleanupStep({ failure = failure.and(it) }) { forceStopDriverAndVerify(adb, serial) }
        cleanupStep({ failure = failure.and(it) }) {
            if (process.isAlive) process.destroyForcibly()
        }
        withContext(Dispatchers.IO) {
            cleanupStep({ failure = failure.and(it) }) {
                if (!process.waitFor(3, TimeUnit.SECONDS)) {
                    throw HostProcessSurvivedException(serial, "Instrumentation child survived failed startup cleanup on $serial")
                }
            }
        }
        closeProcessStreams(process) { failure = failure.and(it) }
        val drainCompleted =
            withTimeoutOrNull(1_000) {
                outputDrain.join()
                true
            } == true
        if (!drainCompleted || !outputDrain.isCompleted) {
            failure =
                failure.and(HostProcessSurvivedException(serial, "Instrumentation output drain survived failed startup cleanup on $serial"))
        }
        drainScope.cancel()
        failure
    }

/** Force-stops the driver package, verifies it is gone, and reaps the instrumentation child. */
suspend fun cleanupInstrumentation(
    adb: Adb,
    serial: String,
    running: RunningInstrumentation,
) {
    var driverFailure: Throwable? = null
    cleanupStep({ driverFailure = it }) { forceStopDriverAndVerify(adb, serial) }
    cleanupStep({ driverFailure = driverFailure.and(it) }) { cleanupInstrumentationProcess(serial, running) }
    driverFailure?.let { throw it }
}

/** Reap only this host child; never force-stop a newer driver after ownership has changed. */
internal suspend fun cleanupInstrumentationProcess(
    serial: String,
    running: RunningInstrumentation,
) {
    var driverFailure: Throwable? = null
    cleanupStep({ driverFailure = driverFailure.and(it) }) {
        if (running.process.isAlive) running.process.destroyForcibly()
    }
    withContext(Dispatchers.IO) {
        cleanupStep({ driverFailure = driverFailure.and(it) }) {
            if (!running.process.waitFor(3, TimeUnit.SECONDS)) {
                throw HostProcessSurvivedException(serial, "Instrumentation child survived cleanup on $serial")
            }
        }
    }
    closeProcessStreams(running.process) { driverFailure = driverFailure.and(it) }
    val drainCompleted =
        withTimeoutOrNull(1_000) {
            running.outputDrain.join()
            true
        } == true
    if (!drainCompleted || !running.outputDrain.isCompleted) {
        driverFailure = driverFailure.and(HostProcessSurvivedException(serial, "Instrumentation output drain survived cleanup on $serial"))
    }
    running.drainScope.cancel()
    driverFailure?.let { throw it }
}

/**
 * Reconciles the on-disk journal with the device before a new session: proves the old driver
 * identity is dead, removes only journal-owned forwards, and quarantines anything it cannot
 * prove (corrupt journal, changed boot, out-of-range port, existing quarantine).
 *
 * When the device is provably not the one the journal is about ([isOfAnotherDevice]), nothing of that
 * session can be on it: the journal closes, whatever its state, and its settings are not written to it.
 */
suspend fun recoverJournal(
    adb: Adb,
    serial: String,
    bootId: String,
    store: SessionJournalStore,
    allowResetRecovery: Boolean = false,
    inspect: Boolean = false,
): SessionJournal? {
    var record =
        try {
            store.read()
        } catch (foreign: ForeignJournalException) {
            // Another engine's open session: its record stays as it is for that engine to recover.
            throw foreign
        } catch (error: Throwable) {
            forceStopDriverAndVerify(adb, serial)
            val preserved = store.preserveCorrupt()
            store.replaceCorruptWith(
                SessionJournal(
                    state = JournalState.QUARANTINED,
                    serial = serial,
                    bootId = bootId,
                    sessionId = UUID.randomUUID().toString(),
                    generation = 0,
                    devicePort = DEVICE_PORT,
                    quarantineReason = "SESSION_JOURNAL_CORRUPT: the unreadable journal is kept as ${preserved?.fileName}",
                ),
            )
            val corrupt = CorruptJournalException(serial, "Corrupt journal on $serial quarantined; no forwards were removed", error)
            if (inspect) return store.read() ?: throw corrupt
            throw corrupt
        }
    if (record == null) {
        forceStopDriverAndVerify(adb, serial)
        return null
    }
    // Both are enforced by SessionJournalStore.read's validation; a violation here is a bug.
    check(record.serial == serial) { "Journal serial does not match leased device" }
    check(record.version == 1) { "Unsupported journal version: ${record.version}" }
    val unfinished = record.state != JournalState.CLOSED || record.savedState.isNotEmpty()
    if (unfinished && record.isOfAnotherDevice(adb)) {
        forceStopDriverAndVerify(adb, serial)
        // By both ports: the new device may use the host port for something else.
        val old = record
        adb
            .forwards(serial)
            .filter { it.devicePort == old.devicePort && (old.hostPort == null || it.hostPort == old.hostPort) }
            .forEach { removeExactForward(adb, serial, it.hostPort, it.devicePort) }
        return SessionJournal(
            state = JournalState.CLOSED,
            serial = serial,
            bootId = record.bootId,
            sessionId = record.sessionId,
            generation = record.generation,
            devicePort = record.devicePort,
            savedState = stateBeyondDevice(record),
            deviceIdentity = record.deviceIdentity,
        ).also(store::write)
    }
    // A shell helper that may still hold a device-wide microphone policy is stopped first, by its
    // journaled token, whatever the journal state; a reboot already ended it.
    val microphoneToken = record.microphoneToken
    if (microphoneToken != null) {
        try {
            if (record.bootId == bootId) adb.microphone.stopInjector(serial, microphoneToken)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // An existing quarantine keeps its own reason; the token stays for the next attempt.
            if (record.state != JournalState.QUARANTINED) store.write(record.quarantined("MICROPHONE_CLEANUP_UNCERTAIN: ${failure.message}"))
            throw DeviceQuarantinedException(serial, "Could not recover microphone injection on $serial", failure)
        }
        record = record.copy(microphoneToken = null).also(store::write)
    }
    if (record.state == JournalState.QUARANTINED) {
        if (
            allowResetRecovery && record.resetRequired &&
            record.quarantineReason == LATE_MUTATION_QUARANTINE
        ) {
            return record
        }
        if (record.restoreRetryable || (inspect && !record.resetRequired)) {
            // Only the saved state is unproven, or the caller inspects the device: stop whatever
            // driver is left and drop the journal's forwards; the caller writes the state again
            // (retryRestore) or opens an inspection session.
            forceStopDriverAndVerify(adb, serial)
            removeJournalForwards(adb, serial, record)
            return record
        }
        throw DeviceQuarantinedException(
            serial,
            "Device $serial is quarantined by its session journal" +
                (record.quarantineReason?.let { ": $it" } ?: ""),
        )
    }
    if (record.devicePort !in DEVICE_PORT_RANGE) {
        store.write(record.quarantined("JOURNAL_PORT_OUT_OF_RANGE: tcp:${record.devicePort}"))
        throw DeviceQuarantinedException(
            serial,
            "Journal device port on $serial is outside the reserved framework range; device quarantined",
        )
    }

    if (record.state != JournalState.CLOSED) {
        if (record.bootId != bootId) {
            store.write(record.quarantined("BOOT_CHANGED: the device rebooted during a session"))
            throw DeviceQuarantinedException(serial, "Active journal boot identity on $serial changed; device quarantined")
        }
        forceStopDriverAndVerify(adb, serial, record.driverPid, record.driverStartToken)
        removeJournalForwards(adb, serial, record)
        if (adb.bootId(serial) != bootId) {
            store.write(record.quarantined("BOOT_CHANGED: the device rebooted during recovery"))
            throw DeviceQuarantinedException(serial, "Boot identity on $serial changed during recovery; device quarantined")
        }
        // A session that was inspecting a quarantined device died: the device goes back to it.
        record.inspectedQuarantine?.let { reason ->
            val requarantined = record.quarantined(reason)
            store.write(requarantined)
            if (inspect) return requarantined
            throw DeviceQuarantinedException(serial, "Device $serial is quarantined by its session journal: $reason")
        }
        val closed =
            record.copy(
                state = JournalState.CLOSED,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
        store.write(closed)
        return closed
    }

    forceStopDriverAndVerify(adb, serial, record.driverPid, record.driverStartToken)
    if (record.runtimeIdle) {
        removeJournalForwards(adb, serial, record)
        return record.copy(runtimeIdle = false, updatedAtEpochMs = System.currentTimeMillis()).also(store::write)
    }
    return record
}

/** [this] as QUARANTINED for [reason]; an inspected quarantine keeps its own reason too. */
private fun SessionJournal.quarantined(reason: String): SessionJournal =
    copy(
        state = JournalState.QUARANTINED,
        runtimeIdle = false,
        quarantineReason = inspectedQuarantine?.let { if (it == reason) it else "$reason (quarantined before: $it)" } ?: reason,
        inspectedQuarantine = null,
        updatedAtEpochMs = System.currentTimeMillis(),
    )

/** Removes the forward [record] journaled, or every forward to its device port when none was. */
private suspend fun removeJournalForwards(
    adb: Adb,
    serial: String,
    record: SessionJournal,
) {
    if (record.hostPort != null) {
        removeExactForward(adb, serial, record.hostPort, record.devicePort)
    } else {
        adb
            .forwards(serial)
            .filter { it.devicePort == record.devicePort }
            .forEach { removeExactForward(adb, serial, it.hostPort, record.devicePort) }
    }
}

suspend fun forceStopDriverAndVerify(
    adb: Adb,
    serial: String,
    oldPid: Int? = null,
    oldStartToken: String? = null,
) {
    // A bound notification listener would bring the driver's process back after the stop.
    adb.state.releaseDriverNotificationListener(serial)
    adb.activities.forceStop(serial, DRIVER_PACKAGE)
    val deadline = System.nanoTime() + 5_000_000_000L
    while (System.nanoTime() < deadline) {
        val packageGone = adb.processIds(serial, DRIVER_PACKAGE).isEmpty()
        val oldIdentityGone =
            if (oldPid != null && oldStartToken != null) {
                processIdentityIsGone(adb, serial, oldPid, oldStartToken)
            } else {
                true
            }
        if (packageGone && oldIdentityGone) return
        delay(50)
    }
    throw DriverStartException("Driver process on $serial survived package force-stop")
}

private suspend fun processIdentityIsGone(
    adb: Adb,
    serial: String,
    pid: Int,
    startToken: String,
): Boolean =
    when (val stat = adb.processStat(serial, pid)) {
        Adb.ProcessStat.Gone -> true
        is Adb.ProcessStat.Live -> stat.startToken != startToken // the PID was reused by a new process
    }

suspend fun processStartToken(
    adb: Adb,
    serial: String,
    pid: Int,
): String =
    when (val stat = adb.processStat(serial, pid)) {
        Adb.ProcessStat.Gone -> throw DriverStartException("Process $pid on $serial exited before its start token was read")
        is Adb.ProcessStat.Live -> stat.startToken
    }

suspend fun removeExactForward(
    adb: Adb,
    serial: String,
    hostPort: Int,
    devicePort: Int,
) {
    val existing = adb.forwards(serial).firstOrNull { it.hostPort == hostPort } ?: return
    if (existing.devicePort != devicePort) {
        throw DeviceQuarantinedException(serial, "Journal forward tcp:$hostPort on $serial does not target expected tcp:$devicePort")
    }
    adb.removeForward(serial, hostPort)
    if (adb.forwards(serial).any { it.hostPort == hostPort }) {
        throw DeviceQuarantinedException(serial, "Forward tcp:$hostPort on $serial survived exact removal")
    }
}

/** Waits (up to [timeoutMs]) for exactly one process of [packageName] and reads its identity. */
suspend fun observeProcess(
    adb: Adb,
    serial: String,
    packageName: String,
    timeoutMs: Long = 30_000,
): ProcessObservation {
    val deadline = System.nanoTime() + timeoutMs * 1_000_000L
    var lastFailure = "AUT process was absent"
    while (System.nanoTime() < deadline) {
        val pids = adb.processIds(serial, packageName)
        if (pids.size == 1) {
            val pid = pids.single()
            when (val stat = runCatching { adb.processStat(serial, pid, timeoutMs = 5_000) }.getOrNull()) {
                is Adb.ProcessStat.Live -> return ProcessObservation(pid, stat.startToken)
                Adb.ProcessStat.Gone -> lastFailure = "AUT PID $pid exited before its start token was observed"
                null -> lastFailure = "Unable to read /proc stat for PID $pid"
            }
        } else {
            lastFailure = "Expected one AUT process, got $pids"
        }
        delay(50)
    }
    throw AppLifecycleException("$lastFailure on $serial")
}

/**
 * Connects and authenticates, retrying until the driver accepts or the deadline passes. Only
 * transient failures are retried: a refused connect or an I/O failure before the driver's
 * `CHALLENGE` (a forward whose driver is not listening yet accepts and then closes). A
 * [DriverHandshakeException] (authentication, identity or version mismatch), any other failure,
 * and cancellation propagate at once.
 */
suspend fun connectWithRetry(
    hostPort: Int,
    sessionId: String,
    generation: Long,
    secret: ByteArray,
    overallDeadlineNanos: Long? = null,
    serial: String? = null,
    heartbeatIntervalMs: Long = DEFAULT_HEARTBEAT_INTERVAL_MS,
): DriverClient {
    val deadline =
        minOf(
            System.nanoTime() + 20_000_000_000L,
            overallDeadlineNanos ?: Long.MAX_VALUE,
        )
    var lastError: Throwable? = null
    while (System.nanoTime() < deadline) {
        try {
            return DriverClient.connect(hostPort, sessionId, generation, secret, overallDeadlineNanos, serial, heartbeatIntervalMs)
        } catch (transient: IOException) {
            lastError = transient
            delay(100)
        }
    }
    throw DriverStartException("Driver did not accept a connection before the deadline", lastError)
}
