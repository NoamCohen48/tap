package io.github.noamcohen48.tap.daemon.grpc

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.AddToMapRequest
import io.github.noamcohen48.tap.api.v1.AddToMapResponse
import io.github.noamcohen48.tap.api.v1.AppCall
import io.github.noamcohen48.tap.api.v1.Bounds
import io.github.noamcohen48.tap.api.v1.CaptureEvidenceRequest
import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.Done
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.EvidenceMissingReason
import io.github.noamcohen48.tap.api.v1.EvidenceMoment
import io.github.noamcohen48.tap.api.v1.EvidencePolicy
import io.github.noamcohen48.tap.api.v1.EvidenceStatus
import io.github.noamcohen48.tap.api.v1.GetEvidenceRequest
import io.github.noamcohen48.tap.api.v1.GetEvidenceResponse
import io.github.noamcohen48.tap.api.v1.HistoryEntry
import io.github.noamcohen48.tap.api.v1.HistorySelection
import io.github.noamcohen48.tap.api.v1.InputTarget
import io.github.noamcohen48.tap.api.v1.ReadHistoryRequest
import io.github.noamcohen48.tap.api.v1.ScreenEvidence
import io.github.noamcohen48.tap.api.v1.SetEvidencePolicyRequest
import io.github.noamcohen48.tap.api.v1.StartHistoryRecordingRequest
import io.github.noamcohen48.tap.api.v1.StopHistoryRecordingRequest
import io.github.noamcohen48.tap.api.v1.TestOutcome
import io.github.noamcohen48.tap.api.v1.TestRecord
import io.github.noamcohen48.tap.api.v1.Toast
import io.github.noamcohen48.tap.api.v1.ToastEvent
import io.github.noamcohen48.tap.daemon.core.EvidenceRules
import io.github.noamcohen48.tap.daemon.core.TestRecords
import io.github.noamcohen48.tap.daemon.snapshot.Dumps
import io.github.noamcohen48.tap.host.Adb
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.Responses
import io.github.noamcohen48.tap.protocol.Selectors
import io.github.noamcohen48.tap.protocol.stamped
import io.github.noamcohen48.tap.wire.v1.CapturedEvidence
import io.github.noamcohen48.tap.wire.v1.CapturedPart
import io.github.noamcohen48.tap.wire.v1.Request
import io.grpc.Status
import io.grpc.StatusException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import io.github.noamcohen48.tap.api.v1.Error as CommandError

/** The screens kept in history around every input (`EvidencePolicy.before_input`, `after_input`) and after every wait (`after_wait`). */
class StepEvidenceTest {
    private val before = EvidenceRules.DEFAULT.copy(beforeInput = true)
    private val target =
        InputTarget
            .newBuilder()
            .addBounds(Bounds.newBuilder().setLeft(10).setTop(20).setRight(30).setBottom(40))
            .setTouchX(20)
            .setTouchY(30)
            .build()

