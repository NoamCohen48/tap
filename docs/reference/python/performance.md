# Performance

`app.capture_performance(...)` / `device.start_performance_capture(...)`: frame timings, memory and
process samples, and launch timing; `device.system_trace(...)`: Perfetto system traces;
`app.cpu_profile(...)` / `app.method_trace(...)`: CPU profiles; `connection.analysis`: the server's
analysis of traces and heap dumps. Guide: [Performance](../../guide/performance.md).

::: tap_e2e.performance.PerformanceRun

::: tap_e2e.performance.PerformanceCapture

::: tap_e2e.performance.FrameSummary

::: tap_e2e.performance.FrameTiming

::: tap_e2e.performance.FrameCounters

::: tap_e2e.performance.MemorySample

::: tap_e2e.performance.ProcessSample

::: tap_e2e.performance.CpuUsage

::: tap_e2e.performance.PerformanceEvent

::: tap_e2e.performance.PerformanceEventKind

::: tap_e2e.performance.PerformanceSource

::: tap_e2e.performance.DeviceClockMapping

::: tap_e2e.performance.LaunchTiming

::: tap_e2e.performance.LaunchReport

::: tap_e2e.performance.LaunchReportKind

::: tap_e2e.performance.DisplayRefresh

::: tap_e2e.performance.HeapDump

::: tap_e2e.performance.AppProfileRun

::: tap_e2e.performance.AppProfile

::: tap_e2e.performance.SystemTraceRun

::: tap_e2e.performance.SystemTrace

::: tap_e2e.analysis.Analysis

::: tap_e2e.analysis.TraceAnalysis

::: tap_e2e.analysis.AppStartup

::: tap_e2e.analysis.TraceFrame

::: tap_e2e.analysis.HeapClassesQuery

::: tap_e2e.analysis.JavaHeap

::: tap_e2e.analysis.HeapClass

::: tap_e2e.analysis.SqlRows

::: tap_e2e.analysis.HeapLeaks

::: tap_e2e.analysis.HeapLeak

::: tap_e2e.analysis.CpuProfileReport

::: tap_e2e.analysis.CpuFunction

::: tap_e2e.analysis.CpuThread

::: tap_e2e.analysis.CpuStack
