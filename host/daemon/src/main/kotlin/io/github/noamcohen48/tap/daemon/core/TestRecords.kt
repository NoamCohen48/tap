package io.github.noamcohen48.tap.daemon.core

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.EvidenceMoment
import io.github.noamcohen48.tap.api.v1.EvidenceStatus
import io.github.noamcohen48.tap.api.v1.GetEvidenceResponse
import io.github.noamcohen48.tap.api.v1.HistoryEntry
import io.github.noamcohen48.tap.api.v1.HistoryIssueKind
import io.github.noamcohen48.tap.api.v1.HistoryLogFilter
import io.github.noamcohen48.tap.api.v1.HistorySelection
import io.github.noamcohen48.tap.api.v1.LoggedEvent
import io.github.noamcohen48.tap.api.v1.ReadHistoryRequest
import io.github.noamcohen48.tap.api.v1.ReadHistoryResponse
import io.github.noamcohen48.tap.api.v1.SaveTestRequest
import io.github.noamcohen48.tap.api.v1.ScreenEvidence
import io.github.noamcohen48.tap.api.v1.TestDevice
import io.github.noamcohen48.tap.api.v1.TestFailure
import io.github.noamcohen48.tap.api.v1.TestOutcome
import io.github.noamcohen48.tap.api.v1.TestPicture
import io.github.noamcohen48.tap.api.v1.TestRecord
import io.github.noamcohen48.tap.daemon.grpc.DAEMON_VERSION
import io.github.noamcohen48.tap.host.Adb
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Everything the history has of a test that ended, as the file of `TestService.SaveTest` holds it.
 * [record] gathers it whole, except for pictures: [fit] adds those the file has room for.
 */
