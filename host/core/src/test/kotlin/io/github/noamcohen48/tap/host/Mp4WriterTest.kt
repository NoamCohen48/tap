package io.github.noamcohen48.tap.host

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

class Mp4WriterTest {
    @TempDir lateinit var temp: Path

    private val sps = byteArrayOf(0x67, 0x42, 0xc0.toByte(), 0x1e, 0x11, 0x22)
    private val pps = byteArrayOf(0x68, 0xce.toByte(), 0x3c, 0x80.toByte())

    private fun annexB(vararg units: ByteArray): ByteArray =
        units.fold(ByteArray(0)) { acc, unit -> acc + byteArrayOf(0, 0, 0, 1) + unit }

    private fun boxes(
        bytes: ByteArray,
        from: Int = 0,
        to: Int = bytes.size,
    ): List<Pair<String, Int>> {
        val out = ArrayList<Pair<String, Int>>()
        var position = from
        while (position + 8 <= to) {
            val size = ByteBuffer.wrap(bytes, position, 4).int
            out += String(bytes, position + 4, 4, Charsets.US_ASCII) to position
            position += size
        }
        return out
    }

    @Test fun `splits Annex B with three and four byte start codes`() {
        val stream = byteArrayOf(0, 0, 0, 1, 0x67, 1, 2, 0, 0, 1, 0x68, 3, 0, 0, 0, 1, 0x65, 4, 5)
        val units = Mp4Writer.nalUnits(stream)
        assertEquals(3, units.size)
        assertArrayEquals(byteArrayOf(0x67, 1, 2), units[0])
        assertArrayEquals(byteArrayOf(0x68, 3), units[1])
        assertArrayEquals(byteArrayOf(0x65, 4, 5), units[2])
    }

    @Test fun `writes a header, one fragment per GOP and the final duration`() {
        val file = temp.resolve("a.mp4")
        Mp4Writer(file).apply {
            configureVideo(annexB(sps, pps), 320, 240)
            writeVideo(annexB(byteArrayOf(0x09, 0x10), byteArrayOf(0x65, 1, 2, 3)), key = true, timeUs = 0)
            writeVideo(annexB(byteArrayOf(0x41, 4)), key = false, timeUs = 66_666)
            writeVideo(annexB(byteArrayOf(0x65, 5)), key = true, timeUs = 1_000_000)
            finish(2_500_000)
        }
        val bytes = Files.readAllBytes(file)
        assertEquals(listOf("ftyp", "moov", "moof", "mdat", "moof", "mdat"), boxes(bytes).map { it.first })
        val mvhd = Mp4Writer.findBox(bytes, "moov", "mvhd").toInt()
        assertEquals(2500L, ByteBuffer.wrap(bytes, mvhd + 12 + 16 + 4, 8).long) // ms
        val mdhd = Mp4Writer.findBox(bytes, "moov", "trak", "mdia", "mdhd").toInt()
        assertEquals(225_000L, ByteBuffer.wrap(bytes, mdhd + 12 + 16 + 4, 8).long) // 90 kHz
        val avcc = Mp4Writer.findBox(bytes, "moov", "trak", "mdia", "minf", "stbl", "stsd").toInt()
        assertTrue(String(bytes, avcc, 200, Charsets.ISO_8859_1).contains("avcC"))
        // The access unit delimiter is dropped and the slice is length-prefixed.
        val firstMdat = boxes(bytes).first { it.first == "mdat" }.second
        assertArrayEquals(byteArrayOf(0, 0, 0, 4, 0x65, 1, 2, 3), bytes.copyOfRange(firstMdat + 8, firstMdat + 16))
    }

    @Test fun `a changed configuration is written in-band before the next key frame`() {
        val file = temp.resolve("b.mp4")
        val sps2 = byteArrayOf(0x67, 0x42, 0xc0.toByte(), 0x1f, 0x33)
        Mp4Writer(file).apply {
            configureVideo(annexB(sps, pps), 320, 240)
            writeVideo(annexB(byteArrayOf(0x65, 1)), key = true, timeUs = 0)
            configureVideo(annexB(sps2, pps), 240, 320)
            writeVideo(annexB(byteArrayOf(0x65, 2)), key = true, timeUs = 100_000)
            finish(200_000)
        }
        val bytes = Files.readAllBytes(file)
        val second = boxes(bytes).filter { it.first == "mdat" }[1].second
        val expected = byteArrayOf(0, 0, 0, 5) + sps2 + byteArrayOf(0, 0, 0, 4) + pps + byteArrayOf(0, 0, 0, 2, 0x65, 2)
        assertArrayEquals(expected, bytes.copyOfRange(second + 8, second + 8 + expected.size))
    }

