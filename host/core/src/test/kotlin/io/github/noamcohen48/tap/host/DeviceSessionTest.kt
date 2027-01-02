package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.Orientation
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.Frame
import io.github.noamcohen48.tap.protocol.FrameType
import io.github.noamcohen48.tap.protocol.Responses
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Session startup and teardown without a device, on the fakes of [DeviceSessionFixture]. */
class DeviceSessionTest : DeviceSessionFixture() {
    /**
     * An [Adb] that answers every session-open call from canned state but runs `removeForward`
     * through the real process path, so an unreapable child exercises close's quarantine without
     * a device. The driver is absent during recovery, present once forwarded, and gone again
     * after a force-stop, mirroring a real force-stop.
     */
    private class ReapUncertainAdb(
        val hostPort: Int,
        blockingChild: FakeProcess,
    ) : Adb("fake-adb", ProcessStarter { blockingChild }) {
        var driverPresent = false

        override suspend fun bootId(serial: String) = "boot-1"

        override suspend fun deviceIdentity(serial: String): DeviceIdentity? = null

        override suspend fun wakeAndDismissKeyguard(serial: String) = Unit

        override val state =
            object : DeviceStateCommands(this) {
                override suspend fun releaseDriverNotificationListener(serial: String) = Unit
            }

        override val activities =
            object : AdbActivities(this) {
                override suspend fun forceStop(
                    serial: String,
                    packageName: String,
                ) {
                    driverPresent = false
                }
            }

        override suspend fun processIds(
            serial: String,
            packageName: String,
        ) = if (driverPresent && packageName == DRIVER_PACKAGE) listOf(4242) else emptyList()

        override suspend fun processStat(
            serial: String,
            pid: Int,
            timeoutMs: Long,
        ) = ProcessStat.Live("99999")

        override suspend fun forwards(serial: String) = emptyList<Forwarding>()

        override suspend fun forward(
            serial: String,
            devicePort: Int,
        ) = hostPort.also { driverPresent = true }
        // removeForward intentionally runs the real path: it reaps the blocking child above.
    }

    @Test
    fun `cancelled instrumentation attempt cleans up its process and drain`() =
        runBlocking<Unit> {
            val adb =
                FakeAdb(
                    mapOf(
                        "shell am force-stop $DRIVER_PACKAGE" to ok(""),
                        "shell pidof $DRIVER_PACKAGE" to Adb.Result(1, ""),
                    ),
                )
            val processStarted = CompletableDeferred<FakeProcess>()
            // Stdout stays open until the child is destroyed: with an empty one the attempt could
            // see the output end and fail on its own before the cancel below (seen on CI).
            val starter =
                ProcessStarter { _ ->
                    FakeProcess(exitDelayMs = FakeProcess.NEVER, blockingStdout = true, stdoutEndsOnDestroy = true)
                        .also { processStarted.complete(it) }
                }
            val starting =
                async(Dispatchers.IO) {
                    startDriverWithRetry(
                        adb,
                        serial,
                        "session-1",
                        1,
                        "secret",
                        processStarter = starter,
                        onStarting = {},
                    )
                }
            val process = withTimeout(2_000) { processStarted.await() }
            starting.cancel()
            starting.join()
            assertTrue(
                process.destroyed.get() || process.destroyedForcibly.get(),
                "cancelled attempt must destroy its child",
            )
            withTimeout(2_000) { while (process.isAlive) delay(10) }
            assertTrue(process.stdinClosed.get())
            assertTrue(process.stdoutClosed.get())
            assertTrue(process.stderrClosed.get())
            assertTrue(adb.calls.any { "force-stop" in it }, "cancelled attempt must force-stop")
        }

    @Test
    fun `cancellation during instrumentation process start retains cleanup ownership`() =
        runBlocking<Unit> {
            val adb =
                FakeAdb(
                    mapOf(
                        "shell am force-stop $DRIVER_PACKAGE" to ok(""),
                        "shell pidof $DRIVER_PACKAGE" to Adb.Result(1, ""),
                    ),
                )
            val child = FakeProcess(exitDelayMs = FakeProcess.NEVER)
            val published = CountDownLatch(1)
            val releaseReturn = CountDownLatch(1)
            val starter =
                ProcessStarter {
                    published.countDown()
                    check(releaseReturn.await(5, TimeUnit.SECONDS))
                    child
                }
            val starting =
                async(Dispatchers.IO) {
                    startDriverWithRetry(
                        adb,
                        serial,
                        "session-1",
                        1,
                        "secret",
                        processStarter = starter,
                        onStarting = {},
                    )
                }
            assertTrue(published.await(2, TimeUnit.SECONDS))
            val original = CancellationException("original cancellation")
            starting.cancel(original)
            assertFalse(starting.isCompleted, "process return must install cleanup ownership")
            releaseReturn.countDown()
            val thrown = assertFailsWith<CancellationException> { starting.await() }
            assertEquals(original.message, thrown.message)
            assertTrue(child.destroyed.get() || child.destroyedForcibly.get())
            assertFalse(child.isAlive)
            assertTrue(child.stdinClosed.get())
            assertTrue(child.stdoutClosed.get())
            assertTrue(child.stderrClosed.get())
        }

    @Test
    fun `a driver that prints nothing in time is started once more on the same port`() =
        runBlocking<Unit> {
            val adb =
                FakeAdb(
                    mapOf(
                        "shell am force-stop $DRIVER_PACKAGE" to ok(""),
                        "shell pidof $DRIVER_PACKAGE" to Adb.Result(1, ""),
                    ),
                )
            val silent = FakeProcess(exitDelayMs = FakeProcess.NEVER, blockingStdout = true, stdoutEndsOnDestroy = true)
            val ready =
                FakeProcess(
                    stdout = "TAP_READY session=session-1 generation=1 port=$DEVICE_PORT instance=i-1\n",
                    exitDelayMs = FakeProcess.NEVER,
                )
            val children = ArrayDeque(listOf(silent, ready))
            val ports = mutableListOf<Int>()
            val log = mutableListOf<String>()
            val running =
                startDriverWithRetry(
                    adb,
                    serial,
                    "session-1",
                    1,
                    "secret",
                    logSink = { log += it },
                    processStarter = ProcessStarter { children.removeFirst() },
                    readinessTimeoutMs = 200,
                    onStarting = { ports += it },
                )
            try {
                assertEquals(listOf(DEVICE_PORT, DEVICE_PORT), ports)
                assertEquals("i-1", running.driverInstanceId)
                assertFalse(silent.isAlive, "the silent attempt is cleaned up before the next one")
                assertTrue(log.any { "was not ready after" in it && "starting it once more: (no output)" in it }, log.toString())
            } finally {
                ready.forceExit()
                running.drainScope.cancel()
            }
        }

    @Test
    fun `a driver that exits unready twice fails the start saying so and what it printed`() =
        runBlocking<Unit> {
            val adb =
                FakeAdb(
                    mapOf(
                        "shell am force-stop $DRIVER_PACKAGE" to ok(""),
                        "shell pidof $DRIVER_PACKAGE" to Adb.Result(1, ""),
                    ),
                )
            var attempts = 0
            val failure =
                assertFailsWith<DriverStartException> {
                    startDriverWithRetry(
                        adb,
                        serial,
                        "session-1",
                        1,
                        "secret",
                        logSink = {},
                        processStarter = ProcessStarter { FakeProcess(stdout = if (attempts == 1) "" else "INSTRUMENTATION_FAILED: x\n") },
                        onStarting = { attempts++ },
                    )
                }
            assertEquals(2, attempts)
            val message = failure.message.orEmpty()
            assertTrue("exited after" in message && "without becoming ready, twice" in message, message)
            assertTrue(message.endsWith("it printed: INSTRUMENTATION_FAILED: x"), message)
        }

