package io.github.noamcohen48.tap.daemon.core

import io.github.noamcohen48.tap.api.v1.AudioLevel
import io.github.noamcohen48.tap.api.v1.VideoTap
import io.github.noamcohen48.tap.host.annotateRecording
import io.github.noamcohen48.tap.host.annotationByteLimit
import io.github.noamcohen48.tap.host.cleanTapOverlay
import io.github.noamcohen48.tap.api.v1.RecordingAnchor
import io.github.noamcohen48.tap.api.v1.RecordingTimeline
import io.github.noamcohen48.tap.api.v1.VideoFrame
import io.github.noamcohen48.tap.api.v1.VideoHeader
import io.github.noamcohen48.tap.host.AudioSample
import io.github.noamcohen48.tap.host.AudioSettings
import io.github.noamcohen48.tap.host.AudioStreamSource
import io.github.noamcohen48.tap.host.MediaClock
import io.github.noamcohen48.tap.host.Mp4Writer
import io.github.noamcohen48.tap.host.RecordingActiveException
import io.github.noamcohen48.tap.host.RecordingException
import io.github.noamcohen48.tap.host.ScrcpyRecorder
import io.github.noamcohen48.tap.host.VideoCleanupException
import io.github.noamcohen48.tap.host.VideoSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.abs

/** How long [DeviceRecording.start] waits for a recording's first frame and its audio to start. */
const val RECORDING_FIRST_FRAME_MS = 15_000L

/** Pause before a recording re-joins a stream that failed. */
private const val RECORDING_RETRY_MS = 1_000L

/** Decoding for the level alone; Opus's own full rate, so a high tone counts too. */
private const val METER_RATE = 48_000

/** A device timestamp gap beyond a packet's own length that counts as the audio source pausing. */
private const val AUDIO_PAUSE_US = 150_000L

/**
 * One recording at a time ([DeviceRecordings] runs several of these). With a scrcpy server configured the host muxes
 * it to MP4 ([HostRecording]): video joins the daemon's shared stream of the device
 * ([SharedVideo]), so a watcher looking at the same device costs no second encoder, and audio
 * joins the daemon's shared capture of the device and source ([SharedAudio]) as a lossless
 * reader, so a live listener costs no second capture. Without one, a scrcpy child records
 * ([ScrcpyRecorder]).
 */
