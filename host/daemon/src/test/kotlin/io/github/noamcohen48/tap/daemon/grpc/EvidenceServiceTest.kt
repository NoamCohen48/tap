package io.github.noamcohen48.tap.daemon.grpc

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.AppCall
import io.github.noamcohen48.tap.api.v1.CaptureEvidenceRequest
import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.Done
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.EvidenceMissingReason
import io.github.noamcohen48.tap.api.v1.EvidenceMoment
import io.github.noamcohen48.tap.api.v1.EvidencePolicy
import io.github.noamcohen48.tap.api.v1.EvidenceStatus
import io.github.noamcohen48.tap.api.v1.ExecuteRequest
import io.github.noamcohen48.tap.api.v1.FailureReason
import io.github.noamcohen48.tap.api.v1.GetEvidenceRequest
import io.github.noamcohen48.tap.api.v1.GetEvidenceResponse
import io.github.noamcohen48.tap.daemon.core.EvidenceRules
import io.github.noamcohen48.tap.daemon.snapshot.Dumps
import io.github.noamcohen48.tap.host.Adb
import io.github.noamcohen48.tap.host.HostWaitTimeoutException
import io.github.noamcohen48.tap.host.MediaClock
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.FrameType
import io.github.noamcohen48.tap.protocol.Responses
import io.github.noamcohen48.tap.protocol.Selectors
import io.github.noamcohen48.tap.protocol.stamped
import io.github.noamcohen48.tap.wire.v1.CapturedEvidence
import io.github.noamcohen48.tap.wire.v1.CapturedPart
import io.github.noamcohen48.tap.wire.v1.Request
import io.grpc.Status
import io.grpc.StatusException
import io.grpc.StatusRuntimeException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import io.github.noamcohen48.tap.api.v1.Error as CommandError

/** What the daemon captures around commands and how `EvidenceService` returns it. */
class EvidenceServiceTest {
    private val wait = Commands.waitVisible(Selectors.text("Welcome"))
    private val timedOut = failed(ErrorCode.ERR_WAIT_TIMEOUT)
    private val jpeg = ByteString.copyFromUtf8("jpeg")

    private fun failed(code: ErrorCode) = CommandResult.newBuilder().setError(CommandError.newBuilder().setCode(code))

    private fun done() = CommandResult.newBuilder().setDone(Done.getDefaultInstance())

    private fun evidenceTest(
        rules: EvidenceRules = EvidenceRules.DEFAULT,
        block: suspend AttachedHarness.() -> Unit,
    ): Unit = runBlocking { AttachedHarness.with(object : Adb("fake-adb") {}, evidence = rules) { block() } }

    private suspend fun AttachedHarness.nextRequest(): Pair<Long, Request> =
        withContext(Dispatchers.IO) { driver.nextRequest() }.let { (frame, request) -> frame.requestId to request }

    private suspend fun AttachedHarness.nothingSent() {
        delay(100)
        assertFailsWith<IllegalStateException> { withContext(Dispatchers.IO) { driver.nextFrame(1) } }
    }

    private fun captured(
        ageMs: Long = 0,
        afterCommandMs: Long? = null,
    ) = CapturedPart
        .newBuilder()
        .setStatus(EvidenceStatus.EVIDENCE_STATUS_CAPTURED)
        .setAgeMs(ageMs)
        .apply { afterCommandMs?.let(::setAfterCommandMs) }

    private fun missing(
        reason: EvidenceMissingReason,
        detail: String = "why",
    ) = CapturedPart
        .newBuilder()
        .setStatus(EvidenceStatus.EVIDENCE_STATUS_MISSING)
        .setReason(reason)
        .setDetail(detail)

    private fun screenOf(vararg nodes: String): CapturedEvidence.Builder =
        CapturedEvidence
            .newBuilder()
            .setScreen(captured())
            .setHierarchyXml(Dumps.wrap(nodes.joinToString("")))
            .setImage(captured())
            .setJpeg(jpeg)
            .setImageWidth(4)
            .setImageHeight(8)

    private fun AttachedHarness.answer(
        requestId: Long,
        evidence: CapturedEvidence.Builder,
    ) = driver.respond(
        requestId,
        Responses.done().stamped(durationMs = 1, requestId = requestId, generation = 3).toBuilder().setEvidence(evidence).build(),
    )