    @Test
    fun `failed attempt aborts retries when child or drain cannot be reaped`() =
        runBlocking<Unit> {
            val adb =
                FakeAdb(
                    mapOf(
                        "shell am force-stop $DRIVER_PACKAGE" to ok(""),
                        "shell pidof $DRIVER_PACKAGE" to Adb.Result(1, ""),
                    ),
                )
            val stubborn =
                FakeProcess(
                    exitDelayMs = FakeProcess.NEVER,
                    survivesDestroy = true,
                    blockingStdout = true,
                    timedWaitAlwaysFalse = true,
                )
            var attempts = 0
            try {
                val failure =
                    assertFailsWith<DeviceQuarantinedException> {
                        startDriverWithRetry(
                            adb,
                            serial,
                            "session-1",
                            1,
                            "secret",
                            overallDeadlineNanos = System.nanoTime() + 100_000_000L,
                            processStarter = ProcessStarter { stubborn },
                            onStarting = { attempts++ },
                        )
                    }
                assertTrue("child survived" in failure.message.orEmpty(), failure.message.orEmpty())
                assertEquals(1, attempts, "an unreaped attempt must prevent the next port retry")
                assertTrue(stubborn.stdinClosed.get())
                assertTrue(stubborn.stdoutClosed.get())
                assertTrue(stubborn.stderrClosed.get())
            } finally {
                stubborn.releaseStdout()
                stubborn.forceExit()
            }
        }

    @Test
    fun `lifecycle diagnostics cover open and cleanup without changing ownership when logging fails`() =
        runBlocking<Unit> {
            val secret = ByteArray(32).also(SecureRandom()::nextBytes)
            val fake = FakeDriverServer("session-timings", 1, secret, acceptAnySession = true)
            try {
                val adb = openAdb(fake.port)
                val processes = mutableListOf<FakeProcess>()
                val logs = mutableListOf<String>()
                val config =
                    sessionConfig(adb, fake, processes).copy(lifecycleLog = {
                        logs += it
                        error("broken log sink")
                    })
                val opening = async(Dispatchers.IO) { DeviceSession.open(config) }
                val health = withTimeout(5_000) { fake.nextFrame() }
                fake.respond(health.requestId, Responses.done(1))
                val session = withTimeout(5_000) { opening.await() }
                session.close()
                val stages = logs.map { it.substringAfter("stage=").substringBefore(' ') }.toSet()
                assertTrue(
                    stages.containsAll(
                        setOf(
                            "attach_lock",
                            "attach_boot",
                            "attach_recovery",
                            "attach_screen",
                            "attach_instrumentation",
                            "attach_forward",
                            "attach_pid",
                            "attach_process_identity",
                            "attach_authentication",
                            "attach_health",
                            "attach_total",
                            "detach_drain",
                            "detach_listener",
                            "detach_client",
                            "detach_restore",
                            "detach_forward",
                            "detach_instrumentation",
                            "detach_rotation",
                        ),
                    ),
                    logs.toString(),
                )
                assertTrue(logs.filter { it.startsWith("lifecycle ") }.all { "outcome=ok" in it }, logs.toString())
                assertTrue(logs.any { "driver startup serial=$serial mode=cold" == it })
                assertFalse(
                    logs.any {
                        java.util.Base64
                            .getUrlEncoder()
                            .withoutPadding()
                            .encodeToString(fake.secret) in it
                    },
                )
                assertEquals(JournalState.CLOSED, journalStore().read()?.state)
                journalStore().acquireLease(0).close()
                assertTrue(adb.calls.any { "forward --remove tcp:${fake.port}" in it })
            } finally {
                fake.close()
            }
        }

    @Test
    fun `open cancelled after forward creation removes the forward and finalizes the journal`() =
        runBlocking<Unit> {
            val secret = ByteArray(32).also(SecureRandom()::nextBytes)
            val fake = FakeDriverServer("session-open", 1, secret, acceptAnySession = true)
            try {
                val adb = openAdb(fake.port)
                val processes = mutableListOf<FakeProcess>()
                val opening = async(Dispatchers.IO) { DeviceSession.open(sessionConfig(adb, fake, processes)) }
                // The forward exists; the open is now suspended in connect or the first command.
                withTimeout(5_000) {
                    while (adb.calls.none { it.contains("forward tcp:0") }) delay(10)
                }
                opening.cancel()
                opening.join()
                assertTrue(opening.isCancelled)
                // Exact forward removal ran despite the cancellation.
                assertTrue(
                    adb.calls.any { it.contains("forward --remove tcp:${fake.port}") },
                    adb.calls.toString(),
                )
                val record =
                    withTimeout(5_000) {
                        var latest = journalStore().read()
                        while (latest == null ||
                            latest.state == JournalState.CREATING ||
                            latest.state == JournalState.ACTIVE
                        ) {
                            delay(10)
                            latest = journalStore().read()
                        }
                        latest
                    }
                assertTrue(
                    record.state == JournalState.CLOSED || record.state == JournalState.QUARANTINED,
                    "journal must be finalized, was ${record.state}",
                )
                // The lease is free again for the next session.
                journalStore().acquireLease(0).close()
            } finally {
                fake.close()
            }
        }

    @Test
    fun `open cancellation after ready cleans up before ownership transfer`() =
        runBlocking<Unit> {
            val secret = ByteArray(32).also(SecureRandom()::nextBytes)
            val fake = FakeDriverServer("session-ready-handoff", 1, secret, acceptAnySession = true)
            try {
                val adb = openAdb(fake.port)
                val processes = mutableListOf<FakeProcess>()
                val config = sessionConfig(adb, fake, processes)
                val reachedTransfer = CompletableDeferred<Unit>()
                val releaseTransfer = CompletableDeferred<Unit>()
                val cleanupFinished = CompletableDeferred<Unit>()
                val hooks = TestSessionHooks()
                hooks.onBeforeOwnershipTransfer = {
                    reachedTransfer.complete(Unit)
                    releaseTransfer.await()
                }
                hooks.onAfterCancellationCleanup = { cleanupFinished.complete(Unit) }
                val opening = async(Dispatchers.IO) { DeviceSession.open(config, hooks) }
                val health = fake.nextFrame(5_000)
                fake.respond(health.requestId, Responses.done(1))
                withTimeout(5_000) { reachedTransfer.await() }
                assertEquals(JournalState.READY, journalStore().read()?.state)

                val original = CancellationException("cancel at ready handoff")
                opening.cancel(original)
                assertFalse(opening.isCompleted, "the ownership transfer gate is still held")
                releaseTransfer.complete(Unit)
                val thrown = assertFailsWith<CancellationException> { opening.await() }
                assertEquals(original.message, thrown.message)

                withTimeout(5_000) { cleanupFinished.await() }
                assertEquals(
                    1,
                    adb.calls.count { it.contains("forward --remove tcp:${fake.port}") },
                    adb.calls.toString(),
                )
                assertEquals(JournalState.CLOSED, journalStore().read()?.state)
                assertEquals(1, processes.size)
                val process = processes.single()
                assertTrue(process.destroyed.get() || process.destroyedForcibly.get())
                assertFalse(process.isAlive)
                assertTrue(process.stdinClosed.get())
                assertTrue(process.stdoutClosed.get())
                assertTrue(process.stderrClosed.get())
                journalStore().acquireLease(0).close()
            } finally {
                fake.close()
            }
        }

