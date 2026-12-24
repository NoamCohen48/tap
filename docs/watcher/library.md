# Clips, recordings and the Library

The watcher keeps the last **120 seconds (at most 32 MiB)** of each watched device's video,
in whole GOPs, while a page watches the device or a recording runs (and 15 s after).

- **Clip** saves part of that retained video: choose the start and end with **Set start
  here** / **Set end here** while scrubbing, then **Save clip**. With an action selected it
  proposes the part around that action, from 5 seconds before it to 1 second after. A clip starts at the key frame
  at or before its start.
- **Record** records the device from its latest key frame until **Stop**, for at most 30
  minutes or 1 GiB. Recording runs in the watcher's back end: closing the tab does not stop
  or lose it. It carries on through rotations and through a server restart (it waits for the
  video to come back); stopping the watcher saves it.

A video file holds one stream, so a clip or recording that spans a rotation is saved in
**parts**: `video-1.mp4` (portrait), `video-2.mp4` (landscape)
and so on, each at its own size. The Library plays them back to back.

Watcher shows a brief ring over taps and presses sent by Tap on the default Android display.
To burn the rings into saved clips and recordings, install FFmpeg with libass and libx264 on
the machine running `tap-watcher` and put `ffmpeg` on its `PATH`. The watcher re-encodes the
video parts that contain rings. If rendering is unavailable or fails, the watcher saves the
original part and logs the reason. Ring timing is approximate.

## The Library

Clips and recordings are saved in `~/.tap/recordings/watcher/<id>/` (or
`TAP_WATCHER_RECORDINGS`): the video parts, `steps.json`, `log.json` and, when a
test captured performance meanwhile, `performance.json`. The **Library** view lists them
by day, with their test, device, length, actions, failures and size, and:

- shows how much of the **2 GiB** cap is used (a full library refuses new saves);
- searches by device or connection and filters recordings or clips;
- deletes one, or several at once (tick them, then **Delete**), after a confirmation that
  says what goes and how much space it frees;
- plays one on a single timeline, its parts back to back: action markers (failures in red)
  and a dashed tick where the device rotated; click an action or a marker to jump to it, and
  download it as a ZIP of all its files;
- shows the **device log** saved with it (the **Log** tab beside the actions): click an entry to
  jump to that moment, and markers, errors and gaps are dots under the scrubber;
- draws the [performance lanes](live.md#performance-lanes) of a capture a test ran meanwhile.

Keyboard in the player: `space` play / pause, `←` / `→` one second (`shift` for 5), `j` / `k`
next / previous action.

Saved videos are kept until you delete them, also across watcher restarts. To have old ones
deleted for you, start the watcher with `--keep-days N`: entries older than N days are
removed at start and hourly after. A save interrupted by a crash leaves an unfinished
folder; the watcher removes those when it starts, never one another watcher on the same
library is still writing.

`steps.json` (`tap-watch-steps/2`) lists the parts (file, stream and clock identity, size,
where each starts on the joint timeline, and every frame's timestamps) and each action that
overlaps the video with its original event, its part, its offset in that part and on the
whole recording, and whether it began or ended outside the video. Parts without burned-in rings keep the original variable frame timing.

`log.json` (`tap-watch-log/1`) holds the device log entries the server received between the
first and last frame of each part, oldest first: each entry as the server returned it (a line,
an action, a marker or a gap), its part, and its offset in that part and on the whole
recording. A recording keeps at most 200 000 entries (`omitted` counts the rest); a clip
includes what the watcher still had of that time (it keeps the newest 50 000 per device).
Entries saved before this existed have no `log.json`.

`performance.json` (`tap-watch-performance/1`) holds the samples of the performance captures
tests ran during the video: each as the server returned it (a frame, a memory or process sample,
a display refresh rate or an event), with the app's package, its part, and its offset in that part
and on the whole recording. At most 200 000 are kept (`omitted` counts the rest). There is no such
file when no capture ran.
