package io.github.noamcohen48.tap.daemon.cli

import io.github.noamcohen48.tap.api.v1.TAP_API_COMPATIBILITY
import io.github.noamcohen48.tap.daemon.core.DaemonClosingException
import io.github.noamcohen48.tap.daemon.core.DaemonConfig
import io.github.noamcohen48.tap.daemon.core.TapDaemon
import io.github.noamcohen48.tap.daemon.grpc.ClientConnectionService
import io.github.noamcohen48.tap.daemon.grpc.TokenAuthInterceptor
import io.github.noamcohen48.tap.host.Adb
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Daemons of several versions in one state directory. The process a daemon runs in is stood in by a child. */
class TakeOverTest {
    private class Running(
        directory: Path,
        version: String,
        shared: Path,
    ) : AutoCloseable {
        val stops = AtomicInteger()
        val daemon =
            TapDaemon(
                DaemonConfig(
                    adb = object : Adb("fake-adb") {},
                    stateDir = Files.createDirectories(directory),
                    sharedDir = shared,
                    driver = null,
                    log = {},
                    startupOptions = mapOf("--adb" to "/old/adb", "--state-dir" to "$shared", "--port" to "4321", "--unknown" to "x"),
                ),
            )
        private val token = DaemonDescriptor.newToken()
        private val server =
            NettyServerBuilder
                .forAddress(InetSocketAddress("127.0.0.1", 0))
                .addService(ClientConnectionService(daemon, stop = { stops.incrementAndGet() }))
                .intercept(TokenAuthInterceptor(token))
                .build()
                .start()
        val descriptor = DaemonDescriptor(server.port, ProcessHandle.current().pid(), token, version, "fake-adb")

        init {
            descriptor.write(directory.resolve(DaemonDescriptor.FILE_NAME))
        }

        override fun close() {
            runBlocking { daemon.close() }
            server.shutdownNow()
            server.awaitTermination(5, TimeUnit.SECONDS)
        }
    }

    private val root = Files.createTempDirectory("tap-versions")

    @Test
    fun `versions compare by number and an unreadable one is never older`() {
        assertTrue(isOlder("0.5.1", than = "0.6.0"))
        assertTrue(isOlder("0.9.0", than = "0.10.0"))
        assertFalse(isOlder("0.6.0", than = "0.6.0"))
        assertFalse(isOlder("1.0.0", than = "0.6.0"))
        assertFalse(isOlder("test", than = "0.6.0"))
    }

    @Test
    fun `a daemon in use is not stopped and its clients are named`() {
        Running(epochDirectory(root), "0.0.1", root).use { old ->
            old.daemon.connectClient("pytest shop", holdIdleMs = 60_000)
            val refused = assertFailsWith<IllegalStateException> { takeOver(old.descriptor) }.message!!
            assertTrue("tap 0.0.1" in refused && "pytest shop" in refused && "tap restart --force" in refused, refused)
            assertEquals(0, old.stops.get())
            old.daemon.connectClient("still welcome", holdIdleMs = 60_000)
        }
    }

    @Test
    fun `a daemon without clients stops and refuses connections from then on`() {
        Running(epochDirectory(root), "0.0.1", root).use { old ->
            val answer = Administration(old.descriptor).use { it.stopIfIdle() }
            assertTrue(answer.stopping)
            assertEquals(1, old.stops.get())
            assertFailsWith<DaemonClosingException> { old.daemon.connectClient("late", holdIdleMs = 60_000) }
        }
    }

    @Test
    fun `status and stop name the daemons of other versions`() {
        Running(root, "0.5.0", root).use { legacy ->
            Running(epochDirectory(root, TAP_API_COMPATIBILITY + 1), "9.0.0", root).use { newer ->
                val lines = mutableListOf<String>()
                assertEquals(1, status(root, lines::add), "none of this version runs")
                val text = lines.single()
                assertTrue("also running: tap 9.0.0 (API epoch ${TAP_API_COMPATIBILITY + 1}) 127.0.0.1:${newer.descriptor.port}" in text, text)
                assertTrue("also running: tap 0.5.0 127.0.0.1:${legacy.descriptor.port}" in text, text)
                assertFalse(legacy.descriptor.token in text)

                lines.clear()
                assertEquals(0, stopCommand(root, all = false, out = lines::add))
                assertEquals(2, lines.count { it.startsWith("still running: ") && "tap stop --all" in it }, lines.toString())
                assertEquals(2, otherDaemons(root).size)
            }
        }
        assertTrue(otherDaemons(root).isEmpty(), "a daemon that does not answer is not running")
    }

    @Test
    fun `saved maps and settings of the previous version are copied once`() {
        fun map(directory: Path) = directory.resolve("app-maps/shop/map.pb")
        val older = epochDirectory(root, TAP_API_COMPATIBILITY - 1)
        for ((directory, content) in listOf(root to "legacy", older to "older", epochDirectory(root, TAP_API_COMPATIBILITY + 1) to "newer")) {
            Files.createDirectories(map(directory).parent)
            Files.writeString(map(directory), content)
        }
        Files.writeString(older.resolve("learning.pb"), "older")
        Files.writeString(older.resolve("logging-policy.properties"), "older")
        val own = Files.createDirectories(epochDirectory(root))
        Files.writeString(own.resolve("logging-policy.properties"), "own")

        checkNotNull(DaemonLock.tryAcquire(older)).use { carryOver(root, own) {} }
        assertFalse(Files.exists(map(own)), "nothing is copied while the older daemon runs")

        carryOver(root, own) {}
        assertEquals("older", Files.readString(map(own)))
        assertEquals("older", Files.readString(own.resolve("learning.pb")))
        assertEquals("own", Files.readString(own.resolve("logging-policy.properties")))
        assertEquals("older", Files.readString(map(older)), "the older daemon keeps its own")

        Files.delete(map(own))
        carryOver(root, own) {}
        assertFalse(Files.exists(map(own)), "a map deleted since does not come back")
    }

    @Test
    fun `daemons of different epochs share the device locks and nothing else`() {
        val own = DaemonConfig(Adb("fake-adb"), epochDirectory(root), sharedDir = root, driver = null)
        val newer = DaemonConfig(Adb("fake-adb"), epochDirectory(root, TAP_API_COMPATIBILITY + 1), sharedDir = root, driver = null)
        assertEquals(root.resolve("sessions"), own.journalRoot, "where Tap up to 0.5.0 has them too")
        assertEquals(own.journalRoot, newer.journalRoot)
        assertFalse(own.stateDir == newer.stateDir)
    }
}
