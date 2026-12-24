# Test watcher: many devices (the wall)

Date: 2026-11-07, redesigned 2026-12-24. Decision record + what was built. Builds on
[test-watcher.md](test-watcher.md) (one device at a time) and [shared-video.md](shared-video.md).

## The job

The owner wants `tap-watcher` to follow many devices at once, up to about ten. The first idea
was a security-camera wall of every phone. After the mocks below, the owner set the main job:
**seeing that everything runs is not the job; opening one device and investigating it (its
history, its steps) is.** The fleet is context for that, not the point.

## What was compared

Two mocks in this folder (simulated devices, no back end):

- [test-watcher-layouts-demo.html](test-watcher-layouts-demo.html) has three layouts:
  - **Wall**: a grid of live screens.
  - **Spotlight**: one large screen with a filmstrip and "follow failures".
  - **Lanes**: time-first rows per device, with frames at the cursor.

  Owner's verdict: Lanes buries the job, and Spotlight shows it but is not built around it. The
  Wall does it best, because you open a device and investigate it. The Wall's weak point was
  the running step: it was laid over the bottom of the screen and cut off.
- [test-watcher-wall-demo.html](test-watcher-wall-demo.html) compares two designs after a
  separate design review:
  - **Refined wall**: the step moves under the screen. Failures stay until seen. Opening a
    device gives the full investigation view with the other devices beside it.
  - **Triage desk**: devices → steps → evidence, opening on a "needs attention" feed of
    unseen failures.

  The owner chose the refined wall.

Inspiration: security video walls (an alarm puts a camera on the big tile; small tiles get
low-resolution substreams), Playwright's trace viewer (action list → Before / After), and
[appium-device-farm](https://github.com/AppiumTestDistribution/appium-device-farm). Its
device cards are text only, and its session page lists each command with its parameters,
response and screenshot, logs in tabs beside a video player. The second mock's device-log tab came from there.

## Decisions

1. **The wall first, then the device.** Live opens on the wall (`#/live`). Opening a tile
   (`#/live/<serial>`) shows the existing single-device view: screen, scrubber, Compare,
   clips, actions.
2. **The wall stays beside an opened device as the device pane, and its width decides its
   shape.** The owner liked two of the proposals, "a wide panel over the wall" and "a
   sidebar of phones". Both are the same pane at two widths:
   - Narrow (the default, 152 px) is a column of small live screens.
   - From 380 px it is the wall again, with full captions.

   Drag the edge to resize, or double-click it to switch. The width is kept per browser and
   capped to leave room for the screen and actions. The opened tile scrolls into view; the
   device header names its model, serial, API level, state and holder, with device arrows and
   a keyboard-shortcut disclosure. The narrow layout does not overflow horizontally.
3. **The step is never drawn over the screen.** Under each screen, the tile shows:
   - the state in words, and the model;
   - the step, in full on two lines;
   - how it is going: `running 3.2 s` (amber, "slow", from 10 s), `✓ 0.4 s`, or
     `✕ NOT_FOUND 12 s ago`;
   - the connection.

   State is also shown by the border: dashed while in use between calls, red for an unseen
   failure, and dimmed when free or offline.
4. **A failure stays on its tile until the device is opened** (a red band: code, time, `+N`).
   A failure from a minute ago must still be visible. "Seen" means the device was opened.
   The marks are kept in the browser's localStorage, per viewer. Opening a device with unseen
   failures prefers the newest one within the retention window, falling back to the newest
   unseen one. When the video's gone, the stage names the oldest video available rather than
   implying the full 120 s were kept.
5. **Stable order.** Tiles are sorted by model, then serial, and never by state. A landscape
   screen spans two columns.
6. **Another device failing never takes over the screen.** Its tile turns red; nothing moves.
7. **Live screens can be switched off.** Every streamed screen runs a scrcpy encoder on its
   device. With screens off, the wall still shows steps and outcomes.

## Investigation view

The mock-versus-player review identified nine gaps; all are addressed in the device view:

- The device header and pane identify the opened device; phone-width layout stays within
  the viewport.
- Before / After has a visible approximation note and signed frame offsets. It replaces the
  paused badge instead of showing both. Sub-50 ms offsets read "as it started/ended".
- Previous/next failure buttons and `n` / `Shift+N` select the failure and open comparison.
- Search and filters reset per device. Choosing Failures moves a successful selection to its
  nearest failure (newer on a tie).
- Actions use one-line rows and inline selected details, with session and connection
  separators rather than a connection repeated on every row.
- The scrubber shows the selected duration, running call, unheld gaps and a width-aware axis.
- Record is a secondary button; an active recording remains prominent.
- Offline/unauthorized devices explain why no screen is available, without a Live badge.

The existing search, frame stepping, zoom, rotation ticks, clip bar and resizable pane stay.
The device log and the performance lanes arrived with their own daemon streams.

## Redesign (2026-12-24)

The owner asked for a better design with full freedom: view all the phones, monitor them, zoom
on one, see its actions, and *remember* the screen before and after each. Where this section
and the ones above differ, this one is right.

- **Pictures instead of a video comparison.** Before / After used to be two frames of the page's
  own two-minute buffer, so an older action had none. The back end now keeps a JPEG of each
  side (`pictures.py`): the driver's evidence when there is some, else a decoded frame of the
  video the watcher already receives. Before is the last frame at or before the call's start,
  after the last one within 1 s of its end or before the next input. 256 MiB in memory for all
  devices, oldest out first; nothing on disk, because they show the app's screen and its text.
- **It never captures.** A picture exists only if a page or recording had the video running, or
  the test's evidence policy took one. The opened device's stream stays open in a hidden tab
  for that reason; the tiles' stream does not.
- **"Changed" compares the looks, not the frames.** Equal frame ids are too strict: encoding one
  screen twice gives two frames. Each picture is shrunk to 32×64 averaged cells, and a cell
  that moved by more than 14 of 255 counts. A blinking caret or the clock can still count.
- **Three views of the centre**: Screen, Before & after, Storyboard (the pairs of the run in
  order, only those that changed the screen or failed unless asked for all). A failure opens
  on its pair. While pictures show, the page does not decode the opened device's video.
- **One stream for the opened device** (`WatchDevice`: video, log, performance, pictures). Four
  separate streams plus the page's other two reach the browser's limit of six connections.
- **Visual rules.** Neutral surfaces in light and dark, so the phones carry the colour. Red only
  for failures, blue for a running call, coral only for the playhead, cyan only for a touch.
  System fonts (the page works offline); monospace only for selectors, log and JSON. State
  is always in words too. Nothing is drawn over a screen except where an action touched.

### After the design review (2026-12-25)

A review of the first version found that it showed failures well but left explaining them to the
viewer. What was decided, beyond plain fixes:

- **One failure view** (`FailureAside.tsx`, `failure.ts`), not a separate page: beside the pair,
  the log's warnings, errors, markers and gaps from the previous action of the same connection (10 s
  at most) until 250 ms after the call. The tap before a wait is usually what set the failure off.
  On a real device most warnings are Android's own (40 lines around one failure, none of them from
  the app), so lines of one message are joined, and only those of the apps the test launched show
  unfolded, by the packages the daemon names for each line's uid. System apps share a uid with
  Android, so for them the split does not help.
  The page gathers it from what it already streams, so the back end has no new RPC.
