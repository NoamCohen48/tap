package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.ListenAudioResponse
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.Closeable
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The sources [Device.listenAudio] and [Device.startRecording] capture. */
internal val AUDIO_SOURCES = setOf("output", "playback", "mic")

/** The decoder setup of a live audio stream: Opus at [sampleRate] Hz, [channels] channels. */
class AudioStreamHeader(
    val streamId: String,
    /** The clock of [AudioStreamPacket.receivedMonotonicNs]: the one event log entries, recording timelines and history use. */
    val clockId: String,
    val source: String,
    /** The OpusHead identification header (RFC 7845 section 5.1). */
    val opusHead: ByteArray,
    val sampleRate: Int,
    val channels: Int,
)

/** One raw Opus packet (no container) as the server received it. */
class AudioStreamPacket(
    /** 1, 2, 3, … per stream, dropped packets included: a jump is a loss. */
    val seq: Long,
    /** The device's capture time; a jump beyond the previous packet's duration is a pause or a loss. */
    val ptsUs: Long,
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

/** Live audio inside [Device.listenAudio]: the [header], then [packets] as the server gets them. */
class AudioListener internal constructor(
    val header: AudioStreamHeader,
    private val responses: ReceiveChannel<ListenAudioResponse>,
) {
    /** Packets lost so far because this listener read too slowly. */
    @Volatile
    var dropped: Long = 0
        private set

    /**
     * The packets, until the block returns; collect it once. It ends with an exception when the
     * capture fails or the device is detached.
     */
    val packets: Flow<AudioStreamPacket> =
        flow {
            for (response in responses) {
                val packet = response.packet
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

    internal companion object {
        fun header(response: ListenAudioResponse): AudioStreamHeader {
            if (!response.hasHeader()) throw TapException("the server sent audio before its header")
            val header = response.header
            return AudioStreamHeader(
                header.streamId,
                header.clockId,
                header.source,
                header.opusHead.toByteArray(),
                header.sampleRate,
                header.channels,
            )
        }
    }
}

/**
 * Writes what a listener heard as an Ogg Opus stream (RFC 7845) any player opens:
 *
 * ```
 * device.listenAudio("output") {
 *     OggOpusWriter(Files.newOutputStream(heard), header).use { ogg ->
 *         packets.takeWhile { it.receivedMonotonicNs < deadline }.collect { ogg.write(it) }
 *     }
 * }
 * ```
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
        const val MAX_FILL_US = 600_000_000L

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
