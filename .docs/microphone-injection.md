# Microphone injection: audio into the device as if someone were talking

Date: 2026-12-12. Decision record and implementation notes. Status: implemented, experimental,
Android 13+ (API 33). Device evidence so far is the API 34 emulator only; no physical phone has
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
4. host → frames: int length + PCM (4..32768 bytes, whole 4-byte frames)
5. host → int `0` (END); the helper writes one buffer of silence so a short clip passes the
   track's start threshold, waits until the playback head reaches every frame, and prints
   `TAP_MIC_FINISHED <token> <frames>`, exit 0.

The helper bounds itself: 20 s to register, then 5 s without input, 90 s in total, and 60 s
of audio. The daemon watches the ADB child so a helper that stops on its own fails the call
even while the client is waiting to send the next chunk. The helper prints errors with the
`Tap microphone injection:` prefix and exits nonzero. The host maps failures to
`MICROPHONE_INJECTION`.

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

- gRPC `DeviceService.InjectMicrophone` (client-streaming; `server-api.md`), capability
  `CAPABILITY_INJECT_MICROPHONE` with requirement `AUDIO_POLICY_ACCEPTED`, failure reason
  `MICROPHONE_INJECTION`, event-log `DeviceCall.microphone_preset`. No device-wire change.
- Python `Device.inject_microphone(path | bytes | Iterable[bytes], preset=)`; WAV conversion
  (16-bit mono/stereo, any rate, linear resample to 48 kHz) is client-side.
- Kotlin `Device.injectMicrophone(Path | ByteArray | Flow<ByteArray>, preset)`, `MicrophonePcm`.
- tap-agent `mic FILE.wav [--preset]`, MCP `inject_microphone`.
- Public guide `docs/guide/microphone.md`.

## Limits and what is not promised

- Android 13+ only; firmware may refuse the shell's policy (then `MICROPHONE_INJECTION`).
- Only recordings with the chosen capture preset are replaced; a Bluetooth/USB microphone, a
  different preset, or a voice call's own route still hear the real microphone. Tests assert on
  what the app did with the audio.
- The registering identity is the shell uid (2000) in the `android` package context; the API 34
  emulator accepts it. Physical devices still need trying.
- Real time: a call returns after the audio played. At most 60 s per call.

## Evidence

- PoC (`.tap/mic-policy-poc/`, local scratch, API 34 `Tap_Explorer` AVD): a separate recorder
  APK using public `AudioRecord` heard 440/660/880 Hz in order with `MIC` and `CAMCORDER`;
  baseline and post-test recordings did not. The recorder's route went built-in mic → remote
  submix → built-in mic.
- Unit tests: `MicrophoneInputTest` (pipe protocol, chunk validation, helper error, bounds,
  caller cancellation kills the child), `RecoverJournalTest` (token stop/clear, other boot,
  uncertain stop quarantines), `MicrophoneInjectionServiceTest` (gRPC stream shapes, stop on
  every exit), Python and Kotlin client tests (WAV conversion, chunking, failure reasons),
  tap-agent tests.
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
journaled helper. Documented instead of changed: the 90 s wall-clock bound, and that Kotlin's
`detach()` waits for an injection (cancel the call to stop it). Deferred: inspecting a device
whose microphone cleanup keeps failing (`inspect_quarantined`) still throws; unquarantine
handles it.
