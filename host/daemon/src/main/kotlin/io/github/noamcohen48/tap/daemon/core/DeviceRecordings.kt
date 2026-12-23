package io.github.noamcohen48.tap.daemon.core

import io.github.noamcohen48.tap.api.v1.VideoTap
import io.github.noamcohen48.tap.api.v1.AudioLevel
import io.github.noamcohen48.tap.api.v1.RecordingTimeline
import io.github.noamcohen48.tap.host.RecordingActiveException
import io.github.noamcohen48.tap.host.RecordingException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/** Recordings of one attachment at once. Each may cost the device an encoder. */
const val MAX_RECORDINGS = 4

/**
 * An attachment's recordings, told apart by name ("" is the default one): a tool can keep its own
 * running (`tap-agent` records every step) while the caller records something else. Each runs in
 * a [DeviceRecording] of its own, made on demand and reused once it is free.
 */
class DeviceRecordings internal constructor(
    private val serial: String,
    private val create: () -> DeviceRecording,
) {
    private class Active(
        val recording: DeviceRecording,
        var started: Boolean = false,
    )

    private val mutex = Mutex()
    private val all = mutableListOf(create())
    private val idle = ArrayDeque(all)
    private val active = HashMap<String, Active>()
    private var closed = false

    /** When each running recording that was given a duration reaches it ([System.nanoTime]), by name. */
    internal val limits = ConcurrentHashMap<String, Long>()

    /** Whether a scrcpy server is configured and present (live listening needs one). */
    suspend fun serverAvailable(): Boolean = all.first().serverAvailable()

    /** Checks the configured capture backend without starting anything on the device. */
    suspend fun captureAvailable(): Boolean? = all.first().captureAvailable()

    /** Starts recording [name]; see [DeviceRecording.start]. */
    suspend fun start(
        video: Boolean,
        audioSource: String?,
        maxDurationMs: Long = 0,
        maxSize: Int? = null,
        name: String = "",
    ) {
        val slot =
            mutex.withLock {
                if (closed) throw RecordingException("Recorder for $serial is closed")
                if (name in active) throw RecordingActiveException("${label(name)} is already started on $serial")
                if (active.size >= MAX_RECORDINGS) {
                    throw RecordingActiveException("$serial already records $MAX_RECORDINGS times at once (${active.keys.joinToString { "'$it'" }})")
                }
                Active(idle.removeFirstOrNull() ?: create().also { all += it }).also { active[name] = it }
            }
        var done = false
        try {
            slot.recording.start(video, audioSource, maxDurationMs, maxSize)
            done = true
        } finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    slot.started = done
                    if (done && maxDurationMs > 0) {
                        limits[name] = System.nanoTime() + maxDurationMs * 1_000_000L
                    }
                    if (!done) {
                        active.remove(name)
                        idle += slot.recording
                    }
                }
            }
        }
    }

    suspend fun noteTaps(taps: List<VideoTap>) {
        val recordings = mutex.withLock { active.values.map { it.recording } }
        for (recording in recordings) recording.noteTaps(taps)
    }

    /** Finalizes recording [name], then keeps its file until [consume] returns; the name is free at once. */
    suspend fun <T> finish(
        name: String = "",
        consume: suspend (Path, String, RecordingTimeline?, AudioLevel?) -> T,
    ): T {
        val slot =
            mutex.withLock {
                val found = active[name]
                if (found == null) {
                    val others = active.keys.joinToString { "'$it'" }
                    throw RecordingException("${label(name)} is not running on $serial" + if (others.isEmpty()) "" else "; running: $others")
                }
                if (!found.started) throw RecordingException("${label(name)} is still starting on $serial")
                active.remove(name)
                limits.remove(name)
                found
            }
        try {
            return slot.recording.finishWithTimeline(consume)
        } finally {
            withContext(NonCancellable) { mutex.withLock { idle += slot.recording } }
        }
    }

    /** Idempotent teardown: every unstopped recording is discarded. */
    suspend fun close() {
        val recordings =
            mutex.withLock {
                closed = true
                all.toList()
            }
        coroutineScope {
            recordings
                .map { async { runCatching { it.close() } } }
                .awaitAll()
        }.firstNotNullOfOrNull { it.exceptionOrNull() }
            ?.let { throw it }
    }

    private fun label(name: String) = if (name.isEmpty()) "A recording" else "Recording '$name'"
}
