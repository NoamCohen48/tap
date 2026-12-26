package io.github.noamcohen48.tap.daemon.core

import io.github.noamcohen48.tap.api.v1.Activity
import io.github.noamcohen48.tap.api.v1.CallStarted
import kotlinx.coroutines.Job

/**
 * One client talking to the daemon. Every attached device belongs to it; when it ends, all owned
 * devices are detached. An observed connection ([holdIdleMs] null) ends with its Observe stream; a
 * held one ends [holdIdleMs] after the last call that named it (`.docs/agent-surface.md`).
 *
 * All mutable state is guarded by the owning [TapDaemon]'s lifecycle lock; transitions are
 * short non-suspending synchronized blocks, never held across suspension.
 */
class ConnectedClient internal constructor(
    val id: String,
    val name: String,
    /** Set for a held connection: how long it may go without a call before it is ended. */
    val holdIdleMs: Long? = null,
    /** Where this connection's logged calls are also published for watchers. */
    activity: ActivityLog? = null,
    persist: (
        io.github.noamcohen48.tap.api.v1.LoggedEvent,
        (io.github.noamcohen48.tap.api.v1.LoggedEvent) -> io.github.noamcohen48.tap.api.v1.LoggedEvent,
    ) -> Unit = { _, _ -> },
) {
    internal var closed = false
    internal val createdAtEpochMs = System.currentTimeMillis()
    internal var lastActivityAtEpochMs = createdAtEpochMs

    /** When the last call naming it started or finished ([System.nanoTime]). */
    internal var lastUsedNanos = System.nanoTime()

    /** Calls naming it that have not finished; a held connection is never idle while any run. */
    internal var inFlight = 0

    /** The timer that ends a held connection; cancelled with it, so an ended one is not retained. */
    internal var idleReaper: Job? = null

    /** Invoked once with the reason when the connection closes, so an Observe stream can complete. */
    internal val onDisconnect = HashSet<(String) -> Unit>()

    /** The single Observe stream owner; non-null while a stream is registered. */
    internal var observeOwner: Any? = null

    /** The device calls this connection made (`Events`). */
    val events =
        EventLog(
            onAppend = { event -> activity?.append(Activity.newBuilder().setClientConnectionId(id).setEvent(event)) },
            onPersist = persist,
            onStart = { call -> activity?.append(Activity.newBuilder().setClientConnectionId(id).setCallStarted(CallStarted.newBuilder().setCall(call))) },
        )
}

/** One row of [TapDaemon.connections]: a live connection and the devices it has attached. */
data class ConnectionInfo(
    val id: String,
    val name: String,
    val holdIdleMs: Long?,
    val idleMs: Long,
    val attachedDevices: List<AttachedDevice>,
    val createdAtEpochMs: Long,
    val lastActivityAtEpochMs: Long,
    val inFlight: Int,
    val observing: Boolean,
)