    @Test
    fun `open failing after forward creation cleans up and preserves the failure`() =
        runBlocking<Unit> {
            val secret = ByteArray(32).also(SecureRandom()::nextBytes)
            val fake = FakeDriverServer("session-open-fail", 1, secret, acceptAnySession = true)
            try {
                val adb = openAdb(fake.port)
                val processes = mutableListOf<FakeProcess>()
                // The Health command is in flight (WRITTEN) before the driver dies: the drop is
                // sequenced on the received frame, never raced against the connect, so the open
                // fails with transport loss deterministically instead of hanging in a retry. A
                // plain thread drops (not an async child): a failed async child would cancel
                // this scope on top of failing the open, and the test asserts the open's own
                // exception, not scope teardown.
                val droppedFrame = AtomicReference<Frame?>()
                val dropper =
                    thread(isDaemon = true, name = "drop-after-health") {
                        droppedFrame.set(fake.nextFrame(5_000))
                        fake.dropConnection()
                    }
                assertFailsWith<CommandTransportException> {
                    DeviceSession.open(sessionConfig(adb, fake, processes))
                }
                dropper.join(5_000)
                assertFalse(dropper.isAlive, "dropper thread survived")
                assertEquals(FrameType.REQUEST, droppedFrame.get()?.type)
                assertTrue(
                    adb.calls.any { it.contains("forward --remove tcp:${fake.port}") },
                    adb.calls.toString(),
                )
                val record = journalStore().read()
                assertTrue(
                    record != null &&
                        (record.state == JournalState.CLOSED || record.state == JournalState.QUARANTINED),
                    "journal must be finalized, was ${record?.state}",
                )
                journalStore().acquireLease(0).close()
            } finally {
                fake.close()
            }
        }

    @Test
    fun `close is bounded when cleanup hangs and still quarantines`() =
        runBlocking<Unit> {
            val secret = ByteArray(32).also(SecureRandom()::nextBytes)
            val fake = FakeDriverServer("session-close", 1, secret, acceptAnySession = true)
            try {
                val adb = openAdb(fake.port)
                val processes = mutableListOf<FakeProcess>()
                val opening = async(Dispatchers.IO) { DeviceSession.open(sessionConfig(adb, fake, processes)) }
                val health = withTimeout(5_000) { fake.nextFrame() }
                fake.respond(health.requestId, Responses.done(1))
                val session = withTimeout(5_000) { opening.await() }
                assertEquals(JournalState.READY, journalStore().read()?.state)

                adb.hangOn += "forward --remove tcp:${fake.port}"
                val started = System.nanoTime()
                val failure = assertFailsWith<DeviceQuarantinedException> { session.close(timeoutMs = 300) }
                val elapsedMs = (System.nanoTime() - started) / 1_000_000L
                assertTrue(elapsedMs < 10_000, "close took ${elapsedMs}ms")
                assertTrue("quarantined" in failure.message.orEmpty(), failure.message.orEmpty())
                val record = journalStore().read()
                assertEquals(JournalState.QUARANTINED, record?.state)
                assertTrue(
                    record?.quarantineReason?.startsWith("SESSION_CLEANUP_UNCERTAIN") == true,
                    record?.quarantineReason,
                )
                journalStore().acquireLease(0).close()
            } finally {
                fake.close()
            }
        }

    @Test
    fun `close maps an unreapable adb child to quarantine and still releases the lease`() =
        runBlocking<Unit> {
            val secret = ByteArray(32).also(SecureRandom()::nextBytes)
            val fake = FakeDriverServer("session-reap", 1, secret, acceptAnySession = true)
            // removeForward's drain ignores cancellation and stream closure; close must still
            // return boundedly, quarantine the journal, and free the per-serial lease.
            val blockingChild = FakeProcess(stdout = "", exitDelayMs = FakeProcess.NEVER, blockingStdout = true)
            val adb = ReapUncertainAdb(fake.port, blockingChild)
            try {
                val processes = mutableListOf<FakeProcess>()
                val opening = async(Dispatchers.IO) { DeviceSession.open(sessionConfig(adb, fake, processes)) }
                val health = withTimeout(5_000) { fake.nextFrame() }
                fake.respond(health.requestId, Responses.done(1))
                val session = withTimeout(5_000) { opening.await() }
                assertEquals(JournalState.READY, journalStore().read()?.state)

                val started = System.nanoTime()
                val failure = assertFailsWith<AdbReapUncertainException> { session.close(timeoutMs = 2_000) }
                val elapsedMs = (System.nanoTime() - started) / 1_000_000L
                assertTrue(elapsedMs < 15_000, "close took ${elapsedMs}ms")
                assertTrue(
                    "survived bounded reap" in failure.message.orEmpty(),
                    failure.message.orEmpty(),
                )
                val record = journalStore().read()
                assertEquals(JournalState.QUARANTINED, record?.state)
                assertTrue(
                    record?.quarantineReason?.startsWith("SESSION_CLEANUP_UNCERTAIN") == true,
                    record?.quarantineReason,
                )
                journalStore().acquireLease(0).close()
            } finally {
                blockingChild.releaseStdout()
                blockingChild.forceExit()
                fake.close()
            }
        }

    @Test
    fun `open failing with forward reap uncertainty quarantines even when cleanup succeeds`() =
        runBlocking<Unit> {
            val secret = ByteArray(32).also(SecureRandom()::nextBytes)
            val fake = FakeDriverServer("session-forward-uncertain", 1, secret, acceptAnySession = true)
            try {
                val adb = openAdb(fake.port)
                val priorResponder = adb.responder
                adb.responder = { serial, command ->
                    if (command.startsWith("forward tcp:0")) {
                        throw AdbReapUncertainException(
                            "ADB process or output drain survived bounded reap: $command",
                            listOf("adb", "-s", serial) + command.split(" "),
                            serial,
                        )
                    }
                    priorResponder?.invoke(serial, command)
                }
                val processes = mutableListOf<FakeProcess>()
                assertFailsWith<AdbReapUncertainException> {
                    DeviceSession.open(sessionConfig(adb, fake, processes))
                }
                val record = journalStore().read()
                assertEquals(JournalState.QUARANTINED, record?.state)
                assertTrue(
                    record?.quarantineReason?.startsWith("SESSION_START_CLEANUP_UNCERTAIN") == true,
                    record?.quarantineReason,
                )
                journalStore().acquireLease(0).close()
            } finally {
                fake.close()
            }
        }

    @Test
    fun `open failing with later reap uncertainty still removes the known forward and quarantines`() =
        runBlocking<Unit> {
            val secret = ByteArray(32).also(SecureRandom()::nextBytes)
            val fake = FakeDriverServer("session-late-uncertain", 1, secret, acceptAnySession = true)
            try {
                val adb = openAdb(fake.port)
                val priorResponder = adb.responder
                adb.responder = { serial, command ->
                    val forwarded = adb.calls.any { it.contains("forward tcp:0") }
                    if (forwarded && command == "shell pidof $DRIVER_PACKAGE") {
                        throw AdbReapUncertainException(
                            "ADB process or output drain survived bounded reap: $command",
                            listOf("adb", "-s", serial) + command.split(" "),
                            serial,
                        )
                    }
                    priorResponder?.invoke(serial, command)
                }
                val processes = mutableListOf<FakeProcess>()
                assertFailsWith<AdbReapUncertainException> {
                    DeviceSession.open(sessionConfig(adb, fake, processes))
                }
                assertTrue(
                    adb.calls.any { it.contains("forward --remove tcp:${fake.port}") },
                    "known forward must be removed exactly, was ${adb.calls}",
                )
                val record = journalStore().read()
                assertEquals(JournalState.QUARANTINED, record?.state)
                assertTrue(
                    record?.quarantineReason?.startsWith("SESSION_START_CLEANUP_UNCERTAIN") == true,
                    record?.quarantineReason,
                )
                journalStore().acquireLease(0).close()
            } finally {
                fake.close()
            }
        }

