# Performance capture

Status: decision record + roadmap. Tier 1 is implemented (`StartPerformanceCapture` /
`StopPerformanceCapture`, launch timing on `Launch` / `ColdLaunch` / `Foreground`), tier 2 is
implemented (system traces, `Displayed` / `Fully drawn` launch reports, the display refresh
rate), tier 3 is implemented (Java heap dumps of debuggable apps, native and Java heap profiles
in a system trace, simpleperf CPU profiles and ART method traces), and tier 4 is implemented in
the server (`AnalysisService`: Trace Processor queries and Shark leak detection over uploaded
files). Date: 2026-12-21.

Tap measures and returns data. The caller owns everything after that: what counts as slow, failing a
test, keeping a history, reports and CI gates. Tap adds nothing to the app under test. No
library, manifest change or rebuild is needed for tier 1. The driver stays out of it: every
source below is read over `adb shell` by `:host:core`, so a capture keeps working after the
driver is lost.

The remaining delta to the plan lives in `framework-gaps.md`: Artifacts, events, reports. The
broader testing-gaps catalog that also lists performance is a separate, unmerged docs change.

## How the facts here were checked

Every command, output format, API level and app requirement below was checked against a primary
source on 2026-12-19. The sources were AOSP source at release tags, Perfetto source and docs at a
tag, upstream repositories at a commit, the Linux man pages, and developer.android.com, which
cannot be pinned, so it was read that day. Where the docs and the source disagree, the source
wins and the difference is noted. Anything only inferred is marked **unverified**.

Pinned revisions:

- [Perfetto v60.0](https://github.com/google/perfetto/tree/11254f93e8603fc76f6e821363993d1c7f2a2f4f),
  `11254f93e8603fc76f6e821363993d1c7f2a2f4f` (Apache-2.0). Docs and source.
- AOSP `platform/frameworks/base`, tags `android-6.0.0_r1` … `android-14.0.0_r1`
  (`https://android.googlesource.com/platform/frameworks/base/+/refs/tags/<tag>/`), and
  `android14-release` at `6e47c7075b91983ae501114425ea25e6df7690c8`. HWUI `FrameInfo`,
  `JankTracker`, `ActivityThread.dumpMemInfo`, `ActivityManagerShellCommand`,
  `ActivityManagerService`, `ActivityMetricsLogger`.
- AOSP `platform/system/core` and `platform/packages/modules/adb` at `android-7.0.0_r1` /
  `android-14.0.0_r1` (procfs mount, adbd groups); `platform/system/sepolicy` `shell.te` at the
  same tags.
- AOSP `platform/system/extras` (simpleperf docs), `main` at
  `fc2494a2abd7ab21774d03deb09c1362bbb0bba8`.
- [square/leakcanary](https://github.com/square/leakcanary/tree/d130713b7902f622e8c964978a5c82b1a672d063),
  `d130713b7902f622e8c964978a5c82b1a672d063` (HEAD), and tag v2.14
  `8d29638ccf25e15d84b0119b6617f0069bc0b2d8` (Apache-2.0). Shark, Shark CLI, LeakCanary.
- [appium/appium-android-driver](https://github.com/appium/appium-android-driver/blob/ce35384b86ed2e4c496212743581ff53155b16b6/lib/commands/performance.ts),
  `ce35384b86ed2e4c496212743581ff53155b16b6` (Apache-2.0). `getPerformanceData`.
- [callstack/agent-device](https://github.com/callstack/agent-device/tree/6a79356486fee7c71ad9b6809ddd1b2e222ae76b),
  `6a79356486fee7c71ad9b6809ddd1b2e222ae76b` (MIT). This is a newer pin than the one in
  `upstream-reference-audit.md`; its `perf` commands were added since then.
- The removed developer.android.com page "Test UI performance" (the framestats column
  reference), read through the Wayback Machine:
  http://web.archive.org/web/20201217065139/https://developer.android.com/training/testing/performance.
- Linux man-pages 6.20, `proc_pid_stat(5)` and `proc_pid_statm(5)`.
- Maven Central and Google Maven metadata and AAR manifests (minimum SDKs of Macrobenchmark,
  JankStats, Shark).

No code was copied from any of these. Tap's parsers are independently written against the
formats.

## Landscape

| Tool | What it gives | Needs | Tap's decision |
|---|---|---|---|
| `dumpsys gfxinfo <pkg> framestats` | per-frame HWUI timestamps (CLOCK_MONOTONIC ns), the last 120 frames per window, and a summary (janky frames, percentiles) | API 23+, nothing in the app. HWUI windows only: Views and Compose, not SurfaceView / TextureView / GL / Vulkan / Flutter | **Tier 1** |
| `dumpsys meminfo <pid>` | App Summary (Java heap, native heap, code, stack, graphics, private other, system, total PSS; RSS from API 30), object counts | nothing in the app. Forces a GC in the app (`runtime.gc()` in `ActivityThread.dumpMemInfo`) and an smaps walk in system_server, with a 5 s pipe timeout | **Tier 1**, opt-in and rate-limited (≥ 250 ms) |
| `/proc/<pid>/stat`, `/proc/<pid>/status` | CPU ticks (user/system), threads, VmRSS / RssAnon / RssFile / RssShmem / VmSwap | readable by shell: hidepid=2,gid=readproc from 7.0, adbd gives shell AID_READPROC, `shell.te` allows `domain` dirs/files | **Tier 1** |
| `am start -W` | `Status`, `LaunchState` (10+), `TotalTime` (= the `Displayed` value), `WaitTime`, `ThisTime` (before 10) | nothing; Tap already launches with it | **Tier 1**, on every launch |
| Perfetto (`perfetto` on device) | system trace: sched, freq, atrace, FrameTimeline jank attribution (12+), process/memory counters, app trace sections (`atrace_apps`) | API 28+, enabled by default from 30 (`persist.traced.enable 1` on 28/29 non-Pixel); `--txt` from 29, config over stdin before 31; FrameTimeline does not cover SurfaceView | **Tier 2**, a trace file artifact |
| heapprofd, `android.java_hprof` (Perfetto) | native allocation profiles (10+), Java heap graphs (11+) | profileable or debuggable app on user builds | **Tier 3** |
| simpleperf | CPU sampling profiles, Firefox Profiler / HTML output | debuggable, or profileable from shell on 10+, or root | **Tier 3** |
| `am profile start/stop`, `--start-profiler` | ART method traces | debuggable or profileable-by-shell (`setProfileApp`) on user builds; heavy instrumentation | **Tier 3** |
| `am dumpheap [-n]` | HPROF / native heap dump | **debuggable only** (`enforceDebuggable`); profileable is not enough | **Tier 3** |
| `dumpsys batterystats` | per-uid power estimates since reset | nothing; minutes-scale data | **Deferred** (below) |
| `dumpsys cpuinfo` | CPU % per process, averaged over the system's own window | nothing | Not used: `/proc` ticks are exact over the caller's window |
| Appium `getPerformanceData` | `cpuinfo`, `memoryinfo`, `batteryinfo`, `networkinfo` as string tables, one shot | — | Reference for parsing only; Tap returns typed time series |
| agent-device `perf` | frames (gfxinfo + `reset`), memory sample, hprof, simpleperf, perfetto | — | Reference. Tap does not `reset` (it would destroy the app's own counters for other readers), and reads the frame columns by enum position, avoiding the label swap below |
| Macrobenchmark | startup / frame / power metrics with iterations and compilation modes | a separate `com.android.test` module built against the app, a profileable release-like target, ProfilerInstaller 1.3+, minSdk 23 (1.4.1) / 24 (1.5.0), refuses emulators by default | **Not to do**: wrapping it would make Tap own a Gradle module in the user's build and rebuild the app; Tap captures from the outside instead |
| LeakCanary, JankStats, StrictMode, in-app tracing libraries | in-process leak detection, per-frame listeners, policy violations | a dependency in the app (JankStats minSdk 23, LeakCanary `debugImplementation`) | **Not to do**: the app under test stays unmodified. A team that already ships them reads their output in the device log (`DeviceLogService`) |
| Android Studio Profiler, AGI | interactive profiling; AGI GPU counters and frame profiling | an IDE / desktop app; Studio needs API 29+, AGI a debuggable app and no emulator | **Not to do**: no dependency on an IDE or desktop tool. Tap's artifacts (tier 2–3 traces, hprof) open in them, and in ui.perfetto.dev, which also opens raw `.hprof` |
| Trace Processor, Shark | SQL over traces (built-in v1 metrics are legacy, trace summarization replaces them); heap analysis (Shark 2.14, JVM 8) | — | **Adapt, in the server** (tier 4): Shark is a dependency of `:host:core`; Trace Processor is an external binary the server runs (`tap start --trace-processor`), not bundled. Clients upload files and get typed results |
| Built-in budgets / thresholds | pass/fail on p90 frame time, memory growth | — | **Not to do**: Tap is a measurement API. Budgets belong to the caller's test |

Deferred: batterystats. Its estimates are minutes-scale, a reset is device-wide and destroys
other readers' data, and the useful numbers need the device unplugged from USB, which `adb`
over USB cannot be. Battery Historian is archived (last commit 2017) and points users at system
tracing, the Macrobenchmark power metric or the Studio power profiler. Revisit with Perfetto
`android.power` (10+, hardware-dependent) in tier 2.

## Which tool answers which question

| Question | Tool | Tier |
|---|---|---|
| Did this scroll or animation drop frames, and which ones? | gfxinfo framestats | 1 |
| How long did a launch take, and was it cold? | `am start -W` | 1 |
| Does memory grow across repeated steps (a leak suspect)? | meminfo + `/proc` RSS over time | 1 |
| How busy was the app's CPU during a step? | `/proc/<pid>/stat` ticks | 1 |
| Did the app process die or restart during a step? | pid tracking in every loop | 1 |
| Why was a frame late: app, SurfaceFlinger or display? | Perfetto FrameTimeline (12+) | 2 |
| What was the main thread doing (binder, GC, locks, scheduling)? | Perfetto sched + atrace | 2 |
| When did the app report fully drawn? | `Fully drawn` log line, already in the device log | 2 (parse) |
| Which functions burn the CPU? | simpleperf | 3 |
| What is holding memory, and what leaks? | java_hprof / `am dumpheap` + Shark | 3–4 |
| Is this slower than last week? | the caller's own history of tier 1 numbers | never in Tap |

## Architecture

```
test (Kotlin / Python)                         Tap server (:host:daemon)                device (adb shell)
  app.capture_performance { … } ──Start──▶ DevicePerformance (one per attachment)
                                             └─ PerformanceSampler (:host:core)
                                                  ├─ baseline gfxinfo read     ──exec──▶ dumpsys gfxinfo pkg framestats
                                                  ├─ clock readings (driver DEVICE_INFO.monotonic_ns, ×3)
                                                  ├─ Loop FRAMES  ─── one long-lived adb shell ──▶ while …; dumpsys gfxinfo; sleep
                                                  ├─ Loop MEMORY  ─── one long-lived adb shell ──▶ while …; pidof; dumpsys meminfo pid; sleep
                                                  └─ Loop PROCESS ─── one long-lived adb shell ──▶ while …; pidof; cat /proc/pid/stat status; sleep
                                ◀─Stop──── kill loops, final gfxinfo read, clock reading, build PerformanceCapture
```

- One `adb shell` child per source runs a device-side loop. It does not open a new `adb shell`
  per sample: a 50 ms `/proc` interval would otherwise spend most of its time on adb process
  start. The loop brackets each read with `@@TAP <i> [pid]` / `@@TAP-END <i>` lines, and a
  daemon reader thread timestamps each block with `MediaClock.nowNs()` when its first line
  arrives. The loop runs a bounded number of iterations
  (`max_seconds * 1000 / interval + 2`), so a lost host still ends the device side.
- The loops run outside the serial's admission lane, like `LogcatCapture`. A capture never
  blocks commands, and commands never delay samples. The baseline and final gfxinfo reads go
  through the lane (`AdbProfiling.gfxinfoFramestats`).
- `pidof <pkg>` names the main process only (secondary `:service` processes have other names).
  It is re-read every iteration, so a restart is followed, not lost.
- Everything is collected in memory and returned once at Stop. There is no streaming RPC: a
  capture is bounded (`max_seconds` ≤ 3600; at most 100 000 frames, 20 000 memory and
  100 000 process samples, after which that source stops with `LIMIT_REACHED`). Measured on
  emulator-5554 (API 34), the reply costs about 180 B per frame, 590 B per memory sample (most of
  it the `fields` map) and 42 B per process sample. A capture at every limit is therefore about
  34 MB, under the clients' 64 MiB receive limit.

This follows the `StartRecording` / `StopRecording` patterns: one capture per attachment
(a second start is `FAILED_PRECONDITION`), the capture is owned by the attachment, and detach,
owner loss and daemon shutdown stop it and discard it before the device lock is released
(`DeviceCleanup.launchDetached` and `close` call `DevicePerformance.close()`, which
never throws). Stop does not need the driver (`requireDriver = false`).

### Clocks

All `*_monotonic_ns` values are on `MediaClock` (`clock_id`). That is the clock of the event log,
`CommandEvidence`, recording timelines and step records, so a caller cuts a capture per step
with `between(started, finished)`.

gfxinfo timestamps are the device's `CLOCK_MONOTONIC`. Tap maps them onto the host clock with
the driver: `DeviceInfo.monotonic_ns` (field 28, the driver's `System.nanoTime()`, which is
`CLOCK_MONOTONIC`). Start takes three readings and keeps the one with the smallest round trip:
offset = device − midpoint(host before, host after), uncertainty = half the round trip. Stop
takes one more reading; when both exist, `drift_ns` is the change in offset over the capture.
Without a driver reading (an older driver, or the driver lost) `device_clock` is absent and
frames carry no `host_monotonic_ns`. They keep their device timestamps, and the baseline-key
filter below still applies. Tap does not use `adb shell cat /proc/uptime` or `date`: their
resolution and adb start latency (tens of ms) are worse than one driver round trip.

### The 120-frame buffer

HWUI keeps the last 120 frames per window (`FrameInfo` ring buffer). At 60 Hz that is 2 s, and
at 120 Hz 1 s. Tap reads every `frame_interval` (default 500 ms, 100–2000) and deduplicates by
`(pid, window index, IntendedVsync)`; the newest copy of a row wins, because a row seen while
in flight can be completed later. When a read's oldest frame of a window is newer than the
previous read's newest, frames may have been lost in between: `FRAMES_MAYBE_MISSED` names the
window and gap. Tap never runs `gfxinfo reset`. A reset would drop the app's own counters and
the summary other tools read, and dedup makes it unnecessary.

Frames from before Start are excluded: with a clock mapping, by intended vsync inside
[start, stop] on the device clock; without one, by excluding every key the baseline read saw.

### Formats Tap parses

- **framestats** (`---PROFILEDATA---` blocks, one per window; the header and each row end with a trailing
  comma). Columns: 6.0/7.0 have 14; 8–10 add `DequeueBufferDuration`, `QueueBufferDuration`;
  11 adds `GpuCompleted`; 12 changes the layout (`FrameTimelineVsyncId`, `InputEventId`,
  `FrameDeadline`, `FrameInterval`, `FrameStartTime`, `SwapBuffersCompleted`,
  `DisplayPresentTime`; `OldestInputEvent`/`NewestInputEvent` removed); 13+ add
  `CommandSubmissionCompleted` (23 columns). Tap reads columns by header name, so unknown
  columns are ignored, and fields a release does not print are absent (`optional`).
  - **Label swap on Android 12+:** HWUI's `FrameInfoNames` lists `"FrameInterval"` before
    `"FrameStartTime"`, but the `FrameInfoIndex` enum stores `FrameStartTime` first, so each
    header labels the other's value. This is still true on AOSP main. Tap therefore takes
    `frame_start_ns` as the larger of the two values (a timestamp) and `frame_interval_ns` as the
    smaller (a duration). agent-device's parser reads `FrameInterval` by name and gets a timestamp.
  - `FLAGS ≠ 0` marks a frame Android leaves out of its own statistics (first frame of a window,
    window changes, …). Tap returns it with its flags; the client summaries skip it by default.
  - **Rows of unfinished frames:** HWUI fills a row while it draws the frame, over the values of
    the frame that had the row before. A read taken mid-frame shows that older frame's
    `FrameCompleted` and `GpuCompleted`, seconds before this one's vsync (measured on API 34), and
    a frame Android skipped (`FLAGS` 8) keeps them for good. Tap keeps a frame only once its
    `FrameCompleted` is not before its `IntendedVsync`; a later read brings the finished row.
  - Summary lines (`Total frames rendered`, `Janky frames`, percentiles) go into
    `FrameCounters.fields` as printed. The 50th percentile is printed from 7.0,
    `Number Frame deadline missed` from 9, GPU percentiles from 11 and `Janky frames (legacy)`
    from 12.
- **meminfo**: the App Summary block, aligned on the `Pss(KB)` / `Rss(KB)` headings. Android 10
  prints `TOTAL:` and has no RSS column; 11+ prints `TOTAL PSS:`, `TOTAL RSS:`,
  `TOTAL SWAP PSS:`. Objects rows give views, view roots, app contexts and activities. Every row
  read is also kept in `fields`. Tap uses the human form, not `--checkin` (a different CSV of
  older fields) or `-c` (a system summary).
- **/proc**: `stat` fields 14/15 (utime/stime, ticks), split after the last `)` because `comm` can
  hold spaces; `status` for `Threads`, `VmRSS`, `RssAnon`, `RssFile`, `RssShmem`, `VmSwap`.
  `ticks_per_second` is the device's `getconf CLK_TCK`. The process loop prints it once
  (`@@TAP-HZ <n>`) before its first read, and 100 (Android's `USER_HZ`) is used when it prints
  nothing. emulator-5554 reports 100.
- **am start -W**: `Status`, `LaunchState` (10+: `COLD`/`WARM`/`HOT`, `RELAUNCH` on 14,
  `UNKNOWN (n)`), `TotalTime` (printed only when ≥ 0), `WaitTime`, `ThisTime` (removed in 10).
  The docs' sample output is stale (it has `ThisTime` and no `LaunchState`).

### Cost

Measured on 2026-12-19 on emulator-5554 (API 34 x86_64, the fixture app on `MotionActivity`).
Each read was timed on the device with `date +%s%N` around it, ten times, so these figures
leave out adb and include about 10 ms of shell overhead for each read:

| Read | Median |
|---|---|
| `dumpsys meminfo <pid>` | ≈ 70 ms |
| `dumpsys gfxinfo <pkg> framestats` | ≈ 17 ms |
| `cat /proc/<pid>/stat /proc/<pid>/status` | ≈ 13 ms |

- gfxinfo: a binder dump of the app's HWUI state. The default of 500 ms leaves a 4× margin on a
  120-frame buffer at 60 Hz.
- meminfo: forces a full GC in the app and an smaps walk. It perturbs what it measures, so it is
  off by default and its interval floor is 250 ms.
- /proc: a file read; floor 50 ms.

Effect on the app's frames: the same 3 × 2 s animation was captured twice per setting. The
settings were frames only, meminfo every 250 ms, and meminfo every second plus `/proc` every
50 ms. All six runs drew 212–219 frames with p50 16.8–17.0 ms. Their p90 (27–46 ms) and max
(50–114 ms) varied more from run to run than between settings. On this emulator, sampling did
not measurably worsen frame times. The emulator's own jank is large, so a small effect could be
hidden. A physical device has not been measured. The guide still recommends a memory interval
of a second or more, because every dump forces a GC.

Clock mapping on the same runs: uncertainty ±2.2–3.0 ms, which is half the driver round trip.
Drift between the start and stop readings was 0.1–4.8 ms over captures of about 8 s. That drift is
larger than the uncertainty, so a frame's `host_monotonic_ns` is good to a few milliseconds,
not to the stated uncertainty alone.

## Tier 1 API (implemented)

### Proto (`tap.v1`, additive)

- `performance.proto`: `StartPerformanceCaptureRequest{client_connection_id, attached_device_id,
  package_name, frames, frame_interval_ms, memory_interval_ms, process_interval_ms, max_seconds}`
  → `{clock_id, started_monotonic_ns}`; `StopPerformanceCaptureRequest` →
  `{capture: PerformanceCapture}`. `PerformanceCapture{clock_id, attached_device_id, package_name,
  started/finished_monotonic_ns, frames[], windows[], frame_counters[], memory[], process[],
  events[], device_clock}`; `FrameTiming`, `FrameCounters`, `MemorySample`, `ProcessSample`,
  `PerformanceEvent{kind, source, host_monotonic_ns, pid, detail}`, `DeviceClockMapping{device_minus_host_ns,
  uncertainty_ns, optional drift_ns}`, `LaunchTiming`.
- `DeviceService.StartPerformanceCapture` / `StopPerformanceCapture` (`device.proto`).
- `app.proto`: `LaunchTiming timing` on `LaunchResponse`, `ForegroundResponse`,
  `ColdLaunchResponse`.
- `command.proto`: `DeviceInfo.monotonic_ns = 28` (device wire; additive within protocol 5.3).
- `capabilities.proto`: `CAPABILITY_PERFORMANCE_FRAMES` (104, CONDITIONAL on the new
  `CAPABILITY_REQUIREMENT_ANDROID_RENDERED_UI`), `_MEMORY` (105), `_PROCESS` (106),
  `CAPABILITY_STOP_PERFORMANCE_CAPTURE` (107, CONDITIONAL on
  `CAPABILITY_REQUIREMENT_PERFORMANCE_CAPTURE_ACTIVE`).

Validation: `INVALID_ARGUMENT` for intervals outside their ranges, nothing to sample, a package
name that is not one, or the driver's package. A second capture or a stop without a capture is
`FAILED_PRECONDITION` (`PerformanceCaptureException`). A read that fails mid-capture is data
(`READ_FAILED`), not an RPC error, and a loop that ends early is `READ_FAILED` with its last
output.

### Clients

Kotlin (`Performance.kt`): `Device.startPerformanceCapture(packageName, frames, frameInterval,
memoryInterval, processInterval, maxDuration)`, `Device.stopPerformanceCapture()`, and
`App.capturePerformance(…) { block }`, which stops even when the block throws and adds a stop
failure as suppressed. `PerformanceCapture.between`, `framesOver`, `frameSummary` (nearest-rank
p50/p90/p95/p99/max, flagged frames excluded by default) and `cpuUsage` (percent of one core
between consecutive samples of the same pid). `App.launch` / `App.foreground` return
`LaunchTiming` (they returned `Unit`); `AppProcess.launchTiming` is set by `coldLaunch`.

Python (`tap_e2e.performance`): the same as dataclasses; `App.capture_performance(...)` is a
context manager yielding a `PerformanceRun` whose `capture` is set when the block ends;
`App.launch` / `foreground` return `LaunchTiming`; `AppProcess.launch_timing`. The async SDK's
`cold_launch` sets it too.

tap-agent: `app launch`, `cold-launch` and `foreground` print Android's launch state and time to
first frame (`cold-launched … (pid 14853) (COLD, first frame 412 ms)`). `perf start PACKAGE`
/ `perf stop` (MCP `perf`) capture through the held session, so the capture lives on the server
across CLI invocations like a recording. Stop saves the whole capture as JSON privately under
`.tap/agent/perf-<serial>-<id>/capture.json` (plus an optional `-o` copy) and prints numbers an
agent can read: frame count and p50/p90/p95/p99/max with flagged frames left out, total PSS
first/last/peak, time-weighted average and maximum CPU, peak threads, event counts and the
clock uncertainty. No verdicts; start and stop are never replayed.

### Tests

- `PerformanceParsersTest`: framestats on Android 6 (14 columns, input-event columns, flags) and 14
  (23 columns, label swap), empty output, meminfo on 10 and 11+ and of a gone process, `/proc`
  stat fields counted after `comm`, `am start -W` across versions.
- `PerformanceSamplerTest`: dedup across overlapping reads with the baseline dropped and a gap
  reported, clock mapping and bounding to the capture, memory and process samples across a
  restart, a full buffer (`LIMIT_REACHED`), a loop that ends early, nothing to sample.
- `DeviceCapabilitiesTest` (RPC coverage), daemon unit suite, native-image reflection metadata.
- Kotlin `WireContractTest` and Python `test_performance.py` against the fake daemon: request
  mapping, model mapping, summaries, `between`, `cpu_usage`, the block helper's failure path.
- Device tests: `PerformanceTest` (Kotlin, `:samples:fixture-tests`) and
  `clients/python/tests/test_performance.py`. They capture the fixture's 2 s animation and check
  frames without a gap, the clock mapping (every frame inside the capture, uncertainty < 50 ms),
  memory and process samples, CPU usage and `CLK_TCK`; then a force-stop and relaunch inside a
  capture (`PROCESS_GONE` / `PROCESS_STARTED`, both pids sampled); then cold-launch and foreground
  timing.
- Device evidence, 2026-12-19, emulator-5554 (API 34) only:
  - Python device suite: 49 passed, 1 skipped.
  - `:samples:fixture-tests`: 50 of 51 passed. The one failure was in the ordered `DeviceActionsTest` (the fixture app was not on screen
    after a relaunch). The class then passed 17/17 when rerun, so it looks flaky and not tied to
    this change.
  - **85e49002 (API 29) was not connected**, so the API 29 framestats and meminfo layouts, and
    `getconf` on its toybox, are checked only by the parser fixtures.

## Tier 2 API: system traces (implemented)

A Perfetto system trace of the whole device, recorded by the device's own `perfetto`, with nothing
added to the app.

### Proto (`tap.v1`, additive)

- `performance.proto`: `StartSystemTraceRequest{client_connection_id, attached_device_id, oneof
  config {BuiltInTraceConfig built_in; string config_text}}` → `{clock_id, started_monotonic_ns,
  config_text}` (the config perfetto runs). `BuiltInTraceConfig{app_packages, atrace_categories,
  buffer_size_kb, max_seconds}`. `StopSystemTraceRequest` → a stream of `StopSystemTraceResponse{oneof
  part {bytes chunk; SystemTraceResult result}}`, the result last: `{clock_id, attached_device_id,
  started/finished_monotonic_ns, size_bytes, sha256, format = "perfetto-trace", perfetto_output,
  ended_before_stop, device_clock}`.
- `DeviceService.StartSystemTrace` / `StopSystemTrace` (`device.proto`).
- `capabilities.proto`: `CAPABILITY_SYSTEM_TRACE` (108, Android 10+) and
  `CAPABILITY_STOP_SYSTEM_TRACE` (109, CONDITIONAL on the new
  `CAPABILITY_REQUIREMENT_SYSTEM_TRACE_ACTIVE`).

### How the server records it (`SystemTrace.kt`)

- **Android 10+, not 9.** `perfetto --txt` and a config on stdin both arrive in Android 10, and on
  9 a config has to be a binary proto. Supporting 9 would mean encoding `TraceConfig` on the
  host, for one release that the local matrix does not have. The roadmap's "28+" became 29+.
- **The built-in config:** a ring buffer of `buffer_size_kb` (default 32 MiB) plus 4 MiB for
  process stats; ftrace `sched_switch`, `sched_waking`, `sched_wakeup_new`, process
  exit/free/new/rename, `cpu_frequency`, `cpu_idle`, `suspend_resume`; `atrace_categories`
  (default am, wm, gfx, view, input, dalvik, binder_driver, res) and `atrace_apps`;
  `linux.process_stats` with a scan at start; `android.surfaceflinger.frametimeline` on 12+;
  `duration_ms` = `max_seconds` (default 60, at most 3600).
- **A caller's config** (`config_text`, at most 64 KiB) is passed to perfetto unchanged. It must
  contain exactly one top-level `duration_ms` of 1..3600000, checked by a scan that tracks braces
  and skips comments and strings. The trace then ends on the device even if the server dies.
- **Running perfetto.** One long-lived `adb shell` outside the command lane: it prints `$$` to
  stderr, then `exec perfetto --txt -c - -o -` with the config written to the `adb shell`'s
  stdin, which then closes. The trace arrives on the shell's stdout (no PTY, so adb passes the
  bytes unchanged) and perfetto's log on its stderr; a thread copies stdout into an owner-only
  host temp file as it arrives. A here-document does
  not work: the shell keeps it in a temporary file that SELinux does not let perfetto read, and
  perfetto reports "The TraceConfig is empty" (found on emulator-5554, API 34). Start waits for perfetto's "Connected
  to the Perfetto traced service" line (10 s at most), or fails with perfetto's output if it
  exits first.
- **Stop:** `kill -TERM` (perfetto flushes and writes the trace to stdout), at most 120 s for
  perfetto to exit and its stdout to drain; an empty trace is an error carrying perfetto's
  output. The host file moves to the daemon's target. The daemon streams it in chunks with its
  SHA-256; the SDKs write a temporary file next to the target, check the digest, and move it into
  place.
- **Nothing written on the device.** The first design had perfetto write
  `/data/misc/perfetto-traces/tap-<random>.perfetto-trace`, journaled as absent, pulled and
  removed. On Android 10 (emulator-5556, API 29) SELinux lets the shell create files there but
  not unlink or overwrite them (`avc: denied { unlink }` for `perfetto_traces_data_file`), so the
  file outlived the trace and the next attach quarantined the device when it could not restore
  the journal. Streaming over stdout works on API 29 and 34 and leaves nothing to clean up.
- **Journal.** On Android 10, where `traced` may be off,
  `persist.traced.enable` is set to 1 through the journal (`StateKey.Property`, only for that
  name) and restored at detach; start then waits up to 5 s for `traced` and `traced_probes`.
- **One trace per attachment.** Detach and close kill perfetto and delete the host copy; an
  unfinished trace is dropped. `ended_before_stop` says perfetto had already ended it at
  `duration_ms`.
- **Clock.** `started/finished_monotonic_ns` are host times; `device_clock` maps device
  `CLOCK_MONOTONIC` (perfetto's `BOOTTIME` differs from it by time spent suspended) to the host
  with the same readings as tier 1 (`DeviceClockReadings`).

Errors: `INVALID_ARGUMENT` for built-in values outside their ranges or a config without a single
top-level `duration_ms`; `FAILED_PRECONDITION` (`SystemTraceException`) for a second trace, a stop
without one, Android 9 or older, perfetto failing at start, or an empty trace at stop.

### Clients

- Kotlin: `Device.startSystemTrace(appPackages, categories, bufferSizeKb, maxDuration)` or
  `startSystemTrace(configText)`, `Device.stopSystemTrace(target): SystemTrace`, and
  `Device.systemTrace(target, …) { block }`, which stops and saves even when the block throws.
- Python: `Device.start_system_trace(...)`, `stop_system_trace(to)`, and the
  `system_trace(to, ...)` context manager yielding a `SystemTraceRun`.
- tap-agent: `trace start|stop` (MCP `trace`). Stop saves the trace privately under
  `.tap/agent/trace-<serial>-<id>/` before an optional `-o` copy; start and stop are never
  replayed.

### Tests

- `SystemTraceTest` (host core, against a fake adb and perfetto process): the built-in config per
  API level, the `duration_ms` checks, start → stop → the trace streamed from stdout with nothing
  journaled, Android 10 turning `traced` on through the journal, a trace that ended before stop,
  perfetto failing at start, an empty trace at stop, Android 9 refused, close killing perfetto.
- Kotlin `WireContractTest`, Python `test_performance.py` and tap-agent `test_api_workflows.py`
  against fakes: the request for each config, the saved file and its checksum check (a bad digest
  keeps the old file), the block helpers stopping on failure, the agent's private copy and
  never-replayed stop.
- Device tests: `PerformanceTest.recordsASystemTraceOfAnAnimation` (Kotlin), and in
  `clients/python/tests/test_performance.py` a built-in trace of the fixture's animation (the
  trace holds the package name and `Choreographer#doFrame`, a second start is refused, nothing is
  left on the device) and a caller config ending by its `duration_ms` (`ended_before_stop`, a
  `duration_ms` in a comment ignored); tap-agent `trace` in
  `clients/agent/tests/device/test_coverage.py`.
- Device evidence, 2026-12-19, emulator-5554 (API 34) and emulator-5556 (API 29, a google_apis
  x86_64 emulator): all of the above pass. The first run found that a here-document config
  reaches perfetto empty (see "Running perfetto"); the first API 29 run found the undeletable
  trace file (see "Nothing written on the device"). On API 29 with `persist.traced.enable=0`
  set by hand, both trace tests pass, `traced` is started for the trace, and the property reads
  0 again after detach.

## Tier 2: launch reports and the display refresh rate (implemented)

- **`AppService.LaunchReports`** (`LaunchReports.kt`) reads `logcat -d -b system,main -v monotonic
  -s ActivityTaskManager:I ActivityManager:I` and parses the `Displayed` and `Fully drawn` lines of
  one package (`LaunchReportParser`). Formats seen: API 34 `Displayed pkg/.Act for user 0: +808ms`,
  API 29 `Displayed pkg/.Act: +2s281ms`, older releases `ActivityManager` and a `(total +…)`
  suffix (ignored). `-v monotonic` prints `CLOCK_MONOTONIC` seconds, the clock of the driver's
  `DEVICE_INFO.monotonic_ns`, so one clock reading maps each line onto the server clock and
  `since_monotonic_ns` (a `LaunchTiming.started_monotonic_ns`) selects one launch.
- It reads logcat directly, not the attachment's device log, so it works without that capture
  and for lines logged before the attachment. Lines leave the ring buffer as it rotates; a
  caller who needs them later reads them right after the launch.
- `Fully drawn` stays out of `LaunchTiming`: it arrives after `am start -W` returns, and only if
  the app calls `reportFullyDrawn()`. `await_fully_drawn_ms` polls (250 ms) until it appears or
  the time runs out; not appearing is an empty result, not an error. Kotlin
  `App.awaitFullyDrawn(launch)` / Python `app.await_fully_drawn(launch)` wrap that.
- **Display refresh.** With `frames` on, start and stop each read the first line of `dumpsys
  SurfaceFlinger --latency` (the refresh period in ns) into `PerformanceCapture.display_refresh`,
  so a caller can tell a 60 Hz from a 120 Hz frame budget. A failed read is left out. A display
  that changes rate in between shows two values; Tap does not sample it more often.
- Tests: `LaunchReportsTest` (API 29/34/older formats, `since`, awaiting `Fully drawn`, no clock),
  `PerformanceSamplerTest` (refresh read at start and stop, a failed read skipped, none without
  frames); device tests `test_fully_drawn_is_reported_after_the_first_frame` (Python) and
  `PerformanceTest.reportsFullyDrawnAfterTheFirstFrame` (Kotlin) against the fixture's
  `FullyDrawnActivity`, which calls `reportFullyDrawn()` 400 ms after `onCreate`; `Displayed`
  equals `am start -W`'s `TotalTime` on both API levels, and on API 29 `Fully drawn` came 233 ms
  after `Displayed` (the 400 ms counts from `onCreate`), so the tests assert only "≥ 400 ms and
  longer than `Displayed`".

## Tier 3: Java heap dumps (implemented)

- **`DeviceService.DumpHeap`** (`HeapDump.kt`) runs `am dumpheap [-g] <pid>
  /data/local/tmp/tap-<random>.hprof` for the package's lowest pid. On API 29+ `am dumpheap`
  returns once the file is written (older releases return at once, so the API is 29+). The file
  is journaled as absent first, so a crashed server's dump is removed at the next attach, then
  pulled, removed and streamed with its SHA-256 like a trace. The shell owns the file, so unlike
  `/data/misc/perfetto-traces` on Android 10 it can be removed.
- Android allows it for a debuggable app, or any app on a build with `ro.debuggable=1`
  (emulator images). A user build refuses others with `SecurityException: Process not
  debuggable: <pkg>`, printed after an "Exception occurred while executing 'dumpheap':" line;
  `HeapDumps.failure` reports the exception line. Capability discovery reports
  `CAPABILITY_HEAP_DUMP` CONDITIONAL on `CAPABILITY_REQUIREMENT_DEBUGGABLE_APP`.
- The format is Android's hprof (`JAVA PROFILE 1.0.3`); Android Studio opens it, `hprof-conv`
  converts it for other tools. Leak detection and per-class counts are tier 4 (`FindLeaks`,
  `AnalyzeTrace` with `heap_classes`).
- Clients: Kotlin `Device.dumpHeap(pkg, target)` / `App.dumpHeap(target)`, Python
  `device.dump_heap(pkg, to)` / `app.dump_heap(to)`, tap-agent `heap <pkg>` (MCP `heap`), which
  keeps a private copy under `.tap/agent/heap-<serial>-<id>/` before an optional `-o` copy.
- Tests: `HeapDumpTest` (journal, pull and removal, refusal message, no process, Android 9
  refused); device tests `test_dumps_the_heap_of_a_debuggable_app` and
  `test_a_heap_dump_of_a_non_debuggable_app_is_refused` (Python; the latter skips on
  `ro.debuggable=1` builds), `PerformanceTest.dumpsTheHeapOfADebuggableApp` (Kotlin), tap-agent
  `test_heap_and_launch_times_of_the_fixture`. Evidence, 2026-12-19: pass on emulator-5554
  (API 34, the refusal checked against SystemUI) and emulator-5556 (API 29, refusal skipped).

## Tier 3: native and Java heap profiles in a system trace (implemented)

- Two data sources of the built-in trace config, not a new RPC: they are Perfetto data sources,
  the trace file already carries them, and ui.perfetto.dev shows them next to the rest of the
  trace on one timeline. `native_heap_packages` adds `android.heapprofd` (`sampling_interval_bytes`
  = `native_heap_sampling_bytes`, default 4096 as heapprofd's own; 8 MiB shared memory and
  `block_client`, so the app waits rather than drops samples). `java_heap_packages` adds
  `android.java_hprof`. Both write to a third buffer (128 MiB, DISCARD) so the ring buffer's
  scheduling data cannot overwrite a profile.
- When: heapprofd writes one profile as the trace ends (allocations made while it ran, both
  unreleased and total). The Java heap graph is taken as the trace starts: on emulator-5554 the
  graph's `graph_sample_ts` equals the trace's start. Perfetto's docs do not say either way.
- Requirements: heapprofd Android 10+, `java_hprof` Android 11+ (`UnsupportedApiException`
  before anything runs). On user builds Android profiles only profileable or debuggable apps;
  for any other heapprofd records an empty profile, not an error (Perfetto docs), which is why
  capability discovery says CONDITIONAL with `PROFILEABLE_APP`.
- Android 10: `heapprofd` does not run by default. Measured on emulator-5556 (API 29): with
  `persist.heapprofd.enable` unset the trace has no profile; with it at 1 init starts heapprofd
  and the profile is there. Tap sets it through the journal like `persist.traced.enable`, when
  the trace samples native heaps (`native_heap_packages`, or a caller config naming
  `android.heapprofd`), and restores it at detach. Android 11+ starts heapprofd on demand.
- Android 10's profile does not name its heap (`heap_name` is `unknown` in Trace Processor) and
  had no library path strings in a short trace, so the Python device test checks the profile with
  Trace Processor (`heap_profile_allocation` rows; `heap_graph_class` rows of the fixture's
  classes on 11+), skipping without the `perfetto` package. The Kotlin device test checks the
  `libc.malloc` heap name and a fixture class name in the bytes on Android 11+.
- Clients: `nativeHeapPackages` / `nativeHeapSamplingBytes` / `javaHeapPackages` on Kotlin
  `startSystemTrace` / `systemTrace`, the snake_case options in Python, tap-agent `trace start
  --native-heap PKG --java-heap PKG --heap-sampling-bytes N`.
- Evidence, 2026-12-19: `SystemTraceTest` (config, buffer, API 30 check, heapprofd property on
  Android 10 only), SDK and tap-agent fake tests; device tests pass on emulator-5554 (API 34,
  user build) and emulator-5556 (API 29; Java graph skipped there).

## Tier 3: app CPU profiles (implemented)

- One RPC pair for two profilers, `StartAppProfile` (`oneof profiler { CpuSamplingConfig
  cpu_sampling; MethodTraceConfig method_trace }`) / `StopAppProfile` (chunks, then
  `AppProfileResult` with `format` `simpleperf-perf-data` or `art-method-trace`). They answer
  the same question, "where does the app spend its time", have the same lifetime and the same
  app requirement, and one profile per attachment keeps the two from fighting over the app.
  The file goes to `/data/local/tmp/tap-<32 hex>.perf.data` / `.trace`, journaled as absent
  before the profiler starts and removed at Stop, close or the next attach.
- simpleperf (`AppProfile.kt`, `AdbProfiling.startSimpleperf`): `simpleperf record --app <pkg> -e
  <event> -f <hz> [--call-graph dwarf|fp] --duration <max> --size-limit 512M
  --start_profiling_fd 1 -o <file>` in a long-lived `adb shell` with the `@@TAP-PID` marker, as
  for perfetto. Readiness is simpleperf's own `STARTED` on fd 1. On API 34 it comes without a
  newline and stdout stays open until the shell exits, so the server reads bytes, not lines.
  Stop is SIGINT to the outer simpleperf, which finishes the file and exits 0 (measured on both
  emulators). `--duration` ends it on the device even if the server is lost.
- Measured on emulator-5554 (API 34 user build) and emulator-5556 (API 29): the default
  `cpu-cycles` event recorded 0 samples on the emulator, and `cpu-clock` works, so `cpu-clock`
  is the default. `--app` works on a user build for a debuggable app and for SystemUI
  (profileable). Other apps fail with `simpleperf E environment.cpp:825] Package X doesn't exist
  or isn't debuggable/profileable.` and exit 1. That line becomes `FAILED_PRECONDITION`.
- `am profile start [--sampling <us> | --streaming] <pid> <file>` / `am profile stop <pid>`:
  the shell opens the file, ART writes it after `stop` returns, so Stop polls the size until it
  holds for 500 ms. Refusals on a user build: `SecurityException: Process not debuggable, and
  not profileable by shell` (exit 255), `IllegalArgumentException: Unknown process`. A sampled
  trace lives in the app's memory, so a process that ended before Stop leaves nothing; Tap
  reports that instead of an empty file. `every_call` is instrumentation (`--streaming`, no
  sampling): exact counts, much slower app.
- Opening the files: Perfetto Trace Processor (v60) reads the method trace as slices (148 in a
  2 s trace of the fixture), so `AnalyzeTrace` takes it. For `perf.data` Tap only points at
  simpleperf's own tools and Android Studio; it does not convert it.
- Capabilities: `CPU_PROFILE` (114) and `METHOD_TRACE` (115), API 29+, CONDITIONAL on
  `PROFILEABLE_APP`; `STOP_APP_PROFILE` (116) CONDITIONAL on `APP_PROFILE_ACTIVE` (14).
- Clients: Kotlin `startCpuProfile` / `startMethodTrace` / `stopAppProfile`, block forms
  `cpuProfile` / `methodTrace` on `Device` and `App`; the Python snake_case equivalents with
  `with` blocks yielding an `AppProfileRun`; tap-agent `profile start PKG [--method-trace]` /
  `profile stop` (MCP `profile`).
- Evidence, 2026-12-21: `AppProfileTest` (both profilers, refusals, settle, close), SDK and
  tap-agent fake tests; Python device tests on emulator-5554 and emulator-5556 (CPU sampling
  and method trace of the fixture's animation; the refusal of `com.android.phone` on the user
  build); Kotlin `PerformanceTest` on emulator-5554.

## Tier 4: analysis in the server (implemented)

`AnalysisService` (`contracts/proto/analysis.proto`) reads files the caller already has. Each RPC
is an upload like `AppService.Install`: a header, then chunks, spooled to an owner-only file
under `<state>/uploads`, size-checked and deleted afterwards. No device and no driver; the header
names a client connection only to prove the caller is a client of this server.

- `AnalyzeTrace` loads the file into Perfetto's Trace Processor and runs what the header asks
  for, in one load: `startups` (stdlib `android_startups` joined with
  `android_startup_time_to_display`), `frame_packages` (`actual_frame_timeline_slice` with its
  `expected_frame_timeline_slice` deadline; `jank_type` split on commas, "None" = on time),
  `heap_classes` (`heap_graph_object` grouped by `heap_graph_class`: app heap and reachable
  objects by default, optionally one process), and `sql` (any PerfettoSQL; the last statement's
  rows, cells typed long / double / string / bytes / NULL). Trace Processor imports Perfetto
  traces, ART method traces and `am dumpheap` hprof files directly (a 44 MB fixture dump loads
  in 0.8 s, 441k objects), but not simpleperf's `perf.data` (`AnalyzeCpuProfile` below). The response carries `trace_processor_version`.
- `FindLeaks` runs Shark 2.14 (`HeapAnalyzer` with `AndroidReferenceMatchers.appDefaults`,
  `AndroidObjectInspectors.appDefaults`, `appLeakingObjectFilters`, `AndroidMetadataExtractor`)
  and returns application and library leaks (signature, short description, the library leak's
  description, retained bytes and objects unless `skip_retained_size`, every reference path as
  Shark prints it), the count of unreachable objects and Shark's metadata (`Build.VERSION.SDK_INT`,
  ...). A JVM heap dump fails in `AndroidMetadataExtractor` and is `INVALID_ARGUMENT`.
- Mapping: both headers take `mapping_size_bytes`, and the mapping's bytes come as
  `mapping_chunk` parts of the same upload (up to 1 GiB, its own spooled file, same checks).
  Shark reads it (`ProguardMappingReader`, which takes R8's comment and line-range syntax) and
  indexes the dump under the original names, so its inspectors also find library classes R8
  renamed. `heap_classes` names are mapped with the same reader (`ObfuscationMappings`; arrays and
  `java.lang.Class<...>` included). Trace Processor's SQL is not mapped, so a mapping without
  `heap_classes` is refused instead of ignored. A text file that names no class is refused:
  Shark's reader would accept it and change nothing.
- Trace Processor: `tap start --trace-processor PATH` (`TAP_TRACE_PROCESSOR`, default
  `trace_processor_shell` on the server's `PATH`; Perfetto's `trace_processor` download script
  works too, its first `--version` downloads the binary). Each call runs
  `PATH -D --http-port <free loopback port> --no-ftrace-raw <file>`, waits for `GET /status`, posts
  `QueryArgs` to `/query` and stops the shell and its children afterwards, the way Perfetto's own
  Python API drives it. `QueryArgs` / `QueryResult` are read with protobuf-javalite's wire codec
  (`TraceProcessorWire`, field numbers checked against Perfetto v60's descriptor) rather than
  vendoring Perfetto's protos. A shell that exits before serving means the file did not load
  (`INVALID_ARGUMENT` with its output); a binary that cannot run is `FAILED_PRECONDITION` naming
  the start option.
- Limits: uploads 1 B to 4 GiB; at most two analyses of each kind at once (each holds a trace or
  heap graph in memory); a timeout (default 10 minutes) covering load and queries or the leak
  search (`DEADLINE_EXCEEDED`; Shark stops through its progress listener, the shell is killed);
  responses over 48 MiB, and trace queries over 2,000,000 values or 64 MiB, are `RESOURCE_EXHAUSTED`
  (clients accept 64 MiB), asking for a narrower query. A query's result is counted while it is read, so a huge
  one is not in memory first (`TraceProcessorWireTest`). Cancelling the call stops the work.
- Clients: Kotlin `connection.analysis.trace(path, startups, framesOf, heapClasses, sql)` /
  `.leaks(path, computeRetainedSize)`, Python `connection.analysis.trace(...)` / `.leaks(...)`,
  tap-agent `analyze trace FILE --startups --frames PKG --heap-classes --sql SQL` /
  `analyze leaks FILE` / `analyze profile FILE` (MCP `analyze`), which uses the session's connection or a short-lived one.

Why the server and not the clients. The first cut put this in clients: a Python
`tap_e2e.analysis` extra over the `perfetto` package, and a Kotlin `tap-analysis` artifact with
its own Trace Processor driver and Shark. That gave each client a different feature set (Shark is
a JVM library, so Python had no leak detection), two copies of the SQL and the binary lookup, and
tap-agent a third. Capabilities belong to the system, so they live behind the server's RPCs and
every client is a thin wrapper, like every other Tap feature. The cost is the upload (a local
copy on loopback) and Shark's weight in the server (about 1.1 MB of jars plus okio).
Trace Processor stays outside: a ~30 MB per-platform binary with its own release cycle.

CPU profile reports. `AnalyzeCpuProfile` uploads a `perf.data` file the same way (with the same
optional mapping) and runs a host simpleperf over it: `simpleperf report-sample --protobuf
--show-callchain [--proguard-mapping-file F] -i perf.data -o report`. The report is read with
protobuf's wire codec (`CpuProfileAnalyzer`, `SimpleperfReport`; field numbers from AOSP's
`cmd_report_sample.proto`), equal stacks are summed while reading, and the response has functions
(self and total), threads and, when asked for, distinct stacks as indexes into the functions.
Only one event is summed at a time, since counts of different events do not add. simpleperf's own
frame rules stay as they are: ART interpreter frames hidden, broken stacks bridged.
Why a host binary and not the device's: the device's simpleperf varies by Android version (its
`report-sample` cannot apply a mapping on older ones), and analysis has no device. It is outside
the server like Trace Processor: a per-platform NDK binary (`tap start --simpleperf`,
`TAP_SIMPLEPERF`, `simpleperf` on `PATH`). simpleperf's Python report scripts were not used: they
need the NDK's library and a Python on the server's machine.
Evidence, 2026-12-22: `CpuProfileAnalyzerTest`, `AnalysisServiceTest`, the client and tap-agent
fake-server tests; Python `test_performance.py` and Kotlin `AnalysisTest` on an API 34 emulator
with simpleperf 1.build.13464643.

Evidence, 2026-12-21: `TraceAnalyzerTest` (mapping of every query, SQL quoting, the timeout, a
missing binary, and a real `trace_processor_shell` over a hand-written trace),
`TraceProcessorWireTest`, `HeapLeakFinderTest` (not an hprof, a JVM dump), `ObfuscationMappingsTest`, `AnalysisServiceTest`
(chunked upload and deletion, size mismatch, header checks before the upload, no Trace
Processor), `FailureStatusTest`; the SDK and tap-agent fake-server tests. Devices (emulator-5554 API 34,
emulator-5556 API 29): Kotlin `AnalysisTest` and Python `test_performance.py` with the JVM server,
and the Python suite again with the native server (76 MB; Shark needed no new reflection
config). Both find the fixture's `LeakingActivity` (Shark's leak trace through
`LeakingActivity.leaked`, Trace Processor's one app-heap instance) and one cold startup of the
fixture with its frames. Once, in nine API 34 runs, the startup was missing from a trace; it did
not happen again, and the test now prints the whole result if it does.

## On the watcher's timeline

`WatchService.WatchPerformance` streams the samples of the capture a test runs, and Tap Watcher
draws them under its scrubber (`docs/watcher/live.md`): the daemon's monotonic clock already
places video frames, actions, log entries and samples on one axis.

- **Watching starts nothing.** The watcher stays read-only: a capture costs the device a
  `dumpsys` twice a second, which only the test may decide on.
- **Samples, not summaries, cross the wire**, in the same `PerformanceCapture` message as
  `StopPerformanceCapture`, each once. A late reader gets the capture from its start.
- **Polled at 250 ms** from the sampler's buffer: frames are read every 0.5 s anyway, and the
  sampler keeps no subscribers. The reader never touches the device.
- **Late** is the page's own wording for a frame past `frame_deadline_ns`, or longer than the
  refresh period where Android prints no deadline. It colours a bar; nothing passes or fails.

Evidence, 2026-12-22: `PerformanceSamplerTest` and `DevicePerformanceTest` (every sample once, while
running and after), the watcher's `test_performance.py` / `test_recordings.py` against its fake
server, the page's `perf.test.ts`; the live view, a selected action and a saved recording seen in
Chromium with the Python device tests running on an API 34 emulator.

## Caller sketch

```python
with app.capture_performance(memory_interval=1, process_interval=0.2) as run:
    for _ in range(5):
        app.element(res("feed")).swipe(UP)
capture = run.capture
summary = capture.frame_summary()
slow = capture.frames_over(32)
growth = capture.memory[-1].total_pss_kb - capture.memory[0].total_pss_kb
busy = max(u.percent for u in capture.cpu_usage())
# The caller decides: assert, log, write a CSV, compare with yesterday.
```

## Roadmap

- **Tier 1 (done):** gfxinfo frames, meminfo, `/proc`, launch timing, process restarts, clock
  mapping. Adb only; any app, any build.
- **Tier 2 (done):** system traces, `Displayed` / `Fully drawn` launch reports, the display
  refresh rate. Still nothing in the app.
- **Tier 3: profiles that need a profileable or debuggable app.** Done: `am dumpheap`
  (debuggable only); heapprofd (10+) and `android.java_hprof` (11+) in a system trace;
  simpleperf (`profileable android:shell` on 10+) and `am profile`. Each returns a file. Capability discovery reports the app
  requirement as a CONDITIONAL requirement, because Tap cannot read profileability without parsing the
  APK. Android 12 does **not** make release builds shell-profileable by default.
- **Tier 4 (done): analysis in the server.** `AnalyzeTrace` (Trace Processor startups, frames,
  heap classes, SQL), `AnalyzeCpuProfile` (simpleperf functions, threads, stacks) and `FindLeaks`
  (Shark) over uploaded files, with R8 / ProGuard mappings. Tap Watcher draws a
  running capture on its timeline, and a Tap Studio replay can be measured, with numbers per step.

Never: thresholds or pass/fail in Tap, retention of captures, report generation, CI gates,
wrapping Macrobenchmark, or adding anything to the app under test.
