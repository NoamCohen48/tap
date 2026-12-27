package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.AnalyzeTraceResponse
import io.github.noamcohen48.tap.api.v1.AppStartup
import io.github.noamcohen48.tap.api.v1.HeapClass
import io.github.noamcohen48.tap.api.v1.HeapClassesQuery
import io.github.noamcohen48.tap.api.v1.JavaHeap
import io.github.noamcohen48.tap.api.v1.PackageFrames
import io.github.noamcohen48.tap.api.v1.SqlResult
import io.github.noamcohen48.tap.api.v1.SqlRow
import io.github.noamcohen48.tap.api.v1.SqlValue
import io.github.noamcohen48.tap.api.v1.TraceAnalysisHeader
import io.github.noamcohen48.tap.api.v1.TraceFrame
import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.host.ObfuscationMappings.original
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import shark.ProguardMapping
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** The analysis tool is missing or broke: no Trace Processor, a shell that died or stopped answering. */
open class AnalysisException(
    message: String,
    cause: Throwable? = null,
) : TapHostException(message, cause)

/** The caller's file or query is the problem: a file that does not load, an SQL error, a JVM heap dump. */
open class AnalysisInputException(
    message: String,
    cause: Throwable? = null,
) : TapHostException(message, cause)

/** Trace Processor rejected a query; the message is its own error. */
class TraceQueryException(
    message: String,
) : AnalysisInputException(message)

/** Loading and querying, or a leak search, did not finish within the caller's timeout. */
class AnalysisTimeoutException(
    message: String,
    val timeoutMs: Long,
) : TapHostException(message)

/** The answer would be larger than [AnalysisLimits.MAX_RESPONSE_BYTES]. */
class AnalysisResultTooLargeException(
    message: String,
) : TapHostException(message)

object AnalysisLimits {
    /** Largest trace or heap dump the server accepts. */
    const val MAX_UPLOAD_BYTES = 4L shl 30

    /** Largest R8 / ProGuard mapping the server accepts. */
    const val MAX_MAPPING_BYTES = 1L shl 30

    /** Clients accept 64 MiB messages; this leaves room for the rest of the response. */
    const val MAX_RESPONSE_BYTES = 48 * 1024 * 1024

    /** What one query may send back; a result takes a little more there than in the response. */
    const val MAX_RESULT_BYTES = 64L * 1024 * 1024

    /** Values (rows times columns) the queries of one analysis may return together: small ones take far more memory than bytes. */
    const val MAX_CELLS = 2_000_000

    const val DEFAULT_TIMEOUT_MS = 600_000L
}

/** Runs queries against one loaded trace; [TraceProcessorShell] in production, a fake in tests. */
interface TraceQueries : AutoCloseable {
    fun query(sql: String): QueryRows
}

/**
 * Perfetto's Trace Processor ([binary], `tap start --trace-processor`) over files the caller
 * uploaded: each [analyze] starts one shell for one trace, runs the header's queries and stops it.
 * [open] is replaced in tests.
 */
