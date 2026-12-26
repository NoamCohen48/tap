package io.github.noamcohen48.tap.daemon.core

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The one capture of its kind (a system trace, an app profile) an attached device runs at a time,
 * and the only owner of ending it: [T] runs from [start] until [stop] or [close], whichever comes
 * first, and its [end] also runs when the caller of either is cancelled. [end] must be idempotent.
 */
internal class OneCapture<T : Any>(
    private val attachedDeviceId: String,
    /** With its article: `a system trace`. */
    private val what: String,
    private val end: suspend (T) -> Unit,
    private val refuse: (String) -> Exception,
) {
    /** Orders [start] and [stop]; [close] never waits for it. */
    private val mutex = Mutex()
    private val lock = Any()
    private var running: T? = null
    private var closed = false

    /** Starts what [start] returns; refused while another one runs or the device is detaching. */
    suspend fun start(start: suspend () -> T): T =
        mutex.withLock {
            synchronized(lock) {
                if (closed) throw detaching()
                if (running != null) throw refuse("$what is already running on attached device $attachedDeviceId; stop it first")
            }
            val started = start()
            val kept = synchronized(lock) { (!closed).also { if (it) running = started } }
            if (!kept) {
                // Detach raced the start: nothing may outlive the attachment.
                withContext(NonCancellable) { end(started) }
                throw detaching()
            }
            started
        }

    /** Takes the result of the running one with [take] and ends it, also when that failed. */
    suspend fun <R> stop(take: suspend (T) -> R): R =
        mutex.withLock {
            // It stays the running one while its result is taken, so that a detach still ends it.
            val stopping =
                synchronized(lock) { running }
                    ?: throw refuse("no ${what.substringAfter(' ')} is running on attached device $attachedDeviceId")
            try {
                take(stopping)
            } finally {
                withContext(NonCancellable) { end(stopping) }
                synchronized(lock) { running = null }
            }
        }

    /** Ends a running one without its result; idempotent, never throws. */
    suspend fun close() {
        val left =
            synchronized(lock) {
                closed = true
                running.also { running = null }
            } ?: return
        withContext(NonCancellable) { runCatching { end(left) } }
    }

    private fun detaching() = refuse("attached device $attachedDeviceId is detaching")
}