    @Test
    fun `active reap uncertainty poisons the session and close quarantines without regressing`() =
        runBlocking<Unit> {
            val secret = ByteArray(32).also(SecureRandom()::nextBytes)
            val fake = FakeDriverServer("session-active-poison", 1, secret, acceptAnySession = true)
            try {
                val adb = openAdb(fake.port)
                val processes = mutableListOf<FakeProcess>()
                val opening = async(Dispatchers.IO) { DeviceSession.open(sessionConfig(adb, fake, processes)) }
                val health = withTimeout(5_000) { fake.nextFrame() }
                fake.respond(health.requestId, Responses.done(1))
                val session = withTimeout(5_000) { opening.await() }
                assertEquals(JournalState.READY, journalStore().read()?.state)

                val priorResponder = adb.responder
                adb.responder = { serial, command ->
                    if (command == "shell pidof com.example") {
                        throw AdbReapUncertainException(
                            "ADB process or output drain survived bounded reap: $command",
                            listOf("adb", "-s", serial) + command.split(" "),
                            serial,
                        )
                    }
                    priorResponder?.invoke(serial, command)
                }
                val app = session.app("com.example")
                assertFailsWith<AdbReapUncertainException> { app.isRunning() }
                assertFailsWith<DeviceQuarantinedException> { app.isRunning() }
                assertFailsWith<DeviceQuarantinedException> { session.app("com.example") }
                assertFailsWith<DeviceQuarantinedException> { session.checkUsable() }

                session.close(timeoutMs = 5_000)
                val record = journalStore().read()
                assertEquals(JournalState.QUARANTINED, record?.state)
                assertTrue(
                    record?.quarantineReason?.startsWith("SESSION_CLEANUP_UNCERTAIN") == true,
                    record?.quarantineReason,
                )
                journalStore().acquireLease(0).close()
                session.close(timeoutMs = 5_000)
                assertEquals(JournalState.QUARANTINED, journalStore().read()?.state)
            } finally {
                fake.close()
            }
        }

    @Test
    fun `failed reusable startup restores its rotation baseline or quarantines it`() =
        runBlocking<Unit> {
            for (failRestore in listOf(false, true)) {
                val secret = ByteArray(32).also(SecureRandom()::nextBytes)
                val fake = FakeDriverServer("failed-open", 1, secret, acceptAnySession = true)
                val adb = openAdb(fake.port)
                val state = FakeDeviceState(mapOf(StateKey.ACCELEROMETER_ROTATION to "0", StateKey.USER_ROTATION to "1"))
                if (failRestore) state.stuck += StateKey.USER_ROTATION
                val priorResponder = adb.responder
                adb.responder = { requestSerial, command ->
                    if (command == "shell am force-stop $DRIVER_PACKAGE" && adb.calls.any { it.contains("forward tcp:0") }) {
                        // UiAutomation can restore physical rotation 0 instead of saved user rotation 1.
                        state.values[StateKey.USER_ROTATION] = "0"
                    }
                    state.answer(command) ?: priorResponder?.invoke(requestSerial, command)
                }
                val root = tempDir.resolve("failed-open-$failRestore")
                val store = SessionJournalStore(root, serial)
                val cache = DriverRuntimeCache(adb, root, 60_000)
                val processes = mutableListOf<FakeProcess>()
                try {
                    val config = sessionConfig(adb, fake, processes).copy(journalRoot = root, runtimeCache = cache)
                    val opening = async(Dispatchers.IO) { runCatching { DeviceSession.open(config) } }
                    val health = withTimeout(5_000) { fake.nextFrame() }
                    fake.respond(health.requestId, Responses.failure(ErrorCode.ERR_INTERNAL, message = "health failed"))
                    val result = withTimeout(15_000) { opening.await() }
                    assertTrue(result.exceptionOrNull() is RemoteCommandException)
                    val record = checkNotNull(store.read())
                    if (failRestore) {
                        assertEquals(JournalState.QUARANTINED, record.state)
                        assertEquals(StateKey.ROTATION.toSet(), record.savedState.map { it.key }.toSet())
                        assertEquals("0", state.values[StateKey.USER_ROTATION])
                    } else {
                        assertEquals(JournalState.CLOSED, record.state)
                        assertTrue(record.savedState.isEmpty())
                        assertEquals("1", state.values[StateKey.USER_ROTATION])
                    }
                    assertFalse(record.runtimeIdle)
                    assertTrue(processes.all { !it.isAlive })
                    store.acquireLease(0).close()
                } finally {
                    cache.close()
                    fake.close()
                }
            }
        }

    @Test
    fun `rotation mutation captures once and close restores the initial lock`() =
        runBlocking<Unit> {
            val secret = ByteArray(32).also(SecureRandom()::nextBytes)
            val fake = FakeDriverServer("session-rotation", 1, secret, acceptAnySession = true)
            try {
                val adb = openAdb(fake.port)
                var accelerometer = 1
                var userRotation = 2
                val priorResponder = adb.responder
                adb.responder = { requestSerial, command ->
                    when {
                        command == "shell settings get system accelerometer_rotation" -> {
                            ok(accelerometer.toString())
                        }

                        command == "shell settings get system user_rotation" -> {
                            ok(userRotation.toString())
                        }

                        // No SystemUI copy of the lock on this device.
                        command == "shell settings get secure device_state_rotation_lock" -> {
                            ok("null")
                        }

                        command == "shell settings delete secure device_state_rotation_lock" -> {
                            ok("Deleted 0 rows")
                        }

                        command.startsWith("shell settings put system accelerometer_rotation ") -> {
                            accelerometer = command.substringAfterLast(' ').toInt()
                            ok("")
                        }

                        command.startsWith("shell settings put system user_rotation ") -> {
                            userRotation = command.substringAfterLast(' ').toInt()
                            ok("")
                        }

                        else -> {
                            priorResponder?.invoke(requestSerial, command)
                        }
                    }
                }
                val processes = mutableListOf<FakeProcess>()
                val opening = async(Dispatchers.IO) { DeviceSession.open(sessionConfig(adb, fake, processes)) }
                val health = withTimeout(5_000) { fake.nextFrame() }
                fake.respond(health.requestId, Responses.done(1))
                val session = withTimeout(5_000) { opening.await() }

                val rotating =
                    async(Dispatchers.IO) {
                        session.client.execute(Commands.setOrientation(Orientation.ORIENTATION_LANDSCAPE))
                    }
                val (frame, request) = withTimeout(5_000) { fake.nextRequest() }
                assertTrue(request.command.hasSetOrientation())
                // Model the device-side mutation after the host captured the initial values.
                accelerometer = 0
                userRotation = 1
                fake.respond(frame.requestId, Responses.done(1))
                rotating.await()

                // Captured once, before the mutation, not again when the device reported it.
                assertEquals(1, adb.calls.count { it.endsWith("settings get system accelerometer_rotation") })
                session.close(timeoutMs = 5_000)
                assertEquals(1, accelerometer)
                assertEquals(2, userRotation)
                assertEquals(JournalState.CLOSED, journalStore().read()?.state)
            } finally {
                fake.close()
            }
        }

