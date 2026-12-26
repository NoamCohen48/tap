package io.github.noamcohen48.tap.daemon.grpc

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.AnalysisServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.AnalyzeCpuProfileRequest
import io.github.noamcohen48.tap.api.v1.AnalyzeTraceRequest
import io.github.noamcohen48.tap.api.v1.ClientConnectionServiceGrpc
import io.github.noamcohen48.tap.api.v1.ConnectRequest
import io.github.noamcohen48.tap.api.v1.CpuProfileHeader
import io.github.noamcohen48.tap.api.v1.FailureReason
import io.github.noamcohen48.tap.api.v1.FindLeaksHeader
import io.github.noamcohen48.tap.api.v1.FindLeaksRequest
import io.github.noamcohen48.tap.api.v1.HeapClassesQuery
import io.github.noamcohen48.tap.api.v1.TraceAnalysisHeader
import io.github.noamcohen48.tap.daemon.core.DaemonConfig
import io.github.noamcohen48.tap.daemon.core.TapDaemon
import io.github.noamcohen48.tap.host.Adb
import io.github.noamcohen48.tap.host.CpuProfileAnalyzer
import io.github.noamcohen48.tap.host.QueryRows
import io.github.noamcohen48.tap.host.TraceAnalyzer
import io.github.noamcohen48.tap.host.TraceQueries
import io.grpc.ManagedChannel
import io.grpc.Server
import io.grpc.Status
import io.grpc.StatusException
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readBytes
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** AnalysisService over real gRPC: the upload contract, its checks and the error statuses. */
class AnalysisServiceTest {
    private val stateDir = Files.createTempDirectory("tap-analysis")
    private val daemon = TapDaemon(DaemonConfig(adb = object : Adb("fake-adb") {}, stateDir = stateDir, driver = null, log = {}))

    /** What the fake shell was given: the uploaded bytes and the SQL it ran. */
    private var uploaded: ByteArray? = null
    private val queries = mutableListOf<String>()
    private var rows = QueryRows(listOf("n"), listOf(listOf(7L)))

    private val analyzer =
        TraceAnalyzer(
            "fake-tp",
            open = { _, trace: Path, _ ->
                uploaded = trace.readBytes()
                object : TraceQueries {
                    override fun query(sql: String): QueryRows {
                        queries += sql
                        return rows
                    }

                    override fun close() {}
                }
            },
            versionOf = { "Perfetto v60.0" },
        )
    private val name = InProcessServerBuilder.generateName()
    private val server: Server =
        InProcessServerBuilder
            .forName(name)
            .addService(ClientConnectionService(daemon))
            .addService(AnalysisService(daemon, analyzer, CpuProfileAnalyzer("/nonexistent/simpleperf")))
            .build()
            .start()
    private val channel: ManagedChannel = InProcessChannelBuilder.forName(name).build()
    private val analysis = AnalysisServiceGrpcKt.AnalysisServiceCoroutineStub(channel)
    private val connection =
        ClientConnectionServiceGrpc.newBlockingStub(channel).connect(ConnectRequest.newBuilder().setName("t").build()).clientConnectionId

    @AfterTest
    fun tearDown() {
        channel.shutdownNow()
        server.shutdownNow()
    }

    private fun trace(
        header: TraceAnalysisHeader,
        vararg chunks: ByteArray,
    ): Flow<AnalyzeTraceRequest> =
        flowOf(
            AnalyzeTraceRequest.newBuilder().setHeader(header).build(),
            *chunks.map { AnalyzeTraceRequest.newBuilder().setChunk(ByteString.copyFrom(it)).build() }.toTypedArray(),
        )

    private fun header(size: Long) = TraceAnalysisHeader.newBuilder().setClientConnectionId(connection).setSizeBytes(size)

    private fun uploads(): List<Path> = stateDir.resolve("uploads").let { if (Files.isDirectory(it)) it.listDirectoryEntries() else emptyList() }

    private suspend fun status(call: suspend () -> Any): StatusException = assertFailsWith<StatusException> { call() }

    @Test
    fun `a chunked upload is analysed and deleted`() =
        runBlocking<Unit> {
            val response = analysis.analyzeTrace(trace(header(5).addSql("SELECT 7 AS n").build(), byteArrayOf(1, 2), byteArrayOf(3, 4, 5)))
            assertContentEquals(byteArrayOf(1, 2, 3, 4, 5), uploaded)
            assertEquals(listOf("SELECT 7 AS n"), queries)
            assertEquals(7L, response.sqlList.single().rowsList.single().valuesList.single().longValue)
            assertEquals("Perfetto v60.0", response.traceProcessorVersion)
            assertEquals(emptyList(), uploads())
        }

    @Test
    fun `an upload that does not match its size is refused and deleted`() =
        runBlocking<Unit> {
            val short = status { analysis.analyzeTrace(trace(header(5).addSql("SELECT 1").build(), byteArrayOf(1))) }
            assertEquals(Status.Code.INVALID_ARGUMENT, short.status.code)
            assertTrue(short.status.description!!.contains("ended after 1 of 5"))
            val long = status { analysis.analyzeTrace(trace(header(1).addSql("SELECT 1").build(), byteArrayOf(1, 2))) }
            assertEquals(Status.Code.INVALID_ARGUMENT, long.status.code)
            assertEquals(null, uploaded)
            assertEquals(emptyList(), uploads())
        }

