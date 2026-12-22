package io.github.noamcohen48.tap.daemon.core

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.EvidenceMissingReason
import io.github.noamcohen48.tap.api.v1.EvidencePart
import io.github.noamcohen48.tap.api.v1.EvidenceScreen
import io.github.noamcohen48.tap.api.v1.EvidenceStatus
import io.github.noamcohen48.tap.api.v1.LogLine
import io.github.noamcohen48.tap.api.v1.ScreenEvidence
import io.github.noamcohen48.tap.api.v1.ScreenNode
import io.github.noamcohen48.tap.daemon.storage.StoredEntry
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** How [RetainedLogs] stores the screens around inputs. */
class KeptEvidenceTest {
    @TempDir lateinit var root: Path
    private var now = 10_000L
    private var free = Long.MAX_VALUE
    private val owner = UUID.randomUUID().toString()
    private val expired = EvidenceMissingReason.EVIDENCE_MISSING_REASON_EXPIRED

    private fun store() = RetainedLogs(root, { now }, { free })

    private fun policy(
        age: Long = 100_000,
        size: Long = 1_000_000,
        hard: Long = 2_000_000,
    ) = LoggingPolicy.write(root, LoggingPolicy(age, size, hard, 0))

    private fun RetainedLogs.source() = open(owner, owner, "", events = true)

    private fun picture(
        seed: Int,
        size: Int = 1_000,
    ) = ByteString.copyFrom(java.util.Random(seed.toLong()).let { random -> ByteArray(size).also(random::nextBytes) })

    private fun RetainedLogs.keep(
        text: String,
        jpeg: ByteString = picture(1),
        redactor: LogRedactor = LogRedactor(),
    ): String {
        val captured = EvidencePart.newBuilder().setStatus(EvidenceStatus.EVIDENCE_STATUS_CAPTURED)
        val evidence =
            ScreenEvidence
                .newBuilder()
                .setEvidenceId(UUID.randomUUID().toString())
                .setClientConnectionId(owner)
                .setAttachedDeviceId("device")
                .setScreen(captured)
                .setImage(captured)
                .build()
        val screen = EvidenceScreen.newBuilder().addNodes(ScreenNode.newBuilder().setText(text)).build()
        keepEvidence(evidence, screen, jpeg, redactor::redact)
        return evidence.evidenceId
    }

    private fun RetainedLogs.text(id: String) = evidenceScreen(id)?.nodesList?.single()?.text

    private fun files(): List<Path> =
        root.resolve("history-logs/$owner/evidence").let { dir ->
            if (Files.exists(dir)) Files.list(dir).use { it.toList() } else emptyList()
        }

    @Test fun `equal screens are stored once and survive a restart`() {
        policy()
        val first = store()
        first.source()
        val ids = List(5) { first.keep("Cart") } + first.keep("Pay")
        assertEquals(3, files().size)
        assertEquals(files().sumOf(Files::size), first.archives("").single().evidence.bytes)
        first.close(first.archive(owner, owner))
        Files.write(files().first().resolveSibling("0".repeat(64)), byteArrayOf(1)).also {
            Files.setPosixFilePermissions(it, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))
        }

