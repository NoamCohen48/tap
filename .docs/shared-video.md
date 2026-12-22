# Shared video — capture implementation checkpoint

Date: 2026-10-02, updated 2026-10-03. Part of the standalone watcher work: the passive scrcpy
capture in `:host:core`, its shared fan-out in the daemon (`WatchService.WatchVideo`) and the
watcher that shows it. The design is in [test-watcher.md](test-watcher.md); the review that
reshaped the watcher in [test-watcher-review.md](test-watcher-review.md).

## Implemented

- `:host:core` contains `ScrcpyVideoSource`, a passive scrcpy **4.1** server adapter, and
  `ScrcpyVideoProtocol`, its independently implemented H.264 socket reader. Reference:
  Genymobile/scrcpy commit `2926c06c5dc3064ae6d8db706f1a98a37cfcf3f0`, especially
  `server/src/main/java/com/genymobile/scrcpy/device/Streamer.java`. No copied code or
  bundled server binary. The caller supplies the server artifact path.
- Every producer has a random 31-bit SCID, its own `/data/local/tmp/tap-video-<scid>.jar`,
  an ephemeral serial-specific forward, and a `tapv-<scid>` process name. It never
  overwrites `scrcpy-server.jar` or removes unrelated forwards. `cleanup=false` prevents
  scrcpy's global cleanup from touching someone else's server artifact.
- Explicit `control=false`, `audio=false`, `power_on=false`; 1024 px, 15 fps, 2 Mbps,
  requested one-second keyframe interval. No attachment, driver commands, app lifecycle,
  input, audio routing, screen wake or reboot.
- The shell reports its PID before `exec`. Cleanup closes the socket, validates the
  producer-specific process name before terminating that PID, waits for that identity to
  disappear, reaps the host child, removes only its forward and deletes its private JAR.
  Blocking reads on a static display can be interrupted. Logs retain a 4096-character tail.
  A bounded PID-report signal is awaited before publishing: a fast socket previously raced
  the stdout drain and could skip remote termination. Cleanup failure is a typed
  `VideoCleanupException`; a manager must gate that serial until its `retry` has succeeded.
- Framing validates H.264 negotiation, explicit session metadata, dimension bounds,
  packet flags and a 1 MiB packet limit before allocating payload storage. Truncated
  data is never published. 4.1 session headers expose encoder resets/rotation.
- `MediaClock` supplies a process-local id and monotonic nanoseconds. Logged command/app
  events now include optional start/end boundaries and this clock id. They bracket the
  already-validated host RPC block (including queue/transport work), not actual device
  input execution. Duration comes from their difference. Older events remain unaligned;
  epoch timestamps must not be used to fabricate these boundaries. Each `VideoSample`
  records full-packet receipt immediately after the protocol read, before publication,
  using the same clock id and monotonic clock, plus a host epoch display timestamp.

## Passive evidence

The owner approved probes on `emulator-5554` (API 34) and `85e49002` (Samsung J8, API 29).
No inputs, APK installs, app changes, screen wake or reboot were performed.

| Check | Emulator | Samsung |
|---|---|---|
| Direct 4.1 framing probe, short launch argv | First packet ~426 ms; 460×1024 H.264; 11 decoded frames | First packet ~1401 ms; 498×1024 H.264; 11 decoded frames |
| Product `ScrcpyVideoSource` passive validation | Pending: emulator stopped before this run; not restarted | Passed: first key frame ~1451 ms, 11 frames decoded; remote process, private forward and JAR absent after stop |

