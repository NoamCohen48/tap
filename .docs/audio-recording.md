# Device media recording — scrcpy research, verification and capability audit

Date: 2026-09-29. Research and implementation record. The owner chose a **scrcpy trial** first and subsequently approved testing. Other agents share the devices: any future device run must respect Tap's per-serial lock. This is device *media* recording, not the Tap Studio action recorder (`recorder.md`), the daemon event log, or the deferred live screen-video stream (`screen-streaming.md`).

Update 2026-12-13: on a daemon with `--scrcpy-server` no recording uses the scrcpy child described here any more. Video joins the shared capture, audio runs its own scrcpy server launch, the host muxes both into one MP4 (H.264 + Opus), and Start waits for the first frame and the audio's config packet (`shared-video.md`, "Recordings on the shared capture"). The child stays the path without a configured server.

## What is being captured

- **Output**: the device's playback, not the host machine's sound. scrcpy's default `output` forwards remote-submix audio and stops local playback on the phone while recording. This is a significant observable side effect; make the choice explicit.
- **Playback with duplication**: scrcpy's `playback` source on Android 13+ can retain local sound (`--audio-dup`); apps can opt out, so silence does not prove the AUT was silent.
- **Mic**: the device's microphone, a different input source, with privacy implications. Neither pathway promises voice-call recording.

## Android constraints

The public `AudioPlaybackCapture` API exists from Android 10 (API 29). A conventional recording APK needs `RECORD_AUDIO`, a user-approved MediaProjection token, and the same Android user/profile as the producing app. Only `USAGE_MEDIA`, `USAGE_GAME`, and `USAGE_UNKNOWN` playback can be captured, and the producing app/player must allow it. Effective capture policy is the most restrictive of manifest, AudioManager, and player settings. A MediaProjection can be stopped by the user/system; handle its callback rather than saving silence. Apps targeting Android 14+ must declare and use the mediaProjection foreground-service type and request fresh consent for each projection session.

`MediaRecorder.AudioSource.REMOTE_SUBMIX` requires `CAPTURE_AUDIO_OUTPUT`, reserved for system components: simply adding it to Tap's installed driver does not work. `adb shell screenrecord` writes video without audio. Scrcpy's shell-launched server is *not* an ordinary third-party APK; do not assume its audio access transfers to Tap's driver.

