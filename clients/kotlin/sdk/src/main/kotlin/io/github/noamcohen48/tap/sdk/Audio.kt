package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.ListenAudioResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.ChannelResult
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SeekableByteChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.TimeSource
import io.github.noamcohen48.tap.api.v1.AudioLevel as AudioLevelProto
import io.github.noamcohen48.tap.api.v1.AudioSource as AudioSourceProto

/** What [Device.listenAudio], [Device.hear] and recordings capture. */
enum class AudioSource {
    /** [PLAYBACK] where the device has it (Android 13+), else [OUTPUT]. */
    AUTO,

    /** Everything the device plays; its speakers go quiet meanwhile (Android 11+). */
    OUTPUT,

    /** What apps play; the device stays audible, apps may opt out (Android 13+). */
    PLAYBACK,

    /**
     * The microphone, or the injected audio while [Device.microphone] runs with
     * [MicrophonePreset.MIC] (Android 11+).
     */
    MIC,
}

internal fun AudioSource.toProto() = AudioSourceProto.valueOf("AUDIO_SOURCE_$name")

/** Null for none; [AudioSource.AUTO] for a source this client version does not know. */
internal fun AudioSourceProto.toModel(): AudioSource? =
    if (this == AudioSourceProto.AUDIO_SOURCE_UNSPECIFIED) null else AudioSource.entries.firstOrNull { it.toProto() == this } ?: AudioSource.AUTO

/** What a listener's packets hold ([Device.listenAudio]). */
sealed interface AudioFormat {
    /**
     * Interleaved signed 16-bit little-endian samples, decoded by the server. [sampleRate] is
     * 8000, 12000, 16000, 24000 or 48000; one channel is a mix of both. Most speech recognizers
     * want `Pcm(16_000, 1)`.
     */
    data class Pcm(
        val sampleRate: Int = 48_000,
        val channels: Int = 2,
    ) : AudioFormat {
        init {
            require(sampleRate in setOf(8_000, 12_000, 16_000, 24_000, 48_000)) { "sampleRate must be 8000, 12000, 16000, 24000 or 48000, not $sampleRate" }
            require(channels in 1..2) { "channels must be 1 or 2, not $channels" }
        }
    }

    /** The raw Opus packets of the capture, 48 kHz stereo. */
    data object Opus : AudioFormat
}

/**
 * How loud audio was, in dB relative to full scale: 0 is the loudest there is, -100 digital
 * silence. A quiet room through a microphone is around -60, speech -30 to -10.
 */
data class AudioLevel(
    val peakDbfs: Double,
    /** The average loudness. */
    val rmsDbfs: Double,
) {
    /** Nothing in it was as loud as [thresholdDbfs]. */
    fun isSilent(thresholdDbfs: Double = -60.0): Boolean = peakDbfs < thresholdDbfs

    internal companion object {
        fun of(pcm: ByteArray): AudioLevel {
            val samples = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            var peak = 0
            var squares = 0.0
            for (i in 0 until samples.limit()) {
                val sample = samples[i].toInt()
                peak = maxOf(peak, abs(sample))
                squares += sample.toDouble() * sample
            }
            return AudioLevel(dbfs(peak.toDouble()), dbfs(sqrt(squares / maxOf(1, samples.limit()))))
        }

        private fun dbfs(value: Double) = if (value > 0) maxOf(-100.0, 20 * log10(value / 32_768)) else -100.0
    }
}

internal fun AudioLevelProto.toModel() = AudioLevel(peakDbfs, rmsDbfs)

/** What a listener's packets hold: [format] audio at [sampleRate] Hz. */
class AudioStreamHeader(
    val streamId: String,
    /** The clock of every `*MonotonicNs` here: the one event log entries, recording timelines and [Device.microphone] use. */
    val clockId: String,
    /** What is captured; the source [AudioSource.AUTO] chose. */
    val source: AudioSource,
    /** The OpusHead identification header (RFC 7845 section 5.1); empty for PCM. */
    val opusHead: ByteArray,
    val sampleRate: Int,
    val channels: Int,
    /** When this listener started. */
    val startedMonotonicNs: Long = 0,
) {
    val format: AudioFormat get() = if (opusHead.isEmpty()) AudioFormat.Pcm(sampleRate, channels) else AudioFormat.Opus
}

