package io.github.noamcohen48.tap.sdk

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.AttachRequest
import io.github.noamcohen48.tap.api.v1.AttachResponse
import io.github.noamcohen48.tap.api.v1.CaptureEvidenceRequest
import io.github.noamcohen48.tap.api.v1.CaptureEvidenceResponse
import io.github.noamcohen48.tap.api.v1.ClientConnectionServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.ConnectRequest
import io.github.noamcohen48.tap.api.v1.ConnectResponse
import io.github.noamcohen48.tap.api.v1.DetachRequest
import io.github.noamcohen48.tap.api.v1.DetachResponse
import io.github.noamcohen48.tap.api.v1.DeviceServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.DisconnectRequest
import io.github.noamcohen48.tap.api.v1.DisconnectResponse
import io.github.noamcohen48.tap.api.v1.ErrorCode as ErrorCodeProto
import io.github.noamcohen48.tap.api.v1.EvidenceMissingReason as MissingReasonProto
import io.github.noamcohen48.tap.api.v1.EvidenceMoment as MomentProto
import io.github.noamcohen48.tap.api.v1.EvidencePart as PartProto
import io.github.noamcohen48.tap.api.v1.EvidenceServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.EvidenceStatus as StatusProto
import io.github.noamcohen48.tap.api.v1.ExecuteRequest
import io.github.noamcohen48.tap.api.v1.ExecuteResponse
import io.github.noamcohen48.tap.api.v1.Failure
import io.github.noamcohen48.tap.api.v1.FailureReason as FailureReasonProto
import io.github.noamcohen48.tap.api.v1.GetEvidenceRequest
import io.github.noamcohen48.tap.api.v1.GetEvidenceResponse
import io.github.noamcohen48.tap.api.v1.Bounds as BoundsProto
import io.github.noamcohen48.tap.api.v1.HistoryEntry as HistoryEntryProto
import io.github.noamcohen48.tap.api.v1.HistoryServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.AppVersion as AppVersionProto
import io.github.noamcohen48.tap.api.v1.InputTarget as InputTargetProto
import io.github.noamcohen48.tap.api.v1.ReadHistoryRequest
import io.github.noamcohen48.tap.api.v1.ReadHistoryResponse
import io.github.noamcohen48.tap.api.v1.InfoRequest
import io.github.noamcohen48.tap.api.v1.InfoResponse
import io.github.noamcohen48.tap.api.v1.NodeFlag
import io.github.noamcohen48.tap.api.v1.ObserveRequest
import io.github.noamcohen48.tap.api.v1.ObserveResponse
import io.github.noamcohen48.tap.api.v1.Observing
import io.github.noamcohen48.tap.api.v1.TAP_API_COMPATIBILITY
import io.grpc.Metadata
import io.grpc.Status
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import io.github.noamcohen48.tap.api.v1.CommandEvidence as CommandEvidenceProto
import io.github.noamcohen48.tap.api.v1.Error as ErrorProto
import io.github.noamcohen48.tap.api.v1.EvidencePolicy as PolicyProto
import io.github.noamcohen48.tap.api.v1.EvidenceScreen as ScreenProto
import io.github.noamcohen48.tap.api.v1.ScreenEvidence as EvidenceProto
import io.github.noamcohen48.tap.api.v1.ScreenNode as NodeProto
import io.github.noamcohen48.tap.api.v1.SetEvidencePolicyRequest
import io.github.noamcohen48.tap.api.v1.SetEvidencePolicyResponse
import io.github.noamcohen48.tap.api.v1.Toast as ToastProto
import io.github.noamcohen48.tap.api.v1.ToastEvent

class EvidenceTest {
    private val attaches = CopyOnWriteArrayList<AttachRequest>()
    private val policies = CopyOnWriteArrayList<PolicyProto?>()
    private val asked = CopyOnWriteArrayList<CaptureEvidenceRequest>()
    private val stored = mutableMapOf<String, GetEvidenceResponse>()
    private var result: CommandResult = CommandResult.getDefaultInstance()
    private val changed = CopyOnWriteArrayList<SetEvidencePolicyRequest>()
    private var askFailure: Status? = null

    private val devices =
        object : DeviceServiceGrpcKt.DeviceServiceCoroutineImplBase() {
            override suspend fun attach(request: AttachRequest): AttachResponse {
                attaches += request
                return AttachResponse.newBuilder().setAttachedDeviceId("d1").setSerial(request.serial).setGeneration(3).build()
            }