    /** A driver that shows [screen], and changes it to what [act] returns for each command. */
    private inner class Phone(
        val harness: AttachedHarness,
    ) {
        val requests = CopyOnWriteArrayList<Request>()

        @Volatile var stopped = false

        @Volatile var screen = "home"

        @Volatile var app = "com.shop"

        @Volatile var toasts = emptyList<ToastEvent>()

        @Volatile var results: (Command) -> CommandResult.Builder = {
            CommandResult.newBuilder().setDone(Done.getDefaultInstance()).setInputTarget(target)
        }

        fun serve() {
            while (!stopped) {
                // Throws when nothing came in time.
                val (frame, request) = runCatching { harness.driver.nextRequest(100) }.getOrNull() ?: continue
                requests += request
                if (request.hasCaptureEvidence()) {
                    harness.driver.respond(
                        frame.requestId,
                        Responses
                            .done()
                            .stamped(durationMs = 1, requestId = frame.requestId, generation = 3)
                            .toBuilder()
                            .setEvidence(capture(request.captureEvidence.image))
                            .build(),
                    )
                } else {
                    val result = results(request.command)
                    if (request.command.hasTap() && !result.hasError()) screen = "after ${request.command.tap.label()}"
                    harness.respond(frame.requestId, result)
                }
            }
        }

        /** How long the driver takes for a capture. */
        @Volatile var captureMs = 0L

        private fun capture(image: Boolean): CapturedEvidence.Builder {
            Thread.sleep(captureMs)
            val part = CapturedPart.newBuilder().setStatus(EvidenceStatus.EVIDENCE_STATUS_CAPTURED)
            return CapturedEvidence
                .newBuilder()
                .setScreen(part)
                .setHierarchyXml(Dumps.wrap(Dumps.node(text = screen).replace(Regex("package=\"[^\"]*\""), "package=\"$app\"")))
                .setImage(part)
                .setJpeg(ByteString.copyFromUtf8("picture of $screen"))
                .setImageWidth(4)
                .setImageHeight(8)
                .setFontScale(1.5f)
                .setNightMode(true)
                .setLocales("he-IL")
                .addAllToasts(toasts)
                .apply { if (!image) clearJpeg().setImage(CapturedPart.newBuilder().setStatus(EvidenceStatus.EVIDENCE_STATUS_OFF)) }
        }

        suspend fun run(
            command: Command,
            step: String? = null,
        ): CommandResult {
            val attached = harness.attached
            val request =
                io.github.noamcohen48.tap.api.v1.ExecuteRequest
                    .newBuilder()
                    .setClientConnectionId(harness.connectionId)
                    .setAttachedDeviceId(attached.id)
                    .setCommand(command)
                    .build()
            val headers = io.grpc.Metadata().apply { step?.let { put(StepInterceptor.HEADER, it) } }
            return harness.devices.execute(request, headers).result
        }

        suspend fun tap(
            text: String,
            step: String? = null,
        ) = run(Commands.tap(Selectors.text(text)), step)

        suspend fun policy(policy: EvidencePolicy.Builder): EvidencePolicy =
            harness.evidence
                .setEvidencePolicy(
                    SetEvidencePolicyRequest
                        .newBuilder()
                        .setClientConnectionId(harness.connectionId)
                        .setAttachedDeviceId(harness.attached.id)
                        .setPolicy(policy)
                        .build(),
                ).policy

        suspend fun history(build: ReadHistoryRequest.Builder.() -> Unit = {}): List<HistoryEntry> =
            harness.history.readHistory(ReadHistoryRequest.newBuilder().apply(build).build()).entriesList

        /** The evidence in history once there are [count] of them. */
        suspend fun kept(count: Int): List<ScreenEvidence> =
            withTimeout(5_000) {
                while (true) {
                    val kept = history().filter { it.hasEvidence() }.map { it.evidence }
                    if (kept.size >= count) return@withTimeout kept.also { assertEquals(count, it.size) }
                    delay(10)
                }
                error("unreachable")
            }

        suspend fun get(id: String): GetEvidenceResponse =
            harness.evidence.getEvidence(GetEvidenceRequest.newBuilder().setEvidenceId(id).build())

        fun captures() = requests.filter { it.hasCaptureEvidence() }.map { it.captureEvidence }
    }

    private fun com.google.protobuf.MessageLite.label(): String = Regex("\"([^\"]*)\"").find(toString())?.groupValues?.get(1).orEmpty()

    private fun phoneTest(
        rules: EvidenceRules = before,
        block: suspend Phone.() -> Unit,
    ): Unit =
        runBlocking {
            AttachedHarness.with(object : Adb("fake-adb") {}, evidence = rules) {
                val phone = Phone(this)
                coroutineScope {
                    val serving = launch(Dispatchers.IO) { phone.serve() }
                    try {
                        phone.block()
                    } finally {
                        phone.stopped = true
                        serving.join()
                    }
                }
            }
        }

    private fun GetEvidenceResponse.texts() = screen.nodesList.map { it.text }

    @Test
    fun `pictures around inputs are chosen apart from those of failures`() =
        phoneTest(EvidenceRules.DEFAULT) {
            val policy = policy(EvidencePolicy.newBuilder().setBeforeInput(true).setImage(false).setHistoryImage(true))
            assertEquals(false to true, policy.image to policy.historyImage)
            tap("Cart")
            results = { CommandResult.newBuilder().setError(CommandError.newBuilder().setCode(ErrorCode.ERR_NOT_FOUND)) }
            tap("Pay")
            assertFalse(policy(EvidencePolicy.newBuilder().setHistoryImage(false)).beforeInput)
            // Before each input, the failure, and the closing one.
            assertEquals(listOf(true, true, false, true), captures().map { it.image })
        }