internal class TestRecords(
    private val evidence: EvidenceStore,
    private val read: suspend (ReadHistoryRequest) -> ReadHistoryResponse,
    private val adb: Adb,
) {
    /** [request] on top of what is known of [test]: a runner knows more of the end than the server does. */
    suspend fun record(
        test: EndedTest,
        request: SaveTestRequest,
    ): TestRecord.Builder {
        evidence.catchUp(test.connectionId, EvidenceStore.DETACH_WAIT_MS)
        val omitted = LinkedHashSet<String>()
        val calls = mutableListOf<LoggedEvent>()
        val screens = mutableListOf<ScreenEvidence>()
        val deaths = mutableListOf<HistoryEntry>()
        read(test, test.endedAtMs + CLOSING_MS, null) { page ->
            page.issuesList.mapTo(omitted) { it.message }
            for (entry in page.entriesList) {
                when {
                    entry.hasCall() -> if (entry.call.testAttemptId == test.id) calls += entry.call
                    entry.hasEvidence() -> if (entry.evidence.attachedDeviceId in test.deviceIds && entry.receivedAtMs >= test.startedAtMs) screens += entry.evidence
                    entry.hasDeath() || entry.hasGap() -> if (entry.receivedAtMs in test.startedAtMs..test.endedAtMs) deaths += entry
                }
            }
            true
        }
        calls.sortBy { it.seq }
        val record =
            TestRecord
                .newBuilder()
                .setTestAttemptId(test.id)
                .setTest(test.test)
                .setStartedAtEpochMs(test.startedAtMs)
                .setDurationMs(test.endedAtMs - test.startedAtMs)
                .addAllDevices(test.serials.distinct().map { device(it) })
                .addAllCalls(calls)
                .setTapVersion(DAEMON_VERSION)
                .setSavedAtEpochMs(System.currentTimeMillis())
        ending(record, test, request)
        for (screen in ofTest(screens, calls, test)) record.addScreens(content(screen))
        log(record, test, calls, deaths, omitted)
        if (record.screensCount == 0 && calls.isNotEmpty()) omitted += "No screens were kept during this test"
        return record.addAllOmitted(omitted)
    }

    private fun ending(
        record: TestRecord.Builder,
        test: EndedTest,
        request: SaveTestRequest,
    ) {
        record.outcome = if (request.outcome == TestOutcome.TEST_OUTCOME_UNSPECIFIED) test.outcome else request.outcome
        val failure: TestFailure? =
            when {
                request.hasFailure() -> request.failure
                record.outcome == TestOutcome.TEST_OUTCOME_PASSED -> null
                else -> test.failure
            }
        failure?.let { record.failure = it.toBuilder().setMessage(test.redact(it.message)).build() }
        record.failureText = test.redact(request.failureText.takeLast(MAX_FAILURE_CHARS))
        request.sourcesList.forEach { record.addSources(it.toBuilder().setText(test.redact(it.text))) }
    }

    private suspend fun device(serial: String): TestDevice {
        val device = TestDevice.newBuilder().setSerial(serial)
        try {
            withTimeoutOrNull(DEVICE_MS) { adb.deviceProperties(serial) }?.let {
                device.setManufacturer(it.manufacturer).setModel(it.model).setApiLevel(it.apiLevel)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Gone since: the serial must do.
        }
        return device.build()
    }

    /** The screens read for [calls], the ones the test asked for and the last one of each device. */
    private fun ofTest(
        screens: List<ScreenEvidence>,
        calls: List<LoggedEvent>,
        test: EndedTest,
    ): List<ScreenEvidence> {
        val seqs = calls.mapTo(HashSet()) { it.seq }
        val closed = HashSet<String>()
        return screens.filter {
            when {
                it.hasCallSeq() -> it.callSeq in seqs
                it.moment == EvidenceMoment.EVIDENCE_MOMENT_CLOSING -> closed.add(it.attachedDeviceId)
                else -> maxOf(it.screen.capturedAtEpochMs, it.image.capturedAtEpochMs) <= test.endedAtMs
            }
        }
    }

    /** The screen's elements; its picture stays behind until [fit]. */
    private suspend fun content(screen: ScreenEvidence): GetEvidenceResponse {
        val kept =
            try {
                evidence.get(screen.evidenceId)
            } catch (_: UnknownEvidenceException) {
                null
            }
        return GetEvidenceResponse
            .newBuilder()
            .setEvidence(screen)
            // What memory still has may say more than this test's history was allowed to keep.
            .apply { if (screen.screen.status == EvidenceStatus.EVIDENCE_STATUS_CAPTURED && kept?.hasScreen() == true) setScreen(kept.screen) }
            .build()
    }

    private suspend fun log(
        record: TestRecord.Builder,
        test: EndedTest,
        calls: List<LoggedEvent>,
        deaths: List<HistoryEntry>,
        omitted: MutableSet<String>,
    ) {
        // Other apps' lines are nobody's business but the device owner's.
        val packages = test.packages + calls.filter { it.hasApp() }.map { it.app.packageName }.filter { it.isNotEmpty() }
        val lines = mutableListOf<HistoryEntry>()
        if (packages.isEmpty()) {
            omitted += "The device log is left out: the test named no app"
        } else {
            var bytes = 0L
            var unknown = 0
            read(test, test.endedAtMs, HistoryLogFilter.newBuilder().addAllPackages(packages).setExcludeActions(true).build()) { page ->
                page.sourcesList.filter { it.hasDeviceLog() }.forEach { record.putLogSerials(it.id, it.deviceLog.serial) }
                page.issuesList.filter { it.kind != HistoryIssueKind.HISTORY_ISSUE_KIND_PACKAGE_UNKNOWN }.mapTo(omitted) { it.message }
                for (entry in page.entriesList) {
                    if (entry.receivedAtMs < test.startedAtMs || !(entry.hasLine() || entry.hasMarker())) continue
                    if (entry.hasLine() && entry.line.packagesList.none { it in packages }) {
                        unknown++
                        continue
                    }
                    lines += entry
                    bytes += entry.serializedSize
                    if (lines.size >= MAX_LINES || bytes >= MAX_LOG_BYTES) {
                        omitted += "The first log lines are left out: there were too many"
                        return@read false
                    }
                }
                true
            }
            if (unknown > 0) omitted += "$unknown log lines are left out: their app is not known"
        }
        record.addAllLog((lines + deaths).sortedWith(compareBy({ it.receivedAtMs }, { it.sourceId }, { it.sequence })))
    }

    /** The pages of the test's history until [untilMs], newest first, for as long as [take] wants more. */
    private suspend fun read(
        test: EndedTest,
        untilMs: Long,
        log: HistoryLogFilter?,
        take: (ReadHistoryResponse) -> Boolean,
    ) {
        var request =
            ReadHistoryRequest
                .newBuilder()
                .setSelection(HistorySelection.newBuilder().addConnectionIds(test.connectionId).addAllSerials(test.serials.distinct()))
                .setFromTimeMs(test.startedAtMs)
                .setUntilTimeMs(untilMs + 1)
                .setNewestFirst(log != null)
                .setLimit(PAGE)
                .apply { log?.let { setIncludeLogs(true).setLogFilter(it) } }
                .build()
        while (true) {
            val page = read(request)
            if (!take(page) || page.page.nextCursor.isEmpty()) return
            request = ReadHistoryRequest.newBuilder().setCursor(page.page.nextCursor).setLimit(PAGE).build()
        }
    }

    /**
     * Adds pictures to [record] while the whole, as [size] says of a record, stays within [limit]: first those
     * of the last call that failed, then from the newest call to the oldest. When it is too large without any,
     * the log goes first, then the elements of the oldest screens.
     */
    suspend fun fit(
        record: TestRecord.Builder,
        limit: Long,
        size: (TestRecord) -> Long,
    ): TestRecord {
        var used = size(record.build())
        if (used > limit && record.logCount > 0) {
            record.clearLog().addOmitted("The device log is left out: the file would be too large")
            used = size(record.build())
        }
        if (used > limit) {
            record.addOmitted("The elements of the oldest screens are left out: the file would be too large")
            var from = 0
            while (used > limit && from < record.screensCount) {
                val until = maxOf(from + 1, (from + record.screensCount) / 2)
                for (at in from until until) {
                    val screen = record.getScreens(at)
                    // The display's size stays: the picture is drawn by it.
                    if (screen.hasScreen()) record.setScreens(at, screen.toBuilder().setScreen(screen.screen.toBuilder().clearNodes()))
                }
                from = until
                used = size(record.build())
            }
        }
        val failed = record.callsList.lastOrNull { it.hasError() || it.hasFailure() }?.seq
        val pictured = record.screensList.map { it.evidence }.filter { it.imageSha256.isNotEmpty() }
        val order = pictured.asReversed().sortedByDescending { failed != null && it.hasCallSeq() && it.callSeq == failed }
        val added = HashSet<String>()
        var left = 0
        for (screen in order) {
            if (screen.imageSha256 in added) continue
            // Once one is too many the older ones are not read: a long test has thousands.
            val jpeg = if (left > 0) ByteString.EMPTY else picture(screen.evidenceId)
            if (left == 0 && jpeg.isEmpty) continue
            if (left > 0 || used + jpeg.size() + PICTURE_BYTES > limit) {
                left++
                continue
            }
            added += screen.imageSha256
            used += jpeg.size() + PICTURE_BYTES
            record.addPictures(TestPicture.newBuilder().setSha256(screen.imageSha256).setJpeg(jpeg))
        }
        if (left > 0) record.addOmitted("$left pictures of the oldest steps are left out: the file would be too large")
        return record.build()
    }

    private suspend fun picture(id: String): ByteString =
        try {
            evidence.get(id).jpeg
        } catch (_: UnknownEvidenceException) {
            ByteString.EMPTY
        }

    private companion object {
        /** The last screen is read while the device is given back, so it can come this long after the test. */
        const val CLOSING_MS = 5_000L
        const val DEVICE_MS = 3_000L
        const val PAGE = 5_000
        const val MAX_LINES = 20_000
        const val MAX_LOG_BYTES = 8L * 1024 * 1024
        const val MAX_FAILURE_CHARS = 200_000

        /** A picture's hash and lengths. */
        const val PICTURE_BYTES = 80
    }
}
