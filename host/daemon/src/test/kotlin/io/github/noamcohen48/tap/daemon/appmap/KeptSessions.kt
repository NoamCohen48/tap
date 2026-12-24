package io.github.noamcohen48.tap.daemon.appmap

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.AppVersion
import io.github.noamcohen48.tap.api.v1.EvidenceMoment
import io.github.noamcohen48.tap.api.v1.EvidencePart
import io.github.noamcohen48.tap.api.v1.EvidenceScreen
import io.github.noamcohen48.tap.api.v1.EvidenceStatus
import io.github.noamcohen48.tap.api.v1.HistoryEntry
import io.github.noamcohen48.tap.api.v1.HistorySelection
import io.github.noamcohen48.tap.api.v1.InputTarget
import io.github.noamcohen48.tap.api.v1.LoggedEvent
import io.github.noamcohen48.tap.api.v1.ReadHistoryResponse
import io.github.noamcohen48.tap.api.v1.ScreenEvidence
import io.github.noamcohen48.tap.daemon.core.EvidenceStore

/** Kept history for the tests of maps: sessions a test makes, and the reader of them. */
abstract class KeptSessions {
    internal val content = HashMap<String, EvidenceScreen>()
    internal val pictures = HashMap<String, ByteString>()
    internal val sessions = LinkedHashMap<String, MutableList<HistoryEntry>>()

    /** One connection with one device, kept as the daemon keeps it: a call, then the screen before it. */
    inner class Session(
        val id: String,
        val device: String = "$id-device",
        val locales: String = "en-US",
        val version: String = "1.2",
        startMs: Long = 1000,
    ) {
        /** When the next entry comes. */
        var nowMs = startMs

        /** The apps the daemon reads the screens of to learn them, from the next step on. */
        var learned = emptyList<String>()

        val entries = sessions.getOrPut(id, ::mutableListOf)

        private fun entry(set: HistoryEntry.Builder.() -> Unit) {
            entries +=
                HistoryEntry
                    .newBuilder()
                    .setSourceId(id)
                    .setSequence(entries.size + 1L)
                    .setReceivedAtMs(nowMs++)
                    .apply(set)
                    .build()
        }

        fun call(event: LoggedEvent) = entry { call = event.toBuilder().setAttachedDeviceId(device).setSerial("$device-serial").build() }

        internal fun step(
            event: LoggedEvent?,
            screen: StepScreen,
        ) {
            event?.let(::call)
            keep(screen, event?.seq, if (event == null) EvidenceMoment.EVIDENCE_MOMENT_CLOSING else EvidenceMoment.EVIDENCE_MOMENT_BEFORE_INPUT)
        }

        /** The screen kept after the input [callSeq]. */
        internal fun after(
            callSeq: Long,
            screen: StepScreen,
        ) = keep(screen, callSeq, EvidenceMoment.EVIDENCE_MOMENT_AFTER_INPUT)

        private fun keep(
            screen: StepScreen,
            callSeq: Long?,
            moment: EvidenceMoment,
        ) {
            val evidenceId = "$id-${entries.size}"
            content[evidenceId] =
                EvidenceScreen
                    .newBuilder()
                    .addAllNodes(screen.nodes)
                    .setDisplayWidth(screen.displayWidth)
                    .setDisplayHeight(screen.displayHeight)
                    .setLocales(locales)
                    .addAllToasts(screen.toasts)
                    .build()
            val jpeg = ByteString.copyFromUtf8("picture of $evidenceId")
            pictures[evidenceId] = jpeg
            entry {
                evidence =
                    ScreenEvidence
                        .newBuilder()
                        .setEvidenceId(evidenceId)
                        .setAttachedDeviceId(device)
                        .setSerial("$device-serial")
                        .setPackageName(ScreenLook.frontPackage(screen))
                        .setAppVersion(AppVersion.newBuilder().setName(version).setCode(version.filter(Char::isDigit).toLong()))
                        .setImage(EvidencePart.newBuilder().setStatus(EvidenceStatus.EVIDENCE_STATUS_CAPTURED))
                        .setImageSha256(EvidenceStore.sha256(jpeg.toByteArray()))
                        .setMoment(moment)
                        .addAllLearnedPackages(learned)
                        .apply {
                            callSeq?.let(::setCallSeq)
                            screen.target?.let { target = InputTarget.newBuilder().addBounds(it).build() }
                        }
                        .build()
            }
        }
    }

    internal var reads = 0
    internal val reader =
        AppMapReader({ request ->
            val entries = sessions.filterKeys { it in request.selection.connectionIdsList || it in request.selection.sourceIdsList }.values.flatten().filter { it.receivedAtMs >= request.fromTimeMs }
            reads += entries.size
            ReadHistoryResponse.newBuilder().addAllEntries(entries).build()
        }, content::get)

    internal fun of(vararg sessions: String): HistorySelection = HistorySelection.newBuilder().addAllConnectionIds(sessions.toList()).build()
}
