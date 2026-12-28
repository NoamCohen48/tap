package io.github.noamcohen48.tap.host

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The commands run in this machine's own `sh` ([LocalShell]), so quoting, streams and signals are real. */
class DeviceShellTest : DeviceSessionFixture() {
    private lateinit var local: LocalShell
    private lateinit var shell: DeviceShell

    @BeforeEach
    fun `a device that is this machine`() {
        assumeTrue(LocalShell.available)
        local = LocalShell(tempDir)
        shell = DeviceShell(LocalShell.host(Adb(local.executable), serial))
    }

    private suspend fun run(script: String) = shell.run(script, 10_000)

    @Test
    fun `a command answers its own exit code whatever it is`() =
        runBlocking<Unit> {
            for (code in listOf(0, 1, 2, 127, 255)) assertEquals(code, run("exit $code").exitCode)
            assertEquals(1, run("false").exitCode)
            assertEquals(137, run("kill -KILL $$").exitCode)
            assertEquals(6, local.started.size - 1)
        }

    @Test
    fun `output and error output arrive apart and byte for byte`() =
        runBlocking<Unit> {
            val result = run("printf '\\000\\377\\r\\n'; printf 'one\\ntwo' >&2")
            assertContentEquals(byteArrayOf(0, -1, 13, 10), result.stdout)
            assertEquals("one\ntwo", result.stderr.decodeToString())
            assertEquals(0, run("true").stderr.size)
        }

    @Test
    fun `a script is the shell's and a list of arguments is left alone`() =
        runBlocking<Unit> {
            assertEquals("b\n", run("x=b; echo \"\$x\" | cat").stdout.decodeToString())
            val odd = listOf("a b", "it's", "\$HOME `id`", "*", "", "line\nbreak", "-n")
            val result = shell.run(listOf("printf", "%s|") + odd, 10_000)
            assertEquals(odd.joinToString("") { "$it|" }, result.stdout.decodeToString())
        }

    @Test
    fun `a command that reads its input finds none`() =
        runBlocking<Unit> {
            assertEquals(0, run("cat").stdout.size)
        }

    @Test
    fun `a bad command or timeout is refused and nothing is sent`() =
        runBlocking<Unit> {
            for (bad in listOf("", "  ", "a\u0000b", "x".repeat(SHELL_COMMAND_LIMIT + 1))) {
                assertFailsWith<IllegalArgumentException> { run(bad) }
            }
            for (bad in listOf(0L, -1L, SHELL_MAX_TIMEOUT_MS + 1)) assertFailsWith<IllegalArgumentException> { shell.run("true", bad) }
            for (bad in listOf(emptyList(), listOf(""))) assertFailsWith<IllegalArgumentException> { shell.run(bad, 1_000) }
            assertEquals(emptyList(), local.lines)
        }

    /** Appends to [ticks] for as long as it lives, from a child of the command. */
    private fun ticking(ticks: Path) = "(while :; do echo x >> '$ticks'; sleep 0.05; done) & wait"

    private suspend fun assertStopped(ticks: Path) {
        delay(300)
        val size = Files.size(ticks)
        delay(400)
        assertEquals(size, Files.size(ticks), "a child of the command still runs")
    }

    @Test
    fun `a timeout kills the command with everything it started, and names neither`() =
        runBlocking<Unit> {
            val ticks = tempDir.resolve("ticks")
            val effect = DeviceEffect()
            val error = assertFailsWith<AdbTimeoutException> { withContext(effect) { shell.run(ticking(ticks), 700) } }
            assertTrue("700 ms" in error.message!! && "Tap killed it" in error.message!!, error.message)
            assertFalse("ticks" in error.message!!)
            assertStopped(ticks)
            assertEquals(1, local.started.size)
        }

    @Test
    fun `too much output kills the command instead of cutting it short`() =
        runBlocking<Unit> {
            assertEquals(1_000, shell.run("head -c 1000 /dev/zero", 10_000, outputLimit = 1_000).stdout.size)
            val error = assertFailsWith<ShellOutputLimitException> { shell.run("yes", 10_000, outputLimit = 10_000) }
            assertTrue("more than 10000 bytes" in error.message!!, error.message)
        }

    @Test
    fun `a cancelled call kills the command`() =
        runBlocking<Unit> {
            val ticks = tempDir.resolve("ticks")
            val call = launch(Dispatchers.IO) { shell.run(ticking(ticks), 60_000) }
            withTimeout(5_000) { while (!Files.exists(ticks)) delay(20) }
            withTimeout(5_000) { call.cancelAndJoin() }
            assertStopped(ticks)
        }

    @Test
    fun `a device lost under the command is unknown and nothing is sent again`() =
        runBlocking<Unit> {
            // The adb client goes away with the shell on the device: no exit code comes back.
            val error = assertFailsWith<ShellIndeterminateException> { run("echo secret; kill -KILL \$PPID; sleep 0.2") }
            assertTrue("sent once and may have run" in error.message!!, error.message)
            assertFalse("secret" in error.message!!)
            assertEquals(1, local.started.size)
        }

    @Test
    fun `what adb says of a device it cannot reach is in the error`() =
        runBlocking<Unit> {
            val adb = tempDir.resolve("gone")
            Files.writeString(adb, "#!/bin/sh\necho \"adb: device '\$2' not found\" >&2\nexit 1\n")
            adb.toFile().setExecutable(true)
            val gone = DeviceShell(LocalShell.host(Adb(adb.toString()), serial))
            val error = assertFailsWith<ShellIndeterminateException> { gone.run("true", 5_000) }
            assertTrue("device '$serial' not found" in error.message!! && "may still be running" in error.message!!, error.message)
        }

    @Test
    fun `closing the session ends a command that runs, and other calls go on beside it`() =
        runBlocking<Unit> {
            val fake = FakeDriverServer("shell-close", 1, ByteArray(32).also(SecureRandom()::nextBytes), acceptAnySession = true)
            fake.use {
                val adb = openAdb(fake.port, local.executable)
                val before = adb.responder
                adb.responder = { requestSerial, command ->
                    if (command.startsWith("shell kill -KILL")) {
                        val args = command.split(' ')
                        val exit = ProcessBuilder(listOf(local.executable, "-s", requestSerial) + args).start().waitFor()
                        Adb.Result(exit, "")
                    } else {
                        before?.invoke(requestSerial, command)
                    }
                }
                val session = openSession(adb, fake)
                val ticks = tempDir.resolve("ticks")
                val call = async(Dispatchers.IO) { runCatching { session.shell.run(ticking(ticks), 60_000) } }
                withTimeout(5_000) { while (!Files.exists(ticks)) delay(20) }
                assertEquals("ok\n", session.shell.run("echo ok", 5_000).stdout.decodeToString())
                runCatching { withTimeout(20_000) { session.close() } }
                val error = withTimeout(5_000) { call.await() }.exceptionOrNull()
                assertTrue(error is SessionClosingException, "$error")
                assertStopped(ticks)
                assertFailsWith<SessionClosingException> { session.shell.run("true", 5_000) }
            }
        }
}
