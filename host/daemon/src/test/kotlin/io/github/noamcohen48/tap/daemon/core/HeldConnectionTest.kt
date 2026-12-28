package io.github.noamcohen48.tap.daemon.core

import io.github.noamcohen48.tap.api.v1.AppTarget
import io.github.noamcohen48.tap.api.v1.DeviceServiceGrpc
import io.github.noamcohen48.tap.api.v1.DriverLogRequest
import io.github.noamcohen48.tap.api.v1.FindLeaksHeader
import io.github.noamcohen48.tap.api.v1.FindLeaksRequest
import io.github.noamcohen48.tap.api.v1.InstallHeader
import io.github.noamcohen48.tap.api.v1.InstallRequest
import io.github.noamcohen48.tap.api.v1.PushFileHeader
import io.github.noamcohen48.tap.api.v1.PushFileRequest
import io.github.noamcohen48.tap.daemon.grpc.AnalysisService
import io.github.noamcohen48.tap.daemon.grpc.AppService
import io.github.noamcohen48.tap.daemon.grpc.DeviceService
import io.github.noamcohen48.tap.daemon.grpc.FileHandlers
import io.github.noamcohen48.tap.daemon.grpc.FileTransfers
import io.github.noamcohen48.tap.daemon.grpc.replies
import io.github.noamcohen48.tap.daemon.grpc.reply
import io.github.noamcohen48.tap.host.Adb
import io.github.noamcohen48.tap.host.AppLifecycle
import io.github.noamcohen48.tap.host.DeviceSessionConfig
import io.github.noamcohen48.tap.host.DriverClient
import io.grpc.StatusRuntimeException
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Held connections (`.docs/agent-surface.md`): no Observe stream, ended by idleness instead. */
class HeldConnectionTest {
    private class Session(
        override val serial: String,
    ) : DaemonDeviceSession {
        val closes = AtomicInteger()
        override val generation = 1L
        override val client: DriverClient get() = error("no client")

        override fun app(packageName: String): AppLifecycle = error("no app")

        override fun checkUsable() = Unit

        override suspend fun close(timeoutMs: Long) {
            closes.incrementAndGet()
        }
    }

    private val opened = mutableListOf<Session>()
    private val opener =
        object : DeviceSessionOpener {
            override suspend fun open(config: DeviceSessionConfig): DaemonDeviceSession = Session(config.serial).also { synchronized(opened) { opened += it } }
        }
    private val options = TapDaemon.AttachDeviceOptions(skipDriverInstall = true, defaultTimeoutMs = 5_000, leaseTimeoutMs = 0)

    private fun daemon(observeGraceMs: Long = OBSERVE_GRACE_MS) =
        TapDaemon(
            DaemonConfig(adb = object : Adb("fake-adb") {}, stateDir = Files.createTempDirectory("tap-held"), driver = null, log = {}),
            opener,
            observeGraceMs = observeGraceMs,
        )

    /** One call the way a gRPC servicer makes it: in its own job, which ends with the call. */
    private suspend fun <T> call(block: suspend () -> T): T = coroutineScope { block() }

    private suspend fun awaitGone(
        daemon: TapDaemon,
        id: String,
    ) = withTimeout(5_000) { while (daemon.clientConnectionExists(id)) delay(10) }

    /**
     * [held]'s idle timer fires, long after the last call that named it. Tests hold for a minute and
     * use this: with a short hold, a slow machine could end the connection before the call began.
     */
    private suspend fun idleTimerFires(
        daemon: TapDaemon,
        held: ConnectedClient,
    ) {
        held.lastUsedNanos = System.nanoTime() - 61_000_000_000L
        daemon.endIdle(held)
    }

    /** Nothing uses [held] any more, so its idle timer ends it. */
    private suspend fun assertEndsWhenIdle(
        daemon: TapDaemon,
        held: ConnectedClient,
    ) {
        idleTimerFires(daemon, held)
        assertFalse(daemon.clientConnectionExists(held.id), "an unused connection ends")
    }

    @Test
    fun `a held connection outlives the observe grace and ends after its idle timeout with its devices`() =
        runBlocking<Unit> {
            val daemon = daemon(observeGraceMs = 50)
            val held = daemon.connectClient("agent", holdIdleMs = 400)
            call { daemon.attachDevice(held.id, "serial-a", options) }
            delay(200)
            assertTrue(daemon.clientConnectionExists(held.id), "the observe grace must not reap a held connection")
            awaitGone(daemon, held.id)
            // The connection leaves the registry first; its devices close right after.
            withTimeout(5_000) { while (opened.single().closes.get() == 0) delay(10) }
            assertEquals(1, opened.single().closes.get())
        }

