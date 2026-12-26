package io.github.noamcohen48.tap.daemon.appmap

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.AddToMapRequest
import io.github.noamcohen48.tap.api.v1.AppMap
import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.CompareMapsRequest
import io.github.noamcohen48.tap.api.v1.DeleteMapRequest
import io.github.noamcohen48.tap.api.v1.Done
import io.github.noamcohen48.tap.api.v1.EditMapRequest
import io.github.noamcohen48.tap.api.v1.EvidenceStatus
import io.github.noamcohen48.tap.api.v1.ExecuteRequest
import io.github.noamcohen48.tap.api.v1.ExportMapRequest
import io.github.noamcohen48.tap.api.v1.FailureReason
import io.github.noamcohen48.tap.api.v1.FindWayRequest
import io.github.noamcohen48.tap.api.v1.GetEvidenceRequest
import io.github.noamcohen48.tap.api.v1.GetMapPictureRequest
import io.github.noamcohen48.tap.api.v1.GetMapRequest
import io.github.noamcohen48.tap.api.v1.HideScreen
import io.github.noamcohen48.tap.api.v1.HistorySelection
import io.github.noamcohen48.tap.api.v1.ImportMapRequest
import io.github.noamcohen48.tap.api.v1.InputTarget
import io.github.noamcohen48.tap.api.v1.ListMapsRequest
import io.github.noamcohen48.tap.api.v1.LocateScreenRequest
import io.github.noamcohen48.tap.api.v1.LocateScreenResponse
import io.github.noamcohen48.tap.api.v1.MapSide
import io.github.noamcohen48.tap.api.v1.ScreenSnapshotRequest
import io.github.noamcohen48.tap.api.v1.SetEvidencePolicyRequest
import io.github.noamcohen48.tap.daemon.core.EvidenceRules
import io.github.noamcohen48.tap.daemon.grpc.AttachedHarness
import io.github.noamcohen48.tap.daemon.grpc.FAILURE_TRAILER
import io.github.noamcohen48.tap.daemon.snapshot.Dumps
import io.github.noamcohen48.tap.host.Adb
import io.github.noamcohen48.tap.host.AdbPackages
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.Responses
import io.github.noamcohen48.tap.protocol.Selectors
import io.github.noamcohen48.tap.protocol.stamped
import io.github.noamcohen48.tap.wire.v1.CapturedEvidence
import io.github.noamcohen48.tap.wire.v1.CapturedPart
import io.grpc.Status
import io.grpc.StatusException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** `AppMapService` on the history of a daemon with one attached device. */
class AppMapServiceTest {
    private suspend fun AttachedHarness.map(
        connectionId: String = this.connectionId,
        packageName: String = "",
    ): AppMap =
        maps
            .getMap(
                GetMapRequest
                    .newBuilder()
                    .setSelection(HistorySelection.newBuilder().addConnectionIds(connectionId))
                    .setPackageName(packageName)
                    .build(),
            ).map

    /** Compares the saved map `shop` with [version] of [selection], and expects these changes or that [refusal]. */
    private suspend fun AttachedHarness.compare(
        selection: HistorySelection,
        app: String = "",
        version: String = "",
        differs: List<String>? = null,
        refusal: Status.Code? = null,
    ) {
        val request =
            CompareMapsRequest
                .newBuilder()
                .setBefore(MapSide.newBuilder().setMapName("shop"))
                .setAfter(MapSide.newBuilder().setSelection(selection).setPackageName(app).setAppVersion(version))
                .build()
        if (refusal != null) {
            assertEquals(refusal, assertFailsWith<StatusException> { maps.compareMaps(request) }.status.code)
            return
        }
        val answer = maps.compareMaps(request)
        assertEquals(differs, answer.changesList.map { it.screenId })
        assertEquals(answer.map.lanesList.map { it.id }, answer.beforeLaneIdsList)
        assertEquals(answer.beforeLaneIdsList, answer.afterLaneIdsList)
    }

    private fun mapTest(
        rules: EvidenceRules = EvidenceRules.OFF,
        block: suspend AttachedHarness.() -> Unit,
    ): Unit = runBlocking { AttachedHarness.with(adb, evidence = rules) { block() } }

    private val adb =
        object : Adb("fake-adb") {
            override val packages =
                object : AdbPackages(this) {
                    override suspend fun appVersion(
                        serial: String,
                        packageName: String,
                    ) = "7.1" to 71L
                }
        }

    private fun dump(
        screen: String,
        app: String = APP,
    ): String =
        Dumps.wrap(
            Dumps.node("android.widget.TextView", text = screen, resourceId = "$app:id/${screen.lowercase()}_title").replace(Dumps.AUT, app),
        )