    @Test
    fun `each input is kept with the screen it was made on, its call and its target`() =
        phoneTest {
            val first = tap("Cart", step = "open-cart")
            tap("Pay")
            assertEquals(listOf("captureEvidence", "tap", "captureEvidence", "tap"), requests.map { if (it.hasCaptureEvidence()) "captureEvidence" else "tap" })
            assertTrue(captures().all { it.maxImageEdge == 640 && it.settleMs == 0L && it.afterRequestId == 0L && it.imageLast })

            val (one, two) = kept(2)
            assertEquals(first.evidence.beforeEvidenceId, one.evidenceId)
            assertFalse(first.evidence.hasAfterEvidenceId())
            assertEquals(EvidenceMoment.EVIDENCE_MOMENT_BEFORE_INPUT, one.moment)
            assertEquals("open-cart", one.step)
            assertEquals("com.shop", one.packageName)
            assertEquals(target, one.target)
            val calls = history().filter { it.hasCall() }.map { it.call }
            assertEquals(calls.map { it.seq }, listOf(one.callSeq, two.callSeq))
            assertEquals(one.evidenceId, calls.first().evidence.beforeEvidenceId)
            assertEquals(target, calls.first().target)
            // Read before the call began, so the call's own time does not include it.
            assertTrue(one.screen.capturedMonotonicNs <= calls.first().startedMonotonicNs)

            val home = get(one.evidenceId)
            assertEquals(listOf("home"), home.texts())
            assertEquals("picture of home", home.jpeg.toStringUtf8())
            assertEquals(1.5f, home.screen.fontScale)
            assertTrue(home.screen.nightMode)
            assertEquals("he-IL", home.screen.locales)
            assertEquals(listOf("after Cart"), get(two.evidenceId).texts())
            assertEquals(listOf("after Cart"), harness.daemon.retainedLogs.evidenceScreen(two.evidenceId)?.nodesList?.map { it.text })
        }

    @Test
    fun `a screen is kept with the toasts since the input before it, those of the chosen apps, masked`() =
        phoneTest(before.copy(afterInput = true, packages = setOf("com.shop"))) {
            fun toast(
                text: String,
                app: String,
            ) = ToastEvent.newBuilder().setToast(Toast.newBuilder().setText(text).setPackageName(app)).build()
            toasts = listOf(toast("Wrong code 4711", "com.shop"), toast("Pasted", "com.other"))
            val code = Commands.setText(Selectors.text("Code"), "4711")
            run(code.toBuilder().setSetText(code.setText.toBuilder().setSensitive(true)).build())
            val kept = kept(2)
            // Before the input, after it: only the first takes them from the driver. The one after is made
            // once the input has answered, so both are asked for only when both are kept.
            assertEquals(listOf(false, true), captures().map { it.keepToasts })
            assertEquals(listOf("Wrong code <redacted>"), get(kept.last().evidenceId).screen.toastsList.map { it.toast.text })
        }

    @Test
    fun `without screens before inputs each capture takes the toasts`() =
        phoneTest(EvidenceRules.DEFAULT) {
            results = { CommandResult.newBuilder().setError(CommandError.newBuilder().setCode(ErrorCode.ERR_NOT_FOUND)) }
            tap("Pay")
            assertFalse(captures().single().keepToasts)
        }

    @Test
    fun `reads, waits and calls that leave the screen alone are not captured`() =
        phoneTest {
            results = { CommandResult.newBuilder().setDone(Done.getDefaultInstance()) }
            run(Commands.waitVisible(Selectors.text("Welcome")))
            harness.attached.recorded<Unit>({ setApp(AppCall.newBuilder().setPackageName("com.shop").setOperation("grant_permission")) }) { }
            assertEquals(emptyList(), captures())
        }

    @Test
    fun `an app call that replaces the screen runs only after the screen was read`() =
        phoneTest {
            var readFirst = false
            harness.attached.recorded<Unit>({ setApp(AppCall.newBuilder().setPackageName("com.shop").setOperation("force_stop")) }) {
                readFirst = captures().size == 1
            }
            assertTrue(readFirst)
            val kept = kept(1).single()
            assertFalse(kept.hasTarget())
            assertEquals(history().single { it.hasCall() }.call.seq, kept.callSeq)
        }

