package io.github.noamcohen48.tap.host

import com.google.protobuf.CodedInputStream
import com.google.protobuf.CodedOutputStream
import com.google.protobuf.WireFormat
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream

/** The columns and rows one query returned; cells are `Long`, `Double`, `String`, `ByteArray` or null. */
class QueryRows(
    val columns: List<String>,
    val rows: List<List<Any?>>,
)

/**
 * The two Trace Processor RPC messages Tap uses, read and written with protobuf's wire codec
 * rather than generated code: `perfetto.protos.QueryArgs` and `QueryResult` from Perfetto's
 * `protos/perfetto/trace_processor/trace_processor.proto` (field numbers checked against
 * Perfetto v60's descriptor).
 */
internal object TraceProcessorWire {
    private const val QUERY_ARGS_SQL = 1

    private const val RESULT_COLUMN_NAMES = 1
    private const val RESULT_ERROR = 2
    private const val RESULT_BATCH = 3

    private const val BATCH_CELLS = 1
    private const val BATCH_VARINTS = 2
    private const val BATCH_FLOAT64S = 3
    private const val BATCH_BLOBS = 4
    private const val BATCH_STRINGS = 5

    private const val CELL_NULL = 1
    private const val CELL_VARINT = 2
    private const val CELL_FLOAT64 = 3
    private const val CELL_STRING = 4
    private const val CELL_BLOB = 5

    fun queryArgs(sql: String): ByteArray {
        val bytes = ByteArrayOutputStream()
        val out = CodedOutputStream.newInstance(bytes)
        out.writeString(QUERY_ARGS_SQL, sql)
        out.flush()
        return bytes.toByteArray()
    }

    /**
     * Decodes a whole `QueryResult` as it arrives; a non-empty `error` throws [TraceQueryException]. One with more
     * than [maxBytes] or [maxCells] throws [AnalysisResultTooLargeException] before the rest is read or kept.
     */
    fun queryResult(
        result: InputStream,
        maxCells: Int = AnalysisLimits.MAX_CELLS,
        maxBytes: Long = AnalysisLimits.MAX_RESULT_BYTES,
    ): QueryRows {
        val input = CodedInputStream.newInstance(Bounded(result, maxBytes))
        val columns = mutableListOf<String>()
        var error = ""
        val cells = mutableListOf<Any?>()
        while (true) {
            val tag = input.readTag()
            if (tag == 0) break
            when (WireFormat.getTagFieldNumber(tag)) {
                RESULT_COLUMN_NAMES -> columns += input.readString()
                RESULT_ERROR -> error = input.readString()
                RESULT_BATCH -> cells.addAll(batch(input.readByteArray(), maxCells - cells.size))
                else -> input.skipField(tag)
            }
        }
        if (error.isNotEmpty()) throw TraceQueryException(error)
        if (columns.isEmpty()) return QueryRows(emptyList(), emptyList())
        check(cells.size % columns.size == 0) { "Trace Processor returned ${cells.size} cells for ${columns.size} columns" }
        return QueryRows(columns, cells.chunked(columns.size))
    }

    private class Bounded(
        stream: InputStream,
        private val maxBytes: Long,
    ) : FilterInputStream(stream) {
        private var left = maxBytes

        override fun read(): Int = super.read().also { if (it >= 0) count(1) }

        override fun read(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ): Int = super.read(buffer, offset, length).also { if (it > 0) count(it) }

        private fun count(bytes: Int) {
            left -= bytes
            if (left < 0) throw tooLarge("$maxBytes bytes")
        }
    }

    private fun tooLarge(limit: String) =
        AnalysisResultTooLargeException("The analysis returns more than $limit: ask for less (a narrower SQL query, fewer packages)")

    private fun batch(
        bytes: ByteArray,
        maxCells: Int,
    ): List<Any?> {
        val input = CodedInputStream.newInstance(bytes)
        val types = mutableListOf<Int>()

        fun type() {
            if (types.size >= maxCells) throw tooLarge("${AnalysisLimits.MAX_CELLS} values")
            types += input.readEnum()
        }
        val varints = mutableListOf<Long>()
        val floats = mutableListOf<Double>()
        val blobs = mutableListOf<ByteArray>()
        var strings = ByteArray(0)
        while (true) {
            val tag = input.readTag()
            if (tag == 0) break
            val field = WireFormat.getTagFieldNumber(tag)
            val packed = WireFormat.getTagWireType(tag) == WireFormat.WIRETYPE_LENGTH_DELIMITED
            when (field) {
                BATCH_CELLS -> if (packed) packed(input) { type() } else type()
                BATCH_VARINTS -> if (packed) packed(input) { varints += input.readInt64() } else varints += input.readInt64()
                BATCH_FLOAT64S -> if (packed) packed(input) { floats += input.readDouble() } else floats += input.readDouble()
                BATCH_BLOBS -> blobs += input.readByteArray()
                BATCH_STRINGS -> strings = input.readByteArray()
                else -> input.skipField(tag)
            }
        }
        // Strings are NUL-terminated, one after another, in cell order.
        val stringValues = if (strings.isEmpty()) emptyList() else String(strings, Charsets.UTF_8).split('\u0000').dropLast(1)
        var v = 0; var f = 0; var s = 0; var b = 0
        return types.map { type ->
            when (type) {
                CELL_NULL -> null
                CELL_VARINT -> varints[v++]
                CELL_FLOAT64 -> floats[f++]
                CELL_STRING -> stringValues[s++]
                CELL_BLOB -> blobs[b++]
                else -> throw IllegalStateException("Trace Processor returned cell type $type")
            }
        }
    }

    private inline fun packed(input: CodedInputStream, read: () -> Unit) {
        val limit = input.pushLimit(input.readRawVarint32())
        while (input.bytesUntilLimit > 0) read()
        input.popLimit(limit)
    }
}