class TraceAnalyzer(
    private val binary: String,
    private val open: (binary: String, trace: Path, loadTimeoutMs: Long) -> TraceQueries = TraceProcessorShell::start,
    private val versionOf: (binary: String) -> String = TraceProcessorShell::version,
) {
    @Volatile private var version: String? = null

    /** `trace_processor_shell --version`'s first line, read once per server. */
    fun version(): String = version ?: versionOf(binary).also { version = it }

    suspend fun analyze(
        trace: Path,
        header: TraceAnalysisHeader,
        timeoutMs: Long,
        mapping: Path? = null,
    ): AnalyzeTraceResponse {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        fun remainingMs() = ((deadline - System.nanoTime()) / 1_000_000).coerceAtLeast(1)
        return try {
            withTimeout(timeoutMs) {
                val response = AnalyzeTraceResponse.newBuilder()
                val names = mapping?.let { runInterruptible(Dispatchers.IO) { ObfuscationMappings.read(it) } }
                response.traceProcessorVersion = runInterruptible(Dispatchers.IO) { version() }
                val shell = runInterruptible(Dispatchers.IO) { open(binary, trace, remainingMs()) }
                shell.use {
                    suspend fun query(sql: String) = runInterruptible(Dispatchers.IO) { shell.query(sql) }
                    if (header.startups) {
                        response.addAllStartups(startups(query(TraceSql.startups())))
                        response.checkSize()
                    }
                    for (pkg in header.framePackagesList) {
                        response.addFrames(PackageFrames.newBuilder().setPackageName(pkg).addAllFrames(frames(query(TraceSql.frames(pkg)))))
                        response.checkSize()
                    }
                    if (header.hasHeapClasses()) {
                        response.addAllHeapClasses(heapClasses(query(TraceSql.heapClasses(header.heapClasses)), names))
                        response.checkSize()
                    }
                    for (sql in header.sqlList) {
                        response.addSql(sqlResult(query(sql)))
                        response.checkSize()
                    }
                }
                response.build()
            }
        } catch (e: TimeoutCancellationException) {
            throw AnalysisTimeoutException("The trace analysis did not finish within $timeoutMs ms", timeoutMs)
        }
    }

    private fun AnalyzeTraceResponse.Builder.checkSize() {
        val size = build().serializedSize
        if (size > AnalysisLimits.MAX_RESPONSE_BYTES) {
            throw AnalysisResultTooLargeException(
                "The analysis is $size bytes, more than ${AnalysisLimits.MAX_RESPONSE_BYTES}: ask for less " +
                    "(a narrower SQL query, fewer packages)",
            )
        }
    }

    private fun startups(rows: QueryRows): List<AppStartup> =
        rows.rows.map { row ->
            AppStartup
                .newBuilder()
                .setPackageName(row[0] as? String ?: "")
                .setStartupType(row[1] as? String ?: "")
                .setTsNs(row.long(2))
                .setDurationNs(row.long(3))
                .apply {
                    (row[4] as? Long)?.let { timeToInitialDisplayNs = it }
                    (row[5] as? Long)?.let { timeToFullDisplayNs = it }
                }.build()
        }

    private fun frames(rows: QueryRows): List<TraceFrame> =
        rows.rows.map { row ->
            TraceFrame
                .newBuilder()
                .setTsNs(row.long(0))
                .setDurationNs(row.long(1))
                .apply { (row[2] as? Long)?.let { expectedDurationNs = it } }
                .setLayerName(row[3] as? String ?: "")
                .addAllJankTypes(TraceSql.jankTypes(row[4] as? String))
                .setPresentType(row[5] as? String ?: "")
                .setOnTimeFinish(row.long(6) != 0L)
                .setGpuComposition(row.long(7) != 0L)
                .build()
        }

    private fun heapClasses(
        rows: QueryRows,
        names: ProguardMapping?,
    ): List<HeapClass> =
        rows.rows.map { row ->
            HeapClass
                .newBuilder()
                .setClassName((row[0] as? String ?: "").let { names?.original(it) ?: it })
                .setHeap(row[1] as? String ?: "")
                .setInstances(row.long(2))
                .setShallowBytes(row.long(3))
                .setNativeBytes(row.long(4))
                .build()
        }

    private fun sqlResult(rows: QueryRows): SqlResult =
        SqlResult
            .newBuilder()
            .addAllColumns(rows.columns)
            .addAllRows(
                rows.rows.map { row ->
                    SqlRow.newBuilder().addAllValues(row.map(::sqlValue)).build()
                },
            ).build()

    private fun sqlValue(cell: Any?): SqlValue =
        SqlValue
            .newBuilder()
            .apply {
                when (cell) {
                    null -> {}
                    is Long -> longValue = cell
                    is Double -> doubleValue = cell
                    is String -> stringValue = cell
                    is ByteArray -> bytesValue = ByteString.copyFrom(cell)
                    else -> error("Trace Processor cell ${cell::class}")
                }
            }.build()

    private fun List<Any?>.long(index: Int): Long = (this[index] as? Long) ?: (this[index] as? Double)?.toLong() ?: 0L
}