Sources: [Android playback capture](https://developer.android.com/media/platform/av-capture), [MediaProjection](https://developer.android.com/media/grow/media-projection), [REMOTE_SUBMIX](https://developer.android.com/reference/android/media/MediaRecorder.AudioSource#REMOTE_SUBMIX), [adb screenrecord limitations](https://developer.android.com/tools/adb).

## How scrcpy records (pinned source)

scrcpy v3.3.4, commit [`fb6381f5b9bb96f3fa823d899f4c32de2ec84ab3`](https://github.com/Genymobile/scrcpy/tree/fb6381f5b9bb96f3fa823d899f4c32de2ec84ab3) (Apache-2.0), is the reference for this trial; no source code is copied.

The host client pushes a server JAR to the device and runs it with `app_process` under the Android `shell` UID. Host and device communicate over ADB tunnels; audio, video, and controls use separate sockets. On-device `AudioRecord` obtains samples; `MediaCodec` encodes them (Opus by default); timestamped packets go to the host, where the client muxes/writes the recording. `--record` saves the encoded stream, rather than recording the host's speaker output. `--no-video --no-control --no-playback --record=file.opus` makes an audio-only artifact without opening a mirror/player. `--require-audio` makes lack of audio a failure rather than silently continuing without it. Select the serial with `-s` (never use an unscoped ADB operation).

The default `output` source is `REMOTE_SUBMIX`: it forwards the full eligible output but mutes local playback. The optional `playback` source uses reflected hidden AudioPolicy/AudioMix methods, requires Android 13+, can duplicate local playback with `--audio-dup`, and respects app opt-outs. `mic` uses `AudioRecord(MIC)`. scrcpy documents audio support from Android 11: on Android 11 an unlocked device and a transient shell-owned foreground activity are required to start capture; Android 12+ normally works directly. Android 10 and earlier are unsupported by scrcpy audio even though the *public* playback-capture API exists on Android 10. Device encoders may lack Opus; AAC is a fallback.

Sources: [audio](https://github.com/Genymobile/scrcpy/blob/fb6381f5b9bb96f3fa823d899f4c32de2ec84ab3/doc/audio.md), [recording](https://github.com/Genymobile/scrcpy/blob/fb6381f5b9bb96f3fa823d899f4c32de2ec84ab3/doc/recording.md), [architecture](https://github.com/Genymobile/scrcpy/blob/fb6381f5b9bb96f3fa823d899f4c32de2ec84ab3/doc/develop.md), [direct capture/Android 11 workaround](https://github.com/Genymobile/scrcpy/blob/fb6381f5b9bb96f3fa823d899f4c32de2ec84ab3/server/src/main/java/com/genymobile/scrcpy/audio/AudioDirectCapture.java), [Android 13 playback implementation](https://github.com/Genymobile/scrcpy/blob/fb6381f5b9bb96f3fa823d899f4c32de2ec84ab3/server/src/main/java/com/genymobile/scrcpy/audio/AudioPlaybackCapture.java).

## Options

| Option | Benefits | Costs / boundary |
|---|---|---|
| **Host-managed scrcpy** (trial chosen) | Existing audio-only recording, hardware encoding, no Tap driver hot-path work; Android 11+ output and microphone, Android 13+ playback duplication | External executable + server artifact, extra child/device process and ADB tunnel; exact serial, ownership, termination, time/size limits, security and license/distribution must be designed. API 29 cannot use scrcpy audio. |
| Separate Tap capture APK, public AudioPlaybackCapture | Android 10+ and UID-specific playback filtering; no hidden Android APIs | Consent UI, RECORD_AUDIO, foreground service, app opt-out/usage limits, custom codec/transport and cleanup. |
| Own shell-side capture server | Fully integrated transport/encoding | Large implementation/maintenance cost, hidden API/OEM exposure; not equivalent to adding code to the ordinary driver APK. |
| AUT-owned test hook | Can record app-owned audio precisely | App cooperation required; not generic device audio, contrary to Tap's no-AUT-changes path. |

## Manual feasibility trial (historical)

Before the daemon API existed, an opt-in validation script invoked scrcpy with an explicit
serial, `--no-video --no-control --no-playback --require-audio --audio-source=output`, a
fixed `--time-limit` and an Opus `--record` path. The trial wrapper acquired the emulator's
Tap serial lock non-blockingly before running the script. That script was **removed** once
product integration passed: it invoked scrcpy/ADB outside `:host:core`, and leaving an
unlocked alternate recording route would invite cross-agent device contention. Use the
attached-device client API instead.

### Approved emulator smoke (2026-09-29)

The owner approved testing. On emulator-5554 (API 34) the serial lock was acquired non-blockingly with `fcntl.lockf` (the same POSIX byte-range mechanism as Java `FileChannel.tryLock`), then the trial ran for 5 seconds with `output`. Installed scrcpy was **4.1**, not the pinned research revision 3.3.4; compatibility with v3.3.4 has not been measured. scrcpy initialized audio, reached its time limit and completed an Opus file. `ffprobe` read Opus, 48 kHz, stereo, duration 4.29 s. The stream had decoded samples but was digital silence (ffmpeg volumedetect max/mean −91 dB); **this proves capture/encoding/file finalization on a quiet device, not audible AUT playback capture**. Artifact: `tap-artifacts/audio-trial-output.opus` in this worktree (ignored by Git). No Samsung run or device-suite run. Only the emulator was touched; the lock was released afterwards.

### Controlled playback smoke (same emulator, 2026-09-29)

After the owner suggested playing a song, a local 8-second **generated WAV** was used instead: it alternates 440, 660, 880 and 523 Hz once per second, avoiding external music/copyright and making the recorded signal identifiable. With the emulator's Tap lock held, it was pushed serial-specifically to `/sdcard/Download`, indexed by MediaStore, and opened by the installed YouTube Music audio-preview activity through an `ACTION_VIEW` content URI while the `output` source recorded. A back key was sent afterwards; the WAV was removed and the directory rescanned. `scrcpy 4.1` completed `tap-artifacts/audio-trial-tone.opus` (Opus 48 kHz stereo, 12.85 s, 95,606 bytes). Decoding shows nonzero signal (peak −41.5 dBFS); a Goertzel check of successive seconds identifies the expected **440 → 660 → 880 → 523 → 440 Hz** progression. Thus device playback *really was captured*, not just a silent container. There were several seconds of startup silence because the player took ~4.3 s to launch. No app APK was modified or installed. The fixture activity was initially foreground; the probe launched a media activity temporarily, so even a serial-locked manual trial can disturb another agent that bypasses Tap's lock.

The `ffmpeg` PCM-decoding check emitted one non-monotonic DTS warning near 6 s; decoded signal was intact, but timestamps should be assessed before declaring artifact quality sufficient for production.

The manual trial alone validated feasibility. Product integration and its device evidence are recorded below.

## Product integration (this branch)

*Superseded API, kept as history:* the first cut exposed `DeviceService.StartAudioRecording`
and `StopAudioRecording`; before merge they were folded into `StartRecording(video=false, …)`
(see "Review and hardening" below). The first cut ran a
single external scrcpy process per attached device, a 60-second limit and ≤3 MiB returned
Opus artifact. Kotlin and Python clients offer matching start/stop calls. This requires a
host-installed scrcpy binary; it is **not bundled** in the daemon or its native image. Each
recording's temporary file and log live under `<state-dir>/recordings/` and are removed on
stop/detach; the audio child is terminated before the device lock is released. This is a
bounded first product version, not the future long-running streaming/video pipeline.

### Product verification

- Device-free: `:host:core:test :host:daemon:test :contracts:protocol:test :clients:kotlin:sdk:test` passed, including recorder fake-process tests, owner/client checks and native-image metadata coverage; Python/agent unit tests: 122 passed; generated stubs checked.
- JVM daemon + Python client, emulator-5554 (API 34): attached fixture, started `output` capture, opened an 8-second generated WAV through MediaStore, stopped capture and checked its SHA-256. `tap-artifacts/audio-api-tone.opus` contains the expected 440 → 660 → 880 → 523 Hz repeating sequence. The uploaded WAV was removed and the daemon stopped.
- Native daemon: `nativeCompile` succeeded and a native-image device smoke started and stopped audio, returning an Opus artifact. Another native smoke detached during recording: no scrcpy process or temporary recording remained. The native build consumed too many cores; `host/daemon/build.gradle.kts` now limits native-image parallelism to two, and the owner's `~/.gradle/gradle.properties` limits Gradle workers to two. No further unbounded build is needed.
- Not tested on the API 29 Samsung: the product refuses unsupported API levels before launching scrcpy. `playback` duplication and `mic` have unit/argument coverage but no device-family validation yet.

## Opt-in video artifact extension (this branch, follow-up)

The same `ScrcpyRecorder` now owns audio-only, video-only and combined tracks. The new
`StartRecording` / `StopRecording` RPC pair adds MP4 for silent H.264 video and Matroska
for H.264 + Opus; the original audio RPCs were thin adapters over the same one-child
slot until they were removed before merge. Video is bounded to 1024 px, 15 fps and 2 Mbps, up to 30 seconds/16 MiB;
audio-only remains up to 60 seconds/3 MiB. Video-only does not require the Android 11 audio path and works on
Android 10. A second Start (audio or video) fails instead of spawning another scrcpy
instance. Every Stop returns a checksummed, bounded file; there is no implicit capture.

This is **file recording only**. It does not implement Studio's low-latency `ScreenStream`
or change its paired screenshot+snapshot overlay decision (`screen-streaming.md`).
Video frames are variable-rate: on the API 34 emulator a static display produced a ~1.1 s
MP4 after a 3 s capture because the encoder emitted no further frames. That file remains a
valid video of the unchanged screen but **its duration does not necessarily equal wall time**.
Combined media, which includes continuous audio samples, preserved the 12.6 s **container**
timeline in the test below, but its last video packet ended around 11.75 s. Do not use a
video-only file's duration as a timer assertion.

### Deferred: start readiness and video duration (tested, no fix)

A controlled native-daemon/API 34 run isolated two issues, not just a missing final frame:

| Scenario | Start RPC | Time from Start return to Stop call | Video timeline | Finding |
|---|---:|---:|---:|---|
| Unchanged fixture screen | 0.503 s | 6.00 s | 11 packets, PTS 0–1.0 s, MP4 duration 1.1 s | No frame marks the remaining static period. |
| Home at +2 s, fixture relaunched at +4.07 s | 0.508 s | 6.27 s | 51 packets, MP4 duration 5.587 s | An internal 1.158 s gap **is preserved** in packet timestamps; end time still differs. |
| Stop at +0.1 s | 0.505 s | 0.10 s | No usable file | Stop fails with `FAILED_PRECONDITION`: Start returned before scrcpy was ready. |

A separate probe saw the empty MP4 appear ~0.6 s **after** Start returned and a 48-byte
header at ~1 s; file existence or `process.isAlive` is not a readiness signal. First video
PTS is rebased to zero, so the clip does not account for startup latency either. scrcpy
[pins an encoder repeat-frame request of 100 ms](https://github.com/Genymobile/scrcpy/blob/fb6381f5b9bb96f3fa823d899f4c32de2ec84ab3/server/src/main/java/com/genymobile/scrcpy/video/SurfaceEncoder.java),
but the tested emulator ceased emitting frames on a static screen. The combined MKV's
continuous audio keeps its container duration longer than its video stream.

The owner chose **not to fix this now**. A robust fix needs a real media-ready condition
(never a larger fixed sleep), defined semantics for short Stop calls, and a bounded final-
frame hold/remux or transcode to cover the video tail. `ffmpeg`'s `tpad=stop_mode=clone`
produced a 3.0 s file from the prior 1.1 s MP4 in a local, two-thread trial, but would add
an executable dependency, CPU/disk work, output-size checks and cleanup. Neither padding
alone nor editing container duration solves the early-Stop case. No product source was
changed by this investigation; the Tap daemon was stopped afterward.

### Video extension verification

- JVM: protocol golden, host core/daemon and Kotlin SDK unit suites passed after extending
  the recorder and wire contract; Python/agent unit suites passed (124), stub drift clean.
- JVM daemon + Python client, emulator-5554: video-only MP4 96,884 bytes, H.264 stream;
  combined MKV 984,431 bytes, H.264 + Opus streams with measured nonzero audio (peak
  −41.1 dBFS). Second simultaneous audio start was rejected. Only the attached emulator
  was used, the uploaded generated WAV was removed, and the daemon stopped afterward.
  Capture used a temporarily foregrounded media preview; no Samsung run.
- Native-image rebuilt with `--parallelism=2` (builder confirmed 2/12 threads), then the
  native daemon returned a valid H.264 MP4 from the API 34 emulator (460×1024 frame,
  54,071 bytes). Its server was stopped and no recording process/file remained under the
  daemon state dir.

## Review and hardening before merge (2026-10-01)

A code review of the branch (`main...feat/audio-recording`) found two defects; the branch was
then rebased onto `main` (0.0.2 + Tap Studio) and hardened.

- **Detach budget (fixed outside shutdown).** `closeAttachedDevice` ran `recording.close()`
  unbounded and gave the driver close only the *remaining* budget. A scrcpy child slow to honour
  SIGTERM (reap = SIGTERM, ≤5 s, SIGKILL, ≤2 s, plus the recorder mutex) therefore made the
  driver close get ~1 ms and reported a healthy session as `SESSION_CLEANUP_TIMEOUT` /
  `AUDIO_CLEANUP_TIMEOUT`. Detach, owner loss and idle reaping now stop scrcpy first (it always
  ends: SIGKILL) and then give the driver close its **full** bound, so a slow scrcpy only makes
  detach slower, never quarantines the session. Regression test:
  `TapDaemonLifecycleTest` "a slow scrcpy stop on detach leaves the driver close its full
  budget" (fails with `AUDIO_CLEANUP_TIMEOUT` without the fix).
- **Deferred: the same overrun during daemon shutdown.** `TapDaemon.close` keeps one shared
  budget, so there a stuck scrcpy can still overrun the advertised hook budget and starve that
  device's driver close. The owner chose to leave it: it needs scrcpy to ignore SIGTERM at the
  moment of shutdown, and the next attach already recovers a non-terminal journal. Planned fix
  if it is ever seen: in shutdown mode run `recording.close()` on `cleanupScope` under
  `withTimeoutOrNull` with a capped share of the device budget; on timeout return
  `RECORDING_CLEANUP_TIMEOUT` and launch the driver close *after* scrcpy ends (the lease must
  not release while scrcpy still records), off the shutdown clock — the same fallback
  `DeviceCleanup.launchDetached` already uses. Cost ≈ 20 lines plus a slow-recorder test using the
  `DaemonDeps.scrcpyLaunch` seam that now exists.
- **Known: start failures surface at Stop.** Start returns after a fixed 500 ms check, while
  scrcpy usually needs longer to push its server and open the stream. A capture the device
  refuses (`--require-audio`, capture policy, unauthorized device) therefore fails at
  `StopRecording` ("scrcpy exited N"), not at Start. Same root cause as the deferred start
  readiness above; documented in `server-api.md` and the user guide, fixed together with it.

Hardening in the same change:

- **One API.** `StartAudioRecording` / `StopAudioRecording` (and the clients'
  `startAudioRecording` / `AudioRecording`) were removed before any release; audio only is
  `StartRecording(video=false, audio_source=…)`, returning an Opus `Recording`. Nothing shipped
  them, so this is not a breaking change.
- **scrcpy uses Tap's ADB.** scrcpy resolves `adb` from `ADB` or `PATH`; a different adb than
  the daemon's `--adb` / `TAP_ADB` would restart the shared adb server and drop every device.
  The child now runs with `ADB=<daemon adb>`.
- **Configurable executable.** `tap start|serve --scrcpy PATH` (or `TAP_SCRCPY`), default
  `scrcpy` on `PATH` — the explicit override the bundling discussion asked for. A missing
  executable fails Start with the OS reason (`Cannot run program …`) and leaves no temp files.
- The changelog entry moved out of the released 0.0.2 section into *Unreleased*.

## Post-merge device smoke and the quiet `output` finding (2026-10-01)

Merged daemon (JVM dist, own state dir) + Python client on emulator-5554 (API 34, scrcpy 4.1),
holding the shared `~/.tap/sessions` lock for the run because another agent's daemon was using
the emulator. Passed: video-only MP4 (H.264); video + audio Matroska (H.264 + Opus); `playback`
audio with the played 440 → 660 → 880 → 523 Hz sequence at −17.6 dB peak; `mic` Opus (silent:
the emulator has no microphone input); scrcpy launched with `ADB=adb`; a second Start rejected;
detach mid-recording clean in 1.2 s with no scrcpy child or temp file left. The static-screen
video was 1.1 s again (the deferred duration issue above).

`output` recordings first looked silent (−50 dB peak). They are not: they contain the full tone
sequence, attenuated by the **media volume of the remote-submix route**. While an `output`
capture runs, the audio policy routes `STRATEGY_MEDIA` to `AUDIO_DEVICE_OUT_REMOTE_SUBMIX @0`
(the player reported `deviceId` 130 = "Remote Submix Out", output thread active), and
`STREAM_MUSIC` has a separate index for that device (`8000 (remote_submix): 5` of 15 here). The
−18 dBFS test tone at index 5 (≈ −32 dB on the default media curve) gives the measured −50 dB.
Raising the remote-submix index to 15 with volume keys *during* an `output` capture produced
−17.8 dB; the indexes were restored to 5. Raw `scrcpy --audio-source=output` gives the same
result, so this is Android behaviour, not Tap. `playback` (AudioPlaybackCapture) is pre-volume
and unaffected. The pi-era "output works" evidence used a louder setting. Documented in the
guide and `server-api.md`; Tap does not change device volume (the driver assumes nothing).

 (research only; no new feature approved)

Reviewed the [v3.3.4 pinned reference](https://github.com/Genymobile/scrcpy/tree/fb6381f5b9bb96f3fa823d899f4c32de2ec84ab3) rather than a moving branch. The installed 4.1 executable was used for the above device tests, **not** as the contract for new features. This is a selection of relevant capabilities, not permission to add scrcpy's entire CLI to Tap.

| scrcpy capability | Tap fit / decision | Evidence and boundary |
|---|---|---|
| `--no-power-on` | **Next small hardening candidate:** avoid waking a locked/asleep device merely because a caller starts recording. Currently Tap supplies `--no-control --no-playback --no-window`, but not this flag. Check behavior on an asleep device before changing it. | [Device power behavior](https://github.com/Genymobile/scrcpy/blob/fb6381f5b9bb96f3fa823d899f4c32de2ec84ab3/doc/device.md#power-on-on-start). Do not enable `--stay-awake`, `--show-touches`, `--turn-screen-off` or `--power-off-on-close` by default: they change device state, and `--show-touches` documents **physical** touches only, not Tap-injected input. |
| Encoded video stream, independent of playback window | **Most useful new product feature if Studio's ~2.3 paired frames/s are inadequate:** daemon-owned low-latency ScreenStream for motion. Requires an owned stream of codec config/frames, per-device sharing with file recording, bounded backpressure and cleanup; the CLI's `--record` is a file muxer, **not** a streaming RPC. Keep screenshot+accessibility snapshots for overlay/clicks. | [Video](https://github.com/Genymobile/scrcpy/blob/fb6381f5b9bb96f3fa823d899f4c32de2ec84ab3/doc/video.md#no-playback), [architecture](https://github.com/Genymobile/scrcpy/blob/fb6381f5b9bb96f3fa823d899f4c32de2ec84ab3/doc/develop.md), `screen-streaming.md`. Starting a competing scrcpy process while recording is not the design. |
| Codec, encoder, frame cap, bitrate, crop and recording orientation | **Useful narrow compatibility/evidence knobs** when an encoder fails, a landscape capture is awkward, or artifacts exceed budget; default remains H.264, 1024 px, 15 fps and 2 Mbps. Validate formats, rotation and size on devices rather than forwarding arbitrary `--video-codec-options` from clients. | [Video configuration/rotation](https://github.com/Genymobile/scrcpy/blob/fb6381f5b9bb96f3fa823d899f4c32de2ec84ab3/doc/video.md#codec). `--max-fps` is a cap, **not** a constant-frame-rate/timing fix. |
| Per-display `--display-id`, `--new-display` | **Niche, defer.** A secondary display capture might aid multi-display apps, but Tap's screenshot, node bounds, selector/window scope, actions and ownership would all need to refer to the *same* display. A virtual display may be empty and is destroyed on exit; it is not a shortcut to concurrent device leases. | [Display selection](https://github.com/Genymobile/scrcpy/blob/fb6381f5b9bb96f3fa823d899f4c32de2ec84ab3/doc/video.md#display), [virtual display](https://github.com/Genymobile/scrcpy/blob/fb6381f5b9bb96f3fa823d899f4c32de2ec84ab3/doc/virtual_display.md). |
| `--video-source=camera`, camera selection | **Only if camera hardware diagnostics become a requirement.** API 31+ camera video can be saved, optionally with mic, but it depicts the *camera feed*, not the AUT's camera preview. Concurrent camera use may compete with the AUT and the mic raises privacy concerns. | [Camera](https://github.com/Genymobile/scrcpy/blob/fb6381f5b9bb96f3fa823d899f4c32de2ec84ab3/doc/camera.md). Not a general solution for camera app tests. |
| Audio formats/sources, muxing, timed recording | **Already used where relevant** (Opus, `output`/`playback`/`mic`, one muxed video+audio file, `--time-limit`). AAC/FLAC could be opt-in for player compatibility/lossless evidence if requested, but would require matching artifact/size contracts; changing the codec does not fix screen-video timestamps. | [Audio](https://github.com/Genymobile/scrcpy/blob/fb6381f5b9bb96f3fa823d899f4c32de2ec84ab3/doc/audio.md), [recording formats](https://github.com/Genymobile/scrcpy/blob/fb6381f5b9bb96f3fa823d899f4c32de2ec84ab3/doc/recording.md). |
| HID controls, gestures, clipboard sync, file drop/app install, gamepad | **Do not route Tap actions through these.** They are scrcpy's human input surface; bypass Tap's exact-one selector precondition, driver generation/command lane and event log. Clipboard sync could leak sensitive host/device data; keeping `--no-control` is intentional. | [Control and clipboard warning](https://github.com/Genymobile/scrcpy/blob/fb6381f5b9bb96f3fa823d899f4c32de2ec84ab3/doc/control.md). |
| V4L2 loopback, OTG, remote ADB tunnel | **No current testing benefit.** Linux webcam loopback needs a kernel module, OTG changes the transport/input model, and exposing an ADB server remotely is unencrypted; none is a shortcut to Tap's authenticated daemon stream or serial-specific lease. | [V4L2](https://github.com/Genymobile/scrcpy/blob/fb6381f5b9bb96f3fa823d899f4c32de2ec84ab3/doc/v4l2.md), [tunnels warning](https://github.com/Genymobile/scrcpy/blob/fb6381f5b9bb96f3fa823d899f4c32de2ec84ab3/doc/tunnels.md). |

Priority if revisited: (1) prevent unexpected power-on after a device test, with a regression check; (2) measure a Studio motion-stream spike only if paired frames fall short; (3) consider narrow encoder/orientation overrides after specific failures. **None** is part of this documentation-only change. Automatic rotating failure video and reliable duration/start readiness remain separate deferred work; scrcpy supplies neither as a ready-made Tap feature.

## Longer-term direction and limits

Clients never invoke ADB or scrcpy; capture belongs to the attached device and its owning connection. The host starts scrcpy only on request, keeps the recording file temporary, returns a bounded Opus/MP4/MKV artifact on Stop, and tears down scrcpy on detach and connection loss. This is independent of Tap's one-command driver executor. A future long-running pipeline would need streamed delivery, disk quotas, automatic failure-artifact policy, and AV synchronization rather than these short bounded unary artifacts. A sudden daemon `SIGKILL` can leave an external scrcpy child running until it is killed or the device disconnects (it has a `--time-limit` only when a duration was given; see "Audio only without a duration limit" below); the session lock is then OS-released, so crash recovery of that child remains a follow-up. This work does not alter Tap Studio's `screen-streaming.md` decision.

## Audio only without a duration limit, and recording while injecting (2026-12)

Decision: audio only records until stopped, like video. The 60 s default and cap (daemon
argument check, `DeviceRecording.AUDIO_ONLY_SECONDS`, `ScrcpyRecorder.MAX_AUDIO_SECONDS`, the
Python/Kotlin/tap-agent checks and the Python/Kotlin default `max_seconds = 60`) and the 3 MiB
audio-only file check in `ScrcpyRecorder.finish` are gone. They came from the first cut, which
returned audio in one unary reply and bounded an orphaned scrcpy child with `--time-limit`; the
clients have since moved to `StopRecordingStream` and video has run until stopped for a long
time, so the audio-only cap only made long voice tests impossible.

- The unary `StopRecording` keeps its 16 MiB bound for every format (`ScrcpyRecorder.
  checkUnarySize`); an oversize file now fails with a message naming `StopRecordingStream`
  instead of "requires streaming download".
- scrcpy child fallback: `--time-limit` is passed only for an explicit duration. The cost is
  the one already accepted for video: a scrcpy child orphaned by a daemon `SIGKILL` runs until it
  is killed or the device disconnects (crash recovery of that child stays a follow-up). Detach,
  owner loss and orderly shutdown still stop it before the device lock is released.
- Recording and `InjectMicrophone` run together in either order: the recording slot
  (`DeviceRecording`'s mutex, the scrcpy child or the host recording) and the injection
  (`DeviceSession.microphoneMutex`, the helper's lock file) share no lock, and neither is the
  driver's one-command slot. Detach stops both.
- The rule for `mic` while injecting is the injector's own rule, made explicit rather than added
  as an option: scrcpy's `mic` source opens `AudioRecord` with `MediaRecorder.AudioSource.MIC`
  ([AudioSource.java](https://github.com/Genymobile/scrcpy/blob/fb6381f5b9bb96f3fa823d899f4c32de2ec84ab3/server/src/main/java/com/genymobile/scrcpy/audio/AudioSource.java)),
  and the injection's policy matches recordings by capture preset with no uid rule, so a `mic`
  recording hears the injected audio while an injection with `MICROPHONE_PRESET_MIC` runs and
  the real microphone otherwise. A test chooses by the injection's preset: `MIC` to record what
  an app heard, the app's own preset (for example `VOICE_RECOGNITION`) to keep the room on the
  recording. `output` (remote submix address `0`) and `playback` (playback capture) record device
  playback and do not touch the injector's own submix. A separate recording source for the
  unprocessed microphone (scrcpy's `mic-unprocessed`) was considered and left out: it adds a
  surface to every client for a choice the preset already gives.
- Verified device-free: `DeviceRecordingTest` (a 62 s audio-only host recording is kept whole),
  `ScrcpyRecorderTest` (no default `--time-limit` for audio only, a 17 MiB Opus file streams, the
  unary limit names `StopRecordingStream`), `MicrophoneInjectionServiceTest` (a `mic` recording
  and an injection in either order, both stopped by detach, no `--time-limit`), and the Python,
  Kotlin and tap-agent argument tests. On the API 34 emulator (2026-12-22): a `mic` recording
  heard two injected tones in order, and nothing while an app on screen recorded at the same time
  (`.docs/audio-listening.md`). Not yet on a device: `output` while injecting.
- That run also showed sound up to 7 s behind the picture: the file's time 0 was the first video
  frame, but audio was placed from the start call, so a slow first frame shifted it. Audio is
  now placed from the first frame, and what came before it is left out. Measured after the fix, a
  tone and the app that plays it lined up within the app's own start.


## Recording on the shared audio capture (2026-12)

With `--scrcpy-server` the recording's audio is now a reader of the daemon's shared audio
capture (`SharedAudio`) instead of its own `ScrcpyAudioSource` launch, so a recording and live
listeners (`ListenAudio`) of the same source cost one scrcpy audio server. The recording is a
lossless reader: the capture waits for it rather than dropping packets, as before, while
listeners drop and count. A recording's relaunch after a failed stream re-joins the shared
capture. Stop still returns without waiting for the device cleanup when listeners remain;
when the recording was the last reader it waits for the cleanup it started, so the next Start
and detach find the device free. See `.docs/audio-listening.md`.

## Named recordings, one source enum and the audio level (2026-12)

- **Several at once.** An attachment has up to 4 recordings, told apart by `name`
  (`DeviceRecordings` over `DeviceRecording`). tap-agent's `listen start` is a recording of its own
  name, so it does not take the slot of `media-record`, and a test can record video for its
  whole length and one step's audio inside it. They share captures, so a second one of the same
  size and source costs the device nothing. With the scrcpy executable each is its own child.
- **`AudioSource` replaces the source strings**, shared with `ListenAudio`, and gains `AUTO`.
  `max_seconds` became `max_duration_ms`: tests ask for 1.5 s.
- **`audio_level`.** The daemon also decodes the Opus it muxes and reports peak and RMS dBFS on
  Stop, so "was there any sound" needs no decoder in a client. Absent from scrcpy-executable
  recordings, which the daemon does not parse.
- **Failure reasons** `RECORDING_ACTIVE`, `RECORDING` and `UNSUPPORTED_API` replace the general
  precondition reason.
- Clients: `record(path, …)` is a block that saves on every exit; `stop_recording(to=…)` returns
  the `RecordingInfo`, so the separate `stop_recording_with_info` is gone. The async Python client
  has all of it.
