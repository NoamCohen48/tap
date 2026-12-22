package io.github.noamcohen48.tap.sdk

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.AnalyzeCpuProfileRequest
import io.github.noamcohen48.tap.api.v1.AnalyzeTraceRequest
import io.github.noamcohen48.tap.api.v1.CpuProfileHeader
import io.github.noamcohen48.tap.api.v1.FindLeaksHeader
import io.github.noamcohen48.tap.api.v1.FindLeaksRequest
import io.github.noamcohen48.tap.api.v1.SqlValue
import io.github.noamcohen48.tap.api.v1.TraceAnalysisHeader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.fileSize
import kotlin.io.path.isRegularFile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import io.github.noamcohen48.tap.api.v1.AnalyzeCpuProfileResponse as ProtoCpuProfileReport
import io.github.noamcohen48.tap.api.v1.AnalyzeTraceResponse as ProtoTraceAnalysis
import io.github.noamcohen48.tap.api.v1.FindLeaksResponse as ProtoHeapLeaks
import io.github.noamcohen48.tap.api.v1.HeapClassesQuery as ProtoHeapClassesQuery
import io.github.noamcohen48.tap.api.v1.HeapLeak as ProtoHeapLeak
import io.github.noamcohen48.tap.api.v1.JavaHeap as ProtoJavaHeap

/** Size of each upload chunk [Analysis] streams. */
internal const val ANALYSIS_CHUNK_BYTES = 1 shl 20

/**
 * Analysis of files on this machine by the Tap server: system traces, app CPU profiles and heap
 * dumps ([Device.stopSystemTrace], [Device.stopAppProfile], [Device.dumpHeap], or any other
 * source). The file is uploaded, so the server may run elsewhere; no device is involved.
 * Obtain with [TapConnection.analysis].
 *
 * ```kotlin
 * val trace = device.stopSystemTrace(Path.of("build/traces/launch.perfetto-trace"))
 * val analysis = connection.analysis.trace(trace.path, startups = true, framesOf = listOf("com.example"))
 * val leaks = connection.analysis.leaks(app.dumpHeap(Path.of("build/heap/after.hprof")).path)
 * ```
 *
 * Traces are read by Perfetto's Trace Processor, which the server runs from
 * `tap start --trace-processor PATH` (or `trace_processor_shell` on its `PATH`); without it [trace]
 * fails with a [TapException] naming the option. simpleperf profiles are read by the Android NDK's
 * simpleperf, from `tap start --simpleperf PATH` in the same way. Heap dumps are searched with Shark, LeakCanary's
 * heap analysis library, which the server includes. Tap returns numbers and leak traces; what
 * counts as too slow or a leak worth failing on is the test's decision.
 */
