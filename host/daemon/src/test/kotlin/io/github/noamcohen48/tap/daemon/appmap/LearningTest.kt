package io.github.noamcohen48.tap.daemon.appmap

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.AppMap
import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.DeleteMapRequest
import io.github.noamcohen48.tap.api.v1.Done
import io.github.noamcohen48.tap.api.v1.EvidenceMissingReason
import io.github.noamcohen48.tap.api.v1.EvidencePolicy
import io.github.noamcohen48.tap.api.v1.EvidenceStatus
import io.github.noamcohen48.tap.api.v1.ExecuteRequest
import io.github.noamcohen48.tap.api.v1.GetMapPictureRequest
import io.github.noamcohen48.tap.api.v1.GetMapRequest
import io.github.noamcohen48.tap.api.v1.HistorySelection
import io.github.noamcohen48.tap.api.v1.InputTarget
import io.github.noamcohen48.tap.api.v1.LearnedApp
import io.github.noamcohen48.tap.api.v1.ListLearningRequest
import io.github.noamcohen48.tap.api.v1.ListMapsRequest
import io.github.noamcohen48.tap.api.v1.ReadHistoryRequest
import io.github.noamcohen48.tap.api.v1.ScreenEvidence
import io.github.noamcohen48.tap.api.v1.SetEvidencePolicyRequest
import io.github.noamcohen48.tap.api.v1.SetLearningRequest
import io.github.noamcohen48.tap.daemon.core.DaemonConfig
import io.github.noamcohen48.tap.daemon.core.EvidenceRules
import io.github.noamcohen48.tap.daemon.core.TapDaemon
import io.github.noamcohen48.tap.daemon.grpc.AttachedHarness
import io.github.noamcohen48.tap.daemon.grpc.toEntry
import io.github.noamcohen48.tap.daemon.snapshot.Dumps
import io.github.noamcohen48.tap.host.Adb
import io.github.noamcohen48.tap.host.AdbPackages
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.Responses
import io.github.noamcohen48.tap.protocol.Selectors
import io.github.noamcohen48.tap.protocol.stamped
import io.github.noamcohen48.tap.wire.v1.CaptureEvidence
import io.github.noamcohen48.tap.wire.v1.CapturedEvidence
import io.github.noamcohen48.tap.wire.v1.CapturedPart
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** An app that is learned while a client uses it (`AppMapService.SetLearning`), through a whole daemon. */
class LearningTest {
    private val fast = AppLearner.Timing(settleMs = 1, rest = 0)

    private class Device : Adb("fake-adb") {
        override val packages =
            object : AdbPackages(this) {
                override suspend fun appVersion(
                    serial: String,
                    packageName: String,
                ) = "7.1" to 71L
            }
    }