Long launch argument lists caused a Samsung native `ACodec::reconfigEncoder4OtherApps`
stack-protector abort with both 4.1 and 3.3.4. Disabling encoder-constraint checks did not
fix it. The compact 4.1 invocation succeeded; product arguments are bounded below 256
UTF-8 bytes, with a regression assertion. This matches reports such as scrcpy issues
[#2841](https://github.com/Genymobile/scrcpy/issues/2841) and
[#6900](https://github.com/Genymobile/scrcpy/issues/6900), but does not prove an exact
threshold or establish a workaround for every Samsung firmware.

Static screens stop emitting after a short initial burst on both tested devices, even
with scrcpy's repeat-frame request. Video PTS duration is therefore not recording wall
time. Frame receipt is approximate visual context, not a guaranteed before/after capture.

Run only this explicitly opted-in validation:

```sh
ANDROID_HOME=~/Android/Sdk ./gradlew :host:validation:deviceTest \
  --tests '*PassiveVideoTest' -Ptap.passiveVideo=true \
  -Ptap.serials=emulator-5554,85e49002
```

It requires the optional 4.1 server (`TAP_SCRCPY_SERVER`, default
`/usr/share/scrcpy/scrcpy-server`) and host `ffmpeg` for a one-frame decode check. Gradle
builds the suite's APK dependencies but this test installs none. The flag defaults off.

Device-free checks passed: `:host:core:test :host:daemon:test :contracts:protocol:test`,
including framing, bounds, idle-read interruption, namespace cleanup and event-clock
assertions. Python/Studio/watcher bindings were regenerated; proto lint passed.

## Shared pipeline and watcher — implemented

`WatchService.WatchVideo` (`watch.proto`) is an authenticated generic stream; `SharedVideo`
owns one producer per serial and atomically snapshots decoder header/keyframe preroll before
live fan-out. The scrcpy server JAR is daemon configuration (`tap start --scrcpy-server`,
`TAP_SCRCPY_SERVER`); a server of another version is reported as a version mismatch.
Retention: none beyond the current GOP, which a joining reader needs to decode at once
(otherwise it waits up to scrcpy's ~10 s key-frame interval); a GOP over 16 MiB
(`VIDEO_JOIN_BYTES`) is dropped. Decided 2026-10-03: the daemon stays stateless, look-back
is the watcher's (it was a 120 s / 32 MiB window, a second copy of the watcher's history). Limits:
sixteen producers (keyed by serial and `VideoSettings`; video recordings are readers too, see
`DeviceRecording`), eight readers per producer, 128 updates / 4 MiB per reader. Slow readers are
closed (`VideoReaderOverflowException`) without blocking; last-reader exit stops capture.
A failed cleanup is repeated before the next capture on that device. Daemon shutdown interrupts producers within the existing
shutdown budget.

The watcher's back end is one daemon reader per serial however many pages are open. It keeps
its own 120 s / 32 MiB GOP history (sent to each page first), so a page can look back and a
clip is cut server-side by frame seq. Recordings run in the back end (a sink on the feed),
muxed incrementally to MP4 with PyAV without re-encoding; cuts include keyframe preroll.
`steps.json` preserves original PTS/host/action clocks, offsets, actual origin and partial
steps. Static tails are not filled with invented samples; wall recording and media duration
differ. The page decodes with WebCodecs: one decoder for live, an exact-frame seek, and
pts-scheduled playback.

Verification (first cut, 2026-10-02): actual daemon `WatchVideo` passed on API 34 emulator and
API 29 Samsung: two simultaneous readers received the same producer/header/keyframe,
cancellation of one left the other alive, H.264 decoded, and no connection was
created/changed. These were passive reads only. The reworked watcher (2026-10-03) was
verified against a fake daemon streaming real H.264 (unit suites and Playwright: live, seek,
Before/After, clip save, library playback); it has not been re-run against devices.

## Recordings on the shared capture (video and audio) — implemented 2026-12-13

Why: every test keeps a video of each of its devices as proof, often while a watcher shows the
same device. Before this, `StartRecording` always launched a scrcpy child, a second encoder next
to the watcher's, returned after a fixed 500 ms check (the first moment could be missing) and
reported a refused capture only at Stop.

- A video-only `StartRecording` on a daemon with `--scrcpy-server` is a reader of `SharedVideo`
  (`DeviceRecording` → `SharedVideoRecording`). Producers are keyed by serial and
  `VideoSettings` (long edge, fps, bit rate): a recording at the default 1024 px shares the
  watcher's encoder, another size gets its own. Every recording without a configured server
  still uses the `ScrcpyRecorder` child. The producer limit went from 4 to 16.
- Audio (`audio_source`, alone or with video) on such a daemon runs its own scrcpy server launch
  (`ScrcpyAudioSource`: `video=false audio=true audio_codec=opus`, the same launch/connect/cleanup
  and version relaunch as video through `ScrcpyServerSession`; `audio_dup=true` for `playback`).
  Codec id 0 (the device cannot capture that source) or a stream that ends before its `OpusHead`
  config fails Start with nothing left behind. That launch is shared with live listeners and other
  recordings of the same source since `ListenAudio` (`audio-listening.md`).
- The host muxes what it receives into a fragmented MP4 (`Mp4Writer`, written independently:
  `ftyp`/`moov` once every declared track has its configuration, then per track `moof`+`mdat`:
  H.264 one per GOP up to 30 samples, Opus up to 50 packets, 2 MiB pending at most; Opus as an
  `Opus` sample entry with `dOps` built from the `OpusHead`). No decode or re-encode. A file cut short by a killed daemon plays up to its last
  fragment; `finish` writes the held sample and patches the durations. A changed SPS/PPS
  (rotation, encoder reset) is written in-band before the next key frame.
- Start returns once the first frame is in the file (15 s limit, else `FAILED_PRECONDITION` and
  nothing left behind). The joining GOP (decoder preroll, possibly old on a still screen) gets
  no screen time. The timeline follows host receipt, so a still screen lasts as long as it did and
  the file runs until Stop; between two live frames the device PTS delta is used when it agrees
  with receipt within 1 s. A stream lost after the first frame is re-joined (1 s pause) into the
  same file, holding the last frame across the gap; only frames after the last written `seq`
  are taken, and after a re-join only from a key frame (or the next `seq`).
- Audio timing: the first packet is placed at its receipt less its own length; after it packets
  are laid back to back by their TOC duration (RFC 6716 §3.1), because the device's audio PTS
  jitter badly under load (measured deltas of 1 to 4 679 ticks for 960-tick packets). The PTS only
  mark a real pause (gap > 150 ms beyond the previous packet's length), kept up to the next
  packet's receipt. A lost audio stream is relaunched (1 s pause) into the same file, re-anchored
  by receipt no earlier than what is written. With both tracks, Start also waits for the audio's
  config packet.
- Stop stops taking samples at once, ends the video at the stop moment and returns without
  waiting for the audio server's device-side cleanup; the next Start, and the device's release on
  detach, wait for it, so two audio captures never overlap.
- The server JAR may be scrcpy 4.1, 5.0, 5.0.1 or 5.1: their `Streamer`, connection handshake
  and the options Tap passes are unchanged (checked against the upstream diffs v4.1…v5.1). The
  server refuses another client version and names its own; `ScrcpyVideoSource` relaunches once
  with that version and remembers it per server file (path, size, mtime).

Evidence (private API 34 emulator, `Medium_Phone`, host scrcpy 5.0.1 server, heavily loaded
host): with a `WatchVideo` reader open, `start_recording()` returned in 6 ms and the device ran
one `tapv-` process for both; an 11.6 s recording with a 5 s still screen gave an 11.49 s,
136-frame 460×1024 H.264 MP4; stop + streamed download took 0.28 s (the scrcpy child path:
~1.0 s). `max_size=512` ran a second encoder (230×512). With no watcher, start (encoder launch,
4.1 refused, 5.0.1 relaunch, first frame) took 1.1 s, and every `tapv-` process was gone after
the last stop. All files decode with ffmpeg. Unit: `Mp4WriterTest` (including ffprobe of a
finished and of an unfinished file), `DeviceRecordingTest`, `ScrcpyVideoSourceTest` (version
relaunch). Not run: the physical-device matrix, rotation during a recording, several devices
recording at once.

Audio evidence (same emulator and host, `--scrcpy-server` 5.0.1, a 3 s 1 kHz tone injected with
`inject_microphone`): video + `mic` with a watcher open started in 0.69 s with two `tapv-`
processes (the shared video and the audio launch, so one video encoder); stop took 0.09 s
(2.4 s before Stop stopped waiting for the audio cleanup); the MP4 held 86 H.264 frames over
6.93 s for 6.98 s of wall time and 310 Opus packets (48 kHz stereo), all exactly 960 ticks; the
tone measured 2.97 s at −20.4 dB with silence around it. Audio only (`output`): start 0.80 s,
151 packets. Cold video + `output`: start 0.45 s, stop 0.21 s. No `tapv-` process was left, no
relaunch was logged, and ffmpeg found no audio errors (the video preroll's 1-tick DTS warnings
remain). Unit: `Mp4WriterTest` (Opus durations, late audio, audio only, ffmpeg H.264 + libopus
mux decoded), `ScrcpyAudioProtocolTest`, `DeviceRecordingTest` (combined start, refused audio,
relaunch, jittery PTS, pause, fast stop, cleanup before the next start).

## Still to verify / separate scope

- Simultaneous owner recording, encoding CPU and owner command timings under load;
  rotation and prolonged disconnect/recovery. Passive checks do not establish these.
- Native-image runtime smoke with video (reflection messages are registered and tested).
- Owner-enabled exact screenshot tracing remains separate. The watcher never enables it.
