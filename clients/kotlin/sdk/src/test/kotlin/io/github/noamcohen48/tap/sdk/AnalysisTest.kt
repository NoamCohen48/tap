package io.github.noamcohen48.tap.sdk

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.AnalysisServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.AnalyzeCpuProfileRequest
import io.github.noamcohen48.tap.api.v1.AnalyzeCpuProfileResponse
import io.github.noamcohen48.tap.api.v1.AnalyzeTraceRequest
import io.github.noamcohen48.tap.api.v1.AnalyzeTraceResponse
import io.github.noamcohen48.tap.api.v1.CpuProfileFunction
import io.github.noamcohen48.tap.api.v1.CpuProfileHeader
import io.github.noamcohen48.tap.api.v1.CpuProfileStack
import io.github.noamcohen48.tap.api.v1.CpuProfileThread
import io.github.noamcohen48.tap.api.v1.FindLeaksRequest
import io.github.noamcohen48.tap.api.v1.FindLeaksResponse
import io.github.noamcohen48.tap.api.v1.PackageFrames
import io.github.noamcohen48.tap.api.v1.SqlResult
import io.github.noamcohen48.tap.api.v1.SqlRow
import io.github.noamcohen48.tap.api.v1.SqlValue
import io.github.noamcohen48.tap.api.v1.TraceAnalysisHeader
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import io.github.noamcohen48.tap.api.v1.HeapLeak as ProtoHeapLeak
import io.github.noamcohen48.tap.api.v1.JavaHeap as ProtoJavaHeap
import io.github.noamcohen48.tap.api.v1.TraceFrame as ProtoTraceFrame

private const val MAPPING = "com.shop.Cart -> a.b:\n"

class AnalysisTest {
    private class Service : AnalysisServiceGrpcKt.AnalysisServiceCoroutineImplBase() {
        var header: TraceAnalysisHeader? = null
        var leaksSkipRetained: Boolean? = null
        val chunks = mutableListOf<ByteString>()
        var mapping = ByteString.EMPTY

        override suspend fun analyzeTrace(requests: Flow<AnalyzeTraceRequest>): AnalyzeTraceResponse {
            requests.toList().forEach {
                when {
                    it.hasHeader() -> header = it.header
                    it.hasMappingChunk() -> mapping = mapping.concat(it.mappingChunk)
                    else -> chunks += it.chunk
                }
            }
            return AnalyzeTraceResponse
                .newBuilder()
                .addFrames(
                    PackageFrames.newBuilder().setPackageName("com.example").addFrames(
                        ProtoTraceFrame.newBuilder().setDurationNs(40).addJankTypes("App Deadline Missed"),
                    ),
                ).addSql(
                    SqlResult.newBuilder().addColumns("n").addColumns("s").addRows(
                        SqlRow.newBuilder().addValues(SqlValue.newBuilder().setLongValue(7)).addValues(SqlValue.getDefaultInstance()),
                    ),
                ).setTraceProcessorVersion("Perfetto v60.0")
                .build()
        }

        var profileHeader: CpuProfileHeader? = null

        override suspend fun analyzeCpuProfile(requests: Flow<AnalyzeCpuProfileRequest>): AnalyzeCpuProfileResponse {
            requests.toList().forEach {
                when {
                    it.hasHeader() -> profileHeader = it.header
                    it.hasMappingChunk() -> mapping = mapping.concat(it.mappingChunk)
                    else -> chunks += it.chunk
                }
            }
            return AnalyzeCpuProfileResponse
                .newBuilder()
                .addFunctions(CpuProfileFunction.newBuilder().setName("com.shop.Cart.total").setFile("base.apk").setSelfSamples(3))
                .addFunctions(CpuProfileFunction.newBuilder().setName("android.os.Looper.loop").setTotalSamples(3))
                .addThreads(CpuProfileThread.newBuilder().setThreadId(7).setProcessId(7).setName("com.shop"))
                .addStacks(CpuProfileStack.newBuilder().setThreadId(7).addFunctions(0).addFunctions(1).setSamples(3))
                .setEvent("cpu-clock")
                .build()
        }

        override suspend fun findLeaks(requests: Flow<FindLeaksRequest>): FindLeaksResponse {
            requests.toList().forEach {
                when {
                    it.hasHeader() -> leaksSkipRetained = it.header.skipRetainedSize.also { _ -> assertEquals(MAPPING.length.toLong(), it.header.mappingSizeBytes) }
                    it.hasMappingChunk() -> mapping = mapping.concat(it.mappingChunk)
                    else -> chunks += it.chunk
                }
            }
            return FindLeaksResponse
                .newBuilder()
                .addApplicationLeaks(ProtoHeapLeak.newBuilder().setSignature("abc").setShortDescription("LeakingActivity").addTraces("trace"))
                .putMetadata("Build.VERSION.SDK_INT", "34")
                .build()
        }
    }