            override suspend fun detach(request: DetachRequest): DetachResponse = DetachResponse.newBuilder().setClean(true).build()

            override suspend fun execute(request: ExecuteRequest): ExecuteResponse {
                policies += if (request.hasEvidence()) request.evidence else null
                return ExecuteResponse.newBuilder().setResult(result).build()
            }
        }

    private val evidence =
        object : EvidenceServiceGrpcKt.EvidenceServiceCoroutineImplBase() {
            override suspend fun captureEvidence(request: CaptureEvidenceRequest): CaptureEvidenceResponse {
                askFailure?.let { throw it.asException() }
                asked += request
                return CaptureEvidenceResponse.newBuilder().setEvidenceId("asked-${asked.size}").build()
            }

            override suspend fun setEvidencePolicy(request: SetEvidencePolicyRequest): SetEvidencePolicyResponse {
                changed += request
                return SetEvidencePolicyResponse.newBuilder().setPolicy(request.policy.toBuilder().setOnFailure(true)).build()
            }

            override suspend fun getEvidence(request: GetEvidenceRequest): GetEvidenceResponse =
                stored[request.evidenceId] ?: throw Status.NOT_FOUND.asException(
                    Metadata().apply {
                        put(FAILURE_TRAILER, Failure.newBuilder().setReason(FailureReasonProto.FAILURE_REASON_UNKNOWN_EVIDENCE).build())
                    },
                )
        }

    private val connections =
        object : ClientConnectionServiceGrpcKt.ClientConnectionServiceCoroutineImplBase() {
            override suspend fun connect(request: ConnectRequest): ConnectResponse =
                ConnectResponse.newBuilder().setClientConnectionId("c1").build()

            override fun observe(request: ObserveRequest) =
                flow {
                    emit(ObserveResponse.newBuilder().setObserving(Observing.newBuilder().setClientConnectionId("c1")).build())
                    awaitCancellation()
                }

            override suspend fun disconnect(request: DisconnectRequest): DisconnectResponse = DisconnectResponse.getDefaultInstance()

            override suspend fun info(request: InfoRequest): InfoResponse =
                InfoResponse.newBuilder().setApiCompatibility(TAP_API_COMPATIBILITY).build()
        }

    private fun withDevice(
        policy: EvidencePolicy = EvidencePolicy(),
        block: suspend (Device) -> Unit,
    ) = runBlocking {
        val name = InProcessServerBuilder.generateName()
        val server =
            InProcessServerBuilder.forName(name).directExecutor().addService(devices).addService(evidence).addService(connections).build().start()
        val channel = InProcessChannelBuilder.forName(name).directExecutor().build()
        try {
            TapClient(name, channel).connect("evidence").use { it.attach("phone", options = DeviceOptions(evidence = policy), block = block) }
        } finally {
            channel.shutdownNow()
            server.shutdownNow()
        }
    }

    private fun captured(change: EvidenceProto.Builder.() -> Unit = {}): GetEvidenceResponse {
        val part =
            PartProto
                .newBuilder()
                .setStatus(StatusProto.EVIDENCE_STATUS_CAPTURED)
                .setCapturedMonotonicNs(5)
                .setCapturedAtEpochMs(2500)
                .setAfterCommandMs(40)
        return GetEvidenceResponse
            .newBuilder()
            .setEvidence(
                EvidenceProto
                    .newBuilder()
                    .setEvidenceId("e1")
                    .setSerial("phone")
                    .setRequestId(9)
                    .setMoment(MomentProto.EVIDENCE_MOMENT_AFTER_FAILURE)
                    .setScreen(part)
                    .setImage(part)
                    .setImageWidth(20)
                    .setImageHeight(10)
                    .apply(change),
            ).setScreen(
                ScreenProto.newBuilder().setDisplayWidth(200).addNodes(
                    NodeProto.newBuilder().setText("Card declined").addFlags(NodeFlag.FLAG_ENABLED).setWeb(true),
                ).addToasts(ToastEvent.newBuilder().setToast(ToastProto.newBuilder().setText("Try again").setPackageName("com.shop"))),
            ).setJpeg(ByteString.copyFromUtf8("jpeg"))
            .build()
    }

    private fun failing(id: String?) {
        result =
            CommandResult
                .newBuilder()
                .setError(ErrorProto.newBuilder().setCode(ErrorCodeProto.ERR_NOT_FOUND))
                .setEvidence(CommandEvidenceProto.newBuilder().apply { if (id != null) setAfterEvidenceId(id) })
                .build()
    }

