package io.github.noamcohen48.tap.host

import java.nio.file.Files
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class SessionJournalTest {
    @Test
    fun persistsAndRejectsGenerationRegression() {
        val root = Files.createTempDirectory("tap-journal-test")
        val store = SessionJournalStore(root, "serial")
        val record = record(generation = 2)
        store.write(record)

        assertEquals(record, store.read())
        assertFailsWith<IllegalArgumentException> {
            store.write(record(generation = 1))
        }
    }

    @Test
    fun sessionReplacementRequiresNewGeneration() {
        val root = Files.createTempDirectory("tap-journal-identity-test")
        val store = SessionJournalStore(root, "serial")
        store.write(record(generation = 2, sessionId = "first"))

        assertFailsWith<IllegalArgumentException> {
            store.write(record(generation = 2, sessionId = "second"))
        }
    }

    @Test
    fun preservesCorruptEvidenceAndAtomicallyQuarantines() {
        val root = Files.createTempDirectory("tap-corrupt-journal-test")
        val store = SessionJournalStore(root, "serial")
        store.write(record(generation = 1))
        val journal = Files.list(root).use { paths ->
            paths.filter { it.fileName.toString().endsWith(".json") }.findFirst().orElseThrow()
        }
        Files.writeString(journal, "not-json")

        assertFailsWith<CorruptJournalException> { store.read() }
        val evidence = store.preserveCorrupt()
        val quarantined = record(generation = 0).copy(state = JournalState.QUARANTINED)
        store.replaceCorruptWith(quarantined)

        assertEquals(quarantined, store.read())
        check(evidence != null && Files.readString(evidence) == "not-json")
    }

    @Test
    fun resetRecoveryStartsAndRetriesOnTheQuarantinedBoot() {
        val quarantined = resetRecord()
        assertEquals(ResetRecoveryAction.REBOOT, resetRecoveryAction(quarantined, "boot"))
        assertEquals(
            ResetRecoveryAction.REBOOT,
            resetRecoveryAction(quarantined.copy(resetStartedBootId = "boot"), "boot"),
        )
    }

    @Test
    fun resetRecoveryCompletesOnlyAfterDurablyStartedBootChange() {
        val quarantined = resetRecord()
        assertFailsWith<IllegalArgumentException> {
            resetRecoveryAction(quarantined, "new-boot")
        }
        assertEquals(
            ResetRecoveryAction.COMPLETE,
            resetRecoveryAction(quarantined.copy(resetStartedBootId = "boot"), "new-boot"),
        )
    }

    @Test
    fun rejectsResetOriginDifferentFromQuarantinedBoot() {
        val root = Files.createTempDirectory("tap-reset-origin-test")
        val store = SessionJournalStore(root, "serial")

        assertFailsWith<IllegalArgumentException> {
            store.write(resetRecord().copy(resetStartedBootId = "other-boot"))
        }
    }

    @Test
    fun leaseIsExclusiveAndTheProbeDoesNotTakeIt() = runBlocking<Unit> {
        val root = Files.createTempDirectory("tap-lease-test")
        val store = SessionJournalStore(root, "serial")
        assertFalse(store.isLeased())

        val lease = store.acquireLease()
        assertTrue(store.isLeased())
        // The probe only reads the holder record: probing never makes an acquirer fail.
        val other = SessionJournalStore(root, "serial")
        assertTrue(other.isLeased())
        val busy = assertFailsWith<DeviceBusyException> { other.acquireLease(timeoutMs = 300) }
        assertEquals(300, busy.waitedMs)

        lease.close()
        assertFalse(store.isLeased())
        other.acquireLease().close()
    }

    /** POSIX drops a process's locks on a file when it closes any descriptor of it. */
    @Test
    fun askingAboutAHeldLeaseDoesNotFreeItForAnotherProcess() = runBlocking<Unit> {
        val root = Files.createTempDirectory("tap-lease-process-test")
        val lease = SessionJournalStore(root, "serial").acquireLease()
        assertFalse(anotherProcessLeases(root), "held")
        assertTrue(SessionJournalStore(root, "serial").isLeased())
        assertFailsWith<DeviceBusyException> { SessionJournalStore(root, "serial").acquireLease() }
        assertFalse(anotherProcessLeases(root), "still held after this process asked about it")
        lease.close()
        assertTrue(anotherProcessLeases(root))
        SessionJournalStore(root, "serial").acquireLease().close()
    }

    private fun anotherProcessLeases(root: java.nio.file.Path): Boolean =
        ProcessBuilder(
            java.nio.file.Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-cp", System.getProperty("java.class.path"), LeaseProcess::class.java.name, root.toString(),
        ).inheritIO().start().waitFor() == 0

    @Test
    fun aHolderThatDiedReadsAsFree() {
        val root = Files.createTempDirectory("tap-lease-dead-holder-test")
        val store = SessionJournalStore(root, "serial")
        val dead = ProcessBuilder("true").start().apply { waitFor() }.pid()
        Files.writeString(root.resolve(Base64.getUrlEncoder().withoutPadding().encodeToString("serial".encodeToByteArray()) + ".lock"), "$dead")
        assertFalse(store.isLeased())
    }

    private fun resetRecord() = record(generation = 3).copy(
        state = JournalState.QUARANTINED,
        quarantineReason = "UNINTERRUPTIBLE_MUTATION_RESET_REQUIRED",
        resetRequired = true,
    )

    @Test
    fun aClosedRecordOfAnotherEngineReadsWithoutItsUnknownFields() {
        val store = SessionJournalStore(Files.createTempDirectory("tap-foreign-journal-test"), "serial")
        val closed = record(generation = 3).copy(state = JournalState.CLOSED)
        store.write(closed)
        Files.writeString(store.file, Files.readString(store.file).replaceFirst("{", "{\"futureEngineField\":{\"x\":1},"))
        assertEquals(closed, store.read())
    }

    @Test
    fun anOpenRecordOfAnotherEngineNamesTheFieldsItDoesNotKnow() {
        val store = SessionJournalStore(Files.createTempDirectory("tap-foreign-journal-test"), "serial")
        store.write(record(generation = 3).copy(state = JournalState.ACTIVE))
        Files.writeString(store.file, Files.readString(store.file).replaceFirst("{", "{\"futureEngineField\":true,\"zeta\":1,"))
        val foreign = assertFailsWith<ForeignJournalException> { store.read() }
        assertEquals(listOf("futureEngineField", "zeta"), foreign.fields)
        assertEquals(io.github.noamcohen48.tap.protocol.ENGINE_VERSION, foreign.engine)
        val engine = Files.list(store.file.parent).use { files -> files.toList().single { it.toString().endsWith(".engine") } }
        Files.writeString(engine, "9.8.7")
        assertTrue("written by Tap 9.8.7" in assertFailsWith<ForeignJournalException> { store.read() }.message!!)
        Files.delete(engine)
        assertTrue("another Tap engine" in assertFailsWith<ForeignJournalException> { store.read() }.message!!)
    }

    private fun record(generation: Long, sessionId: String = "session-$generation") = SessionJournal(
        state = JournalState.CLOSED,
        serial = "serial",
        bootId = "boot",
        sessionId = sessionId,
        generation = generation,
        devicePort = 27183,
    )
}

/** Exits 0 when it could take the lease of `serial` in the directory given, 3 when it was busy. */
object LeaseProcess {
    @JvmStatic
    fun main(arguments: Array<String>) {
        val leased =
            try {
                runBlocking { SessionJournalStore(java.nio.file.Path.of(arguments.single()), "serial").acquireLease() }.close()
                true
            } catch (busy: DeviceBusyException) {
                false
            }
        kotlin.system.exitProcess(if (leased) 0 else 3)
    }
}