    private suspend fun AttachedHarness.get(id: String): GetEvidenceResponse =
        withTimeout(10_000) { evidence.getEvidence(GetEvidenceRequest.newBuilder().setEvidenceId(id).build()) }

    private fun reasons(response: GetEvidenceResponse) = response.evidence.screen.reason to response.evidence.image.reason

    @Test
    fun `a wait that timed out returns at once and its screen is read afterwards`() =
        evidenceTest {
            val result = execute(wait, timedOut, step = "step-7")
            assertEquals(ErrorCode.ERR_WAIT_TIMEOUT, result.error.code)
            val id = result.evidence.afterEvidenceId
            assertTrue(id.isNotEmpty())
            // The capture was sent before the failure was returned, with a budget of its own.
            val (requestId, request) = nextRequest()
            assertEquals(result.requestId, request.captureEvidence.afterRequestId)
            assertTrue(request.captureEvidence.image)
            coroutineScope {
                val reading = async { get(id) }
                delay(50)
                assertFalse(reading.isCompleted, "GetEvidence waits for the capture")
                answer(
                    requestId,
                    screenOf(Dumps.node(text = "Loading"))
                        .setScreen(captured(ageMs = 20, afterCommandMs = 130))
                        .setImage(captured(ageMs = 100, afterCommandMs = 50))
                        .setCommandsBetween(1),
                )
                val response = reading.await()
                val seen = response.evidence
                assertEquals(EvidenceMoment.EVIDENCE_MOMENT_AFTER_FAILURE, seen.moment)
                assertEquals(result.requestId, seen.requestId)
                assertEquals("step-7", seen.step)
                assertEquals(attached.id, seen.attachedDeviceId)
                assertEquals(connectionId, seen.clientConnectionId)
                assertEquals(MediaClock.id, seen.clockId)
                assertEquals(130, seen.screen.afterCommandMs)
                assertEquals(50, seen.image.afterCommandMs)
                assertEquals(80_000_000, seen.screen.capturedMonotonicNs - seen.image.capturedMonotonicNs)
                assertEquals(80, seen.screen.capturedAtEpochMs - seen.image.capturedAtEpochMs)
                assertEquals(1, seen.commandsBetween)
                assertEquals(listOf("Loading"), response.screen.nodesList.map { it.text })
                assertEquals("", response.screen.nodesList.single().ref)
                assertEquals(jpeg, response.jpeg)
            }
        }

    @Test
    fun `commands that succeed ask the driver for nothing more`() =
        evidenceTest {
            val result = execute(Commands.tap(Selectors.text("OK")), done())
            assertFalse(result.evidence.hasAfterEvidenceId())
            nothingSent()
        }

    @Test
    fun `failures that are polled or were refused unseen are not captured`() =
        evidenceTest {
            assertFalse(execute(Commands.snapshot(Selectors.text("x")), failed(ErrorCode.ERR_NOT_FOUND)).evidence.hasAfterEvidenceId())
            assertFalse(execute(wait, failed(ErrorCode.ERR_UNSUPPORTED)).evidence.hasAfterEvidenceId())
            assertFalse(execute(Commands.deviceInfo(), failed(ErrorCode.ERR_INTERNAL)).evidence.hasAfterEvidenceId())
            nothingSent()
        }

    @Test
    fun `a call overrides the attachment's policy field by field`() =
        evidenceTest(EvidenceRules(onFailure = false, image = false)) {
            assertFalse(execute(wait, timedOut).evidence.hasAfterEvidenceId())
            nothingSent()
            val result = failing(wait, EvidencePolicy.newBuilder().setOnFailure(true))
            assertTrue(result.evidence.hasAfterEvidenceId())
            val (requestId, request) = nextRequest()
            assertFalse(request.captureEvidence.image, "image keeps the attachment's value")
            answer(
                requestId,
                screenOf().clearJpeg().setImage(CapturedPart.newBuilder().setStatus(EvidenceStatus.EVIDENCE_STATUS_OFF)),
            )
            val response = get(result.evidence.afterEvidenceId)
            assertEquals(EvidenceStatus.EVIDENCE_STATUS_OFF, response.evidence.image.status)
            assertTrue(response.hasScreen())
        }

