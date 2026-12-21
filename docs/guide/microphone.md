# Audio into the microphone

!!! warning "Experimental, Android 13+ (Android 10 to 12 with `adb root`)"
    The call relies on an Android audio-policy API that is not public. It has been tried on
    an Android 14 emulator only; a phone vendor's firmware may refuse it.
    On Android 10 to 12 it works only when `adb shell` runs as root (`adb root`, which emulator
    images without Google Play and userdebug builds allow): Android grants the permission it
    needs to the ADB shell only from Android 13. Otherwise, and below Android 10, the call fails
    with `UNSUPPORTED_API`.

!!! info "Examples are in Python"
    Kotlin has the same method in camelCase (`inject_microphone` → `injectMicrophone`).
    [Kotlin + JUnit 5](../sdk/kotlin.md#audio-into-the-microphone) shows this page's examples
    in Kotlin.

`device.inject_microphone(audio, preset=MicrophonePreset.MIC)` makes an app that records from
the microphone hear `audio` as if someone were talking into the phone. Use it to test voice
search, voice notes, voice commands or a call screen without a person or a speaker next to the
device. The device can be anywhere: the audio goes through the server, and no sound plays in the
room.

| `audio` | Is |
|---|---|
| a path (`str` / `PathLike`) | a 16-bit PCM WAV file on the test machine, mono or stereo, at any sample rate (it is converted to 48 kHz stereo) |
| `bytes` | raw 48 kHz stereo signed 16-bit little-endian PCM |
| an iterable of `bytes` | live PCM chunks in that format, each 4 to 32768 bytes of whole 4-byte frames, for example from a speech synthesizer |

```python
from tap_e2e import MicrophonePreset, res

app.element(res("voice_search")).tap()
device.inject_microphone("fixtures/order-a-pizza.wav", preset=MicrophonePreset.VOICE_RECOGNITION)
app.element(res("query")).wait().text_equals("order a pizza")
```

- The call returns once every frame has played, in real time. There is no length limit: a WAV
  of an hour streams from disk and is converted as it goes, without being read into memory, and
  there is no client deadline. The helper can take several seconds to start, so keep the app's
  microphone active through setup and playback.
- A WAV or PCM the call cannot use fails with `ValueError` before anything is sent (a WAV's
  header is checked before the call starts); `wav_to_microphone_pcm(path)` converts (and checks)
  a WAV ahead of time.
- For the whole call, an app recording with `preset` hears the injected audio instead of the
  microphone; while no audio is queued (a live source that pauses) it hears silence, not the
  room. Before and after, the app hears the real microphone. `preset` is the capture preset the
  app opens its microphone with: `MIC` (most recorders), `VOICE_RECOGNITION` (speech
  recognizers), `VOICE_COMMUNICATION` (calls and voice chat) or `CAMCORDER` (video recording).
- An app that records with another preset, or from a Bluetooth or USB microphone, hears the real
  microphone. Assert on what the app did with the audio, not on the call's return.
- Audio is sent no faster than the device plays it: a live source that produces faster is held
  back (the iterable is read, or `write` returns, about as fast as real time), so memory stays
  flat however long the call runs.
- If the iterable raises, the test cancels the call, the device is detached, the client loses
  its connection to the server or the server shuts down, the audio stops at once and the device's
  own microphone comes back. A device helper that stops hearing from the server for 5 s (a stalled
  ADB connection) stops on its own, and the call fails with reason `MICROPHONE_INJECTION`.
- One injection at a time per device.
- If Android refuses the audio policy, the call fails with `ServerError`, reason
  `MICROPHONE_INJECTION`. `device.capabilities()` lists the operation as
  `INJECT_MICROPHONE`; on Android 10 to 12 its requirements include `ROOT_ADB_SHELL`.

```python
def tts_chunks():
    for pcm in synthesizer.stream("turn on the lights", rate=48_000, channels=2):
        yield pcm

device.inject_microphone(tts_chunks(), preset=MicrophonePreset.VOICE_RECOGNITION)
```

## An open microphone

`device.microphone(preset)` opens the microphone for as long as the `with` block runs. Each
`mic.write(pcm)` plays after the previous one; between writes the app hears silence, so a test
can talk, wait for the app to answer, and talk again in one call. Leaving the block plays out
what was written and returns; an exception in the block stops the audio at once. `mic.close()`
returns the frames played.

```python
from tap_e2e import wav_to_microphone_pcm

with device.microphone(MicrophonePreset.VOICE_RECOGNITION) as mic:
    mic.write(wav_to_microphone_pcm("fixtures/hey-app.wav"))
    app.element(res("listening")).wait()          # silence while the app reacts
    mic.write(wav_to_microphone_pcm("fixtures/order-a-pizza.wav"))
```

`write` blocks while the device is more than about half a second (plus gRPC's flow-control
window) behind, so a fast producer cannot buffer without bound. With the asyncio SDK it is
`async with device.microphone(preset) as mic: await mic.write(pcm)`, and
`await device.inject_microphone(audio)` takes a path, `bytes`, or a sync or async iterable.
In Kotlin, `device.microphone(preset) { write(pcm) }`.

## Recording while injecting

[A recording](artifacts.md) can run during an injection, started before or after it. An `output`
or `playback` recording captures device playback and is unaffected. A `mic` recording uses the
`MIC` capture preset, so it hears what an app recording with `MIC` hears: the injected audio
(and silence in its pauses) while the injection's preset is `MicrophonePreset.MIC`, the real
microphone otherwise. Inject with `MIC` to record what the app heard; inject with the app's own
preset, such as `VOICE_RECOGNITION`, to keep the room on the recording.

```python
device.start_recording(video=False, audio_source="mic")
device.inject_microphone("fixtures/order-a-pizza.wav")   # MIC preset: the recording hears it
device.stop_recording(to="build/recordings/what-the-app-heard.mp4")
```

[Listening](listening.md) with `mic` follows the same rule, so a test can hear the injection
live while it plays.

tap-agent has the same feature as `tap-agent mic FILE.wav [--preset voice-recognition]` (a WAV
of any length) and the MCP tool `inject_microphone`.
