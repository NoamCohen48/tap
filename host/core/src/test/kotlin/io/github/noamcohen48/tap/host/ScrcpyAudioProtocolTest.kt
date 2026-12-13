package io.github.noamcohen48.tap.host

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.EOFException

class ScrcpyAudioProtocolTest {
    private fun stream(body: DataOutputStream.() -> Unit): ByteArrayInputStream {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).body()
        return ByteArrayInputStream(out.toByteArray())
    }

    private val head = "OpusHead".toByteArray() + byteArrayOf(1, 2, 0x38, 1, 0x80.toByte(), 0xbb.toByte(), 0, 0, 0, 0, 0)

    @Test fun `reads the codec, the OpusHead and packets with their capture time`() {
        val reader =
            ScrcpyAudioProtocol(
                stream {
                    writeInt(0x6f707573)
                    writeLong(1L shl 62)
                    writeInt(head.size)
                    write(head)
                    writeLong(20_000L or (1L shl 61)) // the key flag is not part of the time
                    writeInt(2)
                    write(byteArrayOf(0xfc.toByte(), 7))
                },
            )
        val config = reader.next()
        assertTrue(config.configuration)
        assertArrayEquals(head, config.bytes)
        val packet = reader.next()
        assertFalse(packet.configuration)
        assertEquals(20_000L, packet.ptsUs)
        assertArrayEquals(byteArrayOf(0xfc.toByte(), 7), packet.bytes)
        assertThrows(EOFException::class.java) { reader.next() }
    }

    @Test fun `a device that cannot capture, a failed server and another codec are refused`() {
        for (code in listOf(0, 1, 0x00616163)) {
            assertThrows(VideoException::class.java) { ScrcpyAudioProtocol(stream { writeInt(code) }) }
        }
        val reader =
            ScrcpyAudioProtocol(
                stream {
                    writeInt(0x6f707573)
                    writeLong(1L shl 62)
                    writeInt(4)
                    write(byteArrayOf(1, 2, 3, 4))
                },
            )
        assertThrows(VideoException::class.java) { reader.next() } // a configuration that is not an OpusHead
    }

    @Test fun `audio launches ask for Opus from the source and never for video`() {
        val output = videoServerArguments("7fffffff", "5.1", AudioSettings("output"))
        assertTrue(output.containsAll(listOf("video=false", "audio_source=output", "audio_codec=opus", "control=false", "power_on=false")))
        assertFalse(output.any { it.startsWith("audio_dup") || it.startsWith("max_size") })
        assertTrue(videoServerArguments("7fffffff", "5.1", AudioSettings("playback")).contains("audio_dup=true"))
        assertTrue(output.joinToString(" ").toByteArray().size < 256)
        assertThrows(IllegalArgumentException::class.java) { AudioSettings("voice-call") }
    }
}
