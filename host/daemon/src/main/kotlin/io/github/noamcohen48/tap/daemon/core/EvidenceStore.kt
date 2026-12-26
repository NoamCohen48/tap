package io.github.noamcohen48.tap.daemon.core

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.AppVersion
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.EvidenceMissingReason
import io.github.noamcohen48.tap.api.v1.EvidenceMoment
import io.github.noamcohen48.tap.api.v1.EvidencePart
import io.github.noamcohen48.tap.api.v1.EvidencePolicy
import io.github.noamcohen48.tap.api.v1.EvidenceScreen
import io.github.noamcohen48.tap.api.v1.EvidenceStatus
import io.github.noamcohen48.tap.api.v1.GetEvidenceResponse
import io.github.noamcohen48.tap.api.v1.InputTarget
import io.github.noamcohen48.tap.api.v1.ScreenEvidence
import io.github.noamcohen48.tap.api.v1.ScreenNode
import io.github.noamcohen48.tap.daemon.grpc.InvalidArgumentException
import io.github.noamcohen48.tap.daemon.snapshot.ScreenSnapshots
import io.github.noamcohen48.tap.host.CommandTransportException
import io.github.noamcohen48.tap.host.DriverClient
import io.github.noamcohen48.tap.host.MediaClock
import io.github.noamcohen48.tap.protocol.MAX_EVIDENCE_SETTLE_MS
import io.github.noamcohen48.tap.protocol.errorOrNull
import io.github.noamcohen48.tap.protocol.label
import io.github.noamcohen48.tap.wire.v1.CapturedEvidence
import io.github.noamcohen48.tap.wire.v1.CapturedPart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/** An [EvidencePolicy] with every field decided. */
data class EvidenceRules(
    val onFailure: Boolean,
    val image: Boolean,
    val beforeInput: Boolean = false,
    val afterInput: Boolean = false,
    val afterWait: Boolean = false,
    val settleMs: Long = 0,
    /** Empty: every app. */
    val packages: Set<String> = emptySet(),
    /** [image] for the screens around inputs and after waits; null: the same. */
    val historyImage: Boolean? = null,
    /**
     * The apps that are learned ([io.github.noamcohen48.tap.daemon.appmap.LearnedApps]), each with
     * whether its pictures are. Not of the client: their screens are read before inputs and at the
     * end for the daemon itself, whatever the rest says.
     */
    val learned: Map<String, Boolean> = emptyMap(),
) {
    /** Whether captures are kept in the connection's history as well, by the client's wish. */
    val inHistory: Boolean get() = beforeInput || afterInput || afterWait

    /** Whether the screen before an input is read, for the client or to learn an app. */
    val readsBefore: Boolean get() = beforeInput || learned.isNotEmpty()

    /** [policy] on top: a field it leaves out keeps this value. */
    fun with(policy: EvidencePolicy): EvidenceRules {
        val settle = if (policy.hasSettleMs()) policy.settleMs else settleMs
        invalidUnless(settle in 0..MAX_EVIDENCE_SETTLE_MS) { "evidence.settle_ms must be 0 to $MAX_EVIDENCE_SETTLE_MS" }
        invalidUnless(policy.packagesCount <= MAX_PACKAGES && policy.packagesList.all { it.length in 1..256 }) {
            "evidence.packages holds at most $MAX_PACKAGES package names"
        }
        return EvidenceRules(
            onFailure = if (policy.hasOnFailure()) policy.onFailure else onFailure,
            image = if (policy.hasImage()) policy.image else image,
            beforeInput = if (policy.hasBeforeInput()) policy.beforeInput else beforeInput,
            afterInput = if (policy.hasAfterInput()) policy.afterInput else afterInput,
            afterWait = if (policy.hasAfterWait()) policy.afterWait else afterWait,
            settleMs = settle,
            packages = policy.packagesList.toSet().ifEmpty { packages },
            historyImage = if (policy.hasHistoryImage()) policy.historyImage else historyImage,
            learned = learned,
        )
    }

    fun toPolicy(): EvidencePolicy =
        EvidencePolicy
            .newBuilder()
            .setOnFailure(onFailure)
            .setImage(image)
            .setBeforeInput(beforeInput)
            .setAfterInput(afterInput)
            .setAfterWait(afterWait)
            .setSettleMs(settleMs)
            .addAllPackages(packages)
            .also { policy -> historyImage?.let(policy::setHistoryImage) }
            .build()

    private inline fun invalidUnless(
        valid: Boolean,
        message: () -> String,
    ) {
        if (!valid) throw InvalidArgumentException(message())
    }

    companion object {
        private const val MAX_PACKAGES = 64
        val DEFAULT = EvidenceRules(onFailure = true, image = true)
        val OFF = EvidenceRules(onFailure = false, image = false)
    }
}