    private suspend fun AttachedHarness.failing(
        command: Command,
        policy: EvidencePolicy.Builder,
    ): CommandResult =
        coroutineScope {
            val call =
                async {
                    devices.execute(
                        ExecuteRequest
                            .newBuilder()
                            .setClientConnectionId(connectionId)
                            .setAttachedDeviceId(attached.id)
                            .setCommand(command)
                            .setEvidence(policy)
                            .build(),
                    )
                }
            respond(nextRequest().first, timedOut)
            call.await().result
        }

    @Test
    fun `parts that were not read keep their reason and the other part`() =
        evidenceTest {
            val secure = execute(wait, timedOut).evidence.afterEvidenceId
            answer(
                nextRequest().first,
                screenOf(Dumps.node(text = "PIN"))
                    .clearJpeg()
                    .setImage(missing(EvidenceMissingReason.EVIDENCE_MISSING_REASON_SECURE_WINDOW, "FLAG_SECURE: app/.Login")),
            )
            val pin = get(secure)
            assertEquals(EvidenceMissingReason.EVIDENCE_MISSING_REASON_SECURE_WINDOW, pin.evidence.image.reason)
            assertEquals("FLAG_SECURE: app/.Login", pin.evidence.image.detail)
            assertTrue(pin.jpeg.isEmpty)
            assertEquals("PIN", pin.screen.nodesList.single().text)

            val hung = execute(wait, timedOut).evidence.afterEvidenceId
            answer(
                nextRequest().first,
                screenOf().clearHierarchyXml().setScreen(missing(EvidenceMissingReason.EVIDENCE_MISSING_REASON_TIMED_OUT)),
            )
            val timedOutTree = get(hung)
            assertEquals(EvidenceMissingReason.EVIDENCE_MISSING_REASON_TIMED_OUT, timedOutTree.evidence.screen.reason)
            assertEquals(0, timedOutTree.evidence.screen.capturedMonotonicNs)
            assertFalse(timedOutTree.hasScreen())
            assertEquals(jpeg, timedOutTree.jpeg)

            val broken = execute(wait, timedOut).evidence.afterEvidenceId
            answer(nextRequest().first, screenOf().setHierarchyXml("<hierarchy"))
            assertEquals(EvidenceMissingReason.EVIDENCE_MISSING_REASON_CAPTURE_FAILED, get(broken).evidence.screen.reason)
        }

    @Test
    fun `a driver that refuses the capture leaves the error as it was`() =
        evidenceTest {
            for ((code, reason) in mapOf(
                ErrorCode.ERR_DEADLINE_EXCEEDED to EvidenceMissingReason.EVIDENCE_MISSING_REASON_DRIVER_BUSY,
                ErrorCode.ERR_DRIVER_UNHEALTHY to EvidenceMissingReason.EVIDENCE_MISSING_REASON_DRIVER_LOST,
                ErrorCode.ERR_INTERNAL to EvidenceMissingReason.EVIDENCE_MISSING_REASON_CAPTURE_FAILED,
            )) {
                val result = execute(wait, timedOut)
                assertEquals(ErrorCode.ERR_WAIT_TIMEOUT, result.error.code)
                respond(nextRequest().first, failed(code))
                assertEquals(reason to reason, reasons(get(result.evidence.afterEvidenceId)))
            }
        }

    @Test
    fun `a capture the driver never answers is given up and cancelled`() =
        evidenceTest {
            val id = execute(wait, timedOut).evidence.afterEvidenceId
            val (requestId, _) = nextRequest()
            val busy = EvidenceMissingReason.EVIDENCE_MISSING_REASON_DRIVER_BUSY
            assertEquals(busy to busy, reasons(get(id)))
            val cancel = withContext(Dispatchers.IO) { driver.nextFrame() }
            assertEquals(FrameType.CANCEL to requestId, cancel.type to cancel.requestId)
        }