    @Test
    fun `a failed command leads to the screen it left`(
        @TempDir dir: Path,
    ) = withDevice { device ->
        failing("e1")
        stored["e1"] = captured()
        val failure = assertFailsWith<CommandException> { device.pressBack() }
        val evidence = device.evidence(IllegalStateException("checkout failed", failure))
        assertEquals(9, evidence.requestId)
        assertEquals(listOf(Toast("Try again", "com.shop")), evidence.screen?.toasts)
        assertEquals(EvidenceMoment.AFTER_FAILURE, evidence.moment)
        val node = evidence.screen!!.nodes.single()
        assertTrue(node.web)
        assertEquals("Card declined" to setOf(NodeState.ENABLED), node.text to node.states)
        assertEquals(40, evidence.screenPart.afterCommandMs)
        assertEquals(ImageFormat.JPEG, evidence.image!!.format)
        assertContentEquals("jpeg".encodeToByteArray(), evidence.image!!.bytes)
        val saved = evidence.saveTo(dir)
        assertEquals(listOf("phone.evidence.json", "phone.evidence.jpg"), saved.map { it.fileName.toString() })
        val json = Files.readString(saved.first())
        assertTrue("Card declined" in json && "FLAG_ENABLED" in json && "EVIDENCE_STATUS_CAPTURED" in json)
        assertFalse("\"jpeg\"" in json)
    }

    @Test
    fun `a missing picture says why and evidence that is not there is an error`() =
        withDevice { device ->
            val missing =
                PartProto
                    .newBuilder()
                    .setStatus(StatusProto.EVIDENCE_STATUS_MISSING)
                    .setReason(MissingReasonProto.EVIDENCE_MISSING_REASON_SECURE_WINDOW)
            stored["e1"] = captured { setImage(missing) }.toBuilder().clearJpeg().build()
            val evidence = device.evidence("e1")
            assertNull(evidence.image)
            assertEquals(EvidenceMissingReason.SECURE_WINDOW, evidence.imagePart.reason)
            assertNull(evidence.imagePart.capturedAt)
            failing(null)
            val failure = assertFailsWith<CommandException> { device.pressBack() }
            assertNull(failure.evidenceId)
            assertTrue("has no evidence" in assertFailsWith<TapException> { device.evidence(failure) }.message!!)
            assertEquals(FailureReason.UNKNOWN_EVIDENCE, assertFailsWith<ServerException> { device.evidence("old") }.reason)
        }

    @Test
    fun `the policy is set at attach and overridden in a block`() {
        withDevice { assertFalse(attaches.last().hasEvidence()) }
        withDevice(EvidencePolicy(image = false)) { device ->
            assertEquals(PolicyProto.newBuilder().setImage(false).build(), attaches.last().evidence)
            device.pressBack()
            withEvidencePolicy(onFailure = false) {
                device.pressBack()
                withEvidencePolicy(image = true) { device.pressBack() }
            }
            val off = PolicyProto.newBuilder().setOnFailure(false).build()
            assertEquals(listOf(null, off, off.toBuilder().setImage(true).build()), policies.toList())
        }
    }

    @Test
    fun `the screens around inputs are a policy that can change on a live device`() =
        withDevice { device ->
            val now = device.setEvidencePolicy(EvidencePolicy(beforeInput = true, settle = 1500.milliseconds, packages = listOf("com.shop")))
            val sent = changed.single()
            assertEquals("d1", sent.attachedDeviceId)
            assertEquals(PolicyProto.newBuilder().setBeforeInput(true).setSettleMs(1500).addPackages("com.shop").build(), sent.policy)
            assertEquals(EvidencePolicy(true, null, true, null, null, 1500.milliseconds, listOf("com.shop")), now)
            assertEquals(now, device.evidencePolicy)
            withEvidencePolicy(afterInput = true, afterWait = true, packages = listOf("com.pay")) { withEvidencePolicy(settle = Duration.ZERO) { device.pressBack() } }
            assertEquals(PolicyProto.newBuilder().setAfterInput(true).setAfterWait(true).setSettleMs(0).addPackages("com.pay").build(), policies.last())
            withEvidencePolicy(historyImage = true) { withEvidencePolicy(image = false) { device.pressBack() } }
            assertEquals(PolicyProto.newBuilder().setImage(false).setHistoryImage(true).build(), policies.last())
            assertEquals(true, device.setEvidencePolicy(EvidencePolicy(historyImage = true)).historyImage)
            assertFailsWith<IllegalArgumentException> { EvidencePolicy(settle = 6.seconds) }
        }

