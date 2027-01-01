package io.github.noamcohen48.tap.daemon.core

import io.github.noamcohen48.tap.api.v1.LogEntry
import io.github.noamcohen48.tap.api.v1.LogLine
import io.github.noamcohen48.tap.api.v1.LoggedEvent
import io.github.noamcohen48.tap.host.LogcatLine
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RetainedLogsTest {
    @TempDir lateinit var root: Path
    private var now = 10_000L

    private fun store(free: Long = Long.MAX_VALUE) = RetainedLogs(root, { now }, { free })

    private fun RetainedLogs.named(name: String): String = list().single { it.name == name }.id

    private fun policy(
        age: Long = 1_000,
        size: Long = 1_000_000,
        hard: Long = 2_000_000,
        free: Long = 0,
    ) = LoggingPolicy.write(root, LoggingPolicy(age, size, hard, free))

    private fun append(
        store: RetainedLogs,
        archive: RetainedLogs.Archive,
        cursor: Long,
        message: String = "entry-$cursor",
    ) = store.append(
        archive,
        LogEntry
            .newBuilder()
            .setCursor(cursor)
            .setHostTimeMs(now)
            .setLine(LogLine.newBuilder().setMessage(message))
            .build(),
    )

    @Test fun `default policy is one hour 256 MiB with a hard budget and disk reserve`() {
        assertEquals(LoggingPolicy(3_600_000, 268_435_456, 1_073_741_824, 268_435_456), LoggingPolicy.read(root))
        assertFailsWith<IllegalArgumentException> { LoggingPolicy(maxBytes = 200, hardBytes = 100) }
        assertFailsWith<IllegalArgumentException> { LoggingPolicy(maxAgeMs = 0) }
    }

    @Test fun `redacted entries survive detach and a new daemon instance`() {
        policy()
        val store = store()
        val a = store.open(UUID.randomUUID().toString(), "owner", "device")
        val log = DeviceLog(retained = store, archive = a)
        log.line(LogcatLine(100, 10001, 1, 1, 'I', "App", "password=secret-value"))
        log.close()
        val next = store()
        val saved = next.entries(next.archive(a.id, "owner"))
        assertEquals("password=<redacted>", saved.single().line.message)
        Files.walk(root).use { files ->
            files.filter(Files::isRegularFile).forEach { assertFalse(String(Files.readAllBytes(it)).contains("secret-value")) }
        }
        assertFailsWith<NotOwnerException> { next.archive(a.id, "another-owner") }
    }

    @Test fun `late redaction rewrites previously persisted segments`() {
        policy()
        val store = store()
        val a = store.open(UUID.randomUUID().toString(), "owner", "device")
        val log = DeviceLog(retained = store, archive = a)
        log.line(LogcatLine(100, 10001, 1, 1, 'I', "App", "custom confidential-value"))
        log.redactor.literal("confidential-value")
        assertEquals(
            "custom <redacted>",
            store
                .entries(a)
                .single()
                .line.message,
        )
        log.close()
        Files.walk(root).use { files ->
            files.filter(Files::isRegularFile).forEach { assertFalse(String(Files.readAllBytes(it)).contains("confidential-value")) }
        }
    }

    @Test fun `a marker is stored masked and a late rule rewrites it`() {
        policy()
        val store = store()
        val a = store.open(UUID.randomUUID().toString(), "owner", "device")
        val log = DeviceLog(retained = store, archive = a)
        log.mark("login password=secret-value")
        val late = log.mark("pays with confidential-value").cursor
        log.redactor.literal("confidential-value")
        assertEquals(listOf("login password=<redacted>", "pays with <redacted>"), store.entries(a).map { it.marker })
        assertEquals(late, log.read(LogStart.Marker("pays with confidential-value")).backlog.single().cursor)
        log.close()
        Files.walk(root).use { files ->
            files.filter(Files::isRegularFile).forEach {
                val kept = String(Files.readAllBytes(it))
                assertFalse(kept.contains("secret-value") || kept.contains("confidential-value"))
            }
        }
    }

    @Test fun `a rule added while an entry is being redacted reaches that entry`() {
        policy()
        val store = store()
        val a = store.open(UUID.randomUUID().toString(), "owner", "device")
        val redactor = LogRedactor()
        val event = LoggedEvent.newBuilder().setSerial("device").build()
        redactor.changed = { store.redact(a) { it.toBuilder().setEvent(it.event.toBuilder().setAttachedDeviceId(redactor.redact(it.event.attachedDeviceId))).build() } }
        lateinit var rule: Thread
        store.appendEvent(a, event) {
            // The rule arrives after this entry was redacted without it and before it is kept.
            val old = it.toBuilder().setAttachedDeviceId(redactor.redact("late-secret")).build()
            rule = kotlin.concurrent.thread { redactor.literal("late-secret") }
            while (rule.state != Thread.State.BLOCKED) Thread.sleep(1)
            old
        }
        rule.join()
        assertEquals(listOf("<redacted>"), store.entries(a).map { it.event.attachedDeviceId })
    }

    @Test fun `entries withheld for a failed redaction stay withheld after a later failure and a restart`() {
        policy()
        val store = store()
        val a = store.open(UUID.randomUUID().toString(), "owner", "device")
        append(store, a, 1, "secret-value")
        assertFailsWith<DaemonPreconditionException> { store.redact(a) { error("disk full") } }
        store.close(a, "device disconnected")
        assertFailsWith<RedactionFailedException> { store.entries(a) }
        assertEquals(RetainedLogs.REDACTION_FAILED, a.error)
        val next = store()
        assertFailsWith<RedactionFailedException> { next.entries(next.archive(a.id, "owner")) }
    }

    @Test fun `entries are withheld after a daemon that ended while it redacted them`() {
        policy()
        val store = store()
        val a = store.open(UUID.randomUUID().toString(), "owner", "device")
        append(store, a, 1, "secret-value")
        // As a kill or a full disk leaves it: the rule is known, nothing was rewritten and nothing more could be saved.
        store.redact(a) { entry ->
            val left = store()
            assertFailsWith<RedactionFailedException> { left.entries(left.archive(a.id, "owner")) }
            entry
        }
    }

    @Test fun `a finished redaction leaves the entries readable after a restart`() {
        policy()
        val store = store()
        val a = store.open(UUID.randomUUID().toString(), "owner", "device")
        append(store, a, 1, "secret-value")
        store.redact(a) { it }
        store.close(a)
        val next = store()
        assertEquals(1, next.entries(next.archive(a.id, "owner")).size)
    }

    @Test fun `an interrupted write does not make withheld entries readable`() {
        policy()
        val store = store()
        val a = store.open(UUID.randomUUID().toString(), "owner", "device")
        append(store, a, 1, "secret-value")
        assertFailsWith<DaemonPreconditionException> { store.redact(a) { error("disk full") } }
        Files.write(a.segments.single().path, byteArrayOf(0, 0), java.nio.file.StandardOpenOption.APPEND)
        val next = store()
        assertFailsWith<RedactionFailedException> { next.entries(next.archive(a.id, "owner")) }
    }

    @Test fun `rolling age eviction does not evict a protected recording`() {
        policy()
        val store = store()
        val ordinary = store.open(UUID.randomUUID().toString(), "owner", "ordinary")
        val pinned = store.open(UUID.randomUUID().toString(), "owner", "pinned")
        append(store, pinned, 1)
        store.start("checkout", "owner", listOf(pinned.id))
        append(store, pinned, 2)
        append(store, ordinary, 1)
        store.stop(store.named("checkout"))
        now += 2_000
        assertTrue(store.entries(ordinary).isEmpty())
        assertEquals(listOf(2L), store.entries(pinned, store.named("checkout")).map { it.cursor })
        store.delete(store.named("checkout"))
        assertTrue(store.entries(pinned).isEmpty())
    }

    @Test fun `policy changes apply live and byte limits are global across devices`() {
        policy()
        val store = store()
        val a = store.open(UUID.randomUUID().toString(), "owner", "a")
        val b = store.open(UUID.randomUUID().toString(), "owner", "b")
        append(store, a, 1, "a".repeat(100))
        now++
        append(store, b, 1, "b".repeat(100))
        policy(size = 150)
        assertTrue(store.entries(a).isEmpty())
        assertEquals(1, store.entries(b).size)
    }

    @Test fun `recording start does not restart capture and stop freezes its boundary`() {
        policy()
        val store = store()
        val a = store.open(UUID.randomUUID().toString(), "owner", "a")
        append(store, a, 1)
        assertEquals(
            1,
            store
                .start("r", "owner", listOf(a.id))
                .spansList
                .single()
                .afterCursor,
        )
        append(store, a, 2)
        val stopped = store.stop(store.named("r"))
        assertEquals("", stopped.captureError)
        append(store, a, 3)
        val repeated = store.stop(store.named("r"))
        assertEquals(stopped.toBuilder().clearRetainedBytes().build(), repeated.toBuilder().clearRetainedBytes().build())
        assertTrue(stopped.retainedBytes > 0)
        assertTrue(repeated.retainedBytes >= stopped.retainedBytes) // Shared segment tails can grow after stop.
        assertEquals(listOf(2L), store.entries(a, store.named("r")).map { it.cursor })
        assertEquals(listOf(1L, 2L, 3L), store.entries(a).map { it.cursor })
    }

    @Test fun `hard disk limit reports incomplete capture without evicting pinned evidence`() {
        policy(size = 150, hard = 6000)
        val store = store()
        val a = store.open(UUID.randomUUID().toString(), "owner", "a")
        store.start("r", "owner", listOf(a.id))
        append(store, a, 1, "a".repeat(1000))
        append(store, a, 2, "b".repeat(1000))
        assertTrue(a.error.contains("hard storage"))
        assertEquals(1, store.entries(a, store.named("r")).size)
        assertNotEquals("", store.errors(store.stop(store.named("r"))))
        assertTrue(store.errors(store.list().single()).isNotEmpty())
    }

    @Test fun `free space reserve refuses recording start`() {
        policy(free = 100)
        val store = store(free = 99)
        val a = store.open(UUID.randomUUID().toString(), "owner", "a")
        assertFailsWith<HistoryRecordingStateException> { store.start("r", "owner", listOf(a.id)) }
        assertTrue(store.list().isEmpty())
    }

    @Test fun `an open capture is synced in the background without a close or a marker`() {
        policy()
        val store = store()
        val a = store.open(UUID.randomUUID().toString(), "owner", "a")
        append(store, a, 1)
        append(store, a, 2)
        val metadata = a.directory.resolve("archive.properties")
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!Files.readString(metadata).contains("cursor=2") && System.nanoTime() < deadline) Thread.sleep(50)
        assertTrue(Files.readString(metadata).contains("cursor=2"), Files.readString(metadata))
    }

    /** A store whose background sync waits in the disk, from [reached] until [release]. */
    private class SlowDisk(root: Path, now: () -> Long) {
        val reached = CountDownLatch(1)
        private val released = CountDownLatch(1)

        @Volatile private var sync: Thread? = null
        val forced = CopyOnWriteArrayList<Path>()
        val store =
            RetainedLogs(root, now, { Long.MAX_VALUE }, force = { path ->
                if (Thread.currentThread().name == "tap-history-sync") {
                    sync = Thread.currentThread()
                    reached.countDown()
                    released.await(10, TimeUnit.SECONDS)
                }
                forced.add(path)
            })

        fun release() = released.countDown()

        /** Lets the background sync go on and waits for its end, so that it writes nothing after the test. */
        fun finish() {
            release()
            val thread = checkNotNull(sync)
            thread.join(10_000)
            assertFalse(thread.isAlive, "the background sync did not end")
        }
    }

    @Test fun `an entry is appended while the background sync waits for the disk`() {
        policy()
        val disk = SlowDisk(root) { now }
        val a = disk.store.open(UUID.randomUUID().toString(), "owner", "a")
        append(disk.store, a, 1)
        assertTrue(disk.reached.await(10, TimeUnit.SECONDS))

        val append = CompletableFuture.runAsync { append(disk.store, a, 2) }
        try {
            append.get(5, TimeUnit.SECONDS)
        } finally {
            disk.release()
        }
        disk.finish()

        val metadata = a.directory.resolve("archive.properties")
        assertTrue(Files.readString(metadata).contains("cursor=2"), Files.readString(metadata))
    }

    @Test fun `a sync while the background one waits for the disk does it all itself`() {
        policy()
        val disk = SlowDisk(root) { now }
        val a = disk.store.open(UUID.randomUUID().toString(), "owner", "a")
        append(disk.store, a, 1)
        assertTrue(disk.reached.await(10, TimeUnit.SECONDS))

        disk.store.sync(a)

        val forced = disk.forced.size
        val metadata = Files.readString(a.directory.resolve("archive.properties"))
        disk.finish()
        assertEquals(1, forced)
        assertTrue(metadata.contains("cursor=1"), metadata)
    }

    @Test fun `a background sync does not put older metadata over a close`() {
        policy()
        val disk = SlowDisk(root) { now }
        val a = disk.store.open(UUID.randomUUID().toString(), "owner", "a")
        append(disk.store, a, 1)
        assertTrue(disk.reached.await(10, TimeUnit.SECONDS))

        disk.store.close(a)
        disk.finish()

        assertTrue(Files.readString(a.directory.resolve("archive.properties")).contains("closed=true"))
    }

    @Test fun `restart finalizes open recordings as incomplete and keeps protected data`() {
        policy()
        val store = store()
        val a = store.open(UUID.randomUUID().toString(), "owner", "a")
        store.start("r", "owner", listOf(a.id))
        append(store, a, 1)
        now += 2_000
        val restarted = store()
        val recording = restarted.list().single()
        assertTrue(recording.hasStoppedAtMs())
        assertNotEquals("", recording.captureError)
        assertTrue(recording.captureError.contains("restart"))
        assertEquals(1, restarted.entries(restarted.archive(a.id, "owner"), recording.id).size)
    }

    @Test fun `a torn tail keeps committed evidence and marks the recording incomplete`() {
        policy()
        val store = store()
        val a = store.open(UUID.randomUUID().toString(), "owner", "a")
        store.start("r", "owner", listOf(a.id))
        append(store, a, 1)
        java.io
            .FileOutputStream(
                a.segments
                    .single()
                    .path
                    .toFile(),
                true,
            ).use { it.write(byteArrayOf(0, 0, 1)) }
        val recovered = store()
        assertEquals(listOf(1L), recovered.entries(recovered.archive(a.id, "owner"), recovered.named("r")).map { it.cursor })
        assertNotEquals("", recovered.list().single().captureError)
    }

    @Test fun `a torn first frame leaves no undeletable archive or startup failure`() {
        policy()
        val store = store()
        val a = store.open(UUID.randomUUID().toString(), "owner", "a")
        atomicPrivateFile(a.directory.resolve("00000000000000000001.pb")) { it.write(byteArrayOf(0, 0, 1)) }
        store.close(a)
        val recovered = store()
        assertTrue(recovered.entries(recovered.archive(a.id, "owner")).isEmpty())
        now += 2_000
        recovered.maintain()
        assertFalse(Files.exists(a.directory))
        assertTrue(store().archives("").isEmpty())
    }

    @Test fun `history that cannot be read is set aside and the rest still loads`() {
        policy(age = 1_000_000)
        val store = store()
        val healthy = store.open(UUID.randomUUID().toString(), "owner", "healthy")
        append(store, healthy, 1)
        val noMetadata = store.open(UUID.randomUUID().toString(), "owner", "no metadata")
        append(store, noMetadata, 1)
        val emptyMetadata = store.open(UUID.randomUUID().toString(), "owner", "empty metadata")
        val open = store.open(UUID.randomUUID().toString(), "owner", "open to others")
        store.start("kept", "owner", listOf(healthy.id))
        store.stop(store.named("kept"))
        listOf(healthy, noMetadata, emptyMetadata, open).forEach { store.close(it) }
        Files.delete(noMetadata.directory.resolve("archive.properties"))
        Files.write(emptyMetadata.directory.resolve("archive.properties"), byteArrayOf())
        Files.setPosixFilePermissions(open.directory, PosixFilePermissions.fromString("rwxr-xr-x"))
        val recording = root.resolve("history-logs/recordings/${UUID.randomUUID()}.pb")
        atomicPrivateFile(recording) { it.write(byteArrayOf(1, 2, 3)) }

        val warnings = mutableListOf<String>()
        val recovered = RetainedLogs(root, { now }, { Long.MAX_VALUE }, warnings::add)
        assertEquals(listOf(healthy.id), recovered.archives("").map { it.id })
        assertEquals(listOf(1L), recovered.entries(recovered.archive(healthy.id, "owner")).map { it.cursor })
        assertEquals(listOf("kept"), recovered.list().map { it.name })
        assertEquals(4, warnings.size, warnings.toString())
        listOf(noMetadata.directory, emptyMetadata.directory, open.directory, recording).forEach { damaged ->
            assertFalse(Files.exists(damaged))
            val aside = damaged.resolveSibling("damaged-${damaged.fileName}-$now")
            assertTrue(Files.exists(aside), "$aside")
            assertTrue(warnings.any { "kept as $aside" in it }, warnings.toString())
        }
        // Set aside once: the next start has nothing to report.
        warnings.clear()
        RetainedLogs(root, { now }, { Long.MAX_VALUE }, warnings::add)
        assertEquals(emptyList(), warnings)
    }

    @Test fun `a file Tap did not write does not stop expiry, capture or the next start`() {
        policy()
        val warnings = mutableListOf<String>()
        val store = RetainedLogs(root, { now }, { Long.MAX_VALUE }, warnings::add)
        val old = store.open(UUID.randomUUID().toString(), "owner", "old")
        append(store, old, 1)
        store.close(old)
        Files.writeString(old.directory.resolve("notes.txt"), "mine")
        now += 2_000
        val current = store.open(UUID.randomUUID().toString(), "owner", "current")
        append(store, current, 1)
        assertEquals("", current.error)
        assertEquals(listOf(current.id), store.archives("owner").map { it.id })
        val aside = old.directory.resolveSibling("damaged-${old.id}-$now")
        assertEquals("mine", Files.readString(aside.resolve("notes.txt")))
        assertTrue(warnings.single().contains(aside.toString()))
        store.close(current)
        assertEquals(1, store().entries(store().archive(current.id, "owner")).size)
    }

    @Test fun `corruption of a later segment downgrades an already stopped range`() {
        policy(age = 1_000_000)
        val store = store()
        val a = store.open(UUID.randomUUID().toString(), "owner", "a")
        append(store, a, 1000)
        store.start("r", "owner", listOf(a.id))
        now += 60_000
        append(store, a, 1001)
        assertEquals("", store.stop(store.named("r")).captureError)
        store.close(a)
        java.io
            .RandomAccessFile(
                a.segments
                    .last()
                    .path
                    .toFile(),
                "rw",
            ).use {
                it.setLength(2)
                it.fd.sync()
            }
        val recovered = store()
        assertNotEquals("", recovered.errors(recovered.list().single()))
        assertNotEquals("", recovered.errors(recovered.stop(recovered.named("r"))))
    }

    @Test fun `markers are not acknowledged as durable after storage exhaustion`() {
        policy()
        val store = store()
        val a = store.open(UUID.randomUUID().toString(), "owner", "a")
        val log = DeviceLog(retained = store, archive = a)
        policy(size = 1, hard = 1)
        assertFailsWith<DaemonPreconditionException> { log.mark("not-retained") }
        assertTrue(store.entries(a).isEmpty())
    }

    @Test fun `read snapshots hold files without copying all history and release eviction`() {
        policy()
        val store = store()
        val a = store.open(UUID.randomUUID().toString(), "owner", "a")
        append(store, a, 1)
        val snapshot = store.snapshot(a)
        now += 2_000
        store.maintain()
        assertEquals(listOf(1L), snapshot.entries().map { it.cursor }.toList())
        snapshot.close()
        assertTrue(store.entries(a).isEmpty())
    }

    @Test fun `policy age hides old unprotected entries sharing a protected segment`() {
        policy()
        val store = store()
        val a = store.open(UUID.randomUUID().toString(), "owner", "a")
        append(store, a, 1)
        store.start("r", "owner", listOf(a.id))
        append(store, a, 2)
        store.stop(store.named("r"))
        now += 2_000
        assertEquals(listOf(2L), store.entries(a).map { it.cursor })
    }

    @Test fun `later storage failures do not invalidate an already stopped range`() {
        policy()
        val store = store()
        val a = store.open(UUID.randomUUID().toString(), "owner", "a")
        store.start("r", "owner", listOf(a.id))
        append(store, a, 1)
        store.stop(store.named("r"))
        policy(size = 1, hard = 1)
        append(store, a, 2)
        assertEquals("", store.list().single().captureError)
        assertEquals("", store.captureError(a, store.named("r")))
    }

    @Test fun `a capture gap is an entry in the recording, not a recording error`() {
        policy()
        val store = store()
        val a = store.open(UUID.randomUUID().toString(), "owner", "a")
        val log = DeviceLog(retained = store, archive = a)
        val recording = store.start("r", "owner", listOf(a.id))
        log.interrupted("device disconnected")
        assertEquals("", store.stop(recording.id).captureError)
        assertEquals(listOf("device disconnected"), store.entries(a, recording.id).filter { it.hasGap() }.map { it.gap })
    }

    @Test fun `names cannot escape storage and active recordings cannot be deleted`() {
        policy()
        val store = store()
        val a = store.open(UUID.randomUUID().toString(), "owner", "a")
        assertFailsWith<IllegalArgumentException> { store.start("../outside", "owner", listOf(a.id)) }
        store.start("r", "owner", listOf(a.id))
        assertFailsWith<HistoryRecordingStateException> { store.start("r", "owner", listOf(a.id)) }
        assertFailsWith<HistoryRecordingStateException> { store.delete(store.named("r")) }
    }
}

/** The id of the recording named [name]; recordings are addressed by id. */
internal fun RetainedLogs.named(name: String): String = list().single { it.name == name }.id

/** What a recording reports missing, as one string (empty: nothing). */
internal fun RetainedLogs.errors(recording: io.github.noamcohen48.tap.daemon.storage.StoredRecording): String =
    issues(recording).joinToString("; ") { it.second }
