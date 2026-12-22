package io.github.noamcohen48.tap.daemon.core

import io.github.noamcohen48.tap.api.v1.PerformanceCapture
import io.github.noamcohen48.tap.api.v1.WatchPerformanceResponse
import io.github.noamcohen48.tap.host.MediaClock
import io.github.noamcohen48.tap.host.PerformanceCaptureException
import io.github.noamcohen48.tap.host.PerformanceSampler
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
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

    /** The running capture or the last one, kept for watchers until the next one starts. */
    @Volatile private var latest: Numbered? = null

    @Volatile private var closed = false

    private class Numbered(
        val number: Long,
        val sampler: PerformanceSampler,
    )

    /**
     * What the captures of this attachment read, from the start of the current (or last) one, for
     * a watcher; ends when the device is detached. Reading changes nothing in a capture.
     */
    internal fun watch(intervalMs: Long = WATCH_INTERVAL_MS): Flow<WatchPerformanceResponse> =
        flow {
            var capture: Numbered? = null
            var reader: PerformanceSampler.Reader? = null
            var first = true
            while (true) {
                // Read before the capture: one that ended with the attachment is still sent whole.
                val detached = closed
                val current = latest
                if (current !== capture) {
                    // The previous capture had stopped before this one started: send its end.
                    reader?.let { drain(capture!!, it) }
                    capture = current
                    reader = current?.sampler?.Reader()
                }
                if (reader != null) {
                    drain(capture!!, reader)
                } else if (first) {
                    emit(WatchPerformanceResponse.newBuilder().setSamples(PerformanceCapture.newBuilder().setClockId(MediaClock.id)).build())
                }
                first = false
                if (detached) return@flow
                delay(intervalMs)
            }
        }

    private suspend fun FlowCollector<WatchPerformanceResponse>.drain(
        capture: Numbered,
        reader: PerformanceSampler.Reader,
    ) {
        while (true) {
            val samples = reader.read() ?: return
            emit(WatchPerformanceResponse.newBuilder().setCaptureNumber(capture.number).setSamples(samples).build())
        }
    }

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
            latest = Numbered((latest?.number ?: 0) + 1, sampler)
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

    private companion object {
        const val WATCH_INTERVAL_MS = 250L
    }
}
