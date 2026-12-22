package io.github.noamcohen48.tap.junit5

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.AttachRequest
import io.github.noamcohen48.tap.api.v1.AttachResponse
import io.github.noamcohen48.tap.api.v1.Bounds
import io.github.noamcohen48.tap.api.v1.ClientConnectionServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.ConnectRequest
import io.github.noamcohen48.tap.api.v1.ConnectResponse
import io.github.noamcohen48.tap.api.v1.HistoryConnectionSource
import io.github.noamcohen48.tap.api.v1.DetachRequest
import io.github.noamcohen48.tap.api.v1.DetachResponse
import io.github.noamcohen48.tap.api.v1.DeviceInfoQuery
import io.github.noamcohen48.tap.api.v1.DeviceServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.DisconnectRequest
import io.github.noamcohen48.tap.api.v1.DisconnectResponse
import io.github.noamcohen48.tap.api.v1.Error
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.EvidenceMoment
import io.github.noamcohen48.tap.api.v1.EvidencePart
import io.github.noamcohen48.tap.api.v1.EvidenceScreen
import io.github.noamcohen48.tap.api.v1.EvidenceServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.EvidenceStatus
import io.github.noamcohen48.tap.api.v1.GetEvidenceRequest
import io.github.noamcohen48.tap.api.v1.GetEvidenceResponse
import io.github.noamcohen48.tap.api.v1.HistoryEntry
import io.github.noamcohen48.tap.api.v1.HistoryServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.HistorySource
import io.github.noamcohen48.tap.api.v1.InfoRequest
import io.github.noamcohen48.tap.api.v1.InfoResponse
import io.github.noamcohen48.tap.api.v1.InputTarget
import io.github.noamcohen48.tap.api.v1.ListHistorySourcesRequest
import io.github.noamcohen48.tap.api.v1.ListHistorySourcesResponse
import io.github.noamcohen48.tap.api.v1.LoggedEvent
import io.github.noamcohen48.tap.api.v1.ObserveRequest
import io.github.noamcohen48.tap.api.v1.ObserveResponse
import io.github.noamcohen48.tap.api.v1.Observing
import io.github.noamcohen48.tap.api.v1.HistoryPageInfo
import io.github.noamcohen48.tap.api.v1.ReadHistoryRequest
import io.github.noamcohen48.tap.api.v1.ReadHistoryResponse
import io.github.noamcohen48.tap.api.v1.ScreenEvidence
import io.github.noamcohen48.tap.api.v1.SetEvidencePolicyRequest
import io.github.noamcohen48.tap.api.v1.SetEvidencePolicyResponse
import io.github.noamcohen48.tap.api.v1.TAP_API_COMPATIBILITY
import io.github.noamcohen48.tap.api.v1.Tap
import io.github.noamcohen48.tap.api.v1.WaitVisible
import io.github.noamcohen48.tap.sdk.Device
import io.github.noamcohen48.tap.sdk.DeviceOptions
import io.github.noamcohen48.tap.sdk.EvidencePolicy
import io.github.noamcohen48.tap.sdk.TapClient
import io.github.noamcohen48.tap.sdk.TapException
import io.github.noamcohen48.tap.sdk.tapScope
import io.grpc.Status
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The visual report over a fake server: the steps of one test from the history, with their screens. */
class VisualReportTest {
    private val jpeg = "test image bytes".encodeToByteArray()
    private val policies = CopyOnWriteArrayList<Pair<Boolean, Boolean>>()
    private val history = CopyOnWriteArrayList<HistoryEntry>()
    private val stored = mutableMapOf<String, GetEvidenceResponse>()
    private var policyFailure: Status? = null

