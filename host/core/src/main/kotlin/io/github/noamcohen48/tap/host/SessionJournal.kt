package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.protocol.ENGINE_VERSION
import kotlinx.coroutines.delay
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.Base64

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class SessionJournal(
    val version: Int = 1,
    val state: JournalState,
    val serial: String,
    val bootId: String,
    val sessionId: String,
    val generation: Long,
    val devicePort: Int,
    val hostPort: Int? = null,
    val driverPid: Int? = null,
    val driverStartToken: String? = null,
    val driverInstanceId: String? = null,
    val quarantineReason: String? = null,
    val resetRequired: Boolean = false,
    val resetStartedBootId: String? = null,
    val updatedAtEpochMs: Long = System.currentTimeMillis(),
    /**
     * Device state the session changed, as it was before ([SavedState]); empty once restored.
     * Left out of the file while empty, so a journal without changes reads the same to an
     * older engine.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val savedState: List<SavedState> = emptyList(),
    /**
     * QUARANTINED only because [savedState] did not read back after it was written (a setting
     * the device or another writer changed again, an ADB failure mid-restore): nothing else about
     * the device is unproven. The next attach, or `tap doctor --fix`, stops the driver, writes the
     * state again and, once it reads back, closes the journal: the device is back in service.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val restoreRetryable: Boolean = false,
    /**
     * Set on the records of a session that attached a quarantined device to inspect it
     * (`DeviceSessionConfig.inspectQuarantined`): the quarantine's reason. Close, and recovery after
     * a crash, put the device back in QUARANTINED with it; only unquarantine lifts it.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val inspectedQuarantine: String? = null,
    /** Clean session ended, UiAutomation destroyed; only the owning daemon may reuse the runtime.
     * The device lock is free. Other processes stop it and remove its exact forward on attach. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val runtimeIdle: Boolean = false,
    /** Intent recorded before a shell helper may register a device-wide microphone policy. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val microphoneToken: String? = null,
    /** The device the session ran on, to tell another one at the same serial from a reboot; null when it was not read. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val deviceIdentity: DeviceIdentity? = null,
    /** A process of this host may still act on [serial], whichever device is there now. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val hostProcessUncertain: Boolean = false,
)

@Serializable
enum class JournalState {
    CREATING,
    ACTIVE,
    READY,
    BROKEN,
    QUARANTINED,
    CLOSED,
}

/** The per-serial lock was still held by another session at the deadline. */
class DeviceBusyException(
    val serial: String,
    val waitedMs: Long,
    /** The process that holds the device when it is not this one, such as the Tap server of another version. */
    val holderPid: Long? = null,
) : TapHostException(
        "Device $serial is in use by another session" +
            (if (holderPid != null) " of process $holderPid (`tap status` lists the Tap servers)" else "") +
            if (waitedMs > 0) " (waited ${waitedMs}ms)" else "",
    )

private const val LEASE_POLL_MS = 200L

class SessionJournalStore(
    root: Path,
    private val serial: String,
) {
    private val json =
        Json {
            ignoreUnknownKeys = false
            encodeDefaults = true
        }
    private val encodedSerial =
        Base64
            .getUrlEncoder()
            .withoutPadding()
            .encodeToString(serial.encodeToByteArray())
    private val directory = root.toAbsolutePath()
    private val journalPath = directory.resolve("$encodedSerial.json")

    /** The journal record's file (`<base64url(serial)>.json`), for telling a person what to remove. */
    val file: Path get() = journalPath
    private val lockPath = directory.resolve("$encodedSerial.lock")

    /**
     * The version of the engine that wrote the journal last, for [ForeignJournalException] to name.
     * Beside the journal and not in it: a new field there would make older engines refuse the record.
     */
    private val enginePath = directory.resolve("$encodedSerial.engine")

    private val lockFile: LockFile

    init {
        Files.createDirectories(directory)
        lockFile = lockFiles.computeIfAbsent(directory.toRealPath().resolve(lockPath.fileName)) { LockFile() }
    }

    /**
     * A lock file as this JVM uses it. POSIX drops a process's locks on a file as soon as the
     * process closes *any* descriptor of it. So the file is opened and closed only under this
     * object's monitor, and never while this JVM holds its lock.
     */
    private class LockFile {
        var held = false
    }

    /**
     * Takes the exclusive per-serial lock (`<serial>.lock`), waiting up to [timeoutMs] for another
     * holder — in this or any other process — to let go. This lock is what makes the journal's
     * read-modify-write (generation bump, forward cleanup, quarantine) safe; the OS releases it
     * if the holder dies. Throws [DeviceBusyException] when it is still held at the deadline.
     */
    suspend fun acquireLease(timeoutMs: Long = 0): AutoCloseable {
        val deadline =
            System.nanoTime() +
                java.util.concurrent.TimeUnit.MILLISECONDS
                    .toNanos(timeoutMs.coerceAtLeast(0))
        while (true) {
            tryLease()?.let { return it }
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) throw DeviceBusyException(serial, timeoutMs, otherHolder())
            delay(
                minOf(
                    LEASE_POLL_MS,
                    java.util.concurrent.TimeUnit.NANOSECONDS
                        .toMillis(remaining)
                        .coerceAtLeast(1),
                ),
            )
        }
    }

    /** The lock when nobody holds it, null when this or another process does. */
    private fun tryLease(): AutoCloseable? =
        synchronized(lockFile) {
            if (lockFile.held) return null
            val channel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE)
            try {
                if (channel.tryLock() == null) {
                    channel.close()
                    return null
                }
                recordHolder(channel, ProcessHandle.current().pid().toString())
            } catch (error: Throwable) {
                channel.close()
                throw error
            }
            lockFile.held = true
            var closed = false
            AutoCloseable {
                synchronized(lockFile) {
                    if (!closed) {
                        closed = true
                        runCatching { recordHolder(channel, "") }
                        // Closing the only descriptor releases the lock.
                        channel.close()
                        lockFile.held = false
                    }
                }
            }
        }

    /**
     * Advisory: whether a live process recorded itself as this serial's lock holder. It reads the
     * holder PID the lock file carries instead of taking the lock, so it never makes a concurrent
     * [acquireLease] fail; the answer can be stale by the time the caller acts on it. A holder that
     * died without releasing left a PID that is no longer alive, which reads as free.
     */
    fun isLeased(): Boolean {
        synchronized(lockFile) { if (lockFile.held) return true }
        return otherHolder() != null
    }

    /** The live process, other than this one, that recorded itself as this serial's lock holder. */
    private fun otherHolder(): Long? =
        synchronized(lockFile) {
            if (lockFile.held) return null
            runCatching { Files.readString(lockPath).trim().toLongOrNull() }.getOrNull()
        }?.takeIf { pid -> ProcessHandle.of(pid).map { it.isAlive }.orElse(false) }

    private fun recordHolder(
        channel: FileChannel,
        holder: String,
    ) {
        channel.truncate(0)
        channel.write(java.nio.ByteBuffer.wrap(holder.encodeToByteArray()), 0)
    }

    /**
     * The current record, null when there is none; unreadable or invalid content is a
     * [CorruptJournalException] (recovery then preserves it and quarantines).
     *
     * A record with fields this engine does not know was written by another engine. A CLOSED one
     * owes the device nothing, so it reads without them; an open one is a
     * [ForeignJournalException], which recovery leaves on disk.
     */
    fun read(): SessionJournal? {
        if (!Files.exists(journalPath)) return null
        val text = Files.readString(journalPath)
        return try {
            json.decodeFromString<SessionJournal>(text).also(::validate)
        } catch (strict: Exception) {
            val lenient =
                runCatching { lenientJson.decodeFromString<SessionJournal>(text).also(::validate) }.getOrNull()
                    ?: throw CorruptJournalException(serial, "Corrupt session journal: $journalPath", strict)
            if (lenient.state == JournalState.CLOSED) return lenient
            throw ForeignJournalException(serial, unknownFields(text), writtenBy(), strict)
        }
    }

    private companion object {
        val lockFiles = java.util.concurrent.ConcurrentHashMap<Path, LockFile>()
        val ENGINE = Regex("[0-9A-Za-z.+-]{1,64}")
    }

    private val lenientJson = Json(json) { ignoreUnknownKeys = true }

    /** The top-level keys of [text] that [SessionJournal] does not have; empty when only nested ones differ. */
    private fun unknownFields(text: String): List<String> {
        val known = SessionJournal.serializer().descriptor.let { d -> (0 until d.elementsCount).map(d::getElementName).toSet() }
        return runCatching {
            json
                .parseToJsonElement(text)
                .jsonObject.keys
                .filterNot { it in known }
                .sorted()
        }.getOrDefault(emptyList())
    }

    fun preserveCorrupt(): Path? {
        if (!Files.exists(journalPath)) return null
        val destination = directory.resolve("$encodedSerial.corrupt-${System.currentTimeMillis()}.json")
        Files.copy(journalPath, destination)
        FileChannel.open(destination, StandardOpenOption.READ).use { it.force(true) }
        FileChannel.open(directory, StandardOpenOption.READ).use { it.force(true) }
        return destination
    }

    fun write(record: SessionJournal) {
        validate(record)
        if (Files.exists(journalPath)) {
            val previous = read()
            require(previous == null || record.generation >= previous.generation) {
                "Session generation regressed"
            }
            require(
                previous == null || record.generation != previous.generation ||
                    record.sessionId == previous.sessionId,
            ) { "Session identity changed without advancing generation ${record.generation}" }
        }
        writeAtomically(record)
    }

    fun replaceCorruptWith(record: SessionJournal) {
        validate(record)
        writeAtomically(record)
    }

    private fun validate(record: SessionJournal) {
        require(record.version == 1)
        require(record.serial == serial)
        require(record.bootId.isNotBlank())
        require(record.sessionId.isNotBlank())
        require(record.generation >= 0)
        require(record.devicePort in 1..65535)
        require(record.hostPort == null || record.hostPort in 1..65535)
        require(!record.resetRequired || record.state == JournalState.QUARANTINED)
        require(!record.resetRequired || !record.quarantineReason.isNullOrBlank())
        require(record.resetStartedBootId == null || record.resetRequired)
        require(record.resetStartedBootId == null || record.resetStartedBootId == record.bootId)
        require(
            !record.restoreRetryable ||
                (record.state == JournalState.QUARANTINED && record.savedState.isNotEmpty() && !record.resetRequired),
        )
        require(record.inspectedQuarantine == null || record.state != JournalState.QUARANTINED)
        record.microphoneToken?.let { require(MICROPHONE_TOKEN.matches(it) && record.state != JournalState.CLOSED) }
        require(
            !record.runtimeIdle || (
                record.state == JournalState.CLOSED && record.savedState.isEmpty() &&
                    record.hostPort != null && record.driverPid != null && record.driverStartToken != null &&
                    record.driverInstanceId != null
            ),
        )
        record.savedState.forEach { StateKey.parse(it.key) }
    }

    private fun writtenBy(): String? = runCatching { Files.readString(enginePath).trim() }.getOrNull()?.takeIf(ENGINE::matches)

    private fun writeAtomically(record: SessionJournal) {
        // Before the journal: a crash between the two then names an engine that reads the old record too.
        if (writtenBy() != ENGINE_VERSION) Files.writeString(enginePath, ENGINE_VERSION)
        val temporary = Files.createTempFile(directory, "$encodedSerial-", ".tmp")
        try {
            FileChannel
                .open(
                    temporary,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                ).use { channel ->
                    val bytes = json.encodeToString(record).encodeToByteArray()
                    val buffer = java.nio.ByteBuffer.wrap(bytes)
                    while (buffer.hasRemaining()) channel.write(buffer)
                    channel.force(true)
                }
            Files.move(
                temporary,
                journalPath,
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
            FileChannel.open(directory, StandardOpenOption.READ).use { it.force(true) }
        } finally {
            Files.deleteIfExists(temporary)
        }
    }
}