    /** A phone on which a tap on a screen's name leads to it. */
    private class Phone(
        val harness: AttachedHarness,
    ) {
        val captures = CopyOnWriteArrayList<CaptureEvidence>()

        @Volatile var stopped = false

        @Volatile var app = APP

        @Volatile private var screen = "Home"

        fun serve() {
            while (!stopped) {
                val (frame, request) = runCatching { harness.driver.nextRequest(50) }.getOrNull() ?: continue
                if (request.hasCaptureEvidence()) {
                    captures += request.captureEvidence
                    val done = Responses.done().stamped(durationMs = 1, requestId = frame.requestId, generation = 3)
                    harness.driver.respond(frame.requestId, done.toBuilder().setEvidence(capture(request.captureEvidence)).build())
                } else {
                    if (request.command.hasTap()) screen = Regex("\"([^\"]*)\"").find(request.command.tap.toString())!!.groupValues[1]
                    val target = InputTarget.newBuilder().addBounds(bounds(1, 2, 3, 4))
                    harness.respond(frame.requestId, CommandResult.newBuilder().setDone(Done.getDefaultInstance()).setInputTarget(target))
                }
            }
        }

        private fun capture(asked: CaptureEvidence): CapturedEvidence {
            if (asked.packagesCount > 0 && app !in asked.packagesList) {
                val other =
                    CapturedPart
                        .newBuilder()
                        .setStatus(EvidenceStatus.EVIDENCE_STATUS_MISSING)
                        .setReason(EvidenceMissingReason.EVIDENCE_MISSING_REASON_OTHER_APP)
                return CapturedEvidence.newBuilder().setScreen(other).setImage(other).setPackageName(app).build()
            }
            val part = CapturedPart.newBuilder().setStatus(EvidenceStatus.EVIDENCE_STATUS_CAPTURED)
            val dump = Dumps.wrap(Dumps.node("android.widget.TextView", text = screen, resourceId = "$app:id/${screen.lowercase()}_title").replace(Dumps.AUT, app))
            val captured = CapturedEvidence.newBuilder().setScreen(part).setHierarchyXml(dump)
            if (!asked.image) return captured.setImage(CapturedPart.newBuilder().setStatus(EvidenceStatus.EVIDENCE_STATUS_OFF)).build()
            return captured
                .setImage(part)
                .setJpeg(ByteString.copyFromUtf8("picture of $screen"))
                .setImageWidth(4)
                .setImageHeight(8)
                .build()
        }

        suspend fun tap(to: String): CommandResult =
            harness.devices
                .execute(
                    ExecuteRequest
                        .newBuilder()
                        .setClientConnectionId(harness.connectionId)
                        .setAttachedDeviceId(harness.attached.id)
                        .setCommand(Commands.tap(Selectors.text(to)))
                        .build(),
                ).result

        suspend fun learn(set: SetLearningRequest.Builder.() -> Unit = {}) {
            harness.maps.setLearning(SetLearningRequest.newBuilder().setPackageName(APP).setOn(true).apply(set).build())
        }

        suspend fun learned(): List<LearnedApp> = harness.maps.listLearning(ListLearningRequest.getDefaultInstance()).appsList

        suspend fun maps(): List<String> = harness.maps.listMaps(ListMapsRequest.getDefaultInstance()).mapsList.map { it.name }

        suspend fun map(name: String = APP): AppMap = harness.maps.getMap(GetMapRequest.newBuilder().setMapName(name).build()).map

        /** The map once it has [screens]. */
        suspend fun mapOf(vararg screens: String): AppMap {
            withTimeout(10_000) { while (maps().isEmpty() || map().screensCount < screens.size) delay(10) }
            return map().also { map -> assertEquals(screens.toList(), map.screensList.map { it.name }) }
        }

        suspend fun detach() = harness.daemon.detachDevice(harness.attached.id, harness.connectionId)

        suspend fun policy(policy: EvidencePolicy.Builder) {
            val request = SetEvidencePolicyRequest.newBuilder().setClientConnectionId(harness.connectionId).setAttachedDeviceId(harness.attached.id)
            harness.evidence.setEvidencePolicy(request.setPolicy(policy).build())
        }

        suspend fun kept(learning: Boolean = true): List<ScreenEvidence> {
            val selection = HistorySelection.newBuilder().addConnectionIds(harness.connectionId)
            return harness.history
                .readHistory(ReadHistoryRequest.newBuilder().setSelection(selection).setIncludeLearning(learning).build())
                .entriesList
                .filter { it.hasEvidence() }
                .map { it.evidence }
        }

        suspend fun entry() =
            harness.daemon
                .connections()
                .single()
                .toEntry()
                .attachedDevicesList
                .single()
    }

