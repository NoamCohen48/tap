package io.github.noamcohen48.tap.sdk

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.InjectMicrophoneHeader
import io.github.noamcohen48.tap.api.v1.InjectMicrophoneRequest
import io.github.noamcohen48.tap.api.v1.InjectMicrophoneResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import io.github.noamcohen48.tap.api.v1.MicrophonePreset as MicrophonePresetProto
import io.github.noamcohen48.tap.api.v1.MicrophoneStatus as MicrophoneStatusProto

/**
 * Which recordings [Device.microphone] replaces: the capture preset (Android
 * `MediaRecorder.AudioSource`) an app opens its microphone stream with.
 */
enum class MicrophonePreset {
    /** `AudioSource.MIC`: what most recorders use. */
    MIC,
    CAMCORDER,
    VOICE_RECOGNITION,

    /** Calls and VoIP apps. */
    VOICE_COMMUNICATION,
}

/** Microphone injection's wire format: 48 kHz, 2 channels, signed 16-bit little-endian PCM. */
object MicrophonePcm {
    const val SAMPLE_RATE = 48_000
    const val FRAME_BYTES = 4
    const val MAX_CHUNK_BYTES = 32_768

    /** 20 ms per message: small enough that a cancelled call stops promptly. */
    internal const val CHUNK_BYTES = SAMPLE_RATE * FRAME_BYTES / 50

    /**
     * How far writers run ahead of what the device reported as played: enough to hide the
     * report's own delay (about 100 ms plus ADB), little enough that a stop is heard soon.
     */
    internal const val LEAD_FRAMES = SAMPLE_RATE / 2L

    internal fun duration(frames: Long): Duration = (frames * 1_000_000_000.0 / SAMPLE_RATE).toLong().nanoseconds

    /**
     * The PCM of a 16-bit PCM WAV file's [bytes] as 48 kHz stereo PCM16LE: mono is duplicated to
     * both channels, another sample rate is resampled linearly. Anything but 1 or 2 channels of
     * 16-bit integer PCM (`WAVE_FORMAT_PCM` or its extensible form) is refused with
     * [IllegalArgumentException]. A data size past the end of the file (a WAV written to a pipe)
     * means "to the end". There is no length limit; [Microphone.play] and [Device.injectMicrophone]
     * with a [Path] convert a file as they stream it instead of holding it all in memory.
     */
    fun fromWav(bytes: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        WavReader(ByteArrayChannel(bytes)).use { reader -> reader.chunks(CHUNK_BYTES).forEach(out::write) }
        return out.toByteArray()
    }

    internal fun checkPcm(pcm: ByteArray) =
        require(pcm.isNotEmpty() && pcm.size % FRAME_BYTES == 0) { "pcm must be a non-empty run of whole $FRAME_BYTES-byte frames, not ${pcm.size} bytes" }

    internal fun checkChunk(chunk: ByteArray) =
        require(chunk.size in FRAME_BYTES..MAX_CHUNK_BYTES && chunk.size % FRAME_BYTES == 0) {
            "each chunk must be $FRAME_BYTES..$MAX_CHUNK_BYTES bytes of whole frames, not ${chunk.size}"
        }

    /** [pcm] in [CHUNK_BYTES] messages (the last may be shorter). */
    internal inline fun pieces(
        pcm: ByteArray,
        each: (ByteArray) -> Unit,
    ) {
        for (offset in pcm.indices step CHUNK_BYTES) each(pcm.copyOfRange(offset, minOf(pcm.size, offset + CHUNK_BYTES)))
    }
}

/** Where [Device.startMicrophone]'s playback is ([MicrophoneStatus.state]). */
enum class MicrophoneState {
    /** [Device.startMicrophone] was not called on this attachment. */
    IDLE,
    PLAYING,

    /** It played to its end. */
    FINISHED,

    /** By [Device.stopMicrophone]. */
    STOPPED,

    /** See [MicrophoneStatus.error]. */
    FAILED,

    /** A state this client version does not know. */
    UNKNOWN,
}