    @Test
    fun `history has the screens around inputs and exports them`(
        @TempDir dir: Path,
    ) {
        val before =
            captured {
                setMoment(MomentProto.EVIDENCE_MOMENT_BEFORE_INPUT).setCallSeq(4).setPackageName("com.shop").setImageSha256("ab")
                setTarget(InputTargetProto.newBuilder().addBounds(BoundsProto.newBuilder().setLeft(1).setTop(2).setRight(3).setBottom(4)).setTouchX(0).setTouchY(3))
                setAppVersion(AppVersionProto.newBuilder().setName("1.2").setCode(12))
            }
        val gone = EvidenceProto.newBuilder().setEvidenceId("gone").setSerial("phone").setMoment(MomentProto.EVIDENCE_MOMENT_CLOSING)
        stored["e1"] = before
        val history =
            object : HistoryServiceGrpcKt.HistoryServiceCoroutineImplBase() {
                override suspend fun readHistory(request: ReadHistoryRequest) =
                    ReadHistoryResponse
                        .newBuilder()
                        .addEntries(HistoryEntryProto.newBuilder().setSequence(7).setReceivedAtMs(1000).setEvidence(before.evidence))
                        .addEntries(HistoryEntryProto.newBuilder().setSequence(8).setReceivedAtMs(2000).setEvidence(gone))
                        .build()
            }
        val name = InProcessServerBuilder.generateName()
        val server = InProcessServerBuilder.forName(name).directExecutor().addService(history).addService(evidence).build().start()
        val channel = InProcessChannelBuilder.forName(name).directExecutor().build()
        try {
            runBlocking {
                val client = TapClient(name, channel)
                val page = client.history.read()
                val (first, last) = page.entries.map { (it.payload as HistoryPayload.Evidence).value }
                assertEquals("phone", page.entries.first().serial)
                assertEquals(EvidenceMoment.BEFORE_INPUT to 4L, first.moment to first.callSeq)
                assertEquals(InputTarget(listOf(Bounds(1, 2, 3, 4)), InputTarget.Point(0, 3)), first.target)
                assertEquals("com.shop" to "ab", first.packageName to first.imageSha256)
                assertEquals(AppVersion("1.2", 12) to null, first.appVersion to last.appVersion)
                assertEquals(EvidenceMoment.CLOSING to null, last.moment to last.callSeq)
                // The second screen is no longer kept at all: left out, not an error.
                assertEquals(
                    listOf("json", "jpg").map { "19700101T000001000Z-000007-phone-before_input.evidence.$it" },
                    client.history.saveEvidence(page, dir).map { it.fileName.toString() },
                )
            }
        } finally {
            channel.shutdownNow()
            server.shutdownNow()
        }
    }

    @Test
    fun `a wait the client polls asks for evidence and keeps its timeout`() =
        withDevice(EvidencePolicy(image = false)) { device ->
            suspend fun timeout() = assertFailsWith<WaitTimeoutException> { device.awaitUntil("the order", Duration.ZERO) { false } }
            assertEquals("asked-1", timeout().evidenceId)
            assertFalse(asked.single().image)
            withEvidencePolicy(onFailure = false) { assertNull(timeout().evidenceId) }
            device.awaitUntil("nothing", Duration.ZERO) { true }
            assertEquals(1, asked.size)
            askFailure = Status.NOT_FOUND.withDescription("device gone")
            val unanswered = timeout()
            assertNull(unanswered.evidenceId)
            assertTrue("device gone" in unanswered.evidenceMissing!!)
            assertTrue("device gone" in assertFailsWith<TapException> { device.evidence(unanswered) }.message!!)
        }

    @Test
    fun `a wait the server runs carries its evidence`() {
        val failure = Failure.newBuilder().setReason(FailureReasonProto.FAILURE_REASON_HOST_WAIT_TIMEOUT).setEvidenceId("e7").build()
        val status = Status.DEADLINE_EXCEEDED.asException(Metadata().apply { put(FAILURE_TRAILER, failure) })
        assertEquals("e7", (mapStatus(status.status, "phone", status) as WaitTimeoutException).evidenceId)
    }
}
