# Microphone injection: audio into the device as if someone were talking

Date: 2026-12-12. Decision record and implementation notes. Status: implemented, experimental,
Android 13+ (API 33) from the ADB shell, and Android 10 to 12 (API 29 to 32) only with a root ADB
shell (`adb root`; see "Android 10 to 12"). Device evidence so far is the API 34 emulator only; no physical phone has
been tried.

Capturing device audio (the microphone, or the device's playback) is `StartRecording` through a
host-owned scrcpy child (`audio-recording.md`). This record covers the other direction: an app
on the device that records from the microphone hears audio the test sends.

## Requirements

- A remote device: the test machine and the phone are not in the same room, so a speaker next
  to the phone, a USB audio dongle or a Bluetooth headset are not options.
- No change to the app under test, no root, no user consent dialog.
- Both a file (a recorded phrase) and a live stream (a speech synthesizer, an agent talking).
- Cleanup Tap can prove: when the test stops, detaches, or the daemon dies, the real
  microphone must come back.

## Options considered

| Option | Why it lost or won |
|---|---|
| Emulator console / gRPC audio injection | Emulator only; the target is physical devices. |
| Bluetooth headset emulation from the host | Needs a radio near the phone; the phone and host are apart. |
| An instrumentation-side `AudioRecord` hook | Would need code in the app under test, which the driver never assumes (`driver-assumes-nothing`). |
| VirtuMic / MicrophoneInjector as an external tool | Same mechanism as below, but a second process outside Tap's lifecycle that can fight Tap's own helper and outlive a test. Merging the idea into Tap lets the journal own it. |
| **Hidden AudioPolicy injector mix from a shell-uid `app_process` helper** | Chosen. The shell uid holds `MODIFY_AUDIO_ROUTING` on Android 13+, which lets it register a loopback mix with the injector role; no root, no consent, no app change. |

scrcpy's `playback` source uses the same hidden `AudioPolicy`/`AudioMix` family in the other
direction (capture). No upstream code was copied; the helper is written from the AOSP API
shapes.

## Mechanism

`MicrophoneInjectionMain` (in the driver APK, Java, no Kotlin runtime) runs as

```
adb -s SERIAL shell -T "exec env CLASSPATH=<installed driver base.apk> app_process /system/bin \
  --nice-name=tap-mic-<token> io.github.noamcohen48.tap.driver.MicrophoneInjectionMain <preset> <token>"
```

By reflection it builds an `AudioMixingRule` with `setTargetMixRole(MIX_ROLE_INJECTOR)` and one
`RULE_MATCH_ATTRIBUTE_CAPTURE_PRESET` rule for the chosen preset, an `AudioMix` (48 kHz stereo
PCM16, `ROUTE_FLAG_LOOP_BACK`), registers an `AudioPolicy` with `AudioManager`, and plays into
`AudioPolicy.createAudioTrackSource(mix)`. While the policy is registered, a recording that
opens the matched capture preset is routed to the remote submix the helper feeds; when it is
unregistered (or the process dies), the route falls back to the built-in microphone.

Host ↔ helper protocol over the shell pipe (stderr merged into stdout):

1. helper → `TAP_MIC_BOOT <token> <pid>`
2. host → int `-1` (authorize; a stray process never registers a policy on its own)
3. helper takes `/data/local/tmp/tap-microphone-injection.lock` (one injector per device),
   registers the policy → `TAP_MIC_READY <token>`
   `ready` is what `InjectMicrophoneResponse.started` reports; the helper registers on the
   header alone, before any PCM
4. host → frames: int length + PCM (4..32768 bytes, whole 4-byte frames), and int `-2`
   (KEEPALIVE) every second for the whole call, from its own coroutine, gaps included
5. host → int `0` (END); the helper keeps topping the track up with silence (so a short clip or
   a tail after an underrun passes the track's start threshold), waits until the playback head
   reaches the last real frame, and prints `TAP_MIC_FINISHED <token> <frames>`, exit 0.

While PCM plays, the helper prints `TAP_MIC_PLAYED <token> <frames>` about every 100 ms: the
playback head mapped to the host's own frames, gap silence not counted.

A reader thread moves pipe messages into a 16-chunk queue; the playback thread writes queued
PCM, and 10 ms of silence whenever the queue is empty and the track's buffer has room, so the
policy stays registered through any gap and the app hears silence (not the room) until END. A
full queue blocks the reader, so the pipe, ADB, the host's blocking write and gRPC flow control
stall in turn: the device's real-time playback paces the whole path, and nothing in it buffers
without bound.

The helper bounds itself on *liveness*, not duration: 20 s to register; then 5 s without any
host message (PCM or KEEPALIVE: a dead daemon, a wedged ADB connection) kills it; after END,
10 s for the drain. There is no frame cap and no wall-clock lifetime. The daemon watches the ADB
child so a helper that stops on its own fails the call even while the client is waiting to send
the next chunk ("The microphone helper stopped: it ends 5 s after it last heard from the host
…"). The helper prints errors with the `Tap microphone injection:` prefix and exits nonzero. The
host maps failures to `MICROPHONE_INJECTION`.

### Decisions: open-ended calls (2026-12)

- **No duration limit.** The 60 s cap (helper `MAX_FRAMES`, daemon argument check, client
  length checks) and the 90 s helper lifetime are gone, as is the Kotlin client's 120 s
  deadline. A call ends when the client half-closes (drain, then the frame count) or on cancel,
  detach, lost client connection or daemon shutdown (all stop the helper at once through
  `stopMicrophoneLocked`). The old caps existed only because the helper's lifetime was its
  only liveness bound.
- **Liveness is a host keepalive.** The old 5 s "no PCM" bound made a pause in a live source an
  error. A keepalive every 1 s from the host, written under the same lock as PCM, decouples
  liveness from audio; the helper dies after 5 s of host silence. The values are a new negative
  control int (`-2`), so no length is ambiguous.
- **Gaps play silence.** Unregistering in a gap would let the app hear the real microphone in
  the middle of a call; filling with silence keeps the call's meaning ("the app hears only
  this") for its whole length. Silence only tops the track buffer up, so a gap delays the next
  chunk by at most one track buffer.
- **Backpressure, never unbounded buffering.** The daemon writes each chunk to the helper pipe
  before reading the next message; grpc-kotlin then only requests more as it is consumed.
  So the client is stopped once the transport's HTTP/2 flow-control windows are full. Measured in
  unit tests only: the Python client against the Python fake server (grpc-core on both ends,
  loopback) sent about 6 MiB (~34 s of audio) to a server that took nothing before `write`
  blocked; the Kotlin client's in-process test stops within its 25-chunk local queue. The
  daemon's Netty windows are left at their defaults: they bound memory, and shrinking them would
  slow every other streaming RPC. How far a real client runs ahead of a phone is not measured.
- **Clients stream long input.** Python `WavReader` and Kotlin `WavReader` parse the header
  eagerly (a bad file fails before the call) and convert 0.1 s blocks as they stream, with
  output identical to the old whole-file conversion (unit-tested at 8–96 kHz, mono and stereo).
  The open microphone's sending is paced by the `played` progress (next section).
- **Kotlin detach stops an injection.** `detach()` used to wait for in-flight operations; an
  open-ended injection would never drain, so detach now cancels injection calls first and they
  fail with `TapException` ("… was stopped: the device was detached"), as in Python.

### Decisions: live signal and background playback (2026-12)

A usability review of the RPC, the SDKs and tap-agent found that callers could not tell when apps
started to hear the input, could not stop promptly, and that tap-agent could not act while audio
played. Decided, with the breaking changes 0.x allows:

- **`InjectMicrophone` answers while it runs.** It is bidirectional: `started` once the policy is
  registered, `played` progress, `finished`. `microphone()` returns after `started`, so a refusal
  (`UNSUPPORTED_API`, `MICROPHONE_INJECTION`) is raised there and never at the first write.
- **Clients stay 0.5 s ahead of `played`.** gRPC and pipe buffers would otherwise hold seconds of
  audio (about 34 s in the loopback measurement above), so `write` said nothing about what was
  heard and a stop had to outrun them. With the lead bounded, `Playback.stop()` ends one sound
  within that half second without ending the call, and `abort()` cancels the call.
- **A file plays without the client.** A one-shot CLI process or an MCP call cannot hold a stream
  open. `PlayMicrophone` spools the PCM in the daemon and plays it there, so the feature is not in
  one client only; `StopMicrophone` and `GetMicrophoneStatus` go with it. The connection still
  owns the device, so its end stops the sound like everything else.
- **Refuse, do not replace.** A second injection on a device fails instead of cutting the first:
  the sound that is cut would be another part of the test's.

## Lifetime and cleanup

- `DeviceSession.startMicrophoneInjection` journals a fresh 24-hex token
  (`SessionJournal.microphoneToken`) *before* launching, then waits up to 20 s for `READY` (a cold `app_process` start right after boot took over 5 s to reach `main` on the emulator).
- Explicit stop, a failed or cancelled RPC, detach (`close()` after the admission drain) and a
  lost client connection all run `stopMicrophoneLocked`: `pidof tap-mic-<token>`, check the
  cmdline carries the token, `kill -KILL`, poll until gone; then the journal token is cleared.
- A daemon crash leaves the token in the journal. `recoverJournal` on the next attach (same
  boot id) runs the same stop. If the kill cannot be proven (ADB fails, the process survives),
  the device is quarantined `MICROPHONE_CLEANUP_UNCERTAIN` and the token is kept; an existing
  quarantine reason is kept. A later successful retry clears the token but does **not** lift
  the quarantine: a person (or agent) checks the device and calls `Unquarantine`, as for every
  other uncertain cleanup. A different boot id means the helper cannot still run, so the token
  is dropped without looking.

## Surfaces

- gRPC `DeviceService.InjectMicrophone` (bidirectional), `PlayMicrophone`, `StopMicrophone`,
  `GetMicrophoneStatus` (`server-api.md`), capability
  `CAPABILITY_INJECT_MICROPHONE` with requirement `AUDIO_POLICY_ACCEPTED`, failure reason
  `MICROPHONE_INJECTION`, event-log `DeviceCall.microphone_preset`. No device-wire change.
- Python `Device.inject_microphone(path | bytes | Iterable[bytes], preset=)` and the open
  microphone `Device.microphone(preset)`; `AsyncDevice` has both (async iterables too). Inside it `play(audio)` → `Playback`, `write`,
  `wait_played`, `abort`; and `start_microphone` / `microphone_status` / `stop_microphone`. WAV
  conversion (16-bit mono/stereo, any rate, linear resample to 48 kHz) is client-side and
  streaming.
- Kotlin `Device.injectMicrophone(Path | ByteArray | Flow<ByteArray>, preset)`,
  `Device.microphone(preset) { play(…); write(pcm) }`, `startMicrophone` / `microphoneStatus` /
  `stopMicrophone`, `MicrophonePcm`.
- tap-agent `mic FILE.wav`, `mic start FILE.wav`, `mic status`, `mic stop` (all on
  `PlayMicrophone`), MCP `inject_microphone(action=…)`.
- Public guide `docs/guide/microphone.md`.

## Limits and what is not promised

- Android 13+ from the ADB shell; Android 10 to 12 only under `adb root`, never on a stock
  phone; firmware may refuse the policy (then `MICROPHONE_INJECTION`).
- Only recordings with the chosen capture preset are replaced; a Bluetooth/USB microphone, a
  different preset, or a voice call's own route still hear the real microphone. Tests assert on
  what the app did with the audio.
- The registering identity is the shell uid (2000) in the `android` package context; the API 34
  emulator accepts it. Physical devices still need trying.
- Real time: a call returns after the audio played. No length limit; a pause plays silence.

## Android 10 to 12 (2026-12)

Question: can the same no-root, no-consent injection work on API 29 to 32 (API 29 is the
Samsung phone in the local matrix)? Researched against AOSP `platform/frameworks/base` and
`platform/packages/modules/Permission` at the tags `android-10.0.0_r47`, `android-11.0.0_r48`,
`android-12.0.0_r34`, `android-12.1.0_r27` and `android-13.0.0_r1`.

- **The API is there.** `AudioMixingRule`, `AudioMix` (`MIX_TYPE_RECORDERS`,
  `ROUTE_FLAG_LOOP_BACK`), `AudioPolicy.createAudioTrackSource` and
  `AudioAttributes.Builder.setCapturePreset` exist on every tag. `setTargetMixRole` /
  `MIX_ROLE_INJECTOR` are new in 13; before it `AudioMixingRule.Builder.addRuleInternal` makes
  the mix `MIX_TYPE_RECORDERS` by itself when its first rule is a capture-preset rule, and
  `createAudioTrackSource` accepts exactly that (`checkMixReadyToUse`: loopback and recorders).
- **The permission is not.** `AudioService.isPolicyRegisterAllowed` (all four tags) requires
  `MODIFY_AUDIO_ROUTING` for any mix that is not a `LOOP_BACK_RENDER` playback capture with a
  `MediaProjection`, so a projection cannot stand in for it. `MODIFY_AUDIO_ROUTING` is
  `signature|privileged` (10, 11) or `signature|privileged|role` (12.x, where the roles holding it,
  `SYSTEM_AMBIENT_AUDIO_INTELLIGENCE` and `SYSTEM_AUDIO_INTELLIGENCE`, are `systemOnly`), so
  `pm grant` cannot give it to anything. The Shell package's manifest
  (`packages/Shell/AndroidManifest.xml`) lists it only from `android-13.0.0_r1`; on
  `android-10.0.0_r47` Shell has not even `RECORD_AUDIO` or `CAPTURE_AUDIO_OUTPUT` (both
  arrive in 11, which is also why scrcpy audio, and so recording and live listening, start at
  API 30).
- **Root passes.** `callerHasPermission` is a `checkCallingPermission`, which grants every
  permission to uid 0. Under `adb root` (emulator images without Google Play, userdebug and eng
  builds) `adb shell` runs as uid 0, and the unchanged helper can register the same policy.

Decision: implement the root path, nothing else.

- The helper accepts uid 2000 on API 33+ and uid 0 on API 29+, and on API 29 to 32 builds the
  rule without `setTargetMixRole`. A root-created lock file is made world-readable and
  writable, so a later shell helper (after `adb unroot`) can still take it.
- The host checks `id -u` before launching on API 29 to 32; a non-root shell is
  `UnsupportedApiException` (API 33 required), so clients keep reporting `UNSUPPORTED_API` there,
  as before. Below API 29 nothing changes.
- `CAPABILITY_INJECT_MICROPHONE` reports minimum API 29 and, below 33, the new requirement
  `CAPABILITY_REQUIREMENT_ROOT_ADB_SHELL` (status `CONDITIONAL`; discovery runs no command, so it
  does not know whether the shell is root). Its detail names both levels.
- Not done, for the owner to decide: `su` on a rooted phone (a Magisk prompt, a different process
  owner for the journaled kill, and a security choice about running Tap's helper as root on a
  personal device); emulator-only injection through the emulator's own audio input (works on any
  guest API but only on emulators, and needs the emulator gRPC endpoint, which Tap does not use
  today); a privileged or platform-signed helper (needs the device's platform key or a system
  image change).
- Per API: 29 to 32 work only with `adb root`, never on a stock phone such as the local API 29
  Samsung (no root shell); 33+ as before. Not yet run on any API 29 to 32 device or emulator:
  whether audioserver accepts a uid 0 `app_process` AudioTrack in the `android` package context
  is unverified.

## Evidence

- PoC (`.tap/mic-policy-poc/`, local scratch, API 34 `Tap_Explorer` AVD): a separate recorder
  APK using public `AudioRecord` heard 440/660/880 Hz in order with `MIC` and `CAMCORDER`;
  baseline and post-test recordings did not. The recorder's route went built-in mic → remote
  submix → built-in mic.
- Android 10 to 12: `DeviceCapabilitiesTest` (minimum 29, `ROOT_ADB_SHELL` on 29 to 32, none on 33),
  `MicrophoneInputTest` (`id -u` probe). The helper's API 29 to 32 branch and the session's root
  check are not unit-tested (no device-free harness for either) and have not run on a device.
- Unit tests: `MicrophoneInputTest` (pipe protocol, chunk validation, helper error, more than
  60 s through, keepalives through a long pause, a silent host dropped by the helper, caller
  cancellation kills the child), `RecoverJournalTest` (token stop/clear, other boot,
  uncertain stop quarantines), `MicrophoneInjectionServiceTest` (gRPC stream shapes, stop on
  every exit, more than 60 s forwarded, a fast client held back, detach and connection loss end
  an open-ended call), Python and Kotlin client tests (streaming WAV conversion equal to the
  whole-file one, a 75 s WAV, open microphone with gaps, backpressure, detach), tap-agent tests
  (a 75 s WAV). The later RPC shape is covered by the same suites: `started` before any PCM, progress,
  stop and abort, `PlayMicrophone` finishing, stopped, failing and ended by detach.
- Open-ended calls on the API 34 emulator (2026-12-22; native and JVM daemon, Python client sync
  and async, tap-agent, a separate app recording with public `AudioRecord`):
  - `microphone()` returned after 0.5 to 0.6 s, and an app opened after it was routed to the
    injector from its first buffer. Two WAVs played back to back were heard in order, without a
    gap, 2.0 s each, 3 times of 3.
  - `Playback.stop()`, `abort()` and an exception in the block, each 3 s into a 20 s sound: the
    app heard the sound for 3.0 to 3.4 s in all, then silence. After `abort()` and the exception
    its route went back to the built-in microphone.
  - An app recording with the injected preset heard it; one recording with `MIC` while
    `VOICE_RECOGNITION` was injected heard nothing of it.
  - Sound played while no app recorded is not heard by an app that opens the microphone later.
  - A 200 s WAV played in 200.3 s; a `mic` recording running alongside holds 199.95 s of its tone
    without a silent gap. A `mic` capture opened soon after another one ended began with 0.1 s of
    the earlier sound, left in the device's submix buffer.
  - tap-agent `mic WAV`, `mic start`, `status` and `stop`.
- Product path on the API 34 emulator (2026-12-12; daemon JVM dist, Python client, the PoC's
  separate recorder APK): a mono 44.1 kHz WAV of 440/660/880 Hz was heard in order by an app
  recording with `MIC` and with `VOICE_RECOGNITION` (144 000 frames confirmed each, about 3.7 to
  4.6 s per call); an app recording with `CAMCORDER` while `MIC` was injected heard none of it.
  A raising live source raised its own exception, a 7 s gap failed with the stall message,
  detach mid-stream ended the RPC in 0.3 s, and after each no `tap-mic-` process was left and
  the next recording was the built-in microphone again. `kill -9` of the daemon mid-stream: the
  helper exited with the closed pipe, and the next attach recovered the journaled token without
  quarantine. Not exercised on a device: recovery that has to kill a helper that outlived the
  daemon (unit-tested only).
- Two bugs that run found, both fixed with a unit test or a recorded reason: `reap()` failed when
  closing a killed child's stdin flushed leftover PCM into the dead pipe, so detach mid-stream
  quarantined the device (`SESSION_CLEANUP_UNCERTAIN: Stream closed`); and the first injection
  right after boot missed the 8 s start bound (now 20 s).

## Review findings (pre-merge)

An independent review of the host-core milestone found: a stop after detach wrote a stale
journal; short clips never started playing; caller cancellation during start left the bound
unenforced; helper limits did not match the host's promises; a reap failure kept the token; the
lock file failure was unclear. All fixed. "A successful retry leaves the device quarantined" is
intended (see Lifetime and cleanup).

The review of the server API, the clients and tap-agent found, and the same change fixed: a bad
WAV crashed tap-agent with a traceback (now a usage error, converted before anything is sent);
the Kotlin WAV parser could loop forever on a chunk size of 2^31 or more and refused piped WAVs
(sizes are now unsigned, a data size past the end means "to the end", Python parses the same
way instead of with `wave`); the event log held only the final drain (now the whole call,
failures included); a stall was reported only at the client's next chunk; a failed stop could
replace a completed injection's result; cancelling a blocked write or finish waited for the
pipe; the helper's 5 s idle bound also covered registering; unquarantine did not stop a
journaled helper. Documented instead of changed at the time: the 90 s wall-clock bound, and
that Kotlin's `detach()` waited for an injection (both since replaced, see "Decisions:
open-ended calls"). Deferred: inspecting a device
whose microphone cleanup keeps failing (`inspect_quarantined`) still throws; unquarantine
handles it.
