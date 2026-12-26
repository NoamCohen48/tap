package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.DetachRequest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Immutable per-device close bounds. Injected at construction; tests create isolated [Device]
 * instances (via an isolated [TapConnection] carrying these bounds) with short bounds instead of
 * mutating shared state, so parallel test runs stay deterministic. Defaults cover production
 * (admitted-operation drain + 120 s DetachDevice deadline + margin).
 */
internal data class DeviceBounds(
    val drainMs: Long = 130_000L,
    val detachOuterMs: Long = 130_000L,
)

/**
 * When calls on [device] may run and how it detaches: it admits operations, counts them, drains
 * them before the one `Detach` RPC, and fails closed when they do not end.
 */
internal class DeviceLifecycle(
    private val device: Device,
    private val bounds: DeviceBounds,
) {
    private val ownerConnection get() = device.ownerConnection
    private val client get() = ownerConnection.client
    private val attachedDeviceId get() = device.attachedDeviceId
    private val serial get() = device.serial

    private val stateMutex = Mutex()
    private var activeOps = 0
    private var drain: CompletableDeferred<Unit>? = null
    private val detachStarted = AtomicBoolean(false)
    private var detachDeferred: CompletableDeferred<String?>? = null
    private val connectionInvalid = AtomicBoolean(false)
    private val connectionInvalidCause = AtomicReference<Throwable?>(null)
    private val audioCalls: MutableSet<Job> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    // Explicitly owned fail-closed scope: SupervisorJob + IO, one per Device, never GlobalScope.
    // It hosts at most one fail-closed job (drain-timeout path only) and is cancelled after
    // every terminal close path, so no background work outlives the handle.
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var failClosedJob: Job? = null

    /** True once the drain-timeout path launched its fail-closed job. Test-observable. */
    val failClosedStarted: Boolean get() = failClosedJob != null

    /** The fail-closed job, if launched. Test-observable (must be terminal after fail-closed). */
    val failClosedHandle: Job? get() = failClosedJob

    /** True once the owned cleanup scope terminated. Test-observable. */
    val cleanupTerminated: Boolean get() = cleanupScope.coroutineContext[Job]?.isCompleted == true

    /** True once [detachAndReport] started (new operations are rejected locally). */
    val isDetached: Boolean get() = detachStarted.get()

    /** [Device.detachAndReport]: what it waits for, and how it fails closed. */
    suspend fun detachAndReport(): String? {
        ensureTapBound("Device.detach")
        if (DeviceAdmission.holds(device)) {
            throw TapUsageException("Device($serial).detach invoked from its own admitted operation; refusing to self-wait")
        }
        val deferred: CompletableDeferred<String?>
        val isOwner: Boolean
        withContext(NonCancellable) {
            stateMutex.withLock {
                val existing = detachDeferred
                if (existing != null) {
                    deferred = existing
                    isOwner = false
                } else {
                    deferred = CompletableDeferred()
                    detachDeferred = deferred
                    detachStarted.set(true)
                    if (activeOps > 0) drain = CompletableDeferred()
                    isOwner = true
                }
            }
            // An injection lasts until its input ends; detach stops it instead of draining it.
            audioCalls.forEach { it.cancel() }
        }
        if (!isOwner) {
            return withContext(NonCancellable) { deferred.await() }
        }
        return withContext(NonCancellable) {
            val toDrain = stateMutex.withLock { drain }
            if (toDrain != null) {
                val drained = withTimeoutOrNull(bounds.drainMs) { toDrain.await() }
                if (drained == null) {
                    // Fail closed: report the drain timeout immediately and let exactly one
                    // owned job tear the connection down. The shared completion stays pending
                    // until registry removal, so duplicates share the same terminal failure.
                    val failClosed =
                        ServerException(
                            "DEADLINE_EXCEEDED",
                            "device $serial detach drain timed out after ${bounds.drainMs}ms " +
                                "with admitted operations still in flight; fail-closed: best-effort DetachDevice " +
                                "for this device only (the client connection and other devices stay attached)",
                        )
                    launchFailClosed(failClosed, deferred)
                    throw failClosed
                }
            }
            try {
                val detail = boundedDetach()
                deferred.complete(detail)
                detail
            } catch (primary: Throwable) {
                deferred.completeExceptionally(primary)
                throw primary
            } finally {
                runCatching { ownerConnection.unregister(device) }
                runCatching { cleanupScope.cancel() }
            }
        }
    }

    /**
     * Admits one operation: rejects locally when detach started ([TapUsageException]) or the
     * connection liveness stream ended ([ServerException] `UNAVAILABLE`), then counts the
     * operation until [block] finishes. Admission carries a coroutine-context token
     * ([DeviceAdmission]): a nested call for the same device runs inline without double
     * counting, so compound helpers ([Device.awaitUntil] conditions, `Element`/`ElementWait` terminal
     * calls, [App] calls) never deadlock and close-drain accounting stays exact. Release is
     * cancellation-safe and wakes a closing waiter when the last admitted operation leaves.
     */
    suspend fun <T> admitted(
        operation: String,
        block: suspend () -> T,
    ): T {
        if (DeviceAdmission.holds(device)) {
            return block()
        }
        stateMutex.withLock {
            if (detachStarted.get()) {
                throw TapUsageException("Device($serial) is closed; $operation rejected")
            }
            connectionInvalidCause.get()?.let { cause ->
                throw ServerException(
                    "UNAVAILABLE",
                    "client connection ${ownerConnection.id} liveness stream ended; $operation on $serial rejected (${cause.message})",
                    cause,
                )
            }
            if (connectionInvalid.get()) {
                throw ServerException(
                    "UNAVAILABLE",
                    "client connection ${ownerConnection.id} liveness stream ended; $operation on $serial rejected",
                )
            }
            try {
                ownerConnection.ensureUsable(operation)
            } catch (invalid: ServerException) {
                markConnectionInvalid(invalid.cause ?: invalid)
                throw invalid
            }
            activeOps++
        }
        try {
            return withContext(DeviceAdmission.including(device)) { block() }
        } finally {
            withContext(NonCancellable) {
                stateMutex.withLock {
                    activeOps--
                    if (detachStarted.get() && activeOps == 0) {
                        drain?.complete(Unit)
                    }
                }
            }
        }
    }

    /** Marks this handle invalid after the connection liveness stream ended unexpectedly. */
    fun markConnectionInvalid(cause: Throwable) {
        connectionInvalid.set(true)
        connectionInvalidCause.compareAndSet(null, cause)
    }

    /** Runs a microphone or listening call so that [detachAndReport] can stop it: open-ended, it would never drain. */
    suspend fun <T> stoppedByDetach(
        what: String,
        block: suspend () -> T,
    ): T =
        coroutineScope {
            val call = async { block() }
            audioCalls += call
            if (detachStarted.get()) call.cancel()
            try {
                call.await()
            } catch (cancelled: CancellationException) {
                ensureActive()
                if (!detachStarted.get()) throw cancelled
                throw TapException("$what on $serial was stopped: the device was detached")
            } finally {
                audioCalls -= call
            }
        }

    /** One bounded AttachedDevice Detach RPC (120 s gRPC deadline under the per-instance outer bound). */
    private suspend fun boundedDetach(): String? {
        val response =
            try {
                withTimeout(bounds.detachOuterMs) {
                    mapped(serial) {
                        client.devices
                            .withDeadlineAfter(120, TimeUnit.SECONDS)
                            .detach(
                                DetachRequest
                                    .newBuilder()
                                    .setClientConnectionId(ownerConnection.id)
                                    .setAttachedDeviceId(attachedDeviceId)
                                    .build(),
                            )
                    }
                }
            } catch (bound: TimeoutCancellationException) {
                throw ServerException(
                    "DEADLINE_EXCEEDED",
                    "device $serial detach timed out after ${bounds.detachOuterMs}ms " +
                        "(outer bound past the 120s DetachDevice deadline)",
                    bound,
                )
            }
        return if (response.clean) null else response.detail
    }

    /**
     * Launches the exactly-once fail-closed teardown on the owned [cleanupScope]: one bounded,
     * best-effort `Detach` for this device, then registry removal, then the shared
     * terminal [failure]. A detach failure (or quarantine detail) is suppressed into [failure]
     * without stranding removal or scope cancellation; nothing escapes as an unhandled
     * exception, and the owner connection is never closed from here.
     */
    private fun launchFailClosed(
        failure: ServerException,
        deferred: CompletableDeferred<String?>,
    ) {
        failClosedJob =
            cleanupScope.launch {
                try {
                    boundedDetach()?.let { detail ->
                        failure.addSuppressed(TapException("$serial quarantined on fail-closed detach: $detail"))
                    }
                } catch (failed: Throwable) {
                    if (failed !== failure) runCatching { failure.addSuppressed(failed) }
                }
                runCatching { ownerConnection.unregister(device) }
                runCatching { deferred.completeExceptionally(failure) }
                runCatching { cleanupScope.cancel() }
            }
    }
}

/**
 * Coroutine-context token marking the body of admitted [Device] operations: every device whose
 * operation encloses the current coroutine, so an operation on B nested inside one on A keeps
 * A admitted. Nested helpers for an admitted device observe it and run inline (no double
 * count, no deadlock); [Device] close observes it and fails immediately instead of waiting
 * for itself.
 */
internal class DeviceAdmission private constructor(
    val devices: Set<Device>,
) : CoroutineContext.Element {
    companion object Key : CoroutineContext.Key<DeviceAdmission> {
        suspend fun holds(device: Device): Boolean = currentCoroutineContext()[Key]?.devices?.contains(device) == true

        suspend fun including(device: Device): DeviceAdmission = DeviceAdmission(currentCoroutineContext()[Key]?.devices.orEmpty() + device)
    }

    override val key: CoroutineContext.Key<*> get() = Key
}
