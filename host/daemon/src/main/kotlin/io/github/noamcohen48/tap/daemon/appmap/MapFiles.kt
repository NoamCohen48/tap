package io.github.noamcohen48.tap.daemon.appmap

import com.google.protobuf.CodedInputStream
import com.google.protobuf.MessageLite
import com.google.protobuf.Parser
import io.github.noamcohen48.tap.api.v1.AppCall
import io.github.noamcohen48.tap.api.v1.CommandEvidence
import io.github.noamcohen48.tap.api.v1.DeviceCall
import io.github.noamcohen48.tap.api.v1.EvidencePart
import io.github.noamcohen48.tap.api.v1.EvidenceScreen
import io.github.noamcohen48.tap.api.v1.EvidenceStatus
import io.github.noamcohen48.tap.api.v1.Failure
import io.github.noamcohen48.tap.api.v1.HistoryEntry
import io.github.noamcohen48.tap.api.v1.LoggedEvent
import io.github.noamcohen48.tap.api.v1.ScreenEvidence
import io.github.noamcohen48.tap.daemon.core.LogRedactor
import io.github.noamcohen48.tap.daemon.storage.StoredMapStep
import io.github.noamcohen48.tap.protocol.isMutation
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Writes gzipped, length-prefixed messages to an owner-only file, after what is in it already. */
internal class MessageWriter(
    path: Path,
) : Closeable {
    private val file: FileOutputStream
    private val out: GZIPOutputStream

    init {
        if (!Files.exists(path)) Files.createFile(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        file = FileOutputStream(path.toFile(), true)
        out = GZIPOutputStream(BufferedOutputStream(file, 1 shl 16))
    }

    fun write(message: MessageLite) = message.writeDelimitedTo(out)

    /** Closes the file once it is on disk, so that it can replace another. */
    fun commit() {
        out.finish()
        out.flush()
        file.fd.sync()
        file.close()
    }

    override fun close() = out.close()
}

/** A file of messages that cannot be read. */
internal class DamagedFileException(
    cause: IOException?,
    message: String = cause?.message.orEmpty(),
) : IOException(message, cause)

/** Reads what [MessageWriter] wrote, message by message. */
internal class MessageReader<T : MessageLite>(
    path: Path,
    private val parser: Parser<T>,
) : Closeable {
    private val file = Files.newInputStream(path)
    private val input by lazy { BufferedInputStream(GZIPInputStream(file, 1 shl 16)) }
    private var unpacked = 0L

    /** The next message, null at the end; [DamagedFileException] when there is no telling. */
    fun next(): T? =
        try {
            val first = input.read()
            if (first < 0) null else message(first)
        } catch (damaged: DamagedFileException) {
            throw damaged
        } catch (damaged: IOException) {
            throw DamagedFileException(damaged)
        }

    private fun message(first: Int): T {
        val size = CodedInputStream.readRawVarint32(first, input)
        if (size !in 0..MAX_MESSAGE) throw DamagedFileException(null, "a message of $size bytes")
        unpacked += size
        if (unpacked > MAX_UNPACKED) throw DamagedFileException(null, "the file is too large")
        val content = input.readNBytes(size)
        if (content.size < size) throw DamagedFileException(null, "the file ends inside a message")
        return parser.parseFrom(content)
    }

    override fun close() = file.close()

    companion object {
        private const val MAX_MESSAGE = 64 shl 20

        /** What an imported file may unpack to: far more than a full store packs, but not endless. */
        private const val MAX_UNPACKED = 8L shl 30

        /** Reads the steps in [path] until [take] returns false. */
        fun steps(
            path: Path,
            take: (StoredMapStep) -> Boolean,
        ) = path(path) { step, _ -> take(step) }

        /** The same, telling [take] too whether steps were left out just before this one. */
        fun path(
            path: Path,
            take: (step: StoredMapStep, cut: Boolean) -> Boolean,
        ) = MessageReader(path, StoredMapStep.parser()).use { file ->
            var last = 0L
            while (true) {
                val step = file.next() ?: break
                if (!take(step, step.cutAfter > last)) break
                last = step.entry.sequence
            }
        }
    }
}

/** What a saved map keeps of a history entry. */
internal object MapSteps {
    /** Whether a map is drawn from [entry]: a call that can move the app, or the screen before one. */
    fun matters(entry: HistoryEntry): Boolean =
        MapFeed.kept(entry) != null ||
            (entry.hasCall() && (entry.call.hasApp() || entry.call.hasDevice() || (entry.call.hasCommand() && entry.call.command.isMutation)))

    /** The attached device [entry] is about. */
    fun device(entry: HistoryEntry): String = if (entry.hasEvidence()) entry.evidence.attachedDeviceId else entry.call.attachedDeviceId

    /**
     * [entry] and its [screen] without what a map is not drawn from: typed text, links, intent
     * extras, and the content of a screen that is not [packageName]'s. Its picture counts as kept.
     */
    fun trim(
        entry: HistoryEntry,
        screen: EvidenceScreen?,
        packageName: String,
    ): StoredMapStep {
        val trimmed =
            HistoryEntry
                .newBuilder()
                .setSourceId(entry.sourceId)
                .setSequence(entry.sequence)
                .setReceivedAtMs(entry.receivedAtMs)
        if (!entry.hasEvidence()) return StoredMapStep.newBuilder().setEntry(trimmed.setCall(call(entry.call))).build()
        val kept = MapFeed.screen(entry.evidence, screen, packageName)
        val outside = kept?.takeIf { ScreenLook.of(it, packageName) == null }?.let(ScreenLook::frontPackage)
        val evidence = evidence(entry.evidence)
        if (outside != null) evidence.setPackageName(outside).clearImage().clearImageSha256()
        return StoredMapStep
            .newBuilder()
            .setEntry(trimmed.setEvidence(evidence))
            .apply { if (outside == null && screen != null) this.screen = screen(screen, packageName) }
            .build()
    }

    private fun call(call: LoggedEvent): LoggedEvent =
        LoggedEvent
            .newBuilder()
            .setSeq(call.seq)
            .setAtEpochMs(call.atEpochMs)
            .setSerial(call.serial)
            .setAttachedDeviceId(call.attachedDeviceId)
            .setIndeterminate(call.indeterminate)
            .apply {
                if (call.hasEvidence()) setEvidence(CommandEvidence.newBuilder().setInputOutcome(call.evidence.inputOutcome))
                if (call.hasFailure()) failure = Failure.getDefaultInstance()
                when {
                    call.hasApp() -> {
                        val app = AppCall.newBuilder().setOperation(call.app.operation).setPackageName(call.app.packageName)
                        setApp(app.addAllLocales(call.app.localesList))
                    }

                    call.hasDevice() -> {
                        setDevice(DeviceCall.newBuilder().setOperation(call.device.operation))
                    }

                    else -> {
                        val command = call.command.toBuilder()
                        when {
                            command.hasSetText() -> command.setSetText(call.command.setText.toBuilder().clearText())
                            command.hasTypeText() -> command.setTypeText(call.command.typeText.toBuilder().clearText())
                            command.hasSetClipboard() -> command.setSetClipboard(call.command.setClipboard.toBuilder().clearText())
                        }
                        setCommand(command)
                    }
                }
            }.build()

    private fun evidence(evidence: ScreenEvidence): ScreenEvidence.Builder =
        ScreenEvidence
            .newBuilder()
            .setEvidenceId(evidence.evidenceId)
            .setClientConnectionId(evidence.clientConnectionId)
            .setAttachedDeviceId(evidence.attachedDeviceId)
            .setSerial(evidence.serial)
            .setMoment(evidence.moment)
            .setPackageName(evidence.packageName)
            .setTarget(evidence.target)
            .setImage(EvidencePart.newBuilder().setStatus(evidence.image.status))
            .setImageSha256(evidence.imageSha256)
            .apply {
                if (evidence.hasCallSeq()) callSeq = evidence.callSeq
                if (evidence.hasAppVersion()) appVersion = evidence.appVersion
            }

    private fun screen(
        screen: EvidenceScreen,
        packageName: String,
    ): EvidenceScreen =
        screen
            .toBuilder()
            .clearNodes()
            .addAllNodes(
                screen.nodesList.map { node ->
                    if (!node.hasSelector() && !ScreenLook.editable(node)) return@map node
                    val field = ScreenLook.editable(node) && !node.showingHint
                    node
                        .toBuilder()
                        .clearSelector()
                        .apply { if (field && node.text.isNotEmpty()) text = FILLED }
                        .build()
                },
            ).clearToasts()
            .addAllToasts(screen.toastsList.filter { it.toast.packageName == packageName })
            .build()

    /** In place of what a field holds: that it holds something can be the reason for what a step led to. */
    const val FILLED = LogRedactor.REDACTED

    fun pictured(step: StoredMapStep): Boolean = step.entry.evidence.image.status == EvidenceStatus.EVIDENCE_STATUS_CAPTURED

    fun withoutPicture(step: StoredMapStep): StoredMapStep =
        step
            .toBuilder()
            .setEntry(
                step.entry.toBuilder().setEvidence(
                    step.entry.evidence
                        .toBuilder()
                        .clearImage()
                        .clearImageSha256(),
                ),
            ).build()
}