- **Seen means shown.** A failure counts as seen when it is selected, or when it happened while the
  live screen was watched on a visible page. Having the device open is not enough.
- **Nothing moves.** Captions have one reserved height, so a tile stays put when a test starts,
  fails or ends. Idle offline devices leave the tiles for one line under them.
- **Last known is not current.** Out of reach, the page stops its clocks at the time of the loss,
  dims the screens and says "last seen".
- **Red is for failures only**: late frames are amber, recording is neutral.
- **Test names first**: the method, then its class, without the package (`names.ts`).
- **The paused scrubber keeps its scale** until a newer moment is picked, then covers all that is
  held by then.
- **Left for later**: organising the page by test run across devices, and comparing a failure with
  the last run that passed.

## How it is built

- **Daemon: calls in progress.** `Watch` now sends a `call_started` activity when each logged
  call begins, so a tile can say what runs now. Before, a call appeared only when it ended.
  The finished `event` follows. The page pairs the two by connection, serial and
  `started_monotonic_ns`. A cancelled call, which is never logged, ends with its device's
  detach or its connection's close (`.docs/server-api.md`).
- **Daemon: 16 devices of video.** `VIDEO_MAX_PRODUCERS` was raised from 4 to 16. Each producer
  encodes on its own device, so the cap bounds host processes and sockets.
- **Watcher back end: `WatchScreens(serials)`.** One stream carries every tile's screen, tagged
  by serial, each from its latest key frame (no history).
  - **Why one stream:** found while testing, a browser keeps at most six HTTP/1.1 connections
    to a host, and every open stream holds one. With one `WatchVideo` per tile, the opened
    device's own video never connected.
  - **Slow page:** its feed drops it and it starts again from the next key frame.
  - **Failed serial:** gets an `error` update and is retried with backoff (3 to 30 s).
