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

`capture.frames` holds one `FrameTiming` per frame. Each has Android's timestamps in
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
| `memory` | `MemorySample`s in KB; every row read is also in `fields` |
| `process` | `ProcessSample`s; `cpu_usage()` turns consecutive samples into percent of one core |
| `events` | process changes, possibly missed frames, failed reads and limits |
| `device_clock` | how device frame times map onto the server clock; `None` if it could not be read (frames then have no host time) |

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

## Not included

These need a profileable or debuggable build, or a tool Tap does not bundle, so they are not
part of a capture: system traces (Perfetto), CPU profiles (simpleperf), heap dumps and leak
analysis, and battery statistics.
