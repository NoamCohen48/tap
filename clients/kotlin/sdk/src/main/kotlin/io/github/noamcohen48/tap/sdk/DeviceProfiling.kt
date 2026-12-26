package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.BuiltInTraceConfig
import io.github.noamcohen48.tap.api.v1.CpuSamplingConfig
import io.github.noamcohen48.tap.api.v1.DumpHeapRequest
import io.github.noamcohen48.tap.api.v1.MethodTraceConfig
import io.github.noamcohen48.tap.api.v1.StartAppProfileRequest
import io.github.noamcohen48.tap.api.v1.StartAppProfileResponse
import io.github.noamcohen48.tap.api.v1.StartPerformanceCaptureRequest
import io.github.noamcohen48.tap.api.v1.StartSystemTraceRequest
import io.github.noamcohen48.tap.api.v1.StopAppProfileRequest
import io.github.noamcohen48.tap.api.v1.StopPerformanceCaptureRequest
import io.github.noamcohen48.tap.api.v1.StopSystemTraceRequest
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Performance captures, system traces, heap dumps and app profiles of a [Device]. */
internal class DeviceProfiling(
    private val device: Device,
) {
    private val ownerConnection get() = device.ownerConnection
    private val client get() = ownerConnection.client
    private val attachedDeviceId get() = device.attachedDeviceId
    private val serial get() = device.serial

    suspend fun startPerformanceCapture(
        packageName: String,
        frames: Boolean,
        frameInterval: Duration,
        memoryInterval: Duration?,
        processInterval: Duration?,
        maxDuration: Duration,
    ) {
        ensureTapBound("Device.startPerformanceCapture")
        require(frames || memoryInterval != null || processInterval != null) { "Sample frames, memory or process" }
        require(frameInterval in 100.milliseconds..2.seconds) { "frameInterval must be 100 ms to 2 s" }
        require(memoryInterval == null || memoryInterval in 250.milliseconds..1.minutes) { "memoryInterval must be 250 ms to 1 min" }
        require(processInterval == null || processInterval in 50.milliseconds..1.minutes) { "processInterval must be 50 ms to 1 min" }
        require(maxDuration in 1.seconds..60.minutes) { "maxDuration must be 1 s to 60 min" }
        device.admitted("Device.startPerformanceCapture") {
            mapped(serial) {
                client.devices.withDeadlineAfter(60, TimeUnit.SECONDS).startPerformanceCapture(
                    StartPerformanceCaptureRequest
                        .newBuilder()
                        .setClientConnectionId(ownerConnection.id)
                        .setAttachedDeviceId(attachedDeviceId)
                        .setPackageName(packageName)
                        .setFrames(frames)
                        .setFrameIntervalMs(frameInterval.inWholeMilliseconds.toInt())
                        .setMemoryIntervalMs(memoryInterval?.inWholeMilliseconds?.toInt() ?: 0)
                        .setProcessIntervalMs(processInterval?.inWholeMilliseconds?.toInt() ?: 0)
                        .setMaxSeconds(maxDuration.inWholeSeconds.toInt())
                        .build(),
                )
            }
        }
    }

    suspend fun stopPerformanceCapture(): PerformanceCapture =
        device.admitted("Device.stopPerformanceCapture") {
            mapped(serial) {
                client.devices
                    .withDeadlineAfter(60, TimeUnit.SECONDS)
                    .stopPerformanceCapture(
                        StopPerformanceCaptureRequest
                            .newBuilder()
                            .setClientConnectionId(ownerConnection.id)
                            .setAttachedDeviceId(attachedDeviceId)
                            .build(),
                    ).capture
                    .toModel()
            }
        }

    suspend fun startSystemTrace(
        appPackages: List<String>,
        categories: List<String>,
        bufferSizeKb: Int,
        maxDuration: Duration,
        nativeHeapPackages: List<String>,
        nativeHeapSamplingBytes: Int,
        javaHeapPackages: List<String>,
    ): String {
        require(bufferSizeKb in 1_024..524_288) { "bufferSizeKb must be 1024 to 524288" }
        require(nativeHeapSamplingBytes in 1..16_777_216) { "nativeHeapSamplingBytes must be 1 to 16777216" }
        require(maxDuration in 1.seconds..60.minutes) { "maxDuration must be 1 s to 60 min" }
        return startSystemTrace(
            StartSystemTraceRequest.newBuilder().setBuiltIn(
                BuiltInTraceConfig
                    .newBuilder()
                    .addAllAppPackages(appPackages)
                    .addAllAtraceCategories(categories)
                    .setBufferSizeKb(bufferSizeKb)
                    .setMaxSeconds(maxDuration.inWholeSeconds.toInt())
                    .addAllNativeHeapPackages(nativeHeapPackages)
                    .setNativeHeapSamplingBytes(nativeHeapSamplingBytes)
                    .addAllJavaHeapPackages(javaHeapPackages),
            ),
        )
    }

    suspend fun startSystemTrace(request: StartSystemTraceRequest.Builder): String {
        ensureTapBound("Device.startSystemTrace")
        return device.admitted("Device.startSystemTrace") {
            mapped(serial) {
                client.devices
                    .withDeadlineAfter(60, TimeUnit.SECONDS)
                    .startSystemTrace(
                        request
                            .setClientConnectionId(ownerConnection.id)
                            .setAttachedDeviceId(attachedDeviceId)
                            .build(),
                    ).configText
            }
        }
    }

    suspend fun stopSystemTrace(target: Path): SystemTrace {
        ensureTapBound("Device.stopSystemTrace")
        val request =
            StopSystemTraceRequest
                .newBuilder()
                .setClientConnectionId(ownerConnection.id)
                .setAttachedDeviceId(attachedDeviceId)
                .build()
        val (result, file) =
            saveVerified(target, ".tap-trace-") { out ->
                device.admitted("Device.stopSystemTrace") {
                    client.devices
                        .stopSystemTrace(request)
                        .writeVerified(out, "the system trace", serial, { if (it.hasResult()) it.result else null }, { it.chunk }, { it.sha256 })
                }
            }
        return result.toModel(file)
    }

    suspend fun dumpHeap(
        packageName: String,
        target: Path,
        collectGarbage: Boolean,
    ): HeapDump {
        ensureTapBound("Device.dumpHeap")
        val request =
            DumpHeapRequest
                .newBuilder()
                .setClientConnectionId(ownerConnection.id)
                .setAttachedDeviceId(attachedDeviceId)
                .setPackageName(packageName)
                .setCollectGarbage(collectGarbage)
                .build()
        val (result, file) =
            saveVerified(target, ".tap-heap-") { out ->
                device.admitted("Device.dumpHeap") {
                    client.devices
                        .dumpHeap(request)
                        .writeVerified(out, "the heap dump", serial, { if (it.hasResult()) it.result else null }, { it.chunk }, { it.sha256 })
                }
            }
        return result.toModel(file)
    }

    suspend fun startCpuProfile(
        packageName: String,
        frequencyHz: Int,
        event: String,
        callGraph: CallGraph,
        maxDuration: Duration,
    ) {
        require(frequencyHz in 1..20_000) { "frequencyHz must be 1 to 20000" }
        require(maxDuration in 1.seconds..60.minutes) { "maxDuration must be 1 s to 60 min" }
        startAppProfile(
            StartAppProfileRequest.newBuilder().setPackageName(packageName).setCpuSampling(
                CpuSamplingConfig
                    .newBuilder()
                    .setFrequencyHz(frequencyHz)
                    .setEvent(event)
                    .setCallGraph(callGraph.wire)
                    .setMaxSeconds(maxDuration.inWholeSeconds.toInt()),
            ),
        )
    }

    suspend fun startMethodTrace(
        packageName: String,
        samplingInterval: Duration,
        everyCall: Boolean,
    ): Int {
        require(samplingInterval in 100.microseconds..1.seconds) { "samplingInterval must be 100 µs to 1 s" }
        return startAppProfile(
            StartAppProfileRequest.newBuilder().setPackageName(packageName).setMethodTrace(
                MethodTraceConfig
                    .newBuilder()
                    .setSamplingIntervalUs(samplingInterval.inWholeMicroseconds.toInt())
                    .setEveryCall(everyCall),
            ),
        ).pid
    }

    private suspend fun startAppProfile(request: StartAppProfileRequest.Builder): StartAppProfileResponse {
        ensureTapBound("Device.startAppProfile")
        return device.admitted("Device.startAppProfile") {
            mapped(serial) {
                client.devices
                    .withDeadlineAfter(60, TimeUnit.SECONDS)
                    .startAppProfile(
                        request
                            .setClientConnectionId(ownerConnection.id)
                            .setAttachedDeviceId(attachedDeviceId)
                            .build(),
                    )
            }
        }
    }

    suspend fun stopAppProfile(target: Path): AppProfile {
        ensureTapBound("Device.stopAppProfile")
        val request =
            StopAppProfileRequest
                .newBuilder()
                .setClientConnectionId(ownerConnection.id)
                .setAttachedDeviceId(attachedDeviceId)
                .build()
        val (result, file) =
            saveVerified(target, ".tap-profile-") { out ->
                device.admitted("Device.stopAppProfile") {
                    client.devices
                        .stopAppProfile(request)
                        .writeVerified(out, "the app profile", serial, { if (it.hasResult()) it.result else null }, { it.chunk }, { it.sha256 })
                }
            }
        return result.toModel(file)
    }

    suspend fun profiled(
        target: Path,
        block: suspend () -> Unit,
    ): AppProfile {
        try {
            block()
        } catch (failure: Throwable) {
            runCatching { stopAppProfile(target) }.exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        }
        return stopAppProfile(target)
    }
}
