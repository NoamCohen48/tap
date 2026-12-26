package io.github.noamcohen48.tap.sdk

import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test

class AudioListenerTest : TapClientFixture() {
    @Test
    fun `listenAudio gives the header, then packets with their losses, alongside an injection`() =
        onDevice { device ->
            val (header, packets, dropped) =
                device.listenAudio(AudioSource.MIC, format = AudioFormat.Opus) {
                    assertEquals(100L, device.injectMicrophone(ByteArray(400)))
                    val heard = packets.take(6).toList()
                    Triple(header, heard, dropped)
                }
            assertEquals(AudioSource.MIC, header.source)
            assertEquals(AudioFormat.Opus, header.format)
            assertEquals(48_000 to 2, header.sampleRate to header.channels)
            assertEquals(listOf(1L, 2L, 3L, 4L, 7L, 8L), packets.map { it.seq })
            assertEquals(2L, packets[4].droppedBefore)
            assertEquals(2L, dropped)
            assertEquals(1_001L, packets[0].receivedEpochMs)
            withTimeout(5_000) { fakeDevices.listenEnded.await() } // leaving the block ended the call
            val request = fakeDevices.listens.single()
            assertFalse(request.hasPcm())
            assertEquals(0L, request.maxDurationMs)
        }

    @Test
    fun `hear returns PCM with its level, silence for what was lost, and a WAV`() =
        onDevice { device ->
            val heard = device.hear(duration = 500.milliseconds, format = AudioFormat.Pcm(16_000, 1))
            val request = fakeDevices.listens.single()
            assertEquals(io.github.noamcohen48.tap.api.v1.AudioSource.AUDIO_SOURCE_AUTO, request.source)
            assertEquals(500L, request.maxDurationMs)
            assertEquals(16_000 to 1, request.pcm.sampleRate to request.pcm.channels)
            assertEquals(AudioSource.PLAYBACK, heard.source) // what auto chose
            assertEquals(160.milliseconds, heard.duration) // six packets and two lost ones
            assertEquals(2L, heard.dropped)
            assertEquals(5_001L, heard.startedMonotonicNs)
            assertEquals(-6.0, heard.peakDbfs, 0.1)
            assertTrue(heard.rmsDbfs in -8.0..-6.0, "${heard.rmsDbfs}")
            assertFalse(heard.isSilent())
            assertTrue(heard.isSilent(-3.0))
            val gap = heard.pcm.copyOfRange(4 * 640, 6 * 640)
            assertTrue(gap.all { it == 0.toByte() })
            assertEquals(44 + heard.pcm.size, heard.bytes.size)
            val folder = Files.createTempDirectory("tap-heard")
            val saved = heard.save(folder.resolve("new/heard.wav"))
            assertEquals(heard.duration.inWholeMilliseconds * 48 * 4, MicrophonePcm.fromWav(Files.readAllBytes(saved)).size.toLong())
            assertTrue(HeardAudio(ByteArray(0), 48_000, 2, AudioSource.MIC, "", 0, 0).isSilent())
        }

    @Test
    fun `a listener hears for a while, then saves the rest, and refuses the wrong file type`() =
        onDevice { device ->
            val folder = Files.createTempDirectory("tap-listen")
            val saved =
                device.listenAudio(AudioSource.OUTPUT) {
                    assertFailsWith<IllegalArgumentException> { save(folder.resolve("x.opus")) }
                    assertFailsWith<IllegalArgumentException> { hear((-1).seconds) }
                    assertEquals(6, packets.take(6).toList().size)
                    assertTrue(hear(100.milliseconds).pcm.isEmpty()) // nothing more: ends on time
                    save(folder.resolve("rest.wav"), 100.milliseconds)
                }
            assertEquals(44L, Files.size(saved))
            val whole = folder.resolve("a/whole.wav")
            device.listenAudio(duration = 1.seconds) { save(whole) }
            assertEquals(44L + 8 * 3_840, Files.size(whole))
            assertEquals(8 * 3_840, MicrophonePcm.fromWav(Files.readAllBytes(whole)).size)
            device.listenAudio(format = AudioFormat.Opus) {
                assertFailsWith<IllegalStateException> { hear(1.seconds) }
                save(folder.resolve("heard.opus"), 100.milliseconds)
            }
            assertEquals("OggS", String(Files.readAllBytes(folder.resolve("heard.opus")), 0, 4))
            assertFailsWith<IllegalArgumentException> { AudioFormat.Pcm(44_100) }
        }