/** 20 ms of audio, usually, as the server received it. */
class AudioStreamPacket(
    /** 1, 2, 3, … per listener, dropped packets included: a jump is a loss. */
    val seq: Long,
    /** The device's capture time; a jump beyond the previous packet's duration is a pause or a loss. */
    val ptsUs: Long,
    /** Samples ([AudioFormat.Pcm]), or one raw Opus packet (no container). */
    val data: ByteArray,
    val durationUs: Long,
    /** Host receipt on the [AudioStreamHeader.clockId] clock. */
    val receivedMonotonicNs: Long,
    val receivedEpochMs: Long,
    /**
     * Packets this listener lost right before this one because it read too slowly. The server
     * never buffers without bound: a slow reader loses packets, it does not slow the capture.
     */
    val droppedBefore: Long,
)

/** PCM heard from a device ([Device.hear], [AudioListener.hear]). As an [Artifact] it is a WAV file. */
class HeardAudio(
    /**
     * Interleaved signed 16-bit little-endian samples. Pauses and lost packets inside it are
     * silence of the same length, so positions in it are times; it is shorter than asked for
     * when the device sent nothing at its end.
     */
    val pcm: ByteArray,
    val sampleRate: Int,
    val channels: Int,
    val source: AudioSource,
    val clockId: String,
    /** When its first sample was received, on the [clockId] clock; when listening started for empty audio. */
    val startedMonotonicNs: Long,
    /** Packets lost in it because this client read too slowly. */
    val dropped: Long,
) : Artifact {
    override val bytes: ByteArray get() = wavHeader(sampleRate, channels, pcm.size.toLong()) + pcm
    override val mediaType: String get() = "audio/wav"
    override val extension: String get() = "wav"

    val duration: Duration get() = (pcm.size.toLong() * 1_000_000 / (2L * channels * sampleRate)).microseconds

    /** How loud it was. */
    val level: AudioLevel by lazy { AudioLevel.of(pcm) }

    /** Its loudest sample: 0 is full scale, -100 digital silence. */
    val peakDbfs: Double get() = level.peakDbfs

    /** Its average loudness. */
    val rmsDbfs: Double get() = level.rmsDbfs

    /** Nothing in it was as loud as [thresholdDbfs]. */
    fun isSilent(thresholdDbfs: Double = -60.0): Boolean = level.isSilent(thresholdDbfs)

    override fun toString(): String = "HeardAudio($source, $duration, peak ${"%.1f".format(java.util.Locale.ROOT, peakDbfs)} dBFS)"
}

private fun wavHeader(
    sampleRate: Int,
    channels: Int,
    dataBytes: Long,
): ByteArray =
    ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        // A file past 4 GiB says "to the end", as streaming writers do.
        val size = if (dataBytes > 0xFFFF_FFFFL - 36) -1 else dataBytes.toInt()
        put("RIFF".toByteArray())
        putInt(if (size == -1) -1 else size + 36)
        put("WAVEfmt ".toByteArray())
        putInt(16)
        putShort(1)
        putShort(channels.toShort())
        putInt(sampleRate)
        putInt(sampleRate * channels * 2)
        putShort((channels * 2).toShort())
        putShort(16)
        put("data".toByteArray())
        putInt(size)
    }.array()

/** Joins PCM packets, with silence where the device's capture time jumps. */
private class PcmJoiner(
    private val header: AudioStreamHeader,
) {
    private var nextPtsUs: Long? = null
    var dropped = 0L
        private set
    var startedNs = header.startedMonotonicNs
        private set

    fun add(
        packet: AudioStreamPacket,
        write: (ByteArray) -> Unit,
    ) {
        val expected = nextPtsUs
        if (expected == null) {
            startedNs = packet.receivedMonotonicNs
        } else {
            var gap = minOf(packet.ptsUs - expected, MAX_FILL_US)
            if (gap >= 20_000) {
                while (gap > 0) { // in pieces: a pause can be long
                    val piece = minOf(gap, 1_000_000L)
                    write(ByteArray((piece * header.sampleRate / 1_000_000).toInt() * 2 * header.channels))
                    gap -= piece
                }
            }
        }
        dropped += packet.droppedBefore
        nextPtsUs = packet.ptsUs + packet.durationUs
        write(packet.data)
    }
}

/** A PCM WAV file written as it comes; its sizes are filled in when closed. */
private class WavWriter(
    private val file: SeekableByteChannel,
    private val header: AudioStreamHeader,
) : Closeable {
    private val joiner = PcmJoiner(header)
    private var size = 0L

    init {
        put(wavHeader(header.sampleRate, header.channels, 0))
    }

    fun write(packet: AudioStreamPacket) =
        joiner.add(packet) {
            put(it)
            size += it.size
        }

    private fun put(bytes: ByteArray) {
        val buffer = ByteBuffer.wrap(bytes)
        while (buffer.hasRemaining()) file.write(buffer)
    }

    override fun close() =
        file.use {
            it.position(0)
            put(wavHeader(header.sampleRate, header.channels, size))
        }
}

