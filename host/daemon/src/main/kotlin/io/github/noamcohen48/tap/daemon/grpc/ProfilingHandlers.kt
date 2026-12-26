package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.AppProfileResult
import io.github.noamcohen48.tap.api.v1.DumpHeapRequest
import io.github.noamcohen48.tap.api.v1.DumpHeapResponse
import io.github.noamcohen48.tap.api.v1.HeapDumpResult
import io.github.noamcohen48.tap.api.v1.StartAppProfileRequest
import io.github.noamcohen48.tap.api.v1.StartAppProfileResponse
import io.github.noamcohen48.tap.api.v1.StartPerformanceCaptureRequest
import io.github.noamcohen48.tap.api.v1.StartPerformanceCaptureResponse
import io.github.noamcohen48.tap.api.v1.StartSystemTraceRequest
import io.github.noamcohen48.tap.api.v1.StartSystemTraceResponse
import io.github.noamcohen48.tap.api.v1.StopAppProfileRequest
import io.github.noamcohen48.tap.api.v1.StopAppProfileResponse
import io.github.noamcohen48.tap.api.v1.StopPerformanceCaptureRequest
import io.github.noamcohen48.tap.api.v1.StopPerformanceCaptureResponse
import io.github.noamcohen48.tap.api.v1.StopSystemTraceRequest
import io.github.noamcohen48.tap.api.v1.StopSystemTraceResponse
import io.github.noamcohen48.tap.api.v1.SystemTraceResult
import io.github.noamcohen48.tap.daemon.core.TapDaemon
import io.github.noamcohen48.tap.host.ANDROID_PACKAGE_NAME
import io.github.noamcohen48.tap.host.AppProfiles
import io.github.noamcohen48.tap.host.DRIVER_PACKAGE
import io.github.noamcohen48.tap.host.DriverClient
import io.github.noamcohen48.tap.host.MediaClock
import io.github.noamcohen48.tap.host.PerformanceSampler
import io.github.noamcohen48.tap.protocol.Commands
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow

/** The RPCs that start a performance capture, system trace, app profile or heap dump and return it. */
internal class ProfilingHandlers(
    private val daemon: TapDaemon,
    private val transfers: FileTransfers,
) {
    suspend fun startPerformanceCapture(request: StartPerformanceCaptureRequest): StartPerformanceCaptureResponse =
        reply {
            val options = performanceOptions(request)
            val pkg = request.packageName
            argument(ANDROID_PACKAGE_NAME.matches(pkg)) { "package_name must be an Android package name" }
            argument(pkg != DRIVER_PACKAGE && !pkg.startsWith("$DRIVER_PACKAGE.")) { "package_name must not be Tap's driver" }
            val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId)
            val client = attached.deviceSession.client
            val sampler =
                PerformanceSampler(
                    adb = daemon.config.adb,
                    serial = attached.deviceSession.serial,
                    packageName = pkg,
                    options = options,
                    deviceClock = { deviceMonotonicNs(client) },
                    log = daemon.config.log,
                )
            val started = attached.performance.start(sampler)
            StartPerformanceCaptureResponse
                .newBuilder()
                .setClockId(MediaClock.id)
                .setStartedMonotonicNs(started)
                .build()
        }

    suspend fun stopPerformanceCapture(request: StopPerformanceCaptureRequest): StopPerformanceCaptureResponse =
        reply {
            val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId, requireDriver = false)
            StopPerformanceCaptureResponse.newBuilder().setCapture(attached.performance.stop()).build()
        }

    suspend fun startSystemTrace(request: StartSystemTraceRequest): StartSystemTraceResponse =
        reply {
            val config = systemTraceConfig(request)
            val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId)
            val client = attached.deviceSession.client
            val trace =
                attached.systemTrace.start {
                    attached.deviceSession.startSystemTrace(config, { deviceMonotonicNs(client) }, daemon.config.log)
                }
            StartSystemTraceResponse
                .newBuilder()
                .setClockId(MediaClock.id)
                .setStartedMonotonicNs(trace.startedNs)
                .setConfigText(trace.configText)
                .build()
        }

    /**
     * Copies the trace into an owner-only file under the state dir, then streams it in
     * [PULL_CHUNK_BYTES] chunks and the result. Failures before the first chunk are statuses.
     */
    fun stopSystemTrace(request: StopSystemTraceRequest): Flow<StopSystemTraceResponse> =
        flow {
            transfers.withUpload("trace") { target ->
                val (attached, file) =
                    reply {
                        val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId, requireDriver = false)
                        attached to attached.systemTrace.stop { it.stop(target) }
                    }
                val (size, sha256) = transfers.chunks(target) { emit(StopSystemTraceResponse.newBuilder().setChunk(it).build()) }
                val result =
                    SystemTraceResult
                        .newBuilder()
                        .setClockId(MediaClock.id)
                        .setAttachedDeviceId(attached.id)
                        .setStartedMonotonicNs(file.startedNs)
                        .setFinishedMonotonicNs(file.finishedNs)
                        .setSizeBytes(size)
                        .setSha256(sha256)
                        .setFormat(SYSTEM_TRACE_FORMAT)
                        .setPerfettoOutput(file.perfettoOutput)
                        .setEndedBeforeStop(file.endedBeforeStop)
                        .apply { file.deviceClock?.let { deviceClock = it } }
                        .build()
                emit(StopSystemTraceResponse.newBuilder().setResult(result).build())
            }
        }

    /**
     * Dumps the app's Java heap into an owner-only file under the state dir, then streams it like
     * [stopSystemTrace]. Failures before the first chunk are statuses.
     */
    fun dumpHeap(request: DumpHeapRequest): Flow<DumpHeapResponse> =
        flow {
            transfers.withUpload("heap") { target ->
                val (attached, file) =
                    reply {
                        val pkg = request.packageName
                        argument(ANDROID_PACKAGE_NAME.matches(pkg)) { "package_name must be an Android package name" }
                        argument(pkg != DRIVER_PACKAGE && !pkg.startsWith("$DRIVER_PACKAGE.")) { "package_name must not be Tap's driver" }
                        val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId, requireDriver = false)
                        attached to attached.deviceSession.dumpHeap(pkg, request.collectGarbage, target)
                    }
                val (size, sha256) = transfers.chunks(target) { emit(DumpHeapResponse.newBuilder().setChunk(it).build()) }
                val result =
                    HeapDumpResult
                        .newBuilder()
                        .setClockId(MediaClock.id)
                        .setAttachedDeviceId(attached.id)
                        .setPackageName(request.packageName)
                        .setPid(file.pid)
                        .setStartedMonotonicNs(file.startedNs)
                        .setFinishedMonotonicNs(file.finishedNs)
                        .setSizeBytes(size)
                        .setSha256(sha256)
                        .setFormat(HEAP_DUMP_FORMAT)
                        .build()
                emit(DumpHeapResponse.newBuilder().setResult(result).build())
            }
        }

    suspend fun startAppProfile(request: StartAppProfileRequest): StartAppProfileResponse =
        reply {
            val pkg = request.packageName
            argument(ANDROID_PACKAGE_NAME.matches(pkg)) { "package_name must be an Android package name" }
            argument(pkg != DRIVER_PACKAGE && !pkg.startsWith("$DRIVER_PACKAGE.")) { "package_name must not be Tap's driver" }
            val config = appProfileConfig(request)
            try {
                AppProfiles.check(config)
            } catch (invalid: IllegalArgumentException) {
                throw InvalidArgumentException(invalid.message ?: "invalid profiler config")
            }
            val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId, requireDriver = false)
            val profile = attached.appProfile.start { attached.deviceSession.startAppProfile(pkg, config, daemon.config.log) }
            StartAppProfileResponse
                .newBuilder()
                .setClockId(MediaClock.id)
                .setStartedMonotonicNs(profile.startedNs)
                .setPid(profile.pid)
                .build()
        }

    /** Ends the profile, then streams its file like [stopSystemTrace]. Failures before the first chunk are statuses. */
    fun stopAppProfile(request: StopAppProfileRequest): Flow<StopAppProfileResponse> =
        flow {
            transfers.withUpload("profile") { target ->
                val (attached, stopped) =
                    reply {
                        val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId, requireDriver = false)
                        attached to attached.appProfile.stop { it to it.stop(target) }
                    }
                val (profile, file) = stopped
                val (size, sha256) = transfers.chunks(target) { emit(StopAppProfileResponse.newBuilder().setChunk(it).build()) }
                val result =
                    AppProfileResult
                        .newBuilder()
                        .setClockId(MediaClock.id)
                        .setAttachedDeviceId(attached.id)
                        .setPackageName(profile.packageName)
                        .setStartedMonotonicNs(file.startedNs)
                        .setFinishedMonotonicNs(file.finishedNs)
                        .setSizeBytes(size)
                        .setSha256(sha256)
                        .setFormat(file.format)
                        .setProfilerOutput(file.profilerOutput)
                        .setEndedBeforeStop(file.endedBeforeStop)
                        .build()
                emit(StopAppProfileResponse.newBuilder().setResult(result).build())
            }
        }
}

/** The device's CLOCK_MONOTONIC through the driver, or null (an older driver, no driver). */
internal suspend fun deviceMonotonicNs(client: DriverClient): Long? =
    try {
        client
            .execute(Commands.deviceInfo(), Defaults.ACTION_TIMEOUT_MS)
            .deviceInfo
            .takeIf { it.hasMonotonicNs() }
            ?.monotonicNs
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

/** `SystemTraceResult.format`: a Perfetto protobuf trace. */
private const val SYSTEM_TRACE_FORMAT = "perfetto-trace"

/** `HeapDumpResult.format`: Android's hprof variant (`hprof-conv` turns it into standard hprof). */
private const val HEAP_DUMP_FORMAT = "android-hprof"