/** The running, or else the last, playback of [Device.startMicrophone]. */
data class MicrophoneStatus(
    val state: MicrophoneState,
    val preset: MicrophonePreset?,
    val framesPlayed: Long,
    val framesTotal: Long,
    /** The clock of the `*MonotonicNs` fields: the one event log entries and recording timelines use. */
    val clockId: String,
    val startedMonotonicNs: Long?,
    /** Null while it plays. */
    val endedMonotonicNs: Long?,
    val error: String?,
) {
    val playing: Boolean get() = state == MicrophoneState.PLAYING

    /** How much of it played so far. */
    val played: Duration get() = MicrophonePcm.duration(framesPlayed)

    /** How long the audio is. */
    val total: Duration get() = MicrophonePcm.duration(framesTotal)
}

internal fun MicrophonePreset.toProto() = MicrophonePresetProto.valueOf("MICROPHONE_PRESET_$name")

internal fun MicrophoneStatusProto.toModel() =
    MicrophoneStatus(
        MicrophoneState.entries.firstOrNull { "MICROPHONE_STATE_$it" == state.name } ?: MicrophoneState.UNKNOWN,
        MicrophonePreset.entries.firstOrNull { it.toProto() == preset },
        framesPlayed,
        framesTotal,
        clockId,
        startedMonotonicNs.takeIf { it != 0L },
        endedMonotonicNs.takeIf { it != 0L },
        error.ifEmpty { null },
    )

/** Audio to play, already checked: [chunks] of the wire format, and the file behind them to [close]. */
internal class MicrophoneAudio(
    val chunks: Flow<ByteArray>,
    val close: () -> Unit = {},
) {
    companion object {
        fun of(pcm: ByteArray): MicrophoneAudio {
            MicrophonePcm.checkPcm(pcm)
            return MicrophoneAudio(flow { MicrophonePcm.pieces(pcm) { emit(it) } })
        }

        suspend fun of(
            wav: Path,
            chunkBytes: Int = MicrophonePcm.CHUNK_BYTES,
        ): MicrophoneAudio {
            val reader = withContext(Dispatchers.IO) { WavReader(Files.newByteChannel(wav)) }
            return MicrophoneAudio(flow { for (chunk in reader.chunks(chunkBytes)) emit(chunk) }.flowOn(Dispatchers.IO), reader::close)
        }
    }
}

/** Audio playing in the background ([Microphone.play]). */
class Playback internal constructor(
    private val scope: CoroutineScope,
) {
    internal var first = -1L // stream positions in frames; -1 until known
    internal var last = -1L
    internal val end = CompletableDeferred<Unit>()
    internal lateinit var job: Job

    /** Frames sent to the device so far. */
    @Volatile
    var frames: Long = 0
        internal set

    /** When its first frame played, on the [Microphone.clockId] clock; null before. */
    @Volatile
    var startedMonotonicNs: Long? = null
        internal set

    /** When its last frame played; null before. */
    @Volatile
    var finishedMonotonicNs: Long? = null
        internal set

    /** It played to its end, was stopped, or failed. */
    val done: Boolean get() = end.isCompleted

    /** Suspends until every frame of it played; throws when the microphone stopped first. */
    suspend fun await() {
        try {
            end.await()
        } catch (stopped: TapException) {
            scope.ensureActive() // stopped by a cancellation or a failed call: that is what to report
            throw stopped
        }
    }

    /**
     * Sends no more of it. What the device already has (up to half a second) still plays;
     * [Microphone.abort] cuts that too, and ends the microphone.
     */
    fun stop() = job.cancel()
}

/**
 * An open microphone injection on one device, inside [Device.microphone]: apps hear it until the
 * block is left. [play] audio in the background, or [write] PCM as it becomes available; both
 * play in the order they were called, and between them the device plays silence: the app keeps
 * hearing this input, not the real microphone.
 */