class DeviceRecording internal constructor(
    private val serial: String,
    private val stateDir: Path,
    private val recorder: ScrcpyRecorder,
    private val video: SharedVideo?,
    private val audio: ((AudioSettings) -> AudioStreamSource)? = null,
    private val log: (String) -> Unit = {},
    private val firstFrameMs: Long = RECORDING_FIRST_FRAME_MS,
    private val scrcpyServer: Path? = null,
) {
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var host: HostRecording? = null
    /** A stopped host recording whose audio server may still be cleaning up on the device. */
    private var draining: HostRecording? = null
    private var closed = false

    /** Whether a scrcpy server is configured and present (live listening needs one), without starting it. */
    suspend fun serverAvailable(): Boolean = scrcpyServer?.let { withContext(Dispatchers.IO) { Files.isRegularFile(it) } } ?: false

    /** Checks the configured capture backend without starting anything on the device. */
    suspend fun captureAvailable(): Boolean? =
        scrcpyServer?.let { withContext(Dispatchers.IO) { Files.isRegularFile(it) } } ?: recorder.executableAvailable()

    /**
     * Starts one recording. A host recording returns once its first video frame is in the file
     * and its audio capture is running, so input sent after this call is recorded.
     */
    suspend fun start(
        video: Boolean,
        audioSource: String?,
        maxDurationMs: Long = 0,
        maxSize: Int? = null,
    ) {
        val hub = this.video
        val audio = this.audio
        if ((video && hub == null) || (audioSource != null && audio == null)) {
            mutex.withLock {
                if (closed) throw RecordingException("Recorder for $serial is closed")
                if (host != null) throw RecordingActiveException("Recording already started on $serial")
            }
            return recorder.start(video, audioSource, maxDurationMs, maxSize)
        }
        if (!video && audioSource == null) throw RecordingException("At least one recording track is required")
        if (audioSource != null && audioSource !in AudioSettings.SOURCES) throw RecordingException("Unsupported audio source: $audioSource")
        if (maxDurationMs < 0) throw RecordingException("max_duration_ms must be nonnegative")
        if (maxSize != null && (!video || maxSize < 0)) throw RecordingException("max_size must be nonnegative and requires video")
        val recording =
            mutex.withLock {
                if (closed) throw RecordingException("Recorder for $serial is closed")
                if (host != null || recorder.busy) throw RecordingActiveException("Recording already started on $serial")
                // The device's previous audio capture must be gone before another starts.
                draining?.let { previous -> withContext(NonCancellable) { previous.awaitStopped() } }
                draining = null
                val directory =
                    withContext(NonCancellable) {
                        withContext(Dispatchers.IO) {
                            Files.createTempDirectory(Files.createDirectories(stateDir.resolve("recordings")), "tap-recording-")
                        }
                    }
                HostRecording(
                    serial,
                    directory,
                    if (video) checkNotNull(hub) to VideoSettings.forRecording(maxSize) else null,
                    audioSource?.let { source -> { checkNotNull(audio)(AudioSettings(source)) } },
                    maxDurationMs,
                    log,
                    scope,
                ).also { host = it }
            }
        val failure: Throwable? =
            try {
                recording.awaitStart(firstFrameMs)
                currentCoroutineContext().ensureActive()
                null
            } catch (error: Throwable) {
                error
            }
        if (failure != null) {
            withContext(NonCancellable) {
                val owned = mutex.withLock {
                    if (host !== recording) return@withLock false
                    host = null
                    draining = recording
                    true
                }
                if (owned) recording.discard()
            }
            if (failure is CancellationException) throw failure
            throw failure as? RecordingException ?: RecordingException("Cannot start recording on $serial: ${failure.message}", failure)
        }
    }

    suspend fun noteTaps(taps: List<VideoTap>) {
        val recording = mutex.withLock { host }
        if (recording == null) recorder.noteTaps(taps) else recording.noteTaps(taps)
    }

    /** Finalizes the recording, then keeps its file until [consume] returns. */
    suspend fun <T> finish(consume: suspend (Path, String) -> T): T =
        finishWithTimeline { file, format, _, _ -> consume(file, format) }

    suspend fun <T> finishWithTimeline(consume: suspend (Path, String, RecordingTimeline?, AudioLevel?) -> T): T {
        val recording =
            mutex.withLock {
                host?.also {
                    host = null
                    draining = it
                }
            } ?: return recorder.finish { file, format -> consume(file, format, null, null) }
        try {
            val (file, timeline) = withContext(NonCancellable) { recording.finish() }
            val picture = runInterruptible(Dispatchers.IO) { recording.annotate(timeline) } ?: file
            return consume(picture, "mp4", timeline, recording.audioLevel())
        } finally {
            withContext(NonCancellable) { recording.discard() }
        }
    }

    /** Idempotent teardown on detach, owner loss and daemon shutdown: an unstopped recording is discarded. */
    suspend fun close() {
        val (recording, previous) =
            mutex.withLock {
                closed = true
                (host to draining).also {
                    host = null
                    draining = null
                }
            }
        try {
            withContext(NonCancellable) {
                recording?.discard()
                recording?.awaitStopped()
                previous?.awaitStopped()
            }
        } finally {
            scope.cancel()
            recorder.close()
        }
    }
}

