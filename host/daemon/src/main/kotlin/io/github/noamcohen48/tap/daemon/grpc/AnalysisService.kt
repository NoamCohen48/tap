package io.github.noamcohen48.tap.daemon.grpc

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.AnalysisServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.AnalyzeCpuProfileRequest
import io.github.noamcohen48.tap.api.v1.AnalyzeCpuProfileResponse
import io.github.noamcohen48.tap.api.v1.AnalyzeTraceRequest
import io.github.noamcohen48.tap.api.v1.AnalyzeTraceResponse
import io.github.noamcohen48.tap.api.v1.FindLeaksRequest
import io.github.noamcohen48.tap.api.v1.FindLeaksResponse
import io.github.noamcohen48.tap.daemon.cli.restrictToOwner
import io.github.noamcohen48.tap.daemon.core.TapDaemon
import io.github.noamcohen48.tap.host.AnalysisLimits
import io.github.noamcohen48.tap.host.CpuProfileAnalyzer
import io.github.noamcohen48.tap.host.HeapLeakFinder
import io.github.noamcohen48.tap.host.TraceAnalyzer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/** Most analyses of each kind at once: each holds a whole trace or heap graph in memory. */
private const val CONCURRENT_ANALYSES = 2

/**
 * Analysis of files the caller uploads: system traces, method traces and heap dumps through
 * Perfetto's Trace Processor (`tap start --trace-processor`), simpleperf profiles through simpleperf
 * (`tap start --simpleperf`), heap dumps through Shark. No device is involved; the client connection only proves the caller is one of this server's clients.
 */
