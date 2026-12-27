# Audio into the microphone

!!! warning "Experimental, Android 13+ (Android 10 to 12 with `adb root`)"
    The call relies on an Android audio-policy API that is not public. It has been tried on
    an Android 14 emulator only; a phone vendor's firmware may refuse it.
    On Android 10 to 12 it works only when `adb shell` runs as root (`adb root`, which emulator
    images without Google Play and userdebug builds allow): Android grants the permission it
    needs to the ADB shell only from Android 13. Otherwise, and below Android 10, the call fails
    with `UNSUPPORTED_API`.

!!! info "Examples are in Python"
    Kotlin has the same methods in camelCase.
    [Kotlin + JUnit 5](../sdk/kotlin.md#audio-into-the-microphone) shows this page's examples
    in Kotlin.

An app that records from the microphone can hear audio your test sends, as if someone were
talking into the phone. Use it to test voice search, voice notes, voice commands or a call
screen. The device can be anywhere: the audio goes through the server, and no sound plays in
the room.

```python
from tap_e2e import res

with device.microphone("voice-recognition") as mic:
    app.element(res("voice_search")).tap()
    mic.play("fixtures/order-a-pizza.wav")  # in the background
    app.element(res("listening")).wait()    # so the test can look at the app meanwhile
app.element(res("query")).wait().text_equals("order a pizza")
```

`device.microphone(preset)` returns once apps hear this input instead of the real microphone, or
raises there and then why they cannot. Starting it takes a moment (up to several seconds right
after the device booted), so open it before the app starts to listen.

| Inside the block | |
|---|---|
| `mic.play(audio)` | plays `audio` in the background and returns a `Playback` at once: `wait()` for its end, `stop()` it early, also while its source is waiting, `done` |
| `mic.write(pcm)` | sends PCM your code produces, and returns about as fast as the device plays it |
| `mic.wait_played()` | waits until everything so far was heard |
| `mic.abort()` | cuts the sound now and gives the device its microphone back |

Audio plays in the order of the calls. Between them the app hears silence, not the room, so a
test can talk, wait for the app to answer, and talk again. Leaving the block plays out the
rest; an exception in the block (a failed assertion, a cancelled task) cuts it off.

## What you can play

| `audio` | Is |
|---|---|
| a path (`str` / `PathLike`) | a 16-bit PCM WAV file on the test machine, mono or stereo, at any sample rate |
| `bytes` | raw 48 kHz stereo signed 16-bit little-endian PCM |
| an iterable of `bytes` | chunks of that PCM, for example from a speech synthesizer |

- There is no length limit. A WAV is converted while it streams from disk, so an hour of audio
  does not fill memory. An iterable is read about half a second ahead of the sound.
- A WAV or PCM the call cannot use fails with `ValueError` before anything is sent.
  `wav_to_microphone_pcm(path)` converts a WAV ahead of time.

## Which app hears it

`preset` is the capture preset the app opens its microphone with: `mic` (most recorders),
`voice-recognition` (speech recognizers), `voice-communication` (calls and voice chat) or
`camcorder` (video recording). `MicrophonePreset` has the same names.

An app that records with another preset, or from a Bluetooth or USB microphone, hears the real
microphone. Assert on what the app did with the audio, not on the call's return.

## Playing and nothing else

`inject_microphone` opens the microphone, plays one thing and returns when all of it was heard,
in real time:

```python
device.inject_microphone("fixtures/order-a-pizza.wav", "voice-recognition")
```

`start_microphone` hands all of the audio to the server, which plays it by itself. Use it from a
script that ends, or moves to another process, before the sound does. The connection must stay
open.

```python
device.start_microphone("fixtures/hold-music.wav")
status = device.microphone_status()  # status.playing, status.played, status.total
device.stop_microphone()
```

In a test prefer `microphone()`: it stops the sound when the test fails.

## When it stops

- Detaching the device, losing the connection to the server or stopping the server ends the
  audio at once, and the device's own microphone comes back.
- One injection at a time per device. A second one fails with reason `MICROPHONE_INJECTION`, as
  does a device whose Android refuses the audio policy.
- A device helper that stops hearing from the server for 5 s (a stalled ADB connection) stops
  by itself, and the call fails with `MICROPHONE_INJECTION`.
- `device.supports(Capability.INJECT_MICROPHONE)` is False on a device that is too old, so a test
  can skip itself. On Android 10 to 12 `device.capabilities()` adds the requirement
  `ROOT_ADB_SHELL`.

## With recordings and listeners

[A recording](artifacts.md#recordings) and [listeners](listening.md) can run during an
injection, started before or after it. The `playback` and `output` sources capture what the
device plays and are unaffected. The `mic` source is an app recording with the `mic` preset like
any other: it hears audio injected with that preset (and its silences), and the real microphone
otherwise.

!!! warning "The app comes first"
    Android gives the microphone to one app at a time, and prefers the one on screen. While your
    app records, a Tap recording or listener with the `mic` source hears silence. Your app is not
    affected. To keep what the app heard, keep the audio you played.

`mic.started_monotonic_ns`, and `started_monotonic_ns` / `finished_monotonic_ns` of a
`Playback`, are on the clock `mic.clock_id` names, the one [history](logs.md), recording
timelines and listeners use. That tells you how long after the words ended the app answered.

## Async Python

```python
async with device.microphone("voice-recognition") as mic:
    mic.play("fixtures/order-a-pizza.wav")
    await app.element(res("listening")).wait()
```

`play` is not awaited; `write`, `wait_played`, `Playback.wait` and the other calls are. An async
iterable works too.

## tap-agent

`tap-agent mic FILE.wav` waits until the file played. `tap-agent mic start FILE.wav` returns once
apps hear it, so the next commands run while it plays; `mic status` and `mic stop` go with it.
All take `--preset voice-recognition`. The MCP tool is `inject_microphone`.
