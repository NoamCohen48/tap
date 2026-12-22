# Device

`Device` is one attached device: keys, the screen, rotation, device conditions, files,
notifications, screenshots and waits of your own. `device.app(...)` and `device.screen` find
elements. Guide: [Keys, screen and rotation](../../guide/device-control.md),
[Device conditions](../../guide/device-conditions.md).

::: tap_e2e.device.Device
    options:
      filters:
        - "!^_"
        - "!^(owner_connection|attached_device_id|client)$"

::: tap_e2e.device.Timeouts

::: tap_e2e._microphone.Microphone

::: tap_e2e._microphone.Playback

::: tap_e2e._microphone.AsyncMicrophone

::: tap_e2e._microphone.AsyncPlayback

::: tap_e2e.models.MicrophoneStatus

::: tap_e2e._microphone.wav_to_microphone_pcm

::: tap_e2e._audio.HeardAudio

::: tap_e2e._audio.AudioListener

::: tap_e2e._audio.AsyncAudioListener

::: tap_e2e._audio.AudioStreamHeader

::: tap_e2e._audio.AudioStreamPacket

::: tap_e2e._audio.OggOpusWriter

## Android system operations

::: tap_e2e.android_system.AndroidSystem

::: tap_e2e.android_system.AsyncAndroidSystem
