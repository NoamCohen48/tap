package io.github.noamcohen48.tap.daemon.core

import io.github.noamcohen48.tap.host.AudioSample
import io.github.noamcohen48.tap.host.AudioSettings
import io.github.noamcohen48.tap.host.AudioStreamSource
import io.github.noamcohen48.tap.host.VideoCleanupException
import io.github.noamcohen48.tap.host.VideoException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Audio captures at once: one per device and source that something listens to or records. */
const val AUDIO_MAX_PRODUCERS = 16

/** Readers sharing one capture: live listeners and the attachment's recording. */
const val AUDIO_MAX_READERS = 8

/**
 * Packets queued per reader: about five seconds of scrcpy's 20 ms Opus packets. A live listener
 * that falls further behind loses packets (counted in [AudioUpdate.droppedBefore]); a recording
 * holds the capture back instead.
 */
const val AUDIO_READER_PACKETS = 250

/** One packet for one reader: the shared sample, its sequence number and what this reader lost before it. */
internal class AudioUpdate(
    val streamId: String,
    val sample: AudioSample,
    /** 0 for the configuration (`OpusHead`), then 1, 2, 3, … per reader, dropped packets included. */
    val seq: Long,
    val droppedBefore: Long,
)

/**
 * Independent, bounded fan-out of device audio, the audio counterpart of [SharedVideo]: the
 * live listeners (`ListenAudio`) and the recording of a device that ask for the same
 * [AudioSettings] share one scrcpy capture. It keeps no history, only the stream's `OpusHead`,
 * so a reader that joins can decode at once.
 *
 * A reader is *lossy* (a listener: a packet that does not fit its queue is dropped and counted)
 * or *lossless* (a recording: the capture waits for it, so a recorded file has no hole a slow
 * disk made). Nothing buffers without bound either way.
 *
 * A capture whose last reader left stops (the scrcpy server is stopped and cleaned up on the
 * device); a reader that asks for it meanwhile waits for that cleanup and starts a new one, so a
 * device never runs two captures of one source.
 */
