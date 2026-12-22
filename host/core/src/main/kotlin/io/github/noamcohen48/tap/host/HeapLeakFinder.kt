package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.FindLeaksResponse
import io.github.noamcohen48.tap.api.v1.HeapLeak
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import shark.AndroidMetadataExtractor
import shark.AndroidObjectInspectors
import shark.AndroidReferenceMatchers
import shark.FilteringLeakingObjectFinder
import shark.HeapAnalysisFailure
import shark.HeapAnalysisSuccess
import shark.HeapAnalyzer
import shark.Leak
import shark.LibraryLeak
import shark.OnAnalysisProgressListener
import java.nio.file.Path

/**
 * Finds leaked objects in an Android heap dump with [Shark](https://square.github.io/leakcanary/shark/),
 * LeakCanary's heap analysis library, using its Android defaults: objects Android has finished
 * with (a destroyed `Activity`, a detached `View`, a `Fragment` whose view was destroyed, a cleared
 * `ViewModel`...) that are still strongly reachable, each with the shortest path that holds it.
 * Known Android and library leaks (`AndroidReferenceMatchers.appDefaults`) are reported apart.
 * With the dumped build's R8 / ProGuard mapping, names are restored before anything is matched.
 */
object HeapLeakFinder {
    suspend fun find(
        heapDump: Path,
        computeRetainedSize: Boolean,
        timeoutMs: Long,
        mapping: Path? = null,
    ): FindLeaksResponse {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        // Shark checks nothing itself: the listener it calls between steps ends the analysis on a
        // cancelled call (runInterruptible interrupts the thread) or a passed deadline.
        val listener =
            OnAnalysisProgressListener {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                if (System.nanoTime() > deadline) throw AnalysisDeadline()
            }
        val started = System.nanoTime()
        val result =
            runInterruptible(Dispatchers.IO) {
                val names = mapping?.let(ObfuscationMappings::read)
                HeapAnalyzer(listener).analyze(
                    heapDumpFile = heapDump.toFile(),
                    leakingObjectFinder = FilteringLeakingObjectFinder(AndroidObjectInspectors.appLeakingObjectFilters),
                    referenceMatchers = AndroidReferenceMatchers.appDefaults,
                    computeRetainedHeapSize = computeRetainedSize,
                    objectInspectors = AndroidObjectInspectors.appDefaults,
                    metadataExtractor = AndroidMetadataExtractor,
                    proguardMapping = names,
                )
            }
        return when (result) {
            is HeapAnalysisFailure -> {
                val cause = result.exception.cause
                if (cause is AnalysisDeadline) throw AnalysisTimeoutException("The leak search did not finish within $timeoutMs ms", timeoutMs)
                if (cause is InterruptedException) throw kotlinx.coroutines.CancellationException("leak search cancelled")
                // Shark wraps what went wrong; a JVM heap dump fails in AndroidMetadataExtractor.
                throw AnalysisInputException("Shark could not analyse the heap dump: ${cause?.message ?: result.exception.message}", result.exception)
            }

            is HeapAnalysisSuccess -> {
                FindLeaksResponse
                    .newBuilder()
                    .addAllApplicationLeaks(result.applicationLeaks.map { it.toProto() })
                    .addAllLibraryLeaks(result.libraryLeaks.map { it.toProto() })
                    .setUnreachableObjects(result.unreachableObjects.size)
                    .putAllMetadata(result.metadata)
                    .setAnalysisDurationMs((System.nanoTime() - started) / 1_000_000)
                    .build()
                    .also { response ->
                        if (response.serializedSize > AnalysisLimits.MAX_RESPONSE_BYTES) {
                            throw AnalysisResultTooLargeException(
                                "The leaks are ${response.serializedSize} bytes, more than ${AnalysisLimits.MAX_RESPONSE_BYTES}",
                            )
                        }
                    }
            }
        }
    }

    private class AnalysisDeadline : RuntimeException()

    private fun Leak.toProto(): HeapLeak =
        HeapLeak
            .newBuilder()
            .setSignature(signature)
            .setShortDescription(shortDescription)
            .setLibraryDescription((this@toProto as? LibraryLeak)?.description.orEmpty())
            .apply {
                totalRetainedHeapByteSize?.let { retainedHeapBytes = it.toLong() }
                totalRetainedObjectCount?.let { retainedObjectCount = it.toLong() }
            }.addAllTraces(leakTraces.map { it.toString() })
            .build()
}