    @Test
    fun `rotation is restored after instrumentation can no longer overwrite it`() =
        runBlocking<Unit> {
            val state =
                FakeDeviceState(mapOf(StateKey.ACCELEROMETER_ROTATION to "1", StateKey.USER_ROTATION to "2", StateKey.FONT_SCALE to "1.0"))
            openWithState("session-late-rotation", state) { session, adb ->
                session.conditions.setFontScale(1.5f)
                session.captureBeforeChange(StateKey.ROTATION)
                state.values[StateKey.ACCELEROMETER_ROTATION] = "0"
                state.values[StateKey.USER_ROTATION] = "1"
                val priorResponder = adb.responder
                adb.responder = { requestSerial, command ->
                    // UiAutomation.disconnect restores its own rotation snapshot during shutdown.
                    // Model that write happening after the protocol connection has closed.
                    if (command == "shell am force-stop $DRIVER_PACKAGE") {
                        assertEquals("1.0", state.values[StateKey.FONT_SCALE], "other settings retain their pre-stop restore order")
                        state.values[StateKey.ACCELEROMETER_ROTATION] = "0"
                        state.values[StateKey.USER_ROTATION] = "3"
                    }
                    priorResponder?.invoke(requestSerial, command)
                }

                session.close(timeoutMs = 5_000)

                assertEquals("1", state.values[StateKey.ACCELEROMETER_ROTATION])
                assertEquals("2", state.values[StateKey.USER_ROTATION])
                assertEquals(JournalState.CLOSED, journalStore().read()?.state)
                assertEquals(emptyList(), journalStore().read()?.savedState)
            }
        }

    @Test
    fun `rotation restore also restores SystemUI's copy of the lock so SystemUI cannot undo it`() =
        runBlocking<Unit> {
            val copy = StateKey.DEVICE_STATE_ROTATION_LOCK
            // Device state 0 unlocked (2): auto-rotate on, as the session found it.
            val state = FakeDeviceState(mapOf(StateKey.ACCELEROMETER_ROTATION to "1", StateKey.USER_ROTATION to "2", copy to "0:2"))
            openWithState("session-systemui-rotation-lock", state) { session, adb ->
                session.captureBeforeChange(StateKey.ROTATION)
                // The test locks rotation; SystemUI mirrors the lock into its copy.
                state.values[StateKey.ACCELEROMETER_ROTATION] = "0"
                state.values[StateKey.USER_ROTATION] = "1"
                state.values[copy] = "0:1"
                val priorResponder = adb.responder
                adb.responder = { requestSerial, command ->
                    // SystemUI, late: when its copy disagrees with the live lock, it writes the
                    // copy back (DeviceStateRotationLockSettingController.readPersistedSetting).
                    val copyLocked = state.values[copy] == "0:1"
                    if (command.startsWith("shell settings get") && copyLocked != (state.values[StateKey.ACCELEROMETER_ROTATION] == "0")) {
                        state.values[StateKey.ACCELEROMETER_ROTATION] = if (copyLocked) "0" else "1"
                    }
                    priorResponder?.invoke(requestSerial, command)
                }

                session.close(timeoutMs = 10_000)

                assertEquals("1", state.values[StateKey.ACCELEROMETER_ROTATION])
                assertEquals("2", state.values[StateKey.USER_ROTATION])
                assertEquals("0:2", state.values[copy])
                assertEquals(JournalState.CLOSED, journalStore().read()?.state)
            }
        }

    @Test
    fun `uncertain instrumentation cleanup retains rotation in the quarantine journal`() =
        runBlocking<Unit> {
            val state = FakeDeviceState(mapOf(StateKey.ACCELEROMETER_ROTATION to "1", StateKey.USER_ROTATION to "2"))
            openWithState("session-uncertain-rotation", state) { session, adb ->
                session.captureBeforeChange(StateKey.ROTATION)
                state.values[StateKey.ACCELEROMETER_ROTATION] = "0"
                val priorResponder = adb.responder
                adb.responder = { requestSerial, command ->
                    if (command == "shell am force-stop $DRIVER_PACKAGE") {
                        throw AdbCommandException(requestSerial, command.split(' '), 1, "driver stop failed")
                    }
                    priorResponder?.invoke(requestSerial, command)
                }

                assertFailsWith<AdbCommandException> { session.close(timeoutMs = 5_000) }

                assertEquals("0", state.values[StateKey.ACCELEROMETER_ROTATION])
                val journal = journalStore().read()
                assertEquals(JournalState.QUARANTINED, journal?.state)
                assertFalse(journal!!.restoreRetryable, "a driver that may still run is not a restore to retry")
                assertEquals(
                    listOf(
                        SavedState(StateKey.DEVICE_STATE_ROTATION_LOCK, null),
                        SavedState(StateKey.ACCELEROMETER_ROTATION, "1"),
                        SavedState(StateKey.USER_ROTATION, "2"),
                    ),
                    journal?.savedState,
                )
            }
        }

    @Test
    fun `a quarantined device is refused unless attached to inspect it, and goes back to quarantine`() =
        runBlocking<Unit> {
            val state = FakeDeviceState(mapOf(StateKey.FONT_SCALE to "1.3"))
            journalStore().write(
                SessionJournal(
                    state = JournalState.QUARANTINED,
                    serial = serial,
                    bootId = "boot-1",
                    sessionId = "old",
                    generation = 5,
                    devicePort = DEVICE_PORT,
                    quarantineReason = "SESSION_CLEANUP_UNCERTAIN: driver survived",
                    savedState = listOf(SavedState(StateKey.FONT_SCALE, "1.1")),
                ),
            )
            val secret = ByteArray(32).also(SecureRandom()::nextBytes)
            val fake = FakeDriverServer("session-inspect", 1, secret, acceptAnySession = true)
            try {
                val adb = openAdb(fake.port)
                val priorResponder = adb.responder
                adb.responder = { requestSerial, command ->
                    state.answer(command) ?: (if (command == "forward --list") ok("") else null)
                        ?: priorResponder?.invoke(requestSerial, command)
                }
                assertFailsWith<DeviceQuarantinedException> { DeviceSession.open(sessionConfig(adb, fake, mutableListOf())) }

                val opening =
                    async(Dispatchers.IO) { DeviceSession.open(sessionConfig(adb, fake, mutableListOf()).copy(inspectQuarantined = true)) }
                val health = withTimeout(5_000) { fake.nextFrame() }
                fake.respond(health.requestId, Responses.done(1))
                val session = withTimeout(5_000) { opening.await() }
                assertEquals("SESSION_CLEANUP_UNCERTAIN: driver survived", session.inspectedQuarantine)
                assertEquals(6, session.generation)
                val active = journalStore().read()!!
                assertEquals("SESSION_CLEANUP_UNCERTAIN: driver survived", active.inspectedQuarantine)
                assertEquals(listOf(SavedState(StateKey.FONT_SCALE, "1.1")), active.savedState)
                // The inspection changes the font scale again: detach still puts back the value from before the quarantine.
                session.conditions.setFontScale(1.5f)
                session.close(timeoutMs = 5_000)

                assertEquals("1.1", state.values[StateKey.FONT_SCALE])
                val closed = journalStore().read()!!
                assertEquals(JournalState.QUARANTINED, closed.state)
                assertEquals("SESSION_CLEANUP_UNCERTAIN: driver survived", closed.quarantineReason)
                assertNull(closed.inspectedQuarantine)
                assertTrue(closed.savedState.isEmpty() && !closed.restoreRetryable, closed.toString())
            } finally {
                fake.close()
            }
        }