class Microphone internal constructor(
    private val serial: String,
    private val scope: CoroutineScope,
) {
    private class Progress(
        val played: Long,
        val ended: Boolean,
    )

    // Bounded by LEAD_FRAMES, which writers wait for.
    private val queue = Channel<ByteArray>(Channel.UNLIMITED)
    private val turn = Mutex() // fair: writers go in calling order
    private val lock = Any()
    private val playbacks = mutableListOf<Playback>()
    private val live = CompletableDeferred<Unit>()
    private val progress = MutableStateFlow(Progress(0, false))
    private lateinit var call: Job
    private var finished = false
    private var playedNs = 0L // when `progress` was reported

    @Volatile private var written = 0L // changed only by the writer whose turn it is

    @Volatile private var closed = false

    @Volatile private var aborted = false

    /** The clock of every `*MonotonicNs` here: the one event log entries, recording timelines and [Device.listenAudio] use. */
    @Volatile
    var clockId: String = ""
        private set

    /** When apps started hearing this input. */
    @Volatile
    var startedMonotonicNs: Long = 0
        private set

    /** Frames the device played so far; reported about every 100 ms. */
    val framesPlayed: Long get() = progress.value.played

    /** Starts the call and returns once apps hear it; its failure fails [scope]. */
    internal suspend fun open(
        header: InjectMicrophoneHeader,
        inject: (Flow<InjectMicrophoneRequest>) -> Flow<InjectMicrophoneResponse>,
    ) {
        val requests =
            flow {
                emit(InjectMicrophoneRequest.newBuilder().setHeader(header).build())
                for (pcm in queue) emit(InjectMicrophoneRequest.newBuilder().setPcm(ByteString.copyFrom(pcm)).build())
            }
        // Off the caller's thread, so that a block that blocks does not starve the audio.
        call =
            scope.launch(Dispatchers.Default) {
                try {
                    inject(requests).collect(::received)
                    if (!finished) throw TapException(stoppedMessage)
                } catch (failure: Throwable) {
                    // A cancelled call may end with gRPC's CANCELLED status instead of the cancellation.
                    currentCoroutineContext().ensureActive()
                    throw failure
                }
            }
        // Once the call is complete, so that its failure has reached [scope] before anyone sees the end.
        call.invokeOnCompletion { ended() }
        live.await()
    }

    private fun received(response: InjectMicrophoneResponse) {
        when (response.partCase) {
            InjectMicrophoneResponse.PartCase.STARTED -> {
                clockId = response.started.clockId
                startedMonotonicNs = response.started.startedMonotonicNs
                live.complete(Unit)
            }

            InjectMicrophoneResponse.PartCase.PLAYED -> played(response.played.frames, response.played.monotonicNs)

            InjectMicrophoneResponse.PartCase.FINISHED -> {
                finished = true
                played(response.finished.frames, response.finished.monotonicNs)
            }

            else -> Unit
        }
    }

    private fun played(
        frames: Long,
        nowNs: Long,
    ) = synchronized(lock) {
        progress.value = Progress(maxOf(frames, framesPlayed), false)
        playedNs = nowNs
        for (playback in playbacks) {
            if (playback.startedMonotonicNs == null && playback.first in 0 until framesPlayed) {
                val since = MicrophonePcm.duration(framesPlayed - playback.first).inWholeNanoseconds
                playback.startedMonotonicNs = maxOf(startedMonotonicNs, nowNs - since)
            }
            finishIfPlayed(playback, nowNs)
        }
        playbacks.removeAll { it.done }
    }

    private fun finishIfPlayed(
        playback: Playback,
        nowNs: Long,
    ) {
        if (playback.last < 0 || framesPlayed < playback.last) return
        playback.finishedMonotonicNs = nowNs
        playback.end.complete(Unit)
    }

    private fun ended() =
        synchronized(lock) {
            progress.value = Progress(framesPlayed, true)
            playbacks.forEach { it.end.completeExceptionally(TapException(stoppedMessage)) }
            playbacks.clear()
        }

    private val stoppedMessage = "the microphone injection on $serial was stopped"

    /** What a caller that met the end throws: the cancellation when that is why it ended (a failed call cancels [scope]). */
    private fun stopped(): TapException {
        scope.ensureActive()
        return TapException(stoppedMessage)
    }

    private fun checkOpen() {
        if (aborted) throw stopped()
        check(!closed) { "the microphone is closed" }
    }

    /**
     * Plays [pcm] (48 kHz stereo signed 16-bit little-endian, whole 4-byte frames, any length)
     * after everything given before. Returns once the device is within half a second of its end,
     * so a producer is held to real time.
     */
    suspend fun write(pcm: ByteArray) {
        MicrophonePcm.checkPcm(pcm)
        checkOpen()
        turn.withLock { MicrophonePcm.pieces(pcm) { send(it) } }
    }

    /**
     * Plays the 16-bit PCM WAV file [wav] of this machine (mono or stereo, any sample rate, any
     * length: it is converted as it plays) in the background, after everything given before, and
     * returns at once:
     *
     * ```
     * device.microphone {
     *     play(Path.of("turn-on-the-lights.wav"))
     *     app.element(res("search")).tap() // while it plays
     * }
     * ```
     *
     * [IllegalArgumentException] for a WAV it cannot use. Wait for its end with [Playback.await],
     * cut it with [Playback.stop].
     */
    suspend fun play(wav: Path): Playback {
        checkOpen()
        return play(MicrophoneAudio.of(wav))
    }

    /** [play] with 48 kHz stereo signed 16-bit little-endian PCM ([MicrophonePcm]). */
    suspend fun play(pcm: ByteArray): Playback = play(MicrophoneAudio.of(pcm))

    /**
     * [play] with [chunks] of PCM (each 4 to 32768 bytes of whole frames), for example from a
     * speech synthesizer; the flow may pause as long as it likes. A failure of the flow stops
     * the microphone and is thrown by [Device.microphone].
     */
    suspend fun play(chunks: Flow<ByteArray>): Playback = play(MicrophoneAudio(chunks))

    internal fun play(audio: MicrophoneAudio): Playback {
        checkOpen()
        val playback = Playback(scope)
        synchronized(lock) {
            if (progress.value.ended) throw stopped()
            playbacks += playback
        }
        // Undispatched up to the lock: that is what keeps the calling order.
        playback.job =
            scope.launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) {
                turn.withLock {
                    yield()
                    playback.first = written
                    try {
                        audio.chunks.collect { chunk ->
                            MicrophonePcm.checkChunk(chunk)
                            send(chunk)
                            playback.frames += chunk.size / MicrophonePcm.FRAME_BYTES
                        }
                    } finally {
                        allSent(playback) // before the next one's turn, so that it cannot be done first
                    }
                }
            }
        playback.job.invokeOnCompletion {
            audio.close()
            allSent(playback) // when it was stopped before its turn
        }
        return playback
    }

    /** No more of [playback] will be sent: its end is known, and may have played already. */
    private fun allSent(playback: Playback) =
        synchronized(lock) {
            if (playback.last >= 0) return@synchronized
            if (playback.first < 0) playback.first = written
            playback.last = playback.first + playback.frames
            if (playback in playbacks && !aborted) finishIfPlayed(playback, maxOf(playedNs, startedMonotonicNs)) // no later report may come
            playbacks.remove(playback.takeIf { it.done })
        }

    private suspend fun send(chunk: ByteArray) {
        val now = progress.first { it.ended || written - it.played < MicrophonePcm.LEAD_FRAMES }
        if (now.ended) throw stopped()
        queue.trySend(chunk)
        written += chunk.size / MicrophonePcm.FRAME_BYTES
    }

    /** Suspends until everything given so far has played. */
    suspend fun awaitPlayed() {
        if (aborted) throw stopped()
        val given = turn.withLock { written }
        if (progress.first { it.ended || it.played >= given }.played < given) throw stopped()
    }

    /** Stops at once and drops what was not played yet; what the block does next goes on without audio. Idempotent. */
    fun abort() {
        aborted = true
        synchronized(lock) { playbacks.toList() }.forEach { it.job.cancel() }
        call.cancel()
    }

    /** Plays out everything given so far and ends the call. */
    internal suspend fun close() {
        closed = true
        if (aborted) return
        turn.withLock { queue.close() }
        call.join()
    }
}