    @Test
    fun `every call naming a held connection restarts its idle clock`() =
        runBlocking<Unit> {
            val daemon = daemon()
            val held = daemon.connectClient("agent", holdIdleMs = 300)
            val device = call { daemon.attachDevice(held.id, "serial-a", options) }
            repeat(6) {
                delay(150)
                call { daemon.attachedDevice(device.id, held.id) }
            }
            assertTrue(daemon.clientConnectionExists(held.id), "900 ms of calls every 150 ms keep a 300 ms hold alive")
            awaitGone(daemon, held.id)
        }

    @Test
    fun `a held connection is not idle while a call naming it is still running`() =
        runBlocking<Unit> {
            val daemon = daemon()
            val held = daemon.connectClient("agent", holdIdleMs = 60_000)
            val device = call { daemon.attachDevice(held.id, "serial-a", options) }
            val release = CompletableDeferred<Unit>()
            val named = CompletableDeferred<Unit>()
            val running =
                async(Dispatchers.Default) {
                    daemon.attachedDevice(device.id, held.id)
                    named.complete(Unit)
                    release.await()
                }
            named.await()
            idleTimerFires(daemon, held)
            assertTrue(daemon.clientConnectionExists(held.id), "a running call keeps the connection")
            assertEquals(0L, daemon.connections().single().idleMs)
            release.complete(Unit)
            running.await()
            assertEndsWhenIdle(daemon, held)
        }

    @Test
    fun `an upload keeps its held connection however long it takes`() =
        runBlocking<Unit> {
            val daemon = daemon()
            val files = FileHandlers(daemon, FileTransfers(daemon))

            class Seen : RuntimeException()

            /** The upload lasts longer than the hold, then ends early: nothing is sent to a device. */
            fun <R> long(
                held: ConnectedClient,
                header: R,
            ) = flow {
                emit(header)
                idleTimerFires(daemon, held)
                assertTrue(daemon.clientConnectionExists(held.id), "a running upload keeps the connection")
                throw Seen()
            }

            val uploads =
                listOf<suspend (ConnectedClient, String) -> Unit>(
                    { held, device ->
                        val header = PushFileHeader.newBuilder().setClientConnectionId(held.id).setAttachedDeviceId(device).setDevicePath("/sdcard/a").setSizeBytes(4)
                        files.pushFile(long(held, PushFileRequest.newBuilder().setHeader(header).build()))
                    },
                    { held, device ->
                        val target = AppTarget.newBuilder().setClientConnectionId(held.id).setAttachedDeviceId(device).setPackageName("com.test")
                        AppService(daemon).install(long(held, InstallRequest.newBuilder().setHeader(InstallHeader.newBuilder().setApp(target).setSizeBytes(4)).build()))
                    },
                )
            uploads.forEachIndexed { index, upload ->
                val held = daemon.connectClient("agent-$index", holdIdleMs = 60_000)
                val device = call { daemon.attachDevice(held.id, "serial-$index", options) }
                val failed = runCatching { call { upload(held, device.id) } }.exceptionOrNull()
                assertTrue(generateSequence(failed) { it.cause }.any { it is Seen }, failed.toString())
                assertEndsWhenIdle(daemon, held)
            }
        }

    @Test
    fun `an analysis keeps the held connection it names`() =
        runBlocking<Unit> {
            val daemon = daemon()
            val held = daemon.connectClient("agent", holdIdleMs = 60_000)

            class Seen : RuntimeException()
            val header = FindLeaksHeader.newBuilder().setClientConnectionId(held.id).setSizeBytes(4)
            val upload =
                flow {
                    emit(FindLeaksRequest.newBuilder().setHeader(header).build())
                    idleTimerFires(daemon, held)
                    assertTrue(daemon.clientConnectionExists(held.id), "a running analysis keeps the connection")
                    throw Seen()
                }
            assertFailsWith<StatusRuntimeException> { call { AnalysisService(daemon).findLeaks(upload) } }.also { assertTrue(it.cause is Seen, "${it.cause}") }
            assertEndsWhenIdle(daemon, held)
        }

    @Test
    fun `a call keeps its held connection after the part that named it`() =
        runBlocking<Unit> {
            val daemon = daemon()
            val held = daemon.connectClient("agent", holdIdleMs = 60_000)
            val device = call { daemon.attachDevice(held.id, "serial-a", options) }

            suspend fun work() {
                withContext(Dispatchers.IO) { daemon.attachedDevice(device.id, held.id) }
                idleTimerFires(daemon, held)
                assertTrue(daemon.clientConnectionExists(held.id), "the call still runs")
            }
            call { launch { reply { work() } }.join() }
            call { launch { flow { emit(work()) }.replies().collect() }.join() }
            assertEndsWhenIdle(daemon, held)
        }

