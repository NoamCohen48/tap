## Video

```sh
tap-agent media-record start --for 30s     # silent; --audio auto adds sound
tap-agent media-record stop -o clip.mp4
```

Stop before `release` or the clip is lost. If the answer to a start or stop is lost, do
not repeat it blindly: the recording may be running, or stopped already.

## Sound

`listen start`, do what makes the sound, `listen stop` saves it and prints how loud it was (-100 dBFS is silence).
`listen --for 5s` hears what already plays.

`mic start FILE.wav --preset PRESET` plays a file into the microphone and returns once apps hear it, so act while it
plays. Use the preset the app records with, such as `voice-recognition`; without a match the app hears the real
microphone.
