package io.github.noamcohen48.tap.daemon.core

import io.github.noamcohen48.tap.api.v1.EvidenceScreen
import io.github.noamcohen48.tap.daemon.storage.StoredEntry
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * The content of one source's kept evidence: files named by the SHA-256 of what they hold, so
 * equal screens and equal pictures are stored once, and the index of which entries use them.
 * Not thread-safe: [RetainedLogs]' lock guards it.
 */
internal class EvidenceFiles(
    source: Path,
) {
    /** One kept evidence entry. */
    class Use(
        val id: String,
        val cursor: Long,
        val at: Long,
        val screen: String,
        val image: String,
    ) {
        val files: List<String> get() = listOf(screen, image).filter(String::isNotEmpty)
    }

    private val directory = source.resolve("evidence")
    private val sizes = HashMap<String, Long>()

    /** By evidence id, in the order they were kept. */
    val uses = LinkedHashMap<String, Use>()

    var bytes = 0L
        private set

    operator fun contains(name: String): Boolean = name in sizes

    fun size(name: String): Long = sizes[name] ?: 0L

    /** Takes over what an earlier daemon left, once [uses] is complete; files nothing uses are deleted. */
    fun recover() {
        if (!Files.exists(directory, NOFOLLOW_LINKS)) return
        privateDirectory(directory)
        Files.list(directory).use { paths ->
            paths.forEach {
                privateFile(it)
                sizes[it.fileName.toString()] = Files.size(it)
            }
        }
        bytes = sizes.values.sum()
        dropUnused()
    }

    fun add(entry: StoredEntry) {
        val kept = entry.evidence
        uses[kept.evidence.evidenceId] =
            Use(kept.evidence.evidenceId, entry.cursor, entry.hostTimeMs, kept.screenSha256, kept.evidence.imageSha256)
    }

    /**
     * Writes [content] and returns its name. It is not synced: the name is the content's hash, so
     * a file a power loss cut short is recognised by [read] and never taken for the screen.
     */
    fun write(content: ByteArray): String {
        val name = EvidenceStore.sha256(content)
        if (name in sizes) return name
        privateDirectory(directory)
        val temp =
            Files.createTempFile(
                directory,
                ".pending-",
                ".tmp",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")),
            )
        try {
            Files.write(temp, content)
            Files.move(temp, directory.resolve(name), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
        sizes[name] = content.size.toLong()
        bytes += content.size
        return name
    }

    /** The content of [name]; null when it is gone or damaged. */
    fun read(name: String): ByteArray? {
        if (name !in sizes) return null
        val path = directory.resolve(name)
        privateFile(path)
        return Files.readAllBytes(path).takeIf { EvidenceStore.sha256(it) == name }
    }

    fun delete(name: String) {
        if (name !in sizes) return
        Files.deleteIfExists(directory.resolve(name))
        bytes -= sizes.remove(name) ?: 0L
    }

    /** Forgets the entries [removed] names and deletes the content only they used. */
    fun forget(removed: (Use) -> Boolean) {
        if (uses.values.removeIf(removed)) dropUnused()
    }

    fun dropUnused() {
        val used = uses.values.flatMapTo(HashSet()) { it.files }
        sizes.keys.filterNot { it in used }.forEach(::delete)
    }

    /** With the source itself: nothing uses it any more. */
    fun deleteAll() {
        sizes.keys.toList().forEach(::delete)
        Files.deleteIfExists(directory)
    }

    companion object {
        fun pack(screen: EvidenceScreen): ByteArray =
            java.io
                .ByteArrayOutputStream()
                .also { out -> GZIPOutputStream(out).use(screen::writeTo) }
                .toByteArray()

        fun unpack(content: ByteArray): EvidenceScreen = GZIPInputStream(content.inputStream()).use(EvidenceScreen::parseFrom)
    }
}