    private fun phoneTest(
        rules: EvidenceRules = EvidenceRules.DEFAULT,
        learn: Boolean = true,
        timing: AppLearner.Timing = fast,
        stateDir: Path = createTempDirectory("tap-learning"),
        block: suspend Phone.() -> Unit,
    ): Unit =
        runBlocking {
            AttachedHarness.with(Device(), evidence = rules, learn = learn, learning = timing, stateDir = stateDir) {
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

    @Test
    fun `nothing is read or kept until an app is switched on`() =
        phoneTest {
            tap("Cart")
            detach()
            delay(200)
            assertEquals(emptyList(), captures)
            assertEquals(emptyList(), learned())
            assertEquals(emptyList(), maps())
        }

    @Test
    fun `a session goes into the map when its device is detached, and the client hears nothing of it`() =
        phoneTest {
            val without = tap("Home")
            learn()
            val with = tap("Cart")
            tap("Paid")
            assertFalse(with.evidence.hasBeforeEvidenceId())
            assertEquals(2, kept().count { it.learningOnly })
            assertEquals(emptyList(), kept(learning = false))
            assertEquals(without.evidence.inputOutcome, with.evidence.inputOutcome)
            assertEquals(EvidenceRules.DEFAULT.toPolicy(), entry().evidence)
            assertEquals(listOf(APP), entry().learnedPackagesList)
            assertTrue(captures.all { it.packagesList == listOf(APP) && it.image })
            detach()
            val map = mapOf("Home", "Cart", "Paid")
            assertEquals(2, map.arrowsCount)
            assertTrue(map.lanesList.single().learned)
            assertEquals("7.1", map.lanesList.single().appVersion.name)
            val visit = map.lanesList.single().visitsList[1]
            val picture = GetMapPictureRequest.newBuilder().setMapName(APP).setEvidenceId(visit.evidenceId).build()
            assertEquals("picture of Cart", harness.maps.getMapPicture(picture).jpeg.toStringUtf8())
            assertEquals(3, learned().single().visits)
        }

    @Test
    fun `screens of an app the client's rules leave out are kept for learning only`() =
        phoneTest(rules = EvidenceRules.DEFAULT.copy(packages = setOf("com.other"))) {
            learn()
            tap("Cart")
            detach()
            assertTrue(kept().isNotEmpty())
            assertEquals(emptyList(), kept(learning = false))
        }

    @Test
    fun `a session whose client is gone goes into the map too`() =
        phoneTest {
            learn()
            tap("Cart")
            harness.daemon.disconnectClient(harness.connectionId, "the client is gone")
            mapOf("Home", "Cart")
        }

    @Test
    fun `a long session is on the map while it runs`() =
        phoneTest(timing = AppLearner.Timing(everyMs = 20, settleMs = 1, rest = 0)) {
            learn()
            tap("Cart")
            mapOf("Home")
            tap("Paid")
            mapOf("Home", "Cart")
        }

    @Test
    fun `a stopping daemon adds what is left`() {
        val stateDir = createTempDirectory("tap-learning")
        phoneTest(timing = AppLearner.Timing(settleMs = 600_000), stateDir = stateDir) {
            learn { mapName = "shop" }
            tap("Cart")
            // A stopping daemon asks the phone for no last screen.
            tap("Paid")
            assertEquals(emptyList(), maps())
        }
        runBlocking {
            val next = TapDaemon(DaemonConfig(adb = Device(), stateDir = stateDir, driver = null, log = {}))
            assertEquals(listOf("Home", "Cart"), next.savedMaps.map("shop").screensList.map { it.name })
            assertEquals(listOf(APP), next.learner.list().map { it.packageName })
            next.close(1_000)
        }
    }

    @Test
    fun `an attachment that does not want to be learned is not`() =
        phoneTest(learn = false) {
            learn()
            tap("Cart")
            assertEquals(emptyList(), entry().learnedPackagesList)
            assertFalse(entry().learn)
            detach()
            delay(200)
            assertEquals(emptyList(), captures)
            assertEquals(emptyList(), maps())
        }

    @Test
    fun `another app costs one question and leaves only its name`() =
        phoneTest {
            learn()
            tap("Cart")
            app = "com.other"
            tap("Mail")
            app = APP
            tap("Paid")
            detach()
            val map = mapOf("Home", "Mail", "Paid")
            assertEquals(listOf("com.other"), map.screensList.flatMap { it.exitsList }.map { it.packageName })
            assertEquals("com.other", map.arrowsList.first().throughPackage)
        }

    @Test
    fun `structure alone is learned without pictures`() =
        phoneTest {
            learn { pictures = false }
            tap("Cart")
            detach()
            mapOf("Home", "Cart")
            assertTrue(captures.none { it.image })
            assertTrue(kept().all { it.imageSha256.isEmpty() })
        }

    @Test
    fun `the client's own screens and the learned ones are switched on and off apart`() =
        phoneTest(rules = EvidenceRules.DEFAULT.copy(beforeInput = true, packages = setOf("com.mine"))) {
            learn { pictures = false }
            app = "com.mine"
            assertTrue(tap("One").evidence.hasBeforeEvidenceId())
            app = APP
            tap("Two")
            assertEquals(listOf("com.mine", APP).toSet(), captures.last().packagesList.toSet())
            policy(EvidencePolicy.newBuilder())
            assertFalse(tap("Three").evidence.hasBeforeEvidenceId())
            // Before each input, and where the client's own ended.
            val (one, two) = kept()
            assertTrue(one.imageSha256.isNotEmpty(), "the client wanted this one")
            assertTrue(two.imageSha256.isEmpty(), "nobody wanted the picture of the learned app")
            assertTrue(kept().all { it.learnedPackagesList == listOf(APP) })
            val reads = captures.size

            learn { on = false }
            tap("Four")
            assertEquals(reads, captures.size)
            policy(EvidencePolicy.newBuilder().setBeforeInput(true))
            tap("Five")
            assertEquals(reads + 1, captures.size)
            assertEquals(emptyList(), kept().last().learnedPackagesList)
        }

    @Test
    fun `a learner that cannot work changes no call`() {
        val stateDir = createTempDirectory("tap-learning")
        // The place of the maps is taken by a file.
        Files.createFile(stateDir.resolve("app-maps"))
        phoneTest(stateDir = stateDir) {
            harness.daemon.learner.apps.put(
                io.github.noamcohen48.tap.daemon.storage.StoredLearnedApp
                    .newBuilder()
                    .setPackageName(APP)
                    .setMapName(APP)
                    .setPictures(true)
                    .build(),
            )
            assertFalse(tap("Cart").hasError())
            detach()
            withTimeout(10_000) {
                while (harness.daemon.learner.apps
                        .find(APP)!!
                        .stopped
                        .isEmpty()
                ) {
                    delay(10)
                }
            }
        }
    }

    @Test
    fun `deleting the map switches its learning off`() =
        phoneTest {
            learn()
            tap("Cart")
            detach()
            mapOf("Home", "Cart")
            harness.maps.deleteMap(DeleteMapRequest.newBuilder().setMapName(APP).build())
            harness.daemon.learner.pass()
            assertEquals(emptyList(), maps())
            assertEquals(emptyList(), learned())
            assertNull(harness.daemon.learner.apps.find(APP))
        }
}
