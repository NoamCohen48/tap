package io.github.noamcohen48.tap.daemon.core

import io.github.noamcohen48.tap.api.v1.PerformanceCapture
import io.github.noamcohen48.tap.host.PerformanceCaptureException
import io.github.noamcohen48.tap.host.PerformanceSampler
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * An attached device's one performance capture at a time (`StartPerformanceCapture` /
 * `StopPerformanceCapture`). It only reads, so detaching simply ends it: [close] stops the
 * samplers and drops what they collected.
 */
class DevicePerformance internal constructor(
    private val attachedDeviceId: String,
) {
    private val mutex = Mutex()
    @Volatile private var running: PerformanceSampler? = null

    @Volatile private var closed = false

    /** Starts [sampler]; a capture already running is a [PerformanceCaptureException]. Returns its start time. */
    suspend fun start(sampler: PerformanceSampler): Long =
        mutex.withLock {
            if (closed) throw PerformanceCaptureException("attached device $attachedDeviceId is detaching")
            if (running != null) {
                throw PerformanceCaptureException(
                    "a performance capture of ${running?.packageName} is already running on attached device $attachedDeviceId; stop it first",
                )
            }
            val started = sampler.start()
            running = sampler
            if (closed) {
                // Detach raced the start: nothing may outlive the attachment.
                running = null
                sampler.close()
                throw PerformanceCaptureException("attached device $attachedDeviceId is detaching")
            }
            started
        }

    /** Ends the running capture and returns what it collected. */
    suspend fun stop(): PerformanceCapture =
        mutex.withLock {
            val sampler =
                running ?: throw PerformanceCaptureException("no performance capture is running on attached device $attachedDeviceId")
            running = null
            sampler.stop().toBuilder().setAttachedDeviceId(attachedDeviceId).build()
        }

    /** Ends any running capture without collecting it; idempotent, never throws. */
    fun close() {
        val sampler =
            synchronized(this) {
                closed = true
                running.also { running = null }
            }
        runCatching { sampler?.close() }
    }
}
