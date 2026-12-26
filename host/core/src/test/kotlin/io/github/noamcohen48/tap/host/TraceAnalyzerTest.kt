package io.github.noamcohen48.tap.host

import com.google.protobuf.ByteString
import com.google.protobuf.CodedOutputStream
import io.github.noamcohen48.tap.api.v1.HeapClassesQuery
import io.github.noamcohen48.tap.api.v1.JavaHeap
import io.github.noamcohen48.tap.api.v1.SqlValue
import io.github.noamcohen48.tap.api.v1.TraceAnalysisHeader
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TraceAnalyzerTest {
    @TempDir lateinit var dir: Path

    /** Answers each query with the rows of the first [answers] key its SQL contains. */
    private class FakeShell(
        private val answers: Map<String, QueryRows>,
    ) : TraceQueries {
        val queries = mutableListOf<String>()
        var closed = false

        override fun query(sql: String): QueryRows {
            queries += sql
            return answers.entries.firstOrNull { sql.contains(it.key) }?.value ?: throw TraceQueryException("no such table")
        }

        override fun close() {
            closed = true
        }
    }

    private fun analyzer(shell: FakeShell) = TraceAnalyzer("tp", open = { _, _, _ -> shell }, versionOf = { "Perfetto v60.0" })

    private fun trace(): Path = Files.write(dir.resolve("t.perfetto-trace"), byteArrayOf(1))

    @Test
    fun `the named queries become startups, frames and heap classes`() =
        runBlocking<Unit> {
            val shell =
                FakeShell(
                    mapOf(
                        "android_startups" to
                            QueryRows(
                                listOf("package", "startup_type", "ts", "dur", "ttid", "ttfd"),
                                listOf(listOf("com.example", "cold", 10L, 500L, 450L, null)),
                            ),
                        "actual_frame_timeline_slice" to
                            QueryRows(
                                listOf("ts", "dur", "expected_dur", "layer_name", "jank_type", "present_type", "on_time_finish", "gpu_composition"),
                                listOf(
                                    listOf(1L, 16L, 16L, "L", "None", "On-time Present", 1L, 0L),
                                    listOf(2L, 40L, null, "L", "App Deadline Missed, Buffer Stuffing", "Late Present", 0L, 1L),
                                ),
                            ),
                        "heap_graph_object" to
                            QueryRows(
                                listOf("name", "heap_type", "instances", "shallow", "native"),
                                listOf(listOf("java.lang.String", "app", 3L, 72L, 0L)),
                            ),
                        "SELECT 1" to QueryRows(listOf("a", "b"), listOf(listOf(1L, null), listOf(2.5, byteArrayOf(7)))),
                    ),
                )
            val header =
                TraceAnalysisHeader
                    .newBuilder()
                    .setStartups(true)
                    .addFramePackages("com.example")
                    .setHeapClasses(HeapClassesQuery.getDefaultInstance())
                    .addSql("SELECT 1")
                    .build()
            val response = analyzer(shell).analyze(trace(), header, 10_000)

            assertEquals("Perfetto v60.0", response.traceProcessorVersion)
            val startup = response.startupsList.single()
            assertEquals("com.example" to "cold", startup.packageName to startup.startupType)
            assertEquals(500L, startup.durationNs)
            assertEquals(450L, startup.timeToInitialDisplayNs)
            assertFalse(startup.hasTimeToFullDisplayNs())

            val frames = response.framesList.single()
            assertEquals("com.example", frames.packageName)
            assertEquals(emptyList(), frames.framesList[0].jankTypesList)
            assertEquals(listOf("App Deadline Missed", "Buffer Stuffing"), frames.framesList[1].jankTypesList)
            assertFalse(frames.framesList[1].hasExpectedDurationNs())
            assertTrue(frames.framesList[1].gpuComposition)
            assertTrue(frames.framesList[0].onTimeFinish)

            assertEquals(72L, response.heapClassesList.single().shallowBytes)

            val sql = response.sqlList.single()
            assertEquals(listOf("a", "b"), sql.columnsList)
            assertEquals(SqlValue.ValueCase.VALUE_NOT_SET, sql.rowsList[0].valuesList[1].valueCase)
            assertEquals(2.5, sql.rowsList[1].valuesList[0].doubleValue)
            assertEquals(ByteString.copyFrom(byteArrayOf(7)), sql.rowsList[1].valuesList[1].bytesValue)

            assertTrue(shell.queries[1].contains("p.name = 'com.example'"))
            assertTrue(shell.closed)
        }

    @Test
    fun `heap classes filter by heap, reachability and process and quote names`() {
        val app = TraceSql.heapClasses(HeapClassesQuery.newBuilder().setPackageName("it's").build())
        assertTrue(app.contains("o.heap_type = 'app'"))
        assertTrue(app.contains("o.reachable = 1"))
        assertTrue(app.contains("name = 'it''s'"))
        val all = TraceSql.heapClasses(HeapClassesQuery.newBuilder().setHeap(JavaHeap.JAVA_HEAP_ALL).setIncludeUnreachable(true).build())
        assertFalse(all.contains("WHERE"))
    }

    @Test
    fun `an SQL error is the caller's and still stops the shell`() =
        runBlocking<Unit> {
            val shell = FakeShell(emptyMap())
            val header = TraceAnalysisHeader.newBuilder().addSql("SELECT * FROM nope").build()
            assertFailsWith<TraceQueryException> { analyzer(shell).analyze(trace(), header, 10_000) }
            assertTrue(shell.closed)
        }

    @Test
    fun `a slow analysis ends at its timeout`() =
        runBlocking<Unit> {
            val slow =
                TraceAnalyzer("tp", open = { _, _, _ ->
                    Thread.sleep(5_000)
                    FakeShell(emptyMap())
                }, versionOf = { "v" })
            val header = TraceAnalysisHeader.newBuilder().setStartups(true).build()
            val error = assertFailsWith<AnalysisTimeoutException> { slow.analyze(trace(), header, 200) }
            assertEquals(200L, error.timeoutMs)
        }

    @Test
    fun `a missing binary names the start option`() {
        val error = assertFailsWith<AnalysisException> { TraceProcessorShell.version("/nonexistent/trace_processor_shell") }
        assertTrue(error.message!!.contains("--trace-processor"))
    }

    /** Needs Perfetto's trace_processor_shell in `TAP_TRACE_PROCESSOR`; skipped without it. */
    @Test
    fun `a real trace processor answers queries over a hand-written trace`() =
        runBlocking<Unit> {
            val binary = System.getenv("TAP_TRACE_PROCESSOR")
            assumeTrue(!binary.isNullOrBlank(), "TAP_TRACE_PROCESSOR not set")
            val trace = Files.write(dir.resolve("tiny.perfetto-trace"), processTreeTrace(pid = 4242, cmdline = "com.example.app"))
            val header =
                TraceAnalysisHeader
                    .newBuilder()
                    .setStartups(true)
                    .addFramePackages("com.example.app")
                    .addSql("SELECT pid, name FROM process WHERE pid = 4242")
                    .build()
            val response = TraceAnalyzer(binary!!).analyze(trace, header, 60_000)
            assertTrue(response.traceProcessorVersion.isNotEmpty())
            assertEquals(emptyList(), response.startupsList)
            assertEquals(emptyList(), response.framesList.single().framesList)
            val row = response.sqlList.single().rowsList.single().valuesList
            assertEquals(4242L, row[0].longValue)
            assertEquals("com.example.app", row[1].stringValue)

            val bad = TraceAnalysisHeader.newBuilder().addSql("SELECT * FROM no_such_table").build()
            assertFailsWith<TraceQueryException> { TraceAnalyzer(binary).analyze(trace, bad, 60_000) }
            Unit
        }

    /** `Trace { packet { process_tree { processes { pid ppid cmdline } } } }`, field numbers from Perfetto's protos. */
    private fun processTreeTrace(
        pid: Int,
        cmdline: String,
    ): ByteArray {
        fun message(write: CodedOutputStream.() -> Unit): ByteArray {
            val bytes = ByteArrayOutputStream()
            CodedOutputStream.newInstance(bytes).apply {
                write()
                flush()
            }
            return bytes.toByteArray()
        }
        val process =
            message {
                writeInt32(1, pid)
                writeInt32(2, 1)
                writeString(3, cmdline)
            }
        val tree = message { writeByteArray(1, process) }
        val packet =
            message {
                writeUInt64(8, 1_000_000L)
                writeByteArray(2, tree)
            }
        return message { writeByteArray(1, packet) }
    }
}