    @Test fun `refuses frames before the header, a leading P-frame and time going backwards`() {
        Mp4Writer(temp.resolve("c.mp4")).use { writer ->
            assertThrows(IllegalStateException::class.java) { writer.writeVideo(annexB(byteArrayOf(0x65)), true, 0) }
            writer.configureVideo(annexB(sps, pps), 10, 10)
            assertThrows(IllegalArgumentException::class.java) { writer.writeVideo(annexB(byteArrayOf(0x41)), false, 0) }
            writer.writeVideo(annexB(byteArrayOf(0x65)), true, 10)
            assertThrows(IllegalArgumentException::class.java) { writer.writeVideo(annexB(byteArrayOf(0x41)), false, 5) }
        }
    }

    /** Real H.264 from ffmpeg, muxed by the writer, read back by ffprobe: whole, and cut short. */
    @Test fun `ffprobe decodes the file, and a file never finished up to its last fragment`() {
        assumeTrue(runCatching { ProcessBuilder("ffprobe", "-version").start().waitFor() == 0 }.getOrDefault(false))
        val source = temp.resolve("in.h264")
        val encode =
            ProcessBuilder(
                "ffmpeg", "-loglevel", "error", "-f", "lavfi", "-i", "testsrc=size=320x240:rate=15", "-t", "4",
                "-c:v", "libx264", "-bf", "0", "-g", "15", "-x264-params", "aud=1", "-f", "h264", source.toString(),
            ).redirectErrorStream(true).start()
        assumeTrue(encode.waitFor(60, TimeUnit.SECONDS) && encode.exitValue() == 0, "ffmpeg cannot encode H.264 here")
        val units = Mp4Writer.nalUnits(Files.readAllBytes(source))
        val accessUnits = ArrayList<MutableList<ByteArray>>()
        for (unit in units) {
            if ((unit[0].toInt() and 0x1f) == 9 || accessUnits.isEmpty()) accessUnits += ArrayList<ByteArray>()
            accessUnits.last() += unit
        }
        val config = accessUnits.first().filter { (it[0].toInt() and 0x1f) in setOf(7, 8) }
        val whole = temp.resolve("whole.mp4")
        val partial = temp.resolve("partial.mp4")
        val writer = Mp4Writer(whole)
        writer.configureVideo(annexB(*config.toTypedArray()), 320, 240)
        accessUnits.forEachIndexed { index, au ->
            val key = au.any { (it[0].toInt() and 0x1f) == 5 }
            writer.writeVideo(annexB(*au.toTypedArray()), key, index * 1_000_000L / 15)
            if (index == 40) Files.copy(whole, partial) // as a killed daemon leaves it: no finish
        }
        writer.finish(accessUnits.size * 1_000_000L / 15)

        fun probe(file: Path): List<String> {
            val process =
                ProcessBuilder(
                    "ffprobe", "-v", "error", "-count_frames", "-select_streams", "v:0",
                    "-show_entries", "stream=codec_name,width,height,nb_read_frames:format=duration",
                    "-of", "default=noprint_wrappers=1", file.toString(),
                ).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            process.waitFor(30, TimeUnit.SECONDS)
            return output.lines().filter { it.isNotBlank() }
        }
        val full = probe(whole)
        assertTrue("codec_name=h264" in full && "width=320" in full && "height=240" in full, full.toString())
        assertTrue("nb_read_frames=60" in full, full.toString())
        val duration = full.first { it.startsWith("duration=") }.substringAfter('=').toDouble()
        assertEquals(4.0, duration, 0.1)
        // Fragments are flushed at each key frame (every 15 frames): frames 0..29 were on disk at index 40.
        assertTrue("nb_read_frames=30" in probe(partial), probe(partial).toString())
    }

    private fun opusHead(
        channels: Int = 2,
        preSkip: Int = 312,
    ): ByteArray =
        ByteBuffer
            .allocate(19)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .put("OpusHead".toByteArray())
            .put(1)
            .put(channels.toByte())
            .putShort(preSkip.toShort())
            .putInt(48_000)
            .putShort(0)
            .put(0)
            .array()

