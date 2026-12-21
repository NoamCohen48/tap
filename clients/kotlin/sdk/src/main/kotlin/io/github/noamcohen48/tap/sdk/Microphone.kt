package io.github.noamcohen48.tap.sdk

/**
 * Which recordings [Device.injectMicrophone] replaces: the capture preset (Android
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
     * An open microphone's local queue (0.5 s of 20 ms chunks). Together with gRPC flow control it
     * bounds how far [OpenMicrophone.write] runs ahead of the device's real-time playback.
     */
    internal const val QUEUE_CHUNKS = 25

    /**
     * The PCM of a 16-bit PCM WAV file's [bytes] as 48 kHz stereo PCM16LE: mono is duplicated to
     * both channels, another sample rate is resampled linearly. Anything but 1 or 2 channels of
     * 16-bit integer PCM (`WAVE_FORMAT_PCM` or its extensible form) is refused with
     * [IllegalArgumentException]. A data size past the end of the file (a WAV written to a pipe)
     * means "to the end". There is no length limit; [Device.injectMicrophone] with a [java.nio.file.Path]
     * converts a file as it streams it instead of holding it all in memory.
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

/**
 * An open microphone ([Device.microphone]): each [write] plays its PCM after what was written
 * before, in real time, and a pause between writes plays silence.
 */
class OpenMicrophone internal constructor(
    private val queue: kotlinx.coroutines.channels.SendChannel<ByteArray>,
    private val start: () -> Unit,
) {
    internal var started = false
        private set

    /**
     * Queues [pcm] (48 kHz stereo signed 16-bit little-endian, whole 4-byte frames, any length)
     * to play after what was written before. Suspends while the device is more than about half a
     * second plus gRPC's flow-control window behind, so a fast producer is held to real time
     * instead of buffering without bound. The first write starts the call.
     */
    suspend fun write(pcm: ByteArray) {
        MicrophonePcm.checkPcm(pcm)
        if (!started) {
            started = true
            start()
        }
        MicrophonePcm.pieces(pcm) { queue.send(it) }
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