class AnalysisService(
    private val daemon: TapDaemon,
    private val traces: TraceAnalyzer = TraceAnalyzer(daemon.config.traceProcessor),
    private val profiles: CpuProfileAnalyzer = CpuProfileAnalyzer(daemon.config.simpleperf),
) : AnalysisServiceGrpcKt.AnalysisServiceCoroutineImplBase() {
    private val traceSlots = Semaphore(CONCURRENT_ANALYSES)
    private val leakSlots = Semaphore(CONCURRENT_ANALYSES)
    private val profileSlots = Semaphore(CONCURRENT_ANALYSES)

    override suspend fun analyzeTrace(requests: Flow<AnalyzeTraceRequest>): AnalyzeTraceResponse =
        reply {
            upload(
                "trace",
                requests,
                part = { request ->
                    when (request.partCase) {
                        AnalyzeTraceRequest.PartCase.HEADER -> Part.Header(request.header, request.header.sizeBytes, request.header.mappingSizeBytes)
                        AnalyzeTraceRequest.PartCase.CHUNK -> Part.Chunk(request.chunk)
                        AnalyzeTraceRequest.PartCase.MAPPING_CHUNK -> Part.MappingChunk(request.mappingChunk)
                        AnalyzeTraceRequest.PartCase.PART_NOT_SET, null -> throw InvalidArgumentException("AnalyzeTraceRequest.part must be set")
                    }
                },
                check = { header ->
                    daemon.clientConnection(header.clientConnectionId)
                    header.framePackagesList.forEach { argument(it.isNotBlank()) { "frame_packages entries must not be blank" } }
                    header.sqlList.forEach { argument(it.isNotBlank()) { "sql entries must not be blank" } }
                    argument(header.startups || header.framePackagesCount > 0 || header.hasHeapClasses() || header.sqlCount > 0) {
                        "ask for at least one of startups, frame_packages, heap_classes and sql"
                    }
                    argument(header.mappingSizeBytes == 0L || header.hasHeapClasses()) {
                        "a mapping restores heap_classes names only: ask for heap_classes, or send no mapping"
                    }
                    timeout(header.hasTimeoutMs(), header.timeoutMs)
                },
            ) { header, file, mapping ->
                val timeout = timeout(header.hasTimeoutMs(), header.timeoutMs)
                traceSlots.withPermit { traces.analyze(file, header, timeout, mapping) }
            }
        }

    override suspend fun findLeaks(requests: Flow<FindLeaksRequest>): FindLeaksResponse =
        reply {
            upload(
                "heap",
                requests,
                part = { request ->
                    when (request.partCase) {
                        FindLeaksRequest.PartCase.HEADER -> Part.Header(request.header, request.header.sizeBytes, request.header.mappingSizeBytes)
                        FindLeaksRequest.PartCase.CHUNK -> Part.Chunk(request.chunk)
                        FindLeaksRequest.PartCase.MAPPING_CHUNK -> Part.MappingChunk(request.mappingChunk)
                        FindLeaksRequest.PartCase.PART_NOT_SET, null -> throw InvalidArgumentException("FindLeaksRequest.part must be set")
                    }
                },
                check = { header ->
                    daemon.clientConnection(header.clientConnectionId)
                    timeout(header.hasTimeoutMs(), header.timeoutMs)
                },
            ) { header, file, mapping ->
                val timeout = timeout(header.hasTimeoutMs(), header.timeoutMs)
                leakSlots.withPermit { HeapLeakFinder.find(file, !header.skipRetainedSize, timeout, mapping) }
            }
        }

    override suspend fun analyzeCpuProfile(requests: Flow<AnalyzeCpuProfileRequest>): AnalyzeCpuProfileResponse =
        reply {
            upload(
                "profile",
                requests,
                part = { request ->
                    when (request.partCase) {
                        AnalyzeCpuProfileRequest.PartCase.HEADER -> Part.Header(request.header, request.header.sizeBytes, request.header.mappingSizeBytes)
                        AnalyzeCpuProfileRequest.PartCase.CHUNK -> Part.Chunk(request.chunk)
                        AnalyzeCpuProfileRequest.PartCase.MAPPING_CHUNK -> Part.MappingChunk(request.mappingChunk)
                        AnalyzeCpuProfileRequest.PartCase.PART_NOT_SET, null -> throw InvalidArgumentException("AnalyzeCpuProfileRequest.part must be set")
                    }
                },
                check = { header ->
                    daemon.clientConnection(header.clientConnectionId)
                    timeout(header.hasTimeoutMs(), header.timeoutMs)
                },
            ) { header, file, mapping ->
                val timeout = timeout(header.hasTimeoutMs(), header.timeoutMs)
                profileSlots.withPermit { profiles.analyze(file, header, timeout, mapping) }
            }
        }

    private fun timeout(
        set: Boolean,
        value: Long,
    ): Long = if (set && value != 0L) positive(value, "timeout_ms") else AnalysisLimits.DEFAULT_TIMEOUT_MS

    private sealed interface Part<out H> {
        class Header<H>(
            val header: H,
            val sizeBytes: Long,
            val mappingSizeBytes: Long,
        ) : Part<H>

        class Chunk(
            val bytes: ByteString,
        ) : Part<Nothing>

        class MappingChunk(
            val bytes: ByteString,
        ) : Part<Nothing>
    }

    /** One file of an upload, spooled owner-only: [write] refuses bytes past [expected], [finish] missing ones. */
    private class Spooled(
        val file: Path,
        private val expected: Long,
        private val sizeField: String,
    ) : AutoCloseable {
        private val out = Files.newOutputStream(file, StandardOpenOption.TRUNCATE_EXISTING)
        private var received = 0L

        fun write(bytes: ByteString) {
            received += bytes.size()
            argument(received <= expected) { "upload exceeds $sizeField $expected" }
            bytes.writeTo(out)
        }

        fun finish() = argument(received == expected) { "upload ended after $received of $expected bytes ($sizeField)" }

        override fun close() = out.close()
    }

    /**
     * Spools an upload (header first, then the file's chunks and those of an optional R8 /
     * ProGuard mapping) to owner-only files under the state dir, [check]s the header as soon as
     * it arrives, checks the sizes against it, runs [analyze] on the files and deletes them.
     */
    private suspend fun <R, H, T> upload(
        kind: String,
        requests: Flow<R>,
        part: (R) -> Part<H>,
        check: (H) -> Unit,
        analyze: suspend (H, Path, Path?) -> T,
    ): T {
        val uploads = daemon.config.stateDir.resolve("uploads")
        val spooled = mutableListOf<Spooled>()

        fun spool(
            suffix: String,
            size: Long,
            sizeField: String,
        ): Spooled {
            Files.createDirectories(uploads)
            val file = Files.createTempFile(uploads, kind, suffix)
            return Spooled(file, size, sizeField).also {
                spooled += it
                restrictToOwner(file)
            }
        }
        try {
            var header: H? = null
            var file: Spooled? = null
            var mapping: Spooled? = null
            withContext(Dispatchers.IO) {
                requests.collect { request ->
                    when (val p = part(request)) {
                        is Part.Header -> {
                            argument(header == null) { "the header must be sent exactly once, first" }
                            argument(p.sizeBytes in 1..AnalysisLimits.MAX_UPLOAD_BYTES) {
                                "size_bytes must be in 1..${AnalysisLimits.MAX_UPLOAD_BYTES}"
                            }
                            argument(p.mappingSizeBytes in 0..AnalysisLimits.MAX_MAPPING_BYTES) {
                                "mapping_size_bytes must be in 0..${AnalysisLimits.MAX_MAPPING_BYTES}"
                            }
                            check(p.header)
                            header = p.header
                            file = spool(".upload", p.sizeBytes, "size_bytes")
                            if (p.mappingSizeBytes > 0) mapping = spool(".mapping", p.mappingSizeBytes, "mapping_size_bytes")
                        }

                        is Part.Chunk -> argumentNotNull(file) { "the header must come before any chunk" }.write(p.bytes)

                        is Part.MappingChunk ->
                            argumentNotNull(mapping) { "a mapping_chunk needs a header with mapping_size_bytes first" }.write(p.bytes)
                    }
                }
                spooled.forEach { it.close() }
            }
            val h = argumentNotNull(header) { "the header is required" }
            val f = argumentNotNull(file) { "the header is required" }
            f.finish()
            mapping?.finish()
            return analyze(h, f.file, mapping?.file)
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                spooled.forEach {
                    runCatching { it.close() }
                    Files.deleteIfExists(it.file)
                }
            }
        }
    }
}