/**
 * Live audio inside [Device.listenAudio]: [hear] the next seconds, [save] it to a file, or collect
 * its [packets] as the server gets them. All of them read the same stream: each takes what the
 * one before left, so use them one after another.
 */
class AudioListener internal constructor(
    val header: AudioStreamHeader,
    private val responses: ReceiveChannel<ListenAudioResponse>,
) {
    /** Packets lost so far because this listener read too slowly. */
    @Volatile
    var dropped: Long = 0
        private set

    /**
     * The packets, until the block returns or the stream's duration passed. It ends with an
     * exception when the capture fails or the device is detached.
     */
    val packets: Flow<AudioStreamPacket> = packets(null)

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun packets(duration: Duration?): Flow<AudioStreamPacket> =
        flow {
            val end = duration?.let { TimeSource.Monotonic.markNow() + it }
            while (end == null || end.hasNotPassedNow()) {
                val next =
                    select<ChannelResult<ListenAudioResponse>?> {
                        responses.onReceiveCatching { it }
                        if (end != null) onTimeout(-end.elapsedNow()) { null }
                    } ?: return@flow
                next.exceptionOrNull()?.let { throw it }
                val packet = next.getOrNull()?.packet ?: return@flow
                dropped += packet.droppedBefore
                emit(
                    AudioStreamPacket(
                        packet.seq,
                        packet.ptsUs,
                        packet.data.toByteArray(),
                        packet.durationUs,
                        packet.receivedMonotonicNs,
                        packet.receivedEpochMs,
                        packet.droppedBefore,
                    ),
                )
            }
        }

    /**
     * What the device played since listening started, or since the last read, up to [duration]
     * from now; without [duration], up to the end of the stream:
     *
     * ```
     * val heard = device.listenAudio {
     *     app.element(res("play")).tap()
     *     hear(3.seconds)
     * }
     * assertFalse(heard.isSilent())
     * ```
     *
     * It holds all of it in memory: use [save] for hours of audio. Between reads the last five
     * seconds or so are kept; what came before is counted in [dropped].
     */
    suspend fun hear(duration: Duration? = null): HeardAudio {
        requirePositive(duration)
        check(header.format is AudioFormat.Pcm) { "hear needs PCM, not Opus: listenAudio(format = AudioFormat.Pcm())" }
        val joiner = PcmJoiner(header)
        val pcm = ByteArrayOutputStream()
        packets(duration).collect { packet -> joiner.add(packet) { pcm.write(it) } }
        return HeardAudio(pcm.toByteArray(), header.sampleRate, header.channels, header.source, header.clockId, joiner.startedNs, joiner.dropped)
    }

    /**
     * Writes what it hears to [path] as it comes, for [duration] or else until the stream ends:
     * a `.wav` file, or `.opus` / `.ogg` for [AudioFormat.Opus]. Pauses are kept, as silence;
     * memory stays flat. Cancelling it keeps what was written, as a complete file. Returns [path].
     */
    suspend fun save(
        path: Path,
        duration: Duration? = null,
    ): Path {
        requirePositive(duration)
        val opus = header.format == AudioFormat.Opus
        val allowed = if (opus) listOf("opus", "ogg") else listOf("wav")
        require(path.fileName.toString().substringAfterLast('.', "").lowercase() in allowed) {
            "${if (opus) "Opus" else "PCM"} audio is saved as ${allowed.joinToString(" or ") { ".$it" }}, not ${path.fileName}"
        }
        val (writer, write) =
            withContext(Dispatchers.IO) {
                path.toAbsolutePath().parent?.let(Files::createDirectories)
                if (opus) {
                    OggOpusWriter(Files.newOutputStream(path).buffered(), header).let { it to it::write }
                } else {
                    val file = Files.newByteChannel(path, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)
                    WavWriter(file, header).let { it to it::write }
                }
            }
        try {
            packets(duration).collect { packet -> withContext(Dispatchers.IO) { write(packet) } }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { writer.close() }
        }
        return path
    }

    internal companion object {
        fun header(response: ListenAudioResponse): AudioStreamHeader {
            if (!response.hasHeader()) throw TapException("the server sent audio before its header")
            val header = response.header
            return AudioStreamHeader(
                header.streamId,
                header.clockId,
                header.source.toModel() ?: AudioSource.AUTO,
                header.opusHead.toByteArray(),
                header.sampleRate,
                header.channels,
                header.startedMonotonicNs,
            )
        }
    }
}

