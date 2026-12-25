package io.github.noamcohen48.tap.daemon.core

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.TestRecord
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPOutputStream

/**
 * The page of one saved test: the viewer (`web/run`, one HTML file) with a [TestRecord] in it. The
 * record is written as the base64 of its gzipped bytes, so nothing a test or an app said is ever
 * part of the page's markup.
 */
internal class TestFile(
    template: String,
) {
    private val before: ByteString
    private val after: ByteString

    init {
        val parts = template.split(PLACE)
        check(parts.size == 2) { "The viewer has ${parts.size - 1} places for the record" }
        before = ByteString.copyFromUtf8(parts[0])
        after = ByteString.copyFromUtf8(parts[1])
    }

    /** How many packed bytes a file of [maxBytes] has room for. */
    fun room(maxBytes: Long): Long = (maxBytes - before.size() - after.size()) / 4 * 3

    /** The file, in parts. */
    fun parts(record: TestRecord): Sequence<ByteString> =
        sequence {
            yield(before)
            val packed = packed(record)
            for (at in packed.indices step CHUNK) {
                yield(ByteString.copyFrom(Base64.getEncoder().encode(packed.copyOfRange(at, minOf(at + CHUNK, packed.size)))))
            }
            yield(after)
        }

    companion object {
        const val MAX_BYTES = 25_000_000L
        const val PLACE = "@TAP_RECORD@"

        /** A multiple of 3, so that the encoded parts join. */
        private const val CHUNK = 192 * 1024
        private const val RESOURCE = "/io/github/noamcohen48/tap/daemon/viewer/run.html"

        /** Null in a daemon that was built without `web/run`. */
        fun bundled(): TestFile? = TestFile::class.java.getResourceAsStream(RESOURCE)?.use { TestFile(it.readBytes().decodeToString()) }

        fun packed(record: TestRecord): ByteArray = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use(record::writeTo) }.toByteArray()
    }
}
