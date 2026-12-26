## Performance

`perf start PACKAGE [--memory-interval 2s] [--process-interval 500ms] [--for 2m]` samples one
app with nothing added to it: per-frame render timings (Views and Compose, not SurfaceView or GL)
every 500ms by default (`--no-frames` turns them off), meminfo (each dump costs the app time, so
keep the interval at a second or more) and `/proc` CPU, threads and RSS, following the process
across restarts. `perf stop [-o NEW_FILE] [--json]` saves the whole capture as JSON privately and
prints a summary: frame percentiles (flagged frames left out), total PSS first/last/peak, CPU
average/max, events and the clock uncertainty. Tap measures only: whether a number is too slow is
for you and the user to decide. One capture per device; detach discards it; never replay
start/stop.

`trace start [--app PACKAGE] [--for 30s]` starts a Perfetto system trace of the whole device
(Android 10+): CPU scheduling and frequency, Android's trace sections, process names, the frame
timeline on Android 12+, and the `android.os.Trace` sections of each `--app`. `--category`
replaces the default atrace categories, `--buffer-kb` sizes the ring buffer, and `--config FILE`
replaces Tap's config with a Perfetto text config that sets `duration_ms`. `--native-heap
PACKAGE` adds a heapprofd profile of the app's native allocations (Android 10+; written as the
trace ends; `--heap-sampling-bytes` sets the interval, default 4096) and `--java-heap PACKAGE`
its Java heap graph (Android 11+; taken as the trace starts); both need a profileable or
debuggable app, and an app Android will not profile gets an empty profile. Perfetto ends the
trace by itself after `--for` (default 60s); `trace stop [-o NEW_FILE]` still collects it. Stop
verifies and saves `trace.perfetto-trace` privately under `.tap/agent/`; open it in
ui.perfetto.dev or query it with trace_processor. One trace per device at a time; detach drops
an unfinished one. Failed start or stop calls are never replayed.

`profile start PACKAGE [--for 30s]` samples the app's CPU with simpleperf (native and Java call
stacks of every thread, `--frequency` per second, default 1000, `--event` default `cpu-clock`,
`--call-graph dwarf|frame_pointer|none`); simpleperf ends by itself after `--for` (default 60s).
`--method-trace` uses ART's method tracer on the main process instead (Java/Kotlin only;
`--interval-us`, default 1000, or `--every-call`, which slows the app a lot; the process must stay
alive until stop). Both need Android 10+ and a profileable or debuggable app; Android refuses
others and the error says why. `profile stop [-o NEW_FILE]` verifies and saves `profile.perf.data`
(`analyze profile`, `simpleperf report`, Android Studio) or `profile.trace` (Android Studio, ui.perfetto.dev)
privately under `.tap/agent/`. One profile per device at a time; never replayed.

`heap PACKAGE [--gc] [-o NEW_FILE]` dumps the app's Java heap (Android 10+, a debuggable app or
an emulator image; otherwise Android refuses and the error says why). It pauses the app while it
writes; `--gc` collects garbage first. The verified `heap.hprof` is saved privately under
`.tap/agent/`; open it in Android Studio or convert it with `hprof-conv`. Never replayed.

`analyze trace FILE` has the Tap server read a saved trace, method trace or heap dump with
Perfetto's Trace Processor (the server needs `tap start --trace-processor PATH`):
`--startups` lists app starts with their durations and time to display, `--frames PACKAGE` the
app's frames and jank (Android 12+ traces), `--heap-classes` instances and bytes per class
(`--heap app|zygote|image|all`, `--unreachable`, `--heap-package`), `--sql QUERY` any PerfettoSQL;
several at once load the file once. `analyze leaks FILE` runs Shark (LeakCanary's analyser) over
an Android heap dump: each leak, the bytes it retains (`--no-retained-size` is faster) and its
reference path. For a minified build pass `--mapping mapping.txt` (R8 / ProGuard) to `leaks`,
`profile` or `--heap-classes` for the original names. `analyze profile FILE` sums a simpleperf
profile: the share of CPU time per thread and per function, its own and with what it called
(`--main-thread` for the UI thread only; the server needs `tap start --simpleperf PATH`). `--json` prints the whole result. It needs no device; it uses the session's
connection when there is one. Tap reports what it finds; whether a leak fails the task is yours.