class Analysis internal constructor(
    private val connection: TapConnection,
) {
    /**
     * Uploads [trace] and runs the queries asked for, all in one Trace Processor load. Perfetto
     * traces, ART method traces and hprof heap dumps load; simpleperf profiles do not ([cpuProfile]).
     *
     * @param startups every app startup in the trace (needs the `am` and `wm` atrace categories).
     * @param framesOf the frames each of these apps drew (Android 12+, the `frame_timeline` data source).
     * @param heapClasses instances and bytes per class, from a heap dump or a trace's heap graph.
     * @param sql PerfettoSQL queries, run in order; each may `INCLUDE PERFETTO MODULE`.
     * @param mapping the R8 / ProGuard `mapping.txt` of the build the file came from: restores the
     *   class names of [heapClasses] (and only those; [sql] rows keep the file's names).
     * @param timeout loading plus every query.
     */
    suspend fun trace(
        trace: Path,
        startups: Boolean = false,
        framesOf: List<String> = emptyList(),
        heapClasses: HeapClassesQuery? = null,
        sql: List<String> = emptyList(),
        mapping: Path? = null,
        timeout: Duration = 10.minutes,
    ): TraceAnalysis {
        require(startups || framesOf.isNotEmpty() || heapClasses != null || sql.isNotEmpty()) {
            "ask for at least one of startups, framesOf, heapClasses and sql"
        }
        require(mapping == null || heapClasses != null) { "a mapping restores heapClasses names only: ask for heapClasses" }
        requireFiles(trace, mapping)
        val header =
            TraceAnalysisHeader
                .newBuilder()
                .setClientConnectionId(connection.id)
                .setSizeBytes(trace.fileSize())
                .setStartups(startups)
                .addAllFramePackages(framesOf)
                .addAllSql(sql)
                .setMappingSizeBytes(mapping?.fileSize() ?: 0)
                .setTimeoutMs(timeout.inWholeMilliseconds)
                .apply { heapClasses?.let { setHeapClasses(it.toProto()) } }
                .build()
        val parts =
            upload(
                AnalyzeTraceRequest.newBuilder().setHeader(header).build(),
                mapping to { AnalyzeTraceRequest.newBuilder().setMappingChunk(it).build() },
                trace to { AnalyzeTraceRequest.newBuilder().setChunk(it).build() },
            )
        return mapped { stub(timeout).analyzeTrace(parts) }.toModel()
    }

    /**
     * Uploads an Android heap dump and finds the objects Android has finished with that are
     * still strongly reachable (destroyed activities, detached views and fragments, cleared view
     * models...), each with the shortest reference path that holds it. A JVM heap dump is refused:
     * Shark needs the Android metadata in the dump.
     *
     * @param computeRetainedSize also compute how much memory each leak keeps alive (slower).
     * @param mapping the R8 / ProGuard `mapping.txt` of the dumped build. Without it a minified
     *   build's leaks show shortened names, and leaked fragments or view models can go unnoticed:
     *   Shark knows those library classes by name.
     */
    suspend fun leaks(
        heapDump: Path,
        computeRetainedSize: Boolean = true,
        mapping: Path? = null,
        timeout: Duration = 10.minutes,
    ): HeapLeaks {
        requireFiles(heapDump, mapping)
        val header =
            FindLeaksHeader
                .newBuilder()
                .setClientConnectionId(connection.id)
                .setSizeBytes(heapDump.fileSize())
                .setSkipRetainedSize(!computeRetainedSize)
                .setMappingSizeBytes(mapping?.fileSize() ?: 0)
                .setTimeoutMs(timeout.inWholeMilliseconds)
                .build()
        val parts =
            upload(
                FindLeaksRequest.newBuilder().setHeader(header).build(),
                mapping to { FindLeaksRequest.newBuilder().setMappingChunk(it).build() },
                heapDump to { FindLeaksRequest.newBuilder().setChunk(it).build() },
            )
        return mapped { stub(timeout).findLeaks(parts) }.toModel()
    }

    /**
     * Uploads a simpleperf profile ([Device.stopAppProfile] after [Device.startCpuProfile], or any
     * `perf.data`) and sums its samples per function, thread and, with [stacks], call stack.
     *
     * @param event the event to sum when the profile recorded several; null = the first.
     * @param mainThreadOnly only samples of the app's main (UI) thread.
     * @param stacks also return every distinct call stack, what a flame graph is drawn from.
     * @param mapping the R8 / ProGuard `mapping.txt` of the profiled build.
     */
    suspend fun cpuProfile(
        profile: Path,
        event: String? = null,
        mainThreadOnly: Boolean = false,
        stacks: Boolean = false,
        mapping: Path? = null,
        timeout: Duration = 10.minutes,
    ): CpuProfileReport {
        requireFiles(profile, mapping)
        val header =
            CpuProfileHeader
                .newBuilder()
                .setClientConnectionId(connection.id)
                .setSizeBytes(profile.fileSize())
                .setMappingSizeBytes(mapping?.fileSize() ?: 0)
                .setEvent(event.orEmpty())
                .setMainThreadOnly(mainThreadOnly)
                .setStacks(stacks)
                .setTimeoutMs(timeout.inWholeMilliseconds)
                .build()
        val parts =
            upload(
                AnalyzeCpuProfileRequest.newBuilder().setHeader(header).build(),
                mapping to { AnalyzeCpuProfileRequest.newBuilder().setMappingChunk(it).build() },
                profile to { AnalyzeCpuProfileRequest.newBuilder().setChunk(it).build() },
            )
        return mapped { stub(timeout).analyzeCpuProfile(parts) }.toModel()
    }

    // The upload runs inside the deadline too: a large file over a slow link needs the extra time.
    private fun stub(timeout: Duration) =
        connection.client.analysis.withDeadlineAfter((timeout + 10.minutes).inWholeMilliseconds, TimeUnit.MILLISECONDS)

    private fun requireFiles(vararg files: Path?) =
        files.filterNotNull().forEach { require(it.isRegularFile()) { "$it is not a readable file" } }

    /** [header], then each file that is given, in chunks wrapped by its function. */
    private fun <R> upload(
        header: R,
        vararg files: Pair<Path?, (ByteString) -> R>,
    ): Flow<R> =
        flow {
            emit(header)
            val buffer = ByteArray(ANALYSIS_CHUNK_BYTES)
            for ((file, chunk) in files) {
                Files.newInputStream(file ?: continue).use { input ->
                    while (true) {
                        val read = input.readNBytes(buffer, 0, buffer.size)
                        if (read <= 0) break
                        emit(chunk(ByteString.copyFrom(buffer, 0, read)))
                    }
                }
            }
        }.flowOn(Dispatchers.IO)
}

