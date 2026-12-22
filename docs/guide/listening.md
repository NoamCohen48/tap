# Listening to device audio

!!! info "Examples are in Python"
    [Kotlin + JUnit 5](../sdk/kotlin.md#listening-to-device-audio) shows this page's examples in
    Kotlin.

A test can hear what the device plays, or its microphone, while the app runs. Use it to check
that an app made a sound, to keep what a call or a player sounded like, or to feed a speech
recognizer on the test machine.

```python
from tap_e2e import res

with device.listen_audio() as listener:
    app.element(res("play")).tap()
    heard = listener.hear(3)  # seconds
assert not heard.is_silent()
heard.save("build/heard.wav")
```

`listen_audio` returns once the capture runs, so a sound you cause inside the block is heard from
its first moment. When the sound is already playing, `device.hear(seconds=3)` is the whole
thing in one call.

## Sources

| `source` | Hears | Android |
|---|---|---|
| `auto` (default) | `playback` on Android 13+, `output` on 11 and 12 | 11+ |
| `playback` | what apps play; the device stays audible, apps can opt out | 13+ |
| `output` | everything the device plays; its speakers go quiet while anything captures it | 11+ |
| `mic` | the microphone (the `MIC` capture preset) | 11+ |

`listener.header.source` says which one `auto` chose. An app that opted out of `playback` capture
is silent there, so silence alone does not prove that it played nothing. Recordings take the
same sources.

## What was heard

`HeardAudio` holds the PCM and says how loud it was:

- `is_silent(threshold_dbfs=-60)`, `peak_dbfs` and `rms_dbfs`: 0 dBFS is full scale and -100 is
  digital silence.
- `save(path)` writes a WAV. `pcm` is the raw signed 16-bit little-endian audio, with
  `sample_rate`, `channels` and `duration`.
- `started_monotonic_ns` is on the clock `clock_id` names, the one [history](logs.md) entries,
  device-log lines, recordings and [audio into the microphone](microphone.md) use.

Pauses keep their length, as silence. Speech recognizers usually want 16 kHz mono; the server
converts:

```python
with device.listen_audio(sample_rate=16_000, channels=1) as listener:
    app.element(res("read_aloud")).tap()
    text = recognizer.transcribe(listener.hear(5).pcm)
```

## Longer than memory

There is no duration limit, unless you give `seconds=`. `listener.save(path)` writes what it hears
to a WAV as it comes, and iterating gives the packets, each 20 ms or so:

```python
with device.listen_audio(seconds=600) as listener:
    listener.save("build/call.wav")

with device.listen_audio("mic") as listener:
    for packet in listener:  # until you break, or close the listener from another thread
        meter.feed(packet.data)
```

A packet has `seq` (from 1, for this listener), the device's `pts_us`, `duration_us`, and when the
server received it (`received_monotonic_ns`, `received_epoch_ms`). `encoding="opus"` gives the
capture's own Opus packets, a tenth of the size; `save("call.opus")` then writes an Ogg Opus file
any player opens.

A listener that reads too slowly loses audio rather than making the server buffer without bound.
About five seconds wait for it; after a loss, `packet.dropped_before` says how many packets are
missing and `listener.dropped` is the total. Do slow work elsewhere, or save first and analyse
afterwards.

## Alongside everything else

Listeners of one device and source, and that device's [recordings](artifacts.md#recordings) of
the same source, share one capture, so any of them run together, and with
[audio into the microphone](microphone.md). A recording never loses audio to a slow listener. The
`mic` source hears audio injected with the `mic` preset, and the real microphone otherwise; while
an app on screen records, Android gives the microphone to that app and `mic` hears silence.

## When it fails

| `ServerError` reason | Means |
|---|---|
| `UNSUPPORTED_API` | Android is too old for the source. Android 10 and earlier cannot be listened to |
| `CAPTURE_BACKEND_MISSING` | the server needs `tap start --scrcpy-server JAR` |
| `AUDIO_CAPTURE` | the device refused or ended the capture; you can listen again. On Android 11 the screen must be unlocked when it starts |
| `UNKNOWN_ATTACHED_DEVICE` | the device was detached |

`device.supports(Capability.LISTEN_AUDIO_PLAYBACK)` (`_OUTPUT`, `_MIC`) tells a test beforehand.

## Async Python

```python
async with device.listen_audio() as listener:
    await app.element(res("play")).tap()
    heard = await listener.hear(3)
```

`async for packet in listener`, `await listener.save(path)` and `await device.hear(seconds=3)`
match the rest.

## tap-agent

`tap-agent listen --for 5s` records and says how loud it was. `tap-agent listen start`, some steps,
then `tap-agent listen stop` hears what the steps caused. Both save the audio; the MCP tool is
`listen_audio`.
