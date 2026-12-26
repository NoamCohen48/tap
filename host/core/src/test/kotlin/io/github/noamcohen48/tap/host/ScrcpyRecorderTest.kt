package io.github.noamcohen48.tap.host

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ScrcpyRecorderTest {
    @TempDir lateinit var directory: Path

    private class Child : Process() {
        var alive = true
        override fun getOutputStream() = ByteArrayOutputStream()
        override fun getInputStream() = ByteArrayInputStream(byteArrayOf())
        override fun getErrorStream() = ByteArrayInputStream(byteArrayOf())
        override fun waitFor(): Int { alive = false; return 0 }
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = !alive
        override fun exitValue(): Int = if (alive) throw IllegalThreadStateException() else 0
        override fun destroy() { alive = false }
        override fun isAlive(): Boolean = alive
    }

    @Test fun `audio starts stops and cleans temporary files`() = runBlocking<Unit> {
        val child = Child()
        var args = emptyList<String>()
        val recorder = ScrcpyRecorder("emulator-5554", directory, launch = { cmd, _ ->
            args = cmd
            Files.write(Path.of(cmd.last().removePrefix("--record=")), byteArrayOf(1, 2, 3))
            child
        })
        recorder.start(video = false, audioSource = "playback", maxDurationMs = 10_000)
        assertEquals("emulator-5554", args[2])
        assertTrue("--audio-dup" in args)
        assertFailsWith<RecordingException> { recorder.start(video = false, audioSource = "mic", maxDurationMs = 10_000) }
        assertContentEquals(byteArrayOf(1, 2, 3), recorder.stop().bytes)
        assertFalse(child.isAlive)
        assertEquals(0L, Files.list(directory.resolve("recordings")).use { it.count() })
        recorder.close()
        assertFailsWith<RecordingException> { recorder.start(video = false, audioSource = "output", maxDurationMs = 10_000) }
    }

    @Test fun `one child records video and audio as matroska`() = runBlocking<Unit> {
        val child = Child()
        var args = emptyList<String>()
        val recorder = ScrcpyRecorder("emulator-5554", directory, launch = { cmd, _ ->
            args = cmd
            Files.write(Path.of(cmd.last().removePrefix("--record=")), byteArrayOf(4, 5))
            child
        })
        recorder.start(video = true, audioSource = "playback", maxDurationMs = 10_000)
        assertTrue("--audio-dup" in args)
        assertTrue("--video-bit-rate=2M" in args)
        assertTrue("--max-size=1024" in args && "--max-fps=15" in args)
        assertTrue("--no-video" !in args && "--no-audio" !in args)
        assertTrue(args.last().endsWith(".mkv"))
        assertFailsWith<RecordingException> { recorder.start(video = false, audioSource = "mic", maxDurationMs = 10_000) }
        val media = recorder.stop()
        assertEquals("mkv", media.format)
        assertContentEquals(byteArrayOf(4, 5), media.bytes)
        assertFalse(child.isAlive)
    }

    @Test fun `video streams beyond the old size limit with no default time limit`() = runBlocking<Unit> {
        var args = emptyList<String>()
        val recorder = ScrcpyRecorder("emulator-5554", directory, launch = { cmd, _ ->
            args = cmd
            RandomAccessFile(cmd.last().removePrefix("--record="), "rw").use {
                it.setLength(17L * 1024 * 1024)
            }
            Child()
        })
        recorder.start(video = true, audioSource = null, maxDurationMs = 0, maxSize = 512)
        assertTrue("--no-audio" in args)
        assertTrue(args.none { it.startsWith("--time-limit") })
        assertTrue("--max-size=512" in args && "--video-bit-rate=1000000" in args)
        recorder.finish { file, format ->
            assertEquals("mp4", format)
            assertEquals(17L * 1024 * 1024, Files.size(file))
        }
        assertEquals(0L, Files.list(directory.resolve("recordings")).use { it.count() })
    }

    @Test fun `audio only runs until stopped and streams past the unary limit, which names the streaming download`() = runBlocking<Unit> {
        var args = emptyList<String>()
        val recorder = ScrcpyRecorder("emulator-5554", directory, launch = { cmd, _ ->
            args = cmd
            RandomAccessFile(cmd.last().removePrefix("--record="), "rw").use { it.setLength(17L * 1024 * 1024) }
            Child()
        })
        recorder.start(video = false, audioSource = "mic", maxDurationMs = 0)
        assertTrue(args.none { it.startsWith("--time-limit") }, args.toString())
        recorder.finish { file, format ->
            assertEquals("opus", format)
            assertEquals(17L * 1024 * 1024, Files.size(file))
        }
        recorder.start(video = false, audioSource = "mic", maxDurationMs = 3_600_000)
        assertTrue("--time-limit=3600" in args, args.toString())
        val tooBig = assertFailsWith<RecordingException> { recorder.stop() }
        assertTrue("StopRecordingStream" in tooBig.message.orEmpty(), tooBig.message)
        assertEquals(0L, Files.list(directory.resolve("recordings")).use { it.count() })
    }

    @Test fun `detach closes and discards a running capture`() = runBlocking<Unit> {
        val child = Child()
        val recorder = ScrcpyRecorder("test-serial", directory, launch = { cmd, _ ->
            Files.write(Path.of(cmd.last().removePrefix("--record=")), byteArrayOf(1))
            child
        })
        recorder.start(video = false, audioSource = "output", maxDurationMs = 1_000)
        recorder.close()
        recorder.close()
        assertFalse(child.isAlive)
        assertEquals(0L, Files.list(directory.resolve("recordings")).use { it.count() })
    }

    @Test fun `validation prevents launching an unbounded capture`() = runBlocking<Unit> {
        var launches = 0
        val recorder = ScrcpyRecorder("test-serial", directory, launch = { _, _ -> launches++; Child() })
        assertFailsWith<RecordingException> { recorder.start(video = false, audioSource = "call", maxDurationMs = 10_000) }
        assertFailsWith<RecordingException> { recorder.start(video = false, audioSource = "output", maxDurationMs = -1) }
        assertFailsWith<RecordingException> { recorder.start(video = false, audioSource = null, maxDurationMs = 10_000) }
        assertEquals(0, launches)
    }

    @Test fun `scrcpy runs with Tap's adb so it never restarts a different adb server`() {
        val builder = scrcpyProcess(listOf("scrcpy"), directory.resolve("scrcpy.log"), "/opt/android/adb")
        assertEquals("/opt/android/adb", builder.environment()["ADB"])
    }

    @Test fun `a missing scrcpy fails start with the reason and leaves nothing behind`() = runBlocking<Unit> {
        val recorder = ScrcpyRecorder("test-serial", directory, executable = directory.resolve("no-scrcpy").toString())
        val error = assertFailsWith<RecordingException> { recorder.start(video = true, audioSource = null, maxDurationMs = 5_000) }
        assertTrue("no-scrcpy" in error.message.orEmpty(), error.message)
        assertEquals(0L, Files.list(directory.resolve("recordings")).use { it.count() })
    }
}