    @Test
    fun `a report holds the steps of its test with their screens`() =
        withDevice { device ->
            call(1) { command = tapCommand() }
            val report = VisualReport()
            report.start(listOf(device))
            call(2) { command = tapCommand() }
            screen("before", 2, EvidenceMoment.EVIDENCE_MOMENT_BEFORE_INPUT) {
                target = InputTarget.newBuilder().addBounds(Bounds.newBuilder().setLeft(20).setTop(40).setRight(60).setBottom(80)).setTouchX(40).setTouchY(60).build()
            }
            call(3) { command = Command.newBuilder().setDeviceInfo(DeviceInfoQuery.getDefaultInstance()).build() }
            call(4) {
                command = tapCommand()
                error = Error.newBuilder().setCode(ErrorCode.ERR_AMBIGUOUS).build()
            }
            screen("failed", 4, EvidenceMoment.EVIDENCE_MOMENT_AFTER_FAILURE)
            call(5) { command = Command.newBuilder().setWaitVisible(WaitVisible.getDefaultInstance()).build() }
            screen("waited", 5, EvidenceMoment.EVIDENCE_MOMENT_AFTER_WAIT)
            screen("closing", null, EvidenceMoment.EVIDENCE_MOMENT_CLOSING, expired = true)
            report.collect(listOf(device))

            assertEquals(listOf(true to true, false to false), policies)
            val (timeline, files) = unzip(assertNotNull(report.archive("<test>", "failed")))
            assertEquals(listOf("tap-visual/2", "<test>", "failed"), listOf("schema", "identity", "outcome").map { timeline.text(it) })
            val (tap, ambiguous, waited) = timeline.objects("steps") // The read of the device's info is no step.
            assertEquals("after_wait", waited.objects("frames").single().text("moment"))
            assertEquals(listOf("2", "4", "5"), listOf(tap, ambiguous, waited).map { it.text("seq") })
            assertEquals("tap", tap.text("operation"))
            assertEquals(JsonNull, tap["error"])
            val frame = tap.objects("frames").single()
            assertEquals("before_input", frame.text("moment"))
            assertEquals(200, frame.getValue("display").jsonObject.getValue("height").jsonPrimitive.int)
            assertEquals("20", frame.objects("targets").single().text("left"))
            assertEquals("40", frame.getValue("touch").jsonObject.text("x"))
            assertEquals("ERR_AMBIGUOUS", ambiguous.text("error"))
            assertEquals(false, ambiguous.getValue("ok").jsonPrimitive.boolean)
            assertEquals(JsonNull, ambiguous.objects("frames").single()["touch"])
            // Equal pictures are stored once; one the history no longer has is named without a path.
            assertEquals(setOf(frame.text("path")), files.keys)
            assertContentEquals(jpeg, files.values.single())
            assertEquals(JsonNull, timeline.objects("closing").single()["path"])
            assertNull(report.archive("<test>", "failed"))
        }

    @Test
    fun `a report keeps the newest steps and the policy of the device`() =
        withDevice(EvidencePolicy(beforeInput = true)) { device ->
            val report = VisualReport(limit = 2)
            report.start(listOf(device))
            repeat(3) { index ->
                call(index + 1L) { command = tapCommand() }
                screen("s$index", index + 1L, EvidenceMoment.EVIDENCE_MOMENT_BEFORE_INPUT)
            }
            report.collect(listOf(device))
            val (timeline, _) = unzip(assertNotNull(report.archive("test", "passed")))
            assertEquals("1", timeline.text("omitted_steps"))
            assertEquals(listOf("2", "3"), timeline.objects("steps").map { it.text("seq") })
            assertEquals(listOf(true to true, false to false, true to false), policies)
        }

    @Test
    fun `the steps of a lost device are still reported`() =
        withDevice { device ->
            val report = VisualReport()
            assertNull(report.archive("test", "passed"))
            report.start(listOf(device))
            call(1) { command = tapCommand() }
            screen("before", 1, EvidenceMoment.EVIDENCE_MOMENT_BEFORE_INPUT)
            policyFailure = Status.UNAVAILABLE
            assertFailsWith<TapException> { report.collect(listOf(device)) }
            val (timeline, _) = unzip(assertNotNull(report.archive("test", "failed")))
            assertEquals(1, timeline.objects("steps").size)
        }

    private fun tapCommand() = Command.newBuilder().setTap(Tap.getDefaultInstance()).build()

    private fun call(
        seq: Long,
        build: LoggedEvent.Builder.() -> Unit,
    ) = add { setCall(LoggedEvent.newBuilder().setSeq(seq).setSerial(SERIAL).apply(build)) }

    private fun screen(
        id: String,
        callSeq: Long?,
        moment: EvidenceMoment,
        expired: Boolean = false,
        build: ScreenEvidence.Builder.() -> Unit = {},
    ) {
        val captured = EvidencePart.newBuilder().setStatus(EvidenceStatus.EVIDENCE_STATUS_CAPTURED).build()
        val info =
            ScreenEvidence
                .newBuilder()
                .setEvidenceId(id)
                .setSerial(SERIAL)
                .setMoment(moment)
                .setScreen(captured)
                .setImage(captured)
                .setImageSha256("abc")
                .apply { callSeq?.let(::setCallSeq) }
                .apply(build)
                .build()
        if (!expired) {
            stored[id] =
                GetEvidenceResponse
                    .newBuilder()
                    .setEvidence(info)
                    .setScreen(EvidenceScreen.newBuilder().setDisplayWidth(100).setDisplayHeight(200))
                    .setJpeg(ByteString.copyFrom(jpeg))
                    .build()
        }
        add { setEvidence(info) }
    }

