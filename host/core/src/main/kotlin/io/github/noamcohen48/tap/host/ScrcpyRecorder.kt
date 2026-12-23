package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.VideoTap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** A failed or unsupported external capture, never a driver command failure. */
open class RecordingException(message: String, cause: Throwable? = null) : TapHostException(message, cause)

/** A recording of that name, or as many as one device allows, already runs. */
class RecordingActiveException(message: String) : RecordingException(message)

/** An encoded recording for the legacy unary RPC. */
data class RecordedMedia(val bytes: ByteArray, val format: String)

/**
 * One optional scrcpy process per attached device, shared by audio-only, video-only and combined
 * captures. The daemon closes it before releasing the device lease. The driver command executor
 * never encodes frames; ADB and the shell-side scrcpy server are launched only on request.
 */
class ScrcpyRecorder(
    private val serial: String,
    private val stateDir: Path,
    private val executable: String = "scrcpy",
    /** Tap's adb, exported to scrcpy as `ADB`: a different adb on `PATH` would restart the shared adb server. */
    private val adb: String? = null,
    private val launch: (List<String>, Path) -> Process = { command, log -> scrcpyProcess(command, log, adb).start() },
) {
    private data class Active(
        val process: Process,
        val directory: Path,
        val file: Path,
        val log: Path,
        val format: String,
    ) {
        val taps = mutableListOf<VideoTap>()
        @Volatile var originNs: Long? = null
        var clock: Job? = null
    }

    /** Inspect the configured host executable without starting capture or a child process. */
    suspend fun executableAvailable(): Boolean? = withContext(Dispatchers.IO) {
        executableAvailable(executable)
    }

    private val mutex = Mutex()
    @Volatile private var active: Active? = null
    private var closed = false

    fun noteTaps(taps: List<VideoTap>) {
        val capture = active ?: return
        if (capture.format != "opus" && capture.process.isAlive) {
            synchronized(capture.taps) { capture.taps.addAll(taps) }
        }
    }

    /** A capture is running (started and not yet finished or closed). */
    val busy: Boolean get() = active != null

    /**
     * Start one capture. Video-only works on Android 21+; scrcpy audio requires 11+,
     * while playback with device-side duplication requires 13+. Both tracks share one muxer.
     */
    suspend fun start(video: Boolean, audioSource: String?, maxDurationMs: Long, maxSize: Int? = null) = mutex.withLock {
        if (closed) throw RecordingException("Recorder for $serial is closed")
        if (active != null) throw RecordingActiveException("Recording already started on $serial")
        if (!video && audioSource == null) throw RecordingException("At least one recording track is required")
        if (audioSource != null && audioSource !in setOf("output", "playback", "mic")) {
            throw RecordingException("Unsupported audio source: $audioSource")
        }
        if (maxDurationMs < 0) throw RecordingException("max_duration_ms must be nonnegative")
        if (maxSize != null && (!video || maxSize < 0)) {
            throw RecordingException("max_size must be nonnegative and requires video")
        }
        val format = when {
            !video -> "opus"
            audioSource == null -> "mp4"
            else -> "mkv"
        }
        // A cancelled dispatcher handoff must not lose an allocated directory or child process.
        val directory = withContext(NonCancellable) {
            withContext(Dispatchers.IO) {
                Files.createTempDirectory(Files.createDirectories(stateDir.resolve("recordings")), "tap-recording-")
            }
        }
        val file = directory.resolve("recording.$format")
        val log = directory.resolve("scrcpy.log")
        val command = buildList {
            addAll(listOf(executable, "-s", serial, "--no-control", "--no-window", "--no-playback"))
            if (video) {
                val size = maxSize ?: DEFAULT_VIDEO_SIZE
                val bitrate = if (size in 1 until DEFAULT_VIDEO_SIZE) {
                    (2_000_000 * size / DEFAULT_VIDEO_SIZE).coerceAtLeast(500_000).toString()
                } else {
                    "2M"
                }
                addAll(listOf("--video-bit-rate=$bitrate", "--max-size=$size", "--max-fps=15"))
            } else {
                add("--no-video")
            }
            if (audioSource == null) add("--no-audio") else {
                addAll(listOf("--require-audio", "--audio-source=$audioSource", "--audio-codec=opus"))
                if (audioSource == "playback") add("--audio-dup")
            }
            // Audio only, like video, runs until stopped unless a limit was asked for.
            // scrcpy counts whole seconds.
            if (maxDurationMs > 0) add("--time-limit=${(maxDurationMs + 999) / 1_000}")
            add("--record=$file")
        }
        try {
            val process = withContext(NonCancellable + Dispatchers.IO) {
                launch(command, log).also { child ->
                    val capture = Active(child, directory, file, log, format)
                    active = capture
                    if (video) capture.clock = CoroutineScope(Dispatchers.IO).launch {
                        while (child.isAlive) {
                            // scrcpy opens the output when its muxer starts. Its INFO messages
                            // can be buffered until exit when stdout is redirected to a file.
                            if (Files.exists(file)) {
                                capture.originNs = MediaClock.nowNs()
                                break
                            }
                            delay(20)
                        }
                    }
                }
            }
            delay(500)
            if (!process.isAlive && process.exitValue() != 0) {
                throw RecordingException("scrcpy recording failed on $serial: ${logTail(log)}")
            }
        } catch (error: Throwable) {
            withContext(NonCancellable + Dispatchers.IO) {
                try { active?.let { it.clock?.cancelAndJoin(); reap(it.process) } } finally { active = null; clean(directory, file) }
            }
            if (error is CancellationException) throw error
            throw if (error is RecordingException) error else RecordingException("Cannot start scrcpy recording on $serial: ${error.message}", error)
        }
    }

    /** Stop and read a file through the legacy unary RPC's size limit ([UNARY_MAX_BYTES]). */
    suspend fun stop(): RecordedMedia = finish { file, format ->
        withContext(Dispatchers.IO) {
            checkUnarySize(Files.size(file), serial)
            RecordedMedia(Files.readAllBytes(file), format)
        }
    }

    /** Finalize the capture, then keep the file available until its consumer finishes. */
    suspend fun <T> finish(consume: suspend (Path, String) -> T): T {
        var finished: Active? = null
        var stoppedNs = 0L
        try {
            val current = mutex.withLock {
                val capture = active ?: throw RecordingException("No recording on $serial")
                finished = capture
                stoppedNs = MediaClock.nowNs()
                active = null
                withContext(NonCancellable + Dispatchers.IO) {
                    capture.clock?.cancelAndJoin()
                    val exit = reap(capture.process)
                    if (exit != 0) throw RecordingException("scrcpy exited $exit on $serial: ${logTail(capture.log)}")
                    if (!Files.exists(capture.file)) throw RecordingException("scrcpy produced no recording on $serial: ${logTail(capture.log)}")
                    val size = Files.size(capture.file)
                    if (size == 0L) throw RecordingException("scrcpy produced an empty recording on $serial")
                }
                capture
            }
            val file = runInterruptible(Dispatchers.IO) {
                val taps = synchronized(current.taps) { current.taps.toList() }
                current.originNs?.let { annotateRecording(current.file, taps, it, stoppedNs, annotationByteLimit(current.file)) }
                    ?: current.file
            }
            return consume(file, current.format)
        } finally {
            finished?.let { capture ->
                withContext(NonCancellable + Dispatchers.IO) { clean(capture.directory, capture.file) }
            }
        }
    }

    /** Idempotent teardown on detach, owner loss, and daemon shutdown. */
    suspend fun close() = mutex.withLock {
        closed = true
        val current = active
        active = null
        if (current != null) withContext(NonCancellable + Dispatchers.IO) {
            try { current.clock?.cancelAndJoin(); reap(current.process) } finally { clean(current.directory, current.file) }
        }
    }

    private fun reap(process: Process): Int {
        if (process.isAlive) process.destroy() // scrcpy finalizes its muxer on SIGTERM
        if (!process.waitFor(5, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            if (!process.waitFor(2, TimeUnit.SECONDS)) throw RecordingException("scrcpy could not be reaped on $serial")
            throw RecordingException("scrcpy did not stop cleanly on $serial")
        }
        return process.exitValue()
    }

    private fun clean(directory: Path, file: Path) {
        cleanTapOverlay(file)
        Files.deleteIfExists(file)
        Files.deleteIfExists(directory.resolve("scrcpy.log"))
        Files.deleteIfExists(directory)
    }

    private fun logTail(log: Path): String =
        if (Files.exists(log)) Files.readString(log).takeLast(1_024).replace('\n', ' ') else "no log"

    companion object {
        private const val DEFAULT_VIDEO_SIZE = 1024

        /** The most the unary `StopRecording` reply carries, video or audio; larger files stream. */
        const val UNARY_MAX_BYTES = 16L * 1024 * 1024

        /** Refuses a file too large for the unary reply, pointing at the streaming download. */
        fun checkUnarySize(size: Long, serial: String) {
            if (size > UNARY_MAX_BYTES) {
                throw RecordingException(
                    "The recording on $serial is $size bytes, more than the ${UNARY_MAX_BYTES shr 20} MiB StopRecording returns; " +
                        "download it with StopRecordingStream",
                )
            }
        }
    }
}

internal fun scrcpyProcess(command: List<String>, log: Path, adb: String?): ProcessBuilder =
    ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).also { builder ->
        if (adb != null) builder.environment()["ADB"] = adb
    }