/** The Java heap [HeapClassesQuery] counts. */
enum class JavaHeap {
    /** Objects the app allocated. */
    APP,

    /** Objects inherited from the zygote when the app's process forked. */
    ZYGOTE,

    /** Objects of the boot image. */
    IMAGE,
    ALL,
}

/**
 * Instances and bytes per class in a heap dump or in a trace's heap graph.
 *
 * @property includeUnreachable count garbage that was not yet collected too.
 * @property packageName only this process's heap; a trace's heap graph names its process, an
 *   `am dumpheap` file does not (a filter there matches nothing).
 */
data class HeapClassesQuery(
    val heap: JavaHeap = JavaHeap.APP,
    val includeUnreachable: Boolean = false,
    val packageName: String? = null,
)

/** What [Analysis.trace] found; each list is empty when it was not asked for. */
data class TraceAnalysis(
    /** In time order. */
    val startups: List<AppStartup>,
    /** For each package of `framesOf`, its frames in time order (empty when the trace has none). */
    val frames: Map<String, List<TraceFrame>>,
    /** Largest shallow size first. */
    val heapClasses: List<HeapClass>,
    /** One per `sql` query, in order. */
    val sql: List<SqlRows>,
    /** `trace_processor_shell --version` on the server. */
    val traceProcessorVersion: String,
)

/** One app startup as Android recorded it, on the trace's clock. */
data class AppStartup(
    val packageName: String,
    /** `cold`, `warm`, `hot`, or empty when Android did not say. */
    val startupType: String,
    val tsNs: Long,
    /** From the intent to the first frame. */
    val durationNs: Long,
    val timeToInitialDisplayNs: Long?,
    /** Only when the app called `reportFullyDrawn`. */
    val timeToFullDisplayNs: Long?,
)

/** One frame from Android's frame timeline. */
data class TraceFrame(
    val tsNs: Long,
    val durationNs: Long,
    /** The frame's deadline. */
    val expectedDurationNs: Long?,
    val layerName: String,
    /** Why the frame missed its deadline ("App Deadline Missed", "Buffer Stuffing", ...); empty = on time. */
    val jankTypes: List<String>,
    /** "On-time Present", "Late Present", "Dropped Frame", ... */
    val presentType: String,
    val onTimeFinish: Boolean,
    val gpuComposition: Boolean,
) {
    val janky: Boolean get() = jankTypes.isNotEmpty()
}

