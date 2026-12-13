package io.github.noamcohen48.tap.host

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/**
 * Writes H.264 video (Annex B in) and/or Opus audio to a fragmented MP4 without re-encoding:
 * `ftyp` + `moov` up front, then `moof` + `mdat` fragments, each for one track. Every fragment
 * written is complete on disk, so a file cut short (daemon killed, host crash before [finish])
 * still plays up to its last fragment. [finish] writes the rest and patches the durations in.
 *
 * The tracks are fixed at construction. The header needs every track's configuration, so
 * samples given before the last [configureVideo]/[configureAudio] are kept in memory and
 * written once the header is.
 *
 * Times are microseconds on the recording's own timeline; the caller decides them and each
 * track's first sample may start after 0 (its first fragment's decode time says where). A
 * sample's duration is the gap to the next one of its track, so each is held until the next
 * arrives. The last video frame lasts until the end time given to [finish]; the last audio
 * packet lasts as long as its Opus frames.
 *
 * Android's real-time encoders emit no B-frames, so decode order is presentation order and no
 * composition offsets are written. A video configuration that changes mid-stream (rotation,
 * encoder reset) is written in-band before the next key frame; the sample entry keeps the
 * first one.
 */
class Mp4Writer(
    path: Path,
    video: Boolean = true,
    audio: Boolean = false,
) : Closeable {
    private class Sample(
        val data: ByteArray,
        val key: Boolean,
        val timeUs: Long,
        /** The sample's own length; null = until the end given to [finish]. */
        val ownTicks: Long?,
    )

    private class Pending(
        val data: ByteArray,
        val key: Boolean,
        val durationTicks: Long,
    )

    private class Track(
        val id: Int,
        val timescale: Int,
        val maxSamples: Int,
        /** Video: a key frame starts a fragment, so a cut file decodes from its last one. */
        val keyStartsFragment: Boolean,
    ) {
        var held: Sample? = null
        val fragment = ArrayList<Pending>()
        var fragmentBytes = 0L
        var started = false
        /** Decode time of the next fragment to write; after [finish], the track's end. */
        var decodeTicks = 0L
        var samples = 0L
        var tkhdOffset = 0L
        var mdhdOffset = 0L

        fun ticks(us: Long): Long = us * timescale / 1_000_000L
    }

    private val channel = FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
    private val videoTrack = if (video) Track(1, VIDEO_TIMESCALE, VIDEO_FRAGMENT_SAMPLES, true) else null
    private val audioTrack = if (audio) Track(if (video) 2 else 1, AUDIO_TIMESCALE, AUDIO_FRAGMENT_SAMPLES, false) else null
    private val tracks = listOfNotNull(videoTrack, audioTrack)
    private var videoConfig: VideoConfig? = null
    private var opusHead: ByteArray? = null
    private var inBand: List<ByteArray>? = null
    private var sequence = 0
    private var headerWritten = false
    private var mvhdOffset = 0L
    private var mehdOffset = 0L
    private var finished = false

    private class VideoConfig(
        val units: List<ByteArray>,
        val width: Int,
        val height: Int,
    )

    init {
        require(video || audio) { "an MP4 needs a track" }
    }

    /** Video frames written so far (held or not). */
    val videoSamples: Long get() = videoTrack?.samples ?: 0

    /** Audio packets written so far (held or not). */
    val audioSamples: Long get() = audioTrack?.samples ?: 0

    /** Whether every track is configured and the header is on disk. */
    val ready: Boolean get() = headerWritten

    /** SPS/PPS (Annex B) and the stream's size. The first call configures the track. */
    fun configureVideo(
        annexB: ByteArray,
        width: Int,
        height: Int,
    ) {
        check(!finished) { "writer finished" }
        checkNotNull(videoTrack) { "this MP4 has no video track" }
        val units = nalUnits(annexB).filter { (it[0].toInt() and 0x1f) in setOf(7, 8) }
        require(units.any { (it[0].toInt() and 0x1f) == 7 } && units.any { (it[0].toInt() and 0x1f) == 8 }) {
            "H.264 configuration has no SPS and PPS"
        }
        val current = videoConfig
        if (current == null) {
            videoConfig = VideoConfig(units, width, height)
            maybeWriteHeader()
        } else if (!sameUnits(current.units, units)) {
            inBand = units
        } else {
            inBand = null
        }
    }

    /** The Opus stream's `OpusHead` (RFC 7845). Later ones are ignored: the stream keeps its first. */
    fun configureAudio(opusHead: ByteArray) {
        check(!finished) { "writer finished" }
        checkNotNull(audioTrack) { "this MP4 has no audio track" }
        require(opusHead.size >= 19 && String(opusHead, 0, 8, Charsets.US_ASCII) == "OpusHead") { "not an OpusHead" }
        require(opusHead[18].toInt() == 0 || opusHead.size >= 21 + opusHead[9]) { "OpusHead channel mapping is truncated" }
        if (this.opusHead != null) return
        this.opusHead = opusHead.copyOf()
        maybeWriteHeader()
    }

    /** An access unit (Annex B) at [timeUs]; times must not go backwards. The first must be a key frame. */
    fun writeVideo(
        annexB: ByteArray,
        key: Boolean,
        timeUs: Long,
    ) {
        check(!finished) { "writer finished" }
        val track = checkNotNull(videoTrack) { "this MP4 has no video track" }
        check(videoConfig != null) { "configure video before writing frames" }
        require(track.held != null || track.started || key) { "the first sample must be a key frame" }
        var units = nalUnits(annexB).filter { (it[0].toInt() and 0x1f) !in setOf(7, 8, 9) }
        if (key) {
            inBand?.let { units = it + units }
            inBand = null
        }
        if (units.isEmpty()) return
        add(track, Sample(lengthPrefixed(units), key, timeUs, null))
    }

    /** One Opus packet at [timeUs]; times must not go backwards. */
    fun writeAudio(
        packet: ByteArray,
        timeUs: Long,
    ) {
        check(!finished) { "writer finished" }
        val track = checkNotNull(audioTrack) { "this MP4 has no audio track" }
        check(opusHead != null) { "configure audio before writing packets" }
        require(packet.isNotEmpty()) { "empty Opus packet" }
        add(track, Sample(packet.copyOf(), true, timeUs, opusSamples(packet).toLong()))
    }

    /** Writes everything, ending the last video frame at [endUs] (at least one tick after it), and closes the file. */
    fun finish(endUs: Long) {
        if (finished) return
        try {
            if (headerWritten) {
                for (track in tracks) {
                    track.held?.let { push(track, it, it.ownTicks ?: (track.ticks(endUs) - track.ticks(it.timeUs))) }
                    track.held = null
                    flush(track)
                }
                patchDurations()
            }
            channel.force(true)
        } finally {
            finished = true
            channel.close()
        }
    }

    /** Closes without writing held samples; what was flushed stays a playable file. */
    override fun close() {
        if (finished) return
        finished = true
        channel.close()
    }

    private fun add(
        track: Track,
        sample: Sample,
    ) {
        val previous = track.held
        require(previous == null || sample.timeUs >= previous.timeUs) { "sample time went backwards" }
        if (previous != null) {
            push(track, previous, track.ticks(sample.timeUs) - track.ticks(previous.timeUs))
        } else if (!track.started) {
            track.started = true
            track.decodeTicks = track.ticks(sample.timeUs.coerceAtLeast(0))
        }
        track.held = sample
        track.samples++
    }

    private fun push(
        track: Track,
        sample: Sample,
        durationTicks: Long,
    ) {
        if (track.keyStartsFragment && sample.key && track.fragment.isNotEmpty()) flush(track)
        track.fragment += Pending(sample.data, sample.key, durationTicks.coerceAtLeast(1))
        track.fragmentBytes += sample.data.size
        if (track.fragment.size >= track.maxSamples || track.fragmentBytes >= FRAGMENT_BYTES) flush(track)
    }

    /** Writes the track's pending samples as one fragment; before the header, they wait. */
    private fun flush(track: Track) {
        if (!headerWritten || track.fragment.isEmpty()) return
        sequence++
        val fragment = track.fragment
        val trunSize = 12 + 8 + fragment.size * 12
        val trafSize = 8 + 16 + 20 + trunSize
        val moofSize = 8 + 16 + trafSize
        val out = ByteArrayOutputStream(moofSize + 8)
        val data = DataOutputStream(out)
        data.box("moof") {
            fullBox("mfhd", 0, 0) { writeInt(sequence) }
            box("traf") {
                fullBox("tfhd", 0, 0x020000) { writeInt(track.id) } // default-base-is-moof
                fullBox("tfdt", 1, 0) { writeLong(track.decodeTicks) }
                fullBox("trun", 0, 0x000001 or 0x000100 or 0x000200 or 0x000400) {
                    writeInt(fragment.size)
                    writeInt(moofSize + 8) // data offset from the moof start to the first sample
                    for (sample in fragment) {
                        writeInt(sample.durationTicks.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                        writeInt(sample.data.size)
                        writeInt(if (sample.key) 0x02000000 else 0x01010000)
                    }
                }
            }
        }
        check(out.size() == moofSize) { "moof size mismatch" }
        val payload = fragment.sumOf { it.data.size.toLong() }
        data.writeInt(Math.toIntExact(8 + payload))
        data.writeBytes("mdat")
        writeFully(ByteBuffer.wrap(out.toByteArray()))
        fragment.forEach { writeFully(ByteBuffer.wrap(it.data)) }
        track.decodeTicks += fragment.sumOf { it.durationTicks }
        fragment.clear()
        track.fragmentBytes = 0
    }

    private fun maybeWriteHeader() {
        if (headerWritten) return
        if (videoTrack != null && videoConfig == null) return
        if (audioTrack != null && opusHead == null) return
        val out = ByteArrayOutputStream()
        val data = DataOutputStream(out)
        data.box("ftyp") {
            writeBytes("isom")
            writeInt(0x200)
            listOfNotNull("isom", "iso5", "iso6", "mp41", "avc1".takeIf { videoTrack != null }, "Opus".takeIf { audioTrack != null })
                .forEach { writeBytes(it) }
        }
        data.box("moov") {
            fullBox("mvhd", 1, 0) {
                writeLong(0) // creation
                writeLong(0) // modification
                writeInt(MOVIE_TIMESCALE)
                writeLong(0) // duration, patched by finish
                writeInt(0x00010000) // rate 1.0
                writeShort(0x0100) // volume 1.0
                write(ByteArray(10))
                matrix()
                write(ByteArray(24))
                writeInt(tracks.size + 1)
            }
            videoTrack?.let { track -> videoTrak(track, checkNotNull(videoConfig)) }
            audioTrack?.let { track -> audioTrak(track, checkNotNull(opusHead)) }
            box("mvex") {
                fullBox("mehd", 1, 0) {
                    writeLong(0) // fragment duration, patched by finish
                }
                for (track in tracks) {
                    fullBox("trex", 0, 0) {
                        writeInt(track.id)
                        writeInt(1) // sample description
                        writeInt(0)
                        writeInt(0)
                        writeInt(0)
                    }
                }
            }
        }
        val header = out.toByteArray()
        // Version-1 boxes: size, type, version/flags, then 64-bit creation and modification times.
        mvhdOffset = findBox(header, "moov", "mvhd") + 12 + 16 + 4
        mehdOffset = findBox(header, "moov", "mvex", "mehd") + 12
        tracks.forEachIndexed { index, track ->
            val trak = trakOffset(header, index)
            val local = header.copyOfRange(trak.toInt(), trak.toInt() + ByteBuffer.wrap(header).getInt(trak.toInt()))
            track.tkhdOffset = trak + findBox(local, "trak", "tkhd") + 12 + 16 + 4 + 4
            track.mdhdOffset = trak + findBox(local, "trak", "mdia", "mdhd") + 12 + 16 + 4
        }
        writeFully(ByteBuffer.wrap(header))
        headerWritten = true
        tracks.forEach { flush(it) }
    }

    /** The offset of the [index]th `trak` in `moov`. */
    private fun trakOffset(
        header: ByteArray,
        index: Int,
    ): Long {
        val buffer = ByteBuffer.wrap(header)
        val moov = findBox(header, "moov").toInt()
        var position = moov + 8
        var seen = 0
        while (position < moov + buffer.getInt(moov)) {
            if (String(header, position + 4, 4, Charsets.US_ASCII) == "trak" && seen++ == index) return position.toLong()
            position += buffer.getInt(position)
        }
        error("trak $index not found")
    }

    private fun DataOutputStream.trackHeader(
        track: Track,
        audio: Boolean,
        width: Int,
        height: Int,
    ) = fullBox("tkhd", 1, 0x000003) { // enabled, in movie
        writeLong(0)
        writeLong(0)
        writeInt(track.id)
        writeInt(0)
        writeLong(0) // duration, patched by finish
        write(ByteArray(8))
        writeShort(0) // layer
        writeShort(0) // alternate group
        writeShort(if (audio) 0x0100 else 0) // volume
        writeShort(0)
        matrix()
        writeInt(width shl 16)
        writeInt(height shl 16)
    }

    private fun DataOutputStream.mediaHeader(track: Track) =
        fullBox("mdhd", 1, 0) {
            writeLong(0)
            writeLong(0)
            writeInt(track.timescale)
            writeLong(0) // duration, patched by finish
            writeShort(0x55c4) // "und"
            writeShort(0)
        }

    private fun DataOutputStream.handler(
        type: String,
        name: String,
    ) = fullBox("hdlr", 0, 0) {
        writeInt(0)
        writeBytes(type)
        write(ByteArray(12))
        writeBytes(name)
        writeByte(0)
    }

    private fun DataOutputStream.dataInformation() =
        box("dinf") {
            fullBox("dref", 0, 0) {
                writeInt(1)
                fullBox("url ", 0, 1) {}
            }
        }

    private fun DataOutputStream.emptySampleTables(entry: DataOutputStream.() -> Unit) =
        box("stbl") {
            fullBox("stsd", 0, 0) {
                writeInt(1)
                entry()
            }
            fullBox("stts", 0, 0) { writeInt(0) }
            fullBox("stsc", 0, 0) { writeInt(0) }
            fullBox("stsz", 0, 0) {
                writeInt(0)
                writeInt(0)
            }
            fullBox("stco", 0, 0) { writeInt(0) }
        }

    private fun DataOutputStream.videoTrak(
        track: Track,
        config: VideoConfig,
    ) = box("trak") {
        trackHeader(track, false, config.width, config.height)
        box("mdia") {
            mediaHeader(track)
            handler("vide", "Tap video")
            box("minf") {
                fullBox("vmhd", 0, 1) { write(ByteArray(8)) }
                dataInformation()
                emptySampleTables {
                    box("avc1") {
                        write(ByteArray(6))
                        writeShort(1) // data reference index
                        write(ByteArray(16))
                        writeShort(config.width)
                        writeShort(config.height)
                        writeInt(0x00480000) // 72 dpi
                        writeInt(0x00480000)
                        writeInt(0)
                        writeShort(1) // frame count
                        write(ByteArray(32)) // compressor name
                        writeShort(0x0018) // depth
                        writeShort(-1)
                        box("avcC") { avcConfiguration(config.units) }
                    }
                }
            }
        }
    }

    /** Opus in ISO BMFF (opus-codec.org "Encapsulation of Opus in ISO Base Media File Format"). */
    private fun DataOutputStream.audioTrak(
        track: Track,
        head: ByteArray,
    ) = box("trak") {
        trackHeader(track, true, 0, 0)
        box("mdia") {
            mediaHeader(track)
            handler("soun", "Tap audio")
            box("minf") {
                fullBox("smhd", 0, 0) { writeInt(0) }
                dataInformation()
                emptySampleTables {
                    val channels = head[9].toInt() and 0xff
                    box("Opus") {
                        write(ByteArray(6))
                        writeShort(1) // data reference index
                        write(ByteArray(8))
                        writeShort(channels)
                        writeShort(16) // sample size
                        writeShort(0)
                        writeShort(0)
                        writeInt(AUDIO_TIMESCALE shl 16)
                        box("dOps") {
                            // OpusHead is little-endian; dOps carries the same fields big-endian.
                            val le = ByteBuffer.wrap(head).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                            writeByte(0) // version
                            writeByte(channels)
                            writeShort(le.getShort(10).toInt())
                            writeInt(le.getInt(12))
                            writeShort(le.getShort(16).toInt())
                            val family = head[18].toInt() and 0xff
                            writeByte(family)
                            if (family != 0) write(head, 19, 2 + channels)
                        }
                    }
                }
            }
        }
    }

    private fun patchDurations() {
        var movie = 0L
        for (track in tracks) {
            val trackMovie = track.decodeTicks * MOVIE_TIMESCALE / track.timescale
            movie = maxOf(movie, trackMovie)
            patch(track.tkhdOffset, trackMovie)
            patch(track.mdhdOffset, track.decodeTicks)
        }
        patch(mvhdOffset, movie)
        patch(mehdOffset, movie)
    }

    private fun patch(
        offset: Long,
        value: Long,
    ) {
        val buffer = ByteBuffer.allocate(8).putLong(value).flip()
        var position = offset
        while (buffer.hasRemaining()) position += channel.write(buffer, position)
    }

    private fun writeFully(buffer: ByteBuffer) {
        while (buffer.hasRemaining()) channel.write(buffer)
    }

    private fun DataOutputStream.avcConfiguration(units: List<ByteArray>) {
        val sps = units.filter { (it[0].toInt() and 0x1f) == 7 }
        val pps = units.filter { (it[0].toInt() and 0x1f) == 8 }
        val first = sps.first()
        require(first.size >= 4) { "SPS too short" }
        writeByte(1)
        writeByte(first[1].toInt())
        writeByte(first[2].toInt())
        writeByte(first[3].toInt())
        writeByte(0xff) // 4-byte NAL lengths
        writeByte(0xe0 or sps.size)
        sps.forEach {
            writeShort(it.size)
            write(it)
        }
        writeByte(pps.size)
        pps.forEach {
            writeShort(it.size)
            write(it)
        }
    }

    private fun DataOutputStream.matrix() {
        listOf(0x00010000, 0, 0, 0, 0x00010000, 0, 0, 0, 0x40000000).forEach { writeInt(it) }
    }

    companion object {
        private const val MOVIE_TIMESCALE = 1000
        private const val VIDEO_TIMESCALE = 90_000
        private const val AUDIO_TIMESCALE = 48_000

        /** Bounds a video fragment: a key frame always starts one; a still screen leaves at most this pending. */
        const val VIDEO_FRAGMENT_SAMPLES = 30

        /** Bounds an audio fragment: about a second of 20 ms Opus packets. */
        const val AUDIO_FRAGMENT_SAMPLES = 50
        const val FRAGMENT_BYTES = 2L * 1024 * 1024

        /** Samples at 48 kHz in one Opus packet, from its TOC byte (RFC 6716 §3.1); 960 (20 ms) if malformed. */
        fun opusSamples(packet: ByteArray): Int {
            if (packet.isEmpty()) return 960
            val toc = packet[0].toInt() and 0xff
            val config = toc shr 3
            val frame =
                when {
                    config < 12 -> intArrayOf(480, 960, 1920, 2880)[config and 3]
                    config < 16 -> intArrayOf(480, 960)[config and 1]
                    else -> intArrayOf(120, 240, 480, 960)[config and 3]
                }
            val frames =
                when (toc and 3) {
                    0 -> 1
                    1, 2 -> 2
                    else -> if (packet.size > 1) (packet[1].toInt() and 0x3f).coerceAtLeast(1) else 1
                }
            return (frame * frames).coerceAtMost(5760)
        }

        /** NAL units of an Annex B stream, without their start codes. */
        fun nalUnits(annexB: ByteArray): List<ByteArray> {
            val starts = ArrayList<Pair<Int, Int>>() // (start code offset, payload offset)
            var i = 0
            while (i + 2 < annexB.size) {
                if (annexB[i].toInt() == 0 && annexB[i + 1].toInt() == 0 && annexB[i + 2].toInt() == 1) {
                    val codeStart = if (i > 0 && annexB[i - 1].toInt() == 0) i - 1 else i
                    starts += codeStart to i + 3
                    i += 3
                } else {
                    i++
                }
            }
            return starts.mapIndexedNotNull { index, (_, payload) ->
                val end = if (index + 1 < starts.size) starts[index + 1].first else annexB.size
                if (end > payload) annexB.copyOfRange(payload, end) else null
            }
        }

        /** The offset of the box at [path] (each a child of the one before) in [bytes]. */
        internal fun findBox(
            bytes: ByteArray,
            vararg path: String,
        ): Long {
            val buffer = ByteBuffer.wrap(bytes)
            var start = 0
            var end = bytes.size
            var found = -1
            for ((depth, type) in path.withIndex()) {
                found = -1
                var position = start
                while (position + 8 <= end) {
                    val size = buffer.getInt(position)
                    val name = String(bytes, position + 4, 4, Charsets.US_ASCII)
                    require(size >= 8 && position + size <= end) { "malformed box at $position" }
                    if (name == type) {
                        found = position
                        break
                    }
                    position += size
                }
                require(found >= 0) { "box ${path.take(depth + 1).joinToString("/")} not found" }
                start = found + 8
                end = found + buffer.getInt(found)
            }
            return found.toLong()
        }

        private fun lengthPrefixed(units: List<ByteArray>): ByteArray {
            val buffer = ByteBuffer.allocate(units.sumOf { 4 + it.size })
            units.forEach { buffer.putInt(it.size).put(it) }
            return buffer.array()
        }

        private fun sameUnits(
            a: List<ByteArray>,
            b: List<ByteArray>,
        ) = a.size == b.size && a.indices.all { a[it].contentEquals(b[it]) }
    }
}

private inline fun DataOutputStream.box(
    type: String,
    body: DataOutputStream.() -> Unit,
) {
    val content = ByteArrayOutputStream()
    DataOutputStream(content).body()
    writeInt(8 + content.size())
    writeBytes(type)
    content.writeTo(this)
}

private inline fun DataOutputStream.fullBox(
    type: String,
    version: Int,
    flags: Int,
    body: DataOutputStream.() -> Unit,
) = box(type) {
    writeInt((version shl 24) or (flags and 0xffffff))
    body()
}