    @Test
    fun `a recording with a duration keeps its held connection until it ends`() =
        runBlocking<Unit> {
            val daemon = daemon()
            val held = daemon.connectClient("agent", holdIdleMs = 60_000)
            val device = call { daemon.attachDevice(held.id, "serial-a", options) }
            device.recording.limits["listen"] = System.nanoTime() + 60_000_000_000L
            idleTimerFires(daemon, held)
            assertTrue(daemon.clientConnectionExists(held.id), "the recording still runs")
            assertEquals(0L, daemon.connections().single().idleMs)
            device.recording.limits["listen"] = System.nanoTime() - 61_000_000_000L
            assertEndsWhenIdle(daemon, held)
        }

    @Test
    fun `a call that begins as the idle timer fires keeps the connection`() =
        runBlocking<Unit> {
            val daemon = daemon()
            val held = daemon.connectClient("agent", holdIdleMs = 60_000)
            val timer = checkNotNull(held.idleReaper)
            // The timer saw an expired connection; a call renewed it before the timer could remove it.
            daemon.endIdle(held)
            assertTrue(daemon.clientConnectionExists(held.id))

            held.lastUsedNanos = System.nanoTime() - 61_000_000_000L
            held.inFlight++
            daemon.endIdle(held)
            assertTrue(daemon.clientConnectionExists(held.id), "a running call keeps the connection")
            held.inFlight--
            daemon.endIdle(held)
            assertFalse(daemon.clientConnectionExists(held.id))
            withTimeout(5_000) { timer.join() }
        }

    @Test
    fun `a connection whose history is gone still gives its devices back`() =
        runBlocking<Unit> {
            val daemon = daemon()
            val held = daemon.connectClient("agent", holdIdleMs = 60_000)
            call { daemon.attachDevice(held.id, "serial-a", options) }
            // Capture failed early on, and retention has since removed the closed archive.
            daemon.retainedLogs.close(daemon.retainedLogs.archive(held.id, held.id), "capture failed")
            LoggingPolicy.write(daemon.config.stateDir, LoggingPolicy(maxAgeMs = 1, minFreeBytes = 0))
            delay(20)
            daemon.retainedLogs.maintain()
            assertFailsWith<UnknownAttachedDeviceException> { daemon.retainedLogs.archive(held.id, held.id) }

            assertEquals(1, daemon.disconnectClient(held.id, "done"))
            assertEquals(1, opened.single().closes.get())
        }

    @Test
    fun `held names are unique among held connections and free again once it ends`() =
        runBlocking<Unit> {
            val daemon = daemon()
            val first = daemon.connectClient("agent", holdIdleMs = 60_000)
            assertFailsWith<HeldNameTakenException> { daemon.connectClient("agent", holdIdleMs = 60_000) }
            // Observed connections may share any name.
            daemon.connectClient("agent")
            daemon.disconnectClient(first.id, "release")
            daemon.connectClient("agent", holdIdleMs = 60_000)
            Unit
        }

    @Test
    fun `a held connection has no Observe stream`() {
        val daemon = daemon()
        val held = daemon.connectClient("agent", holdIdleMs = 60_000)
        assertFailsWith<HeldConnectionObserveException> { daemon.observeAcquire(held.id, Any()) {} }
    }

    @Test
    fun `connections lists each live connection with its hold and devices`() =
        runBlocking<Unit> {
            val daemon = daemon()
            val held = daemon.connectClient("agent", holdIdleMs = 60_000)
            val device = call { daemon.attachDevice(held.id, "serial-a", options) }
            val observed = daemon.connectClient("test")
            val rows = daemon.connections().associateBy { it.id }
            assertEquals(60_000L, rows.getValue(held.id).holdIdleMs)
            assertEquals(listOf(device), rows.getValue(held.id).attachedDevices)
            assertNull(rows.getValue(observed.id).holdIdleMs)
            assertEquals(emptyList(), rows.getValue(observed.id).attachedDevices)
        }

    @Test
    fun `a gRPC call on a held connection ends with the call, so the connection still expires`() =
        runBlocking<Unit> {
            val daemon = daemon()
            // Allow cold gRPC class loading and CI scheduling inside the idle budget. The
            // repeated calls still span more than that budget, then awaitGone proves expiry.
            val held = daemon.connectClient("agent", holdIdleMs = 2_000)
            val device = call { daemon.attachDevice(held.id, "serial-a", options) }
            val name = InProcessServerBuilder.generateName()
            val server = InProcessServerBuilder.forName(name).addService(DeviceService(daemon)).build().start()
            val channel = InProcessChannelBuilder.forName(name).build()
            try {
                val stub = DeviceServiceGrpc.newBlockingStub(channel)
                val request = DriverLogRequest.newBuilder().setClientConnectionId(held.id).setAttachedDeviceId(device.id).build()
                repeat(4) {
                    delay(750)
                    stub.driverLog(request)
                }
                assertTrue(daemon.clientConnectionExists(held.id))
                awaitGone(daemon, held.id)
            } finally {
                channel.shutdownNow()
                server.shutdownNow()
            }
        }
}