    /** A driver on which every tap shows the next of [screens]. */
    private suspend fun AttachedHarness.serve(screens: List<String>) {
        var at = 0
        while (at >= 0) {
            currentCoroutineContext().ensureActive()
            val (frame, request) = runCatching { driver.nextRequest(300) }.getOrNull() ?: if (at == screens.lastIndex) return else continue
            if (request.hasCommand() && request.command.hasDumpHierarchy()) {
                respond(frame.requestId, CommandResult.newBuilder().setText(screens[at]))
                continue
            }
            if (!request.hasCaptureEvidence()) {
                val target = InputTarget.newBuilder().addBounds(bounds(1, 2, 3, 4)).setTouchX(2).setTouchY(3)
                at++
                respond(frame.requestId, CommandResult.newBuilder().setDone(Done.getDefaultInstance()).setInputTarget(target))
                continue
            }
            val part = CapturedPart.newBuilder().setStatus(EvidenceStatus.EVIDENCE_STATUS_CAPTURED)
            val evidence =
                CapturedEvidence
                    .newBuilder()
                    .setScreen(part)
                    .setHierarchyXml(screens[at])
                    .setImage(part)
                    .setJpeg(ByteString.copyFromUtf8("picture $at"))
                    .setImageWidth(4)
                    .setImageHeight(8)
            val done = Responses.done().stamped(durationMs = 1, requestId = frame.requestId, generation = 3)
            driver.respond(frame.requestId, done.toBuilder().setEvidence(evidence).build())
        }
    }

    private suspend fun AttachedHarness.tap(text: String) =
        devices.execute(
            ExecuteRequest
                .newBuilder()
                .setClientConnectionId(connectionId)
                .setAttachedDeviceId(attached.id)
                .setCommand(Commands.tap(Selectors.text(text)))
                .build(),
        )

    @Test
    fun `a session that kept its screens is drawn as a map`() =
        mapTest(EvidenceRules.DEFAULT.copy(beforeInput = true, packages = setOf(APP))) {
            val screens = listOf(dump("Home"), dump("Cart"), dump("Tabs", app = "com.android.chrome"), dump("Paid"))
            coroutineScope {
                launch(Dispatchers.IO) { serve(screens) }
                listOf("Open cart", "Terms", "Close").forEach { tap(it) }
                // Capture ends: the screen the last tap led to is kept too.
                evidence.setEvidencePolicy(
                    SetEvidencePolicyRequest
                        .newBuilder()
                        .setClientConnectionId(connectionId)
                        .setAttachedDeviceId(attached.id)
                        .build(),
                )
                withTimeout(5_000) { while (map(packageName = APP).screensCount < 3) delay(10) }
            }
            val map = map()
            assertEquals(APP, map.packageName)
            assertEquals(listOf("Home", "Cart", "Paid"), map.screensList.map { it.name })
            val names = map.screensList.associate { it.id to it.name }
            assertEquals(
                listOf("Home -text=\"Open cart\"-> Cart", "Cart -text=\"Terms\"-> Paid"),
                map.arrowsList.map { "${names[it.fromScreenId]} -${it.action.target}-> ${names[it.toScreenId]}" },
            )
            assertEquals("com.android.chrome", map.arrowsList.last().throughPackage)
            assertEquals(listOf("com.android.chrome"), map.screensList[1].exitsList.map { it.packageName })
            val visit = map.lanesList.single().visitsList.first()
            assertEquals(bounds(1, 2, 3, 4), visit.target)
            assertEquals(listOf(2, 3), listOf(visit.touchX, visit.touchY))
            assertTrue(map.issuesList.isEmpty(), map.toString())
            val picture = evidence.getEvidence(GetEvidenceRequest.newBuilder().setEvidenceId(visit.evidenceId).build())
            assertEquals("picture 0", picture.jpeg.toStringUtf8())
            assertEquals(map, map(), "the same history gives the same map")

            assertEquals("7.1", map.lanesList.single().appVersion.name)
            val selection = HistorySelection.newBuilder().addConnectionIds(connectionId).build()
            val added = maps.addToMap(AddToMapRequest.newBuilder().setMapName("shop").setSelection(selection).build())
            assertEquals(listOf(3, 3), listOf(added.addedVisits, added.map.visits))
            val saved = maps.getMap(GetMapRequest.newBuilder().setMapName("shop").build()).map
            assertEquals(map.toBuilder().setName("shop").build(), saved)
            val kept = maps.getMapPicture(GetMapPictureRequest.newBuilder().setMapName("shop").setEvidenceId(visit.evidenceId).build())
            assertEquals("picture 0", kept.jpeg.toStringUtf8())

            compare(selection, version = "71", differs = emptyList())
            compare(HistorySelection.newBuilder().addConnectionIds("nobody").build(), refusal = Status.Code.FAILED_PRECONDITION)
            compare(selection, version = "8.0", refusal = Status.Code.FAILED_PRECONDITION)
            compare(selection, app = "com.other", refusal = Status.Code.INVALID_ARGUMENT)

            val paid = FindWayRequest.newBuilder().setMapName("shop").setToScreenId(map.screensList.last().id)
            assertFalse(maps.findWay(paid.build()).found, "the session did not launch the app")
            val way = maps.findWay(paid.setFromScreenId(map.screensList.first().id).build())
            assertEquals(listOf("text=\"Open cart\"", "text=\"Terms\""), way.stepsList.map { it.arrow.action.target })
            assertEquals(way, maps.findWay(paid.clearMapName().setSelection(selection).build()))
            for ((wrong, code) in listOf("" to Status.Code.INVALID_ARGUMENT, "s99" to Status.Code.NOT_FOUND)) {
                assertEquals(code, assertFailsWith<StatusException> { maps.findWay(paid.setToScreenId(wrong).build()) }.status.code)
            }

            val name = ImportMapRequest.newBuilder().setMapName("copy").build()
            val file = maps.exportMap(ExportMapRequest.newBuilder().setMapName("shop").build()).toList()
            val chunks = file.map { ImportMapRequest.newBuilder().setChunk(it.chunk).build() }
            assertEquals(3, maps.importMap((listOf(name) + chunks).asFlow()).map.visits)
            val taken = assertFailsWith<StatusException> { maps.importMap((listOf(name) + chunks).asFlow()) }
            assertEquals(Status.Code.ALREADY_EXISTS, taken.status.code)
            assertEquals(FailureReason.FAILURE_REASON_APP_MAP, taken.trailers?.get(FAILURE_TRAILER)?.reason)
            val edit = EditMapRequest.newBuilder().setMapName("copy").setHide(HideScreen.newBuilder().setScreenId("s1"))
            assertEquals("Hid “Home”", maps.editMap(edit.build()).map.editsList.single().summary)
            maps.deleteMap(DeleteMapRequest.newBuilder().setMapName("shop").build())
            assertEquals(listOf("copy"), maps.listMaps(ListMapsRequest.getDefaultInstance()).mapsList.map { it.name })
            val gone = assertFailsWith<StatusException> { maps.getMap(GetMapRequest.newBuilder().setMapName("shop").build()) }
            assertEquals(Status.Code.NOT_FOUND, gone.status.code)
        }