/** No evidence with this id is kept: NOT_FOUND. */
class UnknownEvidenceException(
    id: String,
) : NoSuchElementException("No evidence $id: it was never captured, newer evidence replaced it, or its connection ended")

/** Where [EvidenceStore] keeps evidence beyond its memory: [RetainedLogs] in the daemon. */
internal interface EvidenceHistory {
    /** Keeps [evidence] in its connection's history, its text through [redact]. */
    fun keepEvidence(
        evidence: ScreenEvidence,
        screen: EvidenceScreen?,
        jpeg: ByteString,
        redact: (String) -> String,
    )

    /** The evidence with this id, with its content; null when it is not kept. */
    fun findEvidence(id: String): GetEvidenceResponse?
}

/**
 * The screens captured around commands (`evidence.proto`). A capture runs in [scope], never on its
 * caller, and always ends in a result that says what is missing and why.
 *
 * In memory, per connection, the newest [maxPerConnection] of what failed or was asked for, at most
 * [maxBytes], until the connection ends. With [EvidenceRules.inHistory], and while the device is in a
 * test ([RunningTests]), a capture also goes to [history] once it and its call have both ended, in
 * the order the captures were made, and so do the screens before inputs on an app that is learned
 * ([EvidenceRules.learned]); the ones around inputs and after waits are then dropped from memory,
 * so a long session costs none.
 */