    @Test
    fun `an unknown outcome is observed and never sent again`() =
        evidenceTest {
            val result = execute(Commands.tap(Selectors.text("Pay")), failed(ErrorCode.ERR_INDETERMINATE))
            assertEquals(ErrorCode.ERR_INDETERMINATE, result.error.code)
            val (requestId, request) = nextRequest()
            assertTrue(request.hasCaptureEvidence())
            answer(requestId, screenOf())
            assertTrue(get(result.evidence.afterEvidenceId).hasScreen())
            nothingSent()
        }

    @Test
    fun `a driver lost during the capture or the command is said so`() =
        evidenceTest {
            val lost = EvidenceMissingReason.EVIDENCE_MISSING_REASON_DRIVER_LOST
            val during = execute(wait, timedOut).evidence.afterEvidenceId
            nextRequest()
            driver.dropConnection()
            assertEquals(lost to lost, reasons(get(during)))

            val after =
                devices.execute(
                    ExecuteRequest
                        .newBuilder()
                        .setClientConnectionId(connectionId)
                        .setAttachedDeviceId(attached.id)
                        .setCommand(wait)
                        .build(),
                ).result
            assertEquals(ErrorCode.ERR_TRANSPORT_LOST, after.error.code)
            val evidence = get(after.evidence.afterEvidenceId)
            assertEquals(lost to lost, reasons(evidence))
            assertFalse(evidence.evidence.hasRequestId())
        }

    @Test
    fun `an app that dies while its screen is read is reported with the parts that were read`() =
        evidenceTest {
            attached.appDeaths.watch("com.shop")
            val id = execute(wait, timedOut).evidence.afterEvidenceId
            val (requestId, _) = nextRequest()
            attached.appDeaths.ingest(
                "1700000000.123  1000  500  500 I am_crash: [4242,0,com.shop,550026820,java.lang.IllegalStateException,boom,Shop.kt,7]",
            )
            // The window went away between the picture and the tree.
            val failed = EvidenceMissingReason.EVIDENCE_MISSING_REASON_CAPTURE_FAILED
            answer(requestId, screenOf().setScreen(missing(failed, "no active window")).clearHierarchyXml())
            val response = get(id)
            assertEquals(failed to EvidenceMissingReason.EVIDENCE_MISSING_REASON_UNSPECIFIED, reasons(response))
            assertEquals("no active window", response.evidence.screen.detail)
            assertEquals(jpeg, response.jpeg)
        }

    @Test
    fun `an attached device is listed with the policy in force`() =
        evidenceTest(EvidenceRules(onFailure = true, image = false)) {
            val listed = daemon.connections().single().toEntry().attachedDevicesList.single().evidence
            val every = EvidencePolicy.newBuilder().setOnFailure(true).setImage(false).setBeforeInput(false).setAfterInput(false).setAfterWait(false).setSettleMs(0)
            assertEquals(every.build(), listed)
        }

    @Test
    fun `detaching lets a running capture finish and then gives up on it`() =
        evidenceTest {
            val id = execute(wait, timedOut).evidence.afterEvidenceId
            nextRequest()
            val started = System.nanoTime()
            daemon.detachDevice(attached.id, connectionId)
            val tookMs = (System.nanoTime() - started) / 1_000_000
            assertTrue(tookMs in 2_000..5_000, "$tookMs ms")
            val detached = EvidenceMissingReason.EVIDENCE_MISSING_REASON_DETACHED
            assertEquals(detached to detached, reasons(get(id)))
        }

    @Test
    fun `evidence outlives the attachment and ends with the connection`() =
        evidenceTest {
            val id = execute(wait, timedOut).evidence.afterEvidenceId
            answer(nextRequest().first, screenOf())
            daemon.detachDevice(attached.id, connectionId)
            assertTrue(get(id).hasScreen())
            daemon.disconnectClient(connectionId, "done")
            val gone = assertFailsWith<StatusException> { get(id) }
            assertEquals(Status.Code.NOT_FOUND, gone.status.code)
            assertEquals(FailureReason.FAILURE_REASON_UNKNOWN_EVIDENCE, gone.trailers?.get(FAILURE_TRAILER)?.reason)
        }