data class HeapClass(
    val className: String,
    /** `app`, `zygote` or `image`. */
    val heap: String,
    val instances: Long,
    /** Sum of the instances' own sizes. */
    val shallowBytes: Long,
    /** Native memory attributed to them (bitmaps and the like). */
    val nativeBytes: Long,
)

/** One SQL query's result; cells are `Long`, `Double`, `String`, `ByteArray` or null. */
data class SqlRows(
    val columns: List<String>,
    val rows: List<List<Any?>>,
) {
    /** Each row as column name to value, in column order. */
    fun asMaps(): List<Map<String, Any?>> = rows.map { row -> columns.indices.associateTo(LinkedHashMap()) { columns[it] to row[it] } }
}

/** What [Analysis.leaks] found. */
data class HeapLeaks(
    /** Leaks in the app's own code; the same reference path is one leak with several traces. */
    val applicationLeaks: List<HeapLeak>,
    /** Known leaks of Android or of a library (Shark's `AndroidReferenceMatchers`). */
    val libraryLeaks: List<HeapLeak>,
    /** Objects Android has finished with that nothing keeps any more. */
    val unreachableObjects: Int,
    /** What Shark read about the device and app, e.g. `Build.VERSION.SDK_INT`. */
    val metadata: Map<String, String>,
    val analysisDurationMs: Long,
)

data class HeapLeak(
    /** Stable across dumps: the path's suspect references, hashed. */
    val signature: String,
    /** The leaking object's class and the path's first suspect reference. */
    val shortDescription: String,
    /** For a library leak, what is known about it; null for an application leak. */
    val libraryDescription: String?,
    /** Null when the retained size was not computed. */
    val retainedHeapBytes: Long?,
    val retainedObjectCount: Long?,
    /** Each from a GC root to the leaking object, as Shark prints it. */
    val traces: List<String>,
)

/**
 * What [Analysis.cpuProfile] found. A sample is one interruption of a running thread; its event
 * count is what it stands for: with the default `cpu-clock` event, nanoseconds on a CPU.
 */
data class CpuProfileReport(
    /** Largest self event count first. */
    val functions: List<CpuFunction>,
    /** Largest event count first. */
    val threads: List<CpuThread>,
    /** Largest event count first; empty unless asked for. */
    val stacks: List<CpuStack>,
    /** The event summed. */
    val event: String,
    /** Every event the profile recorded. */
    val events: List<String>,
    val samples: Long,
    val eventCount: Long,
    /** Samples dropped while recording, of every event and thread. */
    val lostSamples: Long,
    val packageName: String,
    /** API level of the device the profile was recorded on; null when the profile does not say (Android 10). */
    val androidApi: Int?,
    val simpleperfVersion: String,
)

/** A function in one library, dex file or executable. */
data class CpuFunction(
    /** Demangled; empty when the file has no symbol there (all such frames of the file together). */
    val name: String,
    val file: String,
    /** Samples taken while the function itself ran. */
    val selfSamples: Long,
    /** Samples taken while it, or anything it called, ran. */
    val totalSamples: Long,
    val selfEventCount: Long,
    val totalEventCount: Long,
)

data class CpuThread(
    val threadId: Int,
    val processId: Int,
    /** As the kernel keeps it: at most 15 characters. */
    val name: String,
    val samples: Long,
    val eventCount: Long,
) {
    val isMain: Boolean get() = threadId == processId
}

/** One distinct call stack of one thread, [functions] from the innermost. */
data class CpuStack(
    val threadId: Int,
    val functions: List<CpuFunction>,
    val samples: Long,
    val eventCount: Long,
)

internal fun ProtoCpuProfileReport.toModel(): CpuProfileReport {
    val functions =
        functionsList.map {
            CpuFunction(it.name, it.file, it.selfSamples, it.totalSamples, it.selfEventCount, it.totalEventCount)
        }
    return CpuProfileReport(
        functions = functions,
        threads = threadsList.map { CpuThread(it.threadId, it.processId, it.name, it.samples, it.eventCount) },
        stacks = stacksList.map { stack -> CpuStack(stack.threadId, stack.functionsList.map(functions::get), stack.samples, stack.eventCount) },
        event = event,
        events = eventsList.toList(),
        samples = samples,
        eventCount = eventCount,
        lostSamples = lostSamples,
        packageName = packageName,
        androidApi = if (hasAndroidApi()) androidApi else null,
        simpleperfVersion = simpleperfVersion,
    )
}

