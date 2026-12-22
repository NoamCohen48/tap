package io.github.noamcohen48.tap.daemon.core

import io.github.noamcohen48.tap.host.SystemTrace
import io.github.noamcohen48.tap.host.SystemTraceException
import io.github.noamcohen48.tap.host.SystemTraceFile
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.file.Path

/**
 * An attached device's one system trace at a time (`StartSystemTrace` / `StopSystemTrace`).
 * Detaching ends an unfinished trace and drops it ([close]); the device changes it made are
 * journaled by the session and restored with the rest.
 */
class DeviceSystemTrace internal constructor(
    private val attachedDeviceId: String,
) {
    private val mutex = Mutex()

    @Volatile private var running: SystemTrace? = null

    @Volatile private var closed = false

    /** Starts the trace [start] returns; one already running is a [SystemTraceException]. */
    suspend fun start(start: suspend () -> SystemTrace): SystemTrace =
        mutex.withLock {
            if (closed) throw SystemTraceException("attached device $attachedDeviceId is detaching")
            if (running != null) throw SystemTraceException("a system trace is already running on attached device $attachedDeviceId; stop it first")
            val trace = start()
            if (closed) {
                // Detach raced the start: nothing may outlive the attachment.
                trace.close()
                throw SystemTraceException("attached device $attachedDeviceId is detaching")
            }
            running = trace
            trace
        }

    /** Ends the running trace and copies it to [target]. */
    suspend fun stop(target: Path): SystemTraceFile =
        mutex.withLock {
            val trace = running ?: throw SystemTraceException("no system trace is running on attached device $attachedDeviceId")
            running = null
            try {
                trace.stop(target)
            } finally {
                trace.close()
            }
        }

    /** Ends any running trace without keeping it; idempotent, never throws. */
    suspend fun close() {
        val trace =
            synchronized(this) {
                closed = true
                running.also { running = null }
            }
        runCatching { trace?.close() }
    }
}
