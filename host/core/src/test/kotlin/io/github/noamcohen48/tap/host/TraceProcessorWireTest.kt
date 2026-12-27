package io.github.noamcohen48.tap.host

import com.google.protobuf.CodedInputStream
import com.google.protobuf.CodedOutputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.SequenceInputStream
import java.util.Collections
import java.util.Enumeration
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TraceProcessorWireTest {

    private fun message(write: CodedOutputStream.() -> Unit): ByteArray {
        val bytes = ByteArrayOutputStream()
        val out = CodedOutputStream.newInstance(bytes)
        out.write()
        out.flush()
        return bytes.toByteArray()
    }

    private fun CodedOutputStream.packed(field: Int, values: List<Long>, double: Boolean = false) {
        val body = message { values.forEach { if (double) writeDoubleNoTag(Double.fromBits(it)) else writeInt64NoTag(it) } }
        writeByteArray(field, body)
    }

    @Test
    fun `query args carry the sql in field 1`() {
        val input = CodedInputStream.newInstance(TraceProcessorWire.queryArgs("SELECT 1"))
        assertEquals((1 shl 3) or 2, input.readTag())
        assertEquals("SELECT 1", input.readString())
    }

    @Test
    fun `cells of every type are read across batches in column order`() {
        val first = message {
            packed(1, listOf(2, 4, 1, 3)) // varint, string, null, float64
            packed(2, listOf(-7))
            packed(3, listOf(2.5.toRawBits()), double = true)
            writeByteArray(5, "héllo\u0000".toByteArray())
        }
        val second = message {
            // Unpacked repeated fields are legal on the wire too.
            writeEnum(1, 5); writeEnum(1, 4); writeEnum(1, 2); writeEnum(1, 1)
            writeByteArray(4, byteArrayOf(1, 2))
            writeByteArray(5, "a,b\u0000".toByteArray())
            writeInt64(2, 42)
            writeBool(6, true)
        }
        val result = message {
            writeString(1, "a"); writeString(1, "b"); writeString(1, "c"); writeString(1, "d")
            writeByteArray(3, first)
            writeByteArray(3, second)
            writeUInt32(4, 1) // statement_count: skipped
        }
        val rows = TraceProcessorWire.queryResult(result.inputStream())
        assertEquals(listOf("a", "b", "c", "d"), rows.columns)
        assertEquals(listOf<Any?>(-7L, "héllo", null, 2.5), rows.rows[0])
        assertContentEquals(byteArrayOf(1, 2), rows.rows[1][0] as ByteArray)
        assertEquals(listOf<Any?>("a,b", 42L, null), rows.rows[1].drop(1))
    }

    @Test
    fun `an error becomes a TraceQueryException`() {
        val result = message { writeString(2, "no such table: nope") }
        val error = assertFailsWith<TraceQueryException> { TraceProcessorWire.queryResult(result.inputStream()) }
        assertEquals("no such table: nope", error.message)
    }

    @Test
    fun `a statement without output has no rows`() {
        val rows = TraceProcessorWire.queryResult(message { writeUInt32(4, 1) }.inputStream())
        assertEquals(emptyList(), rows.rows)
    }

    /** [part] again and again, without an end. */
    private class Endless(
        private val part: ByteArray,
    ) : Enumeration<InputStream> {
        var parts = 0

        override fun hasMoreElements() = true

        override fun nextElement(): InputStream = part.inputStream().also { parts++ }
    }

    @Test
    fun `a result without an end is refused by its bytes`() {
        val batches = Endless(message { writeByteArray(3, message { packed(1, listOf(4)); writeByteArray(5, ByteArray(1000) { 65 } + 0) }) })
        val columns = message { writeString(1, "a") }.inputStream()
        val error =
            assertFailsWith<AnalysisResultTooLargeException> {
                TraceProcessorWire.queryResult(SequenceInputStream(columns, SequenceInputStream(batches)), maxBytes = 100_000)
            }
        assertEquals(true, "100000 bytes" in error.message!!, error.message)
        assertEquals(true, batches.parts < 200, "${batches.parts} batches were read")
    }

    @Test
    fun `a result of many small values is refused by their number, in one batch or in many`() {
        val nulls = message { writeByteArray(3, message { packed(1, List(100) { 1L }) }) }
        val columns = message { writeString(1, "a") }
        val fits = SequenceInputStream(Collections.enumeration(listOf(columns, nulls, nulls).map { it.inputStream() }))
        assertEquals(200, TraceProcessorWire.queryResult(fits, maxCells = 200).rows.size)
        assertFailsWith<AnalysisResultTooLargeException> { TraceProcessorWire.queryResult((columns + nulls).inputStream(), maxCells = 99) }
        val endless = Endless(nulls)
        assertFailsWith<AnalysisResultTooLargeException> { TraceProcessorWire.queryResult(SequenceInputStream(columns.inputStream(), SequenceInputStream(endless)), maxCells = 1000) }
        assertEquals(true, endless.parts < 200, "${endless.parts} batches were read")
    }
}
