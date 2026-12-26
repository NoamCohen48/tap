# Devices

The watcher opens on **Devices**. **Library** in the top bar switches to the saved clips and
recordings ([Clips, recordings and the Library](library.md)). The page follows your system's
light or dark theme.

## All devices

Every device the server sees is a tile: its live screen and, under the screen, never over it:

- its last 24 calls as a strip of marks, oldest first, with the failed ones tall and red;
- its model (with its serial when another device has the same model), and the test using it;
- the newest failure you have not seen, and how long ago (`card_declined failed 40 s ago`), with
  a count when there are more;
- how it is going: `running 3.2 s` (amber and **slow** from 10 s), `took 0.4 s`, or
  `NOT_FOUND 12 s ago`; a device nobody uses says **Free** or **Quarantined**;
- the step it is running now, or the last one it ran, on up to two lines (`Wait for text("Orders")`).

The outline of the screen is blue while a call runs and red while there is a failure you have
not looked at. A **failure stays on its tile** until you open that device, so one from a minute
ago is still there when you look. The button above the tiles (**1 new failure on Pixel 8**) opens
the device with the newest one. What you have seen is remembered by this browser only, so each
person watching has their own.

Offline devices stand in one line under the tiles, unless one has a failure you have not seen.

When the watcher or the server cannot be reached, a banner says since when, the screens dim and
the tiles say **last seen** with the time: what you see is the last that was known.

Tiles keep their place (sorted by model, then serial) while devices run, fail and idle. A
landscape screen (a tablet, a rotated phone) takes two columns. **Live screens** switches the
screens off: streaming every screen runs a video encoder on every device, and with it off the
tiles still show each device's step and outcome.

Tile screens play at full frame rate where the browser draws with a GPU. Without one, many
moving screens share a fixed part of the browser's time and slow down together, to about five
frames a second at the lowest. The opened device always plays at full frame rate. A
tile scrolled out of view stops decoding, and a hidden tab stops streaming the tiles.

## One device

