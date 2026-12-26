package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.CpuSamplingConfig
import io.github.noamcohen48.tap.api.v1.StartAppProfileRequest
import io.github.noamcohen48.tap.api.v1.StartPerformanceCaptureRequest
import io.github.noamcohen48.tap.api.v1.StartSystemTraceRequest
import io.github.noamcohen48.tap.host.AppProfileConfig
import io.github.noamcohen48.tap.host.AppProfiles
import io.github.noamcohen48.tap.host.PerformanceOptions
import io.github.noamcohen48.tap.host.SystemTraceConfig
import io.github.noamcohen48.tap.host.SystemTraceConfigs
import kotlinx.coroutines.flow.catch

/** The options [request] asks for, defaults filled in; [InvalidArgumentException] outside their limits. */
internal fun performanceOptions(request: StartPerformanceCaptureRequest): PerformanceOptions {
    val frameInterval = request.frameIntervalMs.takeIf { it != 0 }?.toLong() ?: PerformanceOptions.DEFAULT_FRAME_INTERVAL_MS
    argument(frameInterval in PerformanceOptions.MIN_FRAME_INTERVAL_MS..PerformanceOptions.MAX_FRAME_INTERVAL_MS) {
        "frame_interval_ms must be 0 (default ${PerformanceOptions.DEFAULT_FRAME_INTERVAL_MS}) or " +
            "${PerformanceOptions.MIN_FRAME_INTERVAL_MS}..${PerformanceOptions.MAX_FRAME_INTERVAL_MS}"
    }
    val memory = request.memoryIntervalMs.toLong()
    argument(memory == 0L || memory in PerformanceOptions.MIN_MEMORY_INTERVAL_MS..PerformanceOptions.MAX_SAMPLE_INTERVAL_MS) {
        "memory_interval_ms must be 0 (off) or ${PerformanceOptions.MIN_MEMORY_INTERVAL_MS}..${PerformanceOptions.MAX_SAMPLE_INTERVAL_MS}"
    }
    val process = request.processIntervalMs.toLong()
    argument(process == 0L || process in PerformanceOptions.MIN_PROCESS_INTERVAL_MS..PerformanceOptions.MAX_SAMPLE_INTERVAL_MS) {
        "process_interval_ms must be 0 (off) or ${PerformanceOptions.MIN_PROCESS_INTERVAL_MS}..${PerformanceOptions.MAX_SAMPLE_INTERVAL_MS}"
    }
    val maxSeconds = request.maxSeconds.takeIf { it != 0 } ?: PerformanceOptions.DEFAULT_MAX_SECONDS
    argument(maxSeconds in 1..PerformanceOptions.MAX_SECONDS) {
        "max_seconds must be 0 (default ${PerformanceOptions.DEFAULT_MAX_SECONDS}) or 1..${PerformanceOptions.MAX_SECONDS}"
    }
    argument(request.frames || memory > 0 || process > 0) { "frames, memory_interval_ms or process_interval_ms must be set" }
    return PerformanceOptions(
        frames = request.frames,
        frameIntervalMs = frameInterval,
        memoryIntervalMs = memory,
        processIntervalMs = process,
        maxSeconds = maxSeconds,
    )
}

/** The trace [request] asks for; [InvalidArgumentException] when a value of it is bad. */
internal fun systemTraceConfig(request: StartSystemTraceRequest): SystemTraceConfig =
    when (request.configCase) {
        StartSystemTraceRequest.ConfigCase.BUILT_IN -> {
            val builtIn = request.builtIn
            SystemTraceConfig.BuiltIn(
                appPackages = builtIn.appPackagesList,
                atraceCategories = builtIn.atraceCategoriesList,
                bufferSizeKb = builtIn.bufferSizeKb.takeIf { it != 0 } ?: SystemTraceConfigs.DEFAULT_BUFFER_KB,
                maxSeconds = builtIn.maxSeconds.takeIf { it != 0 } ?: SystemTraceConfigs.DEFAULT_MAX_SECONDS,
                nativeHeapPackages = builtIn.nativeHeapPackagesList,
                nativeHeapSamplingBytes =
                    builtIn.nativeHeapSamplingBytes.takeIf { it != 0 } ?: SystemTraceConfigs.DEFAULT_HEAP_SAMPLING_BYTES,
                javaHeapPackages = builtIn.javaHeapPackagesList,
            ).also { built ->
                // Checked here so a bad value is INVALID_ARGUMENT before anything runs.
                try {
                    SystemTraceConfigs.builtIn(built, SystemTraceConfigs.MIN_API)
                } catch (invalid: IllegalArgumentException) {
                    throw InvalidArgumentException(invalid.message ?: "invalid built_in config")
                }
            }
        }

        StartSystemTraceRequest.ConfigCase.CONFIG_TEXT -> {
            try {
                SystemTraceConfig.Text(SystemTraceConfigs.checkText(request.configText))
            } catch (invalid: IllegalArgumentException) {
                throw InvalidArgumentException(invalid.message ?: "invalid config_text")
            }
        }

        else -> {
            throw InvalidArgumentException("built_in or config_text is required")
        }
    }

/** The profiler [request] asks for, before [AppProfiles.check]; [InvalidArgumentException] when it names none. */
internal fun appProfileConfig(request: StartAppProfileRequest): AppProfileConfig =
    when (request.profilerCase) {
        StartAppProfileRequest.ProfilerCase.CPU_SAMPLING -> {
            val cpu = request.cpuSampling
            AppProfileConfig.CpuSampling(
                frequencyHz = cpu.frequencyHz.takeIf { it != 0 } ?: AppProfiles.DEFAULT_FREQUENCY_HZ,
                event = cpu.event.ifEmpty { AppProfiles.DEFAULT_EVENT },
                callGraph =
                    when (cpu.callGraph) {
                        CpuSamplingConfig.CallGraph.CALL_GRAPH_UNSPECIFIED, CpuSamplingConfig.CallGraph.CALL_GRAPH_DWARF -> {
                            AppProfileConfig.CallGraph.DWARF
                        }

                        CpuSamplingConfig.CallGraph.CALL_GRAPH_FRAME_POINTER -> {
                            AppProfileConfig.CallGraph.FRAME_POINTER
                        }

                        CpuSamplingConfig.CallGraph.CALL_GRAPH_NONE -> {
                            AppProfileConfig.CallGraph.NONE
                        }

                        else -> {
                            throw InvalidArgumentException("call_graph ${cpu.callGraphValue} is not a call graph")
                        }
                    },
                maxSeconds = cpu.maxSeconds.takeIf { it != 0 } ?: AppProfiles.DEFAULT_MAX_SECONDS,
            )
        }

        StartAppProfileRequest.ProfilerCase.METHOD_TRACE -> {
            AppProfileConfig.MethodTrace(
                samplingIntervalUs = request.methodTrace.samplingIntervalUs.takeIf { it != 0 } ?: AppProfiles.DEFAULT_SAMPLING_INTERVAL_US,
                everyCall = request.methodTrace.everyCall,
            )
        }

        else -> {
            throw InvalidArgumentException("cpu_sampling or method_trace is required")
        }
    }
