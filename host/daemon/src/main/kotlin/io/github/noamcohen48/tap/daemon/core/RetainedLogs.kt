package io.github.noamcohen48.tap.daemon.core

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.EvidenceMissingReason
import io.github.noamcohen48.tap.api.v1.EvidencePart
import io.github.noamcohen48.tap.api.v1.EvidenceScreen
import io.github.noamcohen48.tap.api.v1.EvidenceStatus
import io.github.noamcohen48.tap.api.v1.GetEvidenceResponse
import io.github.noamcohen48.tap.api.v1.ScreenEvidence
import io.github.noamcohen48.tap.daemon.storage.StoredEvidence
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.Properties
import io.github.noamcohen48.tap.daemon.storage.StoredEntry as LogEntry
import io.github.noamcohen48.tap.daemon.storage.StoredRecording as LogRecording
import io.github.noamcohen48.tap.daemon.storage.StoredSpan as LogRecordingRange

/** A named retained range that does not exist. */
internal class UnknownHistoryRecordingException(
    name: String,
) : NoSuchElementException("No history recording '$name'")

/** A valid recording request that cannot be satisfied in the current retention state. */
internal class HistoryRecordingStateException(
    message: String,
) : DaemonPreconditionException(message)

/** A source whose kept entries are withheld because a redaction could not be applied to them. */
internal class RedactionFailedException :
    DaemonPreconditionException("retained log redaction failed; inspect private storage before sharing")

