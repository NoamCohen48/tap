package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.Direction
import io.github.noamcohen48.tap.api.v1.Done
import io.github.noamcohen48.tap.api.v1.ElementSnapshot
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.NarrowingPart
import io.github.noamcohen48.tap.api.v1.SelectorNarrowing
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test

class WaitsTest : TapClientFixture() {
    @Test
    fun `awaitVisible maps only WAIT_TIMEOUT to WaitTimeoutException`() {
        waitMapping(ErrorCode.ERR_WAIT_TIMEOUT) { it.app("com.test").awaitVisible() }.let { assertIs<WaitTimeoutException>(it) }
        waitMapping(ErrorCode.ERR_DRIVER_UNHEALTHY) { it.app("com.test").awaitVisible() }.let {
            assertIs<CommandException>(it)
            assertEquals(ErrorCode.ERR_DRIVER_UNHEALTHY.toModel(), it.code)
        }
    }

    @Test
    fun `awaitScreenStable maps only WAIT_TIMEOUT to WaitTimeoutException`() {
        waitMapping(ErrorCode.ERR_WAIT_TIMEOUT) { it.app("com.test").awaitScreenStable() }.let { assertIs<WaitTimeoutException>(it) }
        waitMapping(ErrorCode.ERR_TRANSPORT_LOST) { it.app("com.test").awaitScreenStable() }.let {
            assertIs<CommandException>(it)
            assertEquals(ErrorCode.ERR_TRANSPORT_LOST.toModel(), it.code)
        }
    }

    @Test
    fun `scrollUntil propagates a failing step unchanged`() {
        val scroll: suspend (Device) -> Unit = { it.screen.element(res("list")).scrollUntil(text("row 40")) }
        waitMapping(ErrorCode.ERR_NOT_FOUND, scroll).let {
            assertIs<CommandException>(it)
            assertEquals(ErrorCode.ERR_NOT_FOUND.toModel(), it.code)
        }
    }

    @Test
    fun `element waits map only WAIT_TIMEOUT to WaitTimeoutException`() {
        waitMapping(ErrorCode.ERR_WAIT_TIMEOUT) { it.screen.await(text("x")).visible() }.let { assertIs<WaitTimeoutException>(it) }
        waitMapping(ErrorCode.ERR_DRIVER_UNHEALTHY) { it.screen.await(text("x")).gone() }.let { assertIs<CommandException>(it) }
    }

    @Test
    fun `device wait timeouts carry the reason and match count, and one asks for exactly one`() {
        val ambiguous =
            io.github.noamcohen48.tap.api.v1.Error
                .newBuilder()
                .setCode(ErrorCode.ERR_WAIT_TIMEOUT)
                .setDetail("AMBIGUOUS")
                .setMatchCount(3)
        fakeDevices.executeRequests.clear()
        val failure =
            waitMappingWith({ CommandResult.newBuilder().setError(ambiguous).build() }) { it.screen.await(text("Row")).one() }
        assertIs<WaitTimeoutException>(failure)
        assertEquals(WaitReason.AMBIGUOUS, failure.reason)
        assertEquals(3, failure.matchCount)
        assertTrue(failure.message!!.contains("AMBIGUOUS (3 matches)"), failure.message)
        assertTrue(fakeDevices.executeRequests.any { it.command.waitVisible.exactlyOne })

        for (picked in listOf(text("Row").first(), text("Row").at(2))) {
            fakeDevices.executeRequests.clear()
            val refused = waitMappingWith({ CommandResult.newBuilder().setError(ambiguous).build() }) { it.screen.await(picked).one() }
            assertIs<IllegalArgumentException>(refused)
            assertTrue(fakeDevices.executeRequests.none { it.command.hasWaitVisible() })
        }

        val unknown = ambiguous.clone().setDetail("SOMETHING_NEW").clearMatchCount()
        val later = waitMappingWith({ CommandResult.newBuilder().setError(unknown).build() }) { it.screen.await(text("Row")).gone() }
        assertIs<WaitTimeoutException>(later)
        assertEquals(null, later.reason)
        assertEquals(null, later.matchCount)
    }

