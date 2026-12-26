package io.github.noamcohen48.tap.host

import java.io.IOException
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import java.util.zip.ZipFile

/** Reads what a host needs of an APK's binary `AndroidManifest.xml` (AOSP `ResourceTypes.h`). */
object ApkManifest {
    /** The application ID of [apk]; null when the file is not an APK this can read. */
    fun packageName(apk: Path): String? =
        try {
            ZipFile(apk.toFile()).use { zip ->
                val entry = zip.getEntry("AndroidManifest.xml") ?: return null
                if (entry.size > MAX_BYTES) return null
                zip.getInputStream(entry).use { packageName(it.readNBytes(MAX_BYTES)) }
            }
        } catch (_: IOException) {
            null
        }

    internal fun packageName(manifest: ByteArray): String? =
        try {
            read(ByteBuffer.wrap(manifest).order(ByteOrder.LITTLE_ENDIAN))
        } catch (_: BufferUnderflowException) {
            null
        } catch (_: IndexOutOfBoundsException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

    private fun read(xml: ByteBuffer): String? {
        if (xml.getShort(0).toInt() != XML) return null
        var strings: (Int) -> String? = { null }
        var at = xml.getShort(2).toInt()
        while (at + CHUNK_HEADER <= xml.limit()) {
            val size = xml.getInt(at + 4)
            if (size < CHUNK_HEADER) return null
            when (xml.getShort(at).toInt()) {
                STRING_POOL -> strings = pool(xml, at)

                // The first element is <manifest>, and its package attribute has no namespace.
                START_ELEMENT -> {
                    val element = at + xml.getShort(at + 2)
                    if (strings(xml.getInt(element + 4)) != "manifest") return null
                    val first = element + xml.getShort(element + 8)
                    val each = xml.getShort(element + 10)
                    for (index in 0 until xml.getShort(element + 12)) {
                        val attribute = first + index * each
                        if (xml.getInt(attribute) == NONE && strings(xml.getInt(attribute + 4)) == "package") {
                            // The text as it was written, else its typed value: a tool that rewrote the APK may keep only that.
                            val raw = xml.getInt(attribute + 8)
                            val typed = raw == NONE && xml.get(attribute + 15).toInt() == TYPE_STRING
                            return strings(if (typed) xml.getInt(attribute + 16) else raw)
                        }
                    }
                    return null
                }
            }
            at += size
        }
        return null
    }

    private fun pool(
        xml: ByteBuffer,
        at: Int,
    ): (Int) -> String? {
        val count = xml.getInt(at + 8)
        val utf8 = xml.getInt(at + 16) and UTF8 != 0
        val texts = at + xml.getInt(at + 20)
        val offsets = at + xml.getShort(at + 2)
        return { index ->
            if (index !in 0 until count) {
                null
            } else {
                var from = texts + xml.getInt(offsets + index * 4)
                if (utf8) {
                    // Its length in characters, then in bytes; each in two bytes when the high bit is set.
                    from += if (xml.get(from) < 0) 2 else 1
                    val high = xml.get(from).toInt()
                    val length = if (high < 0) ((high and 0x7f) shl 8) or (xml.get(from + 1).toInt() and 0xff) else high
                    text(xml, from + if (high < 0) 2 else 1, length, Charsets.UTF_8)
                } else {
                    val high = xml.getShort(from).toInt()
                    val length = if (high < 0) ((high and 0x7fff) shl 16) or (xml.getShort(from + 2).toInt() and 0xffff) else high
                    text(xml, from + if (high < 0) 4 else 2, length * 2, Charsets.UTF_16LE)
                }
            }
        }
    }

    private fun text(
        xml: ByteBuffer,
        from: Int,
        bytes: Int,
        charset: java.nio.charset.Charset,
    ): String = String(xml.array(), from, bytes, charset)

    private const val MAX_BYTES = 16 * 1024 * 1024
    private const val CHUNK_HEADER = 8
    private const val XML = 0x0003
    private const val STRING_POOL = 0x0001
    private const val START_ELEMENT = 0x0102
    private const val UTF8 = 1 shl 8
    private const val NONE = -1
    private const val TYPE_STRING = 0x03
}