    @Test fun `Opus packet durations come from the TOC byte`() {
        assertEquals(960, Mp4Writer.opusSamples(byteArrayOf(0xfc.toByte()))) // CELT 20 ms, one frame
        assertEquals(480, Mp4Writer.opusSamples(byteArrayOf(0xf4.toByte()))) // CELT 10 ms
        assertEquals(1920, Mp4Writer.opusSamples(byteArrayOf(0x09))) // SILK 20 ms, two frames
        assertEquals(5760, Mp4Writer.opusSamples(byteArrayOf(0x1b, 0x02))) // SILK 60 ms, code 3 with two frames
    }

    @Test fun `the header waits for both tracks, and a late audio track starts at its own time`() {
        val file = temp.resolve("av.mp4")
        Mp4Writer(file, video = true, audio = true).apply {
            configureVideo(annexB(sps, pps), 320, 240)
            writeVideo(annexB(byteArrayOf(0x65, 1)), key = true, timeUs = 0)
            writeVideo(annexB(byteArrayOf(0x41, 2)), key = false, timeUs = 500_000)
            assertEquals(false, ready)
            configureAudio(opusHead())
            assertEquals(true, ready)
            writeAudio(byteArrayOf(0xfc.toByte(), 1), timeUs = 700_000)
            writeAudio(byteArrayOf(0xfc.toByte(), 2), timeUs = 720_000)
            finish(1_000_000)
        }
        val bytes = Files.readAllBytes(file)
        val top = boxes(bytes).map { it.first }
        assertEquals(listOf("ftyp", "moov"), top.take(2))
        assertEquals(3, top.count { it == "moof" }) // video held until the header, the rest of the video, audio
        val moov = Mp4Writer.findBox(bytes, "moov").toInt()
        val moovEnd = moov + ByteBuffer.wrap(bytes, moov, 4).int
        assertEquals(2, boxes(bytes, moov + 8, moovEnd).count { it.first == "trak" })
        assertEquals(2, boxes(bytes, Mp4Writer.findBox(bytes, "moov", "mvex").toInt() + 8, moovEnd).count { it.first == "trex" })
        val text = String(bytes, Charsets.ISO_8859_1)
        val dOps = text.indexOf("dOps") + 4
        assertEquals(0, bytes[dOps].toInt()) // version
        assertEquals(2, bytes[dOps + 1].toInt()) // channels
        assertEquals(312, ByteBuffer.wrap(bytes, dOps + 2, 2).short.toInt()) // pre-skip, now big-endian
        assertEquals(48_000, ByteBuffer.wrap(bytes, dOps + 4, 4).int)
        // The audio fragment starts at 0.7 s on its 48 kHz timeline; its last packet lasts 20 ms.
        val audioTfdt =
            boxes(bytes).filter { it.first == "moof" }.map { (_, at) ->
                val tfhd = text.indexOf("tfhd", at)
                ByteBuffer.wrap(bytes, tfhd + 8, 4).int to ByteBuffer.wrap(bytes, text.indexOf("tfdt", at) + 8, 8).long
            }
        assertTrue(2 to 33_600L in audioTfdt, audioTfdt.toString())
        val mvhd = Mp4Writer.findBox(bytes, "moov", "mvhd").toInt()
        assertEquals(1000L, ByteBuffer.wrap(bytes, mvhd + 12 + 16 + 4, 8).long) // the longer track: video to 1 s
    }

    @Test fun `audio only has one Opus track`() {
        val file = temp.resolve("a.m4a")
        Mp4Writer(file, video = false, audio = true).apply {
            assertThrows(IllegalStateException::class.java) { configureVideo(annexB(sps, pps), 1, 1) }
            configureAudio(opusHead(channels = 1))
            writeAudio(byteArrayOf(0xf4.toByte()), 0)
            finish(0)
        }
        val bytes = Files.readAllBytes(file)
        assertTrue(String(bytes, Charsets.ISO_8859_1).contains("soun"))
        assertTrue(!String(bytes, Charsets.ISO_8859_1).contains("avc1"))
        val mdhd = Mp4Writer.findBox(bytes, "moov", "trak", "mdia", "mdhd").toInt()
        assertEquals(480L, ByteBuffer.wrap(bytes, mdhd + 12 + 16 + 4, 8).long)
    }