internal class SharedAudio(
    private val factory: (String, AudioSettings) -> AudioStreamSource,
) {
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val producers = HashMap<Pair<String, AudioSettings>, Producer>()
    private val gate = CaptureGate()
    private var closed = false

    private class Reader(
        val lossless: Boolean,
    ) {
        val channel = Channel<AudioUpdate>(AUDIO_READER_PACKETS)
        var dropped = 0L // guarded by lock
        var seq = 0L // guarded by lock
    }

    private inner class Producer(
        val source: AudioStreamSource,
    ) {
        val readers = HashSet<Reader>()
        val streamId: String = UUID.randomUUID().toString()
        var configuration: AudioSample? = null
        var stopping = false
        lateinit var job: Job
    }

    /**
     * The capture of [serial]'s [settings] source: first its configuration, then live packets
     * until the collector stops, the capture fails (the error is thrown) or the hub stops.
     * A lossless reader leaves only once the capture it was the last reader of is cleaned up.
     */
    fun listen(
        serial: String,
        settings: AudioSettings,
        lossless: Boolean = false,
    ): Flow<AudioUpdate> =
        flow {
            val reader = Reader(lossless)
            val key = serial to settings
            var joined: Producer? = null
            var backlog: AudioSample? = null
            while (joined == null) {
                gate.pass(serial)
                val previous: Job? =
                    synchronized(lock) {
                        if (closed) throw VideoException("Audio service is closing")
                        if (gate.isClosed(serial)) return@synchronized null // closed since: pass it again
                        val existing = producers[key]
                        // The previous capture of this source is still cleaning up on the device.
                        if (existing?.stopping == true) return@synchronized existing.job
                        if (existing != null && existing.readers.size >= AUDIO_MAX_READERS) throw VideoException("Audio reader limit reached")
                        if (existing == null && producers.size >= AUDIO_MAX_PRODUCERS) throw VideoException("Audio capture limit reached")
                        val producer = existing ?: start(serial, key, settings)
                        backlog = producer.configuration
                        producer.readers.add(reader)
                        joined = producer
                        null
                    }
                previous?.join()
            }
            val producer = checkNotNull(joined)
            try {
                backlog?.let { emit(AudioUpdate(producer.streamId, it, 0, 0)) }
                for (update in reader.channel) emit(update)
            } finally {
                val last =
                    synchronized(lock) {
                        producer.readers.remove(reader)
                        reader.channel.cancel()
                        if (producer.readers.isEmpty() && !producer.stopping) {
                            stopLocked(producer)
                            true
                        } else {
                            producer.readers.isEmpty()
                        }
                    }
                if (last && lossless) withContext(NonCancellable) { producer.job.join() }
            }
        }

    private fun start(
        serial: String,
        key: Pair<String, AudioSettings>,
        settings: AudioSettings,
    ): Producer =
        Producer(factory(serial, settings)).also { created ->
            producers[key] = created
            created.job =
                // Atomic: a capture whose last reader leaves before it got a thread must still end below,
                // or it stays the producer that every later reader waits for.
                @OptIn(DelicateCoroutinesApi::class)
                scope.launch(start = CoroutineStart.ATOMIC) {
                    try {
                        currentCoroutineContext().ensureActive()
                        created.source.run { publish(created, it) }
                        throw VideoException("audio stream of $serial ended")
                    } catch (error: Throwable) {
                        synchronized(lock) {
                            if (error is VideoCleanupException) gate.close(serial, error)
                            val cause = error.takeUnless { it is CancellationException }
                            created.readers.forEach { reader -> reader.channel.close(cause) }
                        }
                    } finally {
                        synchronized(lock) {
                            created.stopping = true
                            created.readers.forEach { it.channel.close() }
                            if (producers[key] === created) producers.remove(key)
                        }
                    }
                }
        }

    private suspend fun publish(
        producer: Producer,
        sample: AudioSample,
    ) {
        val updates: List<Pair<Reader, AudioUpdate>> =
            synchronized(lock) {
                if (producer.stopping) return
                if (sample.packet.configuration) producer.configuration = sample
                producer.readers.mapNotNull { reader ->
                    val seq = if (sample.packet.configuration) 0 else ++reader.seq
                    val update = AudioUpdate(producer.streamId, sample, seq, if (reader.lossless) 0 else reader.dropped)
                    if (reader.lossless) return@mapNotNull reader to update
                    if (reader.channel.trySend(update).isSuccess) {
                        reader.dropped = 0
                    } else if (sample.packet.configuration) {
                        // A reader that cannot even take the decoder setup cannot decode what follows.
                        reader.channel.close(VideoException("audio listener fell behind its stream's start"))
                    } else {
                        reader.dropped++
                    }
                    null
                }
            }
        // A lossless reader holds the capture back; its socket and the device's buffer take the wait.
        for ((reader, update) in updates) {
            try {
                reader.channel.send(update)
            } catch (error: Throwable) {
                if (!currentCoroutineContext().isActive) throw error
                if (error !is ClosedSendChannelException && error !is CancellationException) throw error
            }
        }
    }

    private fun stopLocked(producer: Producer) {
        producer.stopping = true
        producer.source.interrupt()
        producer.job.cancel()
    }

    fun stop() =
        synchronized(lock) {
            closed = true
            producers.values.forEach { stopLocked(it) }
        }

    suspend fun awaitStop(timeoutMs: Long) {
        val jobs = synchronized(lock) { producers.values.map { it.job } }
        if (timeoutMs > 0) withTimeoutOrNull(timeoutMs) { jobs.joinAll() }
        scope.cancel()
    }

    /**
     * A recording's audio as an [AudioStreamSource]: a lossless reader of the shared capture.
     * [AudioStreamSource.run] returns only after the capture it was the last reader of has been
     * cleaned up on the device, which [HostRecording.awaitStopped] relies on.
     */
    fun recordingSource(
        serial: String,
        settings: AudioSettings,
    ): AudioStreamSource =
        object : AudioStreamSource {
            override suspend fun run(receive: suspend (AudioSample) -> Unit) {
                listen(serial, settings, lossless = true).collect { receive(it.sample) }
            }

            // The recording cancels its collector, which leaves the capture.
            override fun interrupt() = Unit
        }
}
