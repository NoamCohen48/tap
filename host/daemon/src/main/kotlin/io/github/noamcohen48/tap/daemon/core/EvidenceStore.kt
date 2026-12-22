package io.github.noamcohen48.tap.daemon.core

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.EvidenceMissingReason
import io.github.noamcohen48.tap.api.v1.EvidenceMoment
import io.github.noamcohen48.tap.api.v1.EvidencePart
import io.github.noamcohen48.tap.api.v1.EvidencePolicy
import io.github.noamcohen48.tap.api.v1.EvidenceScreen
import io.github.noamcohen48.tap.api.v1.EvidenceStatus
import io.github.noamcohen48.tap.api.v1.GetEvidenceResponse
import io.github.noamcohen48.tap.api.v1.ScreenEvidence
import io.github.noamcohen48.tap.api.v1.ScreenNode
import io.github.noamcohen48.tap.daemon.snapshot.ScreenSnapshots
import io.github.noamcohen48.tap.host.CommandTransportException
import io.github.noamcohen48.tap.host.DriverClient
import io.github.noamcohen48.tap.host.MediaClock
import io.github.noamcohen48.tap.protocol.errorOrNull
import io.github.noamcohen48.tap.protocol.label
import io.github.noamcohen48.tap.wire.v1.CapturedEvidence
import io.github.noamcohen48.tap.wire.v1.CapturedPart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/** An [EvidencePolicy] with every field decided. */
data class EvidenceRules(
    val onFailure: Boolean,
    val image: Boolean,
) {
    /** [policy] on top: a field it leaves out keeps this value. */
    fun with(policy: EvidencePolicy): EvidenceRules =
        EvidenceRules(
            onFailure = if (policy.hasOnFailure()) policy.onFailure else onFailure,
            image = if (policy.hasImage()) policy.image else image,
        )

    fun toPolicy(): EvidencePolicy =
        EvidencePolicy
            .newBuilder()
            .setOnFailure(onFailure)
            .setImage(image)
            .build()

    companion object {
        val DEFAULT = EvidenceRules(onFailure = true, image = true)
        val OFF = EvidenceRules(onFailure = false, image = false)
    }
}

/** No evidence with this id is kept: NOT_FOUND. */
class UnknownEvidenceException(
    id: String,
) : NoSuchElementException("No evidence $id: it was never captured, newer evidence replaced it, or its connection ended")

/**
 * The screens captured around commands (`evidence.proto`), in memory: per connection the newest
 * [maxPerConnection], at most [maxBytes], until the connection ends. A capture runs in [scope],
 * never on its caller, and always ends in a result that says what is missing and why.
 */