    @Test
    fun `a connection keeps its newest 16 captures`() =
        evidenceTest {
            val ids =
                List(17) {
                    execute(wait, timedOut).evidence.afterEvidenceId.also { id ->
                        answer(nextRequest().first, screenOf())
                        get(id)
                    }
                }
            assertFailsWith<StatusException> { get(ids.first()) }
            assertTrue(ids.drop(1).all { get(it).hasScreen() })
        }

    @Test
    fun `sensitive text, redacted patterns and passwords are masked in the tree`() =
        evidenceTest {
            val card = Commands.setText(Selectors.resource("card"), "4111 1111")
            execute(card.toBuilder().setSetText(card.setText.toBuilder().setSensitive(true)).build(), done())
            val id = execute(wait, timedOut).evidence.afterEvidenceId
            answer(
                nextRequest().first,
                screenOf(
                    Dumps.node(text = "Card 4111 1111", desc = "4111 1111", hint = "4111 1111"),
                    Dumps.node(text = "hunter2").replace("password=\"false\"", "password=\"true\""),
                    Dumps.node(text = "Visible"),
                    Dumps.node(text = "code 9876"),
                ),
            )
            // Named only after the capture.
            attached.eventRedactor.add(listOf("code (\\d+)"))
            val response = get(id)
            assertEquals(listOf("Card <redacted>", "<redacted>", "Visible", "code <redacted>"), response.screen.nodesList.map { it.text })
            val text = response.screen.toString()
            for (secret in listOf("4111", "hunter2", "9876")) assertFalse(secret in text, text)
            // The password field is found by something else than what it holds.
            assertEquals(listOf(false, true, true, false), response.screen.nodesList.map { it.hasSelector() })
        }

    @Test
    fun `the value that a password field draws while it says dots is masked`() =
        evidenceTest {
            val id = execute(wait, timedOut).evidence.afterEvidenceId
            val children = Dumps.node(text = "Password") + Dumps.node(text = "Milk") + Dumps.node(text = "Too weak")
            answer(
                nextRequest().first,
                screenOf(
                    Dumps.node(text = "••••", children = children).replaceFirst("password=\"false\"", "password=\"true\""),
                    Dumps.node(text = "Next"),
                ),
            )
            assertEquals(listOf("<redacted>", "Password", "<redacted>", "Too weak", "Next"), get(id).screen.nodesList.map { it.text })
        }

    @Test
    fun `a client captures for a failure of its own`() =
        evidenceTest(EvidenceRules.OFF) {
            val request =
                CaptureEvidenceRequest
                    .newBuilder()
                    .setClientConnectionId(connectionId)
                    .setAttachedDeviceId(attached.id)
                    .setImage(true)
                    .build()
            val id = evidence.captureEvidence(request).evidenceId
            val (requestId, sent) = nextRequest()
            assertEquals(0, sent.captureEvidence.afterRequestId)
            assertTrue(sent.captureEvidence.image)
            answer(requestId, screenOf())
            val seen = get(id).evidence
            assertEquals(EvidenceMoment.EVIDENCE_MOMENT_ON_REQUEST, seen.moment)
            assertFalse(seen.hasRequestId())
            assertFalse(seen.screen.hasAfterCommandMs())
            val stranger = request.toBuilder().setClientConnectionId(daemon.connectClient("other").id).build()
            assertEquals(Status.Code.PERMISSION_DENIED, assertFailsWith<StatusException> { evidence.captureEvidence(stranger) }.status.code)
        }

    @Test
    fun `a wait of the host names its screen in the failure and in the event log`() =
        evidenceTest {
            val status =
                assertFailsWith<StatusRuntimeException> {
                    attached.recorded<Unit>({ setApp(AppCall.newBuilder().setPackageName("app").setOperation("launch")) }) {
                        throw HostWaitTimeoutException("window", attached.deviceSession.serial, 30, 1, null)
                    }
                }
            val failure = checkNotNull(status.trailers?.get(FAILURE_TRAILER))
            assertEquals(FailureReason.FAILURE_REASON_HOST_WAIT_TIMEOUT, failure.reason)
            assertNotEquals("", failure.evidenceId)
            assertEquals(failure.evidenceId, attached.events.after(0).first.last().failure.evidenceId)
            answer(nextRequest().first, screenOf())
            assertTrue(get(failure.evidenceId).hasScreen())
        }
}
