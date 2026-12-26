package io.github.noamcohen48.tap.host

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class AdbProcessRunnerTest {
    private val serial = "emulator-5554"

    @Test
    fun `two attachment reads can share a serial but a mutation waits for both`() =
        runBlocking<Unit> {
            val first = FakeProcess(exitDelayMs = FakeProcess.NEVER)
            val second = FakeProcess(exitDelayMs = FakeProcess.NEVER)
            val started = CompletableDeferred<Unit>()
            val both = CompletableDeferred<Unit>()
            val mutation = CompletableDeferred<Unit>()
            val adb = Adb("adb", ProcessStarter { command ->
                assertEquals(serial, command[2])
                when (command.last()) {
                    "--list" -> if (started.complete(Unit)) first else second.also { both.complete(Unit) }
                    else -> FakeProcess().also { mutation.complete(Unit) }
                }
            })
            withTimeout(5_000) {
                val a = async { adb.forwards(serial) }
                started.await()
                val b = async { adb.forwards(serial) }
                both.await()
                val writer = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { adb.removeForward(serial, 1234) }
                assertEquals(2, adb.admittedTokenCount())
                first.forceExit()
                a.await()
                assertEquals(1, adb.admittedTokenCount())
                assertFalse(mutation.isCompleted)
                second.forceExit()
                b.await()
                writer.await()
                assertTrue(mutation.isCompleted)
                assertEquals(0, adb.admittedTokenCount())
            }
        }

    @Test
    @OptIn(RawAdb::class)
    fun `local timeout keeps the documented message and reaps the child`() =
        runBlocking<Unit> {
            val starter = SwitchableProcessStarter { error("no process expected yet") }
            val adbHooks = TestAdbHooks()
            val adb = testAdb(starter, adbHooks)
            val child = FakeProcess(stdout = "partial", exitDelayMs = FakeProcess.NEVER)
            starter.delegate = ProcessStarter { child }
            val failure =
                assertFailsWith<AdbTimeoutException> {
                    adb.runResult(serial, "shell", "sleep", "30", timeoutMs = 100)
                }
            assertTrue("timed out" in failure.message.orEmpty(), failure.message.orEmpty())
            assertTrue(
                child.destroyed.get() || child.destroyedForcibly.get(),
                "timed-out child must be destroyed",
            )
            withTimeout(2_000) { while (child.isAlive) delay(10) }
            assertTrue(child.stdinClosed.get(), "timed-out child stdin must close")
            assertTrue(child.stdoutClosed.get(), "timed-out child stdout must close")
            assertTrue(child.stderrClosed.get(), "timed-out child stderr must close")
        }

    @Test
    fun `enclosing timeout stays cancellation and still reaps the child`() =
        runBlocking<Unit> {
            val starter = SwitchableProcessStarter { error("no process expected yet") }
            val adbHooks = TestAdbHooks()
            val adb = testAdb(starter, adbHooks)
            val child = FakeProcess(stdout = "", exitDelayMs = FakeProcess.NEVER)
            starter.delegate = ProcessStarter { child }
            assertFailsWith<CancellationException> {
                withTimeout(200) { adb.devices(timeoutMs = 30_000) }
            }
            assertTrue(
                child.destroyed.get() || child.destroyedForcibly.get(),
                "cancelled child must be destroyed",
            )
            withTimeout(2_000) { while (child.isAlive) delay(10) }
            assertTrue(child.stdinClosed.get(), "cancelled child stdin must close")
            assertTrue(child.stdoutClosed.get(), "cancelled child stdout must close")
            assertTrue(child.stderrClosed.get(), "cancelled child stderr must close")
        }

    @Test
    fun `cancellation during process start cannot discard the created child`() =
        runBlocking<Unit> {
            val starter = SwitchableProcessStarter { error("no process expected yet") }
            val adbHooks = TestAdbHooks()
            val adb = testAdb(starter, adbHooks)
            val child = FakeProcess(exitDelayMs = FakeProcess.NEVER)
            val published = CountDownLatch(1)
            val releaseReturn = CountDownLatch(1)
            starter.delegate =
                ProcessStarter {
                    published.countDown()
                    check(releaseReturn.await(5, TimeUnit.SECONDS))
                    child
                }
            val running = async(Dispatchers.IO) { adb.devices(timeoutMs = 30_000) }
            assertTrue(published.await(2, TimeUnit.SECONDS), "starter did not publish child")
            val original = CancellationException("original cancellation")
            running.cancel(original)
            assertFalse(running.isCompleted, "ownership installation must finish before cancellation")
            releaseReturn.countDown()
            val thrown = assertFailsWith<CancellationException> { running.await() }
            assertEquals(original.message, thrown.message)
            assertTrue(child.destroyed.get() || child.destroyedForcibly.get())
            assertFalse(child.isAlive)
            assertTrue(child.stdinClosed.get())
            assertTrue(child.stdoutClosed.get())
            assertTrue(child.stderrClosed.get())
        }

    @Test
    @OptIn(RawAdb::class)
    fun `successful process returns trimmed output through the real path`() =
        runBlocking<Unit> {
            val starter = SwitchableProcessStarter { error("no process expected yet") }
            val adbHooks = TestAdbHooks()
            val adb = testAdb(starter, adbHooks)
            starter.delegate =
                ProcessStarter { FakeProcess(stdout = "  hello\n", exitCode = 0) }
            assertEquals("hello", adb.run(serial, "shell", "echo", "hello"))
        }

    @Test
    fun `cancelled call with a blocking drain returns within the aggregate reap bound as uncertain`() =
        runBlocking<Unit> {
            val starter = SwitchableProcessStarter { error("no process expected yet") }
            val adbHooks = TestAdbHooks()
            val adb = testAdb(starter, adbHooks)
            // Aggregate-bound coverage: a drain that ignores close plus a child that survives
            // destroy plus a timed wait that actually consumes its supplied timeout exercises the
            // drain join AND the process wait/destroy under the single ADB_REAP_TIMEOUT_MS
            // deadline. Separate per-step budgets would consume the timeout twice (drain budget
            // plus process budget); the upper bound below fails that old behavior while the lower
            // bound proves the reap actually shares one deadline instead of returning instantly.
            val child =
                FakeProcess(
                    stdout = "",
                    exitDelayMs = FakeProcess.NEVER,
                    survivesDestroy = true,
                    blockingStdout = true,
                    timedWaitAlwaysFalse = true,
                    timedWaitConsumesTimeout = true,
                )
            starter.delegate = ProcessStarter { child }
            try {
                val started = System.nanoTime()
                val failure =
                    assertFailsWith<AdbReapUncertainException> {
                        withTimeout(200) { adb.devices(timeoutMs = 30_000) }
                    }
                val elapsedMs = (System.nanoTime() - started) / 1_000_000L
                // Aggregate bound: one ADB_REAP_TIMEOUT_MS deadline shared by drain join plus
                // process wait/destroy, plus the 200ms outer timeout. A two-budget implementation
                // would take ~200 + 2*ADB_REAP_TIMEOUT_MS; CI scheduling slack stays in the margin.
                assertTrue(
                    elapsedMs >= 200 + ADB_REAP_TIMEOUT_MS - 1_000,
                    "cancelled call took only ${elapsedMs}ms; the shared reap deadline must be consumed",
                )
                assertTrue(
                    elapsedMs < 200 + ADB_REAP_TIMEOUT_MS + 1_500,
                    "cancelled call took ${elapsedMs}ms; the aggregate reap deadline is " +
                        "${ADB_REAP_TIMEOUT_MS}ms plus the 200ms outer timeout",
                )
                assertTrue(
                    "survived bounded reap" in failure.message.orEmpty(),
                    failure.message.orEmpty(),
                )
                // The original cancellation rides in the message: cancellation machinery may drop
                // the suppressed chain on delivery, but the report must still name it.
                assertTrue(
                    "Timed out waiting for 200 ms" in failure.message.orEmpty(),
                    failure.message.orEmpty(),
                )
                assertTrue(child.destroyed.get() || child.destroyedForcibly.get())
                assertTrue(child.stdinClosed.get())
                assertTrue(child.stdoutClosed.get())
                assertTrue(child.stderrClosed.get())
            } finally {
                child.releaseStdout()
                child.forceExit()
            }
            // The owned drain executor is shut down: the released child still answers a later call.
            // Poll for recovery: the released drain completes asynchronously, so the first admit
            // after release may still prune-and-reject before the completion lands.
            starter.delegate = ProcessStarter { FakeProcess(stdout = "List of devices attached\n", exitCode = 0) }
            val recovered =
                withTimeout(10_000) {
                    while (true) {
                        val attempt = runCatching { adb.devices(timeoutMs = 5_000) }
                        if (attempt.isSuccess) break
                        check(attempt.exceptionOrNull() is AdbRunnerGatedException)
                        delay(10)
                    }
                }
            assertEquals(emptyList(), adb.devices(timeoutMs = 30_000))
        }

    @Test
    fun `unreaped drain gates further starts until it completes then recovers`() =
        runBlocking<Unit> {
            val starter = SwitchableProcessStarter { error("no process expected yet") }
            val adbHooks = TestAdbHooks()
            val adb = testAdb(starter, adbHooks)
            val starts =
                java.util.concurrent.atomic
                    .AtomicInteger(0)
            val blocked = FakeProcess(stdout = "", exitDelayMs = FakeProcess.NEVER, blockingStdout = true)
            starter.delegate =
                ProcessStarter {
                    if (starts.incrementAndGet() == 1) {
                        blocked
                    } else {
                        FakeProcess(stdout = "List of devices attached\n", exitCode = 0)
                    }
                }

            fun drainThreads(): Int = Thread.getAllStackTraces().keys.count { it.name == "adb-output-drain" && it.isAlive }
            // First call leaves its drain blocked: typed reap uncertainty, gate installed.
            assertFailsWith<AdbReapUncertainException> {
                withTimeout(200) { adb.devices(timeoutMs = 30_000) }
            }
            assertEquals(1, starts.get())
            assertTrue(adb.isReapGated(), "unreaped drain must gate the runner")
            // Repeated calls are rejected before start: no additional processes or drains.
            // Temporary gate, never uncertainty: the gated command never started, so it must not
            // poison — it carries the attempted serial and the blocking residual for diagnostics.
            repeat(3) {
                val gated =
                    assertFailsWith<AdbRunnerGatedException> {
                        adb.devices(timeoutMs = 5_000)
                    }
                assertTrue("gated" in gated.message.orEmpty(), gated.message.orEmpty())
            }
            assertEquals(1, starts.get(), "gated calls must not start new processes")
            // Release the residual: the gate clears, the old executor terminates, reuse succeeds.
            // The released drain completes asynchronously, so the first calls after release may
            // still be gated: poll until one is admitted.
            blocked.releaseStdout()
            blocked.forceExit()
            val reused =
                withTimeout(10_000) {
                    var attempt = runCatching { adb.devices(timeoutMs = 5_000) }
                    while (attempt.isFailure) {
                        check(attempt.exceptionOrNull() is AdbRunnerGatedException)
                        delay(10)
                        attempt = runCatching { adb.devices(timeoutMs = 5_000) }
                    }
                    attempt.getOrThrow()
                }
            assertEquals(emptyList(), reused)
            assertEquals(2, starts.get())
            assertFalse(adb.isReapGated(), "gate must clear once the residual completes")
            withTimeout(5_000) {
                while (drainThreads() > 0) delay(10)
            }
        }

    @Test
    fun `concurrent starters never exceed the fixed residual cap and permits recover without ABA`() =
        runBlocking<Unit> {
            val starter = SwitchableProcessStarter { error("no process expected yet") }
            val adbHooks = TestAdbHooks()
            val adb = testAdb(starter, adbHooks)
            val starts =
                java.util.concurrent.atomic
                    .AtomicInteger(0)
            val enteredStart = java.util.concurrent.CountDownLatch(1)
            val releaseStart = java.util.concurrent.CountDownLatch(1)
            val residuals = java.util.concurrent.CopyOnWriteArrayList<FakeProcess>()
            starter.delegate =
                ProcessStarter {
                    val n = starts.incrementAndGet()
                    if (n == 1) {
                        enteredStart.countDown()
                        check(releaseStart.await(5, TimeUnit.SECONDS))
                    }
                    // Every admitted starter leaves an unreapable residual: a blocked drain plus a
                    // child that survives destroy, so admission — not cleanup — bounds the count.
                    FakeProcess(
                        stdout = "",
                        exitDelayMs = FakeProcess.NEVER,
                        survivesDestroy = true,
                        blockingStdout = true,
                        timedWaitAlwaysFalse = true,
                    ).also(residuals::add)
                }
            try {
                val callerCount = 4
                val outcomes = java.util.concurrent.CopyOnWriteArrayList<Result<List<String>>>()
                val jobs =
                    (1..callerCount).map {
                        async(Dispatchers.IO) {
                            // Short local deadline: the admitted holder times out fast and leaves its
                            // residual; waiters observe the residual and reject instead of timing out.
                            outcomes.add(runCatching { withTimeout(15_000) { adb.devices(timeoutMs = 300) } })
                        }
                    }
                assertTrue(enteredStart.await(5, TimeUnit.SECONDS), "first starter never ran")
                releaseStart.countDown()
                withTimeout(20_000) { jobs.forEach { it.join() } }
                assertEquals(callerCount, outcomes.size)
                // Fixed cap: one lane (serial-less `devices`), so process starts and residual
                // workers never exceed ADB_PERMITS_PER_SERIAL.
                assertTrue(starts.get() <= ADB_PERMITS_PER_SERIAL, "started ${starts.get()} with cap $ADB_PERMITS_PER_SERIAL")
                assertTrue(adb.admittedTokenCount() <= ADB_PERMITS_PER_SERIAL)
                val uncertain = outcomes.count { it.exceptionOrNull() is AdbReapUncertainException }
                val gated = outcomes.count { it.exceptionOrNull() is AdbRunnerGatedException }
                assertEquals(callerCount, uncertain + gated, "every caller is uncertain-started or temporarily gated: $outcomes")
                assertTrue(uncertain >= 1, "at least one starter must hold the residual")
                // Gated diagnostics: attempted serial preserved (devices has none) and the blocker named.
                outcomes.mapNotNull { it.exceptionOrNull() as? AdbRunnerGatedException }.forEach { gate ->
                    assertTrue(gate.blockingCommand.isNotEmpty())
                }
                // Release every residual: each token frees only its own permit (no ABA) and the
                // runner recovers for a proven call.
                residuals.forEach {
                    it.releaseStdout()
                    it.forceExit()
                }
                starter.delegate = ProcessStarter { FakeProcess(stdout = "List of devices attached\n", exitCode = 0) }
                withTimeout(10_000) {
                    while (true) {
                        val attempt = runCatching { adb.devices(timeoutMs = 5_000) }
                        if (attempt.isSuccess) break
                        check(attempt.exceptionOrNull() is AdbRunnerGatedException)
                        delay(10)
                    }
                }
                assertFalse(adb.isReapGated())
            } finally {
                releaseStart.countDown()
                residuals.forEach {
                    runCatching { it.releaseStdout() }
                    runCatching { it.forceExit() }
                }
            }
        }

    @Test
    fun `queued admission is cancellable before process start`() =
        runBlocking<Unit> {
            val starter = SwitchableProcessStarter { error("no process expected yet") }
            val adbHooks = TestAdbHooks()
            val adb = testAdb(starter, adbHooks)
            val starts =
                java.util.concurrent.atomic
                    .AtomicInteger(0)
            val enteredStart = java.util.concurrent.CountDownLatch(1)
            val releaseStart = java.util.concurrent.CountDownLatch(1)
            starter.delegate =
                ProcessStarter {
                    starts.incrementAndGet()
                    enteredStart.countDown()
                    check(releaseStart.await(5, TimeUnit.SECONDS))
                    FakeProcess(stdout = "List of devices attached\n", exitCode = 0)
                }
            val first = async(Dispatchers.IO) { adb.devices(timeoutMs = 30_000) }
            assertTrue(enteredStart.await(5, TimeUnit.SECONDS))
            // Explicit barrier: the probe proves the second coroutine entered the admission wait
            // before it is cancelled, so the test never races the wait loop.
            val enteredAdmissionWait = CompletableDeferred<Unit>()
            adbHooks.onAdmissionWaitCall = { enteredAdmissionWait.complete(Unit) }
            // A second caller queued on admission/Mutex never starts when cancelled first.
            val second = async(Dispatchers.IO) { adb.devices(timeoutMs = 30_000) }
            withTimeout(2_000) { enteredAdmissionWait.await() }
            second.cancel(CancellationException("queued admission cancelled"))
            assertFailsWith<CancellationException> { second.await() }
            releaseStart.countDown()
            assertEquals(emptyList(), withTimeout(5_000) { first.await() })
            assertEquals(1, starts.get(), "cancelled queued caller must never start a process")
        }

    @Test
    @OptIn(RawAdb::class)
    fun `a cancelled emulator mutation cannot dispatch after the serial lane becomes free`() =
        runBlocking<Unit> {
            val hooks = TestAdbHooks()
            val enteredAdmissionWait = CompletableDeferred<Unit>()
            val enteredStart = java.util.concurrent.CountDownLatch(1)
            val releaseStart = java.util.concurrent.CountDownLatch(1)
            val started = mutableListOf<List<String>>()
            hooks.onAdmissionWaitCall = { enteredAdmissionWait.complete(Unit) }
            val adb = testAdb(ProcessStarter { command ->
                synchronized(started) { started += command }
                enteredStart.countDown()
                check(releaseStart.await(5, TimeUnit.SECONDS))
                FakeProcess(stdout = "OK\n", exitCode = 0)
            }, hooks)
            val serial = "emulator-5554"
            val first = async(Dispatchers.IO) { adb.run(serial, "shell", "getprop") }
            try {
                assertTrue(enteredStart.await(5, TimeUnit.SECONDS))
                val sms = async(Dispatchers.IO) { adb.emulator.command(serial, true, "sms", "send", "5550100", "fixture") }
                withTimeout(2_000) { enteredAdmissionWait.await() }
                sms.cancel()
                releaseStart.countDown()
                assertFailsWith<CancellationException> { withTimeout(2_000) { sms.await() } }
                assertEquals("OK", withTimeout(5_000) { first.await() })
                assertEquals(1, synchronized(started) { started.size })
            } finally {
                releaseStart.countDown()
            }
        }

    @Test
    @OptIn(RawAdb::class)
    fun `a residual gates only its own serial and another serial keeps running`() =
        runBlocking<Unit> {
            val serialA = "serial-A"
            val serialB = "serial-B"
            val starter = SwitchableProcessStarter { error("no process expected yet") }
            val adbHooks = TestAdbHooks()
            val adb = testAdb(starter, adbHooks)
            val starts =
                java.util.concurrent.atomic
                    .AtomicInteger(0)
            val residual = FakeProcess(stdout = "", exitDelayMs = FakeProcess.NEVER, blockingStdout = true)
            starter.delegate =
                ProcessStarter { command ->
                    starts.incrementAndGet()
                    if (serialA in command) residual else FakeProcess(stdout = "4242\n", exitCode = 0)
                }
            try {
                // Poison A: this started command leaves an unresolved residual in A's lane.
                assertFailsWith<AdbReapUncertainException> {
                    withTimeout(5_000) { adb.run(serialA, "shell", "pidof", "com.example", timeoutMs = 30_000) }
                }
                assertEquals(1, starts.get())
                // A is gated without a process start: typed temporary rejection, never uncertainty.
                val gated =
                    assertFailsWith<AdbRunnerGatedException> {
                        adb.run(serialA, "shell", "pidof", "com.example", timeoutMs = 5_000)
                    }
                assertEquals(serialA, gated.attemptSerial)
                assertEquals(serialA, gated.blockingSerial)
                assertTrue(gated.blockingCommand.joinToString(" ").contains("pidof"))
                assertEquals(1, starts.get(), "gated serial must not start a process")
                // B's lane is independent: it runs while A's residual is unresolved.
                assertEquals("4242", adb.run(serialB, "shell", "pidof", "com.example", timeoutMs = 5_000))
                assertEquals(2, starts.get())
                // Release A: the residual's own token frees its own permit (no ABA) and A recovers.
                residual.releaseStdout()
                residual.forceExit()
                withTimeout(10_000) {
                    while (true) {
                        val attempt = runCatching { adb.run(serialA, "shell", "pidof", "com.example", timeoutMs = 5_000) }
                        if (attempt.isSuccess) break
                        check(attempt.exceptionOrNull() is AdbRunnerGatedException)
                        delay(10)
                    }
                }
                assertFalse(adb.isReapGated())
            } finally {
                runCatching { residual.releaseStdout() }
                runCatching { residual.forceExit() }
            }
        }

    @Test
    @OptIn(RawAdb::class)
    fun `different serials run concurrently while one serial stays single-flight`() =
        runBlocking<Unit> {
            val starter = SwitchableProcessStarter { error("no process expected yet") }
            val adbHooks = TestAdbHooks()
            val adb = testAdb(starter, adbHooks)
            val running = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()
            val peakPerSerial = java.util.concurrent.ConcurrentHashMap<String, Int>()
            val bothStarted = CountDownLatch(2)
            val release = CountDownLatch(1)
            starter.delegate =
                ProcessStarter { command ->
                    val serial = command[2]
                    val now =
                        running
                            .computeIfAbsent(serial) {
                                java.util.concurrent.atomic
                                    .AtomicInteger()
                            }.incrementAndGet()
                    peakPerSerial.merge(serial, now, ::maxOf)
                    bothStarted.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    running.getValue(serial).decrementAndGet()
                    FakeProcess(stdout = "ok\n", exitCode = 0)
                }
            val calls =
                listOf("serial-A", "serial-B", "serial-A").map { serial ->
                    async(Dispatchers.IO) { adb.run(serial, "shell", "true", timeoutMs = 10_000) }
                }
            // A and B are both inside process start at once: no global serialization.
            assertTrue(bothStarted.await(5, TimeUnit.SECONDS), "two serials must run concurrently")
            release.countDown()
            calls.forEach { assertEquals("ok", withTimeout(10_000) { it.await() }) }
            assertEquals(1, peakPerSerial["serial-A"], "one serial never runs two commands at once")
            assertEquals(0, adb.admittedTokenCount())
        }

    @Test
    @OptIn(RawAdb::class)
    fun `a global cap held only by residuals rejects further serials`() =
        runBlocking<Unit> {
            val starter = SwitchableProcessStarter { error("no process expected yet") }
            val adbHooks = TestAdbHooks()
            val adb = testAdb(starter, adbHooks)
            val residuals = java.util.concurrent.CopyOnWriteArrayList<FakeProcess>()
            starter.delegate =
                ProcessStarter {
                    FakeProcess(stdout = "", exitDelayMs = FakeProcess.NEVER, blockingStdout = true).also(residuals::add)
                }
            try {
                repeat(ADB_GLOBAL_PERMITS) { index ->
                    assertFailsWith<AdbReapUncertainException> {
                        withTimeout(5_000) { adb.run("serial-$index", "shell", "true", timeoutMs = 30_000) }
                    }
                }
                assertEquals(ADB_GLOBAL_PERMITS, adb.admittedTokenCount())
                val gated =
                    assertFailsWith<AdbRunnerGatedException> {
                        adb.run("serial-fresh", "shell", "true", timeoutMs = 5_000)
                    }
                assertEquals("serial-fresh", gated.attemptSerial)
                assertEquals(ADB_GLOBAL_PERMITS, residuals.size, "a gated call must not start a process")
            } finally {
                residuals.forEach {
                    runCatching { it.releaseStdout() }
                    runCatching { it.forceExit() }
                }
            }
        }

    @Test
    fun `cancelled proven reap still releases its exact token`() =
        runBlocking<Unit> {
            val starter = SwitchableProcessStarter { error("no process expected yet") }
            val adbHooks = TestAdbHooks()
            val adb = testAdb(starter, adbHooks)
            // Suspend-friendly barriers: the test thread is the op's event loop, so nothing here
            // may block it (no latch await on this thread); the starter itself runs on Dispatchers.IO.
            val enteredStart = AtomicBoolean(false)
            val releaseStart = CountDownLatch(1)
            starter.delegate =
                ProcessStarter {
                    enteredStart.set(true)
                    check(releaseStart.await(5, TimeUnit.SECONDS))
                    FakeProcess(stdout = "List of devices attached\n", exitCode = 0)
                }
            // Deterministic barrier: the operation admits first and parks in the starter; it is
            // cancelled there, and its proven release then parks in the bookkeeping hook, so the
            // release must survive a suspension under an already-cancelled owner (a cancellable
            // bookkeeping step would leak the token and mask the cancellation). The outcome
            // travels through a separate deferred because awaiting a coroutine cancelled by the
            // test itself always rethrows the cancellation instead of the block's result.
            val holderRelease = CompletableDeferred<Unit>()
            val bookkeepingAttempted = CompletableDeferred<Unit>()
            adbHooks.onBeforeAdmissionBookkeeping = {
                bookkeepingAttempted.complete(Unit)
                holderRelease.await()
            }
            val outcome = CompletableDeferred<Result<List<String>>>()
            val op = async { outcome.complete(runCatching { adb.devices(timeoutMs = 30_000) }) }
            withTimeout(5_000) {
                while (!enteredStart.get()) delay(10)
            }
            val original = CancellationException("proven reap cancelled")
            op.cancel(original)
            releaseStart.countDown()
            withTimeout(5_000) { bookkeepingAttempted.await() }
            assertFalse(op.isCompleted, "proven release must pend on the barrier")
            holderRelease.complete(Unit)
            val result = withTimeout(5_000) { outcome.await() }
            val thrown = assertFailsWith<CancellationException> { result.getOrThrow() }
            assertEquals(original.message, thrown.message, "original cancellation must survive bookkeeping")
            assertEquals(0, adb.admittedTokenCount(), "proven token must return to zero")
            assertFalse(adb.isReapGated())
            // The runner is reusable: a later proven call succeeds with no gate.
            starter.delegate = ProcessStarter { FakeProcess(stdout = "List of devices attached\n", exitCode = 0) }
            assertEquals(emptyList(), adb.devices(timeoutMs = 5_000))
        }

    @Test
    fun `cancelled uncertain reap transfers its exact token to the residual gate`() =
        runBlocking<Unit> {
            val starter = SwitchableProcessStarter { error("no process expected yet") }
            val adbHooks = TestAdbHooks()
            val adb = testAdb(starter, adbHooks)
            val residual =
                FakeProcess(
                    stdout = "",
                    exitDelayMs = FakeProcess.NEVER,
                    survivesDestroy = true,
                    blockingStdout = true,
                    timedWaitAlwaysFalse = true,
                )
            var starts = 0
            starter.delegate =
                ProcessStarter {
                    starts++
                    residual
                }
            val holderRelease = CompletableDeferred<Unit>()
            val bookkeepingAttempted = CompletableDeferred<Unit>()
            adbHooks.onBeforeAdmissionBookkeeping = {
                bookkeepingAttempted.complete(Unit)
                holderRelease.await()
            }
            val outcome = CompletableDeferred<Result<List<String>>>()
            val op = async { outcome.complete(runCatching { adb.devices(timeoutMs = 30_000) }) }
            // The operation admitted; once cancelled, the reap's residual transfer parks in the
            // bookkeeping hook, so it must land under cancellation.
            withTimeout(2_000) {
                while (adb.admittedTokenCount() != 1) delay(10)
            }
            op.cancel(CancellationException("uncertain reap cancelled"))
            withTimeout(10_000) { bookkeepingAttempted.await() }
            assertFalse(op.isCompleted, "uncertain transfer must pend on the barrier")
            holderRelease.complete(Unit)
            val result = withTimeout(10_000) { outcome.await() }
            val failure = assertFailsWith<AdbReapUncertainException> { result.getOrThrow() }
            assertTrue("survived bounded reap" in failure.message.orEmpty(), failure.message.orEmpty())
            // The exact token stays gated until its own process/drain resolves: a second start is
            // rejected and never starts a process.
            assertTrue(adb.isReapGated(), "uncertain token must gate the runner")
            assertEquals(1, adb.admittedTokenCount())
            assertFailsWith<AdbRunnerGatedException> { adb.devices(timeoutMs = 5_000) }
            assertEquals(1, starts, "no second process starts while the residual is unresolved")
            // Resolving the exact process/drain clears the gate and the runner recovers.
            residual.releaseStdout()
            residual.forceExit()
            starter.delegate = ProcessStarter { FakeProcess(stdout = "List of devices attached\n", exitCode = 0) }
            withTimeout(10_000) {
                while (true) {
                    val attempt = runCatching { adb.devices(timeoutMs = 5_000) }
                    if (attempt.isSuccess) break
                    check(attempt.exceptionOrNull() is AdbRunnerGatedException)
                    delay(10)
                }
            }
            assertFalse(adb.isReapGated())
        }
}