// KSDATAFORMAT_SUBTYPE_PCM, serialized in the WAV GUID byte order.
private val pcmSubformat = byteArrayOf(1, 0, 0, 0, 0, 0, 0x10, 0, 0x80.toByte(), 0, 0, 0xaa.toByte(), 0, 0x38, 0x9b.toByte(), 0x71)

/** Input frames a WAV is read in: memory stays flat whatever its duration. */
private const val READ_FRAMES = MicrophonePcm.SAMPLE_RATE / 10

/**
 * A 16-bit PCM WAV read incrementally as 48 kHz stereo PCM16LE: the header is checked when
 * constructed ([IllegalArgumentException], closing [channel]), the audio converted as it is read.
 * The same rules as the Python client's `WavReader`.
 */
internal class WavReader(
    private val channel: java.nio.channels.SeekableByteChannel,
) : java.io.Closeable {
    private val channels: Int
    private val converter: Converter
    private var remaining: Long
    private var first: ByteArray?

    init {
        try {
            val header = parseHeader()
            channels = header.channels
            remaining = header.dataBytes
            converter = Converter(channels, header.rate)
            // The first block is read now, so a WAV without audio fails before anything is sent.
            val block = readBlock()
            require(block.size >= 2 * channels) { "the WAV has no audio" }
            first = block
        } catch (failure: Throwable) {
            channel.close()
            throw failure
        }
    }

    /** The converted PCM in pieces of [size] bytes (the last may be shorter). */
    fun chunks(size: Int): Sequence<ByteArray> =
        sequence {
            var pending = ByteArray(0)
            var leftover = ByteArray(0)
            while (true) {
                val read = first ?: readBlock()
                first = null
                if (read.isEmpty()) break
                val block = if (leftover.isEmpty()) read else leftover + read
                val whole = block.size - block.size % (2 * channels)
                leftover = block.copyOfRange(whole, block.size)
                pending += converter.feed(block, whole)
                var offset = 0
                while (pending.size - offset >= size) {
                    yield(pending.copyOfRange(offset, offset + size))
                    offset += size
                }
                pending = pending.copyOfRange(offset, pending.size)
            }
            pending += converter.flush()
            for (offset in pending.indices step size) yield(pending.copyOfRange(offset, minOf(pending.size, offset + size)))
        }

    override fun close() = channel.close()

    private class Header(
        val channels: Int,
        val rate: Int,
        val dataBytes: Long,
    )

    private fun readBlock(): ByteArray = read(minOf(READ_FRAMES * 2L * channels, remaining).toInt()).also { remaining -= it.size }

    private fun read(size: Int): ByteArray {
        val buffer = java.nio.ByteBuffer.allocate(size)
        while (buffer.hasRemaining() && channel.read(buffer) > 0) Unit
        return buffer.array().copyOf(buffer.position())
    }

    private fun parseHeader(): Header {
        val riff = read(12)
        require(riff.size == 12 && ascii(riff, 0) == "RIFF" && ascii(riff, 8) == "WAVE") { "not a RIFF/WAVE file" }
        val total = channel.size()
        var fmt: IntArray? = null
        var data: LongArray? = null
        var offset = 12L
        while (offset + 8 <= total) {
            channel.position(offset)
            val header = read(8)
            if (header.size < 8) break
            val id = ascii(header, 0)
            val size = le(header, 4, 4)
            val body = offset + 8
            val fits = body + size <= total
            if (id == "data") {
                data = longArrayOf(body, if (fits) size else total - body)
                if (!fits) break
            } else if (!fits) {
                break // a truncated chunk after the audio is ignored; before it, fmt or data is missing
            } else if (id == "fmt ") {
                fmt = parseFmt(read(minOf(size, 64L).toInt()), size)
            }
            offset = body + size + (size and 1L)
        }
        val (format, count, rate, bits) = requireNotNull(fmt) { "no fmt chunk" }
        require(format == 1 && bits == 16 && count in 1..2 && rate > 0) {
            "expected 16-bit PCM WAV with 1 or 2 channels, not format $format, $bits-bit, $count channels"
        }
        val (start, length) = requireNotNull(data) { "no data chunk" }
        channel.position(start)
        return Header(count, rate, length)
    }

    private fun parseFmt(
        body: ByteArray,
        size: Long,
    ): IntArray {
        require(size >= 16 && body.size >= 16) { "fmt chunk shorter than 16 bytes" }
        var format = le(body, 0, 2).toInt()
        if (format == 0xfffe) {
            // WAVE_FORMAT_EXTENSIBLE
            require(size >= 40 && body.size >= 40) { "extensible fmt chunk shorter than 40 bytes" }
            require(body.copyOfRange(24, 40).contentEquals(pcmSubformat)) { "expected the extensible PCM subformat" }
            format = 1
        }
        return intArrayOf(format, le(body, 2, 2).toInt(), le(body, 4, 4).toInt(), le(body, 14, 2).toInt())
    }

    private fun le(
        bytes: ByteArray,
        at: Int,
        width: Int,
    ): Long {
        var value = 0L
        for (i in width - 1 downTo 0) value = (value shl 8) or (bytes[at + i].toLong() and 0xff)
        return value
    }

    private fun ascii(
        bytes: ByteArray,
        at: Int,
    ) = String(bytes, at, 4, Charsets.US_ASCII)
}