/** The SQL behind the header's named queries, against Perfetto's v60 standard library. */
object TraceSql {
    fun literal(text: String): String = "'" + text.replace("'", "''") + "'"

    fun startups(): String =
        "INCLUDE PERFETTO MODULE android.startup.startups;\n" +
            "INCLUDE PERFETTO MODULE android.startup.time_to_display;\n" +
            "SELECT s.package, s.startup_type, s.ts, s.dur, " +
            "d.time_to_initial_display, d.time_to_full_display " +
            "FROM android_startups s " +
            "LEFT JOIN android_startup_time_to_display d USING (startup_id) " +
            "ORDER BY s.ts"

    fun frames(packageName: String): String =
        "SELECT f.ts, f.dur, e.dur AS expected_dur, f.layer_name, f.jank_type, " +
            "f.present_type, f.on_time_finish, f.gpu_composition " +
            "FROM actual_frame_timeline_slice f JOIN process p USING (upid) " +
            "LEFT JOIN expected_frame_timeline_slice e ON e.upid = f.upid AND e.name = f.name " +
            "WHERE p.name = ${literal(packageName)} ORDER BY f.ts"

    fun heapClasses(query: HeapClassesQuery): String {
        val heap =
            when (query.heap) {
                JavaHeap.JAVA_HEAP_UNSPECIFIED, JavaHeap.JAVA_HEAP_APP, JavaHeap.UNRECOGNIZED, null -> "app"
                JavaHeap.JAVA_HEAP_ZYGOTE -> "zygote"
                JavaHeap.JAVA_HEAP_IMAGE -> "image"
                JavaHeap.JAVA_HEAP_ALL -> null
            }
        val where =
            listOfNotNull(
                heap?.let { "o.heap_type = ${literal(it)}" },
                "o.reachable = 1".takeUnless { query.includeUnreachable },
                query.packageName.takeIf { it.isNotEmpty() }?.let {
                    "o.upid IN (SELECT upid FROM process WHERE name = ${literal(it)})"
                },
            )
        return "SELECT c.name, o.heap_type, COUNT(*) AS instances, SUM(o.self_size) AS shallow, " +
            "SUM(o.native_size) AS native " +
            "FROM heap_graph_object o JOIN heap_graph_class c ON o.type_id = c.id " +
            (if (where.isEmpty()) "" else "WHERE ${where.joinToString(" AND ")} ") +
            "GROUP BY c.name, o.heap_type ORDER BY shallow DESC, c.name"
    }

    /** `jank_type` is a comma-separated list, "None" when the frame was on time. */
    fun jankTypes(value: String?): List<String> =
        if (value.isNullOrEmpty() || value == "None") {
            emptyList()
        } else {
            value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        }
}

/**
 * One `trace_processor_shell` serving one trace over its HTTP RPC (`-D --http-port`), the way
 * Perfetto's own Python API runs it: the shell loads the trace given on its command line, then
 * answers `GET /status`, so a 200 there means loaded. It binds loopback only; [close] stops it
 * and its children (the get.perfetto.dev wrapper script runs the real binary as a child).
 */