    @Test
    fun `scrollUntil scrolls until the target exists inside the container`() {
        runBlocking {
            var scrolls = 0
            fakeDevices.executeResponder = { request ->
                when {
                    request.command.hasScroll() -> {
                        CommandResult
                            .newBuilder()
                            .setDone(Done.getDefaultInstance())
                            .build()
                            .also { scrolls++ }
                    }

                    request.command.hasExists() -> {
                        CommandResult.newBuilder().setBool(scrolls == 3).build()
                    }

                    else -> {
                        null
                    }
                }
            }
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        val list = device.screen.element(res("list"))
                        val inList = res("list").descendant(text("row 40"))
                        assertEquals(inList, list.scrollUntil(text("row 40")).selector)
                        val ops = fakeDevices.executeRequests.map { it.command }.filter { it.hasExists() || it.hasScroll() }
                        assertEquals(
                            List(3) { listOf("exists", "scroll") }.flatten() + "exists",
                            ops.map { if (it.hasExists()) "exists" else "scroll" },
                        )
                        assertTrue(ops.filter { it.hasExists() }.all { it.exists.selector == inList.proto })
                        assertTrue(
                            ops.filter { it.hasScroll() }.all {
                                it.scroll.selector == res("list").proto &&
                                    it.scroll.direction == Direction.DIR_DOWN
                            },
                        )
                        // A picked container cannot be carried into a relation, and nothing is sent for it.
                        fakeDevices.executeRequests.clear()
                        assertFailsWith<IllegalArgumentException> { list.first().scrollUntil(text("row 40")) }
                        assertEquals(emptyList(), fakeDevices.executeRequests.toList())
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }
    }

    @Test
    fun `a state wait is one device command on the picked selector`() {
        runBlocking {
            val sent = mutableListOf<Command>()
            fakeDevices.executeResponder = { request -> null.also { if (request.command.hasWaitState()) sent += request.command } }
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        val picked = text("Row").at(2)
                        val wait = device.screen.await(picked)
                        assertEquals(picked, wait.enabled().selector)
                        wait.unchecked()
                        wait.textContains("Pa")
                        wait.until(enabled() and text("Pay", MatchMode.STARTS_WITH))
                        assertEquals(List(4) { picked.proto }, sent.map { it.waitState.selector })
                        assertEquals(enabled().proto.node, sent[0].waitState.condition)
                        assertEquals(checked(false).proto.node, sent[1].waitState.condition)
                        assertEquals(text("Pa", MatchMode.CONTAINS).proto.node, sent[2].waitState.condition)
                        assertEquals((enabled() and text("Pay", MatchMode.STARTS_WITH)).proto.node, sent[3].waitState.condition)
                        assertFailsWith<IllegalArgumentException> { wait.until(enabled().first()) }
                        assertEquals(4, sent.size)
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }
    }

    @Test
    fun `reachable is a device check and wait on the picked selector`() {
        runBlocking {
            val sent = mutableListOf<Command>()
            fakeDevices.executeResponder = { request ->
                val command = request.command
                if (command.hasReachable() || command.hasWaitReachable() || command.hasWaitStable()) sent += command
                if (command.hasReachable()) CommandResult.newBuilder().setBool(false).build() else null
            }
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        val title = text("Cart").first()
                        assertFalse(device.screen.element(title).isReachable())
                        assertEquals(title, device.screen.await(title).reachable().selector)
                        device.screen.await(title).stableFor(300.milliseconds).reachable()
                        assertEquals(title.proto, sent[0].reachable.selector)
                        assertEquals(title.proto, sent[1].waitReachable.selector)
                        assertEquals(title.proto, sent[2].waitStable.reachable.selector)
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }
    }

    @Test
    fun `a reachable wait says what covers the node`() {
        val covered =
            io.github.noamcohen48.tap.api.v1.Error
                .newBuilder()
                .setCode(ErrorCode.ERR_WAIT_TIMEOUT)
                .setDetail("OBSCURED")
                .setMessage("The touch point is covered by a window of com.shop")
        val title = text("Cart").first()
        val failure =
            waitMappingWith({ CommandResult.newBuilder().setError(covered).build() }) { it.screen.await(title).reachable() }
        assertIs<WaitTimeoutException>(failure)
        assertEquals(WaitReason.OBSCURED, failure.reason)
        assertEquals(covered.message, failure.lastObservation)
    }

    @Test
    fun `a state wait timeout carries the last state, and AMBIGUOUS is a command failure`() {
        val notReached =
            io.github.noamcohen48.tap.api.v1.Error
                .newBuilder()
                .setCode(ErrorCode.ERR_WAIT_TIMEOUT)
                .setDetail("STATE_NOT_REACHED")
                .setLastState(ElementSnapshot.newBuilder().setText("Placing order").setEnabled(false))
        val failure = waitMappingWith({ CommandResult.newBuilder().setError(notReached).build() }) { it.screen.await(res("pay")).enabled() }
        assertIs<WaitTimeoutException>(failure)
        assertEquals(WaitReason.STATE_NOT_REACHED, failure.reason)
        assertEquals("Placing order", failure.lastState?.text)
        assertTrue(failure.message!!.contains("text=Placing order enabled=false"), failure.message)

        val parts = notReached.clone().addConditionHolds(true).addConditionHolds(false)
        val partly =
            waitMappingWith({ CommandResult.newBuilder().setError(parts).build() }) {
                it.screen.await(res("pay")).until(enabled(false) and text("Pay"))
            }
        assertIs<WaitTimeoutException>(partly)
        assertEquals(listOf("enabled(false)" to true, "text(\"Pay\")" to false), partly.conditionParts.map { it.part to it.holds })
        assertTrue(partly.message!!.endsWith("\n  enabled(false): yes\n  text(\"Pay\"): no (\"Placing order\")"), partly.message)

        val ambiguous =
            io.github.noamcohen48.tap.api.v1.Error
                .newBuilder()
                .setCode(ErrorCode.ERR_AMBIGUOUS)
        val many = waitMappingWith({ CommandResult.newBuilder().setError(ambiguous).build() }) { it.screen.await(text("Row")).checked() }
        assertIs<CommandException>(many)
        assertEquals(ErrorCode.ERR_AMBIGUOUS.toModel(), many.code)
    }