    @Test
    fun `the header is checked before the upload`() =
        runBlocking<Unit> {
            val nothing = status { analysis.analyzeTrace(trace(header(1).build(), byteArrayOf(1))) }
            assertEquals(Status.Code.INVALID_ARGUMENT, nothing.status.code)
            assertTrue(nothing.status.description!!.contains("at least one of"))
            val unknown = status { analysis.analyzeTrace(trace(header(1).setClientConnectionId("nope").setStartups(true).build(), byteArrayOf(1))) }
            assertEquals(Status.Code.NOT_FOUND, unknown.status.code)
            val tooBig = status { analysis.analyzeTrace(trace(header(5L shl 30).setStartups(true).build())) }
            assertEquals(Status.Code.INVALID_ARGUMENT, tooBig.status.code)
            val chunkFirst = status { analysis.analyzeTrace(flowOf(AnalyzeTraceRequest.newBuilder().setChunk(ByteString.copyFrom(byteArrayOf(1))).build())) }
            assertEquals(Status.Code.INVALID_ARGUMENT, chunkFirst.status.code)
            assertEquals(emptyList(), uploads())
        }

    @Test
    fun `a mapping is a second file of the same upload`() =
        runBlocking<Unit> {
            fun request(
                header: TraceAnalysisHeader.Builder,
                mapping: String,
            ) = flowOf(
                AnalyzeTraceRequest.newBuilder().setHeader(header).build(),
                AnalyzeTraceRequest.newBuilder().setMappingChunk(ByteString.copyFromUtf8(mapping)).build(),
                AnalyzeTraceRequest.newBuilder().setChunk(ByteString.copyFrom(byteArrayOf(1))).build(),
            )
            val heap = HeapClassesQuery.getDefaultInstance()
            val text = "com.shop.Cart -> n:\n"
            rows = QueryRows(listOf("name", "heap", "i", "s", "n"), listOf(listOf("n", "app", 1L, 2L, 3L)))
            val response = analysis.analyzeTrace(request(header(1).setHeapClasses(heap).setMappingSizeBytes(text.length.toLong()), text))
            assertEquals("com.shop.Cart", response.heapClassesList.single().className)
            assertContentEquals(byteArrayOf(1), uploaded)

            val short = status { analysis.analyzeTrace(request(header(1).setHeapClasses(heap).setMappingSizeBytes(99), text)) }
            assertTrue(short.status.description!!.contains("of 99 bytes (mapping_size_bytes)"))
            val undeclared = status { analysis.analyzeTrace(request(header(1).setHeapClasses(heap), text)) }
            assertTrue(undeclared.status.description!!.contains("mapping_size_bytes"))
            val unused = status { analysis.analyzeTrace(request(header(1).setStartups(true).setMappingSizeBytes(text.length.toLong()), text)) }
            assertTrue(unused.status.description!!.contains("ask for heap_classes"))
            val garbage = status { analysis.analyzeTrace(request(header(1).setHeapClasses(heap).setMappingSizeBytes(4), "nope")) }
            assertTrue(garbage.status.description!!.startsWith("Not an R8 / ProGuard mapping"))
            listOf(short, undeclared, unused, garbage).forEach { assertEquals(Status.Code.INVALID_ARGUMENT, it.status.code) }
            assertEquals(emptyList(), uploads())
        }

    @Test
    fun `a server without Trace Processor fails the precondition and says how to configure it`() =
        runBlocking<Unit> {
            val name = InProcessServerBuilder.generateName()
            val server =
                InProcessServerBuilder
                    .forName(name)
                    .addService(AnalysisService(daemon, TraceAnalyzer("/nonexistent/trace_processor_shell")))
                    .build()
                    .start()
            val channel = InProcessChannelBuilder.forName(name).build()
            try {
                val error = status { AnalysisServiceGrpcKt.AnalysisServiceCoroutineStub(channel).analyzeTrace(trace(header(1).setStartups(true).build(), byteArrayOf(1))) }
                assertEquals(Status.Code.FAILED_PRECONDITION, error.status.code)
                assertTrue(error.status.description!!.contains("--trace-processor"))
                assertEquals(FailureReason.FAILURE_REASON_DAEMON_PRECONDITION, error.trailers?.get(FAILURE_TRAILER)?.reason)
            } finally {
                channel.shutdownNow()
                server.shutdownNow()
            }
        }

    @Test
    fun `a CPU profile needs a simpleperf and says how to configure it`() =
        runBlocking<Unit> {
            fun request(id: String) =
                flowOf(
                    AnalyzeCpuProfileRequest.newBuilder().setHeader(CpuProfileHeader.newBuilder().setClientConnectionId(id).setSizeBytes(1)).build(),
                    AnalyzeCpuProfileRequest.newBuilder().setChunk(ByteString.copyFrom(byteArrayOf(1))).build(),
                )
            val error = status { analysis.analyzeCpuProfile(request(connection)) }
            assertEquals(Status.Code.FAILED_PRECONDITION, error.status.code)
            assertTrue(error.status.description!!.contains("--simpleperf"))
            assertEquals(Status.Code.NOT_FOUND, status { analysis.analyzeCpuProfile(request("nope")) }.status.code)
            assertEquals(emptyList(), uploads())
        }

    @Test
    fun `a file that is not a heap dump is the caller's error`() =
        runBlocking<Unit> {
            val bytes = "not a heap dump".toByteArray()
            val error =
                status {
                    analysis.findLeaks(
                        flowOf(
                            FindLeaksRequest
                                .newBuilder()
                                .setHeader(FindLeaksHeader.newBuilder().setClientConnectionId(connection).setSizeBytes(bytes.size.toLong()))
                                .build(),
                            FindLeaksRequest.newBuilder().setChunk(ByteString.copyFrom(bytes)).build(),
                        ),
                    )
                }
            assertEquals(Status.Code.INVALID_ARGUMENT, error.status.code)
            assertTrue(error.status.description!!.startsWith("Shark could not analyse the heap dump"))
            assertEquals(emptyList(), uploads())
        }
}