    @Test
    fun `detach stops a listener with a TapException`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                val device = tapScope { connection.attachDevice("emulator-5554") }
                tapScope {
                    val listening = async { runCatching { device.listenAudio { packets.collect { } } } }
                    while (fakeDevices.listens.isEmpty()) delay(10)
                    withTimeout(10_000) { device.detach() }
                    val failure = withTimeout(5_000) { listening.await() }.exceptionOrNull()
                    assertTrue(failure is TapException && "detached" in failure.message.orEmpty(), "$failure")
                }
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun `OggOpusWriter writes RFC 7845 pages with valid checksums and fills gaps`() {
        val out = java.io.ByteArrayOutputStream()
        val header = AudioStreamHeader("stream-1", "clock", AudioSource.OUTPUT, "OpusHead".toByteArray() + ByteArray(11), 48_000, 2)
        OggOpusWriter(out, header).use { ogg ->
            for ((seq, pts) in listOf(1L to 0L, 2L to 20_000L, 3L to 100_000L)) {
                ogg.write(AudioStreamPacket(seq, pts, byteArrayOf(0xFC.toByte(), seq.toByte()), 20_000, 0, 0, 0))
            }
            assertEquals(6L, ogg.packets)
        }
        val bytes = out.toByteArray()
        val pages = mutableListOf<Triple<Int, Long, ByteArray>>()
        var offset = 0
        while (offset < bytes.size) {
            val buffer = java.nio.ByteBuffer.wrap(bytes, offset, bytes.size - offset).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            assertEquals("OggS", String(bytes, offset, 4))
            val flags = bytes[offset + 5].toInt()
            val granule = buffer.getLong(offset + 6)
            val count = bytes[offset + 26].toInt() and 0xff
            val size = 27 + count + (0 until count).sumOf { bytes[offset + 27 + it].toInt() and 0xff }
            val page = bytes.copyOfRange(offset, offset + size)
            val crc = java.nio.ByteBuffer.wrap(page, 22, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
            java.nio.ByteBuffer.wrap(page).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(22, 0)
            assertEquals(oggCrc(page), crc)
            pages += Triple(flags, granule, page.copyOfRange(27 + count, size))
            offset += size
        }
        assertEquals(2, pages[0].first)
        assertTrue(String(pages[1].third).startsWith("OpusTags"))
        val audio = pages.drop(2)
        assertEquals(listOf(2, 2, 1, 1, 1, 2), audio.map { it.third.size })
        assertEquals((1..6).map { 960L * it }, audio.map { it.second })
        assertEquals(4, audio.last().first)
        assertFailsWith<IllegalArgumentException> { OggOpusWriter(java.io.ByteArrayOutputStream(), AudioStreamHeader("s", "c", AudioSource.MIC, ByteArray(3), 48_000, 2)) }
    }

    /** CRC-32 of Ogg pages (polynomial 0x04C11DB7, no reflection), written out independently of the SDK. */
    private fun oggCrc(data: ByteArray): Int {
        var crc = 0L
        for (byte in data) {
            crc = crc xor ((byte.toLong() and 0xff) shl 24)
            repeat(8) { crc = if (crc and 0x80000000L != 0L) ((crc shl 1) xor 0x04C11DB7L) and 0xffffffffL else (crc shl 1) and 0xffffffffL }
        }
        return crc.toInt()
    }
}