    @Test
    fun `rotation restoration failure is visible and quarantines`() =
        runBlocking<Unit> {
            val secret = ByteArray(32).also(SecureRandom()::nextBytes)
            val fake = FakeDriverServer("session-rotation-failure", 1, secret, acceptAnySession = true)
            try {
                val adb = openAdb(fake.port)
                val priorResponder = adb.responder
                adb.responder = { requestSerial, command ->
                    when (command) {
                        "shell settings get system accelerometer_rotation" -> {
                            ok("0")
                        }

                        "shell settings get system user_rotation" -> {
                            ok("2")
                        }

                        "shell settings get secure device_state_rotation_lock" -> {
                            ok("null")
                        }

                        "shell settings put system accelerometer_rotation 0" -> {
                            throw AdbCommandException(requestSerial, command.split(' '), 1, "denied")
                        }

                        else -> {
                            priorResponder?.invoke(requestSerial, command)
                        }
                    }
                }
                val opening = async(Dispatchers.IO) { DeviceSession.open(sessionConfig(adb, fake, mutableListOf())) }
                val health = withTimeout(5_000) { fake.nextFrame() }
                fake.respond(health.requestId, Responses.done(1))
                val session = withTimeout(5_000) { opening.await() }

                val rotating =
                    async(Dispatchers.IO) {
                        session.client.execute(Commands.setOrientation(Orientation.ORIENTATION_PORTRAIT))
                    }
                val (frame, request) = withTimeout(5_000) { fake.nextRequest() }
                assertTrue(request.command.hasSetOrientation())
                fake.respond(frame.requestId, Responses.done(1))
                rotating.await()

                assertFailsWith<AdbCommandException> { session.close(timeoutMs = 5_000) }
                val record = journalStore().read()
                assertEquals(JournalState.QUARANTINED, record?.state)
                assertTrue(record?.quarantineReason?.contains("SESSION_CLEANUP_UNCERTAIN") == true)
                assertTrue(record?.restoreRetryable == true, "only the rotation restore failed: the next attach retries it")
                assertEquals(
                    listOf(
                        SavedState(StateKey.DEVICE_STATE_ROTATION_LOCK, null),
                        SavedState(StateKey.ACCELEROMETER_ROTATION, "0"),
                        SavedState(StateKey.USER_ROTATION, "2"),
                    ),
                    record?.savedState,
                )
            } finally {
                fake.close()
            }
        }

    @Test
    fun `captured client after poison emits no frame`() =
        runBlocking<Unit> {
            val secret = ByteArray(32).also(SecureRandom()::nextBytes)
            val fake = FakeDriverServer("session-captured", 1, secret, acceptAnySession = true)
            try {
                val adb = openAdb(fake.port)
                val processes = mutableListOf<FakeProcess>()
                val opening = async(Dispatchers.IO) { DeviceSession.open(sessionConfig(adb, fake, processes)) }
                val health = withTimeout(5_000) { fake.nextFrame() }
                fake.respond(health.requestId, Responses.done(1))
                val session = withTimeout(5_000) { opening.await() }
                val captured = session.client
                // Poison through the session's sticky state, as a reap-uncertain APP call would.
                session.noteReapUncertain(
                    AdbReapUncertainException(
                        "ADB process or output drain survived bounded reap",
                        listOf("adb", "-s", serial, "shell", "pidof", "com.example"),
                        serial,
                    ),
                )
                assertFailsWith<DeviceQuarantinedException> {
                    captured.submit(
                        io.github.noamcohen48.tap.protocol.Requests
                            .health(),
                    )
                }
                // No frame was emitted: the next frame poll times out instead of delivering a REQUEST.
                val noFrame =
                    try {
                        withTimeout(300) { fake.nextFrame() }
                        false
                    } catch (_: Exception) {
                        true
                    }
                assertTrue(noFrame, "poisoned submit emitted a frame")
                assertFailsWith<DeviceQuarantinedException> { session.app("com.example") }
            } finally {
                fake.close()
            }
        }

    @Test
    fun `open failing at bootId quarantines with the unknown-boot sentinel and later open rejects without erasing it`() =
        runBlocking<Unit> {
            var bootIdAttempts = 0
            val adb = FakeAdb(mapOf("shell am force-stop $DRIVER_PACKAGE" to ok("")))
            adb.responder = { failSerial, command ->
                if (command == "shell cat /proc/sys/kernel/random/boot_id") {
                    bootIdAttempts++
                    if (bootIdAttempts == 1) {
                        throw AdbReapUncertainException(
                            "ADB process or output drain survived bounded reap: $command",
                            listOf("adb", "-s", failSerial) + command.split(" "),
                            failSerial,
                        )
                    }
                    ok("boot-1")
                } else {
                    null
                }
            }
            val fake = FakeDriverServer("unused", 1, ByteArray(32), acceptAnySession = true)
            try {
                assertFailsWith<AdbReapUncertainException> {
                    DeviceSession.open(sessionConfig(adb, fake, mutableListOf()))
                }
                val record = journalStore().read()
                assertEquals(JournalState.QUARANTINED, record?.state)
                // Sentinel: the boot identity was never proven and no prior journal existed.
                assertEquals(UNKNOWN_BOOT_ID, record?.bootId)
                assertEquals(0, record?.generation)
                assertTrue(
                    record?.quarantineReason?.startsWith("SESSION_START_CLEANUP_UNCERTAIN") == true,
                    record?.quarantineReason,
                )
                val reason = record?.quarantineReason
                journalStore().acquireLease(0).close()
                // A later open rejects on the quarantine and reconciles nothing away: the
                // sentinel record (state and reason) survives instead of being erased.
                val rejected =
                    assertFailsWith<DeviceQuarantinedException> {
                        DeviceSession.open(sessionConfig(adb, fake, mutableListOf()))
                    }
                assertTrue("quarantined" in rejected.message.orEmpty(), rejected.message.orEmpty())
                val reread = journalStore().read()
                assertEquals(JournalState.QUARANTINED, reread?.state)
                assertEquals(UNKNOWN_BOOT_ID, reread?.bootId)
                assertEquals(reason, reread?.quarantineReason)
                journalStore().acquireLease(0).close()
            } finally {
                fake.close()
            }
        }

    @Test
    fun `open failing in closed-journal recovery quarantines and frees the lease`() =
        runBlocking<Unit> {
            // Seed an actual CLOSED journal: recovery must reconcile it (force-stop, forward
            // cleanup) rather than treat the device as never-opened, and the reap-uncertain
            // force-stop must still quarantine without losing the prior generation/identity.
            val store = journalStore()
            val seeded =
                SessionJournal(
                    state = JournalState.CLOSED,
                    serial = serial,
                    bootId = "boot-1",
                    sessionId = "prior-session",
                    generation = 5,
                    devicePort = DEVICE_PORT,
                    hostPort = 41001,
                )
            store.write(seeded)
            val adb = FakeAdb(mapOf("shell cat /proc/sys/kernel/random/boot_id" to ok("boot-1")))
            adb.responder = { failSerial, command ->
                if (command == "shell am force-stop $DRIVER_PACKAGE") {
                    throw AdbReapUncertainException(
                        "ADB process or output drain survived bounded reap: $command",
                        listOf("adb", "-s", failSerial) + command.split(" "),
                        failSerial,
                    )
                }
                null
            }
            val fake = FakeDriverServer("unused", 1, ByteArray(32), acceptAnySession = true)
            try {
                assertFailsWith<AdbReapUncertainException> {
                    DeviceSession.open(sessionConfig(adb, fake, mutableListOf()))
                }
                val record = store.read()
                assertEquals(JournalState.QUARANTINED, record?.state)
                assertEquals(5, record?.generation)
                assertEquals("prior-session", record?.sessionId)
                assertTrue(
                    record?.quarantineReason?.startsWith("SESSION_START_CLEANUP_UNCERTAIN") == true,
                    record?.quarantineReason,
                )
                journalStore().acquireLease(0).close()
            } finally {
                fake.close()
            }
        }

