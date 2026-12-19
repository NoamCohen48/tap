# Performance capture

Status: decision record + roadmap. Tier 1 is implemented (`StartPerformanceCapture` /
`StopPerformanceCapture`, launch timing on `Launch` / `ColdLaunch` / `Foreground`); tiers 2–4
are proposals. Date: 2026-12-19.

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
| Trace Processor, Shark | SQL over traces (`perfetto` Python package; built-in v1 metrics are legacy, trace summarization replaces them); heap analysis (Shark 2.14, JVM 8) | — | **Not in the daemon**: bundling either would grow the native image and tie Tap to their release cycles. They are caller-side analysis over the files Tap returns (tier 4) |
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
  through the lane (`Adb.gfxinfoFramestats`).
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
(`TapDaemon.launchDetachedCleanup` / `closeAttachedDevice` call `DevicePerformance.close()`, which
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
first frame (`cold-launched … (pid 14853) (COLD, first frame 412 ms)`). Capture tools are
**deferred**: an agent-facing capture needs a decision on how a held session owns a running
capture across CLI invocations and what summary an agent reads. They are recorded as
excluded in `clients/agent/api-coverage.json`.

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
- **Tier 2: system traces, still nothing in the app.** `StartTrace` / `StopTrace` around a
  caller-supplied or built-in Perfetto config (sched, freq, `atrace_categories`,
  `atrace_apps: <pkg>`, FrameTimeline on 12+, `linux.process_stats`), returning the trace file
  like `StopRecording` (unary up to a cap, else streamed). It needs API 28+ and
  `persist.traced.enable` on 28/29 non-Pixel; Tap would set it and restore it at detach like a
  device condition. Configs go over stdin (`perfetto -c - --txt` from 29, binary on 28) because SELinux
  blocks `/data/local/tmp` configs before 31, and output goes to `/data/misc/perfetto-traces/`
  (`cat`, not `pull`, before 29). Also in tier 2: parse `Displayed` / `Fully drawn`
  (`ActivityTaskManager` on 12+, `for user N` on 14) out of the device log into the launch
  timing, and the display refresh rate next to frames.
  - `Fully drawn` is deliberately not part of tier 1's `LaunchTiming`. Android prints it only
    when the app calls `reportFullyDrawn()`, and it arrives in the log some time after `am start -W`
    returns. A launch call would have to wait for a line that may never come, so it belongs with the
    log parsing above. Until then, the line is in the device log (`DeviceLogService`) for a
    caller to read.
- **Tier 3: profiles that need a profileable or debuggable app.** simpleperf (`profileable
  android:shell` on 10+), heapprofd (10+), `android.java_hprof` (11+), `am profile`, and `am
  dumpheap` (debuggable only). Each returns a file. Capability discovery reports the app
  requirement as a CONDITIONAL requirement, because Tap cannot read profileability without parsing the
  APK. Android 12 does **not** make release builds shell-profileable by default.
- **Tier 4: caller-side analysis, outside the daemon.** Optional client extras: Trace Processor
  queries over a tier 2 trace (`perfetto` Python package; stdlib `android_startups`,
  `android_frames`), Shark over a heap dump, tap-agent capture tools and summaries, and
  overlays of frames and samples on the watcher / Studio timelines (same clock). Each stays an
  opt-in dependency of a client, never of `tap serve`.

Never: thresholds or pass/fail in Tap, retention of captures, report generation, CI gates,
wrapping Macrobenchmark, or adding anything to the app under test.