- **Page.**
  - `fleet.ts`: the order and the tile readout, unit-tested.
  - `activity.ts`: the running call and unseen failures.
  - `screens.ts`: the hub that splits the shared stream into per-serial buffers.
  - `Wall.tsx`: the layout that fits every tile without scrolling when it can.
  - `DeviceTile.tsx` and `FleetPane.tsx`.
  - `DeviceRail.tsx` is gone.

## Costs and limits

- **Device load.** Each streamed device runs a scrcpy encoder while the wall or pane is open.
  That is the same per device as watching it alone, but now on every device at once.
- **Watcher memory.** The back end keeps 120 s / 32 MiB of history for every serial a page
  streams, which is what lets a failure seen on the wall still be in the opened device's
  video. Ten devices can use about 320 MiB; there is no global cap yet.
- **Browser.** It decodes one H.264 stream per tile, with a buffer of about one GOP each. To
  keep that affordable:
  - Tiles draw at their shown size and share a budget of 15% of the main thread (`DrawPacer`),
    each at least every 200 ms. Drawing costs about 0.5 ms with a GPU and 2.5 to 5 ms without, so
    a fixed rate was either too slow or too expensive. The opened device keeps full rate.
  - A tile scrolled out of view, or in a hidden tab, stops decoding. A hidden tab closes the
    stream, so the devices stop encoding for it.
  - The pane does not stream the opened device a second time.
  - The activity store tells views about changes at most every 200 ms. The stage, the step
    list and each tile re-render only when what they show changes.
- **Opening a device.** Its two minutes of history come in batches of up to 1 MiB
  (`VideoBatch`, `more` while history remains). The page stores them and decodes from the last
  key frame only; frames before the newest are decoded but not drawn. It used to decode and
  draw all of the history first. The streams are binary protobuf; Connect's JSON default sent
  every frame as base64.
- **Back end.** Every codec and scaler in `pictures.py` runs on one thread. PyAV's default starts
  one per core for each small picture, which cost more than the work itself. Setting it for the
  scaler needs PyAV 17.

  Measured with a fake daemon of ten 472×1024 streams at 15 fps, headless Chromium at
  1440×900, CPU of every browser process, on a shared machine (about ±25% between runs):

  | | Before these fixes | After |
  |---|---|---|
  | Open a device with 2 min of history, until live | 4.7–7.0 s, longest task 855 ms | 0.45–0.84 s, longest task 111 ms |
  | Wall, GPU | 75–88%, 50 draws/s | 61%, 151 draws/s |
  | Wall, no GPU | 58–73%, 50 draws/s | 75%, 51 draws/s |
  | Device open, GPU | 46–67% | 33% |
  | Device open, no GPU | 40–61%, 25 draws/s | 42%, 45 draws/s |
  | Back end | 32–60% | 20–28% |

  Two DroidForge devices with a real daemon and scrcpy: wall 22% browser and 9% back end, device
  open 23% and 4%, 95% of frames shown within 27 ms. Ten real devices have not been measured.
- **Verification so far.** A scripted fake daemon with five streaming devices (one landscape)
  and an offline one through the real back end, looked at in Chromium at 1440, 1000 and 390 px
  wide, light and dark. Two DroidForge Android 15 devices running the Settings app (launch,
  scroll, tap, back, a failing tap): wall, opened device, Before & after, Storyboard and device
  log. The device matrix was not run.

## Deferred

- **Expand in place (option for later).** Opening a device grows its tile inside the wall to
  cover most of it, with screen, steps, scrubber and Before / After. The other devices stay in
  the grid around it as smaller tiles. This works like a security wall, where one camera
  spans several cells. The wall keeps its shape, and the opened device is literally one of
  its tiles. It was not chosen for now, because the pane already keeps the wall beside the
  investigation without a second layout of the stage and actions. Revisit it if users find
  the pane switch too abrupt or want the wall's spatial memory kept while investigating.
- **Triage desk** (in the second mock): a fleet-wide "needs attention" feed of unseen
  failures, each opening its device at that step with Before / After. It could come back
  later as a panel on the wall.
- **Thumbnails instead of full streams.** The back end could decode with PyAV and send small
  JPEGs at about 2 fps. That would cut browser decoding, and with a lower-resolution encoder,
  device load.
- **"Seen" shared between viewers** (today it is per browser).
- **A global cap on the watcher's video memory.**
- Tap Studio multi-device support comes next and follows its own record.