    @Test
    fun `cold digest check overlaps screen preparation and is joined before releasing the lock`() =
        runBlocking<Unit> {
            val checking = CompletableDeferred<Unit>()
            val screen = CompletableDeferred<Unit>()
            val joined = CompletableDeferred<Unit>()
            val adb = object : Adb() {
                override suspend fun bootId(serial: String) = "boot"
                override val state =
                    object : DeviceStateCommands(this) {
                        override suspend fun releaseDriverNotificationListener(serial: String) = Unit
                    }
                override val activities =
                    object : AdbActivities(this) {
                        override suspend fun forceStop(serial: String, packageName: String) = Unit
                    }
                override suspend fun processIds(serial: String, packageName: String) = emptyList<Int>()

                override suspend fun wakeAndDismissKeyguard(serial: String) {
                    checking.await()
                    screen.complete(Unit)
                    kotlinx.coroutines.awaitCancellation()
                }
            }
            val config = DeviceSessionConfig(
                serial = serial,
                journalRoot = tempDir.resolve("sessions"),
                adb = adb,
                driverApk = tempDir.resolve("unused.apk"),
                installDriver = {
                    checking.complete(Unit)
                    screen.await()
                    assertFailsWith<DeviceBusyException> { journalStore().acquireLease(0) }
                    joined.complete(Unit)
                    throw AdbReapUncertainException("digest still running", listOf("adb", "-s", serial), serial)
                },
            )
            withTimeout(5_000) {
                assertFailsWith<AdbReapUncertainException> { DeviceSession.open(config) }
            }
            assertTrue(joined.isCompleted)
            assertEquals(JournalState.QUARANTINED, journalStore().read()?.state)
            journalStore().acquireLease(0).close()
        }

    @Test
    fun `open failing at wake-dismiss quarantines and frees the lease`() =
        runBlocking<Unit> {
            val adb =
                FakeAdb(
                    mapOf(
                        "shell cat /proc/sys/kernel/random/boot_id" to ok("boot-1"),
                        "shell am force-stop $DRIVER_PACKAGE" to ok(""),
                        "shell pidof $DRIVER_PACKAGE" to Adb.Result(1, ""),
                        "shell input keyevent KEYCODE_WAKEUP" to ok(""),
                    ),
                )
            adb.responder = { serial, command ->
                if (command == "shell wm dismiss-keyguard") {
                    throw AdbReapUncertainException(
                        "ADB process or output drain survived bounded reap: $command",
                        listOf("adb", "-s", serial) + command.split(" "),
                        serial,
                    )
                }
                null
            }
            val fake = FakeDriverServer("unused", 1, ByteArray(32), acceptAnySession = true)
            try {
                assertFailsWith<AdbReapUncertainException> {
                    DeviceSession.open(sessionConfig(adb, fake, mutableListOf()))
                }
                val record = journalStore().read()
                assertEquals(JournalState.QUARANTINED, record?.state)
                assertTrue(
                    record?.quarantineReason?.startsWith("SESSION_START_CLEANUP_UNCERTAIN") == true,
                    record?.quarantineReason,
                )
                journalStore().acquireLease(0).close()
            } finally {
                fake.close()
            }
        }

    @Test
    fun `open failing at install quarantines and frees the lease`() =
        runBlocking<Unit> {
            val adb =
                FakeAdb(
                    mapOf(
                        "shell cat /proc/sys/kernel/random/boot_id" to ok("boot-1"),
                        "shell am force-stop $DRIVER_PACKAGE" to ok(""),
                        "shell pidof $DRIVER_PACKAGE" to Adb.Result(1, ""),
                        "shell input keyevent KEYCODE_WAKEUP" to ok(""),
                        "shell wm dismiss-keyguard" to ok(""),
                    ),
                )
            adb.responder = { serial, command ->
                if (command.startsWith("install ")) {
                    throw AdbReapUncertainException(
                        "ADB process or output drain survived bounded reap: $command",
                        listOf("adb", "-s", serial) + command.split(" "),
                        serial,
                    )
                }
                null
            }
            val fake = FakeDriverServer("unused", 1, ByteArray(32), acceptAnySession = true)
            try {
                val processes = mutableListOf<FakeProcess>()
                val apk =
                    tempDir.resolve("driver.apk").also {
                        java.nio.file.Files
                            .write(it, byteArrayOf(1))
                    }
                val base = sessionConfig(adb, fake, processes)
                val config = base.copy(driverApk = apk)
                assertFailsWith<AdbReapUncertainException> { DeviceSession.open(config) }
                val record = journalStore().read()
                assertEquals(JournalState.QUARANTINED, record?.state)
                assertTrue(
                    record?.quarantineReason?.startsWith("SESSION_START_CLEANUP_UNCERTAIN") == true,
                    record?.quarantineReason,
                )
                journalStore().acquireLease(0).close()
            } finally {
                fake.close()
            }
        }

    @Test
    fun `close awaits an in-flight adb through its poison point and quarantines`() =
        runBlocking<Unit> {
            val secret = ByteArray(32).also(SecureRandom()::nextBytes)
            val fake = FakeDriverServer("session-close-race", 1, secret, acceptAnySession = true)
            try {
                val adb = openAdb(fake.port)
                val processes = mutableListOf<FakeProcess>()
                val hooks = TestSessionHooks()
                val opening = async(Dispatchers.IO) { DeviceSession.open(sessionConfig(adb, fake, processes), hooks) }
                val health = withTimeout(5_000) { fake.nextFrame() }
                fake.respond(health.requestId, Responses.done(1))
                val session = withTimeout(5_000) { opening.await() }
                // Barrier: the APP call is admitted inside guardAdb before close begins; its reap
                // failure is released only after close started waiting for it.
                val admitted = CompletableDeferred<Unit>()
                val releaseFailure = CompletableDeferred<Unit>()
                val priorResponder = adb.responder
                adb.responder = { serial, command ->
                    if (command == "shell pidof com.example") {
                        admitted.complete(Unit)
                        runBlocking { releaseFailure.await() }
                        throw AdbReapUncertainException(
                            "ADB process or output drain survived bounded reap: $command",
                            listOf("adb", "-s", serial) + command.split(" "),
                            serial,
                        )
                    }
                    priorResponder?.invoke(serial, command)
                }
                val app = session.app("com.example")
                val inFlight = async(Dispatchers.IO) { runCatching { app.isRunning() } }
                withTimeout(5_000) { admitted.await() }
                // Explicit barrier: the probe proves close entered its admitted-operation drain
                // before the failure is released, so the late poison deterministically wins.
                val closeWaiting = CompletableDeferred<Unit>()
                hooks.onCloseDrainWaitCall = { closeWaiting.complete(Unit) }
                val closing = async(Dispatchers.IO) { runCatching { session.close(timeoutMs = 10_000) } }
                withTimeout(5_000) { closeWaiting.await() }
                assertFalse(closing.isCompleted, "close must still wait for the admitted operation")
                releaseFailure.complete(Unit)
                withTimeout(10_000) { inFlight.await() }
                withTimeout(10_000) { closing.await() }
                val record = journalStore().read()
                assertEquals(JournalState.QUARANTINED, record?.state, "late poison must win over CLOSED")
                assertTrue(
                    record?.quarantineReason?.startsWith("SESSION_CLEANUP_UNCERTAIN") == true,
                    record?.quarantineReason,
                )
                journalStore().acquireLease(0).close()
            } finally {
                fake.close()
            }
        }

    @Test
    fun `gated guardAdb never poisons and the session still closes clean`() =
        runBlocking<Unit> {
            val secret = ByteArray(32).also(SecureRandom()::nextBytes)
            val fake = FakeDriverServer("session-gate-clean", 1, secret, acceptAnySession = true)
            try {
                val adb = openAdb(fake.port)
                val processes = mutableListOf<FakeProcess>()
                val opening = async(Dispatchers.IO) { DeviceSession.open(sessionConfig(adb, fake, processes)) }
                fake.respond(withTimeout(5_000) { fake.nextFrame() }.requestId, Responses.done(1))
                val session = withTimeout(5_000) { opening.await() }
                // A never-started gate rejection (another serial owns residual capacity) must not
                // poison: the guarded block throws before any process start, with attempted and
                // blocking diagnostics preserved.
                val callsBefore = adb.calls.size
                val gated =
                    assertFailsWith<AdbRunnerGatedException> {
                        session.guardAdb {
                            throw AdbRunnerGatedException(
                                "ADB runner gated by unreaped drain (adb -s other-serial shell pidof x on other-serial); refusing start for $serial",
                                serial,
                                "other-serial",
                                listOf("adb", "-s", "other-serial", "shell", "pidof", "x"),
                            )
                        }
                    }
                assertEquals(serial, gated.attemptSerial)
                assertEquals("other-serial", gated.blockingSerial)
                assertEquals(callsBefore, adb.calls.size, "gated call must start no process")
                // The session is still fully usable and closes CLOSED: temporary, never sticky.
                session.checkUsable()
                session.app("com.example")
                session.close(timeoutMs = 5_000)
                assertEquals(JournalState.CLOSED, journalStore().read()?.state)
                journalStore().acquireLease(0).close()
            } finally {
                fake.close()
            }
        }