        val next = store()
        assertEquals(3, files().size, "a file nothing names is deleted")
        assertEquals(List(5) { "Cart" } + "Pay", ids.map { next.text(it) })
        val read = assertNotNull(next.findEvidence(ids.last()))
        assertEquals(picture(1), read.jpeg)
        assertEquals(EvidenceStore.sha256(picture(1).toByteArray()), read.evidence.imageSha256)
        assertNull(next.findEvidence("unknown"))
    }

    @Test fun `the oldest unprotected content goes first and its entry says it expired`() {
        policy(size = 10_000)
        val store = store()
        val source = store.source()
        store.start("checkout", owner, listOf(owner))
        val protected = store.keep("protected", picture(100, 2_000))
        val recording = store.list().single().id
        assertTrue(store.get(recording).retainedBytes >= 2_000)
        store.stop(recording)
        val ids =
            List(8) {
                now++
                store.keep("screen $it", picture(it))
            }
        assertEquals("protected", store.text(protected))
        assertTrue(store.findEvidence(protected)!!.jpeg.size() == 2_000)
        assertNull(store.text(ids.first()))
        assertEquals("screen 7", store.text(ids.last()))
        val gone = store.findEvidence(ids.first())!!.evidence
        assertEquals(expired to expired, gone.screen.reason to gone.image.reason)
        val entries = store.entries(source).filter { it.hasEvidence() }.map { store.keptEvidence(source, it.evidence) }
        assertEquals(9, entries.size, "the entries stay")
        assertTrue(files().sumOf(Files::size) <= 5_000 + 2_200)
    }

    @Test fun `content ends with the entries that name it`() {
        policy(age = 1_000)
        val store = store()
        store.source()
        val old = store.keep("old")
        now += 900
        val shared = store.keep("new")
        now += 200
        assertNull(store.findEvidence(old))
        assertEquals("new", store.text(shared))
        now += 2_000
        store.maintain()
        assertEquals(emptyList(), files())
        store.close(store.archive(owner, owner))
        now += 2_000
        store.maintain()
        assertFalse(Files.exists(root.resolve("history-logs/$owner")))
    }

    @Test fun `at the free space limit the entry says why there is no content`() {
        policy()
        val store = store()
        val source = store.source()
        free = 4_096 + 700
        val id = store.keep("Cart")
        assertEquals("", source.error)
        val seen = store.findEvidence(id)!!.evidence
        val limit = EvidenceMissingReason.EVIDENCE_MISSING_REASON_STORAGE_LIMIT
        assertEquals(limit to limit, seen.screen.reason to seen.image.reason)
        assertEquals("", seen.imageSha256)
        assertEquals(emptyList(), files())
    }

    @Test fun `it is masked when kept and again by a later rule, and the old file is deleted`() {
        policy()
        val store = store()
        val source = store.source()
        val redactor = LogRedactor()
        redactor.literal("first-secret")
        val id = store.keep("first-secret second-secret", redactor = redactor)
        assertEquals("<redacted> second-secret", store.text(id))
        val before = files().toSet()
        redactor.literal("second-secret")
        store.redact(source) { it.toBuilder().setEvidence(store.redactEvidence(source, it.evidence, redactor::redact)).build() }
        assertEquals("<redacted> <redacted>", store.text(id))
        assertEquals(2, files().size)
        assertEquals(1, (before - files().toSet()).size)
        assertEquals("<redacted> <redacted>", store().text(id))
    }

    @Test fun `a redaction that cannot be applied withholds the screens`() {
        policy()
        val store = store()
        val source = store.source()
        val id = store.keep("secret")
        assertFailsWith<DaemonPreconditionException> { store.redact(source) { error("disk") } }
        assertFailsWith<RedactionFailedException> { store.findEvidence(id) }
        assertFailsWith<RedactionFailedException> { store.evidenceScreen(id) }
    }

    @Test fun `a file cut short is not taken for the screen`() {
        policy()
        val store = store()
        store.source()
        val id = store.keep("Cart")
        files().forEach { Files.write(it, byteArrayOf(1)) }
        val seen = store.findEvidence(id)!!
        assertFalse(seen.hasScreen())
        assertEquals(EvidenceMissingReason.EVIDENCE_MISSING_REASON_CAPTURE_FAILED, seen.evidence.image.reason)
    }

    @Test fun `it is taken after the connection's log closed and does not disturb other entries`() {
        policy()
        val store = store()
        val source = store.source()
        store.append(source, StoredEntry.newBuilder().setCursor(1).setHostTimeMs(now).setLine(LogLine.getDefaultInstance()).build())
        store.close(source)
        val id = store.keep("last")
        assertEquals("last", store.text(id))
        assertEquals("", source.error)
        assertContentEquals(listOf(1L, 2L), store.entries(source).map { it.cursor })
    }
}
