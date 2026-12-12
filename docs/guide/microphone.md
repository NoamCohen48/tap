# Audio into the microphone

!!! warning "Experimental, Android 13+"
    The call relies on an Android audio-policy API that is not public. It has been tried on
    an Android 14 emulator only; a phone vendor's firmware may refuse it.
    Below Android 13 the call fails with `UNSUPPORTED_API`.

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

- The call returns once every frame has played, in real time. At most 60 s of audio per call,
  and the helper has a 90 s lifetime. It can take several seconds to start, so keep the app's
  microphone active through setup and playback.
- A WAV or PCM the call cannot use fails with `ValueError` before anything is sent;
  `wav_to_microphone_pcm(path)` converts (and checks) a WAV ahead of time.
- While it plays, an app recording with `preset` hears it instead of the microphone. Before and
  after, the app hears the real microphone. `preset` is the capture preset the app opens its
  microphone with: `MIC` (most recorders), `VOICE_RECOGNITION` (speech recognizers),
  `VOICE_COMMUNICATION` (calls and voice chat) or `CAMCORDER` (video recording).
- An app that records with another preset, or from a Bluetooth or USB microphone, hears the real
  microphone. Assert on what the app did with the audio, not on the call's return.
- A live stream must not pause for 5 s or more between chunks: the call then fails with
  reason `MICROPHONE_INJECTION`. If the iterable raises, a deadline expires or another thread
  detaches the device, the audio stops at once and the device's own microphone comes back. (In
  Kotlin, cancel the call: `detach()` waits for it to end.)
- One injection at a time per device.
- If Android refuses the audio policy, the call fails with `ServerError`, reason
  `MICROPHONE_INJECTION`. `device.capabilities()` lists the operation as
  `INJECT_MICROPHONE`.

```python
def tts_chunks():
    for pcm in synthesizer.stream("turn on the lights", rate=48_000, channels=2):
        yield pcm

device.inject_microphone(tts_chunks(), preset=MicrophonePreset.VOICE_RECOGNITION)
```

tap-agent has the same feature as `tap-agent mic FILE.wav [--preset voice-recognition]` and
the MCP tool `inject_microphone`.