/**
 * One recording muxed on the host into a fragmented MP4 ([Mp4Writer]), never decoded: H.264
 * from [SharedVideo] and/or Opus from the recording's own audio source. Each stream has one
 * collector coroutine; they share the writer under [lock] until [finish] has stopped both.
 *
 * The timeline is the host's receipt clock from the recording's start. Video frames that joined
 * from before the start (the stream's current key frame, needed to decode) get no screen time of
 * their own; between two frames received live the device's own timestamps are used when they
 * agree with receipt within a second, which keeps ADB batching jitter out of playback, and a
 * still screen (the encoder sends nothing) lasts as long as it did. The file begins with its first
 * frame, so audio is placed by its first packet's receipt after that frame, and then packet after packet by each packet's own length (captured audio is
 * continuous; device timestamps jitter), leaving a gap only where the device's timestamps show
 * the source paused. Both streams arrive through the same encode-and-ADB path, so they line up
 * within that path's jitter.
 *
 * A stream that fails after it started is joined again (video) or relaunched (audio) and keeps
 * writing to the same file; the last frame stays on screen across a gap.
 *
 * [finish] and [discard] stop taking samples at once and return without waiting for the audio
 * server's device-side cleanup; [awaitStopped] waits for it.
 */
internal class HostRecording(
    private val serial: String,
    private val directory: Path,
    private val video: Pair<SharedVideo, VideoSettings>?,
    private val audio: (() -> AudioStreamSource)?,
    maxDurationMs: Long,
    private val log: (String) -> Unit,
    scope: CoroutineScope,
) {
    private class LimitReached : RuntimeException()

    val file: Path = directory.resolve("recording.mp4")
    private val lock = Any()
    private val taps = mutableListOf<VideoTap>()

    fun noteTaps(contacts: List<VideoTap>) {
        synchronized(lock) {
            if (video != null && accepting) taps.addAll(contacts.filter { it.monotonicNs >= startNs })
        }
    }

    fun annotate(timeline: RecordingTimeline): Path? {
        val samples = synchronized(lock) { taps.toList() }
        val points = timeline.videoAnchorsList
        if (samples.isEmpty() || points.size < 2) return null
        return annotateRecording(file, samples, timeline.startedMonotonicNs, timeline.finishedMonotonicNs, annotationByteLimit(file)) { ns ->
            val after = points.indexOfFirst { it.hostMonotonicNs > ns }
            if (after < 1) {
                points.last().videoTimeUs
            } else {
                val left = points[after - 1]
                val right = points[after]
                val part = (ns - left.hostMonotonicNs).toDouble() / (right.hostMonotonicNs - left.hostMonotonicNs)
                left.videoTimeUs + ((right.videoTimeUs - left.videoTimeUs) * part).toLong()
            }
        }
    }
    private val writer = Mp4Writer(file, video = video != null, audio = audio != null)
    private val startNs = MediaClock.nowNs()
    private val limitUs = maxDurationMs.takeIf { it > 0 }?.let { it * 1_000L }
    private val videoStarted = CompletableDeferred<Unit>()
    private val audioStarted = CompletableDeferred<Unit>()

    // Video collector state.
    private var streamId: String? = null
    private var lastSeq = 0L
    private var needKey = true
    private var lastReceiptNs = startNs
    private var lastLiveReceipt = false
    private var lastPtsUs: Long? = null
    private var videoTimeUs = -1L
    private var videoFailures = 0
    private var hasLiveAnchor = false
    private var anchorSpacingNs = 1_000_000_000L
    private val anchors = mutableListOf(anchor(startNs, 0))

    /** When the file's time 0 was: the first frame's receipt, or the start without video. Audio is placed from it. */
    @Volatile private var zeroNs: Long? = if (video == null) startNs else null

    // Audio collector state.
    @Volatile private var audioSource: AudioStreamSource? = null
    @Volatile private var stopping = false
    private var audioTimeUs = -1L
    private var audioDurationUs = 0L
    private var audioPtsUs: Long? = null
    private var audioFailures = 0

    // How loud the recorded audio is. Decoding it must never cost the recording: a failure ends the metering.
    private val meter = LevelMeter()
    private var meterDecoder: OpusPcm? = if (audio != null) OpusPcm(METER_RATE, 2) else null

    /** Guarded by [lock]: false once [finish] or [discard] began, so no sample lands after the end. */
    private var accepting = true
    private var writeFailure: RecordingException? = null
    private var stoppedNs: Long? = null // Guarded by lock, including a stop at the configured limit.

    private val videoJob: Job? = video?.let { (hub, settings) -> scope.launch(start = CoroutineStart.LAZY) { collectVideo(hub, settings) } }
    private val audioJob: Job? = audio?.let { factory -> scope.launch(start = CoroutineStart.LAZY) { collectAudio(factory) } }

    private val deadlineJob = limitUs?.let { limit ->
        scope.launch {
            delay(limit / 1_000)
            requestStop()
        }
    }

    init {
        videoJob?.start()
        audioJob?.start()
    }

    private fun writeSample(write: () -> Unit): Boolean {
        try {
            return synchronized(lock) {
                if (!accepting) return@synchronized false
                try {
                    write()
                    true
                } catch (error: Exception) {
                    accepting = false
                    val failure = RecordingException("Cannot write recording on $serial: ${error.message}", error)
                    writeFailure = failure
                    throw failure
                }
            }
        } catch (failure: RecordingException) {
            videoStarted.completeExceptionally(failure)
            audioStarted.completeExceptionally(failure)
            deadlineJob?.cancel()
            requestStop()
            throw failure
        }
    }

    /** Returns once video has its first frame and audio its configuration (so the file has its header). */
    suspend fun awaitStart(timeoutMs: Long) {
        withTimeoutOrNull(timeoutMs) {
            if (videoJob != null) videoStarted.await()
            if (audioJob != null) audioStarted.await()
        } ?: throw RecordingException(
            if (videoJob != null && !videoStarted.isCompleted) {
                "No video frame from $serial within ${timeoutMs}ms"
            } else {
                "Audio capture on $serial did not start within ${timeoutMs}ms"
            },
        )
    }

    private suspend fun collectVideo(
        hub: SharedVideo,
        settings: VideoSettings,
    ) {
        while (currentCoroutineContext().isActive) {
            val failure = joinVideo(hub, settings) ?: return
            if (stopping) return
            if (!videoStarted.isCompleted) {
                videoStarted.completeExceptionally(failure)
                return
            }
            synchronized(lock) { if (accepting) videoFailures++ }
            log("recording on $serial lost its video stream (${failure.message}); re-joining")
            delay(RECORDING_RETRY_MS)
        }
    }

    /** One join of the shared stream: why it ended, or null at the time limit. */
    private suspend fun joinVideo(
        hub: SharedVideo,
        settings: VideoSettings,
    ): Throwable? {
        needKey = true
        return try {
            hub.watch(serial, settings).collect { update ->
                if (update.hasHeader()) header(update.header)
                if (update.hasFrame()) frame(update.frame)
            }
            RecordingException("video stream of $serial ended")
        } catch (error: CancellationException) {
            throw error
        } catch (_: LimitReached) {
            null
        } catch (error: Throwable) {
            error
        }
    }

    private fun header(header: VideoHeader) {
        if (header.streamId != streamId) {
            streamId = header.streamId
            lastSeq = 0
            lastPtsUs = null
            needKey = true
        }
        writeSample { writer.configureVideo(header.configuration.toByteArray(), header.width, header.height) }
    }

    private fun frame(frame: VideoFrame) {
        if (frame.seq <= lastSeq) return // already written before a re-join
        if (needKey && !frame.keyFrame && !(lastSeq > 0 && frame.seq == lastSeq + 1)) return
        needKey = false
        val received = frame.receivedMonotonicNs
        val live = received >= startNs
        val at = maxOf(received, lastReceiptNs)
        val hostDeltaUs = (at - lastReceiptNs) / 1_000
        val previousPts = lastPtsUs
        val next =
            if (videoTimeUs < 0) {
                0L
            } else {
                val ptsDelta = previousPts?.let { frame.ptsUs - it }
                val delta =
                    if (live && lastLiveReceipt && ptsDelta != null && ptsDelta in 1..10_000_000 &&
                        abs(ptsDelta - hostDeltaUs) < 1_000_000
                    ) {
                        ptsDelta
                    } else {
                        hostDeltaUs
                    }
                videoTimeUs + delta
            }
        if (limitUs != null && next >= limitUs) throw LimitReached()
        if (!writeSample {
                writer.writeVideo(frame.data.toByteArray(), frame.keyFrame, next)
                if (live && !hasLiveAnchor) {
                    // The first live receipt can be later than the synthetic time-zero anchor.
                    if (at > startNs) anchors.add(anchor(at, next))
                    hasLiveAnchor = true
                } else if (at - anchors.last().hostMonotonicNs >= anchorSpacingNs) {
                    if (anchors.size >= 256) {
                        // Keep the time origin and first live sample when thinning.
                        for (index in anchors.lastIndex downTo 2) {
                            if (index % 2 == 1) anchors.removeAt(index)
                        }
                        anchorSpacingNs *= 2
                    }
                    anchors.add(anchor(at, next))
                }
            }
        ) return
        if (zeroNs == null) zeroNs = at
        videoTimeUs = next
        lastSeq = frame.seq
        lastReceiptNs = at
        lastLiveReceipt = live
        lastPtsUs = frame.ptsUs
        videoStarted.complete(Unit)
    }

    private suspend fun collectAudio(factory: () -> AudioStreamSource) {
        while (currentCoroutineContext().isActive) {
            val failure = runAudio(factory) ?: return
            if (stopping) return
            if (!audioStarted.isCompleted) {
                audioStarted.completeExceptionally(failure)
                return
            }
            synchronized(lock) { if (accepting) audioFailures++ }
            if (failure is VideoCleanupException) {
                log("recording on $serial stops its audio: ${failure.message}")
                return
            }
            log("recording on $serial lost its audio stream (${failure.message}); relaunching")
            delay(RECORDING_RETRY_MS)
        }
    }

    /** One audio server launch: why it ended, or null at the time limit. */
    private suspend fun runAudio(factory: () -> AudioStreamSource): Throwable? {
        val source = factory()
        audioSource = source
        if (stopping) source.interrupt()
        audioPtsUs = null // a relaunched server starts its own clock
        return try {
            source.run { sample -> audio(sample) }
            RecordingException("audio stream of $serial ended")
        } catch (error: CancellationException) {
            throw error
        } catch (_: LimitReached) {
            null
        } catch (error: Throwable) {
            error
        } finally {
            audioSource = null
        }
    }

    private fun audio(sample: AudioSample) {
        val packet = sample.packet
        if (packet.configuration) {
            if (writeSample { writer.configureAudio(packet.bytes) }) audioStarted.complete(Unit)
            return
        }
        if (!audioStarted.isCompleted) return
        // The file begins with its first frame, however long that took: earlier sound has no picture.
        val zeroNs = zeroNs ?: return
        val durationUs = Mp4Writer.opusSamples(packet.bytes) * 1_000_000L / 48_000
        // When the packet's audio began, by its receipt: the latest it can belong on the timeline.
        val receivedUs = ((sample.receivedMonotonicNs - zeroNs) / 1_000 - durationUs).coerceAtLeast(0)
        val previousPts = audioPtsUs
        val time =
            if (audioTimeUs < 0 || previousPts == null) {
                // The first packet of a launch: placed by receipt, never before what is written.
                maxOf(receivedUs, audioTimeUs + audioDurationUs, 0)
            } else {
                // Captured audio is continuous, so packets follow each other by their own length;
                // device timestamps jitter and only say where the source really paused.
                val contiguous = audioTimeUs + audioDurationUs
                val pause = packet.ptsUs - previousPts - audioDurationUs
                if (pause > AUDIO_PAUSE_US) contiguous + pause.coerceAtMost((receivedUs - contiguous).coerceAtLeast(0)) else contiguous
            }
        if (limitUs != null && time >= limitUs) throw LimitReached()
        if (!writeSample {
                writer.writeAudio(packet.bytes, time)
                measure(packet.bytes)
            }
        ) return
        audioTimeUs = time
        audioDurationUs = durationUs
        audioPtsUs = packet.ptsUs
    }

    private fun measure(packet: ByteArray) {
        val decoder = meterDecoder ?: return
        try {
            decoder.decode(packet) { samples, count -> meter.add(samples, count) }
        } catch (error: Exception) {
            meterDecoder = null
            log("recording on $serial stops measuring its audio level: ${error.message}")
        }
    }

    /** How loud the recorded audio is; null without audio, or when it could not be decoded. Silence that sent nothing is silence. */
    fun audioLevel(): AudioLevel? = synchronized(lock) { if (meterDecoder != null) meter.level() else null }

    /** Stops taking samples now and asks both streams to end, without waiting for their cleanup. */
    private fun requestStop() {
        stopping = true
        synchronized(lock) {
            accepting = false
            if (stoppedNs == null) stoppedNs = MediaClock.nowNs()
        }
        audioSource?.interrupt()
        audioJob?.cancel()
        videoJob?.cancel()
    }

    private suspend fun stopStreams() {
        deadlineJob?.cancel()
        requestStop()
        videoJob?.join()
    }

    /** Waits until the audio server has been stopped and cleaned up on the device. */
    suspend fun awaitStopped() {
        stopping = true
        audioSource?.interrupt()
        audioJob?.cancelAndJoin()
        videoJob?.cancelAndJoin()
    }

    /** Stops both streams, ends the last frame now (at most at the time limit) and closes the file. */
    suspend fun finish(): Pair<Path, RecordingTimeline> {
        stopStreams()
        return withContext(Dispatchers.IO) {
            val timeline = synchronized(lock) {
                writeFailure?.let { throw it }
                if (video != null && videoTimeUs < 0) {
                    writer.close()
                    throw RecordingException("No video frame was recorded on $serial")
                }
                if (!writer.ready) {
                    writer.close()
                    throw RecordingException("The recording on $serial never started")
                }
                val stopped = checkNotNull(stoppedNs)
                val end =
                    if (video != null) {
                        videoTimeUs + ((stopped - lastReceiptNs) / 1_000).coerceAtLeast(0)
                    } else {
                        (stopped - startNs) / 1_000
                    }
                val endUs = limitUs?.let { minOf(end, it) } ?: end
                val endNs = if (video != null) {
                    minOf(stopped, lastReceiptNs + (endUs - videoTimeUs).coerceAtLeast(0) * 1_000)
                } else {
                    minOf(stopped, startNs + endUs * 1_000)
                }
                writer.finish(endUs)
                RecordingTimeline.newBuilder()
                    .setClockId(MediaClock.id)
                    .setStartedMonotonicNs(startNs)
                    .setFinishedMonotonicNs(endNs)
                    .setVideoInterruptions(videoFailures)
                    .setAudioInterruptions(audioFailures)
                    .apply {
                        if (video != null) {
                            addAllVideoAnchors(anchors.filter { it.hostMonotonicNs < endNs })
                            if (lastReceiptNs > anchors.last().hostMonotonicNs && lastReceiptNs < endNs) {
                                addVideoAnchors(anchor(lastReceiptNs, videoTimeUs))
                            }
                            addVideoAnchors(anchor(endNs, endUs))
                        }
                    }.build()
            }
            if (videoFailures > 0) log("recording on $serial finished after re-joining its video stream $videoFailures time(s)")
            if (audioFailures > 0) log("recording on $serial finished after relaunching its audio $audioFailures time(s)")
            file to timeline
        }
    }

    private fun anchor(hostNs: Long, videoUs: Long): RecordingAnchor =
        RecordingAnchor.newBuilder().setHostMonotonicNs(hostNs).setVideoTimeUs(videoUs).build()

    /** Stops both streams and deletes the file and its directory. */
    suspend fun discard() {
        stopStreams()
        withContext(Dispatchers.IO) {
            synchronized(lock) { runCatching { writer.close() } }
            cleanTapOverlay(file)
            Files.deleteIfExists(file)
            Files.deleteIfExists(directory)
        }
    }
}
