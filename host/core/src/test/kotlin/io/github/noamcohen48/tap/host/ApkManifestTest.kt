package io.github.noamcohen48.tap.host

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.outputStream
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.jupiter.api.io.TempDir

class ApkManifestTest {
    @TempDir lateinit var root: Path

    @Test
    fun `the package is read from either encoding of the strings`() {
        for (utf8 in listOf(true, false)) {
            assertEquals("com.example.shop", ApkManifest.packageName(manifest("com.example.shop", utf8)))
            // Longer than one length byte, or one length unit's plain range in UTF-8.
            val long = "com." + "a".repeat(200)
            assertEquals(long, ApkManifest.packageName(manifest(long, utf8)))
        }
    }

    @Test
    fun `a package that is only there as a typed value is read too`() {
        assertEquals("com.example.shop", ApkManifest.packageName(manifest("com.example.shop", utf8 = true, raw = false)))
    }

    @Test
    fun `it is read out of the APK`() {
        val apk = root.resolve("app.apk")
        ZipOutputStream(apk.outputStream()).use {
            it.putNextEntry(ZipEntry("AndroidManifest.xml"))
            it.write(manifest("com.example.shop", utf8 = false))
        }
        assertEquals("com.example.shop", ApkManifest.packageName(apk))
    }

    @Test
    fun `what cannot be read has no package`() {
        val whole = manifest("com.example.shop", utf8 = true)
        for (size in whole.indices) ApkManifest.packageName(whole.copyOf(size))
        assertNull(ApkManifest.packageName(ByteArray(0)))
        assertNull(ApkManifest.packageName("<manifest package=\"a.b\"/>".toByteArray()))
        assertNull(ApkManifest.packageName(manifest("com.example.shop", utf8 = true, element = "resources")))
        assertNull(ApkManifest.packageName(root.resolve("notes.apk").also { it.writeText("not a zip") }))
    }

    /** `<manifest versionName="1" package="…">` as aapt2 writes it, with a resource map between the strings and the element. */
    private fun manifest(
        packageName: String,
        utf8: Boolean,
        element: String = "manifest",
        raw: Boolean = true,
    ): ByteArray {
        val strings = listOf("versionName", element, "package", packageName, "1")
        val texts = ByteArrayOutputStream()
        val offsets =
            strings.map { text ->
                texts.size().also {
                    val bytes = text.toByteArray(if (utf8) Charsets.UTF_8 else Charsets.UTF_16LE)
                    if (utf8) repeat(2) { texts.write(length8(bytes.size)) } else texts.write(shorts(text.length))
                    texts.write(bytes)
                    texts.write(if (utf8) byteArrayOf(0) else shorts(0))
                }
            }
        while (texts.size() % 4 != 0) texts.write(0)
        val start = 28 + 4 * strings.size
        val pool = shorts(0x0001, 28) + ints(start + texts.size(), strings.size, 0, if (utf8) 1 shl 8 else 0, start, 0) + ints(*offsets.toIntArray()) + texts.toByteArray()
        val map = shorts(0x0180, 8) + ints(12, 0x0101021c)
        val attributes = attribute(namespace = 7, name = 0, value = 4) + attribute(namespace = -1, name = 2, value = 3, raw)
        val body = ints(-1, 1) + shorts(20, 20, 2, 0, 0, 0) + attributes
        val open = shorts(0x0102, 16) + ints(16 + body.size, 1, -1) + body
        val chunks = pool + map + open
        return shorts(0x0003, 8) + ints(8 + chunks.size) + chunks
    }

    private fun attribute(
        namespace: Int,
        name: Int,
        value: Int,
        raw: Boolean = true,
    ) = ints(namespace, name, if (raw) value else -1) + shorts(8, 0x0300) + ints(value)

    private fun length8(length: Int) = if (length > 0x7f) byteArrayOf((length shr 8 or 0x80).toByte(), length.toByte()) else byteArrayOf(length.toByte())

    private fun shorts(vararg values: Int): ByteArray =
        ByteBuffer.allocate(2 * values.size).order(ByteOrder.LITTLE_ENDIAN).also { buffer -> values.forEach { buffer.putShort(it.toShort()) } }.array()

    private fun ints(vararg values: Int): ByteArray =
        ByteBuffer.allocate(4 * values.size).order(ByteOrder.LITTLE_ENDIAN).also { buffer -> values.forEach(buffer::putInt) }.array()
}