    private fun <T> withService(block: suspend (Service, Analysis) -> T): T =
        runBlocking {
            val service = Service()
            val name = InProcessServerBuilder.generateName()
            val server = InProcessServerBuilder.forName(name).directExecutor().addService(service).build().start()
            val channel = InProcessChannelBuilder.forName(name).directExecutor().build()
            try {
                block(service, TapConnection(TapClient(name, channel), "conn-1").analysis)
            } finally {
                channel.shutdownNow()
                server.shutdownNow()
            }
        }

    @Test
    fun `a trace is uploaded in chunks with the queries in the header`() =
        withService { service, analysis ->
            val bytes = ByteArray(ANALYSIS_CHUNK_BYTES + 5) { it.toByte() }
            val file = Files.createTempFile("tap", ".perfetto-trace").also { Files.write(it, bytes) }
            val result =
                analysis.trace(
                    file,
                    startups = true,
                    framesOf = listOf("com.example"),
                    heapClasses = HeapClassesQuery(heap = JavaHeap.ALL, packageName = "com.example"),
                    sql = listOf("SELECT 7 AS n, NULL AS s"),
                    mapping = Files.createTempFile("tap", ".txt").also { Files.writeString(it, MAPPING) },
                )
            assertEquals(MAPPING, service.mapping.toStringUtf8())
            assertEquals(MAPPING.length.toLong(), service.header!!.mappingSizeBytes)
            val header = service.header!!
            assertEquals("conn-1", header.clientConnectionId)
            assertEquals(bytes.size.toLong(), header.sizeBytes)
            assertTrue(header.startups)
            assertEquals(listOf("com.example"), header.framePackagesList)
            assertEquals(ProtoJavaHeap.JAVA_HEAP_ALL, header.heapClasses.heap)
            assertEquals("com.example", header.heapClasses.packageName)
            assertEquals(600_000L, header.timeoutMs)
            assertEquals(listOf(ANALYSIS_CHUNK_BYTES, 5), service.chunks.map { it.size() })
            assertContentEquals(bytes, service.chunks.fold(ByteString.EMPTY) { a, b -> a.concat(b) }.toByteArray())

            assertTrue(result.frames.getValue("com.example").single().janky)
            assertEquals(listOf(mapOf("n" to 7L, "s" to null)), result.sql.single().asMaps())
            assertEquals("Perfetto v60.0", result.traceProcessorVersion)
        }

    @Test
    fun `a trace analysis must ask for something`() =
        withService { _, analysis ->
            val file = Files.createTempFile("tap", ".perfetto-trace")
            assertFailsWith<IllegalArgumentException> { analysis.trace(file) }
            assertFailsWith<IllegalArgumentException> { analysis.trace(file, startups = true, mapping = file) }
            Unit
        }

    @Test
    fun `a CPU profile's stacks name its functions`() =
        withService { service, analysis ->
            val file = Files.createTempFile("tap", ".perf.data").also { Files.write(it, byteArrayOf(1, 2)) }
            val mapping = Files.createTempFile("tap", ".txt").also { Files.writeString(it, MAPPING) }
            val report = analysis.cpuProfile(file, event = "cpu-clock", mainThreadOnly = true, stacks = true, mapping = mapping)
            val header = service.profileHeader!!
            assertEquals(2L to MAPPING.length.toLong(), header.sizeBytes to header.mappingSizeBytes)
            assertEquals("cpu-clock", header.event)
            assertTrue(header.mainThreadOnly && header.stacks)
            assertEquals(MAPPING, service.mapping.toStringUtf8())
            val stack = report.stacks.single()
            assertEquals(listOf("com.shop.Cart.total", "android.os.Looper.loop"), stack.functions.map { it.name })
            assertEquals(3L, stack.samples)
            assertTrue(report.threads.single().isMain)
        }

    @Test
    fun `leaks map Shark's findings`() =
        withService { service, analysis ->
            val file = Files.createTempFile("tap", ".hprof").also { Files.write(it, byteArrayOf(1, 2, 3)) }
            val mapping = Files.createTempFile("tap", ".txt").also { Files.writeString(it, MAPPING) }
            val leaks = analysis.leaks(file, computeRetainedSize = false, mapping = mapping)
            assertEquals(MAPPING, service.mapping.toStringUtf8())
            assertEquals(3, service.chunks.single().size())
            assertEquals(true, service.leaksSkipRetained)
            val leak = leaks.applicationLeaks.single()
            assertEquals("LeakingActivity", leak.shortDescription)
            assertNull(leak.libraryDescription)
            assertNull(leak.retainedHeapBytes)
            assertEquals("34", leaks.metadata["Build.VERSION.SDK_INT"])
        }
}