internal fun HeapClassesQuery.toProto(): ProtoHeapClassesQuery =
    ProtoHeapClassesQuery
        .newBuilder()
        .setHeap(
            when (heap) {
                JavaHeap.APP -> ProtoJavaHeap.JAVA_HEAP_APP
                JavaHeap.ZYGOTE -> ProtoJavaHeap.JAVA_HEAP_ZYGOTE
                JavaHeap.IMAGE -> ProtoJavaHeap.JAVA_HEAP_IMAGE
                JavaHeap.ALL -> ProtoJavaHeap.JAVA_HEAP_ALL
            },
        ).setIncludeUnreachable(includeUnreachable)
        .setPackageName(packageName.orEmpty())
        .build()

internal fun ProtoTraceAnalysis.toModel(): TraceAnalysis =
    TraceAnalysis(
        startups =
            startupsList.map {
                AppStartup(
                    packageName = it.packageName,
                    startupType = it.startupType,
                    tsNs = it.tsNs,
                    durationNs = it.durationNs,
                    timeToInitialDisplayNs = it.timeToInitialDisplayNs.takeIf { _ -> it.hasTimeToInitialDisplayNs() },
                    timeToFullDisplayNs = it.timeToFullDisplayNs.takeIf { _ -> it.hasTimeToFullDisplayNs() },
                )
            },
        frames =
            framesList.associateTo(LinkedHashMap()) { pkg ->
                pkg.packageName to
                    pkg.framesList.map {
                        TraceFrame(
                            tsNs = it.tsNs,
                            durationNs = it.durationNs,
                            expectedDurationNs = it.expectedDurationNs.takeIf { _ -> it.hasExpectedDurationNs() },
                            layerName = it.layerName,
                            jankTypes = it.jankTypesList.toList(),
                            presentType = it.presentType,
                            onTimeFinish = it.onTimeFinish,
                            gpuComposition = it.gpuComposition,
                        )
                    }
            },
        heapClasses = heapClassesList.map { HeapClass(it.className, it.heap, it.instances, it.shallowBytes, it.nativeBytes) },
        sql =
            sqlList.map { result ->
                SqlRows(result.columnsList.toList(), result.rowsList.map { row -> row.valuesList.map { it.toValue() } })
            },
        traceProcessorVersion = traceProcessorVersion,
    )

private fun SqlValue.toValue(): Any? =
    when (valueCase) {
        SqlValue.ValueCase.LONG_VALUE -> longValue
        SqlValue.ValueCase.DOUBLE_VALUE -> doubleValue
        SqlValue.ValueCase.STRING_VALUE -> stringValue
        SqlValue.ValueCase.BYTES_VALUE -> bytesValue.toByteArray()
        SqlValue.ValueCase.VALUE_NOT_SET, null -> null
    }

internal fun ProtoHeapLeaks.toModel(): HeapLeaks =
    HeapLeaks(
        applicationLeaks = applicationLeaksList.map { it.toModel() },
        libraryLeaks = libraryLeaksList.map { it.toModel() },
        unreachableObjects = unreachableObjects,
        metadata = metadataMap.toMap(),
        analysisDurationMs = analysisDurationMs,
    )

private fun ProtoHeapLeak.toModel(): HeapLeak =
    HeapLeak(
        signature = signature,
        shortDescription = shortDescription,
        libraryDescription = libraryDescription.ifEmpty { null },
        retainedHeapBytes = retainedHeapBytes.takeIf { hasRetainedHeapBytes() },
        retainedObjectCount = retainedObjectCount.takeIf { hasRetainedObjectCount() },
        traces = tracesList.toList(),
    )