/** A time limit on the wire: 0 for none, at least 1. */
internal fun limitMs(duration: Duration?): Long {
    requirePositive(duration)
    return duration?.inWholeMilliseconds?.coerceIn(1, Int.MAX_VALUE * 1_000L) ?: 0
}

private fun requirePositive(duration: Duration?) = require(duration == null || duration.isPositive()) { "duration must be positive, not $duration" }

/** The longest pause filled with silence, so that a broken timestamp cannot fill a disk. */
private const val MAX_FILL_US = 600_000_000L

/**
 * Writes the packets of an [AudioFormat.Opus] listener as an Ogg Opus stream (RFC 7845) any
 * player opens. [AudioListener.save] does this for a file; use it to write elsewhere.
 *
 * Pauses and lost packets (a jump in the device's capture time) are filled with concealed 20 ms
 * frames, so the file keeps the stream's timing; at most 10 minutes per jump. [close] ends the
 * stream and closes [out].
 */
class OggOpusWriter(
    private val out: OutputStream,
    header: AudioStreamHeader,
) : Closeable {
    private val serial: Int
    private var sequence = 0
    private var granule = 0L
    private var held: Pair<ByteArray, Long>? = null
    private var nextPtsUs: Long? = null
    private var closed = false

    /** Packets written, fill frames included. */
    var packets: Long = 0
        private set

    init {
        val head = header.opusHead
        require(head.size >= 19 && String(head, 0, 8, Charsets.US_ASCII) == "OpusHead") { "header.opusHead is not an OpusHead" }
        serial = ByteBuffer.wrap(header.streamId.toByteArray().copyOf(4)).order(ByteOrder.LITTLE_ENDIAN).int
        page(head, 0, BOS)
        val vendor = "tap".toByteArray()
        val tags =
            ByteBuffer.allocate(8 + 4 + vendor.size + 4).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("OpusTags".toByteArray())
                putInt(vendor.size)
                put(vendor)
                putInt(0)
            }
        page(tags.array(), 0, 0)
    }

    /** Appends one packet, after filling any gap since the previous one. */
    fun write(packet: AudioStreamPacket) {
        check(!closed) { "OggOpusWriter is closed" }
        nextPtsUs?.let { expected ->
            var gap = minOf(packet.ptsUs - expected, MAX_FILL_US)
            while (gap >= FRAME_US) {
                append(SILENT_FRAME, 960)
                gap -= FRAME_US
            }
        }
        append(packet.data, maxOf(1, packet.durationUs * 48 / 1000))
        nextPtsUs = packet.ptsUs + packet.durationUs
    }

    private fun append(
        data: ByteArray,
        samples: Long,
    ) {
        held?.let { (bytes, count) ->
            granule += count
            page(bytes, granule, 0)
        }
        held = data to samples
        packets++
    }

    /** Writes the last page (end of stream) and closes the output. */
    override fun close() {
        if (closed) return
        closed = true
        out.use {
            val last = held
            if (last != null) {
                granule += last.second
                page(last.first, granule, EOS)
            } else {
                page(ByteArray(0), granule, EOS)
            }
            it.flush()
        }
    }

    private fun page(
        data: ByteArray,
        granule: Long,
        flags: Int,
    ) {
        val lacing = if (data.isEmpty()) ByteArray(0) else ByteArray(data.size / 255 + 1) { if (it < data.size / 255) 255.toByte() else (data.size % 255).toByte() }
        require(lacing.size <= 255) { "an Opus packet larger than one Ogg page" }
        val page =
            ByteBuffer.allocate(27 + lacing.size + data.size).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("OggS".toByteArray())
                put(0)
                put(flags.toByte())
                putLong(granule)
                putInt(serial)
                putInt(sequence++)
                putInt(0)
                put(lacing.size.toByte())
                put(lacing)
                put(data)
            }
        val bytes = page.array()
        page.putInt(22, crc(bytes))
        out.write(bytes)
    }

    private companion object {
        const val BOS = 0x02
        const val EOS = 0x04
        const val FRAME_US = 20_000L

        /** A 20 ms 48 kHz stereo CELT TOC with no frame data: decoders conceal it (RFC 6716 §3.2.1). */
        val SILENT_FRAME = byteArrayOf(0xFC.toByte())

        val TABLE =
            IntArray(256) { byte ->
                var crc = byte shl 24
                repeat(8) { crc = if (crc and 0x80000000.toInt() != 0) (crc shl 1) xor 0x04C11DB7 else crc shl 1 }
                crc
            }

        fun crc(data: ByteArray): Int {
            var crc = 0
            for (byte in data) crc = (crc shl 8) xor TABLE[((crc ushr 24) xor (byte.toInt() and 0xff)) and 0xff]
            return crc
        }
    }
}