    @Test
    fun `after an input waits only when asked to, and a failed input is a failure`() =
        phoneTest(EvidenceRules.DEFAULT.copy(afterInput = true, settleMs = 700)) {
            val done = tap("Cart")
            assertTrue(done.evidence.hasAfterEvidenceId())
            assertFalse(done.evidence.hasBeforeEvidenceId())
            assertEquals(listOf("after Cart"), get(done.evidence.afterEvidenceId).texts())
            assertEquals(700, captures().single().settleMs)
            assertFalse(captures().single().imageLast)
            assertEquals(done.requestId, captures().single().afterRequestId)

            results = { CommandResult.newBuilder().setError(CommandError.newBuilder().setCode(ErrorCode.ERR_NOT_FOUND)) }
            val failed = tap("Gone")
            val moments = kept(2).map { it.moment }
            assertEquals(listOf(EvidenceMoment.EVIDENCE_MOMENT_AFTER_INPUT, EvidenceMoment.EVIDENCE_MOMENT_AFTER_FAILURE), moments)
            // Only now: a failure returns before the driver has read its capture request.
            assertEquals(0, captures().last().settleMs)
            assertEquals(failed.evidence.afterEvidenceId, kept(2).last().evidenceId)
        }

    @Test
    fun `switching off after an input waits for its screen to be in history`() =
        phoneTest(EvidenceRules.DEFAULT.copy(afterInput = true)) {
            captureMs = 300
            tap("Cart")
            policy(EvidencePolicy.newBuilder())
            val kept = history().filter { it.hasEvidence() }.map { it.evidence.moment }
            assertEquals(listOf(EvidenceMoment.EVIDENCE_MOMENT_AFTER_INPUT), kept)
        }

    @Test
    fun `a wait that succeeded keeps the screen that ended it, only when asked to`() =
        phoneTest(EvidenceRules.DEFAULT.copy(afterWait = true)) {
            screen = "paid"
            val waited = run(Commands.waitVisible(Selectors.text("paid")))
            run(Commands.exists(Selectors.text("paid")))
            tap("Cart")
            assertEquals(1, captures().size)
            assertEquals(waited.requestId, captures().single().afterRequestId)
            assertTrue(captures().single().imageLast)

            results = { CommandResult.newBuilder().setError(CommandError.newBuilder().setCode(ErrorCode.ERR_WAIT_TIMEOUT)) }
            run(Commands.waitVisible(Selectors.text("gone")))
            policy(EvidencePolicy.newBuilder())
            results = { CommandResult.newBuilder().setDone(Done.getDefaultInstance()) }
            run(Commands.waitVisible(Selectors.text("paid")))
            assertEquals(2, captures().size)
            assertFalse(captures().last().imageLast)

            val (after, failed) = history().filter { it.hasEvidence() }.map { it.evidence }.also { assertEquals(2, it.size) }
            assertEquals(EvidenceMoment.EVIDENCE_MOMENT_AFTER_WAIT, after.moment)
            assertEquals(waited.evidence.afterEvidenceId, after.evidenceId)
            assertEquals(history().first { it.hasCall() }.call.seq, after.callSeq)
            assertEquals(listOf("paid"), get(after.evidenceId).texts())
            assertEquals(EvidenceMoment.EVIDENCE_MOMENT_AFTER_FAILURE, failed.moment)
        }

    @Test
    fun `switching it off and detaching keep the last screen`() =
        phoneTest(EvidenceRules.DEFAULT) {
            tap("Ignored")
            assertEquals(emptyList(), captures())
            val policy = policy(EvidencePolicy.newBuilder().setBeforeInput(true).setImage(false))
            assertEquals(EvidenceRules.DEFAULT.copy(beforeInput = true, image = false).toPolicy(), policy)
            tap("Cart")
            assertEquals(EvidenceRules.DEFAULT.toPolicy(), policy(EvidencePolicy.newBuilder()))
            // Switching it off returns once history has everything.
            val closed = history().filter { it.hasEvidence() }.map { it.evidence }.also { assertEquals(2, it.size) }.last()
            assertEquals(EvidenceMoment.EVIDENCE_MOMENT_CLOSING, closed.moment)
            assertFalse(closed.hasCallSeq())
            assertEquals(EvidenceStatus.EVIDENCE_STATUS_OFF, closed.image.status)
            assertEquals(listOf("after Cart"), get(closed.evidenceId).texts())

            policy(EvidencePolicy.newBuilder().setBeforeInput(true))
            tap("Pay")
            harness.daemon.disconnectClient(harness.connectionId, "done")
            val kept = kept(4)
            assertEquals(EvidenceMoment.EVIDENCE_MOMENT_CLOSING, kept.last().moment)
            // The connection is gone; its history is not.
            assertEquals(listOf("after Pay"), get(kept.last().evidenceId).texts())
        }

