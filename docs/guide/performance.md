# Performance

!!! info "Examples are in Python"
    Kotlin has the same methods in camelCase (`capture_performance` → `capturePerformance`),
    with intervals as `Duration`s. [Kotlin + JUnit 5](../sdk/kotlin.md#performance) shows this
    page's examples in Kotlin.

Tap can tell you how an app performed while a test ran. It reports how long each frame took to
draw, how the app's memory and CPU use changed, and how long a launch took. It needs nothing in
the app: no library, no debuggable build, no rebuild. Tap only measures. Deciding what counts as
slow, failing a test or keeping a history is up to your test.

## Capture while a block runs

```python
from tap_e2e import UP, text

with app.capture_performance(memory_interval=2, process_interval=0.2) as run:
    app.element(text("Feed")).swipe(UP)
    app.element(text("Feed")).swipe(UP)

capture = run.capture
summary = capture.frame_summary()  # None if the app drew no frame
print(summary.count, summary.p90_ms, summary.max_ms)
assert summary.p90_ms < 16  # your budget, not Tap's
```

`device.start_performance_capture(package_name, ...)` and `device.stop_performance_capture()`
do the same thing without a `with` block. One capture can run per attached device at a time.
Detaching ends the capture and discards it.

| Option | Samples | Default |
|---|---|---|
| `frames` | every frame the app draws, from `dumpsys gfxinfo <package> framestats`, read every `frame_interval` seconds (0.1 to 2) | on, every 0.5 s |
| `memory_interval` | `dumpsys meminfo`: PSS (and RSS on Android 11+) of the Java heap, native heap, code, graphics..., plus view and activity counts | off |
| `process_interval` | `/proc/<pid>`: CPU time, thread count and resident memory | off |
| `max_seconds` | sampling stops by itself after this long (1 to 3600); stop still returns what was read | 600 |

- **Frames** cover what the app draws with Android's own renderer: Views and Jetpack Compose.
  Content drawn into a `SurfaceView`, `TextureView`, or a GL or Vulkan surface (games, video,
  Flutter) is not included. `device.capabilities()` lists this as `PERFORMANCE_FRAMES` with the
  requirement `ANDROID_RENDERED_UI`.
- Android keeps only the last 120 frames of each window. That is two seconds at 60 Hz and one
  second at 120 Hz. Tap reads them every `frame_interval` and drops duplicates. If two reads
  share no frame, Tap adds a `FRAMES_MAYBE_MISSED` event.
- **Memory** dumps force a garbage collection in the app and walk its memory. One dump took
  about 70 ms on an API 34 emulator. Keep `memory_interval` at a second or more. `/proc` reads
  are cheap.
- The app's main process is sampled under whichever pid it has. If the process dies or
  restarts, Tap adds `PROCESS_GONE` and `PROCESS_STARTED` events and follows the new pid.
- A read that failed, or a source that stopped, is reported in `capture.events` as
  `READ_FAILED` or `LIMIT_REACHED`. It is not hidden.

## What comes back

`capture.frames` holds one `FrameTiming` per completed frame. Each has Android's timestamps in
nanoseconds of the device clock: `intended_vsync_ns`, `draw_start_ns`, `frame_completed_ns` and
so on. Columns an Android version does not print are `None`. `duration_ms` is
`frame_completed_ns - intended_vsync_ns`. A frame with a nonzero `flags` value is one that
Android leaves out of its own statistics, such as the first frame of a window.
`frame_summary()` and `frames_over(ms)` leave those frames out unless `include_flagged=True`.

All samples also carry `host_monotonic_ns`: the time on the Tap server's clock. Step records
and recording timelines use the same clock. So you can cut out one step:

```python
step_capture = capture.between(step.started_monotonic_ns, step.finished_monotonic_ns)
```

For frames, Tap maps the device clock to the server clock by reading both at the start and at
the stop. `capture.device_clock` reports the offset and how uncertain it is.

| Field | Is |
|---|---|
| `frames`, `windows` | per-frame timings and the windows that drew them |
| `frame_counters` | Android's own gfxinfo counters (total and janky frames, percentiles) at the first and last read of each process |
| `display_refresh` | the display's refresh period at start and stop (`refresh_rate_hz`: 60, 90, 120...), so you know the frame budget; empty without frames |
| `memory` | `MemorySample`s in KB; every row read is also in `fields` |
| `process` | `ProcessSample`s; `cpu_usage()` turns consecutive samples into percent of one core |
| `events` | process changes, possibly missed frames, failed reads and limits |
| `device_clock` | how device frame times map onto the server clock; `None` if it could not be read (frames then have no host time) |

From an AI agent, `tap-agent perf start PACKAGE` and `perf stop` (MCP `perf`) run the same
capture, save it as JSON and print a summary of frames, memory and CPU.

[Tap Watcher](../watcher/live.md#performance-lanes) draws a running capture under its video:
frame time, memory and CPU on the same time axis, live and in saved recordings.
[Tap Studio](../studio/steps.md#measure-the-app-during-a-replay) measures an app while it replays a
recording, and shows the numbers per step.

## Launch timing

`app.launch()`, `app.foreground()` and `app.cold_launch()` return the numbers Android printed
for the launch (`am start -W`):

```python
process = app.cold_launch()
timing = process.launch_timing
print(timing.launch_state, timing.total_time_ms)  # e.g. "COLD", 812
```

`total_time_ms` is the time until the activity first drew. It is the same value as logcat's
`Displayed` line. Android prints no total time when nothing new was drawn, prints
`launch_state` only on Android 10 and later, and prints `this_time_ms` only before Android 10.
The timing also has `started_monotonic_ns` and `finished_monotonic_ns` on the server clock.

### Fully drawn

An app that loads its content after the first frame can call `Activity.reportFullyDrawn()` when
the screen is really ready. Android then logs a `Fully drawn` time, some time after the launch
call has returned. `app.await_fully_drawn(timing)` waits for it:

```python
process = app.cold_launch()
drawn = app.await_fully_drawn(process.launch_timing, timeout=10)
if drawn is not None:
    print(drawn.activity, drawn.duration_ms)  # e.g. ".FeedActivity", 1450
```

It returns `None` when the app did not call `reportFullyDrawn()` in time.
`app.launch_reports(since_monotonic_ns=...)` returns every `Displayed` and `Fully drawn` line
Android logged for the app, oldest first, including launches Tap did not start (a notification,
another app). Each `LaunchReport` has `kind`, `activity`, `duration_ms` and the time it was
logged on the server clock. Android's log is a ring buffer, so read old launches soon.
From an AI agent, `tap-agent app launch-times PACKAGE` prints them.

## System traces

A system trace records what the whole device did: which thread ran on which CPU and when, CPU
frequencies, Android's own trace sections (activity starts, layout, drawing, input, binder
calls), the trace sections your app writes with `android.os.Trace`, and on Android 12 and later
how long each frame took and why it was late. Tap runs the device's own `perfetto` and saves the
trace to a file you open in [ui.perfetto.dev](https://ui.perfetto.dev) or query with
[Trace Processor](https://perfetto.dev/docs/analysis/trace-processor). It needs Android 10 or
later and nothing in the app.

```python
with device.system_trace("build/traces/feed.perfetto-trace", app_packages=["com.example.app"]) as run:
    app.element(text("Feed")).swipe(UP)

print(run.trace.path, run.trace.size_bytes)
```

`device.start_system_trace(...)` and `device.stop_system_trace(to)` do the same without a `with`
block. One trace can run per attached device at a time. Detaching drops an unfinished trace.
From an AI agent, `tap-agent trace start` and `trace stop` (MCP `trace`) do the same.

| Option | Is | Default |
|---|---|---|
| `app_packages` | apps whose `android.os.Trace` sections are recorded | none |
| `categories` | Android trace categories, replacing the defaults | am, wm, gfx, view, input, dalvik, binder_driver, res |
| `buffer_size_kb` | size of the ring buffer (1024 to 524288); a longer trace keeps its end | 32768 |
| `max_seconds` | perfetto ends the trace by itself after this long (1 to 3600); stop still collects it and sets `ended_before_stop` | 60 |
| `config_text` | a Perfetto [trace config](https://perfetto.dev/docs/concepts/config) in text format, replacing all of the above; it must set `duration_ms` (at most one hour) | Tap's config |

- The trace ends on the device after `max_seconds` (or the config's `duration_ms`) even if the
  test or the Tap server stops, so a lost test never leaves perfetto running.
- On Android 10, Perfetto's tracing service can be off. Tap turns it on
  (`persist.traced.enable`) and restores the setting when the device is detached.
- Stop checks the file's SHA-256 before it replaces anything at `to`.
- The trace's timestamps use the device's boot clock. `run.trace.device_clock` maps the
  device's monotonic clock onto the server clock, like a capture's, and
  `started_monotonic_ns` / `finished_monotonic_ns` are on the server clock, so you can line a
  trace up with step records.

### Heap profiles in a trace

A trace can also profile an app's memory, shown on the same timeline in ui.perfetto.dev:

```python
with device.system_trace(
    "build/traces/feed-memory.perfetto-trace",
    native_heap_packages=["com.example.app"],
    java_heap_packages=["com.example.app"],
) as run:
    app.element(text("Feed")).swipe(UP)
```

| Option | Records | Needs |
|---|---|---|
| `native_heap_packages` | the app's native allocations (`malloc`) while the trace runs, sampled about every `native_heap_sampling_bytes` (default 4096), with call stacks: what was allocated and not freed, and the totals. Written as the trace ends. Processes the app starts during the trace are profiled too. | Android 10 |
| `java_heap_packages` | the app's Java heap graph: every object, its class, size and references, taken as the trace starts | Android 11 |

- Both need a debuggable app or one marked profileable (`<profileable android:shell="true"/>` in
  its manifest) on a normal phone. For any other app the native profile is empty, without an
  error. `device.capabilities()` lists them as `NATIVE_HEAP_PROFILE` and `JAVA_HEAP_GRAPH` with
  the requirement `PROFILEABLE_APP`.
- The app runs slower while it is profiled; a larger `native_heap_sampling_bytes` costs less.
- On Android 10 Tap turns on the heap profiler (`persist.heapprofd.enable`) and restores the
  setting when the device is detached.
- From an AI agent: `tap-agent trace start --native-heap PACKAGE --java-heap PACKAGE`.

## Heap dumps

A heap dump is a snapshot of every Java object the app holds. Open it in Android Studio's
profiler, or convert it with `hprof-conv` for other tools, to find what keeps memory alive.

```python
dump = app.dump_heap("build/heap/after-feed.hprof", collect_garbage=True)
print(dump.path, dump.size_bytes)
```

- It needs Android 10 or later and a debuggable app (a debug build), or a device build that
  allows it for every app, such as an emulator image. Otherwise Android refuses and Tap raises
  the reason (`Process not debuggable`). `device.capabilities()` lists this as `HEAP_DUMP` with
  the requirement `DEBUGGABLE_APP`.
- The app is paused while the heap is written, a second or more for a large app.
  `collect_garbage=True` runs a garbage collection first, so only reachable objects remain.
- The dump checks the file's SHA-256 before it replaces anything at `to`, and nothing is left
  on the device. From an AI agent, `tap-agent heap PACKAGE` (MCP `heap`) saves one.

## CPU profiles

A CPU profile shows which functions the app spends its time in. Tap can record one with either
of two profilers:

```python
with app.cpu_profile("build/profiles/feed.perf.data") as run:
    app.element(text("Feed")).swipe(UP)
print(run.profile.path, run.profile.profiler_output)  # ... Samples recorded: 8121 ...

with app.method_trace("build/profiles/feed.trace") as run:
    app.element(text("Feed")).swipe(UP)
```

| | `cpu_profile` (simpleperf) | `method_trace` (ART) |
|---|---|---|
| Records | native and Java call stacks of all the app's threads, sampled `frequency_hz` times a second (default 1000) | Java and Kotlin methods of the main process, sampled every `sampling_interval_us` (default 1000), or with `every_call=True` every call (exact counts, much slower app) |
| Options | `event` (default `cpu-clock`; `cpu-cycles` needs hardware counters, which emulators lack), `call_graph` (`dwarf`, `frame_pointer`, `none`), `max_seconds` (default 60; simpleperf stops by itself then) | the process must be running; if it ends before the block does, there is no trace |
| File | `perf.data`: Tap's own [report](#analysing-traces-profiles-and-heap-dumps), `simpleperf report`, simpleperf's `gecko_profile_generator.py` for the Firefox Profiler, Android Studio | `.trace`: Android Studio, ui.perfetto.dev |

- Both need Android 10 or later and a debuggable app or one marked profileable
  (`<profileable android:shell="true"/>`); Android refuses any other app and Tap raises its
  reason. `device.capabilities()` lists them as `CPU_PROFILE` and `METHOD_TRACE`.
- One profile per device at a time. `device.start_cpu_profile(...)` /
  `start_method_trace(...)` and `stop_app_profile(to)` do the same without a `with` block.
- The file's SHA-256 is checked before it replaces anything at `to`, and nothing is left on the
  device. From an AI agent: `tap-agent profile start PACKAGE [--method-trace]`, then
  `tap-agent profile stop`.

## Analysing traces, profiles and heap dumps

The Tap server can read the files Tap saved, so a test can check them without opening a UI.
`connection.analysis` uploads a file to the server and returns what it found. It needs no
device: any trace, profile or heap dump you have works, including ones from an earlier run.

```python
from tap_e2e import HeapClassesQuery

analysis = device.owner_connection.analysis

# A system trace: launches, frames and your own queries.
result = analysis.trace(run.trace.path, startups=True, frames_of=["com.example.app"])
launch = next(s for s in result.startups if s.package_name == "com.example.app")
print(launch.startup_type, launch.duration_ns / 1e6)  # "cold", 412.5
janky = [f for f in result.frames["com.example.app"] if f.janky]

rows = analysis.trace(run.trace.path, sql=["SELECT name, dur FROM slice ORDER BY dur DESC LIMIT 5"]).sql[0]
for row in rows.as_dicts():
    print(row["name"], row["dur"])

# A heap dump: leaked objects, and what fills the heap.
leaks = analysis.leaks(dump.path)
for leak in leaks.application_leaks:
    print(leak.short_description, leak.retained_heap_bytes)
    print(leak.traces[0])  # the reference path that keeps it alive
classes = analysis.trace(dump.path, heap_classes=HeapClassesQuery()).heap_classes
print(classes[0].class_name, classes[0].instances, classes[0].shallow_bytes)

# A simpleperf profile: the functions the main thread spent its time in.
report = analysis.cpu_profile(run.profile.path, main_thread_only=True)
for f in report.functions[:10]:
    print(f"{f.self_event_count / report.event_count:.1%}", f.name)
```

| Call | Reads | Returns |
|---|---|---|
| `trace(path, startups=True)` | a system trace | each app start Android recorded: package, `cold` / `warm` / `hot`, start time and duration, time to initial and full display when known |
| `trace(path, frames_of=[package])` | a system trace from Android 12 or later | each frame of the package: duration, the deadline, the layer, the jank types Android gave (`janky` when there are any) |
| `trace(path, heap_classes=HeapClassesQuery(...))` | a heap dump, or a trace with a Java heap graph | instances and bytes per class, largest first; the app heap's reachable objects unless the query says otherwise (`heap`, `include_unreachable`, `package_name`) |
| `trace(path, sql=[...])` | any file Trace Processor opens (system traces, ART method traces, heap dumps) | the rows of each [PerfettoSQL](https://perfetto.dev/docs/analysis/perfetto-sql-syntax) query |
| `leaks(path)` | an Android heap dump (`dump_heap`) | the leaks [Shark](https://square.github.io/leakcanary/shark/), LeakCanary's analyser, finds: what leaked, its reference path, the bytes it retains, and whether a library is to blame |
| `cpu_profile(path)` | a simpleperf profile (`app.cpu_profile`, any `perf.data`) | samples and event counts per function (its own, and with what it called) and per thread; with `stacks=True` every distinct call stack, what a flame graph is drawn from. `main_thread_only` and `event` narrow it |

- One `trace` call can ask for several of these at once; the file is loaded once.
- `trace` runs Perfetto's [Trace Processor](https://perfetto.dev/docs/analysis/trace-processor)
  in the server. Start the server with `tap start --trace-processor PATH` (or
  `TAP_TRACE_PROCESSOR`, or `trace_processor_shell` on its `PATH`); without one, `trace` raises
  an error that says so. `leaks` needs nothing extra.
- `cpu_profile` runs the Android NDK's
  [simpleperf](https://developer.android.com/ndk/guides/simpleperf) in the server, the same way:
  `tap start --simpleperf PATH`, `TAP_SIMPLEPERF`, or `simpleperf` on its `PATH`. The NDK has it at
  `simpleperf/bin/<platform>/x86_64/simpleperf`, and Android Studio in
  `plugins/android/resources/simpleperf/`.
- A `cpu_profile` event count is what the samples stand for. For `cpu-clock`, the default event, it
  is nanoseconds on a CPU: a thread that waits for a lock or the disk is not sampled.
- An app built with R8 or ProGuard minification has shortened class names. Pass the build's
  `mapping.txt` as `mapping` to `leaks`, `cpu_profile`, or `trace` with `heap_classes`, to get the
  original names. `leaks` needs it for more than reading: it recognises fragments, view models and other
  library classes by name. `sql` rows always show the names in the file.
- `timeout` (default ten minutes) bounds the work. A result over 48 MiB or 2,000,000 values (rows times
  columns) is refused, so ask a narrower query.
- Tap reports, the test decides: `assert not leaks.application_leaks` is your rule, not Tap's.
- From an AI agent: `tap-agent analyze trace FILE --startups --frames PACKAGE`,
  `tap-agent analyze leaks FILE` and `tap-agent analyze profile FILE` (MCP `analyze`), each with
  `--mapping FILE`.

## Not included

Battery statistics are not part of Tap yet.
