# Live device audio — decision record

Status: implemented (`ListenAudio`), verified device-free; not yet run on a device.

## What it is

`DeviceService.ListenAudio` streams an attached device's audio to its owner while the
caller reads: `AUTO`, `OUTPUT`, `PLAYBACK` or `MIC`, the same sources and meanings as an audio
recording (`.docs/audio-recording.md`), as PCM or as the capture's Opus packets. There is no
duration limit unless the caller sets one. The clients wrap it as `device.listen_audio(source)` and
`device.hear(seconds=…)` (Python, sync and async), `device.listenAudio(source) { … }` and
`device.hear(…)` (Kotlin); tap-agent's `listen --for`, `listen start` / `listen stop` and MCP
`listen_audio` are named audio-only recordings, so they outlive one command.

## Decisions

- **One capture per device and source, shared.** `SharedAudio` (daemon) is the audio
  counterpart of `SharedVideo`: listeners and the attachment's recording of the same source
  read one scrcpy audio-only server launch (`ScrcpyAudioSource`). A recording no longer runs
  its own launch. The last reader leaving stops the capture; a reader arriving while it stops
  waits for the device cleanup and starts a new one, so a device never runs two scrcpy audio
  servers for one source (the second would fail on the device's submix/`AudioRecord`).
- **Listeners are lossy, recordings lossless.** Each reader has a 250-packet queue (about 5 s
  of 20 ms Opus packets). A listener that falls behind loses the packets that do not fit; the
  next packet it receives carries the count in `dropped_before`, and `seq` counts dropped
  packets, so a client sees each gap. A recording waits instead (`send`, outside the lock), so a
  file never has a hole a slow disk made. Nothing buffers without bound, and a slow listener
  never slows the capture, other listeners or a recording. The gRPC stream itself is
  `RENDEZVOUS`-buffered, so a slow network reader backs up into its own queue and is counted
  there.
- **PCM is decoded in the daemon.** A test wants samples (is it silent, what did it say), and no
  client should need an Opus library for that. With `pcm` set the daemon decodes with Concentus (a
  pure Java Opus port, so it is in the native image too) to 8, 12, 16, 24 or 48 kHz, mono or
  stereo: the rates Opus decodes to directly, so nothing resamples. PCM is the SDK default, Opus
  is `encoding="opus"`. The level helpers (peak, RMS, `is_silent`) are arithmetic on that PCM.
- **Source `AUTO` is the default** in the SDKs and tap-agent: `PLAYBACK` where it exists, as it
  does not mute the device, `OUTPUT` on Android 11 and 12. The header names the choice.
- **A server-side duration.** Silence can mean no packets, so a client that counts audio cannot
  end "listen for 5 s" on time; `max_duration_ms` ends the stream by the clock.
- **Opus is raw packets, not a container.** The header carries `OpusHead` (RFC 7845); each packet
  is one Opus packet with the device's `pts_us` and the host receipt time. Clients build Ogg
  (`OggOpusWriter` in the Python SDK, its counterpart in Kotlin: one packet per page, granule = cumulative 48 kHz samples, EOS
  on the last page; a gap the stream reported is filled with 20 ms TOC-only packets that
  decoders conceal, at most 10 minutes per gap). A server-side container would have tied the
  stream to one consumer.
- **Same clock as history and recordings.** `received_monotonic_ns` is `MediaClock` (the clock
  id is in the header), the clock of history entries, device-log lines and recording
  timelines, so a test can line up a sound with a step or a log line. `received_epoch_ms` is
  for display only.
- **Detach ends a listener with `NOT_FOUND`**, like any call on a detached attachment; a capture
  failure ends every listener with `UNAVAILABLE` / `AUDIO_CAPTURE` and a client listens again (a new
  `stream_id`). There is no silent relaunch of a listener's stream, unlike a recording, which
  re-joins into the same file: a listener sees the end and decides.
- **Not in the event log.** Like `WatchVideo` it is a read, not an action; the recording or
  injection it accompanies is logged.
- **Watcher / Studio playback: not done.** Playing Opus in the browser needs either WebCodecs
  `AudioDecoder` (not in every browser the watcher supports) or an Ogg/WebM MSE path with its
  own buffering and clock handling; neither page has an audio pipeline today. Not cheap, so
  left for later (`.docs/feature-todo.md`).

## API levels

Live capture uses the scrcpy audio server, so it has scrcpy's limits (scrcpy commit
[`fb6381f5`](https://github.com/Genymobile/scrcpy/tree/fb6381f5b9bb96f3fa823d899f4c32de2ec84ab3)):

| API | `output` | `mic` | `playback` |
|---|---|---|---|
| 29 (Android 10) | unsupported | unsupported | unsupported |
| 30 (Android 11) | supported, screen unlocked at start | same | unsupported |
| 31–32 | supported | supported | unsupported |
| 33+ | supported | supported | supported (apps can opt out) |

- **API 29.** scrcpy refuses audio below Android 11 before capturing
  (`AudioDirectCapture.checkCompatibility`: `SDK_INT < API_30_ANDROID_11` → "Audio disabled: it is
  not supported before Android 11",
  [source](https://github.com/Genymobile/scrcpy/blob/fb6381f5b9bb96f3fa823d899f4c32de2ec84ab3/server/src/main/java/com/genymobile/scrcpy/audio/AudioDirectCapture.java));
  its [audio doc](https://github.com/Genymobile/scrcpy/blob/fb6381f5b9bb96f3fa823d899f4c32de2ec84ab3/doc/audio.md)
  says audio "cannot be captured" on Android 10 and gives no reason. Tap reports
  `CAPABILITY_LISTEN_AUDIO_*` unsupported with reason `REQUIRES_API` (minimum 30) and refuses before launching
  anything. The one documented path on API 29 is the public `AudioPlaybackCapture` API, which
  needs an app with `RECORD_AUDIO`, a user-approved `MediaProjection` (a consent dialog per
  session) and a foreground service, and captures only playback that apps allow
  (`.docs/audio-recording.md` "Options"). That is a separate capture APK and a consent flow,
  a product decision left to the owner, not part of this change.
- **API 30.** scrcpy starts capture with a shell activity briefly in the foreground and needs the
  screen unlocked (`startWorkaroundAndroid11`, five attempts 100 ms apart); a locked screen fails
  the start, and the listener receives `UNAVAILABLE`. The capability report carries
  `RECORDING_RUNTIME` for that.
- **API 33+** adds `playback`, which keeps local sound and respects app opt-outs
  (`CAPTURE_NOT_EXCLUDED`).

## Verification

Device-free: `SharedAudioTest` (a late reader gets `OpusHead`; a slow listener's drops are
counted while a recording on the same capture loses none; a recording leaves only after the
device cleanup and a new reader waits for it; the cleanup gate), `ListenAudioServiceTest` (a
listener alongside a recording and a microphone injection shares one capture, detach ends it
with `NOT_FOUND`; source, API-level and no-server refusals), `DeviceRecordingTest` (recordings on
the shared capture), the Kotlin SDK tests (header, packets, drops, detach, Ogg pages and CRC),
the Python sync and async tests and tap-agent's `listen`. `OpusPcmTest` covers the decoder on encoded tones (rates, mono, level).

On the API 34 emulator (2026-12-22, a separate app playing a tone; Python sync and async, tap-agent):

- `playback` and `auto` heard the tone with its pitch, at -8.6 dBFS for a tone of -8.7 dBFS, and
  digital silence (-100) when nothing played; also at 16 kHz mono. 8 s of a steady tone had no
  pause above 8 ms and no dropped packet. `output` heard it 32 dB quieter, whatever volume the
  speaker was set to (its route has its own volume, see the guide).
- `mic` heard an injection. While an app on screen recorded from the microphone, `mic` heard only
  silence, live and in a recording, and heard again once the app stopped: Android's
  [input sharing](https://developer.android.com/media/platform/sharing-audio-input) gives one of
  two ordinary recorders the sound, and the one on screen wins. Nothing in Tap can change that,
  so the guides say it.
- Two bugs that run found, both fixed with a unit test. On a loaded machine the scrcpy server's
  cleanup failed when the server was still starting (its process did not have its private name
  yet) or took more than a second to end; the device then refused every capture until the server
  restarted. The cleanup now recognises the process in every phase, uses SIGKILL after SIGTERM, and
  a failed one is repeated before the next capture (`CaptureGate`). 12 captures in a row, started
  and stopped at once, then left the device free. The other was in recordings, see
  `.docs/audio-recording.md`.

Not run on a device: the API 30 unlock requirement, and `output` muting the speakers.