    private fun add(build: HistoryEntry.Builder.() -> Unit) {
        history += HistoryEntry.newBuilder().setSourceId("calls").setSequence(history.size + 1L).apply(build).build()
    }

    private fun withDevice(
        policy: EvidencePolicy = EvidencePolicy(),
        block: suspend (Device) -> Unit,
    ) {
        val name = InProcessServerBuilder.generateName()
        val server =
            InProcessServerBuilder.forName(name).directExecutor().addService(devices).addService(evidence).addService(historyService).addService(connections).build().start()
        val channel = InProcessChannelBuilder.forName(name).directExecutor().build()
        try {
            runBlocking {
                tapScope {
                    val connection = TapClient("inprocess:$name", channel).connect("visual")
                    try {
                        block(connection.attachDevice(SERIAL, options = DeviceOptions(evidence = policy)))
                    } finally {
                        connection.close()
                    }
                }
            }
        } finally {
            channel.shutdownNow()
            server.shutdownNow()
        }
    }

    private val historyService =
        object : HistoryServiceGrpcKt.HistoryServiceCoroutineImplBase() {
            override suspend fun listHistorySources(request: ListHistorySourcesRequest): ListHistorySourcesResponse =
                ListHistorySourcesResponse
                    .newBuilder()
                    .addSources(
                        HistorySource
                            .newBuilder()
                            .setId("calls")
                            .setLastSequence(history.size.toLong())
                            .setConnection(HistoryConnectionSource.newBuilder().setConnectionId("c1")),
                    ).build()

            /** Two entries a page, newest first. */
            override suspend fun readHistory(request: ReadHistoryRequest): ReadHistoryResponse {
                val skip = if (request.hasCursor()) request.cursor.toInt() else 0
                val rest = history.reversed().drop(skip)
                val page = HistoryPageInfo.newBuilder().apply { if (rest.size > 2) nextCursor = "${skip + 2}" }
                return ReadHistoryResponse.newBuilder().addAllEntries(rest.take(2)).setPage(page).build()
            }
        }

    private val evidence =
        object : EvidenceServiceGrpcKt.EvidenceServiceCoroutineImplBase() {
            override suspend fun setEvidencePolicy(request: SetEvidencePolicyRequest): SetEvidencePolicyResponse {
                policyFailure?.let { throw it.asException() }
                policies += request.policy.beforeInput to request.policy.afterWait
                return SetEvidencePolicyResponse.newBuilder().setPolicy(request.policy).build()
            }

            override suspend fun getEvidence(request: GetEvidenceRequest): GetEvidenceResponse =
                stored[request.evidenceId] ?: throw Status.NOT_FOUND.asException()
        }

    private val devices =
        object : DeviceServiceGrpcKt.DeviceServiceCoroutineImplBase() {
            override suspend fun attach(request: AttachRequest): AttachResponse =
                AttachResponse.newBuilder().setAttachedDeviceId("d1").setSerial(request.serial).setGeneration(1).build()

            override suspend fun detach(request: DetachRequest): DetachResponse = DetachResponse.newBuilder().setClean(true).build()
        }

    private val connections =
        object : ClientConnectionServiceGrpcKt.ClientConnectionServiceCoroutineImplBase() {
            override suspend fun connect(request: ConnectRequest): ConnectResponse = ConnectResponse.newBuilder().setClientConnectionId("c1").build()

            override fun observe(request: ObserveRequest) =
                flow {
                    emit(ObserveResponse.newBuilder().setObserving(Observing.newBuilder().setClientConnectionId("c1")).build())
                    awaitCancellation()
                }

            override suspend fun disconnect(request: DisconnectRequest): DisconnectResponse = DisconnectResponse.getDefaultInstance()

            override suspend fun info(request: InfoRequest): InfoResponse =
                InfoResponse.newBuilder().setApiCompatibility(TAP_API_COMPATIBILITY).build()
        }

    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content

    private fun JsonObject.objects(name: String) = getValue(name).jsonArray.map { it.jsonObject }

    private fun unzip(bytes: ByteArray): Pair<JsonObject, Map<String, ByteArray>> {
        val files =
            ZipInputStream(bytes.inputStream()).use { zip ->
                generateSequence { zip.nextEntry }.associate {
                    assertEquals(ZipEntry.STORED, it.method)
                    it.name to zip.readBytes()
                }
            }
        return Json.parseToJsonElement(files.getValue("timeline.json").decodeToString()).jsonObject to files - "timeline.json"
    }

    private companion object {
        const val SERIAL = "emulator-5554"
    }
}