/**
 * Interleaved 16-bit input frames to 48 kHz stereo PCM16LE, block by block. Resampling is linear
 * interpolation, exactly as converting the whole file at once would give: output frame `i` sits at
 * input position `i * rate / 48000`, and there are `frames * 48000 / rate` of them (at least one).
 */
internal class Converter(
    private val channels: Int,
    private val rate: Int,
) {
    private val step = rate.toDouble() / MicrophonePcm.SAMPLE_RATE
    private var window = ShortArray(0) // stereo input samples from frame `base` on
    private var windowSize = 0
    private var base = 0L
    private var total = 0L
    private var produced = 0L

    /** Converts the first [length] bytes (whole input frames) of [pcm]. */
    fun feed(
        pcm: ByteArray,
        length: Int,
    ): ByteArray {
        val frames = length / (2 * channels)
        val stereo = ShortArray(frames * 2)
        for (f in 0 until frames) {
            for (c in 0..1) {
                val at = 2 * (f * channels + if (channels == 1) 0 else c)
                stereo[2 * f + c] = ((pcm[at].toInt() and 0xff) or (pcm[at + 1].toInt() shl 8)).toShort()
            }
        }
        total += frames
        if (rate == MicrophonePcm.SAMPLE_RATE) {
            produced += frames
            return bytes(stereo, stereo.size)
        }
        if (windowSize + stereo.size > window.size) window = window.copyOf(maxOf(window.size * 2, windowSize + stereo.size))
        stereo.copyInto(window, windowSize)
        windowSize += stereo.size
        return emit(final = false)
    }

    fun flush(): ByteArray = if (rate == MicrophonePcm.SAMPLE_RATE) ByteArray(0) else emit(final = true)

    private fun emit(final: Boolean): ByteArray {
        val limit =
            if (final) {
                if (total > 0) maxOf(1L, total * MicrophonePcm.SAMPLE_RATE / rate) else 0L
            } else {
                total * MicrophonePcm.SAMPLE_RATE / rate
            }
        val last = total - 1
        var out = ShortArray(0)
        var size = 0
        var i = produced
        while (i < limit) {
            val position = i * step
            var j = position.toLong()
            if (!final && j + 1 > last) break
            j = minOf(j, last)
            val k = minOf(j + 1, last)
            val t = position - j
            val a = (2 * (j - base)).toInt()
            val b = (2 * (k - base)).toInt()
            if (size + 2 > out.size) out = out.copyOf(maxOf(64, out.size * 2))
            for (c in 0..1) {
                val from = window[a + c].toInt()
                out[size++] = (from + (window[b + c] - from) * t).toInt().toShort()
            }
            i++
        }
        produced = i
        val keep = minOf((i * step).toLong(), if (last >= 0) last else 0)
        if (keep > base) {
            val drop = (2 * (keep - base)).toInt()
            window.copyInto(window, 0, drop, windowSize)
            windowSize -= drop
            base = keep
        }
        return bytes(out, size)
    }

    private fun bytes(
        samples: ShortArray,
        count: Int,
    ): ByteArray {
        val out = ByteArray(count * 2)
        for (s in 0 until count) {
            out[2 * s] = samples[s].toInt().toByte()
            out[2 * s + 1] = (samples[s].toInt() shr 8).toByte()
        }
        return out
    }
}

/** A read-only [java.nio.channels.SeekableByteChannel] over [bytes]. */
internal class ByteArrayChannel(
    private val bytes: ByteArray,
) : java.nio.channels.SeekableByteChannel {
    private var position = 0L
    private var open = true

    override fun read(dst: java.nio.ByteBuffer): Int {
        if (position >= bytes.size) return -1
        val count = minOf(dst.remaining().toLong(), bytes.size - position).toInt()
        dst.put(bytes, position.toInt(), count)
        position += count
        return count
    }

    override fun write(src: java.nio.ByteBuffer): Int = throw java.nio.channels.NonWritableChannelException()

    override fun position() = position

    override fun position(newPosition: Long) = apply { position = newPosition }

    override fun size() = bytes.size.toLong()

    override fun truncate(size: Long): java.nio.channels.SeekableByteChannel = throw java.nio.channels.NonWritableChannelException()

    override fun isOpen() = open

    override fun close() {
        open = false
    }
}