internal class EvidenceStore(
    private val scope: CoroutineScope,
    private val history: EvidenceHistory? = null,
    private val maxPerConnection: Int = 16,
    private val maxBytes: Long = 16L * 1024 * 1024,
) {
    private class Captured(
        val evidence: ScreenEvidence,
        val screen: EvidenceScreen? = null,
        val jpeg: ByteString = ByteString.EMPTY,
    ) {
        val bytes: Long get() = (screen?.serializedSize ?: 0).toLong() + jpeg.size()

        /** Without its content when the app in front is not one of [packages]; which app it was stays. */
        fun only(packages: Set<String>): Captured {
            if (packages.isEmpty()) return this
            if (evidence.packageName in packages) return Captured(evidence, screen?.toastsOf(packages), jpeg)
            val app = evidence.packageName

            fun EvidencePart.withheld(): EvidencePart =
                if (status != EvidenceStatus.EVIDENCE_STATUS_CAPTURED) {
                    this
                } else {
                    missingPart(
                        EvidenceMissingReason.EVIDENCE_MISSING_REASON_OTHER_APP,
                        if (app.isEmpty()) "The app in front is not known" else "$app was in front",
                    )
                }
            return Captured(
                evidence
                    .toBuilder()
                    .setScreen(evidence.screen.withheld())
                    .setImage(evidence.image.withheld())
                    .clearImageWidth()
                    .clearImageHeight()
                    .build(),
            )
        }

        /** Without its picture when the app in front is one of [packages]. */
        fun unpictured(packages: Set<String>): Captured =
            if (evidence.packageName !in packages) {
                this
            } else {
                Captured(
                    evidence
                        .toBuilder()
                        .setImage(OFF)
                        .clearImageSha256()
                        .clearImageWidth()
                        .clearImageHeight()
                        .build(),
                    screen,
                )
            }
    }

    /** The call a capture belongs to, once it ended. */
    private class Link(
        val callSeq: Long?,
        val target: InputTarget?,
    )

    private class Record(
        /** What is known before the capture; its parts are not set. */
        val base: ScreenEvidence,
        val rules: EvidenceRules,
        val redactor: LogRedactor,
    ) {
        val result = CompletableDeferred<Captured>()
        val link = CompletableDeferred<Link?>()

        /** Of the app on the screen, read right after it: the call may be an install. Only history says it. */
        val appVersion = CompletableDeferred<AppVersion?>()

        /** Around an input or after a wait: kept for history only, not among the newest in memory. */
        val historyOnly = base.moment in HISTORY_ONLY

        /** Read to learn an app, and maybe for the client as well. */
        val learning = base.moment in BETWEEN_INPUTS && rules.learned.isNotEmpty()

        /** Whether the client asked for this capture; else it is for [EvidenceRules.learned] alone. */
        private val asked = !base.learningOnly

        /** Whose screens history keeps; empty: every app's. */
        val packages: Set<String> =
            when {
                !learning -> rules.packages
                !asked -> rules.learned.keys
                rules.packages.isEmpty() -> emptySet()
                else -> rules.packages + rules.learned.keys
            }

        /** The learned apps whose picture nobody asked for. */
        val unpictured: Set<String> =
            when {
                !learning || (asked && rules.packages.isEmpty()) -> emptySet()
                else -> rules.learned.filterValues { !it }.keys - (if (asked) rules.packages else emptySet())
            }
        val image: Boolean =
            (if (historyOnly) rules.historyImage ?: rules.image else rules.image) && (asked || rules.learned.values.any { it })

        /** Its way into history; null when it is not kept there. */
        var storing: Job? = null

        @Volatile var bytes = 0L

        fun missing(
            reason: EvidenceMissingReason,
            detail: String,
        ) = Captured(
            base
                .toBuilder()
                .setScreen(missingPart(reason, detail))
                .setImage(if (image) missingPart(reason, detail) else OFF)
                .build(),
        )
    }

    private val records = LinkedHashMap<String, Record>()

    /**
     * The records on their way into history whose call has not ended. Apart from [records], which
     * drops the oldest: a record that never heard of its call would hold up all that follow it.
     */
    private val unlinked = HashMap<String, Record>()

    /** Per attached device, the storing of its latest capture: the next one waits for it. */
    private val lastStoring = HashMap<String, Job>()

    /**
     * Captures the screen of [device] and returns the evidence's id once the driver has the
     * request, so that whatever runs next runs after the capture. It waits for that no longer
     * than [SUBMIT_WAIT_MS]. [requestId] is the command the evidence is about. A capture that
     * goes into history needs its call's [link].
     */
    suspend fun capture(
        device: AttachedDevice,
        moment: EvidenceMoment,
        rules: EvidenceRules,
        requestId: Long? = null,
        step: String? = null,
    ): String {
        val base =
            ScreenEvidence
                .newBuilder()
                .setEvidenceId(UUID.randomUUID().toString())
                .setClientConnectionId(device.ownerConnectionId)
                .setAttachedDeviceId(device.id)
                .setSerial(device.deviceSession.serial)
                .setSessionGeneration(device.deviceSession.generation)
                .setMoment(moment)
                .setClockId(MediaClock.id)
                .apply {
                    requestId?.let(::setRequestId)
                    step?.let(::setStep)
                    if (moment in BETWEEN_INPUTS && rules.learned.isNotEmpty()) {
                        addAllLearnedPackages(rules.learned.keys.sorted())
                        learningOnly = !rules.beforeInput
                    }
                }.build()
        val record = Record(base, rules, device.eventRedactor)
        if (moment !in LINKED) record.link.complete(Link(null, null))
        synchronized(records) {
            records[base.evidenceId] = record
            // What a test's file shows of its failure must outlive the few kept in memory.
            val ofTest = device.testAttemptId != null && moment in ASKED_FOR
            if (history != null && (rules.inHistory || record.learning || ofTest)) {
                if (!record.link.isCompleted) unlinked[base.evidenceId] = record
                val previous = lastStoring[device.id]
                record.storing = scope.launch { store(record, previous) }.also { lastStoring[device.id] = it }
            }
        }
        val submitted = CompletableDeferred<Unit>()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val captured = read(record, device) { submitted.complete(Unit) }
                finish(record, captured)
                val app = captured.evidence.packageName
                if (record.storing != null && app.isNotEmpty() && captured.screen != null) record.appVersion.complete(device.appVersion(app))
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                finish(record, record.missing(EvidenceMissingReason.EVIDENCE_MISSING_REASON_CAPTURE_FAILED, error.toString()))
            } finally {
                // The daemon is closing: nobody is left to read it, but nobody must hang either.
                finish(record, record.missing(EvidenceMissingReason.EVIDENCE_MISSING_REASON_DRIVER_LOST, "The daemon stopped"))
                submitted.complete(Unit)
                record.appVersion.complete(null)
            }
        }
        // Not cancellable: the caller must get the id, to say which call it belongs to.
        withContext(NonCancellable) { withTimeoutOrNull(SUBMIT_WAIT_MS) { submitted.await() } }
        return base.evidenceId
    }

    /** Waits for the capture [id] to end: what its caller does next would change the screen. */
    suspend fun await(id: String) {
        synchronized(records) { records[id] }?.result?.await()
    }

    /**
     * The call evidence [id] belongs to has ended, as event [callSeq] of its connection, having
     * aimed at [target]. History waits for it. Null [callSeq]: the call never ran, so the evidence
     * is dropped.
     */
    fun link(
        id: String,
        callSeq: Long?,
        target: InputTarget?,
    ) {
        val record = synchronized(records) { unlinked.remove(id) ?: records[id] } ?: return
        record.link.complete(callSeq?.let { Link(it, target) })
        if (callSeq == null) synchronized(records) { records.remove(id) }
    }

    private suspend fun store(
        record: Record,
        previous: Job?,
    ) {
        previous?.join()
        val captured = record.result.await()
        val link = record.link.await() ?: return
        val kept = captured.only(record.packages).unpictured(record.unpictured)
        val version = record.appVersion.await()
        val evidence =
            kept.evidence
                .toBuilder()
                .apply {
                    link.callSeq?.let(::setCallSeq)
                    link.target?.let(::setTarget)
                    if (kept.screen != null) version?.let(::setAppVersion)
                    // The client did not ask for this app's screens: only learning it did.
                    if (record.learning && rulesExclude(record, kept)) learningOnly = true
                }.build()
        withContext(Dispatchers.IO) {
            // A store that fails says so in the history itself; it never fails a call.
            runCatching { history?.keepEvidence(evidence, kept.screen, kept.jpeg, record.redactor::redact) }
        }
        if (record.historyOnly) synchronized(records) { records.remove(record.base.evidenceId) }
    }

    private fun rulesExclude(
        record: Record,
        kept: Captured,
    ): Boolean = record.rules.packages.isNotEmpty() && kept.screen != null && kept.evidence.packageName !in record.rules.packages

    private suspend fun read(
        record: Record,
        device: AttachedDevice,
        onSubmitted: () -> Unit,
    ): Captured {
        val client = device.deviceSession.client
        if (!client.capturesEvidence) {
            return record.missing(EvidenceMissingReason.EVIDENCE_MISSING_REASON_UNSUPPORTED, "This driver cannot capture evidence")
        }
        val response =
            try {
                val capture =
                    client.submitEvidence(
                        afterRequestId = if (record.base.hasRequestId()) record.base.requestId else 0,
                        image = record.image,
                        maxImageEdge = if (record.historyOnly) HISTORY_IMAGE_EDGE else 0,
                        settleMs = if (record.base.moment == EvidenceMoment.EVIDENCE_MOMENT_AFTER_INPUT) record.rules.settleMs else 0,
                        imageLast = record.base.moment in STRUCTURE_FIRST,
                        // A failure is shown to the client whatever app it is in.
                        packages = if (record.historyOnly) record.packages else emptySet(),
                        keepToasts = record.rules.readsBefore && record.base.moment !in BETWEEN_INPUTS,
                    )
                onSubmitted()
                capture.await()
            } catch (loss: CommandTransportException) {
                return record.missing(EvidenceMissingReason.EVIDENCE_MISSING_REASON_DRIVER_LOST, loss.message.orEmpty())
            }
        val receivedNs = MediaClock.nowNs()
        val receivedAtMs = System.currentTimeMillis()
        if (response == null) {
            return record.missing(EvidenceMissingReason.EVIDENCE_MISSING_REASON_DRIVER_BUSY, "The driver was running another command")
        }
        response.errorOrNull?.let { error ->
            val reason =
                when (error.code) {
                    ErrorCode.ERR_CANCELLED, ErrorCode.ERR_DEADLINE_EXCEEDED, ErrorCode.ERR_OVERLOADED ->
                        EvidenceMissingReason.EVIDENCE_MISSING_REASON_DRIVER_BUSY
                    ErrorCode.ERR_DRIVER_UNHEALTHY -> EvidenceMissingReason.EVIDENCE_MISSING_REASON_DRIVER_LOST
                    else -> EvidenceMissingReason.EVIDENCE_MISSING_REASON_CAPTURE_FAILED
                }
            return record.missing(reason, listOf(error.code.label, error.detail, error.message).filter { it.isNotEmpty() }.joinToString(": "))
        }
        val captured = response.evidence
        val screen = if (captured.hasScreenPart()) runCatching { evidenceScreen(captured) } else null

        fun part(part: CapturedPart): EvidencePart =
            EvidencePart
                .newBuilder()
                .setStatus(part.status)
                .setReason(part.reason)
                .setDetail(part.detail)
                .apply {
                    if (part.status != EvidenceStatus.EVIDENCE_STATUS_CAPTURED) return@apply
                    capturedMonotonicNs = receivedNs - part.ageMs * 1_000_000L
                    capturedAtEpochMs = receivedAtMs - part.ageMs
                    if (part.hasAfterCommandMs()) afterCommandMs = part.afterCommandMs
                }.build()
        val evidence =
            record.base
                .toBuilder()
                .setScreen(
                    screen?.exceptionOrNull()?.let {
                        missingPart(EvidenceMissingReason.EVIDENCE_MISSING_REASON_CAPTURE_FAILED, "The hierarchy could not be read: ${it.message}")
                    } ?: part(captured.screen),
                ).setImage(part(captured.image))
                .setImageWidth(captured.imageWidth)
                .setImageHeight(captured.imageHeight)
                .setCommandsBetween(captured.commandsBetween)
                .setImageSha256(if (captured.jpeg.isEmpty) "" else sha256(captured.jpeg.toByteArray()))
                // The hierarchy starts with the active window.
                .setPackageName(screen?.getOrNull()?.nodesList?.firstOrNull()?.windowPackage ?: captured.packageName)
                .apply { if (captured.hasSettled()) settled = captured.settled }
                .build()
        return Captured(evidence, screen?.getOrNull(), captured.jpeg)
            .let { if (record.historyOnly) it.only(record.packages).unpictured(record.unpictured) else it }
    }

    private fun CapturedEvidence.hasScreenPart() = screen.status == EvidenceStatus.EVIDENCE_STATUS_CAPTURED

    private fun finish(
        record: Record,
        captured: Captured,
    ) {
        if (!record.result.complete(captured)) return
        record.bytes = captured.bytes
        synchronized(records) {
            val own =
                records.entries.filter {
                    it.value.base.clientConnectionId == record.base.clientConnectionId && !it.value.historyOnly
                }
            var count = own.size
            var bytes = own.sumOf { it.value.bytes }
            for ((id, old) in own) {
                if (old === record || (count <= maxPerConnection && bytes <= maxBytes)) break
                records.remove(id)
                count--
                bytes -= old.bytes
            }
        }
    }

    /**
     * The evidence, once its capture ended, masked with what the attachment's redactor knows now: a
     * secret named after the capture is masked too.
     */
    suspend fun get(id: String): GetEvidenceResponse {
        val record =
            synchronized(records) { records[id] }
                ?: return withContext(Dispatchers.IO) { history?.findEvidence(id) } ?: throw UnknownEvidenceException(id)
        val captured = record.result.await()
        return GetEvidenceResponse
            .newBuilder()
            .setEvidence(captured.evidence)
            .setJpeg(captured.jpeg)
            .apply { captured.screen?.let { screen = redactScreen(it, record.redactor::redact) } }
            .build()
    }

    /**
     * Lets a capture of [device] that still runs finish within [waitMs]; then it is `DETACHED`.
     * What goes into history is there afterwards, unless its call has not ended.
     */
    suspend fun detach(
        device: AttachedDevice,
        waitMs: Long,
    ) {
        val own = synchronized(records) { records.values.filter { it.base.attachedDeviceId == device.id } }
        val running = own.filter { !it.result.isCompleted }
        if (waitMs > 0 && running.isNotEmpty()) withTimeoutOrNull(waitMs) { running.map { it.result }.joinAll() }
        running.forEach {
            finish(it, it.missing(EvidenceMissingReason.EVIDENCE_MISSING_REASON_DETACHED, "The device was detached"))
        }
        if (waitMs > 0) withTimeoutOrNull(STORE_WAIT_MS) { own.mapNotNull { it.storing }.joinAll() }
        synchronized(records) { lastStoring.remove(device.id) }
    }

    /** Lets history take what the ended calls of [connectionId] have captured, for [waitMs] at most. */
    suspend fun catchUp(
        connectionId: String,
        waitMs: Long,
    ) {
        val ended =
            synchronized(records) {
                records.values.filter { it.base.clientConnectionId == connectionId && it.link.isCompleted }.mapNotNull { it.storing }
            }
        withTimeoutOrNull(waitMs) { ended.joinAll() }
    }

    fun endConnection(connectionId: String) {
        synchronized(records) {
            val ended = records.values.filter { it.base.clientConnectionId == connectionId }
            records.values.removeAll(ended.toSet())
            val waiting = unlinked.values.filter { it.base.clientConnectionId == connectionId }
            unlinked.values.removeAll(waiting.toSet())
            waiting.forEach { it.link.complete(null) }
            // A call that never reported its end has none to keep the evidence under.
            ended.forEach { it.link.complete(null) }
            lastStoring.values.removeIf { it.isCompleted }
        }
    }

    companion object {
        /** How long a failure may wait for the driver to be asked; writing one frame takes less than a millisecond. */
        const val SUBMIT_WAIT_MS = 250L

        /** How long a detach waits for a running capture: the reads' budget and a margin. */
        const val DETACH_WAIT_MS = DriverClient.EVIDENCE_BUDGET_MS + 500

        /** How long a detach then waits for the history to have it. */
        private const val STORE_WAIT_MS = 1_000L

        /** The long edge of the pictures around inputs and after waits: enough to recognise a screen, a quarter of the bytes. */
        private const val HISTORY_IMAGE_EDGE = 640

        private val HISTORY_ONLY =
            setOf(
                EvidenceMoment.EVIDENCE_MOMENT_BEFORE_INPUT,
                EvidenceMoment.EVIDENCE_MOMENT_AFTER_INPUT,
                EvidenceMoment.EVIDENCE_MOMENT_AFTER_WAIT,
                EvidenceMoment.EVIDENCE_MOMENT_CLOSING,
            )

        /**
         * The screen the test has reached, not one that is about to pass: its picture is read last,
         * because an app's structure is new before its drawing is.
         */
        private val STRUCTURE_FIRST =
            setOf(
                EvidenceMoment.EVIDENCE_MOMENT_BEFORE_INPUT,
                EvidenceMoment.EVIDENCE_MOMENT_AFTER_WAIT,
                EvidenceMoment.EVIDENCE_MOMENT_CLOSING,
            )

        /**
         * The screens an app is learned from. What was shown until then came from the input before it, whatever
         * else was captured after that.
         */
        private val BETWEEN_INPUTS = setOf(EvidenceMoment.EVIDENCE_MOMENT_BEFORE_INPUT, EvidenceMoment.EVIDENCE_MOMENT_CLOSING)

        /** What a client reads by its id: a failure, or a capture it asked for. */
        private val ASKED_FOR = setOf(EvidenceMoment.EVIDENCE_MOMENT_AFTER_FAILURE, EvidenceMoment.EVIDENCE_MOMENT_ON_REQUEST)

        /** The moments that belong to a call. */
        private val LINKED =
            setOf(
                EvidenceMoment.EVIDENCE_MOMENT_BEFORE_INPUT,
                EvidenceMoment.EVIDENCE_MOMENT_AFTER_INPUT,
                EvidenceMoment.EVIDENCE_MOMENT_AFTER_WAIT,
                EvidenceMoment.EVIDENCE_MOMENT_AFTER_FAILURE,
            )

        private val OFF = EvidencePart.newBuilder().setStatus(EvidenceStatus.EVIDENCE_STATUS_OFF).build()

        fun missingPart(
            reason: EvidenceMissingReason,
            detail: String,
        ): EvidencePart =
            EvidencePart
                .newBuilder()
                .setStatus(EvidenceStatus.EVIDENCE_STATUS_MISSING)
                .setReason(reason)
                .setDetail(detail)
                .build()

        fun sha256(bytes: ByteArray): String =
            java.util.HexFormat.of().formatHex(
                java.security.MessageDigest
                    .getInstance("SHA-256")
                    .digest(bytes),
            )

        private fun EvidenceScreen.toastsOf(packages: Set<String>): EvidenceScreen =
            toBuilder().clearToasts().addAllToasts(toastsList.filter { it.toast.packageName in packages }).build()

        private fun evidenceScreen(captured: CapturedEvidence): EvidenceScreen {
            val screen = ScreenSnapshots.screen(captured.hierarchyXml)
            return EvidenceScreen
                .newBuilder()
                .addAllNodes(screen.nodes)
                .setRotation(screen.rotation)
                .setDisplayWidth(screen.displayWidth)
                .setDisplayHeight(screen.displayHeight)
                .setDensityDpi(screen.densityDpi)
                .setFontScale(captured.fontScale)
                .setNightMode(captured.nightMode)
                .setLocales(captured.locales)
                .addAllToasts(captured.toastsList)
                .build()
        }

        /**
         * What the password fields hold, as the fields say it and as the texts drawn in them do. Around "show
         * password" Compose can draw the value while the field itself still says dots: "Milk" in "••••".
         */
        private fun passwords(nodes: List<ScreenNode>): Set<String> =
            nodes.withIndex().filter { (_, node) -> node.password && !node.showingHint && node.text.isNotEmpty() }.flatMapTo(HashSet()) { (index, field) ->
                val inside = nodes.drop(index + 1).takeWhile { it.depth > field.depth }.map { it.text }
                val drawn = if (field.text == LogRedactor.REDACTED || field.text in inside) emptyList() else inside.filter { it.length == field.text.length }
                drawn + field.text
            }

        /**
         * [screen] with every text through [redact], and what a password field holds removed
         * wherever it appears. A selector that would name a masked text is cleared: it could not
         * match.
         */
        fun redactScreen(
            screen: EvidenceScreen,
            redact: (String) -> String,
        ): EvidenceScreen {
            val passwords = passwords(screen.nodesList)

            fun mask(text: String): String = if (text in passwords) LogRedactor.REDACTED else redact(text)

            fun node(node: ScreenNode): ScreenNode {
                val result = node.toBuilder()
                if (node.hasText()) result.text = mask(node.text)
                if (node.hasContentDescription()) result.contentDescription = mask(node.contentDescription)
                if (node.hasHint()) result.hint = mask(node.hint)
                if (node.hasError()) result.error = mask(node.error)
                node.customActionsList.forEachIndexed { index, action -> result.setCustomActions(index, mask(action)) }
                if (node.hasSelector() && redactSelector(node.selector, ::mask) != node.selector) result.clearSelector().clearByIndex()
                return result.build()
            }
            return screen
                .toBuilder()
                .clearNodes()
                .addAllNodes(screen.nodesList.map(::node))
                .clearToasts()
                .addAllToasts(screen.toastsList.map { shown -> shown.toBuilder().setToast(shown.toast.toBuilder().setText(mask(shown.toast.text))).build() })
                .build()
        }
    }
}
