# Listening to device audio

!!! info "Examples are in Python"
    Kotlin has the same feature as `device.listenAudio(source) { … }`;
    [Kotlin + JUnit 5](../sdk/kotlin.md#listening-to-device-audio) shows it in Kotlin.

`device.listen_audio(source)` streams the device's audio to the test while it runs, for as
long as you read it. Use it to check that an app made a sound, to save what a call or a
player sounded like, or to feed a speech recognizer on the test machine. A
[recording](artifacts.md) gives you a file at the end; listening gives you the packets as they
arrive.

| `source` | Hears | Android |
|---|---|---|
| `output` (default) | everything the device plays; the device's speakers go quiet while anything captures it | 11+ |
| `playback` | apps' playback, with local sound kept; apps can opt out | 13+ |
| `mic` | the microphone (the `MIC` capture preset) | 11+ |

```python
from tap_e2e import OggOpusWriter, res

with device.listen_audio("output") as listener, OggOpusWriter("build/heard.opus", listener.header) as ogg:
    app.element(res("play")).tap()
    for packet in listener:
        ogg.write(packet)
        if packet.seq >= 500:  # ten seconds of 20 ms packets
            break
print("lost", listener.dropped, "packets")
```

- The call returns once the capture runs, with `listener.header` (the stream's `OpusHead`,
  48 kHz stereo). Iterating gives `AudioStreamPacket`s: one raw Opus packet each (`data`), its
  `seq` (from 1), the device's `pts_us`, `duration_us`, and when the server received it
  (`received_monotonic_ns` on the server clock named by `header.clock_id`, the clock of
  [history](logs.md) entries and device-log lines, and `received_epoch_ms`).
- `OggOpusWriter(path_or_file, header)` writes the packets as an Ogg Opus file any player opens.
  A gap the stream reported is kept as concealed silence, so the file keeps the stream's timing.
- There is no duration limit. Leaving the `with` block (or `listener.close()`) stops listening.
- A listener that reads too slowly loses packets rather than making the server buffer without
  bound: about five seconds are queued for it, and the next packet after a loss says how many
  were lost in `dropped_before` (`listener.dropped` is the total). Do slow work elsewhere, or
  save first and analyse afterwards.
- Every listener of one device and source, and that device's [recording](artifacts.md) of the
  same source, share one capture, so listening runs alongside a recording, other listeners and
  [audio into the microphone](microphone.md). A recording never loses audio to a slow listener.
- A `mic` listener follows the same rule as a `mic` recording: while an injection with
  `MicrophonePreset.MIC` runs it hears the injected audio, otherwise the real microphone.
- It needs the server's scrcpy server (`tap start --scrcpy-server JAR`); without one, or below
  the source's Android version, the call fails with `ServerError` before anything is captured.
  `device.capabilities()` lists `LISTEN_AUDIO_OUTPUT`, `LISTEN_AUDIO_PLAYBACK` and
  `LISTEN_AUDIO_MIC`. Android 10 and earlier cannot be listened to.
- On Android 11 the screen must be unlocked when the capture starts.
- Detaching the device ends the listener with `ServerError`
  (`FailureReason.UNKNOWN_ATTACHED_DEVICE`); a capture that fails on the device ends it with
  `ServerError` too, and you can listen again.

With the asyncio SDK:

```python
async with device.listen_audio("mic") as listener:
    async for packet in listener:
        ...
```

tap-agent records a stretch of live audio to an Ogg file with
`tap-agent listen --for 10s [--source output|playback|mic] [-o heard.opus]` and the MCP tool
`listen_audio`.