    @Test
    fun `a session is added to a map with the screen shown now, and its recording goes on`() =
        phoneTest(before.copy(packages = setOf("com.shop"))) {
            suspend fun save(readScreens: Boolean): AddToMapResponse =
                harness.maps.addToMap(
                    AddToMapRequest
                        .newBuilder()
                        .setMapName("shop")
                        .setSelection(HistorySelection.newBuilder().addConnectionIds(harness.connectionId))
                        .setPackageName("com.shop")
                        .setReadScreens(readScreens)
                        .build(),
                )
            tap("Cart")
            kept(1)
            assertEquals(1, save(readScreens = false).addedVisits)
            assertEquals(1, captures().size)
            val saved = save(readScreens = true)
            assertEquals(1 to emptyList(), saved.addedVisits to saved.unreadScreensList)
            assertEquals(EvidenceMoment.EVIDENCE_MOMENT_CLOSING, kept(2).last().moment)
            assertTrue(harness.attached.evidenceRules.beforeInput)

            app = "com.bank"
            val unread = save(readScreens = true).unreadScreensList.single()
            assertEquals(harness.attached.deviceSession.serial, unread.serial)
            assertEquals(EvidenceMissingReason.EVIDENCE_MISSING_REASON_OTHER_APP, unread.reason)
            assertEquals("com.bank was in front", unread.detail)

            policy(EvidencePolicy.newBuilder())
            val asked = captures().size
            assertEquals(0, save(readScreens = true).unreadScreensCount)
            assertEquals(asked, captures().size, "nothing is read when screens are not recorded")
        }

    @Test
    fun `other apps are named and nothing of them is kept`() =
        phoneTest(before.copy(packages = setOf("com.shop"))) {
            tap("Share")
            app = "com.bank"
            val away = tap("Balance")
            val (shop, bank) = kept(2)
            assertEquals(EvidenceStatus.EVIDENCE_STATUS_CAPTURED, shop.screen.status)
            assertEquals("com.bank", bank.packageName)
            for (part in listOf(bank.screen, bank.image)) {
                assertEquals(EvidenceMissingReason.EVIDENCE_MISSING_REASON_OTHER_APP, part.reason)
                assertEquals("com.bank was in front", part.detail)
            }
            val read = get(away.evidence.beforeEvidenceId)
            assertFalse(read.hasScreen())
            assertTrue(read.jpeg.isEmpty)
        }

    @Test
    fun `history reads evidence by step and a recording keeps what its last call captured`() =
        phoneTest(before.copy(afterInput = true)) {
            val recording =
                harness.history
                    .startHistoryRecording(
                        StartHistoryRecordingRequest.newBuilder().setConnectionId(harness.connectionId).setName("checkout").build(),
                    ).recording
            tap("Cart", step = "cart")
            tap("Pay", step = "pay")
            harness.history.stopHistoryRecording(StopHistoryRecordingRequest.newBuilder().setRecordingId(recording.id).build())
            val saved = history { selection = HistorySelection.newBuilder().setRecordingId(recording.id).build() }.filter { it.hasEvidence() }
            assertEquals(4, saved.size)
            val pay = history { step = "pay" }
            assertEquals(setOf("pay"), pay.map { if (it.hasEvidence()) it.evidence.step else it.call.step }.toSet())
            assertEquals(2, pay.count { it.hasEvidence() })
        }

    @Test
    fun `a secret named later is masked in the screens already kept`() =
        phoneTest {
            screen = "code 987654"
            tap("Cart")
            val id = kept(1).single().evidenceId
            assertEquals(listOf("code 987654"), get(id).texts())
            harness.attached.eventRedactor.literal("987654")
            assertEquals(listOf("code <redacted>"), get(id).texts())
        }