    @Test
    fun `NOT_FOUND carries the narrowing of each selector part`() {
        val narrowing =
            SelectorNarrowing
                .newBuilder()
                .addParts(
                    NarrowingPart
                        .newBuilder()
                        .setAlone(0)
                        .setWithout(2)
                        .addNearMisses("Pay now")
                        .addNearMisses("Pay later"),
                ).addParts(NarrowingPart.newBuilder().setAlone(14))
                .addParts(NarrowingPart.newBuilder().setAlone(40))
        val notFound =
            io.github.noamcohen48.tap.api.v1.Error
                .newBuilder()
                .setCode(ErrorCode.ERR_NOT_FOUND)
                .setNarrowing(narrowing)
        val failure =
            waitMappingWith(
                { CommandResult.newBuilder().setError(notFound).build() },
            ) { it.app("com.shop").element(text("Pay").clickable()).tap() }
        assertIs<CommandException>(failure)
        val explained = assertNotNull(failure.narrowing)
        assertEquals(listOf("text(\"Pay\")", "clickable()", "app(\"com.shop\")"), explained.parts.map { it.part })
        assertTrue(
            failure.message!!.endsWith(
                "\nno node matches text(\"Pay\") and clickable() and app(\"com.shop\"); each part:\n" +
                    "  text(\"Pay\"): 0 alone, 2 without it (seen: \"Pay now\", \"Pay later\")\n" +
                    "  clickable(): 14 alone, 0 without it\n" +
                    "  app(\"com.shop\"): 40 alone, 0 without it",
            ),
            failure.message,
        )

        val pick = notFound.clone().setNarrowing(SelectorNarrowing.newBuilder().setMatches(2))
        val picked = waitMappingWith({ CommandResult.newBuilder().setError(pick).build() }) { it.screen.element(text("Row").at(3)).tap() }
        assertIs<CommandException>(picked)
        assertTrue(picked.message!!.endsWith("\nonly 2 nodes match text(\"Row\").at(3); its pick needs 4"), picked.message)

        val drag = notFound.clone().setNarrowing(SelectorNarrowing.newBuilder().setSelectorIndex(1))
        val dragged =
            waitMappingWith({ CommandResult.newBuilder().setError(drag).build() }) { it.screen.element(text("Card")).dragTo(res("bin")) }
        assertIs<CommandException>(dragged)
        assertEquals("res(\"bin\")", dragged.narrowing?.selector)

        val misfit = notFound.clone().setNarrowing(SelectorNarrowing.newBuilder().addParts(NarrowingPart.getDefaultInstance()))
        val dropped =
            waitMappingWith({ CommandResult.newBuilder().setError(misfit).build() }) { it.screen.element(text("Pay").clickable()).tap() }
        assertIs<CommandException>(dropped)
        assertNull(dropped.narrowing)
    }

    @Test
    fun `a NO_MATCH wait timeout carries the narrowing`() {
        val noMatch =
            io.github.noamcohen48.tap.api.v1.Error
                .newBuilder()
                .setCode(ErrorCode.ERR_WAIT_TIMEOUT)
                .setDetail("NO_MATCH")
                .setNarrowing(
                    SelectorNarrowing
                        .newBuilder()
                        .addParts(
                            NarrowingPart.newBuilder().setAlone(1),
                        ).addParts(NarrowingPart.newBuilder().setWithout(1)),
                )
        val failure =
            waitMappingWith({ CommandResult.newBuilder().setError(noMatch).build() }) { it.screen.await(res("terms").enabled()).checked() }
        assertIs<WaitTimeoutException>(failure)
        assertEquals(listOf("res(\"terms\")", "enabled()"), failure.narrowing?.parts?.map { it.part })
        assertTrue(failure.message!!.contains("\n  enabled(): 0 alone, 1 without it"), failure.message)
    }