/** Redacted, private segmented protobuf logs. All index and retention transitions share one lock. */
internal class RetainedLogs(
    private val stateDir: Path,
    private val now: () -> Long = System::currentTimeMillis,
    private val freeBytes: (Path) -> Long = { Files.getFileStore(it).usableSpace },
    private val warning: (String) -> Unit = {},
    private val force: (Path) -> Unit = { path ->
        java.nio.channels.FileChannel
            .open(path, java.nio.file.StandardOpenOption.WRITE, NOFOLLOW_LINKS)
            .use { it.force(false) }
    },
) : EvidenceHistory {
    private val root = stateDir.resolve("history-logs")
    private val recordingsDir = root.resolve("recordings")
    private val archives = linkedMapOf<String, Archive>()
    private val recordings = linkedMapOf<String, LogRecording>()
    private var policy = LoggingPolicy.read(stateDir)
    private var invalidPolicyWarned = false
    private val readPins = mutableMapOf<Path, Int>()

    internal class Archive(
        val id: String,
        val owner: String,
        val serial: String,
        val directory: Path,
        var cursor: Long = 0,
        var closed: Boolean = false,
        var error: String = "",
        var errorAt: Long = Long.MAX_VALUE,
        val clockId: String = io.github.noamcohen48.tap.host.MediaClock.id,
        var lastAt: Long = 0,
        val persisted: Boolean = true,
        val events: Boolean = false,
        /** The newest receipt time retention removed from this source; 0 when nothing was removed. */
        var removedAt: Long = 0,
        /** When it was opened; 0 when an older daemon did not say. */
        val openedAt: Long = 0,
    ) {
        val segments = mutableListOf<Segment>()

        /** The screens its evidence entries name. */
        val evidence = EvidenceFiles(directory)

        /** A redaction failed here once: nothing kept is readable again, whatever else fails later. */
        val withheld: Boolean get() = error == REDACTION_FAILED

        /** What retention removed: before, between and after the kept segments. */
        fun removed(): List<Removed> =
            buildList {
                var next = 1L
                var after = openedAt
                // Nothing was removed later than [removedAt].
                val latest = if (removedAt > 0) removedAt else Long.MAX_VALUE
                for (segment in segments) {
                    if (segment.first > next) add(Removed(next, segment.first - 1, after, minOf(latest, segment.firstAt)))
                    next = segment.last + 1
                    after = segment.at
                }
                // Capture stops at the first error: what came after it was never kept.
                val end = if (error.isEmpty()) cursor else minOf(cursor, errorAt - 1)
                if (removedAt > 0 && end >= next) add(Removed(next, end, after, latest))
            }

        /** Segments written since the last [sync]. */
        val unsynced = mutableSetOf<Path>()

        /** Counts the times its metadata was saved, so that [flush] never puts an older one back. */
        var saves = 0
    }

    /** Archives with entries or metadata not yet synced to disk; see [sync]. */
    private val dirty = linkedSetOf<Archive>()

    /** Evidence content no recording protects, of all sources, as of the last [evictEvidence]. */
    private var unprotectedEvidence = 0L

    /** Whether evidence, segments or recordings changed since then. */
    private var evidenceChanged = true
    private var flusher: Thread? = null

    internal data class Segment(
        val path: Path,
        val first: Long,
        var last: Long,
        var at: Long,
        var bytes: Long,
        var firstAt: Long,
    )

    /** The entries [first] to [last] of a source, received between [afterMs] and [beforeMs] at the widest. */
    internal data class Removed(
        val first: Long,
        val last: Long,
        val afterMs: Long,
        val beforeMs: Long,
    ) {
        val count: Long get() = last - first + 1

        /**
         * Whether some may be of the time from [fromMs] until [untilMs]. A read without a start begins at the
         * oldest kept entry, and so misses nothing before that one.
         */
        fun mayTouch(
            fromMs: Long?,
            untilMs: Long,
        ): Boolean = (if (fromMs == null) first > 1 else beforeMs >= fromMs) && afterMs < untilMs
    }

    init {
        privateDirectory(root)
        privateDirectory(recordingsDir)
        purgePending(recordingsDir)
        purgePending(root)
        Files.list(root).use { paths ->
            paths.filter { it.fileName.toString().matches(Regex("[0-9a-f-]{36}")) }.sorted().toList()
        }.forEach { directory -> orSetAside(directory) { recoverArchive(directory) }?.let(::save) }
        Files.list(recordingsDir).use { files ->
            files.filter { it.fileName.toString().endsWith(".pb") }.sorted().toList()
        }.forEach { path ->
            orSetAside(path) { recoverRecording(path) }?.let { recovered ->
                save(recovered)
                if (path.fileName.toString() != "${recovered.id}.pb") Files.delete(path)
            }
        }
        evict()
    }

    /**
     * Runs [recover] on one archive or recording of an earlier daemon. One that cannot be read is
     * renamed out of the way and reported: it must not keep the daemon, and every other device's
     * history, from starting.
     */
    private fun <T> orSetAside(
        path: Path,
        recover: () -> T?,
    ): T? =
        try {
            recover()
        } catch (error: Exception) {
            warning("history that cannot be read was skipped (${error.message ?: error}); ${setAside(path)}")
            null
        }

    /** Renames [path] out of the way of this and later daemons; says where it is. */
    private fun setAside(path: Path): String {
        val aside = path.resolveSibling("damaged-${path.fileName}-${now()}")
        return runCatching { Files.move(path, aside) }.fold({ "kept as $aside" }, { "left at $path" })
    }

    /** Reads one archive back into [archives]; null for an empty directory, which is deleted. */
    private fun recoverArchive(directory: Path): Archive? {
        privateDirectory(directory)
        purgePending(directory)
        if (!Files.exists(directory.resolve(METADATA), NOFOLLOW_LINKS)) {
            Files.list(directory).use { require(!it.findAny().isPresent) { "retained archive has no metadata" } }
            Files.delete(directory)
            return null
        }
        val p = load(directory.resolve(METADATA))
        val archive =
            Archive(
                directory.fileName.toString(),
                p.getProperty("owner"),
                p.getProperty("serial"),
                directory,
                p.getProperty("cursor").toLong(),
                p.getProperty("closed").toBooleanStrict(),
                p.getProperty("error", ""),
                p.getProperty("error_at", Long.MAX_VALUE.toString()).toLong(),
                p.getProperty("clock_id", ""),
                p.getProperty("last_at", "0").toLong(),
                events = p.getProperty("events", "false").toBooleanStrict(),
                removedAt = p.getProperty("removed_at", "0").toLong(),
                openedAt = p.getProperty("opened_at", "0").toLong(),
            )
        if (!archive.closed) {
            archive.closed = true
            if (archive.error.isEmpty()) {
                archive.error = "daemon ended before capture was finalized"
                archive.errorAt = archive.cursor + 1
            }
        }
        Files.list(directory).use { files ->
            files.filter { it.fileName.toString().endsWith(".pb") }.sorted().forEach { path ->
                privateFile(path)
                try {
                    val entries =
                        readSegment(path) { next ->
                            if (!archive.withheld) archive.error = "incomplete log segment after interrupted write"
                            archive.errorAt = next
                        }
                    if (entries.isNotEmpty()) {
                        archive.segments +=
                            Segment(
                                path,
                                entries.first().cursor,
                                entries.last().cursor,
                                entries.maxOf { it.hostTimeMs },
                                Files.size(path),
                                entries.minOf { it.hostTimeMs },
                            )
                        archive.cursor = maxOf(archive.cursor, entries.last().cursor)
                        entries.filter(LogEntry::hasEvidence).forEach(archive.evidence::add)
                    } else {
                        Files.delete(path) // A torn first frame leaves no committed entries to retain.
                    }
                } catch (error: Exception) {
                    throw IllegalStateException("cannot recover retained log segment ${path.fileName}", error)
                }
            }
        }
        // The daemon ended, or could write nothing more, while it rewrote these entries: some may still hold the secret.
        if (Files.exists(archive.directory.resolve(REDACTING), NOFOLLOW_LINKS)) {
            archive.error = REDACTION_FAILED
            archive.errorAt = 0
        }
        archive.evidence.recover()
        archives[archive.id] = archive
        return archive
    }

    private fun recoverRecording(path: Path): LogRecording {
        privateFile(path)
        val decoded = Files.newInputStream(path).use(LogRecording::parseFrom)
        validName(decoded.name)
        val recording =
            if (decoded.id.isNotEmpty()) {
                decoded
            } else {
                decoded
                    .toBuilder()
                    .setId(
                        java.util.UUID
                            .nameUUIDFromBytes((decoded.connectionId + "\u0000" + decoded.name).toByteArray())
                            .toString(),
                    ).build()
            }
        require(
            path.fileName.toString() in setOf("${recording.name}.pb", "${recording.id}.pb"),
        ) { "history recording file identity mismatch" }
        val recovered = if (!recording.hasStoppedAtMs()) finalize(recording, "the daemon restarted while recording") else recording
        recordings[recording.id] = recovered
        return recovered
    }

    @Synchronized
    fun open(
        id: String,
        owner: String,
        serial: String,
        events: Boolean = false,
    ): Archive {
        require(id.matches(Regex("[0-9a-f-]{36}")) && id !in archives)
        refreshPolicy()
        evict()
        val directory = root.resolve(id)
        if (diskBytes() + metadataReserve() >= policy.hardBytes || freeBytes(root) < policy.minFreeBytes + metadataReserve()) {
            return Archive(
                id,
                owner,
                serial,
                directory,
                error = "log capture unavailable at hard storage/free-space limit",
                errorAt = 0,
                lastAt = now(),
                persisted = false,
                events = events,
            ).also {
                archives[id] = it
                joinActiveProtections(it)
                warning("$serial: ${it.error}")
            }
        }
        privateDirectory(directory)
        return Archive(id, owner, serial, directory, lastAt = now(), events = events, openedAt = now()).also {
            save(it)
            archives[id] = it
            joinActiveProtections(it)
        }
    }

    /** Registration and joining active ranges share the same storage lock. */
    private fun joinActiveProtections(archive: Archive) {
        recordings.values.toList().filter { it.connectionId == archive.owner && !it.hasStoppedAtMs() }.forEach { saved ->
            if (saved.spansList.any { it.sourceId == archive.id }) return@forEach
            var updated =
                saved
                    .toBuilder()
                    .addSpans(
                        LogRecordingRange
                            .newBuilder()
                            .setSourceId(archive.id)
                            .setSerial(archive.serial)
                            .setAfterCursor(0),
                    ).build()
            try {
                val reserve = maxOf(metadataReserve(), updated.serializedSize.toLong() * 3 + METADATA_RESERVE)
                check(diskBytes() + reserve < policy.hardBytes && freeBytes(root) >= policy.minFreeBytes + reserve)
                save(updated)
            } catch (error: Exception) {
                // Reported as this source's issue (rangeErrors), like any capture failure.
                fail(archive, "could not extend the recording to this attachment", error)
                runCatching { save(updated) }
            }
            recordings[saved.id] = updated
        }
    }

    /** Also called while capture is idle, so age retention is not dependent on a reader. */
    @Synchronized
    fun maintain() {
        refreshPolicy()
        evict()
    }

    @Synchronized
    fun archives(owner: String): List<Archive> {
        refreshPolicy()
        evict()
        return archives.values.filter { owner.isEmpty() || it.owner == owner }
    }

    @Synchronized
    fun archive(
        id: String,
        owner: String,
    ): Archive {
        val archive = archives[id] ?: throw UnknownAttachedDeviceException(id)
        if (archive.owner != owner) throw NotOwnerException(id, owner)
        return archive
    }

    /**
     * Event receipts and interruption boundaries share one atomic cursor allocator. [redact] runs
     * under the lock that also applies new rules to what is kept ([redact]), so no entry misses one.
     */
    @Synchronized
    fun appendDeath(
        archive: Archive,
        death: io.github.noamcohen48.tap.api.v1.HistoryDeath,
        redact: (io.github.noamcohen48.tap.api.v1.HistoryDeath) -> io.github.noamcohen48.tap.api.v1.HistoryDeath,
    ) {
        append(
            archive,
            LogEntry
                .newBuilder()
                .setCursor(archive.cursor + 1)
                .setHostTimeMs(now())
                .setHostMonotonicNs(
                    io.github.noamcohen48.tap.host.MediaClock
                        .nowNs(),
                ).setDeath(redact(death))
                .build(),
        )
    }

    /** As [appendDeath], for an event. */
    @Synchronized
    fun appendEvent(
        archive: Archive,
        event: io.github.noamcohen48.tap.api.v1.LoggedEvent,
        redact: (io.github.noamcohen48.tap.api.v1.LoggedEvent) -> io.github.noamcohen48.tap.api.v1.LoggedEvent,
    ) {
        append(
            archive,
            LogEntry
                .newBuilder()
                .setCursor(archive.cursor + 1)
                .setHostTimeMs(now())
                .setHostMonotonicNs(
                    io.github.noamcohen48.tap.host.MediaClock
                        .nowNs(),
                ).setEvent(redact(event))
                .build(),
        )
    }

    /**
     * Evidence of a connection's last calls arrives while its devices detach, when its log is
     * already closed: unlike other entries it is still taken then. At a storage limit only the
     * content is left out, and the entry says so.
     */
    @Synchronized
    override fun keepEvidence(
        evidence: ScreenEvidence,
        screen: EvidenceScreen?,
        jpeg: ByteString,
        redact: (String) -> String,
    ) {
        val archive = archives[evidence.clientConnectionId] ?: return
        if (archive.error.isNotEmpty()) return
        refreshPolicy()
        val stored = StoredEvidence.newBuilder()
        // Redacted under the lock that also applies new rules to what is kept: none is missed.
        val safe = redactedParts(evidence, redact).toBuilder().clearImageSha256()
        val screenFile = screen?.takeIf { evidence.screen.isCaptured }?.let { EvidenceFiles.pack(EvidenceStore.redactScreen(it, redact)) }
        val imageFile = jpeg.takeIf { evidence.image.isCaptured && !it.isEmpty }?.toByteArray()
        val needed = listOfNotNull(screenFile, imageFile).sumOf { it.size.toLong() }
        val fits =
            diskBytes() + needed + metadataReserve() <= policy.hardBytes && freeBytes(root) >= policy.minFreeBytes + needed + metadataReserve()
        val problem =
            if (!fits) {
                EvidenceMissingReason.EVIDENCE_MISSING_REASON_STORAGE_LIMIT to "The history is at its hard storage or free-space limit"
            } else {
                try {
                    screenFile?.let { stored.screenSha256 = archive.evidence.write(it) }
                    imageFile?.let { safe.imageSha256 = archive.evidence.write(it) }
                    null
                } catch (_: Exception) {
                    EvidenceMissingReason.EVIDENCE_MISSING_REASON_STORAGE_LIMIT to "The history could not write it"
                }
            }
        if (problem != null) {
            stored.clearScreenSha256()
            safe.clearImageSha256()
            if (screenFile != null) safe.screen = EvidenceStore.missingPart(problem.first, problem.second)
            if (imageFile != null) safe.image = EvidenceStore.missingPart(problem.first, problem.second)
        }
        val entry =
            LogEntry
                .newBuilder()
                .setCursor(archive.cursor + 1)
                .setHostTimeMs(now())
                .setHostMonotonicNs(
                    io.github.noamcohen48.tap.host.MediaClock
                        .nowNs(),
                ).setEvidence(stored.setEvidence(safe))
                .build()
        // Known before it is appended: the append evicts, and must not take it for unused.
        archive.evidence.add(entry)
        evidenceChanged = true
        write(archive, entry)
        if (archive.error.isNotEmpty()) archive.evidence.forget { it.cursor == entry.cursor }
    }

    /** The evidence with [id] and its content; what retention removed since is `EXPIRED`. */
    @Synchronized
    override fun findEvidence(id: String): GetEvidenceResponse? {
        val (archive, kept) = locate(id) ?: return null
        val evidence = keptEvidence(archive, kept).toBuilder()

        fun lost() =
            EvidenceStore.missingPart(
                EvidenceMissingReason.EVIDENCE_MISSING_REASON_CAPTURE_FAILED,
                "The kept file is damaged",
            )
        val response = GetEvidenceResponse.newBuilder()
        if (evidence.screen.isCaptured) {
            archive.evidence.read(kept.screenSha256)?.let { response.screen = EvidenceFiles.unpack(it) } ?: run { evidence.screen = lost() }
        }
        if (evidence.image.isCaptured) {
            archive.evidence.read(evidence.imageSha256)?.let { response.jpeg = ByteString.copyFrom(it) } ?: run { evidence.image = lost() }
        }
        return response.setEvidence(evidence).build()
    }

    /**
     * The structured screen of the kept evidence with [id] (`HistoryEntry.evidence.evidence_id`),
     * redacted, without reading its picture; null when the entry or its screen is not kept.
     */
    @Synchronized
    fun evidenceScreen(id: String): EvidenceScreen? {
        val (archive, kept) = locate(id) ?: return null
        return archive.evidence.read(kept.screenSha256)?.let(EvidenceFiles::unpack)
    }

    private fun locate(id: String): Pair<Archive, StoredEvidence>? {
        refreshPolicy()
        evict()
        val archive = archives.values.firstOrNull { id in it.evidence.uses } ?: return null
        if (archive.withheld) throw RedactionFailedException()
        val use = archive.evidence.uses.getValue(id)
        if (use.at < now() - policy.maxAgeMs && !protected(archive, use)) return null
        val segment = archive.segments.firstOrNull { use.cursor in it.first..it.last } ?: return null
        return readSegment(segment.path, through = use.cursor).lastOrNull { it.cursor == use.cursor }?.let { archive to it.evidence }
    }

    /** [kept] as it can be read now: a part whose file is gone expired. */
    @Synchronized
    fun keptEvidence(
        archive: Archive,
        kept: StoredEvidence,
    ): ScreenEvidence {
        val expired =
            EvidenceStore.missingPart(
                EvidenceMissingReason.EVIDENCE_MISSING_REASON_EXPIRED,
                "Retention removed it",
            )
        return kept.evidence
            .toBuilder()
            .apply {
                if (screen.isCaptured && kept.screenSha256 !in archive.evidence) screen = expired
                if (image.isCaptured && imageSha256 !in archive.evidence) image = expired
            }.build()
    }

    /** For [redact]: [kept] and the screen it names through new rules. The old file goes once nothing uses it. */
    fun redactEvidence(
        archive: Archive,
        kept: StoredEvidence,
        redact: (String) -> String,
    ): StoredEvidence {
        val result = kept.toBuilder().setEvidence(redactedParts(kept.evidence, redact))
        val name = kept.screenSha256
        if (name.isNotEmpty() && name in archive.evidence) {
            result.screenSha256 =
                rewrittenScreens.getOrPut(name) {
                    val content = archive.evidence.read(name)
                    if (content == null) {
                        archive.evidence.delete(name) // Damaged: nobody can read it, so it reads as expired.
                        return@getOrPut name
                    }
                    val screen = EvidenceFiles.unpack(content)
                    val masked = EvidenceStore.redactScreen(screen, redact)
                    if (masked == screen) name else archive.evidence.write(EvidenceFiles.pack(masked))
                }
        }
        return result.build()
    }

    /** The screens [redactEvidence] already went through in the running [redact], by their old name. */
    private val rewrittenScreens = HashMap<String, String>()

    private fun redactedParts(
        evidence: ScreenEvidence,
        redact: (String) -> String,
    ): ScreenEvidence {
        fun EvidencePart.safe() = toBuilder().setDetail(redact(detail)).build()
        return evidence
            .toBuilder()
            .setScreen(evidence.screen.safe())
            .setImage(evidence.image.safe())
            .build()
    }

    private val EvidencePart.isCaptured: Boolean get() = status == EvidenceStatus.EVIDENCE_STATUS_CAPTURED

    @Synchronized
    fun interruption(
        archive: Archive,
        reason: String,
    ) {
        append(
            archive,
            LogEntry
                .newBuilder()
                .setCursor(archive.cursor + 1)
                .setHostTimeMs(now())
                .setGap(reason)
                .build(),
        )
    }

    fun append(
        archive: Archive,
        entry: io.github.noamcohen48.tap.api.v1.LogEntry,
    ) = append(archive, LogEntry.parseFrom(entry.toByteArray()))

    /** Appends what [redacted] makes, called under the lock like the redaction of [appendDeath]. */
    @Synchronized
    fun append(
        archive: Archive,
        redacted: () -> io.github.noamcohen48.tap.api.v1.LogEntry,
    ) = append(archive, redacted())

    @Synchronized
    fun append(
        archive: Archive,
        entry: LogEntry,
    ) {
        if (archive.closed) {
            archive.cursor = maxOf(archive.cursor, entry.cursor)
            archive.lastAt = now()
            fail(archive, "capture received an entry after finalization")
            return
        }
        write(archive, entry)
    }

    private fun write(
        archive: Archive,
        entry: LogEntry,
    ) {
        archive.cursor = maxOf(archive.cursor, entry.cursor)
        archive.lastAt = now()
        if (archive.error.isNotEmpty()) return
        try {
            refreshPolicy()
            evict()
            val encoded = entry.toByteArray()
            if (encoded.size > MAX_ENTRY_BYTES || diskBytes() + encoded.size + 4 + metadataReserve() > policy.hardBytes ||
                freeBytes(root) < policy.minFreeBytes + encoded.size + 4 + metadataReserve()
            ) {
                fail(archive, "log capture stopped at hard storage/free-space limit")
                return
            }
            var segment = archive.segments.lastOrNull()
            if (segment == null || segment.bytes >= SEGMENT_BYTES ||
                entry.hostTimeMs - segment.firstAt >= minOf(policy.maxAgeMs, 60_000L)
            ) {
                val path = archive.directory.resolve("%020d.pb".format(entry.cursor))
                Files.createFile(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
                segment = Segment(path, entry.cursor, entry.cursor, entry.hostTimeMs, 0, entry.hostTimeMs)
                archive.segments += segment
            }
            privateFile(segment.path)
            // One write per frame, so a concurrent reader sees whole frames. Syncing is batched
            // ([sync]): a sync per line held the lock for milliseconds each, and a busy device's
            // log then fell seconds behind.
            val frame =
                java.nio.ByteBuffer
                    .allocate(4 + encoded.size)
                    .putInt(encoded.size)
                    .put(encoded)
                    .array()
            java.io.FileOutputStream(segment.path.toFile(), true).use { it.write(frame) }
            segment.bytes += frame.size
            segment.last = entry.cursor
            segment.at = maxOf(segment.at, entry.hostTimeMs)
            segment.firstAt = minOf(segment.firstAt, entry.hostTimeMs)
            archive.unsynced.add(segment.path)
            markDirty(archive)
            evict()
        } catch (error: Exception) {
            fail(archive, "durable log storage failed; retained evidence is incomplete", error)
        }
    }

    @Synchronized
    fun close(
        archive: Archive,
        reason: String = "",
    ) {
        if (reason.isNotEmpty()) {
            append(
                archive,
                LogEntry
                    .newBuilder()
                    .setCursor(archive.cursor + 1)
                    .setHostTimeMs(now())
                    .setGap(reason)
                    .build(),
            )
            fail(archive, reason)
        }
        archive.closed = true
        archive.lastAt = now()
        try {
            forceSegments(archive)
            save(archive)
            dirty -= archive
        } catch (error: Exception) {
            fail(archive, "could not finalize durable log capture", error)
        }
    }

    /**
     * Makes what [archive] received so far durable: the segments written since the last sync,
     * then its metadata. Entries are synced at least every [SYNC_INTERVAL_MS], and at once where
     * a reply depends on them: a marker, a capture's close, a recording's end.
     */
    @Synchronized
    fun sync(archive: Archive) {
        if (!dirty.remove(archive)) return
        try {
            forceSegments(archive)
            save(archive)
        } catch (error: Exception) {
            fail(archive, "durable log storage failed; retained evidence is incomplete", error)
        }
    }

    private fun forceSegments(archive: Archive) {
        forceSegments(archive.unsynced)
        archive.unsynced.clear()
    }

    private fun forceSegments(paths: Collection<Path>) =
        paths.forEach { path ->
            try {
                force(path)
            } catch (_: java.nio.file.NoSuchFileException) {
                // Retention removed it.
            }
        }

    /** What [flush] read of an archive under the lock. */
    private class Unsaved(
        val archive: Archive,
        val segments: Map<Path, Long?>,
        val cursor: Long,
        val saves: Int,
        val metadata: Properties,
    )

    /**
     * The background [sync] of every archive. It does not hold up those who append meanwhile: a disk can take most
     * of a second, and every command ends with an entry. Only reading what to write and putting it in place hold
     * the lock. An archive stays dirty until all it has is on disk, so a [sync] in between still does it all itself.
     */
    internal fun flush() {
        val unsaved =
            synchronized(this) {
                dirty.map { archive ->
                    Unsaved(archive, archive.unsynced.associateWith { path -> archive.segments.find { it.path == path }?.bytes }, archive.cursor, archive.saves, metadata(archive))
                }
            }
        unsaved.forEach { part ->
            try {
                forceSegments(part.segments.keys)
                val published =
                    writeAtomically(root, part.archive.directory.resolve(METADATA), { part.metadata.store(it, null) }) { move ->
                        synchronized(this) { current(part).also { if (it) move() } }
                    }
                if (published) {
                    syncDirectory(part.archive.directory)
                    synchronized(this) { if (current(part)) markSynced(part) }
                }
            } catch (error: Exception) {
                synchronized(this) {
                    // Deleted meanwhile: there is nothing left to keep.
                    if (archives[part.archive.id] !== part.archive) return@synchronized
                    dirty -= part.archive
                    fail(part.archive, "durable log storage failed; retained evidence is incomplete", error)
                }
            }
        }
    }

    /** Neither deleted nor saved since [part] was read: its metadata is not older than what is on disk. */
    private fun current(part: Unsaved) = archives[part.archive.id] === part.archive && part.archive.saves == part.saves

    private fun markSynced(part: Unsaved) {
        val archive = part.archive
        part.segments.forEach { (path, bytes) -> if (archive.segments.find { it.path == path }?.bytes == bytes) archive.unsynced.remove(path) }
        if (archive.unsynced.isEmpty() && archive.cursor == part.cursor) dirty -= archive
    }

    /** Queues [archive] for the background sync, starting the flusher when none runs. */
    private fun markDirty(archive: Archive) {
        if (!archive.persisted) return
        dirty += archive
        if (flusher != null) return
        flusher =
            kotlin.concurrent.thread(isDaemon = true, name = "tap-history-sync") {
                while (true) {
                    try {
                        Thread.sleep(SYNC_INTERVAL_MS)
                    } catch (_: InterruptedException) {
                        return@thread
                    }
                    flush()
                    synchronized(this@RetainedLogs) {
                        if (dirty.isEmpty()) {
                            flusher = null
                            return@thread
                        }
                    }
                }
            }
    }

    /**
     * Notes on disk that a new rule is not yet applied to what [archive] kept, until [redact] is done: a daemon
     * that ends before then leaves entries the next one withholds. An empty file, which a full disk still takes.
     */
    @Synchronized
    fun beginRedaction(archive: Archive) {
        if (!archive.persisted) return
        val mark = archive.directory.resolve(REDACTING)
        if (Files.exists(mark, NOFOLLOW_LINKS)) return
        Files.createFile(mark, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        syncDirectory(archive.directory)
    }

    private fun syncDirectory(directory: Path) =
        java.nio.channels.FileChannel
            .open(directory, java.nio.file.StandardOpenOption.READ)
            .use { it.force(true) }

    /** Apply new rules to previously persisted entries; no secret rules themselves are persisted. */
    @Synchronized
    fun redact(
        archive: Archive,
        redact: (LogEntry) -> LogEntry,
    ) {
        try {
            beginRedaction(archive)
            archive.segments.forEach { segment ->
                val original = readSegment(segment.path)
                val entries = original.map(redact)
                if (entries != original) rewrite(segment, entries)
                entries.filter(LogEntry::hasEvidence).forEach(archive.evidence::add)
            }
            if (rewrittenScreens.any { (old, new) -> old != new }) {
                archive.evidence.dropUnused()
                evidenceChanged = true
            }
            // Not after an earlier failure: what that one left is still there.
            if (archive.persisted && !archive.withheld) Files.deleteIfExists(archive.directory.resolve(REDACTING))
        } catch (error: Exception) {
            // Fail closed: the caller must not believe its new rule reached durable evidence.
            fail(archive, REDACTION_FAILED, error)
            throw DaemonPreconditionException("could not apply redaction to retained logs; inspect private storage before sharing")
        } finally {
            rewrittenScreens.clear()
        }
    }

    /** Backfill driver lines that arrived before the Execute response supplied their step id. */
    @Synchronized
    fun commandStep(
        archive: Archive,
        requestId: Long,
        step: String,
        sentAt: Long,
    ) {
        if (!archive.persisted || archive.error.isNotEmpty()) return
        try {
            archive.segments.filter { it.at >= sentAt }.forEach { segment ->
                val original = readSegment(segment.path)
                val updated =
                    original.map { entry ->
                        if (entry.hostTimeMs >= sentAt && entry.hasAction() && entry.action.hasRequestId() &&
                            entry.action.requestId == requestId &&
                            !entry.action.hasStep()
                        ) {
                            entry.toBuilder().setAction(entry.action.toBuilder().setStep(step)).build()
                        } else {
                            entry
                        }
                    }
                if (updated != original) rewrite(segment, updated)
            }
        } catch (error: Exception) {
            // The device command may already have mutated: evidence failure must not replace its result.
            fail(archive, "could not preserve log step association", error)
        }
    }

    private fun rewrite(
        segment: Segment,
        entries: List<LogEntry>,
    ) {
        require(entries.all { it.serializedSize <= MAX_ENTRY_BYTES }) { "rewritten log entry exceeds the storage frame limit" }
        val rewrittenBytes = entries.sumOf { it.serializedSize.toLong() + 4 }
        require(
            diskBytes() + rewrittenBytes + metadataReserve() <= policy.hardBytes &&
                freeBytes(root) >= policy.minFreeBytes + rewrittenBytes + metadataReserve(),
        ) { "insufficient log rewrite space" }
        atomicPrivateFile(segment.path) { out ->
            val data = java.io.DataOutputStream(out)
            entries.forEach { entry ->
                val bytes = entry.toByteArray()
                data.writeInt(bytes.size)
                data.write(bytes)
            }
            data.flush()
        }
        segment.bytes = Files.size(segment.path)
    }

    fun entries(
        archive: Archive,
        recording: String? = null,
    ): List<LogEntry> = snapshot(archive, recording).use { it.entries().toList() }

    /** Stable cursor boundary and file leases, not a whole-history copy on the JVM heap. */
    inner class Snapshot internal constructor(
        val first: Long,
        val last: Long,
        val error: String,
        private val segments: List<Segment>,
        private val aged: LongArray,
        private val visible: (LogEntry) -> Boolean,
    ) : AutoCloseable {
        private var released = false

        /** Entries in the bounds that the age limit hides although their file is still kept, counted as read. */
        val expired: Long get() = aged[0]

        /** The first sequence still kept, and when it was received; null when nothing is kept. */
        val firstKept: Pair<Long, Long>? = segments.firstOrNull()?.let { it.first to it.firstAt }

        fun allows(entry: LogEntry): Boolean = entry.cursor in first..last && visible(entry)

        fun entries(reverse: Boolean = false): Sequence<LogEntry> =
            sequence {
                for (segment in if (reverse) segments.asReversed() else segments) {
                    val entries = readSegment(segment.path, through = segment.last)
                    yieldAll((if (reverse) entries.asReversed() else entries).asSequence().filter(::allows))
                }
            }

        override fun close() {
            synchronized(this@RetainedLogs) {
                if (released) return
                released = true
                segments.forEach { segment ->
                    val remaining = readPins.getValue(segment.path) - 1
                    if (remaining == 0) readPins.remove(segment.path) else readPins[segment.path] = remaining
                }
                runCatching { evict() }.onFailure { warning("retained log cleanup failed after read") }
            }
        }
    }

    @Synchronized
    fun snapshot(
        archive: Archive,
        recording: String? = null,
        fromTimeMs: Long? = null,
        untilTimeMs: Long? = null,
        throughSequence: Long? = null,
    ): Snapshot {
        if (archive.withheld) throw RedactionFailedException()
        refreshPolicy()
        evict()
        val range =
            recording?.let { name ->
                val saved = recordings[name] ?: throw UnknownHistoryRecordingException(name)
                if (saved.connectionId != archive.owner) throw NotOwnerException(archive.id, saved.connectionId)
                saved.spansList.firstOrNull { it.sourceId == archive.id }
                    ?: throw HistoryRecordingStateException("attachment is not in this recording")
            }
        val first = (range?.afterCursor ?: 0) + 1
        val last =
            minOf(
                if (range != null &&
                    range.hasThroughCursor()
                ) {
                    range.throughCursor
                } else {
                    archive.cursor
                },
                throughSequence ?: Long.MAX_VALUE,
            )
        val segments =
            archive.segments
                .filter {
                    it.last >= first && it.first <= last &&
                        (fromTimeMs == null || it.at >= fromTimeMs) && (untilTimeMs == null || it.firstAt < untilTimeMs)
                }.map { it.copy() }
        segments.forEach { readPins[it.path] = (readPins[it.path] ?: 0) + 1 }
        val cutoff = now() - policy.maxAgeMs
        val protectedRanges = recordings.values.flatMap { it.spansList }.filter { it.sourceId == archive.id }
        val aged = longArrayOf(0)
        return Snapshot(first, last, captureError(archive, recording), segments, aged) { entry ->
            (fromTimeMs == null || entry.hostTimeMs >= fromTimeMs) && (untilTimeMs == null || entry.hostTimeMs < untilTimeMs) &&
                (
                    recording != null || entry.hostTimeMs >= cutoff ||
                        protectedRanges.any {
                            entry.cursor > it.afterCursor && (!it.hasThroughCursor() || entry.cursor <= it.throughCursor)
                        } ||
                        false.also { aged[0]++ }
                )
        }
    }

    @Synchronized
    fun start(
        name: String,
        owner: String,
        ids: List<String>,
    ): LogRecording {
        validName(name)
        if (recordings.values.any { it.connectionId == owner && it.name == name }) {
            throw HistoryRecordingStateException("this connection already has a history recording named '$name'")
        }
        refreshPolicy()
        evict()
        if (diskBytes() + metadataReserve() >= policy.hardBytes ||
            freeBytes(root) < policy.minFreeBytes + metadataReserve()
        ) {
            throw HistoryRecordingStateException("not enough storage to keep a history recording")
        }
        // A source whose capture already failed joins too: its error is the recording's issue for
        // that source, as for a device that fails after the recording started.
        val ranges =
            ids.map { id ->
                val archive = archive(id, owner)
                LogRecordingRange
                    .newBuilder()
                    .setSourceId(id)
                    .setSerial(archive.serial)
                    .setAfterCursor(archive.cursor)
                    .build()
            }
        return LogRecording
            .newBuilder()
            .setId(
                java.util.UUID
                    .randomUUID()
                    .toString(),
            ).setName(name)
            .setConnectionId(owner)
            .setStartedAtMs(now())
            .addAllSpans(ranges)
            .build()
            .also { saved ->
                val reserve = maxOf(metadataReserve(), saved.serializedSize.toLong() * 3 + METADATA_RESERVE)
                if (diskBytes() + reserve >= policy.hardBytes ||
                    freeBytes(root) < policy.minFreeBytes + reserve
                ) {
                    throw HistoryRecordingStateException("not enough storage to keep a history recording")
                }
                save(saved)
                recordings[saved.id] = saved
                evidenceChanged = true
            }
    }

    @Synchronized
    fun stop(name: String): LogRecording {
        val recording = recordings[name] ?: throw UnknownHistoryRecordingException(name)
        if (recording.hasStoppedAtMs()) return currentStatus(recording)
        return currentStatus(
            finalize(recording).also {
                save(it)
                recordings[name] = it
            },
        )
    }

    @Synchronized
    fun list(): List<LogRecording> = recordings.values.map(::currentStatus)

    @Synchronized
    fun get(id: String): LogRecording = currentStatus(recordings[id] ?: throw UnknownHistoryRecordingException(id))

    private fun currentStatus(recording: LogRecording): LogRecording =
        recording.toBuilder().setRetainedBytes(recordingBytes(recording)).build()

    /** What the recording may be missing, as (source id, message); the source id is empty for the recording's own. */
    @Synchronized
    fun issues(recording: LogRecording): List<Pair<String, String>> =
        (listOfNotNull(recording.captureError.takeIf(String::isNotEmpty)?.let { "" to it }) + rangeErrors(recording)).distinct()

    /**
     * Ends the open recordings of connection [owner], once it closed and its devices detached:
     * nothing more can join them, and they must not stay open (and undeletable) forever.
     */
    @Synchronized
    fun endConnection(owner: String) {
        recordings.values.filter { it.connectionId == owner && !it.hasStoppedAtMs() }.forEach { recording ->
            val ended = finalize(recording)
            runCatching { save(ended) }.onFailure { warning("could not save the end of history recording ${recording.id}") }
            recordings[recording.id] = ended
        }
    }

    /** Physical bytes backing a range: its segments, including shared tails, and its evidence. */
    @Synchronized
    fun recordingBytes(recording: LogRecording): Long =
        recording.spansList
            .flatMap { range ->
                archives[range.sourceId]?.segments.orEmpty().filter {
                    it.last > range.afterCursor && (!range.hasThroughCursor() || it.first <= range.throughCursor)
                }
            }.distinctBy { it.path }
            .sumOf { it.bytes } +
            recording.spansList.sumOf { range ->
                val evidence = archives[range.sourceId]?.evidence ?: return@sumOf 0L
                evidence.uses.values
                    .filter { range.covers(it.cursor) }
                    .flatMapTo(HashSet()) { it.files }
                    .sumOf(evidence::size)
            }

    @Synchronized
    fun delete(name: String) {
        val recording = recordings[name] ?: throw UnknownHistoryRecordingException(name)
        if (!recording.hasStoppedAtMs()) throw HistoryRecordingStateException("stop the history recording before deleting it")
        Files.delete(recordingsDir.resolve("$name.pb"))
        recordings.remove(name)
        evidenceChanged = true
        evict()
    }

    private fun LogRecordingRange.covers(cursor: Long): Boolean = cursor > afterCursor && (!hasThroughCursor() || cursor <= throughCursor)

    private fun protected(
        archive: Archive,
        use: EvidenceFiles.Use,
    ): Boolean = recordings.values.any { recording -> recording.spansList.any { it.sourceId == archive.id && it.covers(use.cursor) } }

    private fun finalize(
        recording: LogRecording,
        reason: String = "",
    ): LogRecording {
        // The range ends at what its sources received, and that must be on disk before the end is.
        recording.spansList.forEach { range -> archives[range.sourceId]?.let(::sync) }
        // Source errors stay on their sources (rangeErrors); only the recording's own is stored.
        val errors = listOf(recording.captureError, reason).filter(String::isNotEmpty)
        return recording
            .toBuilder()
            .setStoppedAtMs(
                now(),
            ).setCaptureError(errors.distinct().joinToString("; "))
            .clearSpans()
            .addAllSpans(
                recording.spansList.map { range ->
                    range.toBuilder().setThroughCursor(archives[range.sourceId]?.cursor ?: range.afterCursor).build()
                },
            ).build()
    }

    private fun protected(
        archive: Archive,
        segment: Segment,
    ): Boolean =
        recordings.values.any { recording ->
            recording.spansList.any {
                it.sourceId == archive.id && segment.last > it.afterCursor &&
                    (!it.hasThroughCursor() || segment.first <= it.throughCursor)
            }
        }

    @Synchronized
    fun captureError(
        archive: Archive,
        name: String?,
    ): String {
        if (name == null) return archive.error
        val recording = recordings[name] ?: throw UnknownHistoryRecordingException(name)
        return issues(recording).map { it.second }.distinct().joinToString("; ")
    }

    /**
     * Loss with no position in the recording, per source. Capture stops at a source's first error,
     * so an error from before the recording started also leaves its span incomplete. Capture gaps
     * are not here: they are entries in its range.
     */
    private fun rangeErrors(recording: LogRecording): List<Pair<String, String>> =
        recording.spansList.mapNotNull { range ->
            val archive = archives[range.sourceId] ?: return@mapNotNull range.sourceId to "recorded source metadata is missing"
            val through = if (range.hasThroughCursor()) range.throughCursor else archive.cursor
            (range.sourceId to archive.error).takeIf {
                archive.error.isNotEmpty() && (archive.errorAt == 0L || archive.errorAt <= through)
            }
        }

    private fun diskBytes(): Long =
        archives.values.sumOf {
            it.segments.sumOf(Segment::bytes) + it.evidence.bytes +
                if (it.persisted) Files.size(it.directory.resolve(METADATA)) else 0
        } +
            recordings.values.sumOf { Files.size(recordingsDir.resolve("${it.id}.pb")) }

    private fun metadataReserve(): Long = METADATA_RESERVE + (recordings.values.maxOfOrNull { it.serializedSize.toLong() * 2 } ?: 0)

    /**
     * Unprotected evidence content stays within half of the rolling limit, so that screens cannot
     * push out the calls and logs that explain them. The content used longest ago goes first; its
     * entries stay and read as `EXPIRED`.
     */
    private fun evictEvidence() {
        if (!evidenceChanged) return
        evidenceChanged = false
        val lastUsed =
            archives.values.filter { it.evidence.bytes > 0 }.flatMap { archive ->
                val at = HashMap<String, Long>()
                archive.evidence.uses.values.forEach { use ->
                    val used = if (protected(archive, use)) Long.MAX_VALUE else use.at
                    use.files.forEach { if (it in archive.evidence) at[it] = maxOf(at[it] ?: 0L, used) }
                }
                at.filterValues { it != Long.MAX_VALUE }.map { (name, used) -> Triple(archive, name, used) }
            }
        unprotectedEvidence = lastUsed.sumOf { (archive, name, _) -> archive.evidence.size(name) }
        for ((archive, name, _) in lastUsed.sortedBy { it.third }) {
            if (unprotectedEvidence <= policy.maxBytes / 2) break
            unprotectedEvidence -= archive.evidence.size(name)
            archive.evidence.delete(name)
        }
    }

    private fun evict() {
        evictEvidence()
        val cutoff = now() - policy.maxAgeMs
        val candidates =
            archives.values
                .flatMap { archive ->
                    archive.segments.filterNot { protected(archive, it) }.map { archive to it }
                }.sortedBy { it.second.at }
        var total = candidates.sumOf { it.second.bytes }
        for ((archive, segment) in candidates) {
            if ((segment.at >= cutoff && total <= policy.maxBytes - unprotectedEvidence) || segment.path in readPins) continue
            Files.deleteIfExists(segment.path)
            archive.segments.remove(segment)
            archive.evidence.forget { it.cursor in segment.first..segment.last }
            evidenceChanged = true
            archive.removedAt = maxOf(archive.removedAt, segment.at)
            runCatching { save(archive) }
            total -= segment.bytes
        }
        val expired =
            archives.values.filter { archive ->
                archive.closed && archive.segments.isEmpty() && archive.lastAt < cutoff &&
                    recordings.values.none { recording -> recording.spansList.any { it.sourceId == archive.id } }
            }
        expired.forEach { archive ->
            archives.remove(archive.id)
            dirty.remove(archive)
            try {
                archive.evidence.deleteAll()
                Files.deleteIfExists(archive.directory.resolve(REDACTING))
                Files.deleteIfExists(archive.directory.resolve(METADATA))
                Files.deleteIfExists(archive.directory)
            } catch (error: Exception) {
                // A file Tap did not write, for example: not Tap's to delete, nor a reason to stop capturing.
                warning("expired history of ${archive.serial} could not be deleted (${error.message ?: error}); ${setAside(archive.directory)}")
            }
        }
    }

    private fun refreshPolicy() {
        try {
            val current = LoggingPolicy.read(stateDir)
            if (current != policy) evidenceChanged = true
            policy = current
            invalidPolicyWarned = false
        } catch (
            _: Exception,
        ) {
            if (!invalidPolicyWarned) warning("invalid logging policy; retaining last valid limits")
            invalidPolicyWarned = true
        }
    }

    private fun fail(
        archive: Archive,
        reason: String,
        cause: Exception? = null,
    ) {
        if (!archive.withheld) archive.error = reason
        archive.errorAt = minOf(archive.errorAt, archive.cursor)
        // The cause only here: it can name a path of this machine, and the history can be shared.
        warning("${archive.serial}: $reason" + if (cause == null) "" else " ($cause)")
        runCatching { save(archive) }
    }

    private fun save(archive: Archive) {
        if (!archive.persisted) return
        archive.saves++
        atomicProperties(archive.directory.resolve(METADATA), metadata(archive))
    }

    private fun metadata(archive: Archive) =
        Properties().apply {
            setProperty("owner", archive.owner)
            setProperty("serial", archive.serial)
            setProperty("cursor", archive.cursor.toString())
            setProperty("closed", archive.closed.toString())
            setProperty("error", archive.error)
            setProperty("error_at", archive.errorAt.toString())
            setProperty("clock_id", archive.clockId)
            setProperty("last_at", archive.lastAt.toString())
            setProperty("events", archive.events.toString())
            setProperty("removed_at", archive.removedAt.toString())
            setProperty("opened_at", archive.openedAt.toString())
        }

    private fun save(recording: LogRecording) = atomicPrivateFile(recordingsDir.resolve("${recording.id}.pb")) { recording.writeTo(it) }

    private fun purgePending(directory: Path) {
        Files.list(directory).use { paths ->
            paths.filter { it.fileName.toString().startsWith(".pending-") }.forEach {
                privateFile(it)
                Files.delete(it)
            }
        }
    }

    private fun load(path: Path): Properties {
        privateFile(path)
        return Properties().apply { Files.newInputStream(path).use { load(it) } }
    }

    private fun readSegment(
        path: Path,
        through: Long = Long.MAX_VALUE,
        recover: ((Long) -> Unit)? = null,
    ): List<LogEntry> {
        privateFile(path)
        val result = mutableListOf<LogEntry>()
        java.io.RandomAccessFile(path.toFile(), if (recover == null) "r" else "rw").use { file ->
            var committed = 0L
            while (file.filePointer < file.length()) {
                try {
                    val length = file.readInt()
                    if (length !in 0..MAX_ENTRY_BYTES) throw java.io.EOFException("invalid frame size")
                    val bytes = ByteArray(length)
                    file.readFully(bytes)
                    val entry = LogEntry.parseFrom(bytes)
                    if (entry.cursor <= 0 || (result.lastOrNull()?.cursor ?: 0) >= entry.cursor ||
                        entry.kindCase == LogEntry.KindCase.KIND_NOT_SET
                    ) {
                        throw java.io.IOException("invalid log frame")
                    }
                    result += entry
                    committed = file.filePointer
                    if (result.last().cursor >= through) break
                } catch (invalid: java.io.IOException) {
                    if (recover == null) throw invalid
                    recover(
                        result.lastOrNull()?.cursor?.plus(1) ?: path.fileName
                            .toString()
                            .removeSuffix(".pb")
                            .toLongOrNull() ?: 0,
                    )
                    file.setLength(committed)
                    file.fd.sync()
                    break
                }
            }
        }
        return result
    }

    companion object {
        /** The source error after a failed redaction: its kept entries are withheld from every read. */
        const val REDACTION_FAILED = "a redaction could not be applied to the kept entries; they are withheld"

        private const val METADATA = "archive.properties"

        /** In an archive's directory while a redaction rewrites it. */
        private const val REDACTING = "redacting"
        private const val SEGMENT_BYTES = 256 * 1024L
        private const val MAX_ENTRY_BYTES = 1024 * 1024
        private const val METADATA_RESERVE = 4096L
        private const val SYNC_INTERVAL_MS = 1_000L

        fun validName(name: String) {
            require(name.matches(Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,79}"))) {
                "recording name must be 1..80 ASCII letters/digits/dots/dashes/underscores, starting with a letter or digit"
            }
        }
    }
}