    @Test
    fun `an operation that outlasts its share of the close is cancelled and the session closes clean`() =
        runBlocking<Unit> {
            val secret = ByteArray(32).also(SecureRandom()::nextBytes)
            val fake = FakeDriverServer("session-op-cancel", 1, secret, acceptAnySession = true)
            try {
                val adb = openAdb(fake.port)
                val processes = mutableListOf<FakeProcess>()
                val opening = async(Dispatchers.IO) { DeviceSession.open(sessionConfig(adb, fake, processes)) }
                fake.respond(withTimeout(5_000) { fake.nextFrame() }.requestId, Responses.done(1))
                val session = withTimeout(5_000) { opening.await() }
                val admitted = CompletableDeferred<Unit>()
                val polling =
                    async(Dispatchers.IO) {
                        runCatching {
                            session.guardAdb {
                                admitted.complete(Unit)
                                CompletableDeferred<Unit>().await()
                            }
                        }
                    }
                withTimeout(5_000) { admitted.await() }
                session.close(timeoutMs = 2_000)
                assertTrue(withTimeout(5_000) { polling.await() }.exceptionOrNull() is SessionClosingException)
                assertEquals(JournalState.CLOSED, journalStore().read()?.state)
            } finally {
                fake.close()
            }
        }

    @Test
    fun `cancelled guarded operation still releases its lease so close drains clean`() =
        runBlocking<Unit> {
            val secret = ByteArray(32).also(SecureRandom()::nextBytes)
            val fake = FakeDriverServer("session-op-lease", 1, secret, acceptAnySession = true)
            try {
                val adb = openAdb(fake.port)
                val processes = mutableListOf<FakeProcess>()
                val hooks = TestSessionHooks()
                val opening = async(Dispatchers.IO) { DeviceSession.open(sessionConfig(adb, fake, processes), hooks) }
                fake.respond(withTimeout(5_000) { fake.nextFrame() }.requestId, Responses.done(1))
                val session = withTimeout(5_000) { opening.await() }
                // Admit an operation and park it inside the guarded block, then cancel it with its
                // lease release parked (NonCancellable) while close starts draining: the release
                // must still land after the barrier opens, so close drains instead of timing out.
                val opGate = CompletableDeferred<Unit>()
                val opAdmitted = CompletableDeferred<Unit>()
                val releaseParked = CompletableDeferred<Unit>()
                val releaseGate = CompletableDeferred<Unit>()
                hooks.onBeforeOperationRelease = {
                    releaseParked.complete(Unit)
                    releaseGate.await()
                }
                val op =
                    async {
                        session.guardAdb {
                            opAdmitted.complete(Unit)
                            opGate.await()
                        }
                    }
                withTimeout(5_000) { opAdmitted.await() }
                val original = CancellationException("guarded operation cancelled")
                op.cancel(original)
                withTimeout(5_000) { releaseParked.await() }
                val closing = async { session.close(timeoutMs = 10_000) }
                assertFalse(op.isCompleted, "the lease release is parked on the barrier")
                releaseGate.complete(Unit)
                // The original cancellation survives the lease release ...
                val thrown = assertFailsWith<CancellationException> { op.await() }
                assertEquals(original.message, thrown.message)
                // ... and close drains without a false timeout: CLOSED, never quarantine.
                withTimeout(15_000) { closing.await() }
                val record = journalStore().read()
                assertEquals(JournalState.CLOSED, record?.state)
                assertNull(record?.quarantineReason)
                journalStore().acquireLease(0).close()
            } finally {
                fake.close()
            }
        }

    @Test
    @OptIn(ValidationApi::class)
    fun `a poisoned client makes close journal BROKEN, never a clean CLOSED`() =
        runBlocking<Unit> {
            val secret = ByteArray(32).also(SecureRandom()::nextBytes)
            val fake = FakeDriverServer("session-poisoned", 1, secret, acceptAnySession = true)
            try {
                val adb = openAdb(fake.port)
                val session = openSession(adb, fake)
                session.checkUsable()
                session.client.validationTransport().disconnect()

                val unusable = assertFailsWith<SessionUnusableException> { session.checkUsable() }
                assertTrue("Driver connection" in unusable.message.orEmpty(), unusable.message)
                // ADB-only lifecycle work does not need the driver and stays admissible.
                session.app("com.example")

                session.close(timeoutMs = 5_000)
                val record = journalStore().read()
                assertEquals(JournalState.BROKEN, record?.state)
                assertTrue(record?.quarantineReason?.startsWith("DRIVER_CONNECTION_POISONED") == true, record?.quarantineReason)
                journalStore().acquireLease(0).close()
            } finally {
                fake.close()
            }
        }

    @Test
    fun `raw session adb escapes are not public`() {
        // The supported surface is typed operations ([AppLifecycle]), immutable metadata and the
        // client; the raw runner, its config and the guard never come back out of a session.
        val methods = DeviceSession::class.java.declaredMethods.map { it.name }
        assertFalse("getConfig" in methods, "DeviceSession.config must not be public")
        assertFalse("getAdb" in methods, "DeviceSession.adb must not be public")
        assertFalse("guardAdb" in methods, "DeviceSession.guardAdb must not be public")
        assertTrue("getClient" in methods)
        assertTrue("getSerial" in methods)
        assertTrue("checkUsable" in methods)
    }

    @Test
    fun `operation after close starts is rejected before touching adb`() =
        runBlocking<Unit> {
            val secret = ByteArray(32).also(SecureRandom()::nextBytes)
            val fake = FakeDriverServer("session-close-reject", 1, secret, acceptAnySession = true)
            try {
                val adb = openAdb(fake.port)
                val processes = mutableListOf<FakeProcess>()
                val opening = async(Dispatchers.IO) { DeviceSession.open(sessionConfig(adb, fake, processes)) }
                fake.respond(withTimeout(5_000) { fake.nextFrame() }.requestId, Responses.done(1))
                val session = withTimeout(5_000) { opening.await() }
                val app = session.app("com.example")
                // Park close inside exact forward removal, proving close began.
                adb.hangOn += "forward --remove tcp:${fake.port}"
                val closing = async(Dispatchers.IO) { runCatching { session.close(timeoutMs = 10_000) } }
                withTimeout(5_000) {
                    while (adb.calls.none { it.contains("forward --remove") }) delay(10)
                }
                val callsAtReject = adb.calls.size
                // Later operations reject through the session gate before any FakeAdb call.
                assertFailsWith<SessionClosingException> { app.isRunning() }
                assertFailsWith<SessionClosingException> { session.app("com.example") }
                assertEquals(callsAtReject, adb.calls.size, "rejected operation must not touch ADB")
                adb.hangOn -= "forward --remove tcp:${fake.port}"
                withTimeout(15_000) { closing.await() }
                journalStore().acquireLease(0).close()
            } finally {
                fake.close()
            }
        }
}