class TraceProcessorShell private constructor(
    private val process: Process,
    private val port: Int,
    private val output: File,
) : TraceQueries {
    private val http: HttpClient = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()

    private var cellsLeft = AnalysisLimits.MAX_CELLS

    override fun query(sql: String): QueryRows {
        val request =
            HttpRequest
                .newBuilder(URI("http://127.0.0.1:$port/query"))
                .POST(HttpRequest.BodyPublishers.ofByteArray(TraceProcessorWire.queryArgs(sql)))
                .build()
        try {
            val response = http.send(request, HttpResponse.BodyHandlers.ofInputStream())
            return response.body().use { body ->
                if (response.statusCode() != 200) {
                    throw AnalysisException("trace_processor_shell answered HTTP ${response.statusCode()} to a query${tail()}")
                }
                TraceProcessorWire.queryResult(body, cellsLeft).also { cellsLeft -= it.rows.size * it.columns.size }
            }
        } catch (e: IOException) {
            // The body's stream reports an interrupt, which is the caller's timeout, as an I/O error.
            if (Thread.interrupted()) throw InterruptedException()
            throw AnalysisException("trace_processor_shell stopped answering: ${e.message}${tail()}", e)
        }
    }

    override fun close() {
        val children = process.toHandle().descendants().toList()
        process.destroy()
        children.forEach { it.destroy() }
        if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly()
        children.forEach { if (it.isAlive) it.destroyForcibly() }
        output.delete()
    }

    private fun tail(): String {
        val text = runCatching { output.readText() }.getOrDefault("").trim()
        return if (text.isEmpty()) "" else ": " + text.takeLast(2000)
    }

    private fun awaitLoaded(timeoutMs: Long) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        val status = HttpRequest.newBuilder(URI("http://127.0.0.1:$port/status")).GET().build()
        while (true) {
            if (!process.isAlive) {
                // A file Trace Processor cannot read ends the shell before it serves.
                throw AnalysisInputException("Trace Processor could not load the file (exit ${process.exitValue()})${tail()}")
            }
            val ok =
                try {
                    http.send(status, HttpResponse.BodyHandlers.discarding()).statusCode() == 200
                } catch (_: IOException) {
                    false
                }
            if (ok) return
            if (System.nanoTime() > deadline) throw AnalysisException("trace_processor_shell did not load the trace within $timeoutMs ms${tail()}")
            Thread.sleep(100)
        }
    }

    companion object {
        /**
         * `binary --version`'s first line. Perfetto's wrapper script downloads the real binary on
         * its first run, so this waits up to 10 minutes; it also fails early on a binary that is
         * not Trace Processor.
         */
        fun version(binary: String): String {
            val process =
                try {
                    ProcessBuilder(binary, "--version").redirectErrorStream(true).start()
                } catch (e: IOException) {
                    throw AnalysisException(
                        "Cannot run Trace Processor ($binary): start the server with --trace-processor PATH or " +
                            "TAP_TRACE_PROCESSOR, or put trace_processor_shell on its PATH (${e.message})",
                        e,
                    )
                }
            process.outputStream.close()
            try {
                if (!process.waitFor(10, TimeUnit.MINUTES)) throw AnalysisException("$binary --version did not finish within 10 minutes")
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
            val text = process.inputStream.bufferedReader().readText().trim()
            if (process.exitValue() != 0) throw AnalysisException("$binary --version exited ${process.exitValue()}: ${text.takeLast(2000)}")
            return text.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        }

        fun start(
            binary: String,
            trace: Path,
            loadTimeoutMs: Long,
        ): TraceProcessorShell {
            val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
            val output = File.createTempFile("tap-trace-processor", ".log")
            val process =
                try {
                    ProcessBuilder(binary, "-D", "--http-port", port.toString(), "--no-ftrace-raw", trace.toString())
                        .redirectErrorStream(true)
                        .redirectOutput(output)
                        .start()
                } catch (e: IOException) {
                    output.delete()
                    throw AnalysisException("Cannot run Trace Processor ($binary): ${e.message}", e)
                }
            process.outputStream.close()
            val shell = TraceProcessorShell(process, port, output)
            try {
                shell.awaitLoaded(loadTimeoutMs)
            } catch (e: Throwable) {
                shell.close()
                throw e
            }
            return shell
        }
    }
}