    /** Opus packets of an Ogg stream (RFC 3533 lacing): OpusHead, OpusTags, then audio. */
    private fun oggPackets(bytes: ByteArray): List<ByteArray> {
        val packets = ArrayList<ByteArray>()
        var current = java.io.ByteArrayOutputStream()
        var position = 0
        while (position + 27 <= bytes.size) {
            check(String(bytes, position, 4, Charsets.US_ASCII) == "OggS")
            val segments = bytes[position + 26].toInt() and 0xff
            var data = position + 27 + segments
            for (i in 0 until segments) {
                val length = bytes[position + 27 + i].toInt() and 0xff
                current.write(bytes, data, length)
                data += length
                if (length < 255) {
                    packets += current.toByteArray()
                    current = java.io.ByteArrayOutputStream()
                }
            }
            position = data
        }
        return packets
    }

    /** Real H.264 and Opus from ffmpeg, muxed together by the writer and decoded back by ffmpeg. */
    @Test fun `ffmpeg decodes video and Opus audio muxed together`() {
        assumeTrue(runCatching { ProcessBuilder("ffprobe", "-version").start().waitFor() == 0 }.getOrDefault(false))
        val h264 = temp.resolve("in.h264")
        val ogg = temp.resolve("in.opus")
        val encode =
            ProcessBuilder(
                "ffmpeg", "-loglevel", "error",
                "-f", "lavfi", "-i", "testsrc=size=320x240:rate=15", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000",
                "-t", "4", "-map", "0:v", "-c:v", "libx264", "-bf", "0", "-g", "15", "-x264-params", "aud=1", "-f", "h264", h264.toString(),
                "-t", "4", "-map", "1:a", "-ac", "2", "-c:a", "libopus", "-frame_duration", "20", "-f", "ogg", ogg.toString(),
            ).redirectErrorStream(true).start()
        val encodeLog = encode.inputStream.bufferedReader().readText()
        assumeTrue(encode.waitFor(60, TimeUnit.SECONDS) && encode.exitValue() == 0, "ffmpeg cannot encode H.264 and Opus here: $encodeLog")
        val accessUnits = ArrayList<MutableList<ByteArray>>()
        for (unit in Mp4Writer.nalUnits(Files.readAllBytes(h264))) {
            if ((unit[0].toInt() and 0x1f) == 9 || accessUnits.isEmpty()) accessUnits += ArrayList<ByteArray>()
            accessUnits.last() += unit
        }
        val opus = oggPackets(Files.readAllBytes(ogg))
        val file = temp.resolve("av.mp4")
        Mp4Writer(file, video = true, audio = true).apply {
            configureVideo(annexB(*accessUnits.first().filter { (it[0].toInt() and 0x1f) in setOf(7, 8) }.toTypedArray()), 320, 240)
            configureAudio(opus[0])
            // Interleaved as they would arrive: audio starts 0.25 s late (its own server starts later).
            var audioIndex = 2
            accessUnits.forEachIndexed { index, au ->
                val at = index * 1_000_000L / 15
                while (audioIndex < opus.size && 250_000L + (audioIndex - 2) * 20_000L <= at) {
                    writeAudio(opus[audioIndex], 250_000L + (audioIndex - 2) * 20_000L)
                    audioIndex++
                }
                writeVideo(annexB(*au.toTypedArray()), au.any { (it[0].toInt() and 0x1f) == 5 }, at)
            }
            finish(4_000_000)
        }
        val probe =
            ProcessBuilder(
                "ffprobe", "-v", "error", "-count_frames", "-show_entries", "stream=codec_name,nb_read_frames",
                "-of", "default=noprint_wrappers=1", file.toString(),
            ).redirectErrorStream(true).start()
        val streams = probe.inputStream.bufferedReader().readText().lines().filter { it.isNotBlank() }
        probe.waitFor(30, TimeUnit.SECONDS)
        assertTrue("codec_name=h264" in streams && "codec_name=opus" in streams, streams.toString())
        assertTrue("nb_read_frames=60" in streams, streams.toString())
        val audioFrames = streams.filter { it.startsWith("nb_read_frames=") }.map { it.substringAfter('=').toInt() }.first { it != 60 }
        assertTrue(audioFrames in 180..190, streams.toString()) // 3.75 s of 20 ms packets written before the last video frame
        val decode =
            ProcessBuilder("ffmpeg", "-v", "error", "-i", file.toString(), "-f", "null", "-").redirectErrorStream(true).start()
        val errors = decode.inputStream.bufferedReader().readText()
        decode.waitFor(30, TimeUnit.SECONDS)
        assertEquals("", errors.trim())
    }
}