    @Test
    fun `awaitPermissionPrompt timeout carries NO_PERMISSION_PROMPT`() {
        val none =
            io.github.noamcohen48.tap.api.v1.Error
                .newBuilder()
                .setCode(ErrorCode.ERR_WAIT_TIMEOUT)
                .setDetail("NO_PERMISSION_PROMPT")
        val failure = waitMappingWith({ CommandResult.newBuilder().setError(none).build() }) { it.awaitPermissionPrompt() }
        assertIs<WaitTimeoutException>(failure)
        assertEquals(WaitReason.NO_PERMISSION_PROMPT, failure.reason)
    }

    @Test
    fun `awaitNotification timeout carries NO_NOTIFICATION`() {
        val none =
            io.github.noamcohen48.tap.api.v1.Error
                .newBuilder()
                .setCode(ErrorCode.ERR_WAIT_TIMEOUT)
                .setDetail("NO_NOTIFICATION")
        val failure = waitMappingWith({ CommandResult.newBuilder().setError(none).build() }) { it.awaitNotification(title = "New message") }
        assertIs<WaitTimeoutException>(failure)
        assertEquals(WaitReason.NO_NOTIFICATION, failure.reason)
        assertTrue("title \"New message\"" in failure.message.orEmpty(), failure.message)
    }

    @Test
    fun `awaitToast timeout carries NO_TOAST`() {
        val none =
            io.github.noamcohen48.tap.api.v1.Error
                .newBuilder()
                .setCode(ErrorCode.ERR_WAIT_TIMEOUT)
                .setDetail("NO_TOAST")
        val failure = waitMappingWith({ CommandResult.newBuilder().setError(none).build() }) { it.awaitToast("Saved") }
        assertIs<WaitTimeoutException>(failure)
        assertEquals(WaitReason.NO_TOAST, failure.reason)
    }

    @Test
    fun `scrollUntil gives up after maxScrolls with WaitTimeoutException`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        val timeout =
                            assertFailsWith<WaitTimeoutException> {
                                device.screen
                                    .element(
                                        res("list"),
                                    ).scrollUntil(text("row 40"), maxScrolls = 2)
                            }
                        assertEquals(2, timeout.polls)
                        val ops = fakeDevices.executeRequests.map { it.command }.filter { it.hasExists() || it.hasScroll() }
                        assertEquals(listOf(true, false, true, false, true), ops.map { it.hasExists() })
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                connection.close()
            }
        }
    }

    private fun waitMapping(
        code: ErrorCode,
        call: suspend (Device) -> Unit,
    ): Throwable =
        waitMappingWith({
            CommandResult
                .newBuilder()
                .setError(
                    io.github.noamcohen48.tap.api.v1.Error
                        .newBuilder()
                        .setCode(code),
                ).build()
        }, call)

    private fun waitMappingWith(
        failure: () -> CommandResult,
        call: suspend (Device) -> Unit,
    ): Throwable =
        runBlocking {
            fakeDevices.executeResponder = { request -> if (request.command.hasDeviceInfo()) null else failure() }
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        assertFailsWith<RuntimeException> { call(device) }
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }

    @Test
    fun `awaitUntil is delay based and cancellable`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                val device = tapScope { connection.attachDevice("emulator-5554") }
                try {
                    val started = System.nanoTime()
                    val firstPoll = CompletableDeferred<Unit>()
                    var polls = 0
                    val job =
                        CoroutineScope(kotlinx.coroutines.currentCoroutineContext()).async {
                            // Must run inside tapScope to pass the bound check; inherit via child.
                            withContext(TapContext("test")) {
                                device.awaitUntil("never", timeout = 30.seconds, pollInterval = 50.milliseconds) {
                                    polls++
                                    if (!firstPoll.isCompleted) firstPoll.complete(Unit)
                                    false
                                }
                            }
                        }
                    withTimeout(5_000) { firstPoll.await() }
                    job.cancelAndJoin()
                    assertTrue(job.isCancelled)
                    assertTrue(polls >= 1, "poll ran before cancellation")
                    val elapsedMs = (System.nanoTime() - started) / 1_000_000
                    assertTrue(elapsedMs < 5_000, "poll cancelled promptly, took ${elapsedMs}ms")
                    // A close invoked from the same admitted operation fails immediately with
                    // a usage error instead of waiting for itself.
                    tapScope {
                        val recursive =
                            assertFailsWith<TapUsageException> {
                                device.awaitUntil("recursive", timeout = 5.seconds) {
                                    device.detachAndReport()
                                    true
                                }
                            }
                        assertTrue(recursive.message!!.contains("own admitted operation"), "unexpected: ${recursive.message}")
                    }
                } finally {
                    tapScope { device.detach() }
                }
            } finally {
                connection.close()
            }
        }
    }
}