    @Test
    fun `a capture asked for is kept in history without a call`() =
        phoneTest {
            val request =
                CaptureEvidenceRequest
                    .newBuilder()
                    .setClientConnectionId(harness.connectionId)
                    .setAttachedDeviceId(harness.attached.id)
                    .build()
            val id = harness.evidence.captureEvidence(request).evidenceId
            val kept = kept(1).single()
            assertEquals(id, kept.evidenceId)
            assertFalse(kept.hasCallSeq())
            assertEquals(0, captures().single().maxImageEdge)
        }

    @Test
    fun `a policy that makes no sense is refused`() =
        phoneTest {
            for (policy in listOf(EvidencePolicy.newBuilder().setSettleMs(5_001), EvidencePolicy.newBuilder().addPackages(""))) {
                val refused = assertFailsWith<StatusException> { policy(policy) }
                assertEquals(Status.Code.INVALID_ARGUMENT, refused.status.code)
            }
            assertEquals(before, harness.attached.evidenceRules)
        }

    @Test
    fun `a saved test holds the screens around its calls, each picture once, and those of no other test`() =
        phoneTest {
            tap("before the test")
            val attempt = harness.begin("test_pay")
            tap("Cart")
            tap("Pay")
            tap("Pay")
            harness.end(attempt, TestOutcome.TEST_OUTCOME_PASSED)
            tap("after the test")
            val record = harness.save(attempt)
            assertEquals(3, record.callsCount)
            assertEquals(listOf(listOf("after before the test"), listOf("after Cart"), listOf("after Pay")), record.screensList.map { it.texts() })
            assertTrue(record.screensList.all { it.jpeg.isEmpty })
            assertEquals(
                setOf("picture of after before the test", "picture of after Cart", "picture of after Pay"),
                record.picturesList.map { it.jpeg.toStringUtf8() }.toSet(),
            )
            assertEquals(record.screensList.map { it.evidence.imageSha256 }.toSet(), record.picturesList.map { it.sha256 }.toSet())
        }

    @Test
    fun `the screen of a failure is saved although no screens are kept around calls`() =
        phoneTest(EvidenceRules.DEFAULT) {
            val attempt = harness.begin("test_pay")
            results = { CommandResult.newBuilder().setError(CommandError.newBuilder().setCode(ErrorCode.ERR_WAIT_TIMEOUT)) }
            tap("Pay")
            harness.end(attempt, TestOutcome.TEST_OUTCOME_FAILED)
            val record = harness.save(attempt)
            assertEquals(listOf(EvidenceMoment.EVIDENCE_MOMENT_AFTER_FAILURE), record.screensList.map { it.evidence.moment })
            assertEquals("picture of home", record.getPictures(0).jpeg.toStringUtf8())
        }

    @Test
    fun `a file that would be too large loses its log first, and of the pictures the oldest`() =
        phoneTest {
            val attempt = harness.begin("test_pay")
            repeat(4) { tap("step $it") }
            harness.end(attempt, TestOutcome.TEST_OUTCOME_PASSED)
            val whole = harness.save(attempt).toBuilder().clearPictures()
            whole.addLog(HistoryEntry.newBuilder().setGap("x".repeat(100)))
            val daemon = harness.daemon
            val records = TestRecords(daemon.evidence, { error("nothing is read") }, daemon.config.adb)

            suspend fun fit(limit: Int) = records.fit(whole.clone(), limit.toLong()) { it.serializedSize.toLong() }
            val size = whole.build().serializedSize
            fun pictures(record: TestRecord) = record.picturesList.map { it.jpeg.toStringUtf8() }

            assertEquals(4, fit(size + 1_000).picturesCount)
            val two = fit(size + 220)
            assertEquals(listOf("picture of after step 2", "picture of after step 1"), pictures(two))
            assertEquals(listOf("2 pictures of the oldest steps are left out: the file would be too large"), two.omittedList - whole.omittedList.toSet())
            val logless = fit(size - 10)
            assertEquals(0, logless.logCount)
            assertEquals(4, logless.screensList.count { it.screen.nodesCount > 0 })
            val bare = fit(10)
            assertEquals(0, bare.screensList.count { it.screen.nodesCount > 0 } + bare.picturesCount)
            assertEquals(4, bare.callsCount)
        }
}
