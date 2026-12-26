package io.github.noamcohen48.tap.host

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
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
 * Runs the host's ADB processes: admission to a serial's lane, the output drain, the deadline and
 * the bounded reap. It knows no command; [Adb] and its command families build those.
 */
internal class AdbProcessRunner(
    private val processStarter: ProcessStarter,
    private val hooks: AdbHooks,
) {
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
    suspend fun admittedTokenCount(): Int =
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
    suspend fun run(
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
        val effect = currentCoroutineContext()[DeviceEffect]?.takeUnless { currentCoroutineContext()[AttachmentRead] != null || isDeviceRead(command) }
        // Install cleanup ownership before returning to the caller's cancellable context. A
        // cancellation while start() is returning cannot discard an already-created child.
        try {
            val caller = currentCoroutineContext()
            withContext(NonCancellable) {
                process = withContext(Dispatchers.IO) {
                    beforeProcessStart?.invoke()
                    caller.ensureActive()
                    processStarter.start(command).also { effect?.sent() }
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
                // adb's own `error:` (the device went away) is not the device's answer.
                if (process.exitValue() == 0 || !text.trimStart().startsWith("error:")) effect?.answered()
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
}

// Only specific, read-only attachment commands opt in, never their enclosing operation
// (which may also wake the device, install packages or recover a stale session).
internal object AttachmentRead : CoroutineContext.Element, CoroutineContext.Key<AttachmentRead> {
    override val key: CoroutineContext.Key<*> get() = this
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
