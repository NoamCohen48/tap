# Screenshots and artifacts

!!! info "Examples are in Python"
    Kotlin has the same methods in camelCase (`dump_hierarchy` → `dumpHierarchy`, `save_to` →
    `saveTo`) and takes `Path`s. [Kotlin + JUnit 5](../sdk/kotlin.md#screenshots-and-artifacts)
    shows this page's examples in Kotlin.

## Screenshots and dumps

Each returns a typed value, not a file: keep it in memory, assert on it, attach it to a report
or write it where you like. They share one artifact shape: `bytes` (the serialized form),
`media_type`, `extension` and `save(path)` (which creates parent directories).

| Call | Returns |
|---|---|
| `device.screenshot()` | `Screenshot`: the PNG `bytes` (checked against the server's SHA-256), its `format`, `width` and `height` |
| `device.dump_hierarchy()` | `Hierarchy`: the accessibility tree as `xml` (a string) and as UTF-8 `bytes`. Diagnostic only; lookups never use it |
| `device.driver_log()` | `DriverLog`: the driver's recent `lines` for the session, `text` joined with newlines |
| `device.info()` | `DeviceInfo`: API level, manufacturer, model, display size and rotation, the package owning the focused window, and the [device conditions](device-conditions.md); `bytes` is JSON |

`device.info()` reads a snapshot; it does not wait for the UI or accessibility events to settle.
`current_package` (Kotlin `currentPackage`) is absent when no active accessibility root/package
is available. Use [explicit waits](waits.md) when your test needs a particular UI state.

```python
shot = device.screenshot()
print(shot.width, shot.height)
shot.save("build/shots/login.png")
```

In the Python SDK, pass `element` to crop to one selector's visible bounds, or
`include_snapshot=True` to get the full image and its paired ref snapshot.

```python
from tap_e2e import text

cropped = device.screenshot(element=text("Pay"))
paired = device.screenshot(include_snapshot=True)
print(cropped.geometry.region, paired.snapshot.snapshot_id)
```

`geometry.region` gives the display area covered by the PNG. Subtract its left and top
from display coordinates to get image coordinates. Both use the current display orientation.

`device.capture()` takes all four at once, in parallel, each within a timeout (default 30 s),
and returns a `Capture`: the `screenshot`, `hierarchy`, `info` and `driver_log` parts,
`artifacts` (the produced ones by name) and `failures` (why a missing part is missing). It never
raises for the device, so it is safe in an `except`. `save_to(dir)` writes
`<prefix>.<part>.<ext>` files (the prefix defaults to the serial).

```python
capture = device.capture()
capture.save_to("build/evidence/after-login")
for part, why in capture.failures.items():
    print(f"no {part}: {why}")
```

## The screen when a step failed

By the time an `except` block takes a screenshot, the dialog is gone or the next screen is up. So
the server reads the screen itself, right after a command fails and before anything else can run
on the device: the structured screen and a picture. The error carries its id, and reading it is a
separate call:

=== "Python"

    ```python
    from tap_e2e import CommandError

    try:
        pay.tap()
    except CommandError as error:
        evidence = device.evidence(error)
        evidence.save_to("artifacts")            # <serial>.evidence.json and .evidence.jpg
        print([node.text for node in evidence.screen.nodes if node.text])
        raise
    ```

=== "Kotlin"

    ```kotlin
    try {
        pay.tap()
    } catch (failed: CommandException) {
        val evidence = device.evidence(failed)
        evidence.saveTo(Path.of("artifacts"))    // <serial>.evidence.json and .evidence.jpg
        println(evidence.screen?.nodes?.mapNotNull { it.text })
        throw failed
    }
    ```

It works for failed actions, for waits that ran out of time (`WaitTimeoutError`) and for an error
that was raised from either. The pytest plugin and the JUnit extension do this for you: a failed
test's artifacts include `evidence` and `evidence-image`. For a failure only your test can see, such
as an assertion, `device.capture_evidence()` asks for the screen now and returns its id.

- **It says when it was read.** `screen_part.after_command_ms` is how long after the command ended,
  measured on the device. The picture is read first, the tree just after it. `commands_between` is
  not 0 when another caller ran a command in between.
- **A missing part says why.** `image` or `screen` is `None` and `image_part.reason` is one of
  `SECURE_WINDOW` (the app forbids capture; you never get a black picture), `TIMED_OUT` (usually an
  app that does not respond), `DRIVER_BUSY`, `DRIVER_LOST`, `DETACHED`, `CAPTURE_FAILED`,
  `TOO_LARGE` or `UNSUPPORTED`. The original error is never changed or replaced.
- **Pictures are not redacted.** In the structured screen, password fields, text typed with
  `sensitive` and text your [redaction patterns](logs.md) name are masked.
- **It is kept for a while.** The newest 16 of a connection, at most 16 MiB, until the connection
  ends; also after the device was detached. Save what you need.

It is on by default. A command that succeeds costs nothing, and the failure itself is not delayed;
only the next command waits for the capture, at most 4.5 seconds when the app hangs. Turn it off, or only
the picture, for an attachment or for a block that expects failures:

=== "Python"

    ```python
    from tap_e2e import EvidencePolicy, evidence_policy

    device = connection.attach_device(serial, evidence=EvidencePolicy(image=False))
    with evidence_policy(on_failure=False):
        while not try_tap(button): ...
    ```

=== "Kotlin"

    ```kotlin
    val device = connection.attachDevice(serial, options = DeviceOptions(evidence = EvidencePolicy(image = false)))
    withEvidencePolicy(onFailure = false) {
        while (!tryTap(button)) { /* … */ }
    }
    ```

`TAP_CAPTURE=off` turns it off for a pytest or JUnit run.

### The screen around every input

To go through a whole flow later, not only its failure, let the server keep the screen every input
was made on. It is off by default, because each input then waits while its screen is read:

=== "Python"

    ```python
    device.set_evidence_policy(EvidencePolicy(before_input=True))   # or evidence= at attach
    checkout(device)
    device.set_evidence_policy(EvidencePolicy())                    # back to failures only

    for page in client.history.pages(connections=[connection]):
        page.save_evidence("artifacts/checkout")
    ```

=== "Kotlin"

    ```kotlin
    device.setEvidencePolicy(EvidencePolicy(beforeInput = true))    // or DeviceOptions.evidence
    checkout(device)
    device.setEvidencePolicy(EvidencePolicy())                      // back to failures only

    client.history.pages(HistoryQuery(HistorySelection(connectionIds = listOf(connection.id)))).collect { page ->
        client.history.saveEvidence(page, Path.of("artifacts/checkout"))
    }
    ```

- **The screen an input led to is the one before the next input.** Tap does not guess when your app
  has finished reacting; your own waits have settled the screen by the time the next input comes.
  The last one is captured when you switch it off or detach.
- `after_input=True` adds the screen right after each input. It is not settled, unless you ask
  with `settle=1` (seconds, at most 5); `settled` then says whether the screen stopped changing.
- `after_wait=True` adds the screen that ended each wait, such as `wait(...).visible()`. Use it to
  see the last checks of a test, which no input follows. A wait your test polls itself has none.
- **It is an entry of the [history](logs.md#history-after-the-script)**, next to its call: `entry.evidence`
  has the `call_seq`, the `moment`, the `target` (the element's bounds and where the finger went down)
  and the app. Read by step, time or recording like any entry, then `client.evidence(entry.evidence)`
  returns the screen. It outlives the connection and a server restart.
- **Toasts are in it.** `evidence.screen.toasts` has those shown since the screen before the previous
  input, at most the newest 10. A toast is often gone from the picture by then.
- **It obeys the history's limits.** Equal screens are stored once. Screens use at most half of the
  history's size; an older one then says `EXPIRED`. A recording keeps those inside it.
- `TAP_SCREENS=com.shop` switches it on for a whole pytest or JUnit run, for the apps it names.
- An app that is [learned](../agent/session.md#before-you-switch-learning-on) has its screens read before
  each input too, for its map. That is not your policy's: your history does not show those screens.
  Attach with `learn=False` (Kotlin `DeviceOptions(learn = false)`) to keep a run out of the map.
- [Tap explorer](../explorer/index.md) draws these screens as a map of the app.
- `packages=["com.shop"]` keeps only that app's screens; for another app only its name is recorded.
- Pictures (at most 640 pixels) are not redacted. `image=False` keeps the structured screens alone;
  `history_image` chooses for these screens apart from the ones of failures.

## Recordings

```python
with device.record("build/recordings/checkout", audio="auto") as recording:
    app.element(res("pay")).tap()
    app.wait(text("Paid")).visible()
print(recording.path, recording.info.audio_level)
```

The block is recorded and saved when it ends, also when it raises: the failing test is the one
you want to watch. The file gets the extension of what was recorded. Blocks may overlap or nest.

When start and stop belong in different places, `device.start_recording()` begins one and
`device.stop_recording(to=path)` saves it. Without a destination, stop returns a `Recording`
artifact with the bytes in memory (`bytes`, `media_type`, `extension`, `save(path)`), up to a
few minutes of video; a path streams any size to disk and verifies it. `name=` tells several
recordings apart, up to 4 at once per device.

- **Tap indicators.** The host can burn in a short ring at each Tap contact on the default
  display. Install FFmpeg with libass and libx264 and put `ffmpeg` and `ffprobe` on the daemon's
  `PATH`. The video is encoded again for this when the recording stops, which may take up to three
  times its length and never more than 5 minutes. Tap saves the original recording without rings when
  FFmpeg is missing or takes longer, and when the device rotated during the recording.
- **Tracks.** The default is silent video. `audio=` adds a track: `auto`, `playback`, `output` or
  `mic`; `video=False` records audio only. Every recording runs until stopped, for hours if need
  be, unless you give `seconds=`.
- **Audio sources.** They are the ones [listening](listening.md#sources) has, on Android 11 and
  later: `playback` (Android 13+) keeps the device audible, but apps may opt out; `output`
  redirects playback away from the device's speakers; `auto` picks `playback` where it exists and
  `output` elsewhere; `mic` records the microphone, or the audio
  [injected with the `mic` preset](microphone.md#with-recordings-and-listeners), and silence while
  an app on screen records from the microphone itself.
- **Levels.** `recording.info.audio_level` has `peak_dbfs`, `rms_dbfs` and `is_silent()` (with
  the server's own capture, below). `output` records *after* the device's media volume, and that
  route has its own volume (at the default 5 of 15 a test tone comes out about 32 dB quieter);
  `playback` records the app's sound before volume. Use `playback` when levels matter, or set
  the media volume while an `output` recording runs.
- **Resolution and file size.** `max_size` sets the long edge in pixels while preserving the aspect
  ratio. It defaults to 1024, and zero requests native resolution. Smaller values also lower the
  target bitrate. Video has up to 15 fps.
- **Failures.** `ServerError` with `UNSUPPORTED_API` when Android is too old for the audio source,
  `RECORDING_ACTIVE` when that name is already recording, `RECORDING` when there is nothing to
  stop or the capture failed.
- **scrcpy.** With a scrcpy server configured (`tap start --scrcpy-server JAR`, or
  `TAP_SCRCPY_SERVER`; scrcpy 4.1 to 5.1), the server records itself: video joins its own
  capture of the device, so the device encodes once however many recordings and
  [watchers](../watcher/index.md) at the same size look at it; audio joins its shared audio-only
  capture of the device, which [live listeners](listening.md) of the same source also read; and the
  server writes both into one MP4. Without a configured server, the
  [scrcpy](https://github.com/Genymobile/scrcpy) executable records (`tap start --scrcpy PATH`,
  default `scrcpy` on `PATH`): video is an MP4, video with audio Matroska and audio only an Opus
  file. Detach discards an unfinished recording.
- **Timing.** Through the server's capture, the start call returns once the first frame is in the
  file and the audio capture is running, so everything the test does afterwards is recorded; a
  device that sends no frame, or whose audio does not start, within 15 seconds fails the start.
  The video follows the wall clock: a still screen stays on screen for as long as it was still,
  and the file runs until the stop call or the configured duration limit. The limit stops
  capture even when the screen is still. Audio keeps the device's own timing and lines up with the
  video to within the transfer jitter (tens of milliseconds). If a stream drops mid-recording, the
  server picks it up again and keeps writing to the same file, holding the last frame across the
  gap. The file is a fragmented MP4, so even a server killed mid-recording leaves a file that plays
  up to its last second or so. If writing the MP4 fails, Tap ends the capture and reports the
  error when you call stop.
  With the scrcpy executable, the start call returns while scrcpy is still starting (about half a
  second), so the first moment can be missing, a capture the device refuses is reported by the
  stop call, and a static screen produces no new frames, so the file can be shorter than the time
  it was recording.

## Run records

The pytest plugin and JUnit Platform listener create a unique directory for each run under
`tap-artifacts` (JUnit: `build/tap-artifacts`). Pytest prints its location at the end. Concurrent
processes, pytest workers and repeated launcher executions get separate run IDs:

```text
<artifacts-root>/<run-id>/
├── run.json          tap-run/1: runner, engine version, API epoch, times, test outcomes
├── events.jsonl      tap-events/1: incrementally flushed lifecycle events
├── manifest.json     tap-artifacts/1: artifact paths, identities, sizes, SHA-256 and errors
└── tests/<test-id>/<attempt>/...
```

Test IDs hash the runner's identity (pytest node ID or JUnit unique ID); attempts start at 1.
Parameterized/repeated invocations cannot overwrite another invocation's evidence. Device
subdirectories hash the role/serial pair; the manifest maps them back to readable identities.
Only tests using Tap fixtures are included in pytest; JUnit includes tests of `@TapTest` classes.
Custom pytest collectors whose items have no fixture names run normally without Tap run setup.
Setup, test and teardown outcomes are recorded, including skips and failed assumptions.
JUnit container failures are recorded even when no test body can start.

`run.json` and `manifest.json` are replaced atomically on the same filesystem. JSONL records
have increasing `seq`, wall-clock `at_epoch_ms` and monotonic `elapsed_ns`; each complete record
is flushed to disk without waiting for the run to end. After an abrupt process death, missing
`run_finished` or `status: running` means the run did not finalize. Readers should ignore an
unterminated final JSONL line. The files are independently published, not one transaction;
`run_finished` is emitted before final metadata publication. `recording_status` is `recording`
until finalization, then `complete`, or `incomplete` after a recoverable reporting I/O error.
A reporting error never changes the real test outcome.

Events cover `run_started`, `test_started`, `device_attached`, `artifact_saved`,
`collection_error`, `test_finished`, `run_finished`, and JUnit `container_finished`. This first
format does **not** include individual command payloads, HTML or a custom JUnit XML report.
Test identities may contain parameter values; screenshots, logs and `failure.txt` can also
contain application data. Treat the directory as sensitive evidence. Error records retain
exception types, not their potentially sensitive messages.

`TAP_REPORT=off` (`tap_report=off` in pytest, `tap.report=off` in JUnit) disables run records.
Automatic failure capture still uses the legacy test directory layout in that mode.
`TAP_CAPTURE=off` disables capture but keeps run metadata and outcomes.

## Correlate commands, recordings and logs

The `evidence` of a command error carries the attachment ID, driver generation,
request ID, and the command's start and end on the server's monotonic clock.
Every call in the connection's history carries the same fields, and a screen
kept in history names its call and says when it was read on the same clock.

Every finished recording has a `RecordingInfo`: `recording.info` of a `record` block or of an
in-memory `Recording`, and what `stop_recording(to=path)` returns. With the host scrcpy server
configured, its `timeline` ties the media to the host clock. Match the
`clock_id` and attachment ID before joining evidence.

1. Find driver action log entries by request ID within the same attachment.
   Use their host timestamps or the command interval to locate nearby app log
   lines. The interval includes queue and transport time.
2. Bracket those host timestamps with the recording's video anchors. Each
   anchor gives a media position in microseconds. Positions between anchors are
   approximate. Values outside the timeline are outside the recording.
3. Check the track interruption counts before interpreting a gap. A screen that
   could not be read is in the history too, with the reason: a secure window,
   a read that ran out of time, a device that was lost.

The scrcpy-executable fallback does not return video clock anchors. Detach still
discards a recording that was never finalized. The consumer decides when to
record, where to store the media, and how to use or display it.

## Visual reports for JUnit and pytest

Set `TAP_VISUAL_REPORT=on` to save `visual-report.zip` with the artifacts of every
test attempt, passed or failed: its steps, with the screen every input was made on
and the one that ended every wait. You can also set `tap.visualReport=on` as a JUnit JVM property or
`tap_visual_report = on` in `pytest.ini`. Run records must be enabled. Extract
`timeline.json` and the JPEGs under `frames/`; both runners write the same format.

The runner builds the report from the server's history. It switches `before_input`
and `after_wait` on for the devices of the test ([the screen around every input](#the-screen-around-every-input))
and puts their policy back when the test ends, so the steps of helper threads and
child coroutines are in it without any setup.

`steps` in the `tap-visual/2` timeline lists, in order, the calls that have a screen,
the waits, and the calls that failed:

- `operation` and `call` say what ran, redacted as in the history; `seq` is its number there.
- `ok` and `error` hold the outcome; `at_epoch_ms`, `duration_ms`, `serial` and `step` the rest.
- `frames` holds the screens kept for it: `before_input` for an input, `after_wait` for a
  wait that succeeded, and `after_failure` for either when it failed.
- A frame has the `path` of its picture in the ZIP, or null with the reason in `missing`.
  Equal screens share one picture.
- `targets` and `touch` say what the input aimed at, in pixels of `display`. Scale them to the
  size of the JPEG when you draw them. An ambiguous tap has several targets and no touch.

`closing` holds the last screen of each device, the one its last input led to.

A report has the newest 100 steps; `omitted_steps` counts the older ones. It is off by
default because every input, and the command after every wait, waits for a screen to be read, which takes longer the more
the screen holds. If a report cannot be completed, the manifest says so and the test's
outcome stays what it was. Like failure artifacts, the pictures are not redacted and can
contain app data.

Try it with the fixture sample:

```bash
./gradlew :samples:fixture-tests:test -Ptap.serials=emulator-5554 \
  -Ptap.visualReport=on --tests '*MainScreenTest.tapsViewAndComposeButtons' \
  --tests '*MainScreenTest.ambiguousTapFailsBeforeAnyInput'
```

For the Python fixture suite with a running Tap daemon:

```bash
TAP_SERIALS=emulator-5554 TAP_VISUAL_REPORT=on pytest clients/python/tests/test_main_screen.py \
  -k 'taps_view_and_compose_buttons or ambiguous_tap_fails_before_any_input'
```

## Failure artifacts

When a test fails, the pytest plugin and the JUnit extension call `device.capture()` for each
device of the test, *before* detaching it, while the screen still shows the failure, and save
the result:

```
<artifacts-root>/<run-id>/tests/<test-id>/<attempt>/
├── failure.txt                    the exception and stack trace
└── <device-id>/<generation>/
    ├── screenshot.png             screenshot
    ├── hierarchy.xml              accessibility hierarchy
    ├── device-info.json           API, model, display, focused package
    ├── driver-log.txt             the driver's log for the session
    ├── logcat.txt                 the device log since attachment: logcat, Tap's actions, markers
    ├── crashes.txt                crashes and ANRs, only when present
    ├── activities.txt             dumpsys activity activities, at the failure
    └── windows.txt                dumpsys window windows, at the failure
```

With them come `evidence` (JSON) and `evidence-image` (JPEG): [the screen when the step
failed](#the-screen-when-a-step-failed), which the screenshot above, taken once the test function
had ended, may no longer show.

The logs come from the device itself, so they cover what the driver cannot see: the app's own
log lines, a crash of the app (its `FATAL EXCEPTION` and stack trace) or an ANR, and which
activity and windows were on screen. They start when the device was attached, keep going across app restarts, and are capped at the
newest 4 MiB of log. `logcat.txt` is the [device log](logs.md) the server captured for the whole
attachment: the app's lines with Tap's own actions and the test's markers between them (lines
starting with `──`), secrets redacted. `device.device_logs()` (Kotlin `deviceLogs()`) returns
the same parts on their own; `device.logs` reads part of the log during the test.

Each manifest entry names the test/attempt, role, serial, generation, media type, relative
path, byte size and SHA-256. Missing capture parts have a collection-error entry instead.
Devices are captured in parallel, and so are the parts of each device, each within 30 s, so
one slow or hung device or part does not cost the others their artifacts. The same goes inside
the device logs: a `dumpsys` that hangs leaves a line saying so in `windows.txt`, next to a good
`logcat.txt`. Capture never masks
the original failure: a file that cannot be produced (the device went away, the time ran out) is
missing with its error recorded in the manifest, and the test still fails with its real error. `TAP_CAPTURE=off` turns this off
([Python + pytest](../sdk/python.md#configuration), [Kotlin + JUnit 5](../sdk/kotlin.md#configuration)).

`device.capture()` is an ordinary call, so a test can take the same evidence whenever it wants:
after a step, or in an `except`.

## Reading the hierarchy dump

The XML is UiAutomator's view of every window on screen (each window's root under one
`<hierarchy>`), which is what selectors search. The attributes that selectors match are
`resource-id`, `text`, `content-desc`, `hint`, `class`, `package` (what `device.app(pkg)`
checks), plus the boolean state flags.

A node another window (a dialog, the keyboard) covers completely is left out, as Android
reports it not visible; one covered partly is in the dump, and a gesture on it fails with
`NOT_INTERACTABLE` / `OBSCURED` when its touch point is under the other window.

If the element you wanted is missing from the dump, it is missing from the accessibility tree:
a Compose node without `testTag` + `testTagsAsResourceId`, a `View` with
`importantForAccessibility="no"`, or content not yet laid out. Fix the app's semantics rather
than reaching for coordinates.