Click a tile to open that device. Its failures count as seen. If it had new ones, the newest
is selected and [why it failed](#why-an-action-failed) shows at once; otherwise you see the live
screen. A failure that comes while the device is open counts as seen when you were watching its
live screen; otherwise **1 new** in the header opens it.

The other devices stay in a list on the left. Click one, or press `[` / `]`, to switch. When a
device with a new failure is scrolled out of the list, a button at that end says so. Drag the
list's edge to resize it, or double-click the edge to switch between the list and full tiles.
**All devices** (or `G`, or the browser's Back) goes back.

- **The screen** (centre) has three views: **Screen**, **Before & after** and **Storyboard**.
- **Actions** (right): every action run on that device, newest last, as readable rows:
  `Tap res("login")`, `Set text res("email") "ada@…"`, `Tap text("Archive") AMBIGUOUS`.
  Search filters them; **Failures** shows only failed ones. Rows between them say when a
  connection attached and detached the device. Clicking a row (or `j` / `k`) opens its details
  under it: error, target, input, connection, with the raw event behind a disclosure. A failed
  action also says why, when the driver said: for a selector that matched nothing, how many
  nodes each part matched alone and without it (`text("Pay"): 0 alone, 1 without it`); for a
  state wait that timed out, which parts of the condition held and what the node had.
- **Device log** (beside **Actions**): see [The device log](#the-device-log).

In **Screen**, selecting an action whose video is still kept pauses the screen where it started
and marks it on the scrubber. Failed actions are red on the scrubber; hovering a marker names
the action. The failure arrows in the header (or `n` / `Shift+N`) go from failure to failure.

An offline or unauthorized device shows why there is no screen.

## Why an action failed

Selecting a failed action, or going to it with the failure arrows (`n` / `Shift+N`), shows in
**Before & after** what the watcher knows about it:

- the error, and why the driver found no match when it said so;
- the screens before and after it;
- the warnings, errors and markers the **device log** has from the action before it (at most 10
  seconds earlier) until it ended: those of the apps the test launched, with the lines of one
  message joined. What other processes logged is folded under them. Click one to open the entry and see the screen at that
  moment. **Open log** shows the whole log with that stretch marked.

**Replay** (or `R`) plays the action's video in place, with a second before and after, while it is
kept. **Clip** proposes the part around the action. **Copy failure** puts the test, action, error,
device, time and those log lines on the clipboard as text, for a bug report.

## Before and after

The watcher keeps the screen **before and after every action** as two pictures. They stay long
after the video of that moment is gone (the video covers the last two minutes, the pictures up
to 256 MB, the oldest leave first), so you can go back to the start of a long run.

- **Before & after** (or `C`) shows the selected action's pair side by side, with a ring where
  it touched the screen. `j` / `k` move to the next or previous action. **Replay** (or `R`) plays
  the action's video in place while it is kept. A side that has no picture says why. An action that left the screen as it was says **no change
  on screen**.
- **Storyboard** (or `S`) lines up the pairs of every test the device ran: what each did, as
  pictures. Every test is a section, with how many of its actions failed; click its heading to
  fold it. It shows the actions that changed the screen or failed; **Show all** adds the rest. Click a
  pair to open it large.

**Before** is the last frame received before the call. **After** is the last one within a second
after it ended, or before the next input when that comes sooner. The caption says how far from
the action each frame was; see [What the times mean](#what-the-times-mean). When the driver took
its own picture, the watcher shows that one instead ("taken by the driver"): a failed command
has one by default, and a test can ask for them around every input ([Failure evidence](../guide/artifacts.md)).

The watcher takes pictures only from video it already receives: of every device while the
Devices page is visible with **Live screens** on, of the opened device also while its tab is hidden, and
during a recording. For anything else you see only the driver's own pictures. Pictures are kept
in the watcher's memory and are gone when it stops.

## The device log

**Device log** shows what the device logged while a test had it attached: the app's and the system's
`logcat` lines, the actions Tap ran (`▸ tap text("Pay") → ok · 42 ms`), the markers a test
wrote (`⚑ checkout`) and a notice where lines may be missing. It is the same log a test reads
with `device.logs` ([Device logs](../guide/logs.md)), with secrets replaced the same way.

- **Click an entry** to see the screen at that moment: the video pauses on the last frame
  received at or before it, and the entry's full text and process open below the list. If that
  moment is older than the retained video (the last two minutes), the watcher says so.
- While you look back, a line in the list marks where the video is: entries above it were
  logged before the frame on screen. The list follows it as you scrub or replay; live, it
  follows the newest entry.
- **Markers, errors and gaps are dots under the scrubber** (errors red). Click one to go there
  and open the entry; entries that fall on the same spot share a dot, which says how many.
- The entries logged during the **selected action** are marked, for a failed one from the action
  before it.
- **Search** matches the tag and the text; the level menu hides lines below a priority (actions
  and markers always stay).

The watcher reads the log of every attached device from the moment it is attached, whether or
not the page is open, and keeps the newest 50 000 entries per device, also after the test
detached it. A device attached with log capture turned off has no log, and the tab says so.

## Performance lanes

While a test runs a [performance capture](../guide/performance.md) (`App.capture_performance` /
`capturePerformance`), its samples appear as lanes under the scrubber, on the same time axis as
the video:

- **Frame time**: each frame's duration; frames that came too late are amber;
- **Memory**: PSS, or RSS when the capture takes only process samples;
- **CPU**: of the app's process, in percent of one core.

Only what the capture samples has a lane. Point at a lane to read the values there; click a
spike to see the screen at that moment. Selecting an action adds one line for the time it took:
"During the action: 14 frames, 3 late, slowest 41 ms · memory up to 61 MB · CPU up to 57%".
A frame is late when it completed after the deadline Android gave it (Android 12 and later) or,
without one, when it took longer than one refresh of the display. Frames Android leaves out of
its own statistics, such as the first one of a window, are never late.

The watcher only shows a capture a test started. It cannot start one, and Tap draws no
conclusion from the numbers. Samples arrive about a second after they were taken. The newest
100 000 are kept per device.

## Rotations

A rotation (or a restart of the device's capture or of the server) starts a new video stream
at the new size. The screen follows it, and the earlier video stays: the scrubber marks each
change with a dashed tick ("Rotated to landscape"), and looking back, replay and clips work
across it.

## The scrubber

The bar under the screen covers the video the watcher has kept for the device (the last two
minutes, see [Clips, recordings and the Library](library.md)), with a marker for each action.
The selected action's full duration is highlighted, failed actions are red, and a running call
grows at the live end. Hatching marks periods when no connection held the device. A time
axis counts back from the newest frame, with fewer labels on narrow screens.

Click or drag on it to look back: the screen pauses there, **play** replays from there, and
**Live** (or `L`) returns to the device as it is now. While you look back, the bar stays still
instead of sliding along with the live video.

**Zoom** the scrubber with `ctrl` / `⌘` + scroll (or a trackpad pinch) around the pointer,
`+` / `-` around the playhead, or the − / + buttons beside it, down to one second; `0` or the
span between the buttons shows everything again. While zoomed, scrolling pans and a strip
under the scrubber shows which part is in view. Live, a zoomed scrubber keeps to the live end;
paused, it stays where it is, and in replay it pages along with the playhead. The Library
player zooms the same way.

## Keyboard

`space` play / pause, `←` / `→` one frame (`shift` for 15), `j` / `k` next /
previous action, `R` replay the selected action, `L` go live, `C` before and after, `+` / `-` / `0` zoom, `Esc` closes the selection or
the clip bar, `n` / `Shift+N` next / previous failure, `S` storyboard, `[` / `]` previous / next
device, `G` all devices. The keyboard button in the device header (or `?`) shows these
shortcuts. `Tab` reaches the devices, the tabs (arrow keys switch them), each action, and the
position slider, where `Home` and `End` go to the start and the end. A list (devices, actions, log
entries, the storyboard) is one stop; the up and down arrows, `Home` and `End` move in it.

## What the times mean

Frame times are when the server **received** each frame, not when the device captured it;
action times are when the server sent the call and got its reply; a log entry's time is when
the server read the line from the device. Before / After frames
and action markers are therefore approximate (encoding, transport and frame rate add delay).
A still screen sends no new frames, so a recording's media time can be shorter than the
wall time it covered; no frames are invented. The watcher does not show test names or outcomes,
only connections and their actions; [Tap test](../test/index.md) does.

A reader that falls behind the video is disconnected instead of slowing the device down, and
reconnects.

## Accessibility bounds (experimental)

Build the daemon, Python SDK, and Watcher from the same checkout. With a device attached,
turn on **Bounds** above the screen. The overlay shows the
screen bounds Android exposes to accessibility. Hover over an outline to see its coordinates.
The status shows the number of nodes and how long the daemon waited for the latest hierarchy
dump, including driver queue time. The daemon tries a dump at most twice a second while someone
watches. The video has its own stream.

Live uses the latest sample. When scrubbing or replaying, Watcher uses a recent sample from
the same daemon clock at or before the frame. Position can be approximate during scrolling,
animations, or rotation. Samples stay in the open tab while Bounds is enabled.

## Record an app's bounds with video (experimental)

Add the Android SDK to the app's debug build and rebuild. The library initializes itself
and records the resumed Activity's classic Android Views while a capture is active. It
does not require changes to Activities or layouts.

```kotlin
debugImplementation("io.github.noamcohen48.tap:tap-bounds-sdk:<tap-version>")
```

Builds from this checkout can install the SDK into Maven Local with
`./gradlew :device:bounds-sdk:publishToMavenLocal`. The fixture app already depends on it.

Start the local Tap daemon with `--scrcpy-server`, install the debuggable app, and open the
screen before running the command below. The command is installed with `tap-watcher`. Run
it on the machine that runs the daemon and has ADB access to the device. Keep the app
running during the recording.

```sh
tap-record-bounds --serial emulator-5554 --package com.example.app \
  --seconds 15 --output checkout-trace
```

The output directory contains one MP4 per video segment, `bounds.jsonl`, and
`timeline.json`. Video can start at a retained key frame shortly before bounds capture begins.
The timeline preserves the stream ID, clock ID, packet sequence, and original timestamps,
along with the MP4 presentation timestamp for each frame. It also records the measured
device-to-host wall clock offsets at the beginning and end of the recording. After applying
that offset to a bounds sample's `epochMs`, use the video frame receipt times to correlate
the two. The match is approximate because video encoding and transport add delay.

The first bounds record declares the format as `tap-bounds/1`. A sample with
`baseline: true` replaces the tree. Other samples patch it through `upsert` and `remove`.
An upsert is `[id, parent, childIndex, left, top, right, bottom]`. Bounds are clipped to the
root and expressed in its coordinates. Use `screenOrigin` and `rotation` to map them to the
capture. IDs refer to View instances within one `window`, including instances recycled by
a list. A sequence gap starts a new baseline. The end record flags a trace that reached
its size limit and reports the last attempted sample sequence and total dropped samples.
Compose nodes and system UI require other capture paths.

If the host recorder was killed and a later attempt reports an existing capture, remove
`files/tap-bounds/capture` using `adb shell run-as <package> rm files/tap-bounds/capture`
after confirming the previous recorder has stopped.

### Use the streams from Python

`TapClient.watch_video(serial)` yields the daemon's original protobuf headers and H.264
packets, with no muxing or coordinate conversion. Close the iterator when finished. Use
`TapClient.open_video(serial)` for the original cancellable gRPC call when another thread
needs to interrupt a pending read.
`tap_watcher.bounds_capture.BoundsCapture` (in the `tap-watcher` package) is the separate async API for an SDK-enabled app on a
locally accessible ADB device. Call `start()` and `stop()` when you choose, or use it as
an async context manager. `start()` requests capture and `wait_ready()` waits for the app
to open the trace. `stop()` waits for that acknowledgement before releasing the request.

During capture, `await capture.read(offset, limit)` returns the trace bytes, the next byte
offset, and an end-of-file flag. Reads are repeatable and can split a JSON line. Use
`capture.records()` for an async iterator of decoded records, or `await capture.collect()`
after stopping to get the complete trace. A live iterator raises `TimeoutError` after 30
seconds without data by default. Set `idle_timeout` for the workload, or pass `None` to
follow until EOF or cancellation. Once you have saved it, call
`await capture.discard()` to remove the finalized device copy. The CLI above handles these
steps and MP4 export together.