internal class EvidenceStore(
    private val scope: CoroutineScope,
    private val maxPerConnection: Int = 16,
    private val maxBytes: Long = 16L * 1024 * 1024,
) {
    private class Captured(
        val evidence: ScreenEvidence,
        val screen: EvidenceScreen? = null,
        val jpeg: ByteString = ByteString.EMPTY,
    ) {
        val bytes: Long get() = (screen?.serializedSize ?: 0).toLong() + jpeg.size()
    }

    private class Record(
        /** What is known before the capture; its parts are not set. */
        val base: ScreenEvidence,
        val image: Boolean,
        val redactor: LogRedactor,
    ) {
        val result = CompletableDeferred<Captured>()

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
     * Captures the screen of [device] and returns the evidence's id once the driver has the
     * request, so that whatever runs next runs after the capture. It waits for that no longer
     * than [SUBMIT_WAIT_MS]. [requestId] is the command the evidence is about.
     */
    suspend fun capture(
        device: AttachedDevice,
        moment: EvidenceMoment,
        image: Boolean,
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
                }.build()
        val record = Record(base, image, device.eventRedactor)
        synchronized(records) { records[base.evidenceId] = record }
        val submitted = CompletableDeferred<Unit>()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                finish(record, read(record, device) { submitted.complete(Unit) })
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                finish(record, record.missing(EvidenceMissingReason.EVIDENCE_MISSING_REASON_CAPTURE_FAILED, error.toString()))
            } finally {
                // The daemon is closing: nobody is left to read it, but nobody must hang either.
                finish(record, record.missing(EvidenceMissingReason.EVIDENCE_MISSING_REASON_DRIVER_LOST, "The daemon stopped"))
                submitted.complete(Unit)
            }
        }
        withTimeoutOrNull(SUBMIT_WAIT_MS) { submitted.await() }
        return base.evidenceId
    }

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
                val capture = client.submitEvidence(if (record.base.hasRequestId()) record.base.requestId else 0, record.image)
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
        val screen = if (captured.hasScreenPart()) runCatching { evidenceScreen(captured.hierarchyXml) } else null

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
                .build()
        return Captured(evidence, screen?.getOrNull(), captured.jpeg)
    }

    private fun CapturedEvidence.hasScreenPart() = screen.status == EvidenceStatus.EVIDENCE_STATUS_CAPTURED

    private fun finish(
        record: Record,
        captured: Captured,
    ) {
        if (!record.result.complete(captured)) return
        record.bytes = captured.bytes
        synchronized(records) {
            val own = records.entries.filter { it.value.base.clientConnectionId == record.base.clientConnectionId }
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
        val record = synchronized(records) { records[id] } ?: throw UnknownEvidenceException(id)
        val captured = record.result.await()
        return GetEvidenceResponse
            .newBuilder()
            .setEvidence(captured.evidence)
            .setJpeg(captured.jpeg)
            .apply { captured.screen?.let { screen = redactScreen(it, record.redactor::redact) } }
            .build()
    }

    /** Lets a capture of [device] that still runs finish within [waitMs]; then it is `DETACHED`. */
    suspend fun detach(
        device: AttachedDevice,
        waitMs: Long,
    ) {
        val running = synchronized(records) { records.values.filter { it.base.attachedDeviceId == device.id && !it.result.isCompleted } }
        if (running.isEmpty()) return
        if (waitMs > 0) withTimeoutOrNull(waitMs) { running.map { it.result }.joinAll() }
        running.forEach {
            finish(it, it.missing(EvidenceMissingReason.EVIDENCE_MISSING_REASON_DETACHED, "The device was detached"))
        }
    }

    fun endConnection(connectionId: String) {
        synchronized(records) { records.values.removeIf { it.base.clientConnectionId == connectionId } }
    }

    companion object {
        /** How long a failure may wait for the driver to be asked; writing one frame takes less than a millisecond. */
        const val SUBMIT_WAIT_MS = 250L

        /** How long a detach waits for a running capture: the reads' budget and a margin. */
        const val DETACH_WAIT_MS = DriverClient.EVIDENCE_BUDGET_MS + 500

        private val OFF = EvidencePart.newBuilder().setStatus(EvidenceStatus.EVIDENCE_STATUS_OFF).build()

        private fun missingPart(
            reason: EvidenceMissingReason,
            detail: String,
        ): EvidencePart =
            EvidencePart
                .newBuilder()
                .setStatus(EvidenceStatus.EVIDENCE_STATUS_MISSING)
                .setReason(reason)
                .setDetail(detail)
                .build()

        fun evidenceScreen(xml: String): EvidenceScreen {
            val screen = ScreenSnapshots.screen(xml)
            return EvidenceScreen
                .newBuilder()
                .addAllNodes(screen.nodes)
                .setRotation(screen.rotation)
                .setDisplayWidth(screen.displayWidth)
                .setDisplayHeight(screen.displayHeight)
                .setDensityDpi(screen.densityDpi)
                .build()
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
            val passwords =
                screen.nodesList.filter { it.password && !it.showingHint && it.text.isNotEmpty() }.map { it.text }.toSet()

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
                .build()
        }
    }
}