    @Test
    fun `the device's latest snapshot is found on the map of the session that is running`() =
        mapTest(EvidenceRules.DEFAULT.copy(beforeInput = true, packages = setOf(APP))) {
            val screens = listOf(dump("Home"), dump("Cart"), dump("Home"), dump("Tabs", app = "com.android.chrome"))
            val sessions = HistorySelection.newBuilder().addConnectionIds(connectionId).build()

            fun locate(snapshotId: Long): LocateScreenRequest.Builder =
                LocateScreenRequest
                    .newBuilder()
                    .setClientConnectionId(connectionId)
                    .setAttachedDeviceId(attached.id)
                    .setSnapshotId(snapshotId)

            suspend fun located(): LocateScreenResponse {
                val snapshot = ScreenSnapshotRequest.newBuilder().setClientConnectionId(connectionId).setAttachedDeviceId(attached.id)
                return maps.locateScreen(locate(devices.screenSnapshot(snapshot.build()).snapshotId).setSelection(sessions).setPackageName(APP).build())
            }

            suspend fun step(text: String): Pair<String, Boolean> = located().let { it.screenId to it.known }.also { tap(text) }
            coroutineScope {
                launch(Dispatchers.IO) { serve(screens) }
                assertEquals("s1" to false, step("Open cart"))
                assertEquals("s2" to false, step("Back"))
                assertEquals("s1" to true, step("Terms"))
                val outside = located()
                assertEquals(listOf("", "com.android.chrome"), listOf(outside.screenId, outside.otherPackage))
            }
            val request = maps.addToMap(AddToMapRequest.newBuilder().setMapName("shop").setSelection(sessions).build())
            assertEquals(3, request.addedVisits)
            assertEquals("", maps.locateScreen(locate(4).setMapName("shop").build()).screenId)
            val old = assertFailsWith<StatusException> { maps.locateScreen(locate(3).setMapName("shop").build()) }
            assertEquals(Status.Code.FAILED_PRECONDITION, old.status.code)
        }

    @Test
    fun `a session run without keeping screens says so instead of drawing an empty app`() =
        mapTest {
            execute(Commands.tap(Selectors.text("Pay")), CommandResult.newBuilder().setDone(Done.getDefaultInstance()))
            val map = map(packageName = APP)
            assertEquals(0, map.screensCount)
            assertTrue(map.issuesList.any { "without keeping screens" in it.message }, map.toString())
            assertTrue(map("nobody").packageName.isEmpty())
        }

    @Test
    fun `a selection history refuses is INVALID_ARGUMENT`() =
        mapTest {
            val failure = assertFailsWith<StatusException> { map("") }
            assertEquals(Status.Code.INVALID_ARGUMENT, failure.status.code)
        }
}
